package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import android.view.Choreographer
import androidx.activity.compose.setContent
import androidx.room.withTransaction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.provider.OfflinePins
import com.example.tripexecutor.ui.*
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test

/** Only the two 9.0 surfaces below. No system font changes, real trips or signed APK. */
class LargeType90DeviceTest {
    companion object {
        private const val SCALE=1.5f
        @BeforeClass @JvmStatic fun debugGuestOnly(){
            val args=InstrumentationRegistry.getArguments()
            Assume.assumeTrue(args.getString("font90")=="yes")
            val ctx=InstrumentationRegistry.getInstrumentation().targetContext
            check(ctx.packageName=="com.example.tripexecutor.debug")
            check(Build.MODEL.contains("sdk",true) || Build.HARDWARE in setOf("ranchu","goldfish"))
            check(Settings.Global.getInt(ctx.contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)==1)
            check(args.getString("fontRun").orEmpty().matches(Regex("[a-z0-9-]{1,24}")))
        }
    }

    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=inst.targetContext
    private val runName get()=checkNotNull(InstrumentationRegistry.getArguments().getString("fontRun"))
    private val dir by lazy { File(context.cacheDir,"type90-"+runName).apply{check(isDirectory || mkdirs())} }
    private val id=UUID.randomUUID().toString()
    private val at=Instant.parse("2027-01-20T03:15:00Z")
    private val rows=mutableListOf<String>()
    private lateinit var vm:MainViewModel
    private var ownPin=false
    private var ownedTrip:TripEntity?=null
    private var priorChoice:String?=null
    private var originalClock:Clock?=null

    @Before fun start(){
        vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        rule.waitUntil(20_000){vm.libraryReady && vm.cloud.ready && !vm.cloud.connected}
        rule.runOnIdle{
            check(!vm.cloud.authorized && !vm.studio.configured && vm.cloud.history.isEmpty())
            originalClock=vm.journeyClock
            vm.journeyClock=Clock.fixed(at,ZoneOffset.UTC)
        }
    }

    @After fun close(){
        if(!::vm.isInitialized)return
        try{
            rule.runOnUiThread{
                rule.activity.setContent{}
                originalClock?.let{vm.journeyClock=it}
            }
            rule.waitForIdle()
        }finally{
            // Clear only this synthetic UUID. No clearing of shared caches or app preferences.
            ownedTrip?.let{trip->
                rule.runOnUiThread{if(vm.chosen.value==id)vm.chosen.value=priorChoice}
                runBlocking{vm.db.dao().deleteTrip(trip)}
            }
            if(ownPin)runBlocking{OfflinePins.release(context,id)}
        }
    }

