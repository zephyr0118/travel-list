package com.example.tripexecutor

import android.os.*
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import android.view.Window
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.ui.MainViewModel
import com.example.tripexecutor.ui.JourneyTrace
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.*

// Compose's virtual test clock can dispatch an entire gesture between
// two vsyncs. Pace a second set of gestures by real uptime in the test
// Activity itself, never via a device-wide input command.
internal fun dragWithinTestWindow(
    activity: MainActivity, start: Offset, end: Offset, duration: Long, hold: Long = 70L,
    held: ((Long) -> Unit)? = null,
) {
    val window = activity.window
    val down = SystemClock.uptimeMillis()
    fun dispatch(action: Int, at: Offset) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                window.decorView.dispatchTouchEvent(event)
            } finally { event.recycle() }
        }
    }
    dispatch(MotionEvent.ACTION_DOWN, start)
    while (true) {
        SystemClock.sleep(15)
        val t = ((SystemClock.uptimeMillis() - down) / duration.toFloat()).coerceIn(0f, 1f)
        dispatch(MotionEvent.ACTION_MOVE, start + (end - start) * t)
        if (t >= 1f) break
    }
    try {
        if (held == null) SystemClock.sleep(hold) else held(hold)
    } finally {
        dispatch(MotionEvent.ACTION_UP, end)
    }
}

/** Repeated opt-in measurements. Numbers describe this emulator and build only. */
class JourneyPerformance70Test {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private data class Sample(val phase: String, val stages: List<Long>, val missed: Int)

    private fun drag(start: Offset, end: Offset, duration: Long) {
        dragWithinTestWindow(rule.activity, start, end, duration)
        rule.waitForIdle()
    }

