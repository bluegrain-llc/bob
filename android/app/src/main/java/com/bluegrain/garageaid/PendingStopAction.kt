package com.bluegrain.garageaid

import org.json.JSONObject
import java.util.UUID

internal class PendingStopAction(
    val account: String,
    val kind: String,
    val recognition: TranscriptionEngine = TranscriptionEngine.VOSK,
    val id: String = UUID.randomUUID().toString(),
) {
    fun encode(): String = JSONObject().put("id", id).put("account", account).put("kind", kind)
        .put("recognition", recognition.name).toString()

    companion object {
        fun decode(raw: String): PendingStopAction {
            val value = JSONObject(raw)
            val kind = value.getString("kind")
            require(kind in setOf("voice", "recognition"))
            return PendingStopAction(value.getString("account"), kind,
                TranscriptionEngine.valueOf(value.getString("recognition")), value.getString("id"))
        }
    }
}
