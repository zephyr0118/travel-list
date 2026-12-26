package com.example.tripexecutor

import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.ui.MainViewModel
import com.example.tripexecutor.domain.*
import java.io.File
import org.junit.*

class ActionMetricsTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun gestures() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("timed")=="yes" && android.os.Build.MODEL.contains("sdk",true))
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val vm=rule.runOnIdle {ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        val stats=File(ctx.cacheDir,"gestures.csv")
        stats.writeText("action,round,ms\n")
        rule.waitUntil(15000){vm.trips.value.any { it.name=="沿海到东港" }}
        val id=vm.trips.value.first {it.name=="沿海到东港"}.id
        rule.runOnIdle{vm.choose(id)}
        rule.waitUntil(10000){vm.book.value?.trip?.id==id}
        val b=vm.book.value!!
        val lunch=b.on(b.days[1].id)[8]
        fun tap(t:String){rule.onNodeWithText(t).performClick()}
        fun icon(t:String){rule.onNodeWithContentDescription(t).performClick()}
        repeat(5){i->
            fun timed(tag:String,action:()->Unit) {
                rule.waitForIdle()
                val t=SystemClock.elapsedRealtime()
                action()
                rule.waitForIdle()
                stats.appendText("$tag,$i,${SystemClock.elapsedRealtime()-t}\n")
                Thread.sleep(170)
            }
            rule.runOnIdle{vm.locate(lunch)}
            timed("switchDay"){tap("D1")}
            timed("switchBack"){tap("D2")}
            rule.runOnIdle {vm.locate(lunch)}
            timed("openRoute"){tap("路线")}
            timed("expand"){icon("调整地图")}
            timed("collapse"){icon("调整地图")}
            timed("threeStops"){
                for(j in listOf(9,8,9))rule.runOnIdle {vm.select(lunch.dayId,b.on(lunch.dayId)[j].id)}
            }
            timed("closeRoute"){tap("列表")}
            timed("detail"){rule.onNodeWithText("避雨 · 手作展").performClick()}
            check(vm.screen=="详情")
            timed("back"){icon("返回")}
            check(vm.screen=="日程")
            rule.runOnIdle{vm.locate(lunch)}
            timed("assistant"){icon("帮我改")}
            timed("focusInput"){rule.onAllNodes(hasSetTextAction())[0].performClick()}
            Thread.sleep(550)
            rule.runOnIdle { vm.back() }
            Thread.sleep(700)
            timed("localProposal"){
                rule.runOnIdle {vm.openAssistant(lunch.id,"此项");vm.words="这个换成室内陶艺馆";vm.request(false)}
                rule.waitUntil(9000){vm.review!=null}
            }
            Thread.sleep(430)
            timed("accept"){
                tap("采纳 1 项")
                rule.waitUntil(9000){vm.book.value?.stop(lunch.id)?.title=="室内陶艺馆"}
            }
            timed("undo"){
                icon("撤销")
                rule.waitUntil(9000){vm.book.value?.stop(lunch.id)?.title==lunch.title}
            }
            check(vm.book.value?.current==b.current)
        }
    }
}
