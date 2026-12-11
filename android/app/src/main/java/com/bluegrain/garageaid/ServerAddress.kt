package com.bluegrain.garageaid

import android.content.SharedPreferences
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

internal object ServerAddress {
    fun normalize(value: String): String? {
        val url = value.trim().toHttpUrlOrNull() ?: return null
        val address = url.host.split('.')
        val pieces = address.mapNotNull { it.toIntOrNull() }
        val tailnet = address.size == 4 && pieces.size == 4 && pieces[0] == 100 && pieces[1] in 64..127 && pieces.all { it in 0..255 }
        val local = url.host in listOf("127.0.0.1", "localhost", "::1")
        if (url.query != null || url.fragment != null || url.username.isNotEmpty() || url.password.isNotEmpty()
            || (url.scheme != "https" && !tailnet && !local)) return null
        return url.toString().trimEnd('/')
    }

    fun connection(embedded: ServerConnection, savedUrl: String?, savedToken: String?, allowTestOverride: Boolean): ServerConnection {
        if (allowTestOverride) {
            return ServerConnection(savedUrl.orEmpty(), savedToken ?: embedded.token)
        }
        val matches = savedUrl == null || normalize(savedUrl)?.let { it == normalize(embedded.url) } == true
        return if (matches && savedToken != null) embedded.copy(token = savedToken) else embedded
    }

    // Only deployment-declared aliases identify the same backend. Arbitrary
    // server changes keep independent libraries, even with the same token.
    @Synchronized fun migrate(data: SharedPreferences, target: String, previous: Set<String>, hasAccountData: (String) -> Boolean = { false }) {
        val destination = normalize(target) ?: return
        if (previous.isEmpty()) return
        val marker = "server_migrated:$destination"
        if (data.getBoolean(marker, false) && data.contains("server")) return
        // An omitted preference meant the former baked-in default. When there
        // are several deployment aliases, require a unique existing account.
        val old = data.getString("server", null) ?: previous.singleOrNull()
            ?: previous.filter(hasAccountData).singleOrNull() ?: return
        val editor = data.edit()
        if (normalize(old) in previous.mapNotNull(::normalize) && normalize(old) != destination) {
            val origin = data.getString("account_origin:$old", old)
            editor.putString("account_origin:$destination", origin).putString("server", destination)
        }
        check(editor.putBoolean(marker, true).commit()) { "Could not save the server address" }
    }

    fun accountKey(data: SharedPreferences, server: String, token: String): String {
        val origin = data.getString("account_origin:$server", server) ?: server
        return MessageDigest.getInstance("SHA-256").digest((origin + "\u0000" + token).toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
