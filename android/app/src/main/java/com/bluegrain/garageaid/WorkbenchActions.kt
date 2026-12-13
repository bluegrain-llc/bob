package com.bluegrain.garageaid

import android.content.Context
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal object WorkbenchIntent {
    fun authorizesCar(text: String): Boolean {
        val words = text.lowercase()
        return !Regex("\\b(don't|do not|never|not to)\\b").containsMatchIn(words) && Regex("\\b(add|create|save|register|edit|update)\\b").containsMatchIn(words) && Regex("\\b(car|vehicle|make|model|vin)\\b").containsMatchIn(words)
    }
    fun authorizesVinScan(text: String): Boolean {
        val words = text.lowercase()
        return !Regex("\\b(how|why|explain)\\b|\\b(don't|do not|never|not to)\\s+(?:\\w+\\s+){0,2}(scan|read|rescan)\\b|\\bwithout\\s+(scanning|reading|rescanning)\\b").containsMatchIn(words) &&
            Regex("\\b(scan|read|rescan)\\b").containsMatchIn(words) &&
            Regex("\\b(vin|vehicle identification number)\\b").containsMatchIn(words)
    }
    private val navigationCommand = Regex(
        "^(?:(?:please|can you|could you|would you) )*(?:(?:open up|open|show|view|display|bring up|tap|click|press|select|choose|navigate to|go to|go back to|return to|take me to|switch to) )?(?:(?:me|the|my|our) )*",
    )
    private val navigationOptOut = Regex(
        "\\b(do not|don t|never|stay here|in the background|in background|without leaving|without navigating|without opening)\\b",
    )
    private fun navigationWords(text: String) = text.lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    fun requestsNavigation(text: String, destinations: List<String>): Boolean {
        val words = navigationWords(text)
        if (navigationOptOut.containsMatchIn(words)) return false
        fun destinationWords(value: String) = navigationCommand.replaceFirst(value, "")
            .replace(Regex("""\b(?:a|an|the) \b"""), "")
        val requested = destinationWords(words)
        return destinations.any { title ->
            val destination = destinationWords(navigationWords(title))
            if (destination.isEmpty()) return@any false
            requested == destination || requested.startsWith("$destination ") &&
                requested.removePrefix("$destination ") in setOf("page", "screen", "please", "now", "page please", "screen please", "for me") ||
                destination == "back" && requested in setOf("go back", "go back please")
        }
    }

    fun requestsAdapterSetup(text: String): Boolean {
        if (requestsNavigation(text, listOf("Adapter", "Adapters", "Adapter settings", "Adapter setup", "Dongle guide", "OBD setup", "OBD adapter"))) return true
        val words = navigationWords(text)
        if (navigationOptOut.containsMatchIn(words)) return false
        return Regex("^(?:(?:please|can you|could you|help me) )*(?:connect|configure|set up) (?:to )?(?:(?:my|the|an) )?(?:(?:obd|bluetooth|wifi|wi fi|usb) )?(?:adapter|dongle)(?: please)?$").matches(words)
    }
}
/** Uses the same private profile/draft stores as touch UI. The caller owns authenticated action receipts. */
internal object WorkbenchActions {
    private fun JSONObject.forAssistant(view: AppView?) = JSONObject(toString()).apply {
        if (!UiAvailability.WORKSHOP_ONLY.allows(view)) remove("client_id")
    }