    private fun mount(content:@Composable ()->Unit){
        rule.runOnUiThread{
            rule.activity.setContent{
                val actual=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(actual.density,SCALE)){
                    TripExecutorTheme(darkTheme=false){
                        Box(Modifier.fillMaxSize().systemBarsPadding(),contentAlignment=Alignment.TopCenter){
                            Surface(Modifier.width(320.dp).fillMaxHeight().testTag("font90:frame")){
                                content()
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        val frame=rule.onNodeWithTag("font90:frame").assertIsDisplayed().fetchSemanticsNode()
        val width=frame.size.width/context.resources.displayMetrics.density
        check(abs(width-320f)<1f){"Expected a 320 dp frame, got "+width}
        rows+="frame\twidthDp="+width+"\tfontScale="+SCALE+"\theightPx="+frame.size.height
    }

    private fun nextFile(name:String)=File(dir,name).also{check(it.createNewFile()){"Use a fresh fontRun"}}
    private fun shot(name:String){
        rule.waitForIdle()
        val done=CountDownLatch(1)
        inst.runOnMainSync{
            val frames=Choreographer.getInstance()
            fun frame(n:Int){frames.postFrameCallback{if(n==1)done.countDown() else frame(n-1)}}
            frame(4)
        }
        check(done.await(5,TimeUnit.SECONDS))
        inst.waitForIdleSync()
        val image=checkNotNull(inst.uiAutomation.takeScreenshot())
        try{
            nextFile(name+".png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
        }finally{image.recycle()}
    }

    private fun whole(n:SemanticsNodeInteraction,label:String){
        val node=n.assertIsDisplayed().fetchSemanticsNode()
        val shown=node.boundsInRoot
        val frame=rule.onNodeWithTag("font90:frame").fetchSemanticsNode().boundsInRoot
        check(node.size.width>0 && node.size.height>0 &&
            shown.width>=node.size.width-2f && shown.height>=node.size.height-2f &&
            shown.left>=frame.left-2f && shown.right<=frame.right+2f &&
            shown.top>=frame.top-2f && shown.bottom<=frame.bottom+2f){
            label+" is clipped "+shown+" / "+node.size
        }
    }

    /** Raw Text layout is checked as well as semantics. Merged labels may
     * still contain the full message when the visual line was ellipsized. */
    private fun read(fragment:String,vararg also:String){
        val matcher=hasText(fragment,substring=true) and hasAnyAncestor(hasTestTag("font90:frame"))
        val n=rule.onAllNodes(matcher,useUnmergedTree=true).onFirst()
        n.performScrollTo().assertIsDisplayed()
        val results=mutableListOf<TextLayoutResult>()
        n.performSemanticsAction(SemanticsActions.GetTextLayoutResult){get->check(get(results))}
        val layout=results.single()
        val text=layout.layoutInput.text.text
        check(fragment in text && also.all{it in text}){"Incomplete message "+fragment}
        check(abs(layout.layoutInput.density.fontScale-SCALE)<.001f){"Unexpected local font size"}
        // In a wrap-content button Compose may report the allocation of the
        // parent paragraph as overflow (even Int.MAX_VALUE in a scroller).
        // Check actual glyph bounds in the measured Text on every line.
        val width=layout.size.width
        val within=text.indices.filterNot{text[it].isWhitespace()}.all{offset->
            val box=layout.getBoundingBox(offset)
            box.left>=-1f && box.right<=width+1f && box.top>=-1f && box.bottom<=layout.size.height+1f
        }
        val allocationOnly=layout.didOverflowWidth && layout.multiParagraph.width==layout.layoutInput.constraints.maxWidth.toFloat() &&
            (0 until layout.lineCount).all{layout.getLineLeft(it)>=-1f && layout.getLineRight(it)<=width+1f}
        check(layout.lineCount>0 && within && !layout.didOverflowHeight && (!layout.hasVisualOverflow || allocationOnly) &&
            (0 until layout.lineCount).none{layout.isLineEllipsized(it)} &&
            layout.getLineEnd(layout.lineCount-1)==text.length){
                shot("overflow-"+rows.size)
                "Text overflow "+fragment+" size="+layout.size+" lines="+layout.lineCount+
                    " natural="+layout.multiParagraph.width+"x"+layout.multiParagraph.height+
                    " width="+layout.didOverflowWidth+" height="+layout.didOverflowHeight+
                    " end="+layout.getLineEnd(layout.lineCount-1)+"/"+text.length+
                    " visibleGlyphs="+within+" max="+layout.layoutInput.constraints.maxWidth
            }
        whole(n,fragment)
        rows+="text\t"+fragment+"\tfontScale="+layout.layoutInput.density.fontScale+
            "\tlines="+layout.lineCount+"\tpx="+layout.size.width+"x"+layout.size.height+"\tglyphs="+within+
            "\tallocationOnly="+allocationOnly
    }

    private fun control(label:String,enabled:Boolean?=null):SemanticsNodeInteraction{
        val n=rule.onNode(hasText(label) and hasClickAction())
        n.performScrollTo().assertIsDisplayed().assertHasClickAction()
        if(enabled==true)n.assertIsEnabled()
        if(enabled==false)n.assertIsNotEnabled()
        n.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        whole(n,label)
        read(label)
        return n
    }

    private fun finish(name:String){
        rule.runOnIdle{
            check(!vm.cloud.connected && !vm.cloud.authorized && vm.cloud.history.isEmpty())
        }
        rows+="offline\tconnected=false\tcloudHistory=0"
        nextFile(name+".tsv").writeText(rows.joinToString("\n",postfix="\n"))
    }

    /** Three rows from the TravelOffline90Test pattern. The street is fresh,
     * the train transfer has expired. No map, image, account or job is loaded. */
    private fun trip():Book{
        val trip=TripEntity(id,"顺德两日 · 字号演练",TripStatus.IN_PROGRESS,
            startDate="2027-01-19",endDate="2027-01-20",defaultTimezoneId="Asia/Shanghai",
            createdAt="",updatedAt="")
        val d=DayEntity("d2-"+id,id,2,"2027-01-20",primaryCity="佛山市",sortOrder=2)
        val first=d.copy(id="d1-"+id,dayIndex=1,date="2027-01-19",sortOrder=1)
        val site=ItemEntity("s-"+id,id,d.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,"佛山市顺德区清晖园博物馆",
            startLocalTime="09:00",durationMinutes=90,status=ItemStatus.ACTIVE,sortOrder=1,
            travelEvidence=StationSources(emptyList(),cloudVisit="a".repeat(64)).stored(),createdAt="",updatedAt="")
        val walk=ConnectionClock("步行","a".repeat(64),null,480,at.minusSeconds(60).toEpochMilli(),
            at.plusSeconds(120).toEpochMilli(),445,streetOnly=true)
        val bag=site.copy(id="b-"+id,title="大良华盖路商业步行街行李寄存服务点",type=ItemType.ACTIVITY,
            status=ItemStatus.PLANNED,startLocalTime="15:30",durationMinutes=25,sortOrder=2,
            sourceType="ALONG",approach=8,travelEvidence=StationSources(emptyList(),
                cloudVisit="b".repeat(64),incomingReceipt="e".repeat(64),connectionClock=walk).stored())
        val expired=ConnectionClock("公交","b".repeat(64),Instant.parse("2027-01-20T07:55:00Z").epochSecond,
            3300,at.minusSeconds(720).toEpochMilli(),at.minusSeconds(120).toEpochMilli(),30000,1200)
        val rail=site.copy(id="z-"+id,title="广州南站",type=ItemType.BUFFER,sortOrder=3,status=ItemStatus.PLANNED,
            startLocalTime="18:30",durationMinutes=0,subtype="rail",address="广州市番禺区石壁街道南站北路",
            purchased=true,fixedLevel=FixedLevel.HARD,gate=45,extraMinutes=35,approach=55,sourceType="ALONG",
            travelEvidence=StationSources(emptyList(),cloudVisit="c".repeat(64),incomingReceipt="d".repeat(64),
                connectionClock=expired).stored())
        return Book(trip,listOf(first,d),listOf(site,bag,rail))
    }

    @Test fun streetSideTicketAndPausedDayAt150(){
        // saveOffline rejects stale snapshots. Mount the very same Room
        // book as the screen, including the current local collection.
        val seed=trip()
        val b=runBlocking{
            vm.db.withTransaction{
                val dao=vm.db.dao()
                check(dao.getTrip(id)==null)
                dao.upsertTrip(seed.trip)
                dao.upsertDays(seed.days)
                dao.upsertItems(seed.items)
            }
            ownedTrip=seed.trip
            vm.store.read(id)
        }
        rule.runOnIdle{priorChoice=vm.chosen.value;vm.chosen.value=id}
        rule.waitUntil(12_000){vm.book.value==b}
        val d=b.days.last()
        val view=b.offlineDay(d,at)
        check(view.next?.id==b.items[1].id && view.last?.purchased==true &&
            view.legs[b.items[1].id]?.streetOnly==true && view.historical==1 && view.ticketClock?.latest==null)
        val days=b.days.map{it.id}
        check(OfflinePins.saved(context,id,days).isEmpty() && !OfflinePins.picturesPaused(context,id))
        ownPin=true
        rule.runOnIdle{OfflinePins.pausePictures(context,id,true)}
        mount{OfflineTravel(vm,b)}
        val list=rule.onNodeWithTag("offline:days")
        list.assertIsDisplayed()
        read("大良华盖路商业步行街行李寄存服务点")
        read("445 米","步行约 8 分钟","仅到临街侧，进出另计")
        shot("01-street")
        read("末次交通","18:30","已购")
        read("最晚动身待重核","原计划 15:55 动身","公交约 55 分钟","历史路线","进站预留 45 分钟","另留 35 分钟")
        shot("02-ticket")
        read("段历史路线已过期，未用于倒计时")
        read("本趟公开图片下载已暂停","已存图片、文字与票务保留")
        rule.onNodeWithText("当天已保存").assertDoesNotExist()
        list.performScrollToNode(hasText("继续保存当天"))
        control("继续保存当天",true)
        shot("03-paused")
        // Larger text stacks the two controls, without a horizontal gesture.
        val firstButton=rule.onNode(hasText("继续保存当天") and hasClickAction()).fetchSemanticsNode()
        val secondButton=rule.onNode(hasText("继续保存整趟") and hasClickAction()).fetchSemanticsNode()
        check(abs(firstButton.positionInRoot.x-secondButton.positionInRoot.x)<2 &&
            firstButton.positionInRoot.y+firstButton.size.height<=secondButton.positionInRoot.y+1)
        control("继续保存整趟",true)
        shot("04-entire-trip")
        check(OfflinePins.picturesPaused(context,id) && OfflinePins.saved(context,id,days).isEmpty())
        control("继续保存当天",true).performTouchInput{click(center)}
        rule.waitUntil(15_000){
            !OfflinePins.picturesPaused(context,id) && OfflinePins.saved(context,id,days).keys==setOf(d.id)
        }
        rule.waitUntil(12_000){rule.onAllNodesWithText("检查当天").fetchSemanticsNodes().isNotEmpty()}
        list.performScrollToNode(hasText("检查当天"))
        control("检查当天",true)
        read("已保存 1 / 2 天")
        shot("05-resumed")
        list.performScrollToNode(hasText("只保留允许离线使用的公开图片",substring=true))
        read("只保留允许离线使用的公开图片","图片可在设置中清理")
        shot("06-bottom")
        list.performScrollToIndex(0)
        read("末次交通","18:30","已购")
        read("最晚动身待重核","历史路线")
        check(OfflinePins.saved(context,id,days).keys==setOf(d.id))
        rows+="pin\tday=2\tcount=1\tpaused=false"
        finish("offline")
    }

    @Test fun missingPhotosCapAndPausedBillingAt150(){
        val place="华盖山栈道"
        val street="金榜上街"
        val hotel="佛山顺德香云纱园林酒店（清晖园店）"
        val reason="暂无可核实且可使用的实景"
        val branch="缺少同一地点或分店的图片凭据"
        val job=CloudJob(id,"local-"+id,"字号演练",at.toEpochMilli(),search=true,routes=true,
            remote="pln_"+"5".repeat(32),approved=true,allowArt=true,version=1,hasResult=true,
            status="completed",resultVersion=1,resultStatus="completed",albumState="done",
            albumSerial=1,albumSaved=1,brief=CloudBrief("顺德",listOf("佛山"),3,3,0,0,"顺德",2,"c".repeat(64)))
        val pending=AlbumContent(unknown=true,dispatched=3,cap=3,unconfirmed=1,cacheEligible=true,
            missing=listOf(MissingSight(place,setOf("s1")),MissingSight(street,setOf("s2"))),
            missingPhotos=listOf(MissingPhotoReason(place,reason,true),MissingPhotoReason(street,reason,true),
                MissingPhotoReason(hotel,branch,false)))
        check(job.canFillSights && pending.remaining==0)
        val paused=mutableStateOf(false)
        mount{
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)){
                if(paused.value){
                    AlbumStatus(vm,job.copy(albumState="paused",albumSerial=2,albumSaved=2),
                        pending.copy(unknown=false,dispatched=2,cap=4,estimate=2))
                }else AlbumStatus(vm,job,pending)
            }
        }
        read("绘图结果未确认，已停止自动重试")
        read("已发出 3 / 3 张","待确认 1 张")
        read("已达到本次新绘上限，不会继续发起绘图")
        rule.onNodeWithText("补齐缺图景点").assertDoesNotExist()
        rule.onNodeWithText("开始补图").assertDoesNotExist()
        control("查看缺图原因",true).performTouchInput{click(center)}
        read("景点 · 2 处")
        read(place,reason)
        read(street,reason)
        read("其他地点 · 仅查实景")
        read(hotel,branch)
        shot("07-missing-reasons")
        read("只从服务器已有的授权图片中补齐","不发起绘图或外部搜索")
        control("只补缓存实景",false)
        shot("08-cache-only")
        control("收起缺图说明",true).performTouchInput{click(center)}
        rule.onNodeWithText("只补缓存实景").assertDoesNotExist()
        control("查看缺图原因",true)
        // Change only this local frame. Never enqueue or confirm any album action.
        rule.runOnIdle{paused.value=true}
        read("已暂停补图")
        read("最多再绘 2 张","已发出 2 / 4 张","待确认 1 张")
        control("继续补图")
        control("停止补图")
        read("已经发出的绘图请求仍可能计费")
        rule.onNodeWithText("补齐缺图景点").assertDoesNotExist()
        shot("09-paused-billing")
        rows+="album\tcacheOnlyDisabled=true\tcap=3\tdispatched=3\tunconfirmed=1"
        finish("album")
    }
}
