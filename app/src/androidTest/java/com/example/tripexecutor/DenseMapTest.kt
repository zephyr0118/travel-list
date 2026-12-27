package com.example.tripexecutor

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.provider.CityAtlas
import com.example.tripexecutor.ui.*
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

/** Synthetic coordinates are deliberately confined to a transient Compose tree. */
class DenseMapTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun colocatedPinsNeverUseAnUnknownDatumOrMissingPoint() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val ctx=inst.targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs=ctx.getSharedPreferences("layers04",0)
        val before=prefs.getBoolean("online",false)
        val dir=File(ctx.cacheDir,"dense04").apply{mkdirs()}
        fun shot(name:String) {
            rule.waitForIdle()
            val bmp=inst.uiAutomation.takeScreenshot() ?: error("screenshot")
            File(dir,"$name.png").outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
            bmp.recycle()
        }
        val trip=TripEntity("density","密集点检查",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day=DayEntity("one",trip.id,1,primaryCity="太原",sortOrder=1)
        val stops=(1..10).map { i->
            ItemEntity("dense$i",trip.id,day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,"测试点$i",
                city="太原",sortOrder=i,createdAt="",updatedAt="",
                latitude=when(i){8->null;9,10->20.0;else->37.8647+i*.0000001},
                longitude=when(i){8->null;9,10->110.0;else->112.5733},
                datum=when(i){9->"GCJ-02";10->"BD-09";else->"WGS84"})
        }
        val chosen=mutableListOf<String>()
        val book=Book(trip,listOf(day),stops)
        try {
            prefs.edit().putBoolean("online",false).commit()
            rule.runOnUiThread {
                val vm=ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme { World(vm,book,stops,340,"dense04"){ chosen.add(it.id) } }
                }
            }
            rule.waitUntil(20000){rule.onAllNodesWithText("7处").fetchSemanticsNodes().isNotEmpty()}
            // A progress caption can also say 7/10. Only the settled
            // caption separates AMap from the two unlocated entries.
            rule.waitUntil(20_000) {
                rule.onAllNodesWithText("图上 7/10 站 · 高德 1站", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("7/10 站",substring=true).assertIsDisplayed()
            rule.onNodeWithText("2站待定位").assertIsDisplayed()
            assertEquals(7,stops.count{CityAtlas.point(it,"太原")!=null})
            assertEquals(listOf("dense9"),stops.filter { it.amapOnly() }.map { it.id })
            assertTrue(stops.take(7).all { CityAtlas.point(it, "太原") != null })
            assertTrue(stops.drop(7).all { CityAtlas.point(it, "太原") == null })
            shot("pins")
            for(i in 1..7) {
                rule.onNodeWithText("7处").performClick()
                if(i==1) {
                    for (excluded in 8..10) {
                        rule.onNodeWithText("测试点$excluded",substring=true).assertDoesNotExist()
                    }
                    shot("chooser")
                }
                rule.onNodeWithText("$i  测试点$i").performScrollTo().assertIsDisplayed().performClick()
                rule.waitForIdle()
                assertEquals("dense$i",chosen.last())
            }
            assertEquals(7,chosen.distinct().size)
        } finally {
            prefs.edit().putBoolean("online",before).commit()
        }
    }
}

