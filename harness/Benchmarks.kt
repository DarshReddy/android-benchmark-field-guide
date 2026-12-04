@file:OptIn(ExperimentalMetricApi::class, ExperimentalMacrobenchmarkApi::class)

package com.example.benchmark

import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMacrobenchmarkApi
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.PowerMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.example.core.perf.TraceSections
import java.util.regex.Pattern
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Profiling suite for the `benchmarkRelease` variant (R8 on, profileable) on a PHYSICAL device that
 * already holds a signed-in session. Every journey past the launch needs one, and
 * `StartupMode.COLD` kills the process but keeps app data, so one sign-in serves the whole run.
 *
 * Compilation is NOT managed by the benchmark (`CompilationMode.Ignore`): below API 34 the library
 * can only reset a user-build device's compiled state by uninstalling and reinstalling the app,
 * which takes the signed-in session with it. Set the state by hand between passes and label the
 * pass with `-e compileState <label>` so the results stay attributable:
 *
 *   adb shell cmd package compile -f -m verify com.example.app         # no AOT, JIT only
 *   adb shell cmd package compile -f -m speed-profile com.example.app  # the baseline profile
 *
 * (`cmd package compile --reset` is refused on user builds, so `verify` is the "no AOT" state.)
 *
 * Run through `am instrument`, never Gradle's `connected*AndroidTest`, for the same reason: the
 * Gradle task uninstalls the target app when it finishes. `bench.sh` wraps all of this.
 *
 * Composition tracing (composable names as trace slices) is opt-in per run:
 * `-e androidx.benchmark.fullTracing.enable true`. Power rails (Pixel 6+): `-e powerMetrics true`.
 */
private const val STARTUP_ITERATIONS = 10

// 5 is enough for medians and for P90 on the smooth journeys. It is NOT enough to compare P99 on a
// noisy journey: two identical builds gave frame CPU P99 values about 10 ms apart. Raise it, or
// demand repeat runs, before you believe a P99 delta.
private const val JOURNEY_ITERATIONS = 5

/** Cold + warm launch: TTID/TTFD, memory, and how long each startup-sync step holds the run. */
@RunWith(Parameterized::class)
class StartupBenchmark(private val compilation: CompilationPass) {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun cold() = startup(StartupMode.COLD)

    @Test
    fun warm() = startup(StartupMode.WARM)

    private fun startup(mode: StartupMode) = rule.measureRepeated(
        packageName = targetAppId(),
        metrics = listOf(StartupTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Max)) +
            syncStepMetrics() +
            powerMetrics(),
        compilationMode = compilation.mode,
        startupMode = mode,
        iterations = STARTUP_ITERATIONS,
        setupBlock = {
            pressHome()
            // A scheduled job (an analytics upload service, for example) can start the process
            // again between the library's kill and its "not running" check. Kill again here.
            if (mode == StartupMode.COLD) killProcess()
        },
    ) {
        startActivityAndWait()
        // `startActivityAndWait` returns at the first frame. The blocking sync and Home's first
        // content frame come after it.
        awaitHome()
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun compilationPasses() = compilationPassesUnderTest()
    }
}

/** Fling jank on the list screens behind the bottom tabs. */
@RunWith(Parameterized::class)
class ListScrollBenchmark(private val compilation: CompilationPass) {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun home() = scrollJourney { }

    @Test
    fun library() = scrollJourney { tapTab("Library") }

    private fun scrollJourney(navigate: MacrobenchmarkScope.() -> Unit) = rule.measureRepeated(
        packageName = targetAppId(),
        metrics = listOf(FrameTimingMetric()) + powerMetrics(),
        compilationMode = compilation.mode,
        startupMode = StartupMode.WARM,
        iterations = JOURNEY_ITERATIONS,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            awaitHome()
            navigate()
        },
    ) {
        flingList()
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun compilationPasses() = compilationPassesUnderTest()
    }
}

/**
 * Deep-links straight into one article: the load pipeline (database read → decode → parse) as
 * trace sections, then fling jank across the reading surface. The article id is a run argument
 * because the content differs per environment.
 */