    @Test fun repeatedTripsAndDrawers() {
        val args = InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("scale70") == "yes")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug") && Build.MODEL.contains("sdk", true))
        val vm = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        val days = (1..18).map { day ->
            ParsedDay(day, items = (1..30).map { index ->
                if (day == 1 && index < 4) {
                    val label = listOf("南京博物院", "玄武湖", "南京总统府")[index - 1]
                    ParsedItem(label, city = "南京", startTime = listOf("09:00", "11:00", "13:00")[index - 1],
                        durationMinutes = 75, subtype = if (index == 1) "museum" else "stroll",
                        notes = "沿人行道前往下一处。")
                } else {
                    ParsedItem("演练站点 $day / $index", durationMinutes = 20,
                        notes = if (index % 4 == 0) "慢走，核对出入口和下一站位置。".repeat(7) else "留意入口。")
                }
            })
        }
        val begin = SystemClock.elapsedRealtime()
        val book = runBlocking {
            vm.store.read(vm.repo.importItinerary(StructuredItinerary(tripName = "行程性能演练", days = days)))
        }
        val load = SystemClock.elapsedRealtime() - begin
        check(book.items.size == 540)
        val thread = HandlerThread("JourneyPerformance70").apply { start() }
        val rows = ConcurrentLinkedQueue<Sample>()
        val phase = AtomicReference("idle")
        val stages = listOf(FrameMetrics.TOTAL_DURATION, FrameMetrics.UNKNOWN_DELAY_DURATION,
            FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION,
            FrameMetrics.LAYOUT_MEASURE_DURATION, FrameMetrics.DRAW_DURATION,
            FrameMetrics.SYNC_DURATION, FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION)
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, missed ->
            val current = phase.get()
            if (current != "idle" && metrics.getMetric(FrameMetrics.TOTAL_DURATION) > 0L) {
                rows += Sample(current, stages.map { metrics.getMetric(it) }, missed)
            }
        }
        val window = rule.activity.window
        fun report(name: String, exercise: () -> Unit) {
            rule.waitForIdle()
            phase.set(name)
            try {
                exercise()
                rule.waitForIdle()
            } finally {
                phase.set("idle")
            }
        }
        val trace = ConcurrentLinkedQueue<Triple<String, String, Long>>()
        rule.runOnIdle { window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
        JourneyTrace.subscriber = { event, nanos ->
            trace += Triple(phase.get(), event, nanos)
        }
        try {
            rule.runOnIdle {
                vm.choose(book.trip.id)
                vm.select(book.days.first().id)
                vm.go("日程", true)
            }
            rule.waitUntil(20_000) { vm.book.value?.trip?.id == book.trip.id }
            val stream = rule.onNodeWithTag("journey-stream")
            val tabs = rule.onNodeWithTag("trip-tabs")
            stream.assertIsDisplayed()
            stream.performTouchInput { swipeUp(durationMillis = 520) }
            stream.performScrollToIndex(0)
            report("list") {
                repeat(10) {
                    stream.performTouchInput { swipeUp(durationMillis = 600) }
                    rule.waitForIdle()
                }
            }
            stream.performScrollToIndex(0)
            val first = rule.onNodeWithTag("station:" + book.on(book.days.first().id).first().id)
            val original = first.fetchSemanticsNode().boundsInRoot
            report("list-paced") {
                repeat(5) {
                    val box = stream.fetchSemanticsNode().boundsInRoot
                    val dy = Offset(0f, box.height * .24f)
                    drag(box.center + dy, box.center - dy, 780)
                }
            }
            check(!first.isDisplayed() || first.fetchSemanticsNode().boundsInRoot.top != original.top)
            report("tabs") {
                for (n in listOf(8, 17, 2, 9, 15, 7, 18, 4, 11, 13, 3, 1)) {
                    tabs.performScrollToIndex(n)
                    rule.onNode(hasText("DAY $n") and hasAnyAncestor(hasTestTag("trip-tabs"))).performClick()
                    rule.waitUntil(12000) { vm.dayId == book.days[n-1].id }
                }
                stream.performScrollToIndex(0)
            }
            val grip = rule.onNodeWithTag("sheet-handle")
            report("drawer") {
                repeat(5) {
                    grip.performTouchInput { swipe(center, center.copy(y = center.y + 460f), 620) }
                    rule.waitForIdle()
                    grip.performTouchInput { swipe(center, center.copy(y = center.y - 460f), 620) }
                    rule.waitForIdle()
                }
            }
            report("drawer-paced") {
                repeat(2) {
                    val anchor = grip.fetchSemanticsNode().boundsInRoot.center
                    drag(anchor, anchor + Offset(0f, 430f), 650)
                    val lower = grip.fetchSemanticsNode().boundsInRoot.center
                    check(lower.y > anchor.y + 40f)
                    drag(lower, anchor, 650)
                }
            }
            stream.performScrollToIndex(0)
            val hero = book.on(book.days.first().id).first()
            report("details") {
                repeat(4) {
                    rule.onNodeWithContentDescription(hero.title).performClick()
                    val gallery = rule.onNodeWithTag("guide-photo-0")
                    rule.waitUntil(12000) { gallery.isDisplayed() }
                    rule.onNodeWithContentDescription("关闭详情").performClick()
                    rule.onNodeWithTag("station:" + hero.id).assertIsDisplayed()
                }
            }
            rule.onNodeWithContentDescription(hero.title).performClick()
            val picture = rule.onNodeWithTag("guide-photo-0")
            rule.waitUntil(12000) { picture.isDisplayed() }
            report("photos") {
                repeat(3) {
                    picture.performClick()
                    val page = rule.onNodeWithTag("viewer-photo-0")
                    page.performTouchInput { doubleClick(center) }
                    page.performTouchInput { swipeUp(durationMillis = 500) }
                    rule.onNodeWithContentDescription("关闭图片").performClick()
                    picture.assertIsDisplayed()
                }
            }
        } finally {
            JourneyTrace.subscriber = null
            rule.runOnUiThread { window.removeOnFrameMetricsAvailableListener(listener) }
            thread.quitSafely()
            thread.join(3000)
            val folder = File(ctx.cacheDir, "journey70").apply { mkdirs() }
            File(folder, "frames.tsv").bufferedWriter().use { out ->
                out.appendLine("phase\ttotalNs\tunknownNs\tinputNs\tanimationNs\tlayoutNs\tdrawNs\tsyncNs\tcommandNs\tswapNs\tmissed")
                for (row in rows) out.appendLine(row.phase + "\t" + row.stages.joinToString("\t") + "\t" + row.missed)
            }
            File(folder, "times.txt").bufferedWriter().use { out ->
                out.appendLine("rows=540")
                out.appendLine("insertReadMs=$load")
                out.appendLine("phase\tevent\tcount\tmaxNs\ttotalNs")
                for ((key, samples) in trace.groupBy { it.first to it.second }) {
                    out.appendLine(listOf(key.first, key.second, samples.size, samples.maxOf { it.third },
                        samples.sumOf { it.third }).joinToString("\t"))
                }
            }
            rule.runOnIdle { vm.go("旅行", true) }
            runBlocking { vm.repo.deleteTrip(book.trip) }
        }
        check(rows.isNotEmpty())
    }
}
