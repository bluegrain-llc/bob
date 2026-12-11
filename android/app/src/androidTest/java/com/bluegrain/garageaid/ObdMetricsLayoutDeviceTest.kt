package com.bluegrain.garageaid

import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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

    private fun assertTextFits() {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes().forEach { node ->
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                // Native paragraph dimensions can exceed their rounded pixel size by a fraction of a pixel.
                val clipped = layouts.filter { layout ->
                    layout.multiParagraph.didExceedMaxLines || (0 until layout.lineCount).any { line ->
                        layout.isLineEllipsized(line) || layout.getLineRight(line) - layout.getLineLeft(line) > layout.size.width + 1f ||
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
                GarageAidTheme(appearance) { Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())) {
                        Column(Modifier.requiredWidth(width.dp)) {
                            MetricWidget(ObdMetricTrace(request, "7E8"), rows, emptyMap(), null, held, historical, graph,
                                setGraph = {}, open = {}, onSelect = {}, arrangement = null)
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
                assertTextFits()
                if (testRequest == "010C" && name == "several" && testWidth == 400 && testScale == 1f) capture(if (showGraph) "graph-data" else "current-data")
            }
            compose.runOnIdle { rows = listOf(warning); held = true; historical = true }
            assertEquals("Held historical data: width=$testWidth font=$testScale graph=$showGraph", expected, widget.fetchSemanticsNode().size)
            assertTextFits()
        }
        }
    }

    @Test fun metricTypesUseFullWidthDiagnosticRowsWithScalableLabels() {
        var page by mutableStateOf(ObdMetricPage.SELECTED)
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                GarageAidTheme(appearance) { Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp)) {
                        MetricNavigation(page, { page = it }, null)
                    }
                } }
            }
        }
        capture("metric-type-buttons")
        val rowWidth = compose.onNodeWithText("Selected metrics").fetchSemanticsNode().size.width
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
