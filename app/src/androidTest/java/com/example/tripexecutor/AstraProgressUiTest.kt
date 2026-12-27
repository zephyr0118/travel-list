package com.example.tripexecutor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import androidx.core.content.FileProvider
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.*
import java.io.File

/** Explicitly opted in, emulator-only UI rehearsal. Uses the actual Studio,
 * Room and Compose screens. No network gateway, keys, personal data or trips. */
class AstraProgressUiTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val args get()=InstrumentationRegistry.getArguments()
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val input="沿河慢游两天，先只要骨架"
    private val first="""{"dayIndex":1,"city":"柳州","items":[{"title":"龙潭公园","startTime":"09:00","durationMinutes":60}]}"""
    private val second="""{"dayIndex":2,"city":"柳州","items":[{"title":"柳州滨江公园","startTime":"10:00","durationMinutes":60}]}"""

    private fun isolated():MainViewModel{
        Assume.assumeTrue(args.getString("astra61Local")=="yes")
        check(Build.MODEL.contains("sdk",true) && inst.targetContext.packageName.endsWith(".debug"))
        val vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        check(!vm.studio.configured && !vm.studio.busy)
        rule.runOnIdle{vm.go("旅行",true)}
        return vm
    }

    private fun capture(name:String){
        if(args.getString("astra61Screens")!="yes")return
        rule.waitForIdle()
        // Let the system compositor present the new screen after a tap.
        android.os.SystemClock.sleep(420)
        val bitmap=inst.uiAutomation.takeScreenshot()
        try{
            val folder=File(inst.targetContext.cacheDir,"astra-local-61").apply{mkdirs()}
            File(folder,"$name.png").outputStream().use{out->check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out))}
        }finally{bitmap.recycle()}
    }

    private fun erase(s:Studio,id:String){
        rule.runOnIdle{
            if(s.thread.id==id){
                s.consent=false
                s.cancel()
                s.erase()
            }
        }
        rule.waitUntil(20000){s.thread.id!=id && s.ready}
    }

    @Test fun previewLeavePauseSupplementAndFinish(){
        val vm=isolated()
        val s=vm.studio
        val previous=inst.targetContext.getSharedPreferences("along-planning-61",0).getString("session",null)
        rule.runOnIdle{s.open(null,text=input,fresh=true)}
        rule.waitUntil(20000){s.ready && vm.screen=="助手" && s.input==input}
        val id=s.thread.id
        val finished=CompletableDeferred<Unit>()
        val waiting=PlannerCall{client,_,t,_,_,_->
            val partial=DraftAssembly(t)
            if(partial.route.isEmpty())client.task.signal(partial.publish(Json.parseToJsonElement("""{"route":["龙潭公园","江边"]}""").jsonObject))
            if(t.plan==null)client.task.signal(partial.publish(Json.parseToJsonElement("""{"plan":{"days":[$first]}}""").jsonObject))
            client.task.signal(PlanningSignal(PlanningStage.SEARCH,"核对资料 · 这是可展开的测试摘要，".repeat(6),
                artifactId="example",evidence=listOf("https://example.org/guide"),
                sourceBlock="柳州 龙潭公园 · 交通入口 · 常规情况 · 合成查询\n东门开放。〔1〕\nhttps://example.org/guide",
                factTime=System.currentTimeMillis(),
                refNotes=listOf(SourceCaption(1,"运营方页面线索","开放通知 · 龙潭公园东门","东门开放。"))))
            client.task.signal(PlanningSignal(PlanningStage.SEARCH,"正在核对次日安排"))
            try{awaitCancellation()}finally{finished.complete(Unit)}
        }
        try{
            rule.runOnIdle{s.dispatch(false,waiting)}
            rule.waitUntil(20000){s.thread.turns.lastOrNull()?.task?.events?.lastOrNull()?.message=="正在核对次日安排" && s.busy}
            val journal=s.thread.turns.last().task!!
            rule.onNodeWithText("先看已排好的 1 天").performScrollTo().assertIsDisplayed()
            rule.waitUntil(10000){s.frames.read(journal.id,"editable")!=null}
            check(s.frames.read(journal.id,"feedback")!=null && s.frames.read(journal.id,"result")!=null)
            check(journal.firstTextMs==null && journal.verifiedMs==null)
            capture("01-partial")
            rule.onNodeWithText("这是可展开的测试摘要",substring=true).performScrollTo().performClick()
            rule.onNodeWithContentDescription("用浏览器打开第 1 条来源 example.org").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("开放通知 · 龙潭公园东门",substring=true).assertIsDisplayed()
            rule.onNodeWithText("暂停").assertIsDisplayed()
            capture("01b-evidence")
            rule.onNodeWithText("查看 1 天草案").assertIsDisplayed().performClick()
            rule.waitUntil(10000){vm.screen=="导入预览" && s.busy && vm.draft?.days?.size==1}
            rule.onNodeWithText("旅行草案").assertIsDisplayed()
            capture("02-preview")
            rule.onNodeWithText("查看试算").assertIsDisplayed().performClick()
            rule.onNodeWithText("第 1 天 · 时间试算").assertIsDisplayed()
            rule.onNodeWithText("09:00 至 10:00，共 60 分钟",substring=true).assertIsDisplayed()
            capture("02b-time-review")
            rule.onNodeWithText("知道了").performClick()
            if(args.getString("astra61Screens")=="yes"){
                android.os.SystemClock.sleep(1500)
                capture("02c-local-map")
            }
            rule.runOnIdle{vm.back()}
            rule.waitUntil(10000){vm.screen=="助手"}
            rule.runOnIdle{vm.back()}
            rule.waitUntil(10000){vm.screen=="旅行" && s.busy}
            rule.onNodeWithText("沿途 AI · 正在处理").assertIsDisplayed().performClick()
            rule.waitUntil(10000){vm.screen=="助手" && s.busy}
            rule.onNodeWithText("暂停").assertIsDisplayed().performClick()
            rule.waitUntil(10000){!s.busy && finished.isCompleted}
            check(s.thread.turns.last().task!!.state==PlanningState.PAUSED)
            check(s.thread.turns.last().plan!!.days.size==1)
            capture("03-paused")
            rule.onNodeWithText("继续处理").performScrollTo().performClick()
            rule.waitUntil(10000){s.consent}
            rule.runOnIdle{s.dispatch(false,waiting)}
            rule.waitUntil(20000){s.busy && s.thread.turns.last().task?.events?.lastOrNull()?.stage==PlanningStage.SEARCH}
            rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("第二天不去博物馆，沿江走")
            rule.onNodeWithText("停止").assertIsDisplayed()
            rule.onNodeWithContentDescription("补充要求").performClick()
            rule.waitUntil(15000){s.consent && !s.busy}
            check("第二天不去博物馆" in s.input)
            check(s.thread.turns.last().task?.state==PlanningState.SUPERSEDED)
            val final=PlannerCall{_,body,t,_,_,_->
                check("第二天不去博物馆" in body.toString())
                check(t.plan?.days?.single()?.items?.single()?.title=="龙潭公园")
                val raw=DraftAssembly(t).final(Json.parseToJsonElement("""{"summary":"沿江慢游","plan":{"days":[$second]}}""").jsonObject)
                t.copy(returned=ASTRA) to raw
            }
            rule.runOnIdle{s.dispatch(false,final)}
            rule.waitUntil(20000){!s.busy && s.thread.turns.last().task?.state==PlanningState.FINISHED}
            val turn=s.thread.turns.last()
            check(turn.plan?.days?.size==2 && turn.plan.days.last().items.single().title=="柳州滨江公园")
            check(turn.task?.verifiedMs!=null)
            check(s.ledger.rows().none{it.session==id})
            capture("04-adjusted")
        }finally{
            erase(s,id)
            inst.targetContext.getSharedPreferences("along-planning-61",0).edit().putString("session",previous).commit()
        }
    }

    @Test fun foreignBudgetAndClockChangeAreVisibleInTheRealDraft(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val text="2028-03-26 伦敦试排，差旅预算用日元，只要骨架"
        rule.runOnIdle{s.open(null,text=text,fresh=true)}
        rule.waitUntil(20000){s.ready && s.input==text && vm.screen=="助手"}
        val id=s.thread.id
        val rehearsal=PlannerCall{client,_,t,_,_,_->
            client.task.awaitRegions()
            val plan="""{"plan":{"tripName":"合成行程 · 换时试算","currency":"JPY","budgetAmount":"1500",
                "startDate":"2028-03-26","days":[{"dayIndex":1,"city":"伦敦","items":[
                    {"title":"夜间候车","type":"BUFFER","startTime":"00:50","durationMinutes":60,
                     "currency":"GBP","costAmount":"4.25"}]}]}}"""
            client.task.signal(DraftAssembly(t).publish(Json.parseToJsonElement(plan).jsonObject))
            awaitCancellation()
        }
        try{
            rule.runOnIdle{s.dispatch(false,rehearsal)}
            rule.waitUntil(20000){s.busy && s.thread.turns.lastOrNull()?.plan!=null}
            rule.onNodeWithText("查看 1 天草案").assertIsDisplayed().performClick()
            rule.waitUntil(10000){vm.screen=="导入预览" && vm.draft?.days?.size==1}
            rule.onNodeWithText("总预算 1500 JPY",substring=true).assertIsDisplayed()
            rule.onNodeWithText("Europe/London",substring=true).assertIsDisplayed()
            capture("16-regional-budget")
            rule.onNodeWithText("查看试算").assertIsDisplayed().performClick()
            rule.onNodeWithText("4.25 GBP，未折算为 JPY",substring=true).assertIsDisplayed()
            rule.onNodeWithText("当天已填估价").assertIsDisplayed()
            rule.onNodeWithText("00:50 至 02:50，共 60 分钟",substring=true).assertIsDisplayed()
            rule.onNodeWithText("当地时钟调整，调快 60 分钟",substring=true).assertIsDisplayed()
            capture("17-clock-change")
            rule.onNodeWithText("知道了").performClick()
            rule.runOnIdle{vm.back()}
            rule.waitUntil(10000){vm.screen=="助手"}
        }finally{
            erase(s,id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun datelinePreviewUsesTheArrivalCityCalendar(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val text="2028-04-08 东京出发，跨日期线试算，只要骨架"
        rule.runOnIdle{s.open(null,text=text,fresh=true)}
        rule.waitUntil(20000){s.ready && s.input==text && vm.screen=="助手"}
        val id=s.thread.id
        val rehearsal=PlannerCall{client,_,t,_,_,_->
            val plan="""{"plan":{"tripName":"合成行程 · 跨日期线","currency":"JPY","timezone":"Asia/Tokyo",
                "startDate":"2028-04-08","days":[{"dayIndex":1,"city":"东京","items":[
                    {"title":"越洋飞行","type":"TRANSPORT","startTime":"00:30","durationMinutes":420,
                    "boarding":"东京","dropoff":"檀香山","timezoneId":"Asia/Tokyo","arrivalTimezoneId":"Pacific/Honolulu"},
                    {"title":"落地准备","type":"BUFFER","city":"檀香山","timezoneId":"Pacific/Honolulu",
                    "startTime":"13:05","dateShift":-1,"durationMinutes":10}]}]}}"""
            client.task.signal(DraftAssembly(t).publish(Json.parseToJsonElement(plan).jsonObject))
            awaitCancellation()
        }
        try{
            rule.runOnIdle{s.dispatch(false,rehearsal)}
            rule.waitUntil(20000){s.busy && s.thread.turns.lastOrNull()?.plan!=null}
            rule.onNodeWithText("查看 1 天草案").assertIsDisplayed().performClick()
            rule.waitUntil(10000){vm.screen=="导入预览" && vm.draft?.days?.size==1}
            rule.onNodeWithText("查看试算").assertIsDisplayed()
            capture("18-dateline-flight")
            rule.onNodeWithText("查看试算").performClick()
            // The timetable and its modal both correctly show the shifted
            // local day. Assert the actual calculation inside the modal.
            rule.onNode(hasAnyAncestor(isDialog()) and hasText("前一日 12:30 抵达（Pacific/Honolulu）",substring=true))
                .assertIsDisplayed()
            rule.onNode(hasAnyAncestor(isDialog()) and hasText("前一日 13:05 至",substring=true))
                .assertIsDisplayed()
            capture("19-dateline-review")
            rule.onNodeWithText("知道了").performClick()
            rule.runOnIdle{vm.back()}
            rule.waitUntil(10000){vm.screen=="助手"}
        }finally{
            erase(s,id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun actualSecondRequestKeepsTheFirstPreviewAndUpdatesOnlyTheChosenStation(){
        val vm=isolated()
        val s=vm.studio
        val ctx=inst.targetContext
        val prefs=ctx.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val question="合成行程，比较南巷和西巷小吃，保留返程时刻。"
        val hold=java.util.concurrent.CountDownLatch(1)
        val reached=java.util.concurrent.CountDownLatch(1)
        val original="""{"summary":"初稿自评无需再改","plan":{"tripName":"合成行程 · 逛街与返程",
            "days":[{"dayIndex":1,"city":"柳州","items":[{"title":"南巷小吃铺","type":"FOOD",
            "startTime":"10:10","durationMinutes":30},{"title":"返程列车","type":"TRANSPORT",
            "subtype":"rail","startTime":"11:40","durationMinutes":30,"boarding":"南站","dropoff":"北站",
            "gate":25,"locked":true}]}]}}"""
        val note="西巷靠河，南巷更近车站。带孩子选南巷，排队过长就改为打包。"
        val delta="""{"summary":"选离车站更近的南巷。","refine":[
            {"dayIndex":1,"slot":1,"title":"南巷小吃铺","add":"$note"}]}"""
        var step=0
        val wire=MemoryGateway{request->
            check(request.endpoint=="chat/completions")
            when(step++){
                0->chatStream(Invocation("proposal","propose",original))
                1->{
                    val body=request.body.toString()
                    check("南巷小吃铺" in body && "独立的旅行编辑" in body && "初稿自评" !in body)
                    reached.countDown()
                    check(hold.await(45,java.util.concurrent.TimeUnit.SECONDS))
                    chatStream(Invocation("improve","propose",delta))
                }
                else->error("unnecessary extra request")
            }
        }
        val replay=PlannerCall{client,body,t,book,draw,progress->
            Chat(wire,client.task).agent(ctx,body,t,book,draw,progress)
        }
        rule.runOnIdle{s.open(null,text=question,fresh=true)}
        rule.waitUntil(20000){s.ready && s.input==question && vm.screen=="助手"}
        val id=s.thread.id
        try{
            rule.runOnIdle{s.dispatch(false,replay)}
            rule.waitUntil(30000){reached.count==0L && s.busy && s.thread.turns.lastOrNull()?.plan!=null}
            rule.onNodeWithText("查看 1 天草案").assertIsDisplayed()
            capture("23-review-running")
            rule.onNodeWithText("查看 1 天草案").performClick()
            rule.waitUntil(10000){vm.screen=="导入预览" && vm.draft?.days?.size==1}
            val before=vm.draft!!.days.single().items
            check(before.first().notes==null)
            hold.countDown()
            rule.waitUntil(30000){!s.busy && vm.draft?.days?.singleOrNull()?.items?.firstOrNull()?.notes==note}
            val after=vm.draft!!.days.single().items
            check(before.last()==after.last() && before.first().copy(notes=note)==after.first())
            check(wire.calls.size==2 && wire.calls.all{it.session==id})
            val charges=s.ledger.rows().filter{it.session==id}
            check(charges.cost().knownTotal==280L && charges.count{it.stage==EDITOR_STAGE}==1)
            check(charges.breakdown().any{it.startsWith(EDITOR_STAGE)})
            rule.onNodeWithText("西巷靠河",substring=true).performScrollTo().assertIsDisplayed()
            capture("24-review-card")
            rule.runOnIdle{vm.back()}
            rule.waitUntil(10000){vm.screen=="助手"}
        }finally{
            hold.countDown()
            if(vm.screen=="导入预览")rule.runOnIdle{vm.back()}
            erase(s,id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun tentativeBoardingIsDisplayedSeparatelyFromBookedTimesAndOnlyTestedAsABound(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val text="合成慢行草案，未买票，只要骨架"
        rule.runOnIdle{s.open(null,text=text,fresh=true)}
        rule.waitUntil(20000){s.ready && s.input==text && vm.screen=="助手"}
        val id=s.thread.id
        val rehearsal=PlannerCall{client,_,t,_,_,_->
            val plan="""{"plan":{"tripName":"合成行程 · 选车参考","days":[{"dayIndex":1,"city":"柳州","items":[
                {"title":"城际列车","type":"TRANSPORT","subtype":"rail","gate":40,
                 "boarding":"起点站","dropoff":"终点站","durationMinutes":75,
                 "travelWindow":{"earliest":"11:50","latest":"12:15","arriveBy":"13:30"}},
                {"title":"旅客服务处","type":"BUFFER","startTime":"13:50","durationMinutes":15}]}]}}"""
            client.task.signal(DraftAssembly(t).publish(Json.parseToJsonElement(plan).jsonObject))
            awaitCancellation()
        }
        try{
            rule.runOnIdle{s.dispatch(false,rehearsal)}
            rule.waitUntil(20000){s.busy && s.thread.turns.lastOrNull()?.plan!=null}
            rule.onNodeWithText("查看 1 天草案").assertIsDisplayed().performClick()
            rule.waitUntil(10000){vm.screen=="导入预览" && vm.draft?.days?.size==1}
            val row=requireNotNull(vm.draft).days.single().items.first()
            check(!row.locked && row.startTime==null && row.travelWindow!=null && row.service==null)
            rule.onNodeWithText("11:50–12:15 上车",substring=true).performScrollTo().assertIsDisplayed()
            capture("21-window-preview")
            rule.onNodeWithText("查看试算").performClick()
            rule.onNodeWithText("尚余 20 分钟",substring=true).performScrollTo().assertIsDisplayed()
            capture("22-window-trial")
            rule.onNodeWithText("知道了").performClick()
            rule.runOnIdle{vm.back()}
            rule.waitUntil(10000){vm.screen=="助手"}
        }finally{
            erase(s,id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun draftArrivalHintShowsOnlyForItsOriginalPairAndCannotFillTravelTime(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val text="合成慢行草案，只要骨架"
        val walk="沿滨河步道向北，在桥头转往东门"
        rule.runOnIdle{s.open(null,text=text,fresh=true)}
        rule.waitUntil(20000){s.ready && s.input==text && vm.screen=="助手"}
        val id=s.thread.id
        val rehearsal=PlannerCall{client,_,t,_,_,_->
            val plan="""{"plan":{"tripName":"合成行程 · 建议走法","days":[{"dayIndex":1,"city":"柳州","items":[
                {"title":"河畔展馆","startTime":"09:00","durationMinutes":25},
                {"title":"北岸广场","startTime":"10:00","durationMinutes":30,"arrivalHint":"$walk"}]}]}}"""
            client.task.signal(DraftAssembly(t).publish(Json.parseToJsonElement(plan).jsonObject))
            awaitCancellation()
        }
        try{
            rule.runOnIdle{s.dispatch(false,rehearsal)}
            rule.waitUntil(20000){s.busy && s.thread.turns.lastOrNull()?.plan!=null}
            rule.onNodeWithText("查看 1 天草案").assertIsDisplayed().performClick()
            rule.waitUntil(10000){vm.screen=="导入预览" && vm.draft?.days?.size==1}
            rule.onNodeWithText("建议 · $walk").performScrollTo().assertIsDisplayed()
            capture("20-arrival-hint")
            rule.runOnIdle{
                val plan=requireNotNull(vm.draft)
                val d=plan.days.single()
                check(d.items.last().approach==null && plan.warnings.any{it.endsWith(missingTravelSuffix)})
                s.keepDraft(plan.copy(days=listOf(d.copy(items=listOf(d.items.first().copy(title="改为码头"),d.items.last())))))
            }
            rule.waitUntil(10000){vm.draft?.days?.singleOrNull()?.items?.lastOrNull()?.arrivalHint==null}
            rule.onNodeWithText("建议 · $walk").assertDoesNotExist()
            rule.runOnIdle{vm.back()}
            rule.waitUntil(10000){vm.screen=="助手"}
        }finally{
            erase(s,id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun historyReadsOlderRowsOnDemandAndAnErasedNotebookIsNeverRewritten(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val dao=vm.db.dao()
        val time=System.currentTimeMillis()
        val records=(1..24).map{n->
            Conversation(turns=listOf(Exchange("合成历史第 $n 条",null,answer="保留原记录",state="已完成")))
                .row(null).copy(modified=time-n)
        }
        runBlocking{for(row in records)dao.writeNote(row)}
        val current=records.first().id
        val old=records.last().id
        try{
            rule.runOnIdle{s.open(null,selected=current)}
            rule.waitUntil(20000){s.ready && s.thread.id==current}
            rule.onNodeWithContentDescription("对话记录").performClick()
            rule.onNodeWithText("会话记录").assertIsDisplayed()
            rule.waitUntil(15000){rule.onAllNodesWithText("合成历史第 2 条").fetchSemanticsNodes().isNotEmpty()}
            val index=runBlocking{s.historyIds(null,current).indexOf(old)}
            check(index>=0)
            // The sheet also has shortcuts and a current conversation row.
            rule.onNodeWithTag("planning-history").performScrollToKey(old)
            capture("23-history-arrival")
            rule.waitUntil(15000){rule.onAllNodesWithText("合成历史第 24 条").fetchSemanticsNodes().isNotEmpty()}
            capture("23-lazy-history")
            rule.onNodeWithText("合成历史第 24 条").assertIsDisplayed().performClick()
            rule.waitUntil(15000){s.ready && s.thread.id==old}
            check(s.thread.turns.single().answer=="保留原记录")
            runBlocking{dao.eraseNote(old)}
            rule.runOnIdle{
                s.input="删除之后不得重建"
                s.dispatch(false,PlannerCall{_,_,_,_,_,_->error("原会话已删除，不能发请求")})
            }
            rule.waitUntil(15000){!s.busy && "未发送请求" in s.lastError}
            runBlocking{
                check(dao.note(old)==null)
                check(dao.note(current)?.id==current)
                check(s.historyTitle(null,old)==null)
            }
        }finally{
            rule.runOnIdle{s.cancel();s.open(null,fresh=true)}
            rule.waitUntil(20000){s.ready && s.thread.id!=old && s.thread.id!=current}
            runBlocking{for(row in records)dao.eraseNote(row.id)}
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun mappedAlternativeShowsItsConditionWithoutJoiningTheMainSequence(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val morning=ParsedItem("龙潭公园",startTime="09:00",durationMinutes=90)
        val trip=StructuredItinerary(tripName="公园和展览馆",days=listOf(ParsedDay(1,city="柳州",items=listOf(morning))))
        val turn=Exchange("只要草案",null,plan=trip,state="待确认",source="ALONG",answer="请先查看")
        val args=Json.parseToJsonElement("""{"segments":[{"dayIndex":1,"slot":1,"title":"龙潭公园",
            "choice":"晴天沿湖走","condition":"遇雨且场馆开放","fallback":[{"title":"柳州博物馆"}]}]}""").jsonObject
        val revised=DraftAssembly(turn).publish(args).plan!!
        val session=Conversation(turns=listOf(turn.copy(plan=revised)))
        runBlocking{vm.db.dao().writeNote(session.row(null))}
        try{
            rule.runOnIdle{s.open(null,selected=session.id)}
            rule.waitUntil(20000){s.ready && s.thread.id==session.id}
            rule.runOnIdle{s.preview(s.thread.turns.single())}
            rule.waitUntil(15000){vm.screen=="导入预览" && vm.draft!=null}
            rule.onNodeWithTag("draft-stops").performScrollToIndex(1)
            rule.onNodeWithText("查看备选地图").performScrollTo().assertIsDisplayed().performClick()
            rule.onNodeWithText("返回当天地图").assertIsDisplayed()
            rule.onNodeWithText("备选 · 柳州博物馆").assertIsDisplayed()
            rule.onNodeWithText("替代龙潭公园",substring=true).performScrollTo().assertIsDisplayed()
            if(this.args.getString("astra61Screens")=="yes")android.os.SystemClock.sleep(1500)
            capture("24-optional-map")
            rule.onNodeWithText("返回当天地图").performClick()
            rule.onNodeWithText("返回当天地图").assertDoesNotExist()
            check(vm.draft==revised && revised.days.single().items.last().alternative)
            rule.runOnIdle{vm.back()}
            rule.waitUntil(10000){vm.screen=="助手"}
        }finally{
            erase(s,session.id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun interruptedNotebookDoesNotReplay(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val thread=Conversation()
        val pending=Exchange(input,null,task=PlanningTask(thread.id+"-lost",null,"",System.currentTimeMillis()))
        val partial=DraftAssembly(pending).publish(Json.parseToJsonElement("""{"plan":{"days":[$first]}}""").jsonObject)
        val seed=thread.copy(turns=listOf(pending.advance(partial)))
        runBlocking{vm.db.dao().writeNote(seed.row(null))}
        try{
            rule.runOnIdle{s.open(null,selected=thread.id)}
            rule.waitUntil(20000){s.ready && s.thread.id==thread.id}
            rule.onNodeWithText("待恢复").assertExists()
            rule.onNodeWithText("继续处理").performScrollTo().assertIsDisplayed()
            check(!s.busy && !s.consent && s.thread.turns.last().task?.state==PlanningState.INTERRUPTED)
            check(s.ledger.rows().none{it.session==thread.id})
            check(s.thread.turns.last().plan==partial.plan)
            capture("05-recovered")
        }finally{
            erase(s,thread.id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun queuedSupplementIsRestoredFromRoomWithoutSendingTheAbandonedTurn(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val queued=input+"\n补充要求（优先） 次日上午留在江边"
        val session=Conversation(input=queued,consent=s.destination)
        val initial=Exchange(input,null,task=PlanningTask(session.id+"-queued",null,"",System.currentTimeMillis()))
        val signal=DraftAssembly(initial).publish(Json.parseToJsonElement("""{"plan":{"days":[$first]}}""").jsonObject)
        val stopped=initial.advance(signal).advance(PlanningSignal(
            PlanningStage.END,"已保存本次补充",PlanningState.SUPERSEDED,retryable=true))
        runBlocking{vm.db.dao().writeNote(session.copy(turns=listOf(stopped)).row(null))}
        try{
            rule.runOnIdle{s.open(null,selected=session.id)}
            rule.waitUntil(20000){s.ready && s.thread.id==session.id}
            check(!s.busy && !s.consent && s.input==queued)
            rule.runOnIdle{s.ask()}
            rule.waitUntil(10000){s.consent}
            check(s.resending && !s.busy)
            check(s.ledger.rows().none{it.session==session.id})
            var attempts=0
            val resume=PlannerCall{_,body,t,_,_,_->
                attempts++
                check(t.question==queued && t.plan==signal.plan)
                check("次日上午留在江边" in body.toString())
                val restored=DraftAssembly(t).final(Json.parseToJsonElement(
                    """{"summary":"沿江游览","plan":{"days":[$second]}}""").jsonObject)
                t.copy(returned=ASTRA) to restored
            }
            rule.runOnIdle{s.dispatch(false,resume)}
            rule.waitUntil(20000){!s.busy && s.thread.turns.last().task?.state==PlanningState.FINISHED}
            check(attempts==1 && s.thread.turns.last().task?.parentId==stopped.task!!.id)
            check(s.thread.turns.last().plan?.days?.size==2)
        }finally{
            erase(s,session.id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun pendingAccessIsNeverPersistedByCancelOrInvalidInputAndOffIsImmediate(){
        val vm=isolated()
        val s=vm.studio
        val actual=inst.targetContext
        val name="astra-consent-"+java.util.UUID.randomUUID()
        val prefs=actual.getSharedPreferences(name,0)
        // No global settings or weather listeners touched by this test.
        val scoped=object:android.content.ContextWrapper(actual){
            override fun getSharedPreferences(key:String,mode:Int):android.content.SharedPreferences=
                if(key=="layers04")prefs else super.getSharedPreferences(key,mode)
        }
        val prior=actual.getSharedPreferences("along-planning-61",0)
        val previous=prior.getString("session",null)
        var revoked=0
        fun dialog()=PlannerPermissions(scoped){revoked++}
        rule.runOnIdle{s.open(null,text=input,fresh=true)}
        rule.waitUntil(20000){s.ready && s.input==input}
        val id=s.thread.id
        try{
            val cancelled=dialog()
            cancelled.research(true)
            cancelled.routing(true)
            check(!scoped.publicInfoEnabled() && !scoped.autoRoutesEnabled())
            check(!dialog().online && !dialog().routes)
            val invalid=dialog()
            invalid.research(true)
            rule.runOnIdle{
                s.input=" "
                s.dispatch(false,PlannerCall{_,_,_,_,_,_->error("无效输入不应发送")},beforeRequest=invalid::approve)
            }
            check(!scoped.publicInfoEnabled() && s.thread.turns.isEmpty())
            val approved=dialog()
            approved.research(true)
            approved.routing(true)
            approved.approve()
            check(scoped.publicInfoEnabled() && scoped.autoRoutesEnabled())
            val stale=dialog()
            approved.routing(false)
            approved.research(false)
            check(!scoped.publicInfoEnabled() && !scoped.autoRoutesEnabled() && revoked==1)
            stale.approve()
            check(!scoped.publicInfoEnabled() && !scoped.autoRoutesEnabled())
            prefs.edit().remove("research").putBoolean("online",true).apply()
            val legacy=dialog()
            check(legacy.online)
            legacy.research(false)
            check(!scoped.publicInfoEnabled() && revoked==2)
        }finally{
            erase(s,id)
            prior.edit().putString("session",previous).commit()
            actual.deleteSharedPreferences(name)
        }
    }

    @Test fun unconfiguredPreviewRetainsDayAndUnsentInputAcrossSettings(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val text="这条尚未发送的补充要保留"
        val session=Conversation(input=text)
        val plan=Exchange(input,null,source=ParserType.ALONG.name).interpret(
            "初步安排\n@@PLAN\n"+"""{"days":[$first,$second]}""",null)
        val seed=plan.copy(task=PlanningTask("settings",null,"",plan.at)
            .advance(PlanningSignal(PlanningStage.END,"已有安排",PlanningState.FINISHED)))
        runBlocking{vm.db.dao().writeNote(session.copy(turns=listOf(seed)).row(null))}
        try{
            rule.runOnIdle{s.open(null,selected=session.id)}
            rule.waitUntil(20000){s.ready && s.thread.id==session.id}
            rule.onNodeWithText("D2  柳州滨江公园",substring=true).performScrollTo().performClick()
            rule.waitUntil(10000){vm.screen=="导入预览"}
            rule.onNodeWithText("第 2 天").assertIsSelected()
            rule.onNodeWithText("补齐当天分时建议").performClick()
            rule.onNodeWithText("继续离线编辑").assertIsDisplayed().performClick()
            rule.onNodeWithText("第 2 天").assertIsSelected()
            rule.onNodeWithText("补齐当天分时建议").performClick()
            rule.onNodeWithText("去设置").assertIsDisplayed().performClick()
            rule.waitUntil(10000){vm.screen=="设置"}
            rule.onNodeWithText("AI 和地图服务").assertIsDisplayed()
            rule.onNodeWithContentDescription("返回").performClick()
            rule.waitUntil(10000){vm.screen=="导入预览"}
            rule.onNodeWithText("第 2 天").assertIsSelected()
            check(vm.draft==plan.plan && s.input==text && !s.busy)
            rule.onNodeWithText("改改想法").performClick()
            rule.waitUntil(10000){vm.screen=="助手"}
            check(s.input==text && s.thread.turns.size==1 && !s.busy)
            check(s.ledger.rows().none{it.session==session.id})
        }finally{
            erase(s,session.id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun newRequestCanKeepInterruptedDaysAndCompareBothUnsavedVersions(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val extra="改成一天，保留第一天"
        val session=Conversation(input=extra)
        val plan=Exchange(input,null,source=ParserType.ALONG.name).interpret(
            "初步安排\n@@PLAN\n"+"""{"days":[$first,$second]}""",null)
        val seed=plan.copy(task=PlanningTask("resume-list",null,"",plan.at)).afterRestart()
        runBlocking{vm.db.dao().writeNote(session.copy(turns=listOf(seed)).row(null))}
        try{
            rule.runOnIdle{s.open(null,selected=session.id)}
            rule.waitUntil(20000){s.ready && s.thread.id==session.id}
            rule.runOnIdle{s.ask()}
            rule.waitUntil(10000){s.consent}
            val option=rule.onNodeWithText("接着上次的 2 天草案安排")
            option.assertIsOn().performClick().assertIsOff()
            check(!s.resending && s.input==extra && !s.busy)
            option.performClick().assertIsOn()
            check(s.resending && !s.busy)
            val shrink=PlannerCall{_,body,t,_,_,_->
                check(t.task?.parentAt==seed.at && t.plan==seed.plan)
                check("改成一天" in t.question && "龙潭公园" in body.toString())
                val draft=DraftAssembly(t)
                val raw=draft.final(Json.parseToJsonElement(
                    """{"summary":"仅保留首日的公园，第二天不再安排","throughDay":1,"requestQuote":"改成一天"}""").jsonObject)
                t.copy(cut=draft.pendingCut) to raw
            }
            rule.runOnIdle{s.dispatch(false,shrink)}
            rule.waitUntil(20000){!s.busy && vm.screen=="导入预览"}
            check(vm.draft?.days?.size==1 && s.thread.turns.size==2)
            rule.onNodeWithText("对照草案").performClick()
            rule.onNodeWithText("柳州滨江公园",substring=true).assertIsDisplayed()
            capture("09-shorter-draft")
            rule.onNodeWithText("切换到原稿 2 天").performClick()
            rule.waitUntil(10000){vm.draft?.days?.size==2 && s.activeProposal==seed.at}
            rule.onNodeWithText("第 2 天").performClick().assertIsSelected()
            rule.onNodeWithText("对照草案").performClick()
            rule.onNodeWithText("切换到调整稿 1 天").performClick()
            rule.waitUntil(10000){vm.draft?.days?.size==1 && s.activeProposal!=seed.at}
            check(s.thread.turns.first()==seed && s.ledger.rows().none{it.session==session.id})
            rule.onNodeWithText("改改想法").performClick()
            rule.waitUntil(10000){vm.screen=="助手"}
        }finally{
            erase(s,session.id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun localLongImageMasksAndReusesAnIdenticalVerifiedImport(){
        val s=isolated().studio
        val ctx=inst.targetContext
        val prefs=ctx.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val dir=File(ctx.cacheDir,"exports").apply{mkdirs()}
        val page=File.createTempFile("astra61-local-",".png",dir)
        val copy=File.createTempFile("astra61-copy-",".png",dir)
        val question="识别长图里的旅行安排"
        rule.runOnIdle{s.open(null,text=question,fresh=true)}
        rule.waitUntil(20000){s.ready && s.input==question}
        val id=s.thread.id
        try{
            val bmp=Bitmap.createBitmap(940,3210,Bitmap.Config.ARGB_8888)
            try{
                val canvas=Canvas(bmp)
                val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=38f}
                canvas.drawColor(Color.WHITE)
                for(i in 1..39){
                    val text=if(i==20)"遮挡区域变量兰花和菊花" else
                        "第 $i 段，沿湖岸步行，途经游客中心与北门"
                    canvas.drawText(text,28f,i*80f,paint)
                }
                page.outputStream().use{out->check(bmp.compress(Bitmap.CompressFormat.PNG,100,out))}
                page.copyTo(copy,overwrite=true)
            }finally{bmp.recycle()}
            val uris=listOf(page,copy).map{FileProvider.getUriForFile(ctx,ctx.packageName+".files",it)}
            val visual=runBlocking{prepareImages(ctx,uris,true,false,id,question)}
            check(visual.slices.size==3 && visual.duplicates==3 && visual.text.isBlank())
            val decoded=Base64.decode(visual.slices[1],Base64.NO_WRAP)
            val middle=BitmapFactory.decodeByteArray(decoded,0,decoded.size)
            try{
                check(middle.width==940 && middle.height==1500)
                check(Color.red(middle.getPixel(700,142))<16)
                check(Color.red(middle.getPixel(5,900))>230)
            }finally{middle.recycle()}
            val local=runBlocking{prepareImages(ctx,uris,true,true,id,question)}
            check(local.proof!=visual.proof && local.duplicates==3)
            check(local.read>0 || local.slices.isNotEmpty())
            check("兰花和菊花" !in local.text)
            check(local.visualPixels in 0..local.originalPixels)
            if(local.scans.any{it.agreed>0})check(local.slices.isNotEmpty())
            val duplicate=runBlocking{
                prepareImages(ctx,uris,true,true,id,question,setOf(requireNotNull(local.proof)))
            }
            check(duplicate.matched && duplicate.proof==local.proof && duplicate.duplicates==3)
            check(duplicate.text.isEmpty() && duplicate.scans.isEmpty() && duplicate.slices.isEmpty())
            inst.sendStatus(0,android.os.Bundle().apply{
                putString("stream","OCR read=${local.read}  visual=${local.slices.size}  pixels=${local.visualPixels}/${local.originalPixels}  duplicates=${local.duplicates}  counts=${local.scans}\n")
            })
            var attempts=0
            val importer=PlannerCall{_,body,t,_,_,_->
                check(t.category=="导入" && t.task?.hasImages==true)
                check("data:image/jpeg;base64," in body.toString())
                attempts++
                t.copy(returned=ASTRA) to "导入示例\n@@PLAN\n"+"""{"days":[$first]}"""
            }
            repeat(2){n->
                rule.runOnIdle{
                    s.mode="导入";s.input=question;s.images=uris;s.localOcr=false;s.mask=true
                    s.dispatch(false,importer)
                    s.readingHistory=true
                }
                rule.waitUntil(30000){!s.busy && s.thread.turns.size==n+1}
                val t=s.thread.turns.last()
                check(t.plan!=null && t.imageProof==visual.proof && t.task?.state==PlanningState.FINISHED)
                check(t.plan.days.single().items.single().title=="龙潭公园")
                if(n==1){
                    check("复用" in t.answer)
                    check(t.task?.metrics?.verifiedImports==1)
                }
            }
            check(attempts==1 && s.ledger.rows().none{it.session==id})
            rule.runOnIdle{
                s.mode="导入";s.input=question;s.images=uris;s.localOcr=false;s.mask=true
                s.freshOnce=true
                s.dispatch(false,PlannerCall{client,body,t,book,draw,progress->
                    check(client.task.refresh)
                    importer.run(client,body,t,book,draw,progress)
                })
                s.readingHistory=true
            }
            rule.waitUntil(30000){!s.busy && s.thread.turns.size==3}
            check(attempts==2 && !s.freshOnce && s.thread.turns.last().task?.metrics?.verifiedImports==0)
            check(s.thread.turns.last().task?.state==PlanningState.FINISHED)
            val stored=s.thread.row(null).payload
            check("base64" !in stored && "兰花和菊花" !in stored)
        }finally{
            page.delete()
            copy.delete()
            erase(s,id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun explicitDaySwitchShowsTheCurrentAnswerWithoutAutoScrollOrWrite(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val oldTrip=vm.chosen.value
        val dao=vm.db.dao()
        val trip=TripEntity(java.util.UUID.randomUUID().toString(),"跨日预览",TripStatus.DRAFT,createdAt="a",updatedAt="a")
        val days=(1..3).map{DayEntity("d$it-"+trip.id,trip.id,it,sortOrder=it)}
        val first=ItemEntity("a-"+trip.id,trip.id,days[1].id,PoolState.SCHEDULED,ItemType.FOOD,"早茶店",
            sortOrder=1,startLocalTime="08:00",durationMinutes=45,createdAt="",updatedAt="")
        val last=first.copy(id="b-"+trip.id,dayId=days[2].id,title="泉州开元寺",city="泉州",
            type=ItemType.SIGHTSEEING,startLocalTime="08:45",durationMinutes=120)
        val session=Conversation(turns=listOf(Exchange("原先安排",null,at=1L,state="已采纳",
            answer="先前可复用的路线和资料。".repeat(180))))
        runBlocking{
            dao.upsertTrip(trip)
            dao.upsertDays(days)
            dao.upsertItems(listOf(first,last))
            dao.writeNote(session.row(trip.id))
        }
        try{
            rule.runOnIdle{vm.choose(trip.id)}
            rule.waitUntil(15000){vm.book.value?.let{it.trip.id==trip.id && it.items.size==2}==true}
            rule.runOnIdle{
                vm.select(days[1].id)
                vm.scope="当天"
                s.open(trip.id,text="今天晚了45分钟，还想去开元寺多逛半小时",selected=session.id)
            }
            rule.waitUntil(15000){s.ready && s.thread.id==session.id}
            var attempts=0
            val planner=PlannerCall{client,body,t,_,_,_->
                when(++attempts){
                    1->{
                        check(last.id !in client.task.changeScope.orEmpty())
                        check("本轮改动范围仅限第 2 天" in body.toString())
                        delay(400)
                        t to "开元寺在第 3 天。"
                    }
                    2->{
                        check(last.id in client.task.changeScope.orEmpty() && first.id !in client.task.changeScope.orEmpty())
                        check(t.task?.fromDay==days[1].id && t.focusDay==days[2].id)
                        check("原日期的延误" in body.toString())
                        t.copy(applyRequested=true) to """先看新的时间。
@@PATCH
[{"kind":"stop","id":"${last.id}","set":{"durationMinutes":"150"}}]"""
                    }
                    else->error("unexpected send")
                }
            }
            rule.runOnIdle{s.dispatch(false,planner)}
            rule.waitUntil(15000){!s.busy && attempts==1}
            rule.waitForIdle()
            // No performScrollTo here. The previous tall answer must not
            // prevent the new scope and action from appearing automatically.
            rule.onNodeWithText("改到第 3 天").assertIsDisplayed()
            capture("11-select-day")
            rule.onNodeWithText("改到第 3 天").performClick()
            rule.waitUntil(5000){s.consent}
            rule.onNodeWithText("仅预览第 3 天").assertIsDisplayed()
            check(vm.dayId==days[1].id && attempts==1)
            capture("12-day-consent")
            rule.onNodeWithText("取消").performClick()
            rule.waitUntil(5000){!s.consent && s.scopeSwitch==null}
            check(vm.dayId==days[1].id && attempts==1)
            rule.onNodeWithText("改到第 3 天").performClick()
            rule.waitUntil(5000){s.consent}
            rule.runOnIdle{s.dispatch(false,planner)}
            rule.waitUntil(15000){!s.busy && attempts==2}
            val reply=s.thread.turns.last()
            check(reply.state=="待确认" && reply.patch.single().id==last.id)
            check(vm.dayId==days[2].id && vm.book.value?.stop(last.id)?.durationMinutes==120)
            rule.onNodeWithText("核对方案").assertIsDisplayed()
            rule.onNodeWithText("拒绝").assertIsDisplayed()
            rule.onNodeWithText("看改动").assertDoesNotExist()
            capture("13-day-preview")
        }finally{
            if(s.thread.id==session.id)erase(s,session.id)
            rule.runOnIdle{
                vm.go("旅行",true)
                oldTrip?.let{vm.choose(it)}
            }
            runBlocking{dao.eraseNote(session.id);dao.deleteTrip(trip)}
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun offlinePreflightCanWaitOrContinueWithoutRepeatingPendingLookup(){
        val vm=isolated()
        val s=vm.studio
        val prefs=inst.targetContext.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        rule.runOnIdle{s.open(null,text=input,fresh=true)}
        rule.waitUntil(15000){s.ready && vm.screen=="助手"}
        val id=s.thread.id
        val supply=CompletableDeferred<Unit>()
        var connected=false
        var sends=0
        var searches=0
        val planner=PlannerCall{client,body,t,_,_,_->
            client.network={connected}
            PlanningEngine(t,null,client.task,send={_,_,_->
                val calls=when(++sends){
                    1->listOf(Invocation("d1","publish_partial","""{"plan":{"days":[$first]}}"""),
                        Invocation("web","research","""{"city":"柳州","place":"滨江公园","topic":"交通入口"}"""))
                    2->throw GatewayFailure("当前离线",false,"offline")
                    3->{
                        check(connected)
                        supply.complete(Unit)
                        listOf(Invocation("d2","publish_partial","""{"plan":{"days":[$second]}}"""))
                    }
                    4->listOf(Invocation("final","propose","""{"summary":"两天已排妥"}"""))
                    else->error("no duplicate send")
                }
                Answer("",Meter(),calls)
            },lookup={
                searches++
                supply.await()
                Observation("本机模拟检索","待核资料已返回",PlanningStage.SEARCH,block="本机模拟检索")
            },draftAfterMillis=10L).run(body)
        }
        try{
            rule.runOnIdle{s.dispatch(false,planner)}
            rule.waitUntil(20000){s.awaitingNetwork && s.busy}
            check(s.thread.turns.last().plan!!.days.size==1)
            rule.onNodeWithText("暂停").assertIsDisplayed()
            rule.onNodeWithText("查看 1 天草案").assertIsDisplayed()
            capture("14-offline-draft")
            rule.onNodeWithText("联网后继续").assertIsDisplayed().performClick()
            rule.onNodeWithText("继续等待").performClick()
            check(sends==2 && searches==1 && s.awaitingNetwork)
            rule.onNodeWithText("联网后继续").performClick()
            rule.onNodeWithText("确认继续").performClick()
            rule.waitUntil(5000){s.lastError.contains("仍处于离线状态")}
            check(sends==2 && !supply.isCompleted)
            rule.runOnIdle{connected=true}
            rule.onNodeWithText("联网后继续").performClick()
            capture("15-reconnect-consent")
            rule.onNodeWithText("确认继续").performClick()
            rule.waitUntil(20000){!s.busy && !s.awaitingNetwork}
            check(sends==4 && searches==1)
            check(s.thread.turns.last().plan!!.days.size==2)
            check("本机模拟检索" in s.thread.turns.last().research)
        }finally{
            supply.complete(Unit)
            if(vm.screen=="导入预览")rule.runOnIdle{vm.back()}
            erase(s,id)
            prefs.edit().putString("session",previous).commit()
        }
    }

    @Test fun interruptedWireKeepsAnEditableDayAndNeedsConsentBeforeResuming(){
        val vm=isolated()
        val s=vm.studio
        val ctx=inst.targetContext
        val prefs=ctx.getSharedPreferences("along-planning-61",0)
        val previous=prefs.getString("session",null)
        val initial="""{"dayIndex":1,"items":[{"type":"NOTE","title":"抵达后休息","startTime":"10:00","durationMinutes":20}]}"""
        val later="""{"dayIndex":2,"items":[{"type":"NOTE","title":"返程前整理","startTime":"09:00","durationMinutes":20}]}"""
        var step=0
        val wire=MemoryGateway{request->
            check(request.endpoint=="chat/completions")
            when(step++){
                0->chatStream(Invocation("first","publish_partial","""{"plan":{"days":[$initial]}}"""))
                1->brokenChat()
                2->{
                    check("抵达后休息" in request.body.toString())
                    chatStream(Invocation("finish","propose","""{"summary":"利落的两天","plan":{"days":[$later]}}"""))
                }
                else->error("unexpected replay")
            }
        }
        val replay=PlannerCall{client,body,t,book,draw,progress->
            Chat(wire,client.task).agent(ctx,body,t,book,draw,progress)
        }
        rule.runOnIdle{s.open(null,text=input,fresh=true)}
        rule.waitUntil(20000){s.ready && vm.screen=="助手" && s.input==input}
        val id=s.thread.id
        try{
            rule.runOnIdle{s.dispatch(false,replay)}
            rule.waitUntil(30000){!s.busy && s.thread.turns.lastOrNull()?.task?.state==PlanningState.INTERRUPTED}
            val first=s.thread.turns.last()
            check(first.plan?.days?.size==1 && first.task?.confirmedUnsent==false)
            check(first.task!!.events.none{"unfinished" in it.message})
            check(wire.calls.size==2)
            val lost=s.ledger.rows().filter{it.session==id}.cost()
            check(lost.knownTotal==140L && lost.missingTotal==1 && lost.interrupted==1)
            rule.onNodeWithText("继续处理").performScrollTo().assertIsDisplayed()
            capture("06-interrupted-wire")
            rule.onNodeWithText("继续处理").performClick()
            rule.waitUntil(10000){s.consent}
            check(s.resending && !s.busy && wire.calls.size==2)
            capture("07-resume-consent")
            rule.runOnIdle{s.dispatch(false,replay)}
            rule.waitUntil(30000){!s.busy && s.thread.turns.lastOrNull()?.task?.state==PlanningState.FINISHED}
            val last=s.thread.turns.last()
            check(last.task?.parentId==first.task!!.id)
            check(last.plan?.days?.size==2)
            check(wire.calls.size==3 && wire.calls.all{it.session==id})
            val total=s.ledger.rows().filter{it.session==id}.cost()
            check(total.knownTotal==280L && total.missingTotal==1 && total.retries==0)
            capture("08-resumed-wire")
        }finally{
            erase(s,id)
            prefs.edit().putString("session",previous).commit()
        }
    }
}