@RunWith(Parameterized::class)
class ReaderBenchmark(private val compilation: CompilationPass) {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun openAndRead() = rule.measureRepeated(
        packageName = targetAppId(),
        metrics = listOf(FrameTimingMetric()) + readerMetrics() + powerMetrics(),
        compilationMode = compilation.mode,
        // COLD: a VIEW intent into a live process goes to `onNewIntent`, which lands wherever the
        // previous iteration left the app rather than on the reader.
        startupMode = StartupMode.COLD,
        iterations = JOURNEY_ITERATIONS,
        setupBlock = {
            pressHome()
            killProcess() // see StartupBenchmark: a background job can start the process again
        },
    ) {
        openArticle()
        device.waitForIdle(10_000)
        flingList()
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun compilationPasses() = compilationPassesUnderTest()
    }
}

/**
 * Raising a quiz bottom sheet over the reader, and moving around inside it.
 *
 * NOTHING here taps an answer, and that is a correctness rule, not caution. Answering writes a real
 * attempt for the signed-in account, and the question opens already answered from then on. An
 * iteration that answered would measure a different screen from the one before it, so the journey
 * would stop being comparable to itself. Measuring the answer reveal needs a throwaway account.
 */
@RunWith(Parameterized::class)
class QuizSheetBenchmark(private val compilation: CompilationPass) {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun openAndPage() = rule.measureRepeated(
        packageName = targetAppId(),
        metrics = listOf(FrameTimingMetric()) + powerMetrics(),
        compilationMode = compilation.mode,
        // NO `startupMode`: a startup mode resets the process or the activity BETWEEN the setup and
        // measure blocks, which would throw away the article this journey needs already open. The
        // process state is set here instead: killed by hand, so that the VIEW intent starts a fresh
        // task (a live process routes it to `onNewIntent`).
        startupMode = null,
        iterations = JOURNEY_ITERATIONS,
        setupBlock = {
            pressHome()
            killProcess()
            openArticle()
            awaitQuizTab()
        },
    ) {
        openQuizSheet()
        repeat(PAGES_FORWARD) { tapByDesc("Next question") }
        jumpToAnotherQuestion()
        tapByDesc("Close quiz")
        device.waitForIdle(3_000)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun compilationPasses() = compilationPassesUnderTest()
    }
}

/** The device's current compiled state, named by the runner argument so it shows in the test id. */
class CompilationPass(private val label: String) {
    val mode: CompilationMode = CompilationMode.Ignore()
    override fun toString(): String = label
}

private fun compilationPassesUnderTest(): List<CompilationPass> = listOf(
    CompilationPass(
        InstrumentationRegistry.getArguments().getString("compileState")?.takeIf { it.isNotBlank() }
            ?: "as-installed",
    ),
)

/**
 * Rail-level energy per category (`energy*Uws`), opt-in with `-e powerMetrics true`. Only Pixel 6+
 * exposes the on-device power rails the metric reads. Anywhere else the request is dropped with a
 * warning, so one script flag serves every device.
 */
private fun powerMetrics(): List<Metric> {
    val args = InstrumentationRegistry.getArguments()
    if (args.getString("powerMetrics")?.toBoolean() != true) return emptyList()
    // The library's support check reads the rails' sysfs node as the shell user, which newer user
    // builds deny, although Perfetto's own probe (which the metric uses) reads them fine.
    // `-e powerMetricsForce true` trusts the caller's knowledge of the device over that check.
    val force = args.getString("powerMetricsForce")?.toBoolean() ?: false
    if (!force && !PowerMetric.deviceSupportsHighPrecisionTracking()) {
        Log.w("Benchmarks", "powerMetrics requested but this device has no high-precision power rails; skipping")
        return emptyList()
    }
    return listOf(PowerMetric(PowerMetric.Type.Energy()))
}

/** Home's tab label is the first anchor a signed-in launch reaches. */
internal fun MacrobenchmarkScope.awaitHome() {
    if (!device.wait(Until.hasObject(By.text("Home")), 15_000)) {
        // A system tip can sit over the app (Samsung shows "Circle to Search" after the Home press
        // that starts every iteration). One Back clears it without leaving the app.
        device.pressBack()
        check(device.wait(Until.hasObject(By.text("Home")), 5_000)) {
            "Home never appeared — is a session signed in on this device?"
        }
    }
    device.waitForIdle(5_000)
}

internal fun MacrobenchmarkScope.tapTab(label: String) {
    device.findObject(By.text(label)).click()
    device.waitForIdle(5_000)
}

/**
 * Flings the screen's main list down then back. The gesture margin keeps the fling off the system
 * navigation bar. The list is looked up per fling: a lazy list's accessibility node is replaced as
 * its content recomposes, so a handle held across flings goes stale.
 */
internal fun MacrobenchmarkScope.flingList() {
    repeat(2) { fling(Direction.DOWN) }
    repeat(2) { fling(Direction.UP) }
    device.waitForIdle(3_000)
}

