package com.example.tripexecutor

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*

/** Opt in only on a disposable emulator. Fixture photos come from the app's
 * attributed landmark collection. No device media or network is needed. */
class TripSurface61Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val args get()=InstrumentationRegistry.getArguments()
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext

    private fun setup(directions:Boolean=false,calendar:Boolean=false):Pair<MainViewModel,Book>{
        Assume.assumeTrue(args.getString("surface61")=="yes")
        check(ctx.packageName.endsWith(".debug") && Build.MODEL.contains("sdk",true))
        val vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        val main=ParsedDay(1,city="南京",items=listOf(
            ParsedItem("玄武湖",sourceText=""), ParsedItem("南京总统府",sourceText="",arrivalHint="从公园南侧出发，前往长江路一侧".takeIf{directions}),ParsedItem("南京站",sourceText="")))
        val rail=ParsedDay(2,city="南京",items=listOf(
            ParsedItem("南京博物院",startTime="09:00",durationMinutes=120,subtype="museum",notes="先看历史馆，沿中轴从北侧返回。"),
            ParsedItem("南京站 → 青岛站",ItemType.TRANSIT,"12:30",durationMinutes=285,subtype="rail",
                boarding="南京站",dropoff="青岛站",service="演练车次",approach=40,gate=20,notes="示例票面，未购票"),
            ParsedItem("青岛邮电博物馆",startTime="18:00",durationMinutes=45,city="青岛",subtype="museum",
                notes="观察入口、转角和屋顶，从建筑外墙上的邮政标记开始。沿街慢行，再到街对面的安全位置回望立面。"
                    +"若下雨，优先参观开放展厅，离开前确认返程站点与候车时间。"),
            ParsedItem("入住示例酒店",ItemType.HOTEL,"20:00",durationMinutes=25,subtype="check_in",notes="演练建议，未预订")))
        val media=ParsedDay(3,city="南京",items=listOf(
            ParsedItem("建筑相册",ItemType.NOTE,"08:00",durationMinutes=15,notes="三张旅行照片"),
            ParsedItem("单张照片",ItemType.NOTE,notes="照片与文字合排"),
            ParsedItem("一条需要多行才能读完的长地点名称，包含集合点、入口与附近另一个同名馆区的说明",
                startTime="10:40",durationMinutes=60,subtype="stroll",notes="仅用于检查长文本换行"),
            ParsedItem("休息",ItemType.BUFFER,"12:00",durationMinutes=35,sourceText="")))
        val walks=ParsedDay(4,city="太原",items=listOf(
            ParsedItem("太原植物园",startTime="08:30",durationMinutes=150,subtype="trail",notes="选择可通行的园内步道。"),
            ParsedItem("寄存行李",ItemType.HOTEL,subtype="luggage_drop",sourceText=""),
            ParsedItem("取行李",ItemType.HOTEL,subtype="luggage_pickup",sourceText="")))
        val book=runBlocking {
            val days=listOf(main,rail,media,walks).mapIndexed { index,original->
                if(!calendar)original else {
                    val date=java.time.LocalDate.of(2027,1,6).plusDays(index.toLong()).toString()
                    val rows=original.items.map{item->
                        if(item.subtype!="rail")item else item.copy(service=null,startTime=null,
                            travelWindow=TravelWindow("12:15","12:45","18:00"),notes="演练建议，需按出发日查票")
                    }
                    original.copy(date=date,items=rows)
                }
            }
            val id=vm.repo.importItinerary(StructuredItinerary(tripName=if(calendar)"跨城时刻演练" else "沿途旅行手记",
                startDate=days.first().date,days=days))
            val original=vm.store.read(id)
            val ids=listOf("Q1815891","Q1065016","Q7361660")
            val photos=ids.map { name->
                val file=File(ctx.filesDir,"attachments/test-$id-$name.jpg")
                file.parentFile!!.mkdirs()
                ctx.assets.open("landmarks/$name.jpg").use{source->file.outputStream().use{source.copyTo(it)}}
                FileProvider.getUriForFile(ctx,ctx.packageName+".files",file).toString()
            }
            original.on(original.days[2].id).take(2).forEachIndexed { n,s->
                vm.repo.saveItem(s.copy(notePhotos=photos.take(if(n==0)3 else 1).asPhotos()))
            }
            vm.store.read(id)
        }
        rule.runOnIdle{vm.choose(book.trip.id);vm.select(book.days.first().id);vm.go("日程",true)}
        rule.waitUntil(20000){vm.book.value?.trip?.id==book.trip.id}
        rule.onNodeWithTag("journey-stream").assertIsDisplayed()
        return vm to book
    }

    private fun back(){
        rule.runOnIdle{rule.activity.onBackPressedDispatcher.onBackPressed()}
        rule.waitForIdle()
    }
    private fun openMuseumTime(){
        val edit=rule.onNodeWithText("09:00 - 11:00")
        rule.waitUntil(8000){edit.isDisplayed()}
        edit.assertHasClickAction().performClick()
        val time=rule.onNodeWithTag("note-time")
        rule.waitUntil(8000){time.isDisplayed()}
        time.assertTextContains("09:00-11:00").performClick()
    }
    private fun click(label:String)=rule.onNodeWithText(label).performClick()
    private fun tab(number:Int)=rule.onNode(hasAnyAncestor(hasTestTag("trip-tabs")) and hasText("DAY $number")).performClick()

    @Test fun sheetTracksTheFingerBeforeReleaseAfterDetail() {
        setup()
        click("1.玄武湖")
        back()
        val handle=rule.onNodeWithTag("sheet-handle")
        val distance=rule.onRoot().fetchSemanticsNode().boundsInRoot.height
        fun top()=handle.fetchSemanticsNode().boundsInRoot.top
        val initial=top()
        handle.performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(0f,distance*.08f),100)
            moveBy(androidx.compose.ui.geometry.Offset(0f,distance*.12f),100)
        }
        rule.waitForIdle()
        val during=top()
        handle.performTouchInput {
            moveBy(androidx.compose.ui.geometry.Offset(0f,distance*.32f),180)
            up()
        }
        rule.waitForIdle()
        check((during-initial)/distance in 0.10f..0.27f){"No progress until release: $initial → $during"}
        check((top()-initial)/distance>.44f)
    }

    @Test fun fullLengthHandleDragsAfterDetailAndAfterSwitchingDays() {
        val (vm,book)=setup()
        val handle=rule.onNodeWithTag("sheet-handle")
        val distance=rule.onRoot().fetchSemanticsNode().boundsInRoot.height*.58f
        fun top()=handle.fetchSemanticsNode().boundsInRoot.top
        val baseline=top()
        for(duration in listOf(504L,602L,360L)){
            tab(2)
            tab(1)
            click("2.南京总统府")
            rule.onNodeWithContentDescription("关闭详情").assertIsDisplayed().performClick()
            handle.performTouchInput { swipe(center,center.copy(y=center.y+distance),duration) }
            rule.waitForIdle()
            check(top()-baseline>distance*.65f){"Could not collapse the list after $duration ms"}
            rule.onNodeWithTag("journey-stream").assertDoesNotExist()
            handle.performTouchInput { swipe(center,center.copy(y=center.y-distance),duration) }
            rule.waitForIdle()
            check(kotlin.math.abs(top()-baseline)<6f){"Could not expand the list after $duration ms"}
            rule.onNodeWithTag("journey-stream").assertIsDisplayed()
        }
        check(runBlocking{vm.store.read(book.trip.id)}==book)
    }

    @Test fun imprecisePlaceOffersEntranceWithoutReplacingTheStation() {
        val (vm,book)=setup()
        val second=book.on(book.days.first().id)[1]
        rule.onNodeWithTag("leg:${second.id}").performClick()
        rule.waitUntil(20000){rule.onAllNodesWithText("选出入口").fetchSemanticsNodes().isNotEmpty()}
        rule.onNodeWithText("选出入口").assertIsDisplayed().assertHasClickAction().performClick()
        rule.onNodeWithText("选择附近起点").assertIsDisplayed()
        rule.onNode(hasSetTextAction()).performTextReplacement("玄武门")
        val gate=hasText("城门 · 距原地点",substring=true)
        rule.waitUntil(20000){rule.onAllNodes(gate).fetchSemanticsNodes().isNotEmpty()}
        rule.onAllNodes(gate).onFirst().performClick()
        rule.onNodeWithText("起点 · 玄武门",substring=true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭交通信息").performScrollTo().performClick()
        check(runBlocking{vm.store.read(book.trip.id)}==book)
    }

    @Test fun aRegionExplainsWhichEndToChooseAndOpensTheCorrectPicker() {
        val (vm,book)=setup()
        val second=book.on(book.days.first().id)[1]
        rule.onNodeWithTag("leg:${second.id}").performClick()
        rule.waitUntil(20000){rule.onAllNodesWithTag("leg-start-access").fetchSemanticsNodes().isNotEmpty()}
        rule.onNodeWithText("起点只确定到区域").assertIsDisplayed()
        rule.onNodeWithText("未确定").assertDoesNotExist()
        rule.onNodeWithTag("leg-start-access").assertHasClickAction().performClick()
        rule.onNodeWithText("选择附近起点").assertIsDisplayed()
        systemBack()
        rule.onNodeWithText("选择附近起点").assertDoesNotExist()
        rule.onNodeWithContentDescription("关闭交通信息").performScrollTo().performClick()
        check(runBlocking{vm.store.read(book.trip.id)}==book)
    }

    private fun captureDetail(name:String) {
        if(args.getString("surface61Screens")!="yes")return
        rule.waitForIdle()
        val image=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: error("Missing screenshot")
        try {
            val folder=File(ctx.cacheDir,"surface61").apply{mkdirs()}
            File(folder,"$name.png").outputStream().use{
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
            }
        } finally {image.recycle()}
    }

    @Test fun calendarShowsUnbookedBoardingSeparatelyAndReturnsToTheSameTicket() {
        val (vm,book)=setup(calendar=true)
        val day=book.days[1]
        val ticket=book.on(day.id)[1]
        check(ticket.purchased!=true && ticket.startLocalTime==null && book.ticketArrive(ticket)==null)
        check(book.connectionTo(ticket,java.time.Instant.now())==null)
        val hint=requireNotNull(ticket.boardingLabel(day))
        check(hint.contains("12:15") && hint.contains("班次待核"))
        rule.onNode(hasAnyAncestor(hasTestTag("trip-tabs")) and hasText(day.tabName())).performClick()
        rule.waitUntil(10000){vm.dayId==day.id}
        val row=rule.onNodeWithTag("station:${ticket.id}")
        row.assertIsDisplayed()
        rule.onNodeWithText(hint,substring=true).assertIsDisplayed()
        captureDetail("calendar-ticket")
        rule.onNode(hasText("南京站") and hasAnyAncestor(hasTestTag("station:${ticket.id}"))).performClick()
        rule.waitUntil(5000){vm.focus==ticket.id}
        rule.onNodeWithContentDescription("关闭详情").assertIsDisplayed()
        back()
        row.assertIsDisplayed()
        rule.onNodeWithText(hint,substring=true).assertIsDisplayed()
        assertBookUnchanged(vm,book)
    }

    private fun assertBookUnchanged(vm:MainViewModel,book:Book) {
        check(runBlocking{vm.store.read(book.trip.id)}==book)
    }

    @Test fun directionsShowOnTheBoundConnectionAndInItsSheet(){
        val (vm,b)=setup(directions=true)
        val second=b.on(b.days.first().id)[1]
        val hint=requireNotNull(second.arrivalHint)
        val row=hasTestTag("leg:${second.id}")
        val direction=hasText(hint) and hasAnyAncestor(row)
        rule.onNode(direction,useUnmergedTree=true).assertIsDisplayed()
        rule.onNodeWithTag("leg:${second.id}").performClick()
        rule.onNodeWithText("交通信息").assertIsDisplayed()
        // The compact mode chooser opens first. Detail starts with the bound
        // recommendation, without requiring a scroll or a route request.
        rule.onNode((hasText("看明细") or hasText("看路线")) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertHasClickAction().performClick()
        rule.onNode(hasText(hint) and hasAnyAncestor(hasTestTag("leg-passage")),useUnmergedTree=true)
            .assertIsDisplayed()
        captureDetail("suggestion")
        rule.onNodeWithContentDescription("关闭交通信息").performClick()
        rule.onNode(direction,useUnmergedTree=true).assertIsDisplayed()
        check(runBlocking{vm.store.read(b.trip.id)}==b)
    }

    @Test fun storedSourcesGroupRepeatedClaimsAndReturnToSameStation() {
        val (vm,book)=setup()
        val row=book.on(book.days.first().id).first()
        val fact=TravelEvidence("开放预约","演练资料 · 仅用于核对详情布局",
            "https://example.org/visit","2026-01-03",pageTitle="示例展览的参观须知",
            basis="示例索引",expiresAt=java.time.Instant.parse("2026-01-05T00:00:00Z").toEpochMilli())
        val citations=StationSources(listOf(fact,fact.copy(url="https://example.com/visit",
            pageTitle="另一份开放安排与预约说明"))).stored()
        runBlocking { vm.repo.saveItem(row.copy(travelEvidence=citations,
            entranceNote="演练 · 北侧入口",bookingNote="演练 · 核对出行日预约")) }
        rule.waitUntil(10000){vm.book.value?.stop(row.id)?.travelEvidence==citations}
        click("1.玄武湖")
        rule.onNodeWithText("演练 · 北侧入口").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("演练 · 核对出行日预约").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("参考资料 · 1 条").performScrollTo().assertIsDisplayed()
        captureDetail("practical")
        rule.onNodeWithText("参考资料 · 1 条").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(fact.fact).assertIsDisplayed()
        rule.onNodeWithText("example.org").assertIsDisplayed().assertHasClickAction()
        captureDetail("references")
        rule.onNodeWithTag("station-sources").performScrollToNode(hasText("example.com"))
        rule.onNodeWithText("example.com").assertIsDisplayed().assertHasClickAction()
        rule.onAllNodesWithText("资料已过复核期").onFirst().assertExists()
        rule.onNodeWithContentDescription("关闭参考资料").performClick()
        rule.onNodeWithText("参考资料 · 1 条").assertIsDisplayed()
        rule.onNodeWithTag("open-station-sources").performClick()
        rule.waitForIdle()
        systemBack()
        rule.onNodeWithTag("station-sources").assertDoesNotExist()
        check(vm.focus==row.id)
        check(runBlocking{vm.store.read(book.trip.id).stop(row.id)?.purchased}==null)
    }

    @Test fun stationsAndConnections() {
        val (vm,book)=setup()
        val day=book.on(book.days.first().id)
        repeat(2){
            click("1.玄武湖")
            rule.onNodeWithContentDescription("关闭详情").assertIsDisplayed()
            check(vm.focus==day.first().id)
            if(it==0)back() else rule.onNodeWithContentDescription("关闭详情").performClick()
            rule.onNodeWithTag("station:${day.first().id}").assertIsDisplayed()
        }
        for(next in day.drop(1)){
            rule.onNodeWithTag("leg:${next.id}").performScrollTo().performClick()
            rule.onNodeWithText("交通信息").assertIsDisplayed()
            rule.onNodeWithContentDescription("关闭交通信息").performClick()
            rule.onNodeWithTag("leg:${next.id}").assertIsDisplayed()
        }
        tab(2)
        openMuseumTime()
        rule.onNodeWithText("设置时间").assertIsDisplayed()
        // Dispatch to the focused dialog, not to the activity behind it.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        rule.waitForIdle()
        rule.onNodeWithText("设置时间").assertDoesNotExist()
        rule.onNodeWithText("记一笔").assertIsDisplayed()
        rule.onNodeWithContentDescription("保存备注").performClick()
        tab(1)
        click("总览")
        rule.onNodeWithText("计划概览").assertIsDisplayed()
        click("展开全部")
        rule.onNodeWithText("收起").assertExists()
        tab(3)
        rule.onNodeWithContentDescription("备注图 2").performScrollTo().performClick()
        rule.onNodeWithText("2/3").assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭图片").performClick()
        check(runBlocking{vm.store.read(book.trip.id)}==book)
        click("编辑")
        rule.onAllNodesWithContentDescription("拖动换位").onFirst().assertIsDisplayed()
        back()
        check(runBlocking{vm.store.read(book.trip.id)}==book)
    }

    private fun systemBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        rule.waitForIdle()
    }

    @Test fun legBackPopsPreferencesAndDetailsBeforeDismissingWindow() {
        val (_,book)=setup()
        val second=book.on(book.days.first().id)[1]
        val inst=InstrumentationRegistry.getInstrumentation()
        fun pop(){
            inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            rule.waitForIdle()
        }
        rule.onNodeWithTag("leg:${second.id}").performClick()
        click("偏好")
        rule.onNode(hasText("返回") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        pop()
        rule.onNodeWithText("偏好").assertIsDisplayed()
        rule.onNode((hasText("看明细") or hasText("看路线")) and hasAnyAncestor(isDialog())).assertIsDisplayed().assertHasClickAction().performClick()
        rule.onNode(hasText("收起") and hasAnyAncestor(isDialog())).assertIsDisplayed().assertHasClickAction()
        pop()
        rule.onNodeWithText("交通信息").assertIsDisplayed()
        pop()
        rule.waitUntil(5_000){rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()}
        tab(2)
        rule.onNodeWithText("1.南京博物院").assertIsDisplayed()
    }

    @Test fun photosCanZoomPageAndReturnToExactlyTheSameNote() {
        val (vm,book)=setup()
        tab(3)
        val story=book.on(book.days[2].id).first()
        val tag="station:${story.id}"
        val card=rule.onNodeWithTag(tag)
        val picture=hasContentDescription("备注图 1") and hasAnyAncestor(hasTestTag(tag))
        rule.waitUntil(12000){rule.onAllNodes(picture,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        val origin=card.fetchSemanticsNode().boundsInRoot
        captureDetail("note-three-photos")
        rule.onNode(picture,useUnmergedTree=true).performTouchInput{ click(center) }
        val first=rule.onNodeWithTag("viewer-photo-0")
        rule.onNodeWithText("1/3").assertIsDisplayed()
        first.performTouchInput{doubleClick(center)}
        first.performTouchInput{swipeUp()}
        rule.onNodeWithText("1/3").assertIsDisplayed()
        captureDetail("album-zoom")
        first.performTouchInput{doubleClick(center)}
        first.performTouchInput{swipeLeft()}
        rule.waitUntil(5000){rule.onAllNodesWithText("2/3").fetchSemanticsNodes().isNotEmpty()}
        captureDetail("album-swipe")
        rule.onNodeWithContentDescription("关闭图片").performClick()
        rule.waitForIdle()
        val after=card.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        Assert.assertEquals(origin.top,after.top,2f)

        rule.onNode(hasText("建筑相册",substring=true) and hasAnyAncestor(hasTestTag(tag)),
            useUnmergedTree=true).performTouchInput{click(center)}
        rule.waitUntil(12000){rule.onAllNodesWithTag("guide-photos").fetchSemanticsNodes().isNotEmpty()}
        rule.onNodeWithTag("guide-photos").assertIsDisplayed()
        captureDetail("detail-three-photos")
        rule.onNodeWithContentDescription("关闭详情").performClick()
        rule.waitForIdle()
        card.assertIsDisplayed()
        Assert.assertEquals(book,runBlocking{vm.store.read(book.trip.id)})
    }

    @Test fun stationBlankAreaAndInlineExpansionHaveSeparateHitTargets() {
        val (vm,book)=setup()
        val first=book.on(book.days.first().id).first()
        val card=rule.onNodeWithTag("station:${first.id}")
        card.performTouchInput { click(percentOffset(.07f,.89f)) }
        rule.onNodeWithContentDescription("关闭详情").assertIsDisplayed()
        check(vm.focus==first.id)
        back()
        tab(2)
        val item=book.on(book.days[1].id)[2]
        val tag="station:${item.id}"
        val station=rule.onNodeWithTag(tag)
        station.performScrollTo()
        rule.uncoverStation(station)
        // The three floating actions are the real hit targets at the bottom.
        // Position the full note between those actions and the pinned rail.
        val tabs=rule.onNodeWithTag("trip-tabs").fetchSemanticsNode().boundsInRoot
        val top=station.fetchSemanticsNode().boundsInRoot.top
        rule.onNodeWithTag("journey-stream").performSemanticsAction(SemanticsActions.ScrollBy) {
            it(0f,top-tabs.bottom-tabs.height*.20f)
        }
        rule.waitForIdle()
        fun hitLastGlyph(suffix:String) {
            val node=rule.onNode(hasAnyAncestor(hasTestTag(tag)) and hasText(suffix,substring=true),useUnmergedTree=true)
            val results=mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get->check(get(results)) }
            val result=results.single()
            val text=result.layoutInput.text.text
            check(text.endsWith(suffix))
            val center=result.getBoundingBox(text.lastIndex).center
            node.performTouchInput { click(center) }
            rule.waitForIdle()
            check(vm.screen=="日程"){"Inline action left the schedule: ${vm.screen}"}
            rule.onNodeWithText("记一笔").assertDoesNotExist()
            rule.onNodeWithContentDescription("关闭详情").assertDoesNotExist()
        }
        val before=station.fetchSemanticsNode().boundsInRoot.height
        captureDetail("note-collapsed")
        hitLastGlyph("…展开")
        captureDetail("note-expanded")
        check(station.fetchSemanticsNode().boundsInRoot.height>before)
        hitLastGlyph("收起")
        check(station.fetchSemanticsNode().boundsInRoot.height==before)
        check(runBlocking{vm.store.read(book.trip.id)}==book)
    }

    @Test fun leavingDuringLookupCannotOpenStaleNavigation() {
        val (vm,book)=setup()
        val day=book.days.first().id
        val (first,second)=book.on(day)
        rule.runOnIdle {
            vm.select(day,first.id)
            vm.navigate(first,true)
            vm.select(day,second.id)
            vm.select(day,first.id)
        }
        rule.waitForIdle()
        rule.runOnIdle {
            check(vm.routeChoice==null && vm.lookingUpDestination==null)
            vm.navigate(first,true)
            vm.compareRoute(first,second,"步行",null,null)
        }
        rule.waitUntil(8000){rule.onNodeWithText("查看步行路线").isDisplayed()}
        rule.runOnIdle {
            check(vm.routeChoice?.end?.id==second.id)
            check(vm.routeChoice?.start?.id==first.id)
        }
        click("取消")
    }

    @Test fun directStationActionsReturnToSameStation() {
        val (vm,book)=setup()
        val stops=book.on(book.days.first().id)
        val second=stops[1]
        val station=rule.onNodeWithTag("station:${second.id}")
        station.performScrollTo()
        rule.onNodeWithContentDescription(second.title).performClick()
        rule.onNodeWithContentDescription("关闭详情").assertIsDisplayed()
        check(vm.focus==second.id)
        click("导航")
        // Navigation resolves the actual gate on Dispatchers.Default first.
        rule.waitUntil(8000){rule.onNodeWithText("打开地图").isDisplayed()}
        rule.onNodeWithText("打开地图").assertIsDisplayed()
        check(vm.routeChoice?.end?.id==second.id)
        captureDetail("detail-map-chooser")
        click("取消")
        rule.onNodeWithTag("station-more").performClick()
        captureDetail("station-more")
        click("打车")
        captureDetail("station-taxi")
        rule.onNodeWithText("打车去这里").assertIsDisplayed()
        click("从上一站出发")
        rule.onNodeWithText("交通信息").assertIsDisplayed()
        rule.onNode(hasText("打车") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭交通信息").performClick()
        rule.onNodeWithContentDescription("关闭详情").assertIsDisplayed()
        rule.onNodeWithTag("station-more").performClick()
        val already=book.places.count{it.name==second.title && it.city=="南京"}
        if(already==0) {
            rule.onNodeWithTag("place-bookmark-tools").assertIsDisplayed().performClick()
            captureDetail("station-saved")
            rule.waitUntil(12_000){vm.book.value?.places?.count{it.name==second.title && it.city=="南京"}==1}
        }
        rule.onNodeWithTag("place-bookmark-tools").assertIsDisplayed().assertTextContains("已收藏")
        rule.onNodeWithTag("station-progress-tools").assertTextContains("打卡").performClick()
        rule.waitUntil(12_000){vm.book.value?.stop(second.id)?.status==ItemStatus.COMPLETED}
        back()
        station.assertIsDisplayed()
        rule.onNodeWithContentDescription("行程工具").performClick()
        rule.onNodeWithText("撤销上次修改").performScrollTo()
        captureDetail("trip-tools")
        rule.onNodeWithText("撤销上次修改").performClick()
        rule.waitUntil(12_000){vm.book.value?.stop(second.id)?.status==second.status}
        val current=runBlocking{vm.store.read(book.trip.id)}
        check(current.on(book.days.first().id).map{it.id}==stops.map{it.id})
        check(current.places.count{it.name==second.title && it.city=="南京"}==maxOf(1,already))
    }

    @Test fun reorderPreviewConfirmReopenAndUndo() {
        val (vm,book)=setup()
        val day=book.days.first().id
        val rows=book.on(day)
        click("编辑")
        click("1.玄武湖")
        click("下移")
        rule.waitUntil(10_000){vm.screen=="变更预览"}
        check(runBlocking{vm.store.read(book.trip.id)}==book)
        click("放弃")
        rule.waitForIdle()
        check(runBlocking{vm.store.read(book.trip.id)}==book)
        click("下移")
        rule.waitUntil(10_000){vm.screen=="变更预览"}
        click("确认调整")
        rule.waitUntil(12_000){vm.screen=="日程" && vm.book.value?.on(day)?.firstOrNull()?.id==rows[1].id}
        rule.onNodeWithTag("station:${rows[1].id}").performScrollTo()
        val title=rule.onNodeWithText("1.南京总统府")
        rule.uncoverStation(title)
        title.assertIsDisplayed().performClick()
        val close=rule.onNodeWithContentDescription("关闭详情")
        rule.waitUntil(5_000){close.isDisplayed()}
        close.assertIsDisplayed()
        check(vm.focus==rows[1].id)
        back()
        rule.onNodeWithContentDescription("行程工具").performClick()
        rule.onNodeWithText("撤销上次修改").performScrollTo().performClick()
        rule.waitUntil(12_000){vm.book.value?.on(day)?.map{it.id}==rows.map{it.id}}
    }

    @Test fun ticketTimesAndTitleDispatchToDifferentTargets() {
        val (vm,book)=setup()
        tab(2)
        val ticket=book.on(book.days[1].id)[1]
        val root=hasAnyAncestor(hasTestTag("station:${ticket.id}"))
        for(clock in listOf("12:30","17:15")){
            val button=rule.onNode(hasText(clock) and root)
            button.performScrollTo().assertIsDisplayed().performTouchInput{click(center)}
            rule.onNodeWithText("记一笔").assertIsDisplayed()
            rule.onNodeWithContentDescription("关闭详情").assertDoesNotExist()
            captureDetail(if(clock=="12:30")"ticket-departs" else "ticket-arrives")
            systemBack()
        }
        rule.onNode(hasText("南京站") and root).performClick()
        rule.onNodeWithContentDescription("关闭详情").assertIsDisplayed()
        check(vm.focus==ticket.id)
        captureDetail("ticket-detail")
        back()
        check(runBlocking{vm.store.read(book.trip.id)}==book)
    }

    @Test fun timeDraftBackAndDismissDoNotCommit() {
        val (vm,book)=setup()
        tab(2)
        openMuseumTime()
        val column=rule.onNodeWithContentDescription("开始小时")
        column.performTouchInput{swipeUp()}
        captureDetail("time-wheel")
        rule.waitForIdle()
        systemBack()
        rule.onNodeWithText("09:00-11:00").assertIsDisplayed()
        click("09:00-11:00")
        click("清除时间")
        rule.onNodeWithText("设置时间").assertIsDisplayed()
        captureDetail("time-unset")
        systemBack()
        check(runBlocking{vm.store.read(book.trip.id)}==book)
        rule.onNodeWithText("09:00 - 11:00").assertIsDisplayed()
        rule.onNodeWithTag("trip-tabs").performTouchInput{swipeLeft()}
        rule.waitForIdle()
        check(vm.dayId==book.days[1].id)
    }

    @Test fun prepareForManualInspection() {
        Assume.assumeTrue(args.getString("keepFixture")=="yes")
        setup()
    }
}
