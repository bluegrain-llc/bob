@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.bluegrain.garageaid

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.UUID

private val UiName = SemanticsPropertyKey<String>("GarageAidUiName")
internal fun Modifier.uiName(name: String) = semantics { this[UiName] = name }

private val UiExplanation = SemanticsPropertyKey<String>("GarageAidUiExplanation")
private val UiIdentity = SemanticsPropertyKey<String>("GarageAidUiIdentity")
private val UiLocalConsent = SemanticsPropertyKey<Boolean>("GarageAidUiLocalConsent")
private val UiVinScan = SemanticsPropertyKey<Boolean>("GarageAidVinScan")
internal fun Modifier.uiVinScan() = semantics { this[UiVinScan] = true }
private data class UiNavigation(val destination: String, val explicit: Boolean, val safeLink: Boolean)
private val UiNavigationAction = SemanticsPropertyKey<UiNavigation>("GarageAidUiNavigation")
internal fun Modifier.uiNavigates(explicit: Boolean = false, destination: String = "", safeLink: Boolean = false) = semantics {
    this[UiNavigationAction] = UiNavigation(destination, explicit, safeLink)
}
internal fun Modifier.uiLink(name: String, explanation: String) =
    uiNavigates(safeLink = true).uiHelp(explanation, name = name)
internal fun Modifier.uiHelp(explanation: String, identity: String = "", localConsent: Boolean = false, name: String = "") = semantics {
    this[UiExplanation] = explanation
    if (name.isNotBlank()) contentDescription = name
    if (identity.isNotBlank()) this[UiIdentity] = identity
    if (localConsent) this[UiLocalConsent] = true
}

/** The composing workspace supplies its path even before the Activity resumes. */
internal val LocalUiBasePath = staticCompositionLocalOf { "/home" }

/** Identifies nested native pages without adding layout or assistant chrome. */
internal data class UiMountedPage(val path: String, val name: String, val description: String)

@Composable internal fun UiLocation(path: String, name: String, description: String) {
    val token = remember { Any() }
    DisposableEffect(path, name, description) {
        UiFilesystem.locations[token] = UiMountedPage(path, name, description)
        onDispose { UiFilesystem.locations.remove(token) }
    }
}

internal data class UiDynamicEntry(val id: String, val name: String, val description: String,
    val state: JSONObject = JSONObject(), val open: (() -> Unit)? = null)

/** Same collection and handlers used by the visible native page, never model-created rows. */
@Composable internal fun UiDynamicDirectory(path: String, name: String, description: String, entries: List<UiDynamicEntry>) {
    val token = remember { Any() }
    val latest = rememberUpdatedState(entries)
    DisposableEffect(path, name, description) {
        UiFilesystem.collections[token] = UiFilesystem.Collection(path, name, description) { latest.value }
        onDispose { UiFilesystem.collections.remove(token) }
    }
}

/** Native semantic actions are the single widget inventory, including lazy and popup content. */
internal object UiFilesystem {
    internal val locations = linkedMapOf<Any, UiMountedPage>()
    internal data class Collection(val path: String, val name: String, val description: String, val entries: () -> List<UiDynamicEntry>)
    internal val collections = linkedMapOf<Any, Collection>()
    private var activity = WeakReference<Activity>(null)
    private var owner = ""
    private var current: (() -> String)? = null
    private var open: ((UiPage) -> Unit)? = null
    private var epoch = UUID.randomUUID().toString()
    private var spotlight: AutoCloseable? = null
    var showSpotlight: ((View, () -> RectF?, String) -> AutoCloseable)? = null
    private data class ViewScope(val owner: String, val revision: Long, val phone: Boolean)
    private var rememberedScope: ViewScope? = null
    private var remembered = emptyMap<String, JSONObject>()
    private var mountedHost = WeakReference<Activity>(null)
    private var mountedScope: ViewScope? = null

    fun markMounted(host: Activity, account: String, revision: Long, phone: Boolean) {
        mountedHost = WeakReference(host)
        val scope = ViewScope(account, revision, phone)
        mountedScope = scope
        updateScope(scope)
    }