private fun MacrobenchmarkScope.fling(direction: Direction) {
    repeat(5) {
        try {
            scrollable().fling(direction)
            return
        } catch (_: StaleObjectException) {
            device.waitForIdle(1_000)
        }
    }
    error("List kept going stale across 5 fling attempts")
}

/**
 * The largest scrollable node: tables inside the reader scroll sideways inside the list that
 * scrolls down. Retried, because a node captured during recomposition is stale by the time its
 * bounds are read.
 */
internal fun MacrobenchmarkScope.scrollable(): UiObject2 {
    // An assumption, not a failure: a short account on a tall screen has nothing to fling, and a
    // frame metric over no scroll is noise reported as a number.
    // 5 s was too short on a slow phone right after a fresh sign-in (a false skip); 10 s is safer.
    Assume.assumeTrue(
        "No scrollable list on screen — the content fits the display, nothing to fling",
        device.wait(Until.hasObject(By.scrollable(true)), 10_000),
    )
    var lastStale: StaleObjectException? = null
    repeat(5) {
        try {
            return device.findObjects(By.scrollable(true))
                .maxBy { it.visibleBounds.width() * it.visibleBounds.height() }
                .apply { setGestureMargin(device.displayWidth / 5) }
        } catch (e: StaleObjectException) {
            lastStale = e
            device.waitForIdle(1_000)
        }
    }
    throw checkNotNull(lastStale)
}

private const val PAGES_FORWARD = 3

private fun MacrobenchmarkScope.openArticle() {
    val uri = Uri.parse("example://app/article/${articleId()}")
    startActivityAndWait(Intent(Intent.ACTION_VIEW, uri).setPackage(packageName))
}

/** An assumption, not a failure: an article with no questions has no quiz tab to open. */
internal fun MacrobenchmarkScope.awaitQuizTab() {
    Assume.assumeTrue(
        "No quiz tab on this article — there is no sheet to open",
        device.wait(Until.hasObject(By.text("Quiz")), 20_000),
    )
    device.waitForIdle(5_000)
}

/**
 * Waits on the question COUNTER, not on the sheet's container. The sheet is on screen, and
 * animating, before a question body has composed into it, so a container match would start the
 * journey while it measures an empty sheet.
 */
internal fun MacrobenchmarkScope.openQuizSheet() {
    device.findObject(By.text("Quiz")).click()
    check(device.wait(Until.hasObject(By.desc(QUESTION_COUNTER)), 15_000)) {
        "Quiz sheet never showed a question"
    }
    device.waitForIdle(5_000)
}

internal fun MacrobenchmarkScope.tapByDesc(description: String) {
    device.findObject(By.desc(description)).click()
    device.waitForIdle(3_000)
}

/** Taps a question number in the sheet's rail that is not the current one. */
internal fun MacrobenchmarkScope.jumpToAnotherQuestion() {
    val number = device.findObjects(By.desc(RAIL_QUESTION_NUMBER)).firstOrNull { !it.isSelected }
    if (number == null) {
        Log.w("Benchmarks", "no other question in the rail; skipping the jump")
        return
    }
    number.click()
    device.waitForIdle(5_000)
}

internal val QUESTION_COUNTER: Pattern = Pattern.compile("Question \\d+ of \\d+")
private val RAIL_QUESTION_NUMBER: Pattern = Pattern.compile("Question \\d+")

private fun articleId(): String =
    InstrumentationRegistry.getArguments().getString("articleId")?.takeIf { it.isNotBlank() }
        ?: error("articleId missing — pass -e articleId <id>")

internal fun targetAppId(): String =
    InstrumentationRegistry.getArguments().getString("targetAppId")
        ?: error("targetAppId missing")

/**
 * Trace sections read back through the SAME constants the app emits. Rename a slice and this module
 * stops compiling, instead of quietly reporting nothing. A section that does not run in a pass has
 * no slice, which `TraceSectionMetric` reports as absent rather than as a failure.
 */
private fun syncStepMetrics(): List<Metric> = TraceSections.SYNC_STEPS.map { step ->
    TraceSectionMetric(TraceSections.syncStep(step), targetPackageOnly = true)
}

private fun readerMetrics(): List<Metric> = listOf(
    TraceSectionMetric(TraceSections.READER_LOAD, targetPackageOnly = true),
    TraceSectionMetric(TraceSections.READER_PARSE, targetPackageOnly = true),
)
