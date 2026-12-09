package com.bluegrain.garageaid

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bluegrain.obdscript.Json
import com.bluegrain.obdscript.Trust
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.*
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class ObdScriptStoreDeviceTest {
    private fun envelope(role: String, payload: ByteArray, keys: List<KeyPair>): ByteArray {
        val signatures = keys.map { key -> mapOf("key_id" to Trust.sha(key.public.encoded), "signature" to Base64.getEncoder().encodeToString(
            Signature.getInstance("SHA256withRSA").run { initSign(key.private); update(Trust.signedBytes(role, payload)); sign() })) }
        return Json.write(mapOf("payload" to Base64.getEncoder().encodeToString(payload), "signatures" to signatures)).toByteArray()
    }
    @Test fun authenticatedDownloadSurvivesRestartAndDenialsApplyWhenFetchFails() = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".obdqualification")) { "Run only in the separate qualification app" }
        val directory = File(context.noBackupFilesDir, "obd-scripts")
        // Only this dedicated test application owns this disposable trust store.
        directory.deleteRecursively()
        directory.mkdirs()
        val keys = List(5) { KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair() }
        val ids = keys.map { Trust.sha(it.public.encoded) }
        val now = Instant.now()
        val root = mutableMapOf<String, Any?>("schema" to 1, "version" to 1, "expires" to now.plusSeconds(172800).toString(),
            "keys" to keys.map { Trust.sha(it.public.encoded) to Base64.getEncoder().encodeToString(it.public.encoded) }.toMap(),
            "roles" to mapOf("ROOT" to mapOf("keys" to ids.take(3), "threshold" to 2),
                "PACKAGE" to mapOf("keys" to listOf(ids[3]), "threshold" to 1), "CATALOG" to mapOf("keys" to listOf(ids[4]), "threshold" to 1)),
            "denied_digests" to emptyList<String>(), "retained_digests" to emptyList<String>())
        val rootBytes = envelope("ROOT", Json.write(root).toByteArray(), keys.take(2))
        val pack = context.assets.open("obd/scripts/standard-elm.payload.json").use { Json.map(Json.parse(it.readBytes(), 1024 * 1024)) }.toMutableMap()
        pack["version"] = "0.1.1"; pack["release_sequence"] = 2
        pack["modules"] = Json.array(pack["modules"]).map { value -> Json.map(value).toMutableMap().apply {
            put("source",get("source").toString()+"\n// Separately signed downloaded qualification revision.\n")
        } }
        val payload = Json.write(pack).toByteArray()
        val signed = envelope("PACKAGE", payload, listOf(keys[3])); val digest = Trust.sha(signed)
        val entry = mapOf("id" to "standard-elm", "version" to "0.1.1", "sha256" to digest, "length" to signed.size,
            "release_sequence" to 2, "basis_points" to 10000, "rollout_salt" to "qualification",
            "baseline_sha256" to digest, "baseline_length" to signed.size, "baseline_version" to "0.1.1")
        val catalog = mutableMapOf<String, Any?>("schema" to 1, "channel" to "stable", "bridge_major" to 1, "sequence" to 1,
            "issued_at" to now.toString(), "expires" to now.plusSeconds(86400).toString(), "operation_id" to "qualification-1",
            "entries" to listOf(entry), "withdrawals" to emptyList<Any>())
        val state = mapOf("schema" to 1, "sequence" to 0, "root" to Base64.getEncoder().encodeToString(rootBytes), "catalog" to null,
            "active" to null, "previous" to null, "staged" to null, "quarantined" to emptyList<String>(), "trusted_time" to 0,
            "seed" to Base64.getEncoder().encodeToString(ByteArray(16)))
        val journal = File(directory, "journal.json")
        try {
            journal.writeText(Json.write(state))
            val store = ObdScriptPackages(context)
            store.accept(rootBytes, envelope("CATALOG", Json.write(catalog).toByteArray(), listOf(keys[4])), emptyList()) { _, _ -> signed }
            val reloaded = ObdScriptPackages(context).selectedPayload()
            assertEquals(digest, reloaded.digest); assertArrayEquals(payload, reloaded.bytes)
            withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) }
            val commands = mutableListOf<String>()
            val link = ObdScriptConnector(context, ObdScriptDeviceTest().native(commands) {}, reloaded, "classic.spp").open() as ObdCommandLink
            try {
                assertEquals(6,link.initialize(mutableListOf()).first)
                assertEquals("7E8 04 41 0C 1A F8\r",link.exchange("010C",8000))
                assertEquals(digest,link.evidence()["package_sha256"])
                assertEquals(1,commands.count { it == "010C" })
            } finally { link.close(); withTimeout(5000) { while (ObdScriptProcesses.alive()) delay(20) } }
            // Release B is downloaded while release A still serves an active exchange.
            val secondPack = pack.toMutableMap().apply {
                put("version", "0.1.2"); put("release_sequence", 3)
                put("modules", Json.array(pack["modules"]).map { value -> Json.map(value).toMutableMap().apply {
                    put("source", get("source").toString() + "\n// Qualification release B.\n")
                } })
            }
            val secondPayload = Json.write(secondPack).toByteArray()
            val secondSigned = envelope("PACKAGE", secondPayload, listOf(keys[3]))
            val secondDigest = Trust.sha(secondSigned)
            val secondEntry = entry + mapOf("version" to "0.1.2", "release_sequence" to 3,
                "sha256" to secondDigest, "length" to secondSigned.size,
                "baseline_sha256" to secondDigest, "baseline_length" to secondSigned.size, "baseline_version" to "0.1.2")
            catalog["sequence"] = 2; catalog["operation_id"] = "qualification-2"; catalog["entries"] = listOf(secondEntry)
            val secondCatalog = envelope("CATALOG", Json.write(catalog).toByteArray(), listOf(keys[4]))
            val fetching = CompletableDeferred<Unit>()
            val releaseFetch = java.util.concurrent.CountDownLatch(1)
            val update = async(Dispatchers.IO) {
                store.accept(rootBytes, secondCatalog, emptyList()) { _, _ ->
                    fetching.complete(Unit)
                    check(releaseFetch.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    secondSigned
                }
            }
            var permission: Deferred<Unit>? = null
            try {
                withTimeout(5000) { fetching.await() }
                permission = async(Dispatchers.IO) { store.checkAllowed(digest, Trust.sha(payload)) }
                withTimeout(1000) { permission.await() }
            } finally {
                releaseFetch.countDown()
                withTimeout(5000) { update.await(); permission?.cancelAndJoin() }
            }
            assertEquals(secondDigest, store.selectedPayload().digest)
            store.quarantine(Trust.sha(secondPayload))
            assertEquals(digest, store.selectedPayload().digest)
            // Refreshing B must not erase A, including after another store instance reloads.
            store.accept(rootBytes, secondCatalog, emptyList()) { _, _ -> error("Cached release must not download") }
            assertEquals(digest, ObdScriptPackages(context).selectedPayload().digest)
            val afterRefresh = Json.map(Json.parse(journal.readBytes(), 512 * 1024))
            assertEquals(digest, afterRefresh["previous"])
            assertNull(afterRefresh["staged"])
            catalog["sequence"] = 3; catalog["operation_id"] = "qualification-3"

            catalog["withdrawals"] = listOf(mapOf("sha256" to digest, "mode" to "deny"))
            catalog["entries"] = listOf(entry + mapOf("sha256" to "a".repeat(64)))
            assertThrows(Exception::class.java) {
                store.accept(rootBytes, envelope("CATALOG", Json.write(catalog).toByteArray(), listOf(keys[4])), emptyList()) { _, _ -> error("Offline") }
            }
            assertThrows(Exception::class.java) { store.checkAllowed(digest) }
            assertEquals(3L, ObdScriptPackages(context).trustState()!!.second)
            journal.writeText("{broken")
            assertThrows(Exception::class.java) { ObdScriptPackages(context).selectedPayload() }
            assertEquals("{broken", journal.readText())
        } finally { directory.deleteRecursively() }
    }
}
