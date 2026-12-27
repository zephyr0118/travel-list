package com.example.tripexecutor

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.*

class VisualFixture80Test {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun sameScenes() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("localScenes") == "yes")
        check(ctx.packageName.endsWith(".debug") && Build.MODEL.contains("sdk", true))
        val vm = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        val day = ParsedDay(1, city = "北京", items = listOf(
            ParsedItem("故宫博物院", startTime = "09:00", durationMinutes = 120, subtype = "museum",
                notes = "午门进", sourceText = ""),
            ParsedItem("景山公园", sourceText = ""),
            ParsedItem("天坛公园", sourceText = ""),
            ParsedItem("什刹海", sourceText = ""),
            ParsedItem("北京饭店", type = ItemType.HOTEL, sourceText = "")
        ))
        val travel = ParsedDay(2, city = "北京", items = listOf(
            ParsedItem("北京南站 → 上海虹桥站", ItemType.TRANSIT, "10:34", durationMinutes = 240,
                subtype = "rail", boarding = "北京南站", dropoff = "上海虹桥站", sourceText = "")
        ))
        val extra = ParsedDay(3, city = "上海", items = listOf(
            ParsedItem("四季酒店（上海店）", ItemType.HOTEL, alternative = true, sourceText = "")
        ))
        val book = runBlocking {
            val trip = vm.repo.importItinerary(StructuredItinerary(tripName = "沿途北京手记",
                days = listOf(day, travel, extra)))
            vm.store.read(trip)
        }
        rule.runOnIdle {
            vm.pinTrip(book.trip.id)
            vm.choose(book.trip.id)
            vm.select(book.days.first().id)
            vm.go("日程", true)
        }
        rule.waitUntil(20000) { vm.book.value?.trip?.id == book.trip.id }
        rule.onNodeWithTag("journey-stream").assertIsDisplayed()
    }
}
