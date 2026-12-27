package com.example.tripexecutor

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.Exchange
import com.example.tripexecutor.provider.VisitOption
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import java.io.File
import java.util.UUID

/**
 * Offline UI journeys for a fresh disposable, disconnected debug emulator.
 * No remote stub, account, received text, real photo or exported data is required.
 * No provider requests or external shares are sent. Temporary journeys are removed after each run.
 * Pictures are written to the test app's private cache, one per observed state.
 */
class AiCoverage80Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    private val args get()=InstrumentationRegistry.getArguments()
    private lateinit var vm:MainViewModel
    private val cloud get()=vm.cloud
    private val studio get()=vm.studio
    private val fixtureKeys=mutableSetOf<String>()
    private val marker="offline-ai-coverage-"+id()
    private var installed=false
    private var entered=false
    private var priorTrip:String?=null
    private val tripName="古城散步 · "+id().take(6)
    private fun id()=UUID.randomUUID().toString()

    @Before fun setup(){
        Assume.assumeTrue(args.getString("aiCoverage80")=="yes")
        check(context.packageName.endsWith(".debug") && Build.MODEL.contains("sdk",true))
        vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        rule.waitUntil(25_000){vm.libraryReady && cloud.ready}
        rule.runOnIdle{
            check(!studio.configured && !studio.busy && !cloud.authorized && cloud.history.isEmpty())
            check(!cloud.privateMode && vm.draft==null && !cloud.active)
            priorTrip=vm.chosen.value
            entered=true
        }
    }
    @After fun clean(){
        if(!entered)return
        if(installed){
            check(vm.keys.get("ALONG")==marker)
            vm.keys.delete("ALONG")
        }
        val created=rule.runOnIdle{
            cloud.preparing=null
            studio.cloudConsent=null
            studio.materialQuestion=null
            cloud.clearDraft()
            vm.draft=null
            vm.review=null
            vm.go("旅行",true)
            fixtureKeys.forEach{cloud.publish(it,null)}
            if(cloud.privateMode)cloud.privateMode(false)
            if(installed)cloud.credentialsChanged()
            priorTrip?.let(vm::choose)
            vm.trips.value.singleOrNull{it.name==tripName || it.name=="2027 "+tripName}
        }
        if(created!=null)runBlocking{
            val saved=vm.store.read(created.id).trip
            check(saved.name==created.name && saved.id==created.id)
            vm.repo.deleteTrip(saved)
        }
        pendingUris.forEach { uri -> context.contentResolver.delete(uri,null,null) }
    }
    private fun markerOnly(){
        check(!installed && !studio.configured && !cloud.authorized)
        vm.keys.put("ALONG",marker)
        installed=true
    }
    /** Local encrypted store only. No device identity or remote transaction is ever provisioned. */
    private fun useLocalStore(seed:(CloudVault)->Unit={}){
        rule.waitUntil(12_000){!cloud.connected}
        markerOnly()
        val vault=CloudVault.create(context,CloudVault.owner(marker))
        check(vault.identity==null && vault.list().isEmpty())
        seed(vault)
        rule.runOnIdle{cloud.credentialsChanged()}
        rule.waitUntil(15_000){cloud.ready}
        check(!cloud.connected && !cloud.authorized)
    }
    private fun find(m:SemanticsMatcher):SemanticsNodeInteraction{
        val hits=rule.onAllNodes(m)
        rule.waitUntil(9_000){hits.fetchSemanticsNodes().isNotEmpty()}
        return hits.onFirst()
    }
    private fun visible(m:SemanticsMatcher):SemanticsNodeInteraction{
        val hit=find(m)
        if(!hit.isDisplayed())hit.performScrollTo()
        return hit.assertIsDisplayed()
    }
    private fun tag(name:String)=find(hasTestTag(name))
    private fun label(text:String,part:Boolean=false)=visible(hasText(text,substring=part))
    private fun tap(value:String){label(value).performClick();rule.waitForIdle()}
    private fun icon(text:String)=visible(hasContentDescription(text)).performClick()
    private fun detail(m:SemanticsMatcher):SemanticsNodeInteraction{
        tag("cloud:detail").performScrollToNode(m)
        return visible(m)
    }
    private fun detail(text:String)=detail(hasText(text))
    private fun back(){Espresso.pressBack();rule.waitForIdle()}
    private fun shot(name:String){
        rule.waitForIdle()
        SystemClock.sleep(470)
        capture(name)
    }
    private fun capture(name:String){
        val file=File(File(context.cacheDir,"ai-coverage80").apply{mkdirs()},name+".png")
        val image=checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try{
            file.outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
        }finally{image.recycle()}
        check(file.length()>1024)
    }
    private fun seed()=CloudJob(id(),id(),"在泉州慢走一天，想看古寺和老街，下午留足回车站的时间。",
        System.currentTimeMillis()-107_000,remote="pln_"+id().replace("-",""),version=1,
        progress="正在核对开放时间和到站余量",status="running",attempt=1,cursor=4,
        events=listOf("明确出发时间","核对寺院开放安排","比较两种接驳方式","安排午餐与步行路线")
            .mapIndexed{i,value->CloudEvent(i+1L,System.currentTimeMillis()/1000-95+i*20,"plan",value,1)},
        traces=listOf(CloudTrace(System.currentTimeMillis()-106_000,"d11e4bf2",1,1,"收到提交回执",200),
            CloudTrace(System.currentTimeMillis()-18_000,"d11e4bf2",1,4,"核对最近进展",200)))
    private fun publish(job:CloudJob){
        fixtureKeys+=job.key
        cloud.publish(job.key,job)
    }
    private fun render(job:CloudJob,result:CloudResult?=null){
        rule.runOnIdle{
            publish(job)
            cloud.selected=job.key
            cloud.detail=result
            if(vm.screen!="规划进度")vm.go("规划进度")
        }
        tag("cloud:detail").assertIsDisplayed()
    }

    @Test fun submissionPausesAndDeletionDoNotDispatchCommands(){
        val job=seed()
        val sending=job.copy(remote=null,status="sending",progress="",events=emptyList(),traces=emptyList(),version=0)
        render(sending)
        label("只有收到回执后",true)
        shot("01-receipt-pending") // cloud.wait
        render(job)
        tag("cloud:accepted").assertIsDisplayed()
        label("暂停")
        shot("02-running") // cloud cloud.running cloud.receipt
        tap("停止")
        label("停止这次规划？")
        shot("03-stop") // cloud.stop
        tap("返回")
        render(job.copy(status="pause_requested",inFlight=true,progress="正在收尾，已暂停后续步骤"))
        label("立即中断")
        shot("04-stopping-work") // cloud.pause
        tap("立即中断")
        label("立即中断本次请求？")
        shot("05-interrupt") // cloud.interrupt
        tap("返回")
        render(job.copy(status="paused",progress="已保留当前结果，可以随时继续。"))
        label("继续")
        shot("06-paused") // cloud.pause
        render(job.copy(status="stopping",inFlight=true,progress="停止请求已送达，等待确认。"))
        label("正在等服务端确认",true)
        shot("07-stop-request") // cloud.cancelled
        render(job.copy(status="cancelled",progress="已停止这次规划，已完成的部分可以查看。"))
        label("回到会话")
        shot("08-stopped") // cloud.cancelled
        icon("更多规划操作")
        tap("删除规划")
        label("删除这份规划记录？")
        shot("09-confirm-deletion") // cloud.delete
        tap("返回")
        render(job.copy(status="unknown",progress="连接未能恢复，暂时无法核对上次请求的计费结果。"))
        label("连接未能恢复",true)
        shot("10-no-receipt") // cloud.unknown
        rule.runOnIdle{
            check(cloud.selectedJob?.command==null)
            cloud.publish(job.key,null)
        }
        label("记录已移除",true)
        shot("11-removed") // cloud.missing
    }

    @Test fun supplementsEventLogAndDeviceReceipts(){
        val job=seed().copy(status="waiting",progress="下午几点需要回到车站？",
            supplements=listOf("把西街放在午饭后"),heldSupplement="下午五点前回到泉州站")
        render(job)
        label("补充未确认",true)
        shot("12-unsent-followup") // cloud.supplement.pending
        detail("取回未确认的补充").performClick()
        tag("cloud:supplement").assertTextContains(job.heldSupplement)
        detail("提交补充").assertIsEnabled()
        shot("13-followup") // cloud.supplement
        detail(hasContentDescription("更多规划操作")).performClick()
        tag("cloud:job-tools").assertIsDisplayed()
        label("撤回补充")
        shot("14-planning-actions") // cloud.more cloud.undo
        back()
        detail(hasContentDescription("查看原始要求")).performClick()
        detail("最近记录").performClick()
        detail("明确出发时间")
        label("收起记录")
        shot("15-events") // cloud.events
        detail("本机同步记录").performClick()
        detail(hasText("收到提交回执",substring=true))
        label("任务尾号",true)
        shot("16-local-log") // cloud.diag
        rule.runOnIdle{check(cloud.selectedJob==job)}
    }

    @Test fun migratedAndPrivateHistoryRemainDistinct(){
        val job=seed().copy(status="completed",legacy=true,localOnly=true,progress="可在本机阅读",
            question="泉州小城漫游的旧版记录")
        rule.runOnIdle{
            cloud.privateMode(true)
        }
        rule.waitUntil(10_000){cloud.ready}
        rule.runOnIdle{
            publish(job)
            publish(seed().copy(status="completed",localOnly=true,userCopy=true,question="寺院与老街的本机编辑稿"))
            vm.go("规划记录")
        }
        tag("cloud:history").assertIsDisplayed()
        label("旧版记录")
        label("本机模式中",true)
        shot("17-private-history") // cloud.legacy cloud.local
        tap("进行中")
        label("暂无符合条件的记录")
        shot("18-private-filter") // cloud.filter
        tap("全部")
        tap(job.question)
        label("本机模式已暂停同步",true)
        shot("19-legacy") // cloud.legacy
    }

    private fun packet():JsonObject{
        val plan=cloudCodec.parseToJsonElement("""{
          "tripName":"泉州古城散步",
          "days":[{"dayIndex":1,"city":"泉州","items":[
            {"title":"开元寺","startTime":"09:00","durationMinutes":80,"notes":"先看双塔，在树荫下休息。"},
            {"title":"西街","startTime":"11:00","durationMinutes":85,"notes":"在老街慢走，午餐后休息。"},
            {"title":"泉州至厦门","type":"TRANSPORT","boarding":"泉州站","dropoff":"厦门站",
             "service":"示例班次","startTime":"17:30","durationMinutes":60,"notes":"到站后核对大屏上的检票口。"}
          ]}]
        }""").jsonObject
        val usage=cloudCodec.parseToJsonElement("""{
            "total":2150,"input":1560,"output":590,"cached":480,"rounds":2,
            "calls":[{"stage":"plan","model":"local-sample","effort":"high","total":1280,"input":880,
              "output":400,"cached":320,"reasoning":112,"elapsed":8.8},
              {"stage":"verify","model":"local-sample","effort":"medium","total":870,"input":680,
              "output":190,"cached":160,"reasoning":38,"elapsed":4.7}]
        }""").jsonObject
        val text="""
            ## 早上从开元寺开始
            从西街一侧进入，先沿中轴慢走，再分别看东西两座塔。[1]

            | 时段 | 停留 | 建议路线 | 出入口 | 补充说明 |
            | --- | --- | --- | --- | --- |
            | 09:00 | 80 分钟 | 双塔与庭院 | 西街入口 | 预留休息 |
            | 11:00 | 85 分钟 | 西街散步 | 钟楼方向 | 沿途午餐 |
            | 17:30 | 60 分钟 | 前往厦门 | 站内核对 | 留意检票 |

            ## 中午在老街找一间小店
            走到钟楼前可以折回巷子里吃午饭，炎热时在室内歇一会儿。

            - 避开最热的时段，带好水和遮阳用品。
            - 若遇阵雨，可以推迟下午的散步。

            ## 下午留出进站时间
            离开古城之前先核对返程班次。进站的时间应当包括安检和找站台。

            > 以上为本地界面样本，车次和时间仅供演示。
        """.trimIndent()
        return buildJsonObject{
            put("plan",plan);put("digest",plan.planDigest());put("version",1);put("complete",true)
            put("guide",text);put("usage",usage)
            put("notes",buildJsonArray{add("出发前再次确认开放日。");add("车次与检票口以车站公告为准。")})
            put("sources",buildJsonArray{add(buildJsonObject{
                put("url","https://example.org/visit");put("title","古城参观指引 · 示例")
            })})
            put("checkedSources",buildJsonArray{add(buildJsonObject{
                put("url","https://example.org/walk");put("title","老街步行路线 · 示例")
            })})
        }
    }
    private fun finished()=seed().copy(status="completed",localOnly=true,remote=null,hasResult=true,
        progress="攻略已整理好",resultVersion=1,resultStatus="completed",sensitive=true)
    private fun document(job:CloudJob):CloudResult{
        val result=job.decodeResult(packet())
        check(result.draft!=null && result.sources.size==1 && result.blocks.any{it.links.isNotEmpty()})
        return result.copy(stationLinks=listOf(CloudSource("老城景点位置 · 示例","https://example.org/map")))
    }

    @Test fun readingGuideWithReferencesTablesAndRestoration(){
        val seed=finished()
        val result=document(seed)
        val job=seed.copy(brief=result.brief)
        render(job,result)
        tap("出发前再核对 2 项")
        label("出发前再次确认开放日。")
        shot("20-reader-notes") // reader.notices
        detail("example.org").performClick()
        detail("古城参观指引 · 示例")
        label("收起引用")
        shot("21-reference") // reader.references
        tap("收起引用")
        val table=result.blocks.indexOfFirst{it.kind==GuideType.TABLE}
        check(table>0)
        tag("cloud:detail").performScrollToIndex(table+1)
        val row=tag("cloud:block-"+table).assertIsDisplayed()
        tag("cloud:guide-table").assertIsDisplayed()
        shot("22-table") // reader.table
        row.performTouchInput{swipeLeft()}
        shot("23-table-scroll") // reader.table
        val start=row.fetchSemanticsNode().boundsInRoot.top
        tag("cloud:tab-sources").performClick()
        label("攻略引用 · 1")
        shot("24-sources") // reader.sources
        tap("地图与场馆参考")
        tap("检索时查过的页面")
        detail("老街步行路线 · 示例")
        label("老城景点位置 · 示例")
        shot("25-source-groups") // reader.sources.extra
        tag("cloud:tab-guide").performClick()
        val restored=tag("cloud:block-"+table).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        Assert.assertEquals(start,restored,3f)
        shot("26-reading-position") // reader.restore
        detail("复制攻略").assertIsEnabled()
        label("回到开头")
        shot("27-copy-controls") // reader.copy
        tap("回到开头")
        label("出发前再核对 2 项")
    }

    @Test fun partialVersionsAndModelStatistics(){
        val base=finished()
        val result=document(base)
        val job=base.copy(localOnly=false,remote="pln_"+id().replace("-",""),resultStatus="running",
            brief=result.brief)
        render(job,result)
        label("此处是阶段稿",true)
        shot("28-partial") // reader.partial cloud.replace
        val done=job.copy(resultStatus="completed")
        render(done,result)
        rule.onAllNodesWithText("此处是阶段稿",substring=true).assertCountEquals(0)
        tag("cloud:tab-history").performClick()
        detail("任务用量").performClick()
        detail("各轮调用")
        detail(hasText("推理中",substring=true))
        detail(hasText("4.7 秒",substring=true)).assertIsDisplayed()
        label("服务未提供结算金额",true)
        shot("29-rounds") // cloud.rounds
        val older=finished().copy(legacy=true,brief=result.brief.copy(meter=null))
        render(older,result.copy(usage=null,brief=checkNotNull(older.brief)))
        tag("cloud:tab-history").performClick()
        detail(hasText("未收到用量明细",substring=true))
        shot("30-no-billing") // cloud.usage.error
    }

    @Test fun guideMapUsesRealStationSheetAndReadOnlyTicket(){
        val base=finished()
        val raw=document(base)
        val itinerary=checkNotNull(raw.draft)
        val day=itinerary.days.single()
        val temple=day.items.first().copy(city="泉州",siteGuide=SiteGuide("开元寺","泉州",
            listOf(SiteGuideStep("山门","visit","从西街一侧进入"),SiteGuideStep("大雄宝殿","walk","沿中轴向北"),
                SiteGuideStep("东西双塔","visit","在庭院休息")),
            "https://example.org/guide","示例导览","2026-12-01","路线仅供示意，请遵循现场指引。"))
        val rail=day.items.last().copy(type=ItemType.TRANSPORT,boarding="泉州站",dropoff="厦门站",
            evidence=listOf(TravelEvidence("候选上车站台","东广场 · 轮椅通道需现场确认","https://example.org/east",
                "2026-12-01",pageTitle="东广场"),
                TravelEvidence("候选上车站台","西广场 · 联系服务台","https://example.org/west",
                    "2026-12-01",pageTitle="西广场"),
                TravelEvidence("站内换乘","下车后先核对换乘指示牌。","https://example.org/train",
                    "2026-12-01",pageTitle="换乘说明")))
        val enriched=itinerary.copy(days=listOf(day.copy(items=listOf(temple,day.items[1],rail))))
        val result=raw.copy(draft=enriched)
        val job=base.copy(brief=result.brief)
        render(job,result)
        tag("cloud:tab-map").performClick()
        tag("cloud:route-map").assertIsDisplayed()
        rule.waitUntil(12_000){
            rule.onAllNodesWithText("正在绘制地图",substring=true).fetchSemanticsNodes().isEmpty()
        }
        shot("31-map") // reader.map
        label("D1 ",true).performClick()
        detail(hasText("开元寺",substring=true) and hasClickAction()).performClick()
        label("开元寺")
        shot("32-temple") // reader.spot
        rule.onAllNodesWithTag("cloud:station-station-1-0").onLast().assertIsDisplayed().performClick()
        label("景区导览顺序")
        shot("33-temple-walk") // reader.path reader.station
        back()
        detail(hasText("泉州站") and hasClickAction()).performClick()
        label("厦门站")
        shot("34-train") // reader.ticket
        rule.onAllNodesWithTag("cloud:station-station-1-2").onLast().assertIsDisplayed().performClick()
        label("候选上车站台")
        label("东广场")
        shot("35-platform") // reader.platform
    }

    @Test fun editSavedDraftAndChooseAnAmbiguousPlace(){
        val plan=cloudCodec.parseToJsonElement("""{"tripName":"同名地点核对","days":[
           {"dayIndex":1,"city":"泉州","items":[{"title":"西街","startTime":"09:30","durationMinutes":60,
             "location":{"status":"ambiguous","candidates":[
               {"name":"西街老街","city":"泉州","district":"鲤城区","role":"AREA","source":"示例地图",
                "url":"https://example.org/old","id":"old","lat":24.915,"lon":118.58,"crs":"WGS84"},
               {"name":"西街口","city":"泉州","district":"丰泽区","role":"BRANCH","source":"示例地图",
                "url":"https://example.org/entry","id":"entry","lat":24.925,"lon":118.60,"crs":"WGS84"}
             ]}}]}]}""").jsonObject
        val packet=buildJsonObject{
            put("plan",plan);put("version",1);put("digest",plan.planDigest());put("complete",true)
            put("guide","## 老街一日\n出发前核实是哪一段西街，选择后再确认前后两段路。")
        }
        val seed=finished()
        val result=seed.decodeResult(packet)
        val job=seed.copy(brief=result.brief)
        check(result.draft!=null && result.bundle(job).stations.values.single().choices.size==2)
        useLocalStore{it.stageResult(job,packet)}
        rule.runOnIdle{vm.go("规划记录")}
        tag("cloud:history-row").performClick()
        tag("cloud:tab-guide").assertIsDisplayed()
        visible(hasText("编辑草稿") or hasContentDescription("编辑草稿")).performClick()
        tag("draft-stops").assertIsDisplayed()
        shot("36-edit-draft") // reader.edit
        tag("cloud:station-0").performScrollTo().performClick()
        tap("核对同名地点")
        tap("西街老街")
        label("查看来源")
        shot("37-location") // reader.position
        tap("取消")
        rule.runOnIdle{check(vm.draft?.days?.single()?.items?.first()?.pendingPlace==true)}
    }

    private fun openSettings(){
        rule.runOnIdle{vm.go("设置")}
        tap("AI 和地图服务")
        label("规划模型")
    }

    @Test fun modelPreferencesAndAuthorizationAreScoped(){
        val session=id()
        useLocalStore{it.options(CloudOptions(approvedSessions=setOf(session),
            approvedScopes=mapOf(session to "d".repeat(64)),memory="喜欢慢走，午餐后稍作休息。"))}
        rule.runOnIdle{cloud.authorizedForSubmission()}
        openSettings()
        tap("规划模型")
        label("自动选择会根据任务难度",true)
        shot("38-model") // settings.model
        icon("关闭面板")
        tap("常用旅行偏好")
        label("删除常用偏好")
        shot("39-memory") // settings.memory
        find(hasSetTextAction()).performTextReplacement("https://example.org/visit")
        label("请精简文字并移除链接",true)
        label("保存").assertIsNotEnabled()
        shot("40-invalid-memory") // settings.memory.error
        tap("取消")
        label("恢复所有会话逐次确认")
        tag("cloud:switch:规划完成提醒").assertIsOff()
        shot("41-device-consent") // settings.reconfirm settings.alert
        tap("恢复所有会话逐次确认")
        rule.waitUntil(8_000){cloud.options.approvedSessions.isEmpty()}
        rule.runOnIdle{
            check(cloud.options.approvedScopes.isEmpty() && cloud.options.memory=="喜欢慢走，午餐后稍作休息。")
        }
        // Restoring confirmations removes a row and posts a Snackbar. The next
        // action can otherwise be under the transient confirmation overlay.
        label("已改为发送前确认")
        rule.waitUntil(12_000){rule.onAllNodesWithText("已改为发送前确认").fetchSemanticsNodes().isEmpty()}
        rule.onNodeWithText("管理个人密钥").performScrollTo()
        rule.onNodeWithText("撤销云端授权").performScrollTo().assertIsDisplayed().performClick()
        label("撤销这台设备的授权？")
        shot("42-revoke") // settings.revoke
        tap("保留授权")
        rule.runOnIdle{
            check(cloud.authorized && !cloud.connected)
            cloud.launchWork{cloud.saveOptions{it.copy(revoking=true)}}
        }
        label("重试撤销")
        label("撤销待确认",true)
        shot("43-revoke-pending") // settings.revoke.pending
        check(!cloud.canSync && !cloud.connected)
    }

    private fun systemPanel(name:String,accept:(String)->Boolean){
        val automation=instrumentation.uiAutomation
        rule.waitUntil(10_000){
            val pkg=automation.rootInActiveWindow?.packageName?.toString()
            pkg!=null && pkg!=context.packageName && accept(pkg)
        }
        SystemClock.sleep(750)
        capture(name)
        check(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
        rule.waitUntil(10_000){automation.rootInActiveWindow?.packageName==context.packageName}
        rule.waitForIdle()
    }
    private fun chooser(name:String)=systemPanel(name){
        it=="android" || it.contains("intentresolver") || it.contains("chooser")
    }
    private fun documents(name:String)=systemPanel(name){it.contains("documentsui")}

    @Test fun refusingNotificationAccessPreservesTheInAppHistory(){
        Assume.assumeTrue(Build.VERSION.SDK_INT>=33 && !CloudAlerts.permission(context))
        useLocalStore()
        openSettings()
        visible(hasTestTag("cloud:switch:规划完成提醒")).assertIsOff().performClick()
        val automation=instrumentation.uiAutomation
        fun deny():android.view.accessibility.AccessibilityNodeInfo?{
            val window=automation.rootInActiveWindow ?: return null
            val pkg=window.packageName?.toString()?.takeIf{it.endsWith("permissioncontroller")} ?: return null
            return window.findAccessibilityNodeInfosByViewId(pkg+":id/permission_deny_button").firstOrNull()
        }
        rule.waitUntil(10_000){deny()!=null}
        check(checkNotNull(deny()).performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        label("系统未允许通知",true)
        tag("cloud:switch:规划完成提醒").assertIsOff()
        shot("44-notifications-off") // settings.alert.denied
        check(!CloudAlerts.permission(context) && cloud.options.alertEpoch.isEmpty())
    }

    private fun assistant(){
        rule.runOnIdle{studio.open(null,fresh=true)}
        tag("ai:input").assertIsDisplayed()
    }
    private fun request()=CloudPrompt(studio.thread.id,"plan","泉州一日慢游","泉州一日慢游",
        previous=null,prior=null,trip=null,book=null,target=null,day=null,appendTo=null,
        notes=emptyList(),images=emptyList(),imported=false,refresh=false,
        preferences="尽量少走台阶，午后留一点休息时间。",additional=false)

    @Test fun scopeDisclosureChangesWithPlanningRevisionAndPreparation(){
        assistant()
        val prompt=rule.runOnIdle{request()}
        rule.runOnIdle{studio.cloudConsent=prompt.copy(uncertain=true)}
        tag("cloud:permission").assertIsDisplayed()
        label("上次规划的计费结果未知",true)
        shot("45-missing-service") // cloud.consent.error
        icon("关闭面板")
        markerOnly()
        rule.runOnIdle{studio.cloudConsent=prompt}
        label("让云端安排这趟旅行")
        label("仅这次发送")
        shot("46-scope") // cloud.consent
        tag("cloud:switch:带上旅行偏好").assertIsOn().performClick()
        tag("cloud:switch:带上旅行偏好").assertIsOff()
        visible(hasTestTag("cloud:switch:查公开资料与配图"))
        shot("47-data-scope") // cloud.consent.data
        icon("关闭面板")
        rule.runOnIdle{studio.cloudConsent=prompt.copy(intent="revise",trip=id())}
        label("让云端接着调整")
        label("明确要求的普通时间调整",true)
        shot("48-revision-scope") // cloud.consent.rev
        rule.runOnIdle{studio.cloudConsent=prompt.copy(intent="preview",trip=id())}
        label("只看调整建议")
        shot("49-preview-scope") // cloud.consent.rev
        rule.runOnIdle{
            cloud.preparing=studio.thread.id
            cloud.submitting="正在整理所选资料"
        }
        visible(hasTestTag("cloud:preparing") and hasAnyAncestor(hasTestTag("cloud:permission")))
        label("仅这次发送").assertIsNotEnabled()
        shot("50-preparing") // cloud.preparing
        rule.runOnIdle{
            cloud.preparing=null
            cloud.submitting=""
            check(!studio.busy && cloud.history.isEmpty())
        }
        icon("关闭面板")
    }

    @Test fun expiredConversationDestinationAndSessionPreferenceErrors(){
        rule.runOnIdle{studio.open(null,selected=id())}
        tag("ai:input")
        label("这条会话已移除",true)
        shot("51-session-expired") // ai.history.error
        rule.runOnIdle{
            studio.open(null,fresh=true,category="导入",appendTarget=id(),
                notes=listOf(CloudNote("逛完老街后回车站。")))
        }
        tag("cloud:append-target").assertTextContains("原旅行已移除")
        label("请重新选择旅行，暂不追加")
        shot("52-trip-gone") // ai.append.error
        icon("偏好与授权")
        rule.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("https://example.org/visit")
        label("请移除链接",true)
        label("完成").assertIsNotEnabled()
        shot("53-invalid-preference") // ai.pref.error
    }

    @Test fun consultOnlySelectedTextAndCompareOptions(){
        val question="请问笔记里提到的老街在哪里？"
        rule.runOnIdle{
            studio.open(null,fresh=true,category="导入",notes=listOf(CloudNote("老街在开元寺附近，午后有树荫。")))
        }
        tag("ai:input").performTextReplacement(question)
        icon("发送")
        label("只问这批资料")
        label("只回答问题，不打开链接",true)
        shot("54-consult-notes") // ai.material.consent
        icon("关闭面板")
        val answer=Exchange(question,null,answer="笔记提到，老街就在开元寺附近。笔记没有提供准确入口，出发前还要核对位置。",
            state="已回答",category="导入")
        rule.runOnIdle{
            check(!studio.busy && studio.thread.turns.isEmpty() && cloud.history.isEmpty())
            studio.input=""
            studio.notes=emptyList()
            studio.update(studio.thread.copy(turns=listOf(answer)))
        }
        label("笔记提到",true)
        label("复制")
        shot("55-note-answer") // ai.material.answer
        val options=answer.copy(question="晚到十五分钟，怎么安排？",category="对话",source="本地试算",
            answer="方案一保留双塔，减少老街停留。方案二把午餐提前，保留原来的散步时间。",
            choices=listOf(VisitOption("a","09:15",65,emptyList(),listOf("老街")),
                VisitOption("b","09:15",65,emptyList(),listOf("咖啡店"))))
        rule.runOnIdle{studio.update(studio.thread.copy(turns=listOf(options)))}
        label("预览方案一")
        label("预览方案二")
        shot("56-visit-options") // ai.version
        rule.runOnIdle{check(vm.draft==null && vm.review==null && cloud.history.isEmpty())}
    }

    @Test fun versionedWritingAndAndroidShareChooser(){
        assistant()
        val draft=Exchange("替我写一段泉州旅行笔记。",null,state="已回答",category="文稿",
            answer="清晨走进老城，双塔从树梢间露出来。走在石板路上，西街的店铺才刚刚开门。",
            revisions=listOf("双塔掩在树梢间。早起走过西街，刚好赶上小店开门。"))
        rule.runOnIdle{studio.update(studio.thread.copy(turns=listOf(draft)))}
        label("清晨走进老城",true)
        shot("57-conversation") // ai.answer
        tap("编辑分享")
        tap("原稿")
        label(draft.answer)
        tap("第 1 版")
        label(draft.revisions.single())
        shot("58-writing") // ai.copy
        tap("选择分享对象")
        chooser("59-share-writing") // ai.share
        label("保存为新版")
        rule.runOnIdle{check(studio.thread.turns.single()==draft && cloud.history.isEmpty())}
    }


    @Test fun createOptionsAndInvalidNamesRequireExplicitConfirmation(){
        rule.runOnIdle{vm.newWish()}
        icon("更多方式")
        label("规划记录")
        shot("60-create-tools") // create.more
        val solo=label("单人特种兵")
        solo.performClick()
        shot("61-solo") // create.more.solo
        solo.performClick()
        icon("关闭面板")
        tag("ai:destination").performTextReplacement("北京")
        icon("添加目的地 北京")
        tag("ai:places").performScrollTo().performClick()
        val target="查看故宫博物院图片与来源"
        rule.waitUntil(20_000){rule.onAllNodesWithContentDescription(target).fetchSemanticsNodes().isNotEmpty()}
        icon(target)
        visible(hasContentDescription("关闭图片"))
        shot("62-place-photo") // create.place.photo
        icon("关闭图片")
        label("故宫博物院").assertIsOff().performClick()
        tag("ai:places-confirm").performClick()
        tag("ai:manual").performClick()
        label("1 个地点将加入待计划",true)
        shot("63-create-confirm") // create.confirm
        tag("ai:new-name").performTextReplacement("https://example.org/visit")
        label("请使用简短的文字作为旅行名。")
        label("确认").assertIsNotEnabled()
        shot("64-invalid-name") // create.invalid
        tap("取消")
        rule.runOnIdle{check(!vm.saving && !studio.busy && cloud.history.isEmpty())}
    }

    @Test fun openSystemDocumentPickersAndCancelWithoutImport(){
        rule.runOnIdle{vm.newWish(true)}
        // An empty DocumentsUI renders HTML and text imports identically.
        // Observe the actual picker contracts without replacing its activity.
        val launches=mutableListOf<Pair<Boolean,Set<String>>>()
        val monitor=if(Build.VERSION.SDK_INT>=26)object:android.app.Instrumentation.ActivityMonitor(){
            override fun onStartActivity(intent:Intent):android.app.Instrumentation.ActivityResult?{
                if(intent.action==Intent.ACTION_OPEN_DOCUMENT){
                    val types=intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toSet() ?: setOfNotNull(intent.type)
                    launches.add(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,false) to types)
                }
                return null
            }
        }else null
        if(monitor!=null)instrumentation.addMonitor(monitor)
        try{
            tap("导入文件")
            documents("65-open-html") // guide.file app.system.document
            tap("从笔记选路线")
            documents("66-open-notes") // notes.files
            tap("识别图片")
            documents("67-select-photos") // create.ocr
            if(monitor!=null)rule.runOnIdle{
                Assert.assertEquals(listOf(
                    false to setOf("text/html","application/xhtml+xml","application/octet-stream"),
                    true to setOf("text/plain","application/json"),
                    true to setOf("image/*")
                ),launches)
            }
        }finally{if(monitor!=null)instrumentation.removeMonitor(monitor)}
        rule.runOnIdle{check(vm.pendingGuide==null && vm.draft==null && studio.images.isEmpty())}
    }

    private val pendingUris=mutableListOf<Uri>()
    @android.annotation.SuppressLint("NewApi")
    private fun pending(type:String,bytes:ByteArray):Uri{
        Assume.assumeTrue(Build.VERSION.SDK_INT>=29)
        val image=type.startsWith("image/")
        val collection=if(image)android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val meta=android.content.ContentValues().apply{
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,"along-"+id()+if(image)".jpg" else ".html")
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE,type)
            put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)
        }
        val resolver=context.contentResolver
        val uri=checkNotNull(resolver.insert(collection,meta))
        pendingUris+=uri
        checkNotNull(resolver.openOutputStream(uri)).use{it.write(bytes)}
        return uri
    }

    /** Render a local receipt sample with no personal or operator identifiers. */
    private fun illustration():ByteArray{
        val picture=Bitmap.createBitmap(900,610,Bitmap.Config.ARGB_8888)
        try{
            val surface=Canvas(picture)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            surface.drawColor(Color.rgb(232,239,249))
            paint.color=Color.rgb(255,215,162)
            surface.drawCircle(666f,154f,86f,paint)
            paint.color=Color.rgb(171,200,209)
            surface.drawOval(-90f,330f,780f,845f,paint)
            paint.color=Color.rgb(101,152,152)
            surface.drawOval(380f,396f,1150f,910f,paint)
            paint.color=Color.rgb(27,46,66)
            paint.textSize=68f
            surface.drawText("古城散步",55f,135f,paint)
            paint.textSize=38f
            surface.drawText("09:00   开元寺    →    11:00   西街",58f,242f,paint)
            paint.color=Color.WHITE
            surface.drawText("泉州   /   当日路线示例",58f,510f,paint)
            return java.io.ByteArrayOutputStream().use{
                check(picture.compress(Bitmap.CompressFormat.JPEG,90,it))
                it.toByteArray()
            }
        }finally{picture.recycle()}
    }
    private fun receive(intent:Intent){
        rule.runOnIdle{rule.activity.onNewIntent(intent)}
    }
    private fun fileIntent(type:String,uri:Uri)=Intent(Intent.ACTION_SEND)
        .setType(type).putExtra(Intent.EXTRA_STREAM,uri)

    @Test fun shareMultiplePhotosSelectAndMaskOnlyOne(){
        val first=pending("image/jpeg",illustration())
        val second=pending("image/jpeg",illustration())
        receive(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/jpeg")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM,arrayListOf(first,second)))
        tag("notes:review").assertIsDisplayed()
        tag("notes:photo:1").assertIsOn().performClick()
        tag("notes:photo:1").assertIsOff()
        tag("notes:photo:0").assertIsOn()
        shot("68-shared-images") // app.images notes.images
        tag("notes:next").performClick()
        tag("ai:input").assertIsDisplayed()
        rule.runOnIdle{check(studio.images==listOf(first))}
        tag("cloud:attachment:0").performClick()
        visible(hasContentDescription("关闭图片"))
        shot("69-photo-review") // notes.photo
        icon("关闭图片")
        rule.runOnIdle{studio.cloudConsent=request().copy(images=studio.images,imported=true)}
        visible(hasTestTag("cloud:switch:遮住图片正中 20% 高度")).assertIsOff().performClick()
        visible(hasTestTag("cloud:mask-preview"))
        visible(hasTestTag("cloud:switch:优先本机识别长截图")).assertIsOn()
        shot("70-mask") // notes.mask
        icon("关闭面板")
        check(cloud.history.isEmpty() && !studio.busy)
    }

    @Test fun pictureResultOpensOnlyTheAndroidDocumentAndSharePanels(){
        val art=pending("image/jpeg",illustration())
        assistant()
        val entry=Exchange("画一张古城散步的小卡片。",null,state="已生成",category="绘图",image=art.toString())
        rule.runOnIdle{studio.update(studio.thread.copy(turns=listOf(entry)))}
        visible(hasContentDescription("AI 生成作品"))
        label("保存原图")
        shot("71-art") // ai.art
        tap("保存原图")
        documents("72-save-art") // ai.art.save
        tap("分享图片")
        chooser("73-share-art") // ai.art.save
        label("保存原图")
    }

    @Test fun brokenSharesAndUnavailableAppendTargetsCannotSubmit(){
        receive(Intent(Intent.ACTION_SEND).setType("image/png"))
        label("未收到可读取的图片",true)
        shot("74-invalid-share") // app.share.invalid
        receive(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"https://xhslink.com/a/example"))
        tag("notes:review")
        tag("notes:list").performScrollToNode(hasTestTag("notes:input"))
        label("只有分享链接",true)
        tag("notes:next").assertIsNotEnabled()
        shot("75-missing-text") // notes.invalid
        tag("notes:input").performTextReplacement("在泉州安排一天散步")
        tag("notes:next").assertIsEnabled()
        rule.runOnIdle{ViewModelProvider(rule.activity)[NoteInbox::class.java].destination.value=id()}
        label("原旅行已归档或不可用",true)
        tag("notes:next").assertIsNotEnabled()
        shot("76-invalid-target") // notes.target.error
        icon("取消导入")
        check(studio.notes.isEmpty() && !studio.busy && cloud.history.isEmpty())
    }

    @Test fun htmlContentIsReadLocallyAndInvalidInputIsNotSaved(){
        rule.runOnIdle{
            vm.pendingGuide=null
            vm.guideError=""
            vm.go("核对攻略")
        }
        label("核对正文、日期与离线图片",true)
        shot("77-reading-file") // guide.loading
        val invalid=pending("text/html","<html><body>   </body></html>".encodeToByteArray())
        receive(fileIntent("text/html",invalid))
        label("未写入旅行")
        label("没有可读的静态正文",true)
        shot("78-invalid-html") // guide.error
        val basic="<html><title>古城散步</title><body><p>09:00-10:30 开元寺</p><p>11:00-12:00 西街</p></body></html>"
        val valid=pending("text/html",basic.encodeToByteArray())
        receive(Intent(Intent.ACTION_VIEW).setDataAndType(valid,"text/html"))
        label("已提取静态正文",true)
        label("新增一趟旅行").assertIsEnabled()
        shot("79-static-guide") // guide.check guide.missing
        tap("取消")
        rule.runOnIdle{check(vm.trips.value.none{it.name==tripName})}
    }

    @Test fun htmlShareCarriesPicturesAndPreservesDuplicateOriginal(){
        val jpeg=java.util.Base64.getEncoder().encodeToString(illustration())
        val name="2027 "+tripName
        val html="""
            <html><head><title>NAME</title></head><body>
            <script>
            const [days,names,rail,tips,maps,hot,refs,pics,txt,parts,dates,night] = [
              [[["泉州","散步","厦门"],[["17:30-18:30","泉州站至厦门站","D001","泉州","photo","站内候车","厦门","车票"]]]],
              ["古城到车站"],[["4月8日","泉州站至厦门站","D001","17:30-18:30","候车时核对检票口。","35"]],
              ["临行前请核对发车时间。"],[["铁路区间","泉州到厦门"]],[],
              [["参考资料",[["车站指引","仅供本机验收"]]]],{"photo":"data:image/jpeg;base64,JPEG"},
              [],[[["0","0","前往厦门"]]],["4月8日"],["厦门"]
            ];
            </script>
            <article id="a-0" data-id="0"><h3>泉州站至厦门站</h3><time>17:30-18:30</time>
            <p>沿站内指引到候车区。</p><div class="beat"><div><b>17:30</b><span>核对车次</span></div></div>
            <div class="note">车次仅作界面示例</div><div class="forward">抵达厦门</div>
            <div class="loc">泉州站</div><div class="duration">60 分钟</div></article></body></html>
        """.trimIndent().replace("NAME",name).replace("JPEG",jpeg)
        val uri=pending("text/html",html.encodeToByteArray())
        receive(fileIntent("text/html",uri))
        label("部分路线缺原图",true)
        visible(hasContentDescription("原图"))
        shot("80-shared-html") // app.html
        tap("新增一趟旅行")
        rule.waitUntil(15_000){vm.book.value?.trip?.name==name && !vm.saving}
        receive(fileIntent("text/html",uri))
        label("已导入相同原件")
        label("打开已有旅行")
        shot("81-duplicate-html") // guide.duplicate
        tap("取消")
        rule.runOnIdle{vm.go("离线资料")}
        label("导入原文 · 离线可读")
        label("全部原图")
        shot("82-archive") // archive archive.images
        tap("轻触放大，查看车次说明")
        label("铁路衔接")
        shot("83-train-diagram") // archive.rail
        icon("关闭")
        val caption=label("随文图片")
        val top=caption.fetchSemanticsNode().boundsInRoot
        val point=androidx.compose.ui.geometry.Offset(top.center.x,top.top-32*context.resources.displayMetrics.density)
        rule.onRoot().performTouchInput{click(point)}
        visible(hasContentDescription("原攻略 · 随文图片"))
        shot("84-archive-image") // archive.viewer
        icon("关闭图片")
    }

    @Test fun galleryUsesOnlyLocallyAvailableAttribution(){
        val source=pending("image/jpeg",illustration())
        val base=finished()
        val raw=document(base)
        val brief=raw.brief.copy(pictures=1)
        val result=raw.copy(brief=brief)
        val job=base.copy(brief=brief)
        render(job,result)
        rule.runOnIdle{cloud.resources.photos[job.key]=listOf(Photo(source.toString(),"古城散步 · 本机示意图"))}
        tag("cloud:tab-map").performClick()
        detail(hasTestTag("guide-photo-0")).performClick()
        visible(hasContentDescription("关闭图片"))
        shot("85-illustration") // reader.photos
        icon("关闭图片")
    }

    @Test fun stopReadingNeverSubmitsAndSuccessfulPagesAreNotFetchedTwice(){
        val first="https://zh.wikivoyage.org/wiki/Example"
        val second="https://www.szmuseum.com/News/Example"
        val text=listOf(first,first,second).joinToString("\n")
        val calls=mutableListOf<String>()
        val stopped=kotlinx.coroutines.CompletableDeferred<Unit>()
        rule.runOnIdle{
            vm.newWish(true)
            vm.wish=text
            vm.readArticles{url->
                calls+=url
                try{kotlinx.coroutines.awaitCancellation()}finally{stopped.complete(Unit)}
            }
            vm.readArticles{calls+=it;"重复读取"}
        }
        rule.waitUntil(6_000){calls.isNotEmpty()}
        tag("ai:input").assertIsNotEnabled()
        label("处理中，停止后保留文字")
        shot("113-stop-reading") // create.link
        icon("停止")
        rule.waitUntil(6_000){stopped.isCompleted && !vm.busy}
        rule.runOnIdle{
            check(calls==listOf(first) && vm.screen=="出发灵感" && vm.wish==text)
            check(studio.cloudConsent==null && !studio.busy && cloud.history.isEmpty())
            calls.clear()
            vm.readArticles{url->
                calls+=url
                if(url==second)throw java.io.IOException()
                "第一篇的正文"
            }
        }
        rule.waitUntil(6_000){!vm.busy && "第一篇的正文" in vm.wish}
        rule.runOnIdle{vm.readArticles{url->calls+=url;"第二篇的正文"}}
        rule.waitUntil(6_000){!vm.busy && "第二篇的正文" in vm.wish}
        rule.runOnIdle{
            check(calls==listOf(first,second,second))
            check(vm.wish.split("第一篇的正文").size==2)
        }
    }

    @Test fun offlineTextAndPickingDoNotCreateATripUntilConfirmed(){
        rule.runOnIdle{vm.newWish(true)}
        tag("ai:input").performTextReplacement("泉州开元寺 → 西街 → 钟楼")
        label("离线整理")
        shot("86-offline") // create.offline
        tap("离线整理")
        tag("draft-stops")
        label("全选")
        shot("87-pick") // draft.pick
        tap("全选")
        label("清空选择")
        label("安排 ",true).assertIsEnabled()
        shot("88-selected") // draft.save
        tap("清空选择")
        label("安排 0 个地点").assertIsNotEnabled()
        rule.runOnIdle{check(!vm.saving && vm.picking && vm.draft!=null && cloud.history.isEmpty())}
    }

    private fun shortTrip()=StructuredItinerary(tripName=tripName,days=listOf(
        ParsedDay(1,city="泉州",items=listOf(
            ParsedItem("开元寺",startTime="09:00",durationMinutes=60,notes="游览双塔"),
            ParsedItem("西街",startTime="10:40",durationMinutes=55,notes="在老街午餐"),
            ParsedItem("钟楼",startTime="13:20",durationMinutes=45)
        ))))

    @Test fun requestingOnlyMissingDayDetailsRequiresANewConfirmation(){
        assistant()
        markerOnly()
        val draft=shortTrip()
        val proposal=Exchange("泉州慢游一天",null,state="待确认",plan=draft)
        rule.runOnIdle{
            studio.update(studio.thread.copy(turns=listOf(proposal)))
            studio.activeProposal=proposal.at
            studio.credit=ParserType.ALONG
            vm.draft=draft
            vm.picking=false
            vm.go("导入预览")
        }
        tap("补齐当天分时建议")
        label("继续补充第 1 天？")
        label("保留手动修改",true)
        shot("89-retry-day") // draft.retry
        tap("取消")
        rule.runOnIdle{check(!studio.busy && vm.draft==draft && cloud.history.isEmpty())}
    }

    @Test fun lostAppendDestinationAndOutdatedCopiesStayReadOnly(){
        val base=finished()
        val result=document(base)
        val missing=id()
        val job=base.copy(imported=true,sensitive=true,approved=true,
            appendTo=missing,brief=result.brief,localOnly=false,remote="pln_"+id().replace("-",""))
        rule.runOnIdle{
            publish(job)
            studio.credit=ParserType.ALONG
            cloud.draftJob=job
            vm.draft=checkNotNull(result.draft)
            vm.appendTo=missing
            vm.picking=true
            vm.go("导入预览")
        }
        tag("cloud:draft-destination")
        label("原旅行已移除")
        if(rule.onAllNodesWithText("全选").fetchSemanticsNodes().isNotEmpty())tap("全选")
        tap("另存为新旅行")
        label("另存为新旅行？")
        shot("90-append-gone") // draft.target.missing
        tap("返回核对")
        rule.runOnIdle{publish(job.copy(version=2,status="running",hasResult=false))}
        tag("cloud:draft-update").assertIsDisplayed()
        label("另存为新旅行").assertIsNotEnabled()
        shot("91-draft-replaced") // draft.stale
        rule.runOnIdle{cloud.publish(job.key,null)}
        label("这份记录已移除",true)
        label("另存为新旅行").assertIsNotEnabled()
        shot("92-draft-removed") // draft.stale
    }

    private fun delta(a:ItemEntity,b:ItemEntity)=Delta("stop",a.id,a.row(),b.row())
    private fun compare(book:Book,changes:List<Delta>,summary:Boolean=false){
        rule.runOnIdle{
            cloud.reviewJob=if(summary)finished().copy(trip=book.trip.id) else null
            vm.review=Review(book,changes,true)
            vm.go("变更预览")
        }
        tag("cloud:diff").assertIsDisplayed()
    }
    private fun change(item:ItemEntity)=visible(hasTestTag("cloud:change:"+item.id))

    @Test fun independentlySelectableChangesDifferFromLinkedAndProtectedOnes(){
        val book=shortTrip().cloudMap("ALONG")
        val (a,b,c)=book.route
        val first=delta(a,a.copy(durationMinutes=50))
        val second=delta(b,b.copy(durationMinutes=45))
        compare(book,listOf(first,second))
        label("选择想保留的改动")
        shot("93-compare") // diff
        change(a).assertIsOn().performClick()
        change(a).assertIsOff()
        change(b).assertIsOn()
        label("确认调整").assertIsEnabled()
        shot("94-pick-change") // diff.pick
        change(b).performClick()
        label("确认调整").assertIsNotEnabled()
        val pooled=c.copy(dayId=null,poolState=PoolState.TRIP_POOL,startLocalTime=null,endLocalTime=null)
        compare(book,listOf(first,delta(c,pooled)),summary=true)
        label("核对关联调整")
        tag("cloud:review-groups").assertIsDisplayed()
        shot("95-related-changes") // diff.coupled
        change(a).performClick()
        change(c).assertIsOff()
        label("确认调整").assertIsNotEnabled()
        change(c).performClick()
        tag("cloud:diff").performScrollToNode(hasTestTag("cloud:change:"+c.id))
        change(c).assertIsOn()
        shot("96-move-to-pool") // diff.pool
        val booked=b.copy(fixedLevel=FixedLevel.HARD)
        val guarded=book.copy(items=listOf(a,booked,c))
        compare(guarded,listOf(delta(booked,booked.copy(durationMinutes=90))),summary=true)
        label("仅供预览").assertIsNotEnabled()
        label("涉及保护项")
        shot("97-protected") // diff.protected
    }

    @Test fun anOverlapCanBeRepairedBeforeAnythingIsWritten(){
        val book=shortTrip().cloudMap("ALONG")
        val first=book.route.first()
        compare(book,listOf(delta(first,first.copy(durationMinutes=125))))
        label("按路程顺延未锁定站")
        label("确认调整").assertIsNotEnabled()
        shot("98-overlap") // diff.reflow
        tap("按路程顺延未锁定站")
        label("本机已顺延",true)
        rule.runOnIdle{check(vm.review!!.changes.size>=2 && !vm.saving)}
        shot("99-repaired") // diff.reflow
    }

    private fun saved():Book{
        val book=runBlocking{
            val key=vm.repo.importItinerary(shortTrip())
            vm.store.read(key)
        }
        rule.runOnIdle{
            vm.choose(book.trip.id)
            vm.select(book.days.single().id)
            vm.go("日程",true)
        }
        rule.waitUntil(15_000){vm.book.value?.trip?.id==book.trip.id}
        return book
    }

    @Test fun committingAndUndoingALocalChangeAffectsOnlyTheFixture(){
        val book=saved()
        val first=book.route.first()
        rule.runOnIdle{vm.change(book,listOf(Op("stop",first.id,mapOf("durationMinutes" to "55"))),true)}
        tag("cloud:diff")
        tap("确认调整")
        rule.waitUntil(14_000){vm.screen=="日程" && vm.book.value?.stop(first.id)?.durationMinutes==55 && !vm.saving}
        shot("100-committed") // diff.commit app.toast
        rule.runOnIdle{vm.undo()}
        rule.waitUntil(14_000){vm.book.value?.stop(first.id)?.durationMinutes==first.durationMinutes}
    }

    @Test fun replanOffersAlternativesWithoutSendingOrChangingTravel(){
        val book=saved()
        rule.runOnIdle{vm.go("改计划")}
        label("晚了多久？")
        tap("45 分")
        shot("101-delay") // replan
        tap("其他时长和方案")
        label("按坐标减少折返")
        shot("102-other-options") // replan.options
        find(hasSetTextAction()).performTextReplacement("")
        val invalid="请填写分钟数，提前可用负数。"
        label(invalid)
        shot("103-invalid-delay") // replan.none
        find(hasSetTextAction()).performTextReplacement("-10")
        label("多出 10 分钟",true)
        rule.onNodeWithText(invalid).assertDoesNotExist()
        rule.runOnIdle{check(vm.review==null && !vm.saving)}
        shot("103b-early")
        val idea="长辈累了，减少步行，加午休"
        tap(idea)
        tag("ai:input").assertTextContains(idea)
        rule.runOnIdle{check(studio.owner==book.trip.id && !studio.busy && studio.thread.turns.isEmpty())}
        shot("104-ask-before-replan") // replan.ai
        val current=runBlocking{vm.store.read(book.trip.id)}
        check(current.items==book.items)
    }

    @Test fun temporaryRefreshChoiceOnlyAppliesToTheNextRequest(){
        assistant()
        icon("偏好与授权")
        val refresh=label("仅这次重新核查")
        refresh.assertIsOff().performClick()
        refresh.assertIsOn()
        label("跳过已查的公开资料",true)
        shot("105-refresh-once") // planning.refresh
        refresh.performClick()
        icon("关闭面板")
        check(!studio.freshOnce && cloud.history.isEmpty())
    }

    @Test fun sharedPlainTextAndMultipleArticlesFollowDifferentImportPaths(){
        receive(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT,"北京故宫博物院 → 景山公园 → 什刹海"))
        tag("draft-stops")
        label("全选")
        label("景山公园").assertIsDisplayed()
        shot("106-shared-text") // app.share
        back()
        val notes=arrayListOf("上午从开元寺出发，预留一小时。","午餐后沿老街散步，记得预留返程时间。")
        receive(Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/plain")
            .putStringArrayListExtra(Intent.EXTRA_TEXT,notes))
        tag("notes:include:0").assertIsOn()
        tag("notes:include:1").assertIsOn()
        shot("107-two-articles") // app.share.multiple
        rule.runOnIdle{
            val inbox=ViewModelProvider(rule.activity)[NoteInbox::class.java]
            check(inbox.draft?.notes?.map{it.text}==notes)
        }
        icon("取消导入")
    }

    @Test fun exportedAttachmentOpensChooserAndRejectsNonExportedPaths(){
        val file=File(File(context.cacheDir,"exports").apply{mkdirs()},"along-"+id()+".html")
        try{
            file.writeText("<html><body><p>古城散步 · 本机样本</p></body></html>")
            rule.runOnIdle{check(vm.files.tryEmit(file))}
            chooser("108-export") // app.export
            val outside=File(context.cacheDir,"unshared-"+id()+".html")
            rule.runOnIdle{check(vm.files.tryEmit(outside))}
            label("无法打开分享面板")
            shot("109-blocked-export") // app.export.error
        }finally{file.delete()}
    }

    @Test fun completedJobCanBeOpenedFromTheForegroundNotification(){
        val base=finished()
        val packet=packet()
        val result=base.decodeResult(packet)
        val job=base.copy(brief=result.brief,localOnly=false,unread=true,remote="pln_"+id().replace("-",""))
        useLocalStore()
        val vault=CloudVault.create(context,CloudVault.owner(marker))
        check(vault.identity==null)
        vault.stageResult(job,packet)
        rule.runOnIdle{vm.go("设置")}
        label("AI 和地图服务")
        rule.runOnIdle{publish(job)}
        label("云端规划已取回")
        shot("110-ready") // app.cloud.snack
        tap("查看")
        tag("cloud:tab-guide").assertIsDisplayed()
        rule.waitUntil(10_000){cloud.selectedJob?.unread==false}
        check(cloud.selectedJob?.key==job.key)
    }

    @Test fun dictationResultReachesComposerWithoutRecordingOrSending(){
        assistant()
        val sample="下周去泉州看双塔"
        val recognition=android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH
        val response=Intent().putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS,arrayListOf(sample))
        val monitor=instrumentation.addMonitor(android.content.IntentFilter(recognition),
            android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK,response),true)
        try{
            icon("语音输入")
            rule.waitUntil(7_000){monitor.hits==1 && studio.input==sample}
            tag("ai:input").assertTextContains(sample)
            shot("111-voice") // ai.voice
            check(!studio.busy && studio.thread.turns.isEmpty())
        }finally{instrumentation.removeMonitor(monitor)}
    }

    @Test fun keyboardRemainsUsableWhenSpeechRecognitionIsUnavailable(){
        Assume.assumeTrue(Build.VERSION.SDK_INT>=26)
        assistant()
        val monitor=object:android.app.Instrumentation.ActivityMonitor(){
            var missing=false
            override fun onStartActivity(intent:Intent):android.app.Instrumentation.ActivityResult?{
                if(intent.action==android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH){
                    missing=true
                    throw android.content.ActivityNotFoundException("Offline fixture")
                }
                return null
            }
        }
        instrumentation.addMonitor(monitor)
        try{
            icon("语音输入")
            rule.runOnIdle{check(monitor.missing && !studio.busy && studio.thread.turns.isEmpty())}
            shot("112-no-speech") // ai.voice.error
            tag("ai:input").performTextReplacement("直接用键盘输入")
            tag("ai:input").assertTextContains("直接用键盘输入")
        }finally{instrumentation.removeMonitor(monitor)}
    }
}
