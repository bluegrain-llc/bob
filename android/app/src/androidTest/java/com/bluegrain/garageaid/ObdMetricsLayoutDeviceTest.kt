package com.bluegrain.garageaid
import com.bluegrain.garageaid.ui.phone.GarageAidTheme as PhoneTheme
import com.bluegrain.garageaid.ui.phone.GarageAidIconButton as PhoneIconButton
import com.bluegrain.garageaid.ui.phone.MetricNavigation as PhoneMetricNavigation
import com.bluegrain.garageaid.ui.phone.MetricWidget as PhoneMetricWidget
import com.bluegrain.garageaid.ui.tablet.GarageAidTheme as TabletTheme
import com.bluegrain.garageaid.ui.tablet.GarageAidIconButton as TabletIconButton
import com.bluegrain.garageaid.ui.tablet.MetricNavigation as TabletMetricNavigation
import com.bluegrain.garageaid.ui.tablet.MetricWidget as TabletMetricWidget

import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant

/** Standalone Compose content: no account changes, saved-data cleanup, or acquisition. */
class ObdMetricsLayoutDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val appearance get() = InstrumentationRegistry.getArguments().getString("metricsAppearance") ?: "light"

    @Composable private fun FixtureTheme(content: @Composable () -> Unit) {
        if (LocalConfiguration.current.smallestScreenWidthDp < TABLET_MIN_WIDTH_DP) PhoneTheme(appearance, content)
        else TabletTheme(appearance, content)
    }

    @Composable private fun FixtureMetric(
        trace: ObdMetricTrace, rows: List<JSONObject>, held: Boolean, historical: Boolean,
        graph: Boolean, setGraph: (Boolean) -> Unit, arrange: Boolean = false, onSelect: (Long) -> Unit = {},
    ) {
        if (LocalConfiguration.current.smallestScreenWidthDp < TABLET_MIN_WIDTH_DP) {
            PhoneMetricWidget(trace, rows, emptyMap(), null, held, historical, graph, setGraph, {}, onSelect,
                arrangement = if (arrange) {{ PhoneIconButton(R.drawable.ui_metrics_drag, "Arrange", {}) }} else null,
                showEcu = arrange)
        } else {
            TabletMetricWidget(trace, rows, emptyMap(), null, held, historical, graph, setGraph, {}, onSelect,
                arrangement = if (arrange) {{ TabletIconButton(R.drawable.ui_metrics_drag, "Arrange", {}) }} else null,
                showEcu = arrange)
        }
    }

    @Before fun emulatorOnly() {
        assumeTrue("Run layout fixtures only on an emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "metrics-layout-review").apply { mkdirs() }
        instrumentation.waitForIdleSync()
        val device = UiDevice.getInstance(instrumentation)
        device.waitForIdle(1000)
        SystemClock.sleep(250)
        check(device.takeScreenshot(File(directory, "$appearance-$name.png")))
    }

    private fun assertTextFits(ellipsizedTitle: String? = null) {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes().forEach { node ->
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                // Native paragraph dimensions can exceed their rounded pixel size by a fraction of a pixel.
                val clipped = layouts.filter { layout ->
                    val truncated = layout.multiParagraph.didExceedMaxLines || (0 until layout.lineCount).any(layout::isLineEllipsized)
                    (truncated && layout.layoutInput.text.text != ellipsizedTitle) || (0 until layout.lineCount).any { line ->
                        layout.getLineRight(line) - layout.getLineLeft(line) > layout.size.width + 1f ||
                            layout.getLineBottom(line) > layout.size.height + 1f
                    }
                }
                assertFalse("Metric text must fit its reserved space: " + clipped.joinToString {
                    "${it.layoutInput.text.text} size=${it.size} constraints=${it.layoutInput.constraints} lines=${it.lineCount}"
                }, clipped.isNotEmpty())
            }
    }

    @Test fun widgetSizeStaysConstantAcrossDataStatesAtEachWidthAndFontScale() {
        var rows by mutableStateOf(emptyList<JSONObject>())
        var held by mutableStateOf(false)
        var historical by mutableStateOf(false)
        var graph by mutableStateOf(false)
        var width by mutableStateOf(320)
        var fontScale by mutableStateOf(1f)
        var request by mutableStateOf("010C")
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                FixtureTheme { Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())) {
                        Column(Modifier.requiredWidth(width.dp)) {
                            FixtureMetric(ObdMetricTrace(request, "7E8"), rows, held, historical, graph, setGraph = {})
                        }
                    }
                } }
            }
        }
        for (testRequest in listOf("010C", "0123", "0107")) {
        val trace = ObdMetricTrace(testRequest, "7E8")
        val widget = compose.onNodeWithContentDescription("Metric widget ${trace.name} ECU 7E8", useUnmergedTree = true)
        val first = sample(1, 1200.0, testRequest)
        val second = sample(2, 2200.0, testRequest)
        val missing = sample(3, null, testRequest)
        val warning = sample(4, 655350.0, testRequest).apply {
            getJSONObject("reading").put("source_review_required", true).put("status", "outside_source_encoding_range")
        }
        val gap = JSONObject().put("seq", 5).put("status", "connection_gap").put("observed_at", Instant.now().toString())
        for (testWidth in listOf(280, 400, 720)) for (testScale in listOf(1f, 1.3f, 2f)) for (showGraph in listOf(false, true)) {
            compose.runOnIdle {
                width = testWidth; fontScale = testScale; graph = showGraph; request = testRequest
                rows = emptyList(); held = false; historical = false
            }
            val expected = widget.fetchSemanticsNode().size
            if (testRequest == "010C" && testWidth == 400 && testScale == 1f) capture(if (showGraph) "graph-empty" else "current-empty")
            for ((name, samples) in listOf("one" to listOf(first), "several" to listOf(first, second),
                "missing" to listOf(first, second, missing), "warning" to listOf(warning), "gap" to listOf(first, gap))) {
                compose.runOnIdle { rows = samples }
                assertEquals("$name: width=$testWidth font=$testScale graph=$showGraph", expected, widget.fetchSemanticsNode().size)
                assertTextFits(trace.name)
                if (testRequest == "010C" && name == "several" && testWidth == 400 && testScale == 1f) capture(if (showGraph) "graph-data" else "current-data")
            }
            compose.runOnIdle { rows = listOf(warning); held = true; historical = true }
            assertEquals("Held historical data: width=$testWidth font=$testScale graph=$showGraph", expected, widget.fetchSemanticsNode().size)
            assertTextFits(trace.name)
        }
        }
    }

    @Test fun metricHeaderKeepsUnitBetweenHelpAndDisplayMode() {
        val trace = ObdMetricTrace("0107", "7E8")
        val readings = listOf(sample(1, 2.0, trace.request), sample(2, 3.5, trace.request))
        var fontScale by mutableStateOf(1f)
        var width by mutableStateOf(400.dp)
        var graph by mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                FixtureTheme { Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
                        Column(Modifier.requiredWidth(width)) {
                            FixtureMetric(trace, readings, false, false, graph, { graph = it }, arrange = true)
                        }
                    }
                } }
            }
        }
        val title = compose.onNodeWithContentDescription("Inspect ${trace.name} ECU 7E8")
        val help = compose.onNodeWithContentDescription("Graph help for ${trace.name}")
        val unit = compose.onNodeWithContentDescription("Unit: %", useUnmergedTree = true)
        val toggle = compose.onNodeWithContentDescription("Display mode for ${trace.name} ECU 7E8")
        fun assertHeader() {
            val (name, question, badge, mode) = listOf(title, help, unit, toggle).map { it.fetchSemanticsNode().boundsInRoot }
            assertTrue(name.right <= question.left && question.right <= badge.left && badge.right <= mode.left)
            assertEquals(name.center.y, question.center.y, 1f)
            assertEquals(question.center.y, badge.center.y, 1f)
            assertEquals(badge.center.y, mode.center.y, 1f)
            compose.onAllNodes(isToggleable()).assertCountEquals(1)
        }
        assertHeader()
        toggle.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithContentDescription("${trace.name} time graph", substring = true).assertIsDisplayed()
        capture("header-graph")
        help.performClick()
        compose.onNodeWithText("Dots are recorded values.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        toggle.performClick().assertIsOff()
        capture("header-current")
        compose.runOnIdle { fontScale = 2f; width = 280.dp }
        assertHeader()
        toggle.performClick().assertIsOn()
        assertHeader()
        capture("header-narrow-large-text")
    }

    @Test fun graphAccessibilityUsesObservationTimeWhenTheClockMovesBack() {
        val trace = ObdMetricTrace("0107", "7E8")
        val readings = listOf(
            sample(1, 2.0, trace.request).put("observed_at", "2026-01-01T12:00:10Z"),
            sample(2, 3.5, trace.request).put("observed_at", "2026-01-01T12:00:00Z"),
        )
        val selections = mutableListOf<Long>()
        compose.setContent {
            FixtureTheme {
                FixtureMetric(trace, readings, false, false, true, {}, onSelect = { selections.add(it) })
            }
        }
        val plot = compose.onNodeWithContentDescription("${trace.name} time graph", substring = true)
        val actions = plot.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle {
            for (label in listOf("Inspect earliest sample", "Inspect latest sample")) {
                assertTrue(actions.single { it.label == label }.action())
            }
            assertEquals(listOf(2L, 1L), selections)
        }
    }

    @Test fun metricTypesUseFullWidthDiagnosticRowsWithScalableLabels() {
        var page by mutableStateOf(ObdMetricPage.WARMUP)
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                FixtureTheme { Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp)) {
                        if (LocalConfiguration.current.smallestScreenWidthDp < TABLET_MIN_WIDTH_DP)
                            PhoneMetricNavigation(page) { page = it }
                        else TabletMetricNavigation(page) { page = it }
                    }
                } }
            }
        }
        capture("metric-type-buttons")
        val rowWidth = compose.onNodeWithText("Warm-up").fetchSemanticsNode().size.width
        for (scale in listOf(1f, 1.3f, 2f)) {
            compose.runOnIdle { fontScale = scale }
            ObdMetricPage.entries.forEach { option ->
                val row = compose.onNodeWithText(option.label)
                row.performScrollTo().performClick().assertIsSelected().assertHeightIsAtLeast(80.dp)
                assertEquals("Metric types use full-width Diagnostics rows", rowWidth, row.fetchSemanticsNode().size.width)
                compose.runOnIdle { assertEquals(option, page) }
                assertTextFits()
            }
            compose.onNodeWithText("History").assertDoesNotExist()
            compose.onNodeWithText("Live").assertDoesNotExist()
        }
        capture("metric-type-buttons-large-text")
    }

    private fun sample(seq: Long, value: Double?, request: String) = JSONObject().put("request", request).put("ecu", "7E8")
        .put("seq", seq).put("segment", 1).put("observed_at", Instant.now().minusSeconds(60 - seq).toString())
        .put("reading", JSONObject().put("value", value ?: JSONObject.NULL).put("status", if(value == null) "source_null" else "decoded"))
}
