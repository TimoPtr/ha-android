package io.homeassistant.companion.android.benchmark

import android.content.Intent
import android.net.Uri
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val TARGET_PACKAGE = "io.homeassistant.companion.android.minimal"

/** Long dashboard of static cards, the server must provide it. */
private const val DASHBOARD_LINK = "homeassistant://navigate/bench-long/long"
private const val FIRST_CARD = "Benchmark card 1"

private const val ITERATIONS = 10
private const val PAGE_TIMEOUT_MS = 30_000L

/** Lets the frontend finish its own work after the first card shows. */
private const val SETTLE_MS = 3_000L
private const val FLINGS = 5
private const val FLING_STEPS = 12
private const val FLING_PAUSE_MS = 700L

/**
 * Compares both paths of the frontend screen on the same build.
 *
 * Needs the app built with `-Pbenchmark`, already connected to a server.
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class FrontendBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun startupAndroidView() = startup(useWebSurface = false)

    @Test
    fun startupWebSurface() = startup(useWebSurface = true)

    @Test
    fun scrollAndroidView() = scroll(useWebSurface = false)

    @Test
    fun scrollWebSurface() = scroll(useWebSurface = true)

    private fun startup(useWebSurface: Boolean) = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Full(),
        startupMode = StartupMode.COLD,
        iterations = ITERATIONS,
        setupBlock = {
            selectPath(useWebSurface)
            pressHome()
        },
    ) {
        openDashboard()
    }

    private fun scroll(useWebSurface: Boolean) = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(
            FrameTimingMetric(),
            TraceSectionMetric("Record View#draw()", TraceSectionMetric.Mode.Sum),
            TraceSectionMetric("AndroidOwner:measureAndLayout", TraceSectionMetric.Mode.Sum),
        ),
        compilationMode = CompilationMode.Full(),
        iterations = ITERATIONS,
        setupBlock = {
            killProcess()
            selectPath(useWebSurface)
            openDashboard()
            Thread.sleep(SETTLE_MS)
        },
    ) {
        repeat(FLINGS) { fling(up = true) }
        repeat(FLINGS) { fling(up = false) }
    }

    /** Read by the app when its process starts. */
    private fun MacrobenchmarkScope.selectPath(useWebSurface: Boolean) {
        device.executeShellCommand("setprop log.tag.HAWebSurface ${if (useWebSurface) "INFO" else "ERROR"}")
    }

    private fun MacrobenchmarkScope.openDashboard() {
        startActivityAndWait(Intent(Intent.ACTION_VIEW, Uri.parse(DASHBOARD_LINK)).setPackage(packageName))
        check(device.wait(Until.hasObject(By.textContains(FIRST_CARD)), PAGE_TIMEOUT_MS)) {
            "The dashboard did not show"
        }
    }

    private fun MacrobenchmarkScope.fling(up: Boolean) {
        val x = device.displayWidth / 2
        val low = device.displayHeight * 3 / 4
        val high = device.displayHeight / 4
        device.swipe(x, if (up) low else high, x, if (up) high else low, FLING_STEPS)
        Thread.sleep(FLING_PAUSE_MS)
    }
}