    private fun updateScope(scope: ViewScope) {
        if (rememberedScope == scope) return
        rememberedScope = scope
        remembered = emptyMap()
        epoch = UUID.randomUUID().toString()
        spotlight?.close()
        spotlight = null
    }
    private data class ActionIntent(val name: String, val request: String)
    private var actionIntent: ActionIntent? = null
    private var definitions: List<JSONObject>? = null
    private fun definitions(host: Activity): List<JSONObject> = definitions ?: host.assets.open("ui-catalog.json").bufferedReader().use { input ->
        val array = JSONObject(input.readText()).getJSONArray("definitions")
        (0 until array.length()).map(array::getJSONObject).also { definitions = it }
    }

    fun attach(host: Activity, account: String, path: () -> String, navigate: (UiPage) -> Unit) {
        if (activity.get() !== host || owner != account) epoch = UUID.randomUUID().toString()
        activity = WeakReference(host); owner = account; current = path; open = navigate
    }
    fun detach(host: Activity) {
        if (activity.get() !== host) return
        spotlight?.close(); spotlight = null
        activity.clear(); current = null; open = null; epoch = UUID.randomUUID().toString()
    }
    private fun mountedPages(view: AppView?, base: String) = locations.values.filter {
        (it.path == base || it.path.startsWith("$base/")) && AppViewPolicy.pathAllowed(view, it.path)
    }

    private fun path(view: AppView?): String {
        val base = current?.invoke() ?: return "/background"
        return mountedPages(view, base).maxByOrNull { it.path.count { c -> c == '/' } }?.path ?: base
    }
    fun summary(prefs: GarageAidPreferences): JSONObject {
        val view = prefs.appView
        val currentScope = activity.get()?.let { ViewScope(prefs.accountKey, prefs.appViewRevision, it.usesPhoneActivities()) }
        val currentPath = if (owner == prefs.accountKey && currentScope != null && mountedScope == currentScope &&
            activity.get() === mountedHost.get()) path(view) else "/background"
        return JSONObject().put("tool", "app.ui")
            .put("current_path", currentPath.takeIf { AppViewPolicy.pathAllowed(view, it) } ?: "/background")
            .put("roots", JSONArray(UiCatalog.available(view, currentScope?.phone == true).filter { it.path.count { c -> c == '/' } == 1 }.map { it.path }))
            .put("discovery", "list/read/search by name or description; open directories; point highlights; act clicks, edits or scrolls. Inspect before acting.")
    }

    private fun requireMounted(prefs: GarageAidPreferences): ViewScope {
        val host = activity.get() ?: error("Open GarageAid and rediscover the UI in the current app view.")
        val scope = ViewScope(prefs.accountKey, prefs.appViewRevision, host.usesPhoneActivities())
        updateScope(scope)
        check(owner == scope.owner && host === mountedHost.get() && mountedScope == scope) {
            "Open GarageAid and rediscover the UI in the current app view."
        }
        return scope
    }