    val tools = setOf("app.navigate", "vehicles.list", "vehicles.draft", "vehicles.save", "vehicles.select", "workshop.query")
    fun context(context: Context, prefs: GarageAidPreferences): JSONObject {
        val drafts = VinEntryStore(context, prefs)
        val view = prefs.appView
        val focus = WorkbenchFocus.context(prefs.accountKey).let {
            if (AppViewPolicy.routeAllowed(view, it.optString("page"))) it
            else JSONObject().put("page", "home").put("protected", true)
        }
        return focus.put("view", view?.name ?: "UNSELECTED")
            .put("destinations", JSONArray(AppViewPolicy.destinations(view)))
            .put("tools", JSONArray(tools.filter { AppViewPolicy.toolAllowed(view, it) }))
            .put("car_draft_revision", drafts.assistantRevision(prefs.appViewRevision))
            .put("car_draft", if (focus.optString("page") == "vehicles") drafts.load().forAssistant(view) else JSONObject())
    }
    fun execute(context: Context, prefs: GarageAidPreferences, name: String, args: JSONObject, userText: String): JSONObject {
        check(prefs.aiAccess) { "AI assistance is not enabled for this account" }
        val view = prefs.appView
        val viewRevision = prefs.appViewRevision
        val workshop = UiAvailability.WORKSHOP_ONLY.allows(view)
        require(AppViewPolicy.toolAllowed(view, name)) { "Worklog and clients are available in Workshop view." }
        val store = VehicleStore(context, prefs.accountKey)
        val drafts = VinEntryStore(context, prefs)
        fun draftRevision() = drafts.assistantRevision(viewRevision)
        fun navigate(destination: String, explicit: Boolean) { GarageAidRuntime.state.update { it.copy(navigationRequest = NavigationRequest(destination, explicit, viewRevision = viewRevision)) } }
        return when(name) {
            "app.navigate" -> {
                val destination = args.getString("destination")
                require(destination in AppViewPolicy.destinations(view)) { "This destination is unavailable in the current app view." }
                val title = UiCatalog.available(view).firstOrNull {
                    it.route == if (destination == "tools") "configuration" else destination
                }?.name.orEmpty()
                val names = if (destination == "home") listOf(title, "Home") else listOf(title)
                val explicit = WorkbenchIntent.requestsNavigation(userText, names)
                val allowed = explicit || !WorkbenchFocus.context(prefs.accountKey).optBoolean("protected",true)
                if(allowed) navigate(destination,explicit)
                JSONObject().put("opened",allowed).put("destination",destination).put("message",if(allowed) "Navigation requested; ordinary task UI remains in use." else "Current screen is protected. Work in the background or wait for an explicit navigation request.")
            }
            "vehicles.list" -> JSONObject().put("vehicles", JSONArray().also { rows -> store.vehicles().take(100).forEach { car -> rows.put(car.identityJson().put("make",car.make).put("model",car.model).put("selected",car.id == prefs.workingVehicleId)) } }).put("draft_revision",draftRevision())
            "vehicles.select" -> { val id = args.getString("id"); require(id.isEmpty() || store.vehicles().any { it.id == id }); prefs.workingVehicleId = id; JSONObject().put("selected",id).put("message","Future work uses this selection; existing readings keep their identity.") }
            "vehicles.draft" -> synchronized(VinEntryStore.lock) {
                check(draftRevision() == args.getLong("draft_revision")) { "The car draft changed. Read current context before editing." }
                val old = drafts.load()
                check(WorkbenchIntent.authorizesCar(userText) || drafts.authorized(old.optString("id"))) { "The user must request adding or editing a car before changing its draft." }
                val requested = args.getString("id")
                val saved = requested.takeIf(String::isNotBlank)?.let { id -> requireNotNull(store.vehicles().firstOrNull { it.id == id }) }
                require(old.optString("id").isBlank() || old.optString("id") == requested || (requested.isBlank() && store.vehicles().none { it.id == old.optString("id") })) { "Another car draft is open. Preserve it before starting another." }
                val id = old.optString("id").ifBlank { saved?.id ?: UUID.randomUUID().toString() }
                val next = if(old.optString("id") == id) old else JSONObject().put("id",id).put("make",saved?.make.orEmpty()).put("model",saved?.model.orEmpty()).put("year",saved?.year?.toString().orEmpty()).put("vin",saved?.vin.orEmpty()).put("notes",saved?.notes.orEmpty()) .apply { if (workshop) put("client_id", WorkshopStore(context, prefs.accountKey).load().carClients[id].orEmpty()) }
                val fields = JSONObject(args.getString("fields"))
                require(fields.keys().asSequence().all { it in setOf("make","model","year","vin","notes") })
                for(key in listOf("make","model","year","vin","notes")) if(fields.has(key)) { val value = fields.getString(key); require(value.length <= if(key == "notes") 4000 else 128); next.put(key,value) }
                drafts.save(next)
                if(WorkbenchIntent.authorizesCar(userText)) drafts.authorize(id)
                drafts.invite("editor:$id")
                navigate("vehicles",false)
                JSONObject().put("draft",next.forAssistant(view)).put("draft_revision",draftRevision()).put("authorized_to_save",drafts.authorized(id)).put("saved",false)
            }
            "vehicles.save" -> synchronized(VinEntryStore.lock) {
                check(draftRevision() == args.getLong("draft_revision")) { "The car draft changed. Read it again before saving." }
                val draft = drafts.load(); val id = draft.getString("id")
                check(drafts.authorized(id) || WorkbenchIntent.authorizesCar(userText)) { "Ask the user whether to save this car." }
                val car = ObdVehicle.profile(id,draft.getString("make"),draft.getString("model"),draft.optString("year").toIntOrNull() ?: 0,draft.optString("vin"),draft.optString("notes"))
                val current = store.vehicles(); store.saveVehicles(current.filterNot { it.id == id } + car)
                val clientId = draft.optString("client_id")
                if (workshop && draft.has("client_id")) WorkshopStore(context, prefs.accountKey).update {
                    it.copy(carClients = if (clientId.isBlank()) it.carClients - id else it.carClients + (id to clientId))
                        .withDraft("new_car_client", null)
                }
                drafts.clear(); drafts.invite("saved:$id")
                JSONObject().put("saved",true).put("vehicle",car.identityJson()).put("draft_revision",draftRevision())
            }
            "workshop.query" -> {
                val doc = WorkshopStore(context,prefs.accountKey).load()
                val kind = args.getString("kind"); require(kind in setOf("clients","jobs","entries"))
                JSONObject().put("kind",kind).put("rows",when(kind) {
                    "clients" -> JSONArray().also { a -> doc.clients.take(100).forEach { a.put(it.json()) } }
                    "jobs" -> JSONArray().also { a -> doc.jobs.take(100).forEach { a.put(it.json()) } }
                    else -> JSONArray().also { a -> doc.jobs.firstOrNull { it.id == args.optString("id") }?.entries?.takeLast(100)?.forEach { a.put(it.json()) } }
                })
            }
            else -> error("Unknown workbench action")
        }
    }
}
