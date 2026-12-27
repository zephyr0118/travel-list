package com.example.tripexecutor

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.PlanningSignal
import com.example.tripexecutor.provider.PlanningStage
import com.example.tripexecutor.ui.JourneyTrace
import com.example.tripexecutor.ui.MainViewModel
import com.example.tripexecutor.ui.PlannerCall
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import org.junit.*

/**
 * Feed the real Studio callbacks with a local replay while the user browses
 * an independent 540-row itinerary. This measures UI isolation, not network
 * throughput, billing, the gateway or an actual model. No credentials needed.
 */
class JourneyStreaming70Test {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private data class Frame(val span: String, val duration: Long, val missed: Int)
    private data class Event(val span: String, val name: String, val nanos: Long = 0L)

    @Test fun backgroundDraftDoesNotRedrawAnIdleDayForEachChunk() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("journeyStream70") == "yes")
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".debug") && Build.MODEL.contains("sdk", true))
        val vm = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        val studio = vm.studio
        check(!studio.busy && !studio.configured)
        val preferences = ctx.getSharedPreferences("along-planning-61", 0)
        val previous = preferences.getString("session", null)
        val draft = StructuredItinerary(tripName = "离线进度隔离演练", days = (1..18).map { day ->
            ParsedDay(day, items = (1..30).map { stop ->
                ParsedItem("演练站点 $day / $stop", durationMinutes = 20, notes = "留意入口。")
            })
        })
        val book = runBlocking { vm.store.read(vm.repo.importItinerary(draft)) }
        check(book.items.size == 540 && book.days.size == 18)
        val events = ConcurrentLinkedQueue<Event>()
        val frames = ConcurrentLinkedQueue<Frame>()
        val phase = AtomicReference("idle")
        val tracker = HandlerThread("JourneyStreaming70").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, missed ->
            val current = phase.get()
            val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (current != "idle" && duration > 0L) frames += Frame(current, duration, missed)
        }
        val window = rule.activity.window
        val primed = CompletableDeferred<Unit>()
        val preview = "沿河步道的参观顺序"
        val replay = PlannerCall { client, _, _, _, _, progress ->
            progress(preview)
            primed.complete(Unit)
            var step = 0
            repeat(3_000) {
                delay(20)
                val key = phase.get()
                if (key == "steady" || key == "scroll") {
                    step++
                    progress("沿河步道的参观顺序 · 第 $step 段")
                    events += Event(key, "chunk")
                    if (step % 12 == 0) {
                        client.task.signal(PlanningSignal(PlanningStage.SEARCH, "本机演练，核对第 $step 段"))
                        events += Event(key, "checkpoint")
                    }
                }
            }
            awaitCancellation()
        }
        var owned: String? = null
        try {
            rule.runOnIdle {
                window.addOnFrameMetricsAvailableListener(listener, Handler(tracker.looper))
                vm.go("旅行", true)
                studio.open(null, text = "沿河步道的参观顺序是什么？", fresh = true)
            }
            rule.waitUntil(20_000) { studio.ready && vm.screen == "助手" }
            owned = studio.thread.id
            rule.runOnIdle { studio.dispatch(false, replay) }
            rule.waitUntil(20_000) { primed.isCompleted && studio.busy && studio.live == preview }
            rule.runOnIdle { vm.back() }
            rule.waitUntil(10_000) { vm.screen == "旅行" && studio.busy }
            JourneyTrace.subscriber = { tag, duration -> events += Event(phase.get(), tag, duration) }
            rule.runOnIdle {
                vm.choose(book.trip.id)
                vm.select(book.days.first().id)
                vm.go("日程", true)
            }
            rule.waitUntil(20_000) { vm.book.value?.trip?.id == book.trip.id && studio.busy }
            val stream = rule.onNodeWithTag("journey-stream").assertIsDisplayed()
            val first = rule.onNodeWithTag("station:" + book.on(book.days.first().id).first().id)
            fun pace(count: Int) {
                repeat(count) {
                    val bounds = stream.fetchSemanticsNode().boundsInRoot
                    val offset = Offset(0f, bounds.height * .24f)
                    dragWithinTestWindow(rule.activity, bounds.center + offset, bounds.center - offset, 780)
                    rule.waitForIdle()
                }
            }
            fun measure(name: String, exercise: () -> Unit) {
                rule.waitForIdle()
                phase.set(name)
                try {
                    exercise()
                    rule.waitForIdle()
                } finally { phase.set("idle") }
                check(vm.screen == "日程" && studio.busy && vm.dayId == book.days.first().id)
            }
            pace(1)
            stream.performScrollToIndex(0)
            measure("control") { pace(4) }
            stream.performScrollToIndex(0)
            rule.waitForIdle()
            val anchor = first.fetchSemanticsNode().boundsInRoot
            measure("steady") { SystemClock.sleep(1_600) }
            check(anchor == first.fetchSemanticsNode().boundsInRoot)
            measure("scroll") { pace(4) }
            check(!first.isDisplayed() || first.fetchSemanticsNode().boundsInRoot != anchor)
            check(studio.thread.turns.last().task!!.events.any { it.message.startsWith("本机演练") })
            check(runBlocking { vm.store.read(book.trip.id) } == book)
        } finally {
            phase.set("idle")
            JourneyTrace.subscriber = null
            rule.runOnUiThread { window.removeOnFrameMetricsAvailableListener(listener) }
            tracker.quitSafely()
            tracker.join(3_000)
            val folder = File(ctx.cacheDir, "journey70").apply { mkdirs() }
            File(folder, "frames-stream.tsv").bufferedWriter().use { out ->
                out.appendLine("phase\ttotalNs\tmissed")
                for (frame in frames) out.appendLine(listOf(frame.span, frame.duration, frame.missed).joinToString("\t"))
            }
            File(folder, "stream-events.tsv").bufferedWriter().use { out ->
                out.appendLine("phase\tevent\tcount\tmaxNs")
                for ((key, rows) in events.groupBy { it.span to it.name }) {
                    out.appendLine(listOf(key.first, key.second, rows.size, rows.maxOf { it.nanos }).joinToString("\t"))
                }
            }
            try {
                val session = owned
                if (session != null && studio.thread.id == session) {
                    rule.runOnIdle { studio.cancel(); studio.erase() }
                    rule.waitUntil(20_000) { studio.thread.id != session && studio.ready }
                }
            } finally {
                preferences.edit().putString("session", previous).commit()
                rule.runOnIdle { vm.go("旅行", true) }
                runBlocking { vm.repo.deleteTrip(book.trip) }
            }
        }
        fun count(span: String, name: String) = events.count { it.span == span && it.name == name }
        check(count("idle", "schedule") > 0 && count("idle", "card") > 0)
        for (tag in listOf("steady", "scroll")) {
            check(count(tag, "chunk") >= 20 && count(tag, "checkpoint") > 0)
        }
        // Permit incidental state updates. A steady day should not rerun
        // its content for every text chunk or durable progress event.
        check(count("steady", "schedule") < count("steady", "checkpoint"))
        check(count("steady", "card") < count("steady", "chunk"))
        for (tag in listOf("control", "scroll")) {
            check(count(tag, "card") > 0 && frames.any { it.span == tag })
        }
    }
}
