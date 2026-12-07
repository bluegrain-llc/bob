package com.bluegrain.garageaid

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ServerMigrationDeviceTest {
    @Test fun knownEndpointMigrationRetainsNamespaceDraftsAndSelectionOnlyOnce() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "server-migration-${UUID.randomUUID()}"
        val data = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val old = "http://127.0.0.1:18790"
        val target = "https://example.com/bob"
        val token = "synthetic-migration-token-0000000000000000"
        try {
            val key = ServerAddress.accountKey(data, old, token)
            data.edit().putString("server", old).putString("token", token).putString("selected_dialog", "selected")
                .putLong("selection_revision", 42).putString("draft:$key:selected", "unfinished question").commit()
            ServerAddress.migrate(data, target, setOf(old))
            assertEquals(target, data.getString("server", null))
            assertEquals(token, data.getString("token", null))
            assertEquals(key, ServerAddress.accountKey(data, target, token))
            assertEquals("selected", data.getString("selected_dialog", null))
            assertEquals(42, data.getLong("selection_revision", 0))
            assertEquals("unfinished question", data.getString("draft:$key:selected", null))
            assertNotEquals(key, ServerAddress.accountKey(data, target, "different-token"))
            assertNotEquals(key, ServerAddress.accountKey(data, "https://other.example.com/bob", token))
            // A later explicit choice is never silently overridden on relaunch.
            data.edit().putString("server", old).commit()
            ServerAddress.migrate(data, target, setOf(old))
            assertEquals(old, data.getString("server", null))
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun customServerIsNeverMigratedOrJoinedToAnotherAccount() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "server-migration-${UUID.randomUUID()}"
        val data = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val custom = "https://other.example.com"
            data.edit().putString("server", custom).commit()
            ServerAddress.migrate(data, "https://example.com/bob", setOf("http://127.0.0.1:18790"))
            assertEquals(custom, data.getString("server", null))
            assertFalse(data.contains("account_origin:https://example.com/bob"))
        } finally { context.deleteSharedPreferences(name) }
    }
}
