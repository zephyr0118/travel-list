package com.example.tripexecutor

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import org.junit.*

/** Uses synthetic local data on an opted-in disposable AVD. The timing report
 * measures delivered frames on that AVD and never substitutes for device FPS. */
class ScheduleScale61Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()

    @Test fun importAndScrubFiveHundredFortyRows() {
        val inst=InstrumentationRegistry.getInstrumentation()
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("scale61")=="yes")
        check(inst.targetContext.packageName.endsWith(".debug") && Build.MODEL.contains("sdk",true))
        val vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        val itinerary=StructuredItinerary(tripName="行程滚动演练",days=(1..18).map { day->
            ParsedDay(day,city=null,items=(1..30).map { slot->
                val name=if(slot==30)"最后一站" else "第 $day 天的演练地点 $slot"
                ParsedItem(name,notes=if(slot%4==0) "观察路线方向，留意入口及出口，沿原路返回。".repeat(5)
                    else "一段演练用说明。",durationMinutes=12)
            })
        })
        val started=SystemClock.elapsedRealtime()
        val book=runBlocking {vm.store.read(vm.repo.importItinerary(itinerary))}
        val inserted=SystemClock.elapsedRealtime()-started
        check(book.items.size==540 && book.days.size==18)
        val thread=HandlerThread("along-frame-sample").apply{start()}
        val frames=ConcurrentLinkedQueue<Long>()
        val dropped=AtomicLong()
        // Opt in to attribution without altering the gesture, data or idle waits.
        // FrameMetrics is reused by Android. Copy it on the listener thread and
        // do file I/O only after sampling and removing the synthetic itinerary.
        val trace = if (InstrumentationRegistry.getArguments().getString("scaleStages") == "yes")
            ConcurrentLinkedQueue<Pair<FrameMetrics, Int>>() else null
        val phases = mutableListOf<Pair<Long, String>>()
        fun mark(label: String) {
            if (trace != null) phases.add(System.nanoTime() to label)
        }
        val listener=Window.OnFrameMetricsAvailableListener { _,metrics,lost->
            val duration=metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if(duration>0) {
                frames.add(duration)
                trace?.add(FrameMetrics(metrics) to lost)
            }
            dropped.addAndGet(lost.toLong())
        }
        val window=rule.activity.window
        rule.runOnIdle{window.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))}
        try {
            mark("open")
            rule.runOnIdle{vm.choose(book.trip.id);vm.select(book.days.first().id);vm.go("日程",true)}
            rule.waitUntil(20_000){vm.book.value?.trip?.id==book.trip.id}
            val stream=rule.onNodeWithTag("journey-stream")
            stream.assertIsDisplayed()
            val first=book.on(book.days.first().id).first()
            rule.onNodeWithTag("station:${first.id}").assertIsDisplayed()
            repeat(3){
                mark("swipe-" + (it + 1))
                stream.performTouchInput { swipeUp(durationMillis=500) }
                rule.waitForIdle()
            }
            mark("tab-rail")
            val tabs=rule.onNodeWithTag("trip-tabs")
            tabs.performScrollToIndex(18)
            mark("day-18")
            rule.onNode(hasText("DAY 18") and hasAnyAncestor(hasTestTag("trip-tabs"))).performClick()
            rule.waitUntil(20_000){vm.dayId==book.days.last().id}
            val last=book.on(book.days.last().id).last()
            mark("last-row")
            stream.performScrollToKey("item/${last.id}")
            rule.onNodeWithTag("station:${last.id}").assertIsDisplayed()
            val title=rule.onNodeWithText("30.最后一站")
            mark("uncover")
            rule.uncoverStation(title)
            mark("details")
            title.assertIsDisplayed().performClick()
            val close=rule.onNodeWithContentDescription("关闭详情")
            // The first layer frame is translated below the window on entry.
            rule.waitUntil(5_000){close.isDisplayed()}
            check(vm.focus==last.id)
            mark("close")
            close.assertIsDisplayed().performClick()
            rule.onNodeWithTag("station:${last.id}").assertIsDisplayed()
            mark("return-rail")
            tabs.performScrollToIndex(0)
            mark("day-1")
            rule.onNode(hasText("DAY 1") and hasAnyAncestor(hasTestTag("trip-tabs"))).performClick()
            rule.waitUntil(20_000){vm.dayId==book.days.first().id}
            mark("first-row")
            stream.performScrollToIndex(0)
            rule.onNodeWithTag("station:${first.id}").assertIsDisplayed()
        } finally {
            rule.runOnIdle{window.removeOnFrameMetricsAvailableListener(listener);vm.go("旅行",true)}
            thread.quitSafely()
            thread.join(3_000)
            runBlocking{vm.repo.deleteTrip(book.trip)}
        }
        if (trace != null) {
            val folder = File(inst.targetContext.cacheDir, "journey70").apply { mkdirs() }
            val fields = listOf(FrameMetrics.TOTAL_DURATION, FrameMetrics.UNKNOWN_DELAY_DURATION,
                FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION,
                FrameMetrics.LAYOUT_MEASURE_DURATION, FrameMetrics.DRAW_DURATION, FrameMetrics.SYNC_DURATION,
                FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION)
            File(folder, "scale.tsv").bufferedWriter().use { out ->
                out.appendLine("phase\ttotalNs\tunknownNs\tinputNs\tanimationNs\tlayoutNs\tdrawNs\tsyncNs\tcommandNs\tswapNs\tmissed\tintendedNs\tvsyncNs")
                for ((frame, lost) in trace) {
                    val intended = frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
                    val vsync = frame.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
                    val phase = phases.lastOrNull { it.first <= vsync }?.second ?: "startup"
                    val stages = fields.joinToString("\t") { frame.getMetric(it).toString() }
                    out.appendLine("$phase\t$stages\t$lost\t$intended\t$vsync")
                }
            }
        }
        val ms=frames.map{it/1_000_000.0}.sorted()
        check(ms.isNotEmpty())
        fun q(p:Double)=ms[(ms.lastIndex*p).toInt()]
        println("540 rows insertReadMs=$inserted frames=${ms.size} medianMs=${q(.5)} p95Ms=${q(.95)} p99Ms=${q(.99)} worstMs=${ms.last()} >32ms=${ms.count{it>32}} missedSamples=$dropped")
    }
}


// Compose scrollToKey aligns a row to the lazy viewport, including the area
// obscured by the sticky dates. Scroll the actual stream clear before tapping.
internal fun ComposeTestRule.uncoverStation(title:SemanticsNodeInteraction) {
    val tabs=onNodeWithTag("trip-tabs")
    val tabBounds=tabs.fetchSemanticsNode().boundsInRoot
    val bottom=tabBounds.bottom
    val top=title.fetchSemanticsNode().boundsInRoot.top
    if (top<=bottom) {
        onNodeWithTag("journey-stream").performSemanticsAction(SemanticsActions.ScrollBy) {
            it(0f,top-bottom-tabBounds.height)
        }
        waitForIdle()
    }
    check(title.fetchSemanticsNode().boundsInRoot.top>=tabs.fetchSemanticsNode().boundsInRoot.bottom)
}
