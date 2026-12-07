package com.bluegrain.garageaid

import android.content.Context
import android.net.*
import android.net.wifi.WifiNetworkSpecifier
import android.util.Xml
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A local-only, app-scoped Wi-Fi connection. Never changes the backend client's routing. */
internal class HeadsetTransfer private constructor(private val context: Context) : AutoCloseable {
    data class Media(val path: String, val date: String, val size: Long) {
        val video get() = path.endsWith(".mp4", true) || path.endsWith(".mov", true)
    }
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var client: OkHttpClient? = null
    private var joinedNetwork: Network? = null
    private var base = ""
    private var p2p = false
    private suspend fun join(ssid: String, timeoutMs: Int) {
        require(ssid.isNotBlank() && ssid.toByteArray().size <= 32 && !ssid.contains('\u0000')) { "The headset returned an invalid Wi-Fi name" }
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.NEARBY_WIFI_DEVICES else android.Manifest.permission.ACCESS_FINE_LOCATION
        check(androidx.core.content.ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) { "Allow nearby devices access for headset Wi-Fi" }
        if (android.os.Build.VERSION.SDK_INT <= 32) check(context.getSystemService(android.location.LocationManager::class.java).isLocationEnabled) { "Enable Android location to connect to headset Wi-Fi" }
        val ready = CompletableDeferred<Network>()
        val lost = java.util.concurrent.atomic.AtomicBoolean(false)
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { ready.complete(network) }
            override fun onUnavailable() { ready.completeExceptionally(IOException("Android could not connect to headset Wi-Fi. Originals are preserved")) }
            override fun onLost(network: Network) { lost.set(true); client?.dispatcher?.cancelAll(); ready.completeExceptionally(IOException("Headset Wi-Fi disconnected. Originals are preserved")) }
        }
        callback = listener
        val specifier = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase("12345678").build()
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(specifier).build()
        manager.requestNetwork(request, listener, timeoutMs)
        val network = withTimeout(timeoutMs + 1000L) { ready.await() }
        joinedNetwork = network
        check(!lost.get()) { "Headset Wi-Fi disconnected. Originals are preserved" }
        client = OkHttpClient.Builder().socketFactory(network.socketFactory).dns(object : Dns { override fun lookup(hostname: String) = network.getAllByName(hostname).toList() })
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(150, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
        check(!lost.get()) { "Headset Wi-Fi disconnected. Originals are preserved" }
    }
    private suspend fun <T> read(url: String, consume: (Response) -> T): T = coroutineScope {
        val call = checkNotNull(client).newCall(Request.Builder().url(url).build())
        val job = async(Dispatchers.IO) { call.execute().use { response ->
            check(response.isSuccessful) { "The headset returned HTTP ${response.code}" }
            consume(response)
        } }
        try { job.await() } finally { call.cancel() }
    }
    suspend fun list(): List<Media> {
        if (base.isNotEmpty()) return readList(base, p2p)
        var failure: Exception? = null
        for ((host, legacy) in listOf("http://192.168.169.1/" to false, "http://192.168.49.207/" to true)) {
            try { return readList(host, legacy).also { base = host; p2p = legacy } }
            catch (e: Exception) { if (e is CancellationException) throw e; failure = e }
        }
        throw IOException("Could not read headset files. Originals are preserved", failure)
    }
    private suspend fun readList(host: String, legacy: Boolean): List<Media> = read(host + if (legacy) "?custom=1&cmd=3015" else "app/getfilelist") { response ->
        val bytes = checkNotNull(response.body).byteStream().use { input ->
            val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
            while (out.size() <= 2 * 1024 * 1024) {
                val count = input.read(buffer, 0, minOf(buffer.size, 2 * 1024 * 1024 + 1 - out.size()))
                if (count < 0) break
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
        check(bytes.size <= 2 * 1024 * 1024) { "The headset file list is too large" }
        val text = bytes.toString(Charsets.UTF_8)
        if (text.trimStart().startsWith("{")) {
            val root = JSONObject(text)
            check(root.optInt("result", -1) == 0) { "The headset did not provide a file list" }
            val folders = root.getJSONArray("info"); val media = mutableListOf<Media>()
            for (i in 0 until folders.length()) {
                val files = folders.getJSONObject(i).getJSONArray("files")
                for (j in 0 until files.length()) {
                    val item = files.getJSONObject(j); val path = item.getString("name")
                    if (validPath(path)) media += Media(path, item.optString("createtimestr").take(14), item.optLong("size", -1))
                    check(media.size <= 10_000) { "Too many headset files" }
                }
            }
            media
        } else {
            val parser = Xml.newPullParser(); parser.setInput(text.reader())
            val media = mutableListOf<Media>(); var name = ""; var size = -1L; var date = ""
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG) when (parser.name) {
                    "File" -> { name = ""; size = -1; date = "" }
                    "NAME" -> name = parser.nextText()
                    "SIZE" -> size = parser.nextText().toLongOrNull() ?: -1
                    "TIME" -> date = parser.nextText().filter(Char::isDigit).take(14)
                }
                if (parser.eventType == XmlPullParser.END_TAG && parser.name == "File") {
                    val path = if ('/' in name) name else "DCIM/100HUNTI/$name"
                    if (validPath(path)) media += Media(path, date, size)
                    check(media.size <= 10_000) { "Too many headset files" }
                }
                parser.next()
            }
            media
        }
    }
    suspend fun download(media: Media, target: File, maxBytes: Long) {
        check(validPath(media.path) && maxBytes > 0 && media.size <= maxBytes) { "The recording exceeds the size limit. The original remains on the headset" }
        check(base.isNotEmpty())
        try {
            read(base + media.path) { response ->
                val body = checkNotNull(response.body)
                check(body.contentLength() <= maxBytes) { "The headset recording is too large" }
                body.byteStream().use { input -> target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024); var copied = 0L
                    while (true) {
                        val count = input.read(buffer); if (count < 0) break
                        copied += count; check(copied <= maxBytes) { "The headset recording is too large" }
                        output.write(buffer, 0, count)
                    }
                    check(copied > 0 && (body.contentLength() < 0 || copied == body.contentLength())) { "The headset file transfer is incomplete" }
                    output.fd.sync()
                } }
            }
        } catch (e: Exception) { target.delete(); throw e }
    }
    suspend fun closeAndWait() {
        val network = joinedNetwork
        close()
        check(withTimeoutOrNull(10_000) {
            while (network != null && manager.getNetworkCapabilities(network) != null) delay(150)
            true
        } == true) { "Android is still disconnecting headset Wi-Fi. Repeat the command in a few seconds" }
    }
    override fun close() {
        callback?.let { runCatching { manager.unregisterNetworkCallback(it) } }; callback = null
        client?.let { transport ->
            transport.dispatcher.cancelAll()
            CoroutineScope(Dispatchers.IO).launch { transport.connectionPool.evictAll(); transport.dispatcher.executorService.shutdown() }
        }; client = null
    }
    companion object {
        @Volatile private var connectedSsid: String? = null
        fun validPath(path: String) = path.length <= 240 && path.split('/').all { it.isNotEmpty() && it != "." && it != ".." } &&
            Regex("[A-Za-z0-9_./-]+\\.(jpg|jpeg|mp4|mov)", RegexOption.IGNORE_CASE).matches(path)
        suspend fun open(context: Context, connection: HeadsetConnection): HeadsetTransfer {
            check(BuildConfig.HEADSET_ENABLED) { "Headset support is disabled" }
            var transfer = HeadsetTransfer(context)
            try {
                connection.discardNotifications(); connection.send(0x39, 0x30)
                val ssid = connection.response(0x25).payload.toString(Charsets.UTF_8).trimEnd('\u0000')
                // SSID notification precedes AP radio readiness. Never replay capture commands.
                delay(2500)
                var attempt = 0
                while (true) {
                    try {
                        transfer.join(ssid, if (connectedSsid == ssid) 15_000 else 45_000)
                        connectedSsid = ssid
                        return transfer
                    } catch (e: IOException) {
                        transfer.close()
                        // Only retry an AP already connected successfully in this process.
                        // Initial consent rejection, missing permissions and cancellation stop immediately.
                        if (connectedSsid != ssid || attempt >= 2) throw e
                        attempt++
                        GarageAidRuntime.status("Connecting headset Wi-Fi, attempt ${attempt + 1} of 3…")
                        delay(2000)
                        transfer = HeadsetTransfer(context)
                    }
                }
            } catch (e: Exception) {
                transfer.close()
                withContext(NonCancellable) { runCatching { withTimeout(2000) { connection.send(0x44, 0x30, 1) } } }
                throw e
            }
        }
        suspend fun finish(connection: HeadsetConnection) = withContext(NonCancellable) {
            // Explicitly retain every source file, including on partial/failed downloads.
            runCatching { withTimeout(2000) { connection.send(0x44, 0x30, 1) } }
        }
    }
}
