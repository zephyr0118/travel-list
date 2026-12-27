package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.Build
import android.view.Choreographer
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Opt-in device evidence. Use the app's actual detail, map, guide, photo,
 * comparison and editor surfaces. All itinerary rows belong to this run,
 * are kept out of Room and have no user-supplied content. */
class SiteCoverage80Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val ctx get()=instrumentation.targetContext
    private val layers get()=ctx.getSharedPreferences("layers04",0)
    private val leads get()=ctx.getSharedPreferences("gallery_lead",0)
    private var previous:Map<String,Boolean?>?=null
    private lateinit var vm:MainViewModel
    private val ownedFiles=mutableListOf<File>()
    private val trip=TripEntity(UUID.randomUUID().toString(),"周末散步",TripStatus.UPCOMING,
        startDate="2027-05-01",endDate="2027-05-01",defaultTimezoneId="Asia/Shanghai",
        createdAt="",updatedAt="")
    private val day=DayEntity("d-"+trip.id,trip.id,1,"2027-05-01",sortOrder=1)
    private fun stop(city:String?,name:String,order:Int=1,type:ItemType=ItemType.SIGHTSEEING)=
        ItemEntity("s-"+trip.id+"-"+order,trip.id,day.id,PoolState.SCHEDULED,type,name,city=city,
            startLocalTime="09:00",durationMinutes=60,sortOrder=order,createdAt="",updatedAt="")
    private fun book(vararg items:ItemEntity)=Book(trip,listOf(day.copy(primaryCity=items.first().city)),items.toList())
    private fun beats(vararg steps:Pair<String,String>)=Json.encodeToString(
        steps.mapIndexed{index,(time,action)->Beat("b"+index,time,action,"行程记录")})

    @Before fun prepare(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("sites80Screens")=="yes")
        check(ctx.packageName.endsWith(".debug") &&
            (Build.MODEL.contains("sdk",true) || Build.HARDWARE in setOf("ranchu","goldfish")))
        previous=listOf("tiles","research","routes61").associateWith{key->
            if(layers.contains(key))layers.getBoolean(key,false) else null
        }
        check(layers.edit().putBoolean("tiles",false).putBoolean("research",false)
            .putBoolean("routes61",false).commit())
        vm=rule.runOnIdle{ViewModelProvider(rule.activity)["sites80",MainViewModel::class.java]}
        check(vm.keys.get("ALONG").let{it.isNullOrBlank() || it=="offline-travel-receipt-test"})
        runBlocking{
            vm.cloud.awaitLocalHistory()
            CityAtlas.index(ctx)
        }
    }

    @After fun restore(){
        val old=previous ?: return
        try{
            rule.runOnUiThread{rule.activity.setContent{}}
        }finally{
            ownedFiles.forEach{it.delete()}
            val edit=layers.edit()
            old.forEach{(key,value)->if(value==null)edit.remove(key) else edit.putBoolean(key,value)}
            check(edit.commit())
        }
    }

    private fun shot(name:String){
        require(name.matches(Regex("[a-z0-9-]+")))
        rule.waitForIdle()
        val rendered=CountDownLatch(1)
        instrumentation.runOnMainSync{
            val clock=Choreographer.getInstance()
            fun frame(count:Int){
                clock.postFrameCallback{if(count==1)rendered.countDown() else frame(count-1)}
            }
            frame(5)
        }
        check(rendered.await(4,TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        val image=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try{
            val folder=File(ctx.cacheDir,"sites80").apply{mkdirs()}
            File(folder,name+".png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
            android.util.Log.i("Sites80Evidence",name)
        }finally{image.recycle()}
    }

    private fun exists(match:SemanticsMatcher,raw:Boolean=false)=
        rule.onAllNodes(match,useUnmergedTree=raw).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(match:SemanticsMatcher,raw:Boolean=false){
        rule.waitUntil(25_000){exists(match,raw)}
    }
    private fun tag(value:String,raw:Boolean=false)=rule.onNodeWithTag(value,useUnmergedTree=raw)
    private fun text(value:String,partial:Boolean=false)=rule.onNodeWithText(value,substring=partial)
    private fun focus(match:SemanticsMatcher):SemanticsNodeInteraction {
        waitFor(match)
        return rule.onAllNodes(match).onFirst().performScrollTo().assertIsDisplayed()
    }
    private fun visible(value:String)=focus(hasText(value,substring=true))
    private fun tap(value:String)=focus(hasText(value)).assertHasClickAction().performClick()
    private fun tapGuideAction(label:String){
        val match=hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag("guide-scroll"))
        waitFor(match)
        // The strip only scrolls horizontally. First reveal the actual
        // button in its containing vertical guide and then inside the strip.
        tag("guide-scroll").performScrollToNode(match)
        rule.onNode(match).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .assertHasClickAction().performClick()
    }
    private fun restoreMatching(){
        // Avoid dispatching a tap through the transient, in-window success
        // message. Wait for it to leave and then re-resolve the active row.
        rule.waitUntil(12_000){!exists(hasText("已选用此地点",substring=true))}
        tapGuideAction("恢复自动匹配")
    }
    private fun mounted(b:Book,station:ItemEntity=b.items.first(),firstPage:String="详情",compact:Boolean=false){
        rule.runOnUiThread{
            vm.focus=station.id
            vm.dayId=station.dayId
            vm.chosen.value=b.trip.id
            vm.go(firstPage,reset=true)
            rule.activity.setContent{
                val density=LocalDensity.current
                val scale=if(compact)Density(density.density,1.35f) else density
                CompositionLocalProvider(LocalDensity provides scale){
                    TripExecutorTheme(darkTheme=false){
                        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                            val frame=if(compact)Modifier.widthIn(max=320.dp) else Modifier
                            FixtureWindow(vm,b,frame.fillMaxSize())
                        }
                    }
                }
            }
        }
        if(firstPage=="详情")waitFor(hasTestTag("guide-scroll"))
        rule.waitForIdle()
    }

    @Composable private fun FixtureWindow(vm:MainViewModel,b:Book,frame:Modifier){
        val page=vm.screen
        val snack=remember{SnackbarHostState()}
        LaunchedEffect(vm){vm.messages.collectLatest{snack.showSnackbar(it.text)}}
        val title=when(page){"详情"->"地点详情";"变更预览"->"看看有什么变化";"助手"->b.trip.name;else->page}
        val detailBar=remember(page,vm.focus){mutableIntStateOf(0)}
        Scaffold(modifier=frame.imePadding(),snackbarHost={
            if(page=="详情")DetailSnackbar(snack,detailBar) else SnackbarHost(snack)
        },
            topBar={AlongTopBar(vm,page,title,false,true)},
            bottomBar={
                if(page=="跟走")Row(Modifier.fillMaxWidth().navigationBarsPadding()
                    .padding(horizontal=10.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.SpaceEvenly){JourneyActions(vm,b)}
            }
        ){pad->
            Box(Modifier.padding(pad).consumeWindowInsets(pad).fillMaxSize().testTag("site-frame")){
                when(page){
                    "详情" -> key(vm.focus){CompositionLocalProvider(LocalDetailBarHeight provides detailBar){Guide(vm,b)}}
                    "变更预览" -> Diff(vm)
                    "助手" -> Assistant(vm,b)
                    "跟走" -> Now(vm,b,true)
                }
            }
        }
    }

    private fun controls(){
        val frame=tag("site-frame").fetchSemanticsNode().boundsInRoot
        val left=tag("station-primary").assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
        val right=tag("station-more").assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
        check(left.left>=frame.left-1 && left.right<=right.left+1 && right.right<=frame.right+1)
        check(left.bottom<=frame.bottom+1 && right.bottom<=frame.bottom+1 && left.height>0 && right.height>0)
        text("问 AI").assertIsDisplayed().assertHasClickAction()
    }

    @Test fun activeDetailKeepsOneToolbarAndCanAskAboutTheStation(){
        val s=stop("泉州","开元寺")
        mounted(book(s))
        controls()
        rule.onAllNodesWithText("导航").assertCountEquals(1)
        shot("detail")
        tag("station-more").performClick()
        waitFor(hasText("比较替代地点"))
        text("编辑地点").assertHasClickAction()
        text("比较替代地点").assertHasClickAction()
        val ask=hasText("问 AI") and hasAnyAncestor(isDialog())
        focus(ask)
        shot("ask")
        rule.onNode(ask).performClick()
        rule.waitUntil(8_000){vm.screen=="助手" && vm.studio.ready}
        check(vm.assistantTarget==s.id && vm.studio.owner==trip.id && !vm.studio.busy)
        check(vm.studio.input.contains("下一站"))
        shot("ask-station")
    }

    @Test fun compactAndUnlocatedActionsStayAboveSystemNavigation(){
        val known=stop("北京","景山公园")
        mounted(book(known),compact=true)
        controls()
        tag("station-primary").assertTextContains("导航",substring=true)
        val bar=listOf("station-primary","place-bookmark","station-finish","station-more").map{action->
            val node=tag(action).assertIsDisplayed().assertHasClickAction()
            // Material IconButton has a 40 dp painted surface inside a
            // 48 dp touch target. Assert the real hit area of this control.
            if(action=="station-more")node.assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
            else node.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            val bounds=node.fetchSemanticsNode().boundsInRoot
            val full=node.fetchSemanticsNode().size
            check(bounds.width>=full.width-1f && bounds.height>=full.height-1f){action+" clipped"}
            bounds
        }
        check(bar.zipWithNext().all{(a,z)->a.right<=z.left+1f})
        shot("narrow")
        tag("station-more").performClick()
        focus(hasText("编辑地点"))
        text("比较替代地点").assertHasClickAction()
        shot("narrow-tools")
        rule.onNodeWithContentDescription("关闭更多操作").performClick()
        val unknown=stop(null,"午后会合地点")
        mounted(book(unknown),compact=true)
        controls()
        tag("station-primary").assertTextContains("补充地点",substring=true)
        text("导航").assertDoesNotExist()
        shot("missing")
        text("问 AI").performClick()
        rule.waitUntil(8_000){vm.screen=="助手"}
        check(vm.assistantTarget==unknown.id && vm.scope=="此项" && !vm.studio.busy)
    }

    @Test fun hotelCheckInReturnsToTheLuggageCounter(){
        val hotel=stop("南京","入住 · 湖边客栈",type=ItemType.HOTEL).copy(
            address="演练街 12 号",entranceNote="由东侧大堂进，核对寄存编号",
            notes="抵达时先确认房间和次日离开时间，行李凭寄存单领取。",
            nights=1,openingHoursRaw="计划 15:00 入住，次日 11:00 前退房",
            startLocalTime="15:00",durationMinutes=25)
        val pickup=stop("南京","退房与取行李",order=2,type=ItemType.HOTEL).copy(
            address=hotel.address,entranceNote="回到大堂寄存处",dateShift=1,
            startLocalTime="10:20",durationMinutes=25,
            editedSteps=beats("10:20" to "办理退房","10:30" to "取包并核对行李件数"))
        val b=book(hotel,pickup)
        mounted(b)
        visible("计划入住 1 晚")
        text("入住与离开").assertIsDisplayed()
        shot("hotel")
        tag("guide-scroll").performScrollToNode(hasTestTag("guide-next"))
        tag("guide-next").performScrollTo().assertIsDisplayed().performClick()
        rule.waitUntil(8_000){vm.focus==pickup.id}
        visible("离开前")
        text("10:30  取包并核对行李件数").performScrollTo().assertIsDisplayed()
        shot("pickup")
    }

    private fun timedStop()=stop("泉州","慢行街区").copy(
        notes="散步途中注意人流，从东侧街口离开。",
        editedSteps=beats("09:00" to "在街口会合","09:20" to "看沿街老店","09:50" to "返回入口"))

    @Test fun timedStepEditPreviewsWithoutCommitting(){
        val s=timedStop()
        val b=book(s)
        mounted(b)
        val step=hasContentDescription("在街口会合",substring=true)
        focus(step).performClick()
        focus(step).assertTextContains("行程记录",substring=true).assertTextContains("20分钟",substring=true)
        shot("step")
        tap("编辑步骤")
        visible("设提醒")
        text("缩短").assertHasClickAction()
        text("延长").assertHasClickAction()
        text("设提醒").assertHasClickAction()
        shot("advice")
        focus(step).performClick()
        text("调整分时步骤").assertIsDisplayed()
        val updated="在东侧街口会合，先看街巷导览牌"
        rule.onNodeWithContentDescription("做什么").performTextReplacement(updated)
        text("预览").assertIsEnabled()
        shot("step-edit")
        text("预览").performClick()
        rule.waitUntil(12_000){vm.review!=null && vm.screen=="变更预览"}
        val change=checkNotNull(vm.review).changes.single()
        check(change.id==s.id && change.after.toString().contains(updated))
        text("放弃").assertIsDisplayed()
        shot("step-preview")
        text("放弃").performClick()
        rule.waitUntil(8_000){vm.review==null && vm.screen=="详情"}
        focus(step)
        check(b.items.single()==s && s.beats().first().action=="在街口会合")
    }

    @Test fun liveGuideChangesStepsAndKeepsTicketAndEditorActions(){
        val s=timedStop()
        val b=book(s)
        mounted(b,firstPage="跟走")
        tap("下一步")
        visible("站内导览  2/3")
        text("09:20  看沿街老店").assertIsDisplayed()
        shot("follow-guide")
        tap("上一步")
        visible("站内导览  1/3")
        visible("加入收藏")
        text("复制目的地").assertHasClickAction()
        text("编辑").assertHasClickAction()
        text("票夹").assertHasClickAction()
        shot("follow-extra")
        tap("详情")
        waitFor(hasTestTag("guide-scroll"))
        controls()
        check(vm.focus==s.id)
    }

    @Test fun verifiedImagePinsAndUnpinsWithItsOwnCredit(){
        val s=stop("北京","故宫博物院")
        val b=book(s)
        check(!leads.contains(s.id))
        val photos=runBlocking{readablePhotos(ctx,s.loadGallery(ctx,b.trip,s.city).filter{it.specific})}
        val index=photos.indexOfFirst{it.uri.endsWith("/M978574.jpg")}
        check(index>0)
        val picked=photos[index]
        try{
            mounted(b)
            waitFor(hasTestTag("guide-photo-"+index))
            tag("guide-photo-"+index).performScrollTo().assertIsDisplayed().performClick()
            val credit=hasText("神武门 · ©",substring=true) and hasAnyAncestor(isDialog())
            waitFor(credit)
            rule.onNode(credit).assertIsDisplayed().performClick()
            val lock=hasText("锁定为首图")
            focus(lock)
            shot("pin")
            rule.onNode(lock).performClick()
            rule.waitUntil(12_000){
                leads.getString(s.id,null)==picked.uri && !exists(isDialog()) &&
                    exists(hasContentDescription("神武门 · ©",substring=true) and hasTestTag("guide-photo-0"))
            }
            tag("guide-photo-0").performScrollTo().performClick()
            waitFor(credit)
            rule.onNode(credit).performClick()
            focus(hasText("取消首图锁定"))
            shot("unpin")
            text("取消首图锁定").performClick()
            rule.waitUntil(10_000){!leads.contains(s.id) && !exists(isDialog())}
            check(s.photoUri==null)
        }finally{
            check(leads.edit().remove(s.id).commit())
        }
    }

    private fun campus()=stop("开封","河南大学",2)
    private fun showOptions(s:ItemEntity){
        val city=requireNotNull(s.city)
        val prior=stop(city,"龙亭公园").copy(startLocalTime="08:00",durationMinutes=25,
            latitude=34.8117,longitude=114.3485,datum="WGS84")
        val next=stop(city,"铁塔公园",3).copy(startLocalTime="10:40",
            latitude=34.8158,longitude=114.3681,datum="WGS84")
        runBlocking{CityAtlas.load(ctx,city)}
        check(s.placeOptions(ctx,city).size>=2)
        mounted(book(prior,s,next),s)
        tag("guide-evidence").performScrollTo().assertIsDisplayed().performClick()
        visible("仅在本机比较相邻站")
        waitFor(hasText("选用该位置"))
        check(rule.onAllNodesWithText("选用该位置").fetchSemanticsNodes().size>=2)
        focus(hasText("选用该位置"))
        check(!exists(hasText("· 分店 ·",substring=true)))
        waitFor(hasText("· 校区 ·",substring=true))
    }

    @Test fun compareCampusSelectThenRestoreAutomaticMatching(){
        val s=campus()
        try{
            showOptions(s)
            shot("evidence")
            tap("选用该位置")
            rule.waitUntil(15_000){PublicData.choice(ctx,s,s.city)!=null}
            val selected=checkNotNull(PublicData.choice(ctx,s,s.city))
            check(selected in s.placeOptions(ctx,s.city))
            visible("当前选用")
            val top=tag("station-primary").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            val notice=hasText("已选用此地点",substring=true)
            rule.waitUntil(5_000){
                rule.onAllNodes(notice).fetchSemanticsNodes().any{
                    it.boundsInRoot.height>0f && it.boundsInRoot.bottom<=top+1f
                }
            }
            shot("pick")
            restoreMatching()
            rule.waitUntil(15_000){PublicData.choice(ctx,s,s.city)==null && !exists(hasText("当前选用"))}
            focus(hasTestTag("guide-evidence"))
            check(s.latitude==null && s.longitude==null)
            shot("restored")
        }finally{
            PublicData.choose(ctx,s,s.city,null)
        }
    }

    @Test fun changedLocalCatalogueRefusesStalePositionAndOffersFreshOptions(){
        val s=campus()
        try{
            showOptions(s)
            // A long tour can evict both the drawing and the independent
            // POI directory while an earlier candidate is still visible.
            val previous=s.placeOptions(ctx,s.city)
            runBlocking{
                for(city in listOf("平潭","漳州","潮州","万宁","琼海","文昌","镇江","嘉兴","扬州"))
                    CityAtlas.load(ctx,city)
                for(place in listOf("定安县","屯昌县","澄迈县","五指山市","保亭黎族苗族自治县",
                    "琼中黎族苗族自治县","白沙黎族自治县","陵水黎族自治县","乐东黎族自治县"))
                    Districts.load(ctx,place)
            }
            check(previous.first() !in s.placeOptions(ctx,s.city))
            tap("选用该位置")
            visible("地点资料已变化，请重新选择")
            waitFor(hasText("选用该位置"))
            check(PublicData.choice(ctx,s,s.city)==null)
            visible("地点资料已变化，请重新选择")
            shot("evidence-error")
            tap("选用该位置")
            rule.waitUntil(15_000){PublicData.choice(ctx,s,s.city)!=null}
            waitFor(hasText("当前选用"))
            check(!exists(hasText("地点资料已变化，请重新选择")))
            restoreMatching()
            rule.waitUntil(15_000){PublicData.choice(ctx,s,s.city)==null}
        }finally{
            PublicData.choose(ctx,s,s.city,null)
        }
    }

    @Test fun expiredAndUnreadableResearchRemainVisibleWithWarnings(){
        val item=TravelEvidence("入口","计划从东侧入口集合，出行前核对当天开放情况。",
            "https://example.org/park/entry","2020-03-11",pageTitle="演练公园导览说明",
            expiresAt=Instant.parse("2020-03-12T08:00:00Z").toEpochMilli())
        check(item.valid())
        val s=stop("南京","演练公园").copy(travelEvidence=StationSources(listOf(item)).stored())
        mounted(book(s))
        focus(hasTestTag("open-station-sources")).assertTextContains("资料已过复核期",substring=true).performClick()
        waitFor(hasTestTag("station-sources"))
        text("资料已过复核期").assertIsDisplayed()
        text("example.org").assertHasClickAction()
        shot("expired")
        rule.onNodeWithContentDescription("关闭参考资料").performClick()
        val unreadable=s.copy(travelEvidence="{")
        mounted(book(unreadable))
        visible("参考资料无法读取，请重新核对")
        shot("unreadable")
    }

    @Test fun islandLoopSwitchChangesTheAllowanceOffline(){
        val s=stop("厦门","鼓浪屿").copy(durationMinutes=240)
        mounted(book(s))
        tap("三丘田码头往返 · 岛上步行")
        // The mode strip scrolls horizontally. Reveal its following
        // heading in the enclosing vertical list before tapping the tab.
        val minutes=hasText("米   ·   步行约",substring=true)
        focus(minutes)
        tap("精华")
        visible("供游览、等候和返程缓冲")
        val selected=focus(minutes).fetchSemanticsNode().config[SemanticsProperties.Text]
        visible("按每分钟 60 米估算，未核实现场封路")
        visible("三丘田码头往返 · 岛上步行")
        shot("local")
        focus(minutes)
        tap("快速")
        check(focus(minutes).fetchSemanticsNode().config[SemanticsProperties.Text]!=selected)
        visible("按每分钟 60 米估算，未核实现场封路")
        shot("local-details")
    }

    @Test fun gardenPathSelectsAnotherSightAndUndoesTheLeg(){
        val s=stop("太原","太原植物园").copy(durationMinutes=12)
        mounted(book(s))
        focus(hasTestTag("inside-walks")).performClick()
        val input=hasSetTextAction()
        focus(input).performTextReplacement("桃花园")
        waitFor(hasText("✓  桃花园"))
        waitFor(hasText("选这段，继续走"))
        visible("步行已占用本站预留时间")
        shot("site-budget")
        val steps=hasText("绕开已标记的台阶")
        focus(steps).performClick()
        rule.onNode(steps).assertIsOn().performClick()
        rule.onNode(steps).assertIsOff()
        waitFor(hasText("选这段，继续走"))
        val mini=hasContentDescription("当前地标附近 → 桃花园")
        focus(mini)
        shot("site-mini")
        rule.onNode(mini).performClick()
        waitFor(hasTestTag("regional-atlas") and hasAnyAncestor(isDialog()),true)
        rule.onNodeWithContentDescription("步道全图").assertIsDisplayed()
        shot("site-map")
        val target=hasContentDescription("预览到",substring=true)
        rule.onAllNodes(target).onFirst().assertIsDisplayed().performTouchInput{click()}
        text("当前地标附近 → 桃花园").assertDoesNotExist()
        rule.onNodeWithContentDescription("关闭步道").performClick()
        focus(input).performTextReplacement("桃花园")
        waitFor(hasText("✓  桃花园"))
        waitFor(hasText("选这段，继续走"))
        visible("开放状态、通行限制和无障碍条件")
        tapGuideAction("选这段，继续走")
        visible("已选 1 段")
        tag("guide-scroll").performScrollToNode(hasText("撤回上一段"))
        text("撤回上一段").performScrollTo().assertIsDisplayed()
        shot("site-plan")
        tapGuideAction("撤回上一段")
        text("已选 1 段",true).assertDoesNotExist()
        focus(input).performTextReplacement("没有此演练地标99887")
        visible("没有符合名称和分类的点位")
        shot("site-empty")
        tap("清空检索")
        check(s.latitude==null && s.longitude==null && vm.review==null)
    }

    @Test fun westStreetUsesTheNeighbouringStopsForDirection(){
        val a=stop("泉州","开元寺").copy(latitude=24.917327,longitude=118.581074,
            datum="WGS84",startLocalTime="08:00",durationMinutes=30)
        val s=stop("泉州","西街",2)
        val z=stop("泉州","东侧街口",3).copy(latitude=24.915315,longitude=118.586484,
            datum="WGS84",startLocalTime="10:15")
        val b=book(a,s,z)
        mounted(b,s)
        tap("沿西街向东走")
        waitFor(hasTestTag("regional-atlas") and hasAnyAncestor(hasTestTag("street-mini")),true)
        tag("street-mini",true).performScrollTo().assertIsDisplayed()
        visible("起终点是街上的参考位置")
        shot("street")
        tag("street-mini",true).performScrollTo().performTouchInput{click()}
        waitFor(hasTestTag("regional-atlas") and hasAnyAncestor(hasTestTag("street-full")),true)
        tag("street-full",true).assertIsDisplayed()
        text("WGS84 街段位置",true).assertIsDisplayed()
        shot("street-full")
        rule.onNodeWithContentDescription("关闭街段").performClick()
        tag("street-full",true).assertDoesNotExist()
        check(s.latitude==null && vm.review==null)
    }

    /** Exercise the HTML reader with a bundled, credited photograph and
     * a newly captured rendering of this isolated test day's real map. */
    @Test fun importedGuideShowsItsOwnTextPhotoAndRegionalMap(){
        val south=stop("北京","午门").copy(latitude=39.9137,longitude=116.3913,datum="WGS84")
        val north=stop("北京","神武门",2).copy(latitude=39.9225,longitude=116.3909,datum="WGS84",
            startLocalTime="10:30")
        val route=book(south,north)
        rule.runOnUiThread{
            vm.dayId=day.id
            vm.focus=south.id
            rule.activity.setContent{
                TripExecutorTheme(darkTheme=false){
                    Surface(Modifier.fillMaxSize().systemBarsPadding()){
                        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                            Box(Modifier.fillMaxWidth().height(320.dp).testTag("archive-region")){
                                World(vm,route,route.items,320,"draft-region"){}
                            }
                        }
                    }
                }
            }
        }
        waitFor(hasTestTag("map-credit"))
        waitFor(hasContentDescription("第1站",substring=true))
        waitFor(hasContentDescription("第2站",substring=true))
        rule.waitUntil(20_000){!exists(hasText("正在绘制地图",substring=true),raw=true)}
        rule.waitForIdle()
        val pixels=tag("archive-region").captureToImage().asAndroidBitmap()
        val map=ByteArrayOutputStream().use{out->
            check(pixels.compress(Bitmap.CompressFormat.PNG,100,out))
            Base64.getEncoder().encodeToString(out.toByteArray())
        }
        val picture=ctx.assets.open("journey70/M155869845.jpg").use{Base64.getEncoder().encodeToString(it.readBytes())}
        val html="""<!doctype html><html><head><title>北京 · 2027 · 中轴散步</title></head><body>
            <script>const [days,names,rail,tips,maps,hot,refs,pics,txt,parts,dates,night] = [
            [[["北京","沿中轴漫步","上午"],[["09:00-10:00","太和殿","参观","太和殿","P0","从南向北看中轴。","留意丹陛两侧的铜缸。","下雨改走东侧连廊。"]]]],
            ["北京"],[],[],[["午门到神武门","故宫中轴"]],[],[],
            {"P0":"data:image/jpeg;base64,$picture","M0":"data:image/png;base64,$map"},
            [],[[["0","0","中轴"]]],["5月1日"],["北京"]];</script>
            <article id="a-0" data-id="0"><h3>太和殿</h3><time>09:00-10:00</time>
            <p>从南向北看中轴，先看台基，再抬头看重檐。</p>
            <p>图为太和殿 · © N509FZ · CC BY-SA 4.0 · Wikimedia Commons</p>
            <div class="beat"><div><b>09:00</b><span>从南侧看殿前广场</span></div>
              <div><b>09:30</b><span>沿东侧看台基细节</span></div></div>
            <div class="note">遇到闭馆先核对当天公告。</div><div class="forward">继续往北走。</div>
            <div class="loc">北京</div><div class="duration">1 小时</div></article></body></html>"""
        val draft=GuideReader.read(html.encodeToByteArray())
        check(!draft.plain && draft.pictures.size==2)
        draft.pictures.forEach{(name,bytes)->
            val id=draft.guide.assets.getValue(name)
            if(!ctx.guideAsset(id).exists())ctx.storePicture(id,bytes)?.let{ownedFiles.add(it)}
        }
        val visit=draft.visits.single()
        val s=stop("北京",visit.title).copy(sourceVisit=Json.encodeToString(visit))
        val b=book(s).copy(trip=trip.copy(guideInfo=Json.encodeToString(draft.guide)))
        mounted(b)
        val original=hasContentDescription("原攻略 · 随文图片")
        focus(original).performClick()
        waitFor(hasText("原攻略 · 随文图片") and hasAnyAncestor(isDialog()))
        waitFor(original and hasAnyAncestor(isDialog()))
        shot("import-photo")
        rule.onNodeWithContentDescription("关闭图片").performClick()
        tap("对照原攻略")
        visible("下雨改走东侧连廊。")
        text("收起原文").assertIsDisplayed()
        shot("import")
        tap("区域路线")
        waitFor(hasContentDescription("原攻略 · 区域示意") and hasAnyAncestor(isDialog()))
        text("1/1").assertIsDisplayed()
        shot("import-map")
        rule.onNodeWithContentDescription("关闭图片").performClick()
        tap("收起原文")
        text("下雨改走东侧连廊。").assertDoesNotExist()
    }
}
