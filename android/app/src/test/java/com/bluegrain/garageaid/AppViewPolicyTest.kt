package com.bluegrain.garageaid

import org.junit.Assert.assertEquals
import org.junit.Test

class AppViewPolicyTest {
    @Test fun historySkipsRoutesUnavailableAfterANativeRootOrViewChange() {
        val history = listOf("home", "diagnostics", "obd-bluetooth", "worklog", "settings-activities")
        assertEquals(4, AppViewPolicy.previousPage(AppView.WORKSHOP, phone = true, history))
        assertEquals(3, AppViewPolicy.previousPage(AppView.WORKSHOP, phone = false, history))
        assertEquals(1, AppViewPolicy.previousPage(AppView.PERSONAL, phone = false, history))
    }

    @Test fun activityRecordingRoutesAreAvailableAfterSwitchingToTheTabletRoot() {
        assertEquals("activity-metrics", AppViewPolicy.restoredRoute(AppView.PERSONAL, "activity-metrics", phone = false))
        assertEquals("video-status", AppViewPolicy.restoredRoute(AppView.PERSONAL, "video-status", phone = false))
    }
}
