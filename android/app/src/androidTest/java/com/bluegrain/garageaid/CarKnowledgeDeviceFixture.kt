package com.bluegrain.garageaid

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic car manifest containing the real pinned standard core for adapter simulator tests. */
internal fun installStandardKnowledgeFixture(context: Context, account: String, car: ObdVehicle) = runBlocking {
    val objects = mutableMapOf<String,ByteArray>()
    fun put(value: JSONObject): JSONObject {
        val bytes = value.toString().toByteArray(); val sha = CarKnowledgeStore.sha(bytes)
        objects[sha] = bytes
        return JSONObject().put("sha256",sha).put("bytes",bytes.size)
    }
    fun component(kind: String, id: String, data: JSONObject) = put(JSONObject().put("schema_version",1).put("kind",kind).put("id",id).put("data",data)).put("kind",kind).put("id",id)
    fun asset(name: String) = context.assets.open("obd/$name").use { it.readBytes().toString(Charsets.UTF_8) }
    val core = component("standard_core","SAEJ1979",JSONObject().put("review_json",asset("review.json")).put("source_json",asset("default.json")).put("license",asset("LICENSE")))
    val vehicle = component("vehicle","${car.dataset}:${car.year}",JSONObject().put("status","synthetic_adapter_simulator"))
    val manifest = put(JSONObject().put("schema_version",1).put("kind","car_manifest").put("reader_version",1).put("dataset",car.dataset).put("year",car.year).put("components",JSONArray().put(core).put(vehicle)))
        .put("dataset",car.dataset).put("year",car.year)
    val store = CarKnowledgeStore(context,account)
    store.install(car,store.catalog(JSONObject().put("schema_version",1).put("sequence",1).put("packages",JSONArray().put(manifest)).toString().toByteArray()),store.epoch(car)) { hash,_ -> objects.getValue(hash) }
}
