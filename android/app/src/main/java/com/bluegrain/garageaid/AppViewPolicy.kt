package com.bluegrain.garageaid

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal enum class UiAvailability {
    EVERY_VIEW, WORKSHOP_ONLY;

    fun allows(view: AppView?) = this == EVERY_VIEW || view == AppView.WORKSHOP
}

@Target(AnnotationTarget.FUNCTION)
internal annotation class AvailableIn(val availability: UiAvailability)

internal object AppViewPolicy {
    private val workshopRoutes = setOf("clients", "worklog", "adapters", "tools")
    private val workshopPaths = setOf("/clients", "/worklog", "/adapters", "/diagnostics/adapter/registered")
    private val phoneRoutes = setOf("video-status", "activity-metrics", "obd-bluetooth", "settings-activities")
    private val navigation = setOf(
        "home", "vehicles", "diagnostics", "metrics", "saved-scans", "obd-connection",
        "library", "sessions", "capture", "configuration", "clients", "worklog", "tools",
    )

    private val _changes = MutableStateFlow(0L)
    val changes = _changes.asStateFlow()
    fun changed() = _changes.update { it + 1 }

    fun routeAllowed(view: AppView?, route: String) =
        availability(route.substringBefore('/').substringBefore(':') in workshopRoutes).allows(view)

    fun restoredRoute(view: AppView?, route: String?, phone: Boolean): String = when {
        route == "adapters" -> if (routeAllowed(view, route)) "obd-connection" else "diagnostics"
        route == null || route == "media" || !routeAllowed(view, route) -> "home"
        !phone && route in phoneRoutes ->
            workspaceParent(route) ?: "home"
        else -> route
    }

    fun previousPage(view: AppView?, phone: Boolean, history: List<String>) =
        history.indexOfLast { routeAllowed(view, it) && (phone || it !in phoneRoutes) }

    fun pathAllowed(view: AppView?, path: String) =
        availability(workshopPaths.any { path == it || path.startsWith("$it/") }).allows(view)

    fun destinations(view: AppView?) = navigation.filter { routeAllowed(view, it) }
    fun toolAllowed(view: AppView?, name: String) = availability(name == "workshop.query").allows(view)

    private fun availability(workshopOnly: Boolean) =
        if (workshopOnly) UiAvailability.WORKSHOP_ONLY else UiAvailability.EVERY_VIEW
}
