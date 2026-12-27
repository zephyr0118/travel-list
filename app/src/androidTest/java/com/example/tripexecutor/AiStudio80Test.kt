package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.PoolState
import com.example.tripexecutor.data.ParsedDay
import com.example.tripexecutor.data.ParsedItem
import com.example.tripexecutor.data.StructuredItinerary
import com.example.tripexecutor.ui.*
import java.io.File
import java.util.UUID
import java.time.ZoneId
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.runBlocking
import org.junit.*

/** Run only on an isolated debug emulator. No provider credential is used.
 * Optional screenshots contain synthetic local data. */
class AiStudio80Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val args get()=InstrumentationRegistry.getArguments()
    private val context get()=instrumentation.targetContext
    private lateinit var vm:MainViewModel
    private var prior:String?=null
    private val fixture="北京随行 · "+UUID.randomUUID().toString().take(8)

    @Before fun setup(){
        Assume.assumeTrue(args.getString("aiStudio80")=="yes")
        check(context.packageName.endsWith(".debug") && Build.MODEL.contains("sdk",ignoreCase=true))
        vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        rule.waitUntil(20_000){vm.libraryReady}
        prior=rule.runOnIdle{
            check(!vm.studio.busy && !vm.cloud.active)
            check(vm.trips.value.none{it.name==fixture})
            vm.chosen.value
        }
    }

    @After fun cleanup(){
        if(!::vm.isInitialized)return
        val created=rule.runOnIdle{
            val synthetic=vm.trips.value.singleOrNull{it.name==fixture}
            prior?.let(vm::choose)
            vm.go("旅行",true)
            synthetic
        }
        if(created!=null)runBlocking{
            val saved=vm.store.read(created.id).trip
            check(saved.id==created.id && saved.name==fixture)
            vm.repo.deleteTrip(saved)
        }
    }

    private fun node(tag:String):SemanticsNodeInteraction{
        rule.waitUntil(15_000){rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        return rule.onNodeWithTag(tag)
    }

    private fun click(label:String){
        val all=rule.onAllNodesWithText(label)
        rule.waitUntil(15_000){all.fetchSemanticsNodes().isNotEmpty()}
        val item=all.onFirst()
        if(!item.isDisplayed())item.performScrollTo()
        item.assertIsDisplayed().performClick()
        rule.waitForIdle()
    }

    private fun shot(name:String){
        if(args.getString("aiScreens80")!="yes")return
        rule.waitForIdle()
        // Let bottom-sheet and keyboard animations settle before capturing.
        android.os.SystemClock.sleep(450)
        val directory=File(context.cacheDir,"ai80").apply{mkdirs()}
        val bitmap=checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try{
            File(directory,name+".png").outputStream().use{
                check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }finally{bitmap.recycle()}
    }

    @Test fun manualCreationWithFlexibleDurationAndPendingPlace(){
        rule.runOnIdle{vm.newWish()}
        node("ai:destination").assertIsDisplayed()
        rule.onNodeWithText("自己安排").assertIsDisplayed()
        shot("01-new")
        node("ai:destination").performTextReplacement("北京")
        rule.onNodeWithContentDescription("添加目的地 北京").performClick()
        node("ai:dates").performScrollTo().performClick()
        rule.onNodeWithText("灵活天数").assertIsDisplayed()
        shot("02-calendar")
        click("灵活天数")
        node("ai:day-wheel").assertIsDisplayed()
        shot("03-duration")
        click("确定")
        rule.onNodeWithText("3 天").assertExists()
        node("ai:places").performScrollTo().performClick()
        node("ai:add-own-place").assertIsDisplayed().performClick()
        node("ai:spot-input").performTextReplacement("合成行程展览馆")
        click("添加")
        rule.onNodeWithText("合成行程展览馆").assertExists()
        shot("04-places")
        node("ai:places-confirm").assertIsDisplayed().performClick()
        rule.onNodeWithText("合成行程展览馆").assertExists()
        shot("05-choices")
        node("ai:manual").performClick()
        node("ai:new-name").performTextReplacement(fixture)
        click("确认")
        rule.waitUntil(20_000){vm.screen=="日程" && vm.book.value?.trip?.name==fixture}
        val id=rule.runOnIdle{requireNotNull(vm.book.value).trip.id}
        val book=runBlocking{vm.store.read(id)}
        Assert.assertEquals(3,book.days.size)
        Assert.assertTrue(book.days.all{it.date==null})
        val pending=book.items.single()
        Assert.assertEquals("合成行程展览馆",pending.title)
        Assert.assertNull(pending.dayId)
        Assert.assertEquals(PoolState.TRIP_POOL,pending.poolState)
        shot("06-created")
    }

    @Test fun recommendationsUseLocalImagesAndKeepOnlyExplicitSelections(){
        val before=vm.cloud.history.map{it.key}
        rule.runOnIdle{vm.newWish()}
        node("ai:destination").performTextReplacement("北京")
        rule.onNodeWithContentDescription("添加目的地 北京").performClick()
        node("ai:places").performScrollTo().performClick()
        val cover="查看故宫博物院图片与来源"
        rule.waitUntil(20_000){rule.onAllNodesWithContentDescription(cover).fetchSemanticsNodes().isNotEmpty()}
        rule.onNodeWithContentDescription(cover).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("故宫博物院").assertIsOff()
        click("全选")
        rule.onNodeWithText("故宫博物院").assertIsOn()
        click("取消全选")
        rule.onNodeWithText("故宫博物院").assertIsOff().performClick()
        rule.onNodeWithText("故宫博物院").assertIsOn()
        shot("16-place-list")
        node("ai:places-confirm").performClick()
        node("ai:places").assertTextContains("已选 1 个地点")
        rule.onNodeWithText("故宫博物院").performScrollTo().assertIsDisplayed()
        shot("17-selected-place")
        rule.runOnIdle{check(before==vm.cloud.history.map{it.key} && !vm.studio.busy)}
    }

    @Test fun freeTextAndCalendarReachThePermissionSheetWithoutSubmitting(){
        // Even if run on an existing debug device, a stored authorization must
        // never result in a new paid request from this test.
        Assume.assumeTrue(!vm.studio.configured && !vm.cloud.privateMode)
        val before=vm.cloud.history.map{it.key}
        rule.runOnIdle{vm.newWish()}
        val request="去苏州看园林，保留下午休息时间"
        node("ai:destination").performTextReplacement(request)
        node("ai:dates").performScrollTo().performClick()
        rule.onNodeWithContentDescription("下一月").performClick()
        click("10")
        click("12")
        click("确定")
        node("ai:plan").performClick()
        node("cloud:permission").assertIsDisplayed()
        rule.runOnIdle{
            check(vm.studio.input.contains(request) && vm.studio.input.contains("共 3 天"))
            check(before==vm.cloud.history.map{it.key} && !vm.studio.busy)
        }
        shot("07-permission")
        rule.onNodeWithContentDescription("关闭面板").performClick()
        node("ai:input").assertTextContains(request,substring=true)
    }

    @Test fun conversationAndToolSelectionKeepUnsentText(){
        rule.runOnIdle{vm.studio.open(null,fresh=true)}
        node("ai:input").assertIsDisplayed()
        rule.onNodeWithContentDescription("发送").assertIsNotEnabled()
        shot("08-assistant")
        val unsent="先让我核对文字，不要发送"
        node("ai:input").performTextReplacement(unsent)
        node("ai:tools").assertIsDisplayed().performClick()
        shot("09-tools")
        click("文稿")
        node("ai:input").assertTextContains(unsent,substring=true)
        rule.onNodeWithContentDescription("偏好与授权").performClick()
        rule.onNodeWithText("会话偏好").assertIsDisplayed()
        shot("10-preferences")
        rule.onNodeWithContentDescription("关闭面板").performClick()
        rule.onNodeWithContentDescription("对话记录").performClick()
        node("planning-history").assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭面板").performClick()
        node("ai:input").assertTextContains(unsent,substring=true)
        rule.runOnIdle{check(vm.studio.mode=="文稿" && vm.studio.thread.turns.isEmpty())}
    }

    @Test fun selectedNotesSupportReviewAndAppendingAnInstruction(){
        val before=vm.cloud.history.map{it.key}
        val request="先核对其中的地点"
        val long=(1..40).joinToString("\n"){"第 "+it+" 处，预留二十分钟步行。"}+"\n终点闭馆前留出余量。"
        val parcel=noteParcel(listOf(long,"下雨时可以改去室内展览。"))
        rule.runOnIdle{
            val inbox=ViewModelProvider(rule.activity)[NoteInbox::class.java]
            check(inbox.draft==null)
            inbox.add(parcel.copy(input=request))
        }
        node("notes:review").assertIsDisplayed()
        node("notes:include:0").performClick()
        node("notes:include:0").assertIsOff().performClick()
        node("notes:include:0").assertIsOn()
        shot("11-note-review")
        node("notes:next").performClick()
        node("ai:input").assertIsDisplayed()
        click("挑拍照机位")
        rule.runOnIdle{check(vm.studio.input.startsWith(request) && "备选角度" in vm.studio.input)}
        shot("12-note-compose")
        click("核对 2 条资料")
        rule.onNodeWithText("查看全文",substring=true).performScrollTo().performClick()
        node("cloud:full-note").performScrollToNode(hasText("终点闭馆前留出余量",substring=true))
        rule.onNodeWithText("终点闭馆前留出余量。").assertIsDisplayed()
        shot("13-full-note")
        click("返回资料")
        click("完成")
        rule.runOnIdle{
            check(vm.studio.notes.size==2 && vm.cloud.preparing==null)
            check(vm.cloud.history.map{it.key}==before && vm.studio.thread.turns.isEmpty())
        }
    }

    @Test fun weatherDoesNotShiftTheGuideOutlineAndTheDispatchReceiptRemainsOptional(){
        Assume.assumeTrue(!vm.studio.configured && !vm.cloud.authorized)
        val cloud=vm.cloud
        val before=rule.runOnIdle{cloud.history.map{it.key}}
        val previous=rule.runOnIdle{cloud.selected to cloud.detail}
        val usage=cloudCodec.parseToJsonElement("""{
            "total":101,"input":61,"output":40,"cached":11,"rounds":1,
            "dispatch":{"attempts":[
                {"provider":"rail","endpoint":"timetable","kind":"mcp_max","outcome":"ok","attempts":1,"units":3}],
                "decisions":[{"provider":"rail","endpoint":"timetable","outcome":"hit","n":2}]}
        }""").jsonObject
        val credit="本地气象样本 · 仅用于界面测试"
        val weather=WeatherSnapshot("合成城市",ZoneId.of("Asia/Shanghai"),1704067200L,1704070800L,
            listOf("01/01  多云  5 ～ 12 °C","01/02  小雨  4 ～ 11 °C"),emptyList(),listOf(credit),false)
        val guide=buildString {
            appendLine("## 第一天的路线")
            repeat(18){appendLine("上午第 "+(it+1)+" 个路口向前走。");appendLine()}
            appendLine("## 第二天的路线")
            repeat(18){appendLine("下午第 "+(it+1)+" 个路口向前走。");appendLine()}
        }
        val brief=CloudBrief("两日散步",listOf("合成城市"),2,0,0,0,"",2,"",
            guideOnly=true,meter=usage.cloudMeter())
        val result=CloudResult(brief,null,guide,emptyList(),emptyList(),emptyList(),
            cloudCodec.parseToJsonElement("{}").jsonObject,usage,weather=listOf(weather))
        val job=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"合成界面测试",
            System.currentTimeMillis(),localOnly=true,status="completed",brief=brief,version=1,
            resultVersion=1,resultStatus="completed")
        val heading=result.blocks.indexOfFirst{it.kind==GuideType.HEADING && it.text?.plain=="第二天的路线"}
        check(heading>1)
        try{
            rule.runOnIdle{
                cloud.publish(job.key,job)
                cloud.selected=job.key
                cloud.detail=result
                vm.go("规划进度")
            }
            node("cloud:tab-guide").assertIsDisplayed()
            click("规划时的天气预报")
            rule.onNodeWithText("01/02  小雨",substring=true).assertIsDisplayed()
            rule.onNodeWithText(credit).assertIsDisplayed()
            rule.onNodeWithText("资料已过更新期",substring=true).assertIsDisplayed()
            check(result.withWeatherCredit().startsWith(guide) && credit in result.withWeatherCredit())
            shot("18-weather")
            node("cloud:outline").performClick()
            node("cloud:outline-panel").assertIsDisplayed()
            click("第二天的路线")
            val block=node("cloud:block-"+heading).assertIsDisplayed()
            val list=node("cloud:detail").assertIsDisplayed()
            // A missing offset still shows the heading, but above it is the
            // preceding paragraph. Check that the heading is the first block.
            val view=list.fetchSemanticsNode().boundsInRoot
            check(block.fetchSemanticsNode().boundsInRoot.top-view.top < 24f*context.resources.displayMetrics.density)
            shot("19-guide-outline")
            node("cloud:tab-history").performClick()
            node("cloud:detail").performScrollToNode(hasText("任务用量"))
            click("任务用量")
            node("cloud:detail").performScrollToNode(hasText("旅行资料查询"))
            click("旅行资料查询")
            node("cloud:detail").performScrollToNode(hasText("命中缓存 2 次",substring=true))
            rule.onNodeWithText("12306 · 列车班次").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("最多 3 次工具操作",substring=true).performScrollTo().assertIsDisplayed()
            shot("20-dispatch")
            node("cloud:tab-guide").performClick()
            node("cloud:block-"+heading).assertIsDisplayed()
        }finally{
            rule.runOnIdle{
                vm.go("旅行",true)
                cloud.publish(job.key,null)
                cloud.selected=previous.first
                cloud.detail=previous.second
                check(before==cloud.history.map{it.key})
            }
        }
    }

    @Test fun switchingDatesRestoresDraftPositionAndKeepsEditingLocal(){
        val itinerary=StructuredItinerary(tripName="两天路线预览",days=List(2){day->
            ParsedDay(day+1,items=List(12){item->
                ParsedItem("第"+(day+1)+"天展馆 "+(item+1),notes="入馆前核对开放时间",sourceText="")
            })
        })
        rule.runOnIdle{
            check(vm.draft==null && vm.cloud.draftJob==null)
            vm.draft=itinerary
            vm.picking=false
            vm.go("导入预览")
        }
        try{
            node("draft-stops").performScrollToIndex(5)
            node("station:5").assertIsDisplayed()
            click("第 2 天")
            node("station:0").assertIsDisplayed()
            click("第 1 天")
            val station=node("station:5").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val list=node("draft-stops").fetchSemanticsNode().boundsInRoot
            val rail=rule.onNodeWithText("第 1 天").fetchSemanticsNode().boundsInRoot
            check(list.top>=rail.bottom && station.top>=list.top)
            rule.onNodeWithTag("station:4").assertIsNotDisplayed()
            shot("14-draft")
            rule.onNodeWithText("第1天展馆 6",substring=true).performClick()
            rule.onNodeWithText("编辑地点").assertIsDisplayed()
            shot("15-edit")
            click("取消")
            rule.runOnIdle{check(vm.draft==itinerary && !vm.saving)}
        }finally{
            rule.runOnIdle{vm.draft=null}
        }
    }

    @Test fun searchSeparatesSameNameDistrictsAndNeverSendsTheQuery(){
        val before=vm.cloud.history.map{it.key}
        rule.runOnIdle{vm.newWish()}
        val input=node("ai:destination")
        input.performTextReplacement("鼓楼")
        val nanjing="添加目的地 南京市鼓楼区"
        val fuzhou="添加目的地 福州市鼓楼区"
        rule.waitUntil(20_000){
            rule.onAllNodesWithContentDescription(nanjing).fetchSemanticsNodes().size==1 &&
                rule.onAllNodesWithContentDescription(fuzhou).fetchSemanticsNodes().size==1
        }
        rule.onNodeWithContentDescription(fuzhou).assertExists()
        rule.onNodeWithContentDescription(nanjing).performScrollTo().assertIsDisplayed()
        shot("21-districts")
        rule.onNodeWithContentDescription(nanjing).performClick()
        rule.onNodeWithContentDescription("移除 南京市鼓楼区").assertIsDisplayed()
        rule.onNodeWithContentDescription("移除 福州市鼓楼区").assertDoesNotExist()
        input.performTextReplacement("第二天下午留给家人，不用赶路")
        input.assertTextContains("第二天下午留给家人，不用赶路")
        rule.runOnIdle{
            check(vm.wish=="第二天下午留给家人，不用赶路")
            check(!vm.studio.busy && vm.cloud.history.map{it.key}==before)
        }
    }
}