    private data class Widget(val view: View, val node: SemanticsNode, val json: JSONObject, val secret: Boolean, val consent: Boolean, val vinScan: Boolean)
    private data class Snapshot(val path: String, val revision: String, val widgets: List<Widget>)
    private fun Activity.owns(view: View): Boolean {
        var context: Context? = view.context
        val seen = mutableSetOf<Context>()
        while (context != null && seen.add(context)) {
            if (context === this) return true
            context = (context as? ContextWrapper)?.baseContext
        }
        val token = window.decorView.applicationWindowToken
        return token != null && view.applicationWindowToken == token
    }
    private fun roots(host: Activity): List<ViewRootForTest> {
        val result = mutableListOf<ViewRootForTest>()
        fun visit(view: View) {
            if (!view.isShown) return
            if (view is ViewRootForTest) { result += view; return }
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        WindowInspector.getGlobalWindowViews().filter { host.owns(it) }.forEach(::visit)
        return result
    }
    private fun slug(value: String) = value.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}_-]+"), "-").trim('-').take(80).ifBlank { "widget" }
    private fun label(node: SemanticsNode): String {
        val c = node.config
        c.getOrNull(UiName)?.takeIf(String::isNotBlank)?.let { return it }
        c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" · ")?.takeIf(String::isNotBlank)?.let { return it }
        // Do not include the current editable value in the name or any ancestor label.
        if (c.contains(SemanticsProperties.Password)) return "Private field"
        c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf(String::isNotBlank)?.let { return it }
        return node.children.filterNot { it.config.contains(SemanticsProperties.EditableText) || it.config.contains(SemanticsProperties.Password) }
            .map(::label).filter(String::isNotBlank).take(4).joinToString(" · ").take(240)
    }
    private fun snapshot(prefs: GarageAidPreferences): Snapshot {
        val scope = requireMounted(prefs)
        val host = checkNotNull(activity.get()) { "Open GarageAid on your phone to inspect or use its UI." }
        val path = path(prefs.appView)
        check(AppViewPolicy.pathAllowed(prefs.appView, path)) { "The current screen is unavailable in this app view." }
        val widgets = mutableListOf<Widget>()
        // The topmost native window owns input. Covered controls are never actionable.
        val roots = roots(host)
        val root = roots.lastOrNull { it.view.hasWindowFocus() } ?: roots.lastOrNull()
        fun walk(node: SemanticsNode, hidden: Boolean = false, parentConsent: Boolean = false) {
            val c = node.config
            val secret = hidden || c.contains(SemanticsProperties.Password)
            val consent = parentConsent || c.getOrNull(UiLocalConsent) == true
            val type = when {
                c.contains(SemanticsActions.SetText) -> "field"
                c.contains(SemanticsProperties.ToggleableState) -> "switch"
                c.contains(SemanticsActions.SetProgress) -> "slider"
                c.contains(SemanticsActions.OnClick) -> if(c.contains(SemanticsProperties.Selected)) "choice" else "button"
                c.contains(SemanticsActions.ScrollBy) -> "scroll"
                c.contains(SemanticsActions.CustomActions) || c.contains(SemanticsActions.OnLongClick) -> "control"
                c.contains(SemanticsProperties.Text) || c.contains(SemanticsProperties.ContentDescription) -> "text"
                else -> ""
            }
            if (type.isNotEmpty() && !hidden && !c.contains(SemanticsProperties.InvisibleToUser)) {
                val name = label(node).ifBlank { if(type == "scroll") "Scroll page" else "$type ${node.id}" }.take(240)
                val key = c.getOrNull(UiIdentity)?.let(::slug)
                val identity = key?.takeUnless { candidate -> widgets.any { it.json.getString("path") == "$path/$candidate" } }
                    ?: "${key ?: slug(name)}~${node.id}"
                val actions = mutableListOf<String>()
                if(c.contains(SemanticsActions.OnClick)) actions += "click"
                if(c.contains(SemanticsActions.SetText)) actions += "set_text"
                if(c.contains(SemanticsActions.SetProgress)) actions += "set_value"
                if(c.contains(SemanticsActions.ScrollBy)) actions += "scroll"
                if(c.contains(SemanticsActions.OnLongClick)) actions += "long_click"
                if(c.contains(SemanticsActions.CustomActions)) actions += "custom"
                val private = secret
                val navigation = c.getOrNull(UiNavigationAction)?.safeLink == true || name in setOf("Back", "Close", "Cancel")
                val vinScan = c.getOrNull(UiVinScan) == true
                val local = consent || private || (!vinScan && !navigation && (path.startsWith("/setup") || path.contains("/vin-") || path.startsWith("/diagnostics/adapter") || Regex("\\b(confirm|delete|remove|reset|erase|grant|allow|permission|pair|send|upload|sync|record|capture|scan|take photo|start camera|start listening)\\b", RegexOption.IGNORE_CASE).containsMatchIn(name)))
                val explanation = c.getOrNull(UiExplanation)?.takeIf(String::isNotBlank) ?: when(type) {
                    "field" -> "Enter ${name.lowercase(Locale.ROOT)} in the current native form; this alone does not submit it."
                    "switch", "choice" -> "Choose ${name.lowercase(Locale.ROOT)} in the current native page."
                    "slider" -> "Adjust ${name.lowercase(Locale.ROOT)} within the native control's range."
                    "scroll" -> "Scroll this native page to discover additional controls and rows."
                    "button" -> "Use the native ‘$name’ action on this page."
                    else -> "Read the displayed $name."
                }
                val row = JSONObject().put("path", "$path/$identity").put("name", name.take(240)).put("type", type)
                    .put("description", explanation.take(600)).put("enabled", !c.contains(SemanticsProperties.Disabled))
                    .put("visible", !node.boundsInWindow.isEmpty)
                    .put("actions", JSONArray(actions)).put("requires_local_confirmation", local).put("private", private)
                    .put("requires_vin_scan_request", vinScan)
                c.getOrNull(SemanticsActions.CustomActions)?.let { custom -> row.put("custom_actions",JSONArray(custom.map { it.label })) }
                c.getOrNull(SemanticsProperties.StateDescription)?.let { if(!private) row.put("state", it.take(300)) }
                c.getOrNull(SemanticsProperties.Selected)?.let { row.put("selected", it) }
                c.getOrNull(SemanticsProperties.ToggleableState)?.let { if (!private) row.put("state", it.toString()) }
                c.getOrNull(SemanticsProperties.EditableText)?.let { if(!private) row.put("value", it.text.take(4000)) }
                c.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.let {
                    if (!private) row.put("value", it.current).put("minimum", it.range.start).put("maximum", it.range.endInclusive).put("steps", it.steps)
                }
                if (root != null) widgets += Widget(root.view, node, row, private, local, vinScan)
            }
            if (!secret && !c.contains(SemanticsProperties.InvisibleToUser)) node.children.forEach { walk(it, secret, consent) }
        }
        root?.semanticsOwner?.rootSemanticsNode?.let { walk(it) }
        // Read-only changing telemetry does not invalidate a button. Identity, state and editable values do.
        val structure = widgets.filter { it.json.getString("type") != "text" }.map { it.json.toString() }.joinToString()
        val collectionIdentity = collections.values.filter { AppViewPolicy.pathAllowed(prefs.appView, it.path) }.joinToString { collection -> collection.path + collection.entries().joinToString { it.id } }
        val revision = CarKnowledgeStore.sha("$scope|$epoch|$path|$structure|$collectionIdentity".toByteArray())
        remembered = (remembered + widgets.filter { !it.secret && it.json.getJSONArray("actions").length() > 0 }.associate { widget ->
            val metadata = JSONObject(widget.json.toString()).apply {
                remove("value"); remove("state"); remove("selected"); remove("visible"); remove("enabled")
                put("mounted", false).put("open_path", current?.invoke()).put("actions", JSONArray())
            }
            widget.json.getString("path") to metadata
        }).entries.toList().takeLast(2000).associate { it.toPair() }
        return Snapshot(path, revision, widgets)
    }
    private fun directory(path: String, name: String, description: String, mounted: Boolean = false, canOpen: Boolean = false) =
        JSONObject().put("path", path).put("name", name).put("type", "directory")
            .put("description", description).put("mounted", mounted).put("can_open", canOpen)

    private fun pageJson(page: UiPage, mounted: Boolean) =
        directory(page.path, page.name, page.description, mounted, page.route.isNotEmpty() || page.setting.isNotEmpty())

    private fun checkNavigation(prefs: GarageAidPreferences, userText: String, names: List<String>, explicit: Boolean = false) {
        check(!explicit && !WorkbenchFocus.context(prefs.accountKey).optBoolean("protected", true)
            || WorkbenchIntent.requestsNavigation(userText, names)) {
            "Ask the user before navigating to this screen."
        }
    }
    /** Recheck ordinary Activity routes even when a native handler lacks navigation semantics. */
    fun checkActionRoute(prefs: GarageAidPreferences, route: String) {
        val intent = actionIntent ?: return
        val page = UiCatalog.available(prefs.appView, activity.get()?.usesPhoneActivities() == true)
            .firstOrNull { it.route == route || it.setting == route }
        checkNavigation(prefs, intent.request, listOf(intent.name) + page?.let(UiCatalog::navigationNames).orEmpty(),
            explicit = route == "dialog" || route == "typing")
    }

    private fun highlight(widget: Widget) {
        spotlight?.close()
        val id = widget.node.id
        val root = widget.node.root
        spotlight = showSpotlight?.invoke(widget.view, {
            fun find(n: SemanticsNode): SemanticsNode? = if(n.id == id) n else n.children.firstNotNullOfOrNull(::find)
            root?.semanticsOwner?.rootSemanticsNode?.let(::find)?.boundsInWindow?.takeUnless { it.isEmpty }?.let {
                val position = IntArray(2); widget.view.getLocationInWindow(position)
                RectF(it.left-position[0],it.top-position[1],it.right-position[0],it.bottom-position[1])
            }
        }, widget.json.getString("name"))
    }

    suspend fun execute(prefs: GarageAidPreferences, args: JSONObject, userText: String,
        viewRevision: Long = prefs.appViewRevision): JSONObject = withContext(Dispatchers.Main.immediate) {
        check(prefs.aiAccess) { "AI assistance is not enabled for this account" }
        check(viewRevision == prefs.appViewRevision) { "The app view changed. Rediscover the UI before requesting another action." }
        val initialScope = requireMounted(prefs)
        val view = prefs.appView
        val operation = args.getString("operation")
        val requestedPath = args.getString("path").trimEnd('/').ifEmpty { "/" }
        val target = if (requestedPath == "/settings/recording-space") "/settings/app-storage" else requestedPath
        require(UiCatalog.validPath(target)) { "Use a full UI path without traversal or empty segments." }
        require(AppViewPolicy.pathAllowed(view, target)) { "This UI path is unavailable in the current app view." }
        val phone = initialScope.phone
        val pages = UiCatalog.available(view, phone)
        val base = current?.invoke()
        val availableCollections = collections.values.filter {
            it.path.startsWith("$base/") && AppViewPolicy.pathAllowed(view, it.path)
        }
        if (operation == "open") {
            val page = pages.firstOrNull { it.path == target }
            val dynamic = availableCollections.flatMap { collection -> collection.entries().map { "${collection.path}/${it.id}" to it } }.firstOrNull { it.first == target }?.second
            require(page != null && (page.route.isNotEmpty() || page.setting.isNotEmpty()) || dynamic?.open != null) { "List or search the UI to find an openable page." }
            val names = page?.let(UiCatalog::navigationNames) ?: listOfNotNull(dynamic?.name)
            if (!(target == "/cars" && WorkbenchIntent.authorizesVinScan(userText))) {
                checkNavigation(prefs, userText, names, explicit = target == "/library/conversation")
            }
            check(owner == prefs.accountKey && activity.get() != null) { "Open GarageAid on the phone first." }
            if (page == null) check(args.getString("revision") == snapshot(prefs).revision) {
                "The dynamic UI changed. Rediscover it before opening this entry."
            }
            epoch = UUID.randomUUID().toString()
            if (page != null) open?.invoke(page) ?: error("UI navigation is unavailable")
            else checkNotNull(dynamic?.open).invoke()
            fun reached(path: String) = path == target || path.startsWith("$target/")
            delay(80)
            for (attempt in 1..20) {
                if (reached(path(view))) break
                delay(25)
            }
            check(requireMounted(prefs) == initialScope) { "The app view changed. Rediscover its UI." }
            val now = snapshot(prefs)
            return@withContext JSONObject().put("path", target).put("opened", reached(now.path))
                .put("current_path", now.path).put("revision", now.revision).put("description", page?.description ?: dynamic!!.description)
        }
        val now = snapshot(prefs)
        val result = JSONObject().put("path", target).put("current_path", now.path).put("revision", now.revision)
        if (operation == "point" || operation == "act") {
            return@withContext interact(prefs, args, userText, viewRevision, now, result, target, operation, phone)
        }
        val static = definitions(checkNotNull(activity.get())).filter { entry ->
            entry.getString("family") == if (phone) "phone" else "tablet"
        }
        val availableDefinitions = static.filter { entry ->
            UiAvailability.valueOf(entry.getString("availability")).allows(view) &&
                AppViewPolicy.pathAllowed(view, entry.getString("open_path"))
        }
        val directories = pages.map { pageJson(it, now.path == it.path) }
        val mounted = mountedPages(view, current?.invoke() ?: now.path).map { page ->
            directory(page.path, page.name, page.description, now.path == page.path,
                directories.any { it.getString("path") == page.path && it.getBoolean("can_open") })
        }
        val dynamic = availableCollections.flatMap { collection ->
            listOf(directory(collection.path, collection.name, collection.description, mounted = true).put("dynamic", true)) +
                collection.entries().map { entry ->
                    val path = "${collection.path}/${entry.id}"
                    directory(path, entry.name, entry.description, now.path == path, entry.open != null)
                        .put("dynamic", true).put("context", entry.state)
                }
        }
        // Cold search can find a metric before its page is mounted. This is a definition,
        // never a claim that an ECU supports it or that a reading has been acquired.
        val metricDefinitions = listOf(JSONObject().put("path","/diagnostics/metrics/signals").put("name","Metric definitions")
            .put("type","directory").put("description","Search candidate metrics by name or PID. Inspect a session for support and exact ECU traces.")) + ObdPlan.metrics.map { metric ->
            JSONObject().put("path","/diagnostics/metrics/signals/${metric.request}").put("name",metric.name)
                .put("type","metric_definition").put("description","${metric.name}, PID ${metric.request}, in ${ObdMetricsModel.unit(metric.request)}. Open metrics and inspect the selected session for ECU-specific support and readings.")
                .put("request",metric.request).put("mounted",false).put("open_path","/diagnostics/metrics").put("availability","unknown_until_session_inspected")
        }
        val live = now.widgets.map { JSONObject(it.json.toString()).put("mounted", true) }
        val entries = linkedMapOf<String, JSONObject>()
        for (entry in dynamic + mounted + directories + live + metricDefinitions + availableDefinitions +
            if (operation == "search" || operation == "read") remembered.values else emptyList()) {
            entries.putIfAbsent(entry.getString("path"), entry)
        }
        // Every returned path can be reached through direct-child listings.
        for (entry in entries.values.toList()) {
            var parent = entry.getString("path").substringBeforeLast('/')
            while (parent.isNotEmpty() && parent !in entries) {
                val name = parent.substringAfterLast('/').replace('-', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
                entries[parent] = directory(parent, name, "Contains native UI entries. List its children to discover them.")
                parent = parent.substringBeforeLast('/')
            }
        }
        when (operation) {
            "list", "search" -> {
                val query = args.getString("query").trim()
                val by = args.getString("search_by")
                require(by in setOf("name", "description", "both"))
                require(target == "/" || entries[target]?.optString("type") == "directory") {
                    "UI directory not found. Search or list its parent directory."
                }
                val prefix = if (target == "/") "/" else "$target/"
                val matches = entries.values.filter { entry ->
                    val path = entry.getString("path")
                    path.startsWith(prefix) && (operation == "search" || !path.removePrefix(prefix).contains('/')) &&
                        (operation != "search" || UiCatalog.matches(entry.getString("name"), entry.getString("description"), query, by))
                }.sortedWith(compareBy<JSONObject> {
                    operation == "search" && by != "description" && !it.getString("name").equals(query, ignoreCase = true)
                }.thenBy {
                    when {
                        it.optBoolean("mounted") && it.optBoolean("visible") && (it.optJSONArray("actions")?.length() ?: 0) > 0 -> 0
                        it.optBoolean("can_open") || it.optBoolean("mounted") -> 1
                        it.optString("type") == "directory" -> 2
                        else -> 3
                    }
                })
                val offset = args.getString("cursor").ifEmpty { "0" }.toIntOrNull() ?: error("Invalid page cursor")
                require(offset >= 0)
                val limit = args.getInt("limit")
                require(limit in 1..50)
                val page = JSONArray()
                var bytes = 0
                for (entry in matches.drop(offset).take(limit)) {
                    bytes += entry.toString().toByteArray().size
                    if (bytes > 48_000 && page.length() > 0) break
                    page.put(entry)
                }
                val next = offset + page.length()
                result.put("entries", page).put("total", matches.size)
                    .put("next_cursor", if (next < matches.size) next.toString() else JSONObject.NULL)
            }
            "read" -> {
                val entry = if (target == "/") directory("/", "GarageAid UI", "Discover native pages, settings and widgets on demand.") else entries[target]
                result.put("entry", entry ?: error("UI path not found. Search or refresh its parent directory."))
            }
            else -> error("Unknown UI filesystem operation")
        }
        result
    }

    private suspend fun interact(prefs: GarageAidPreferences, args: JSONObject, userText: String,
        viewRevision: Long, now: Snapshot, result: JSONObject, target: String, operation: String, phone: Boolean): JSONObject {
        check(args.getString("revision") == now.revision) { "The UI changed. List or read it again before pointing or acting." }
        val host = checkNotNull(activity.get())
        if (target.contains("/definitions/")) definitions(host).firstOrNull { entry ->
            entry.getString("path") == target && entry.getString("family") == (if (phone) "phone" else "tablet")
        }?.takeIf { UiAvailability.valueOf(it.getString("availability")).allows(prefs.appView) }?.let { definition ->
            val openPath = definition.getString("open_path")
            val instructions = if (UiCatalog.available(prefs.appView, phone).any { it.path == openPath && (it.route.isNotEmpty() || it.setting.isNotEmpty()) }) {
                "Open its open_path, list that page, and use the returned mounted widget path."
            } else "Inspect the current native page for a mounted copy of this shared control."
            return result.put("highlighted",false).put("accepted",false).put("changed",false)
                .put("mounted",false).put("open_path",openPath)
                .put("message","This is a source definition. Nothing was highlighted or activated. $instructions")
        }
        val widget = requireNotNull(now.widgets.firstOrNull { it.json.getString("path") == target }) { "That widget is not on the current screen. Open its page and rediscover it." }
        check(widget.json.getBoolean("visible")) { "Scroll this page to bring the widget into view before pointing or acting." }
        if (operation == "point") {
            highlight(widget)
            return result.put("highlighted", true).put("changed", false)
                .put("description", widget.json.getString("description"))
        }
        check(widget.json.getBoolean("enabled")) { "This native control is disabled. Read its page for the reason." }
        val action = args.getString("action")
        check(action in widget.json.getJSONArray("actions").strings()) { "This widget does not support that action." }
        if (widget.secret || (widget.consent && action != "scroll")) {
            highlight(widget)
            return result.put("accepted", false).put("highlighted", true)
                .put("requires_local_confirmation", true).put("message", "Review and tap this control on the phone. No action or value change occurred.")
        }
        val c = widget.node.config
        val name = widget.json.getString("name")
        val navigation = c.getOrNull(UiNavigationAction)
        if (action != "scroll" && (navigation != null || name in setOf("Back", "Close", "Cancel", "Configuration"))) {
            val destination = navigation?.destination.orEmpty().ifBlank { name }
            val names = if (name == "Back") listOf(destination, "Up", "Go up") else listOf(destination)
            checkNavigation(prefs, userText, names, explicit = navigation?.explicit == true)
        }
        if (widget.vinScan) check(WorkbenchIntent.authorizesVinScan(userText)) { "Ask to scan the VIN before starting its camera." }
        val value = args.getString("value")
        highlight(widget)
        // Consume the UI revision before invoking a handler, including uncertain failures.
        epoch = UUID.randomUUID().toString()
        actionIntent = ActionIntent(name, userText)
        val accepted = try {
            when(action) {
                "click" -> c.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                "long_click" -> c.getOrNull(SemanticsActions.OnLongClick)?.action?.invoke()
                "custom" -> c.getOrNull(SemanticsActions.CustomActions)?.singleOrNull { it.label == value }?.action?.invoke()
                "set_text" -> { require(value.length <= 4000); c.getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString(value)) }
                "set_value" -> { val number = value.toFloat(); require(number.isFinite()); val range = requireNotNull(c.getOrNull(SemanticsProperties.ProgressBarRangeInfo)); require(number in range.range); c.getOrNull(SemanticsActions.SetProgress)?.action?.invoke(number) }
                "scroll" -> {
                    val bounds = widget.node.boundsInWindow
                    val (x, y) = when (value) {
                        "left" -> -bounds.width to 0f
                        "right" -> bounds.width to 0f
                        "up" -> 0f to -bounds.height
                        "down" -> 0f to bounds.height
                        else -> error("Use up, down, left, or right to scroll.")
                    }
                    c.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(x * 0.8f, y * 0.8f)
                }
                else -> error("Unknown UI action")
            }
        } finally {
            actionIntent = null
        }
        check(accepted == true) { "The widget did not accept that action. Refresh its page." }
        delay(80)
        val after = if (activity.get() === host && owner == prefs.accountKey && prefs.appViewRevision == viewRevision) snapshot(prefs) else null
        return result.put("accepted",true).put("highlighted",true).put("current_path",after?.path ?: "/background")
            .put("revision",after?.revision ?: JSONObject.NULL)
            .put("message",if(after == null) "The native action handed control to another screen. Wait for the user and rediscover the UI on return; do not repeat it." else "Native action accepted once. Inspect the resulting UI before claiming the task completed.")
    }
}
