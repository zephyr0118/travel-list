package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.Build
import android.view.Choreographer
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.provider.CityAtlas
import com.example.tripexecutor.ui.*
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Opt-in UI evidence on a disposable, offline emulator. The app's real
 * sheets, route renderer, saved encrypted comparisons and the app chooser
 * run here. No external map is launched and no plan is submitted. */
class SegmentCoverage80Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val ctx get()=instrumentation.targetContext
    private val layers get()=ctx.getSharedPreferences("layers04",0)
    private var previous:Map<String,Boolean?>?=null
    private lateinit var vm:MainViewModel
    private val fixture=SegmentFixture80()
    private val day=DayEntity("one","coverage",1,date="2027-05-01",primaryCity="北京",sortOrder=1)
    private val trip=TripEntity(day.tripId,"北京演练",TripStatus.UPCOMING,defaultTimezoneId="Asia/Shanghai",
        createdAt="",updatedAt="")
    private fun stop(index:Int,title:String,lat:Double?,lon:Double?)=
        ItemEntity("test-"+index,trip.id,day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,title,
            startLocalTime=if(index==1)"09:30" else "11:00",durationMinutes=30,city=day.primaryCity,
            latitude=lat,longitude=lon,datum=if(lat!=null)"WGS84" else null,
            sortOrder=index,createdAt="",updatedAt="")
    private val north=stop(1,"景山公园南门",39.9234,116.3908)
    private val south=stop(2,"故宫博物院午门",39.9127,116.3909)
    private fun dayBook(vararg items:ItemEntity)=Book(trip,listOf(day),items.toList())

    @Before fun prepare(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("legs80Screens")=="yes")
        check(ctx.packageName.endsWith(".debug") &&
            (Build.MODEL.contains("sdk",true) || Build.HARDWARE in setOf("ranchu","goldfish")))
        previous=listOf("tiles","research","routes61").associateWith{key->
            if(layers.contains(key))layers.getBoolean(key,false) else null
        }
        check(layers.edit().putBoolean("tiles",false).putBoolean("research",false)
            .putBoolean("routes61",false).commit())
        vm=rule.runOnIdle{ViewModelProvider(rule.activity)["legs80",MainViewModel::class.java]}
        check(vm.keys.get("ALONG").let{it.isNullOrBlank() || it=="offline-travel-receipt-test"})
        runBlocking{
            vm.cloud.awaitLocalHistory()
            CityAtlas.index(ctx)
        }
    }

    @After fun restore(){
        val old=previous ?: return
        try {
            rule.runOnUiThread{rule.activity.setContent{}}
        } finally {
            val edit=layers.edit()
            old.forEach{(name,value)->if(value==null)edit.remove(name) else edit.putBoolean(name,value)}
            check(edit.commit())
        }
    }

    private fun shot(name:String){
        require(name.matches(Regex("[a-z0-9-]+")))
        rule.waitForIdle()
        // Wait for the dialog's platform surface, which is outside the
        // Compose test clock. Check the intended node before each capture.
        // A completed semantics scroll can still be one compositor frame
        // ahead of the emulator surface. Wait on real frame boundaries.
        val rendered=CountDownLatch(1)
        instrumentation.runOnMainSync{
            val clock=Choreographer.getInstance()
            fun frame(remaining:Int){
                clock.postFrameCallback{if(remaining==1)rendered.countDown() else frame(remaining-1)}
            }
            frame(5)
        }
        check(rendered.await(4,TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        val image=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try{
            val root=File(ctx.cacheDir,"legs80").apply{mkdirs()}
            File(root,name+".png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
            android.util.Log.i("Legs80Evidence",name)
        }finally{image.recycle()}
    }
    private fun exists(match:SemanticsMatcher)=rule.onAllNodes(match).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(match:SemanticsMatcher){
        rule.waitUntil(20_000){exists(match)}
    }
    private fun text(value:String,partial:Boolean=false)=rule.onNodeWithText(value,substring=partial)
    private fun tag(value:String)=rule.onNodeWithTag(value)
    private fun visible(value:String){
        waitFor(hasText(value,substring=true))
        rule.onAllNodesWithText(value,substring=true).onFirst().performScrollTo().assertIsDisplayed()
    }
    private fun clickText(value:String){
        // A route's nearby gate controls arrive with asynchronous offline
        // map resolution, after the details sheet is already interactive.
        waitFor(hasText(value))
        text(value).performScrollTo().assertIsDisplayed().performClick()
    }
    private fun mounted(book:Book,scope:String="coverage",legs:Boolean=false,ride:Boolean=false,focus:String?=null){
        rule.runOnUiThread{
            vm.focus=focus
            vm.dayId=book.days.first().id
            vm.selectedNav=null
            rule.activity.setContent{
                TripExecutorTheme(darkTheme=false){
                    Surface(Modifier.fillMaxSize().systemBarsPadding()){
                        var sheet by remember{mutableStateOf(false)}
                        var taxi by remember{mutableStateOf(ride)}
                        Column(Modifier.fillMaxSize()){
                            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().testTag("legs80-map")){
                                World(vm,book,book.items,maxHeight.value.toInt(),scope){vm.focus=it.id}
                            }
                            if(legs)LegRow(vm,book,book.days.first(),book.route.first(),book.route.last(),false){
                                sheet=true
                            }
                        }
                        if(sheet)LegPanel(vm,book,book.route.first(),book.route.last()){sheet=false}
                        if(taxi)RidePanel(vm,book,book.route.last()){taxi=false}
                        NavigationOptions(vm)
                    }
                }
            }
        }
        rule.waitForIdle()
    }
    private fun openLeg(b:Book){
        tag("leg:"+b.route.last().id).assertIsDisplayed().performClick()
        waitFor(hasText("交通信息"))
    }
    private fun tapMode(name:String){
        tag("leg-mode-"+name).performScrollTo().assertIsDisplayed().performClick()
    }
    private fun ready(){
        waitFor(hasTestTag("leg-refresh") and isEnabled())
    }
    private fun header(){
        tag("leg-refresh").performScrollTo().assertIsDisplayed()
    }

    /** Exact measured lengths on a synthetic northbound corridor. Absence
     * of a path for the foot transfer must leave a break on the route map. */
    private fun transfer():JsonObject {
        fun path(a:Double,b:Double)=Json.parseToJsonElement("[["+a+",116.39],["+b+",116.39]]")
        return JsonObject(fixture.route("transit")+buildJsonObject{
            put("transfers",1);put("walkingDistanceM",220)
            put("durationMinutes",12);put("durationSeconds",720)
            put("arrivalAt","2027-05-01T10:12+08:00")
            put("segments",buildJsonArray{
                add(buildJsonObject{
                    put("mode","walk");put("distanceM",100);put("durationSeconds",90)
                    put("geometry",path(39.9,39.9009))
                })
                add(buildJsonObject{
                    put("mode","metro");put("line","地铁示例线");put("boarding","公园站")
                    put("alighting","中街站");put("direction","北街");put("stops",1)
                    put("entrance","A口");put("exit","D口")
                    put("firstAtStop","05:45");put("lastAtStop","22:30")
                    put("distanceM",450);put("durationSeconds",220)
                    put("geometry",path(39.9009,39.9049))
                })
                add(buildJsonObject{put("mode","walk");put("distanceM",60);put("durationSeconds",90)})
                add(buildJsonObject{
                    put("mode","bus");put("line","示例12路");put("boarding","中街东口")
                    put("alighting","北门站");put("direction","北门广场");put("stops",1)
                    put("distanceM",450);put("durationSeconds",230)
                    put("geometry",path(39.9055,39.9095))
                })
                add(buildJsonObject{
                    put("mode","walk");put("distanceM",60);put("durationSeconds",90)
                    put("geometry",path(39.9095,39.91))
                })
            })
        })
    }

    private val streetPoint=buildJsonObject {
        put("id","w334");put("name","演练步行街")
        put("kind","street");put("role","STREET");put("precision","street")
        put("lat",39.912);put("lon",116.39);put("crs","WGS84");put("confidence","high")
        put("city","北京");put("district","演练区")
        put("source","© OpenStreetMap contributors · ODbL 1.0")
        put("url","https://www.openstreetmap.org/way/334")
    }
    private val streetArrival=JsonObject(streetPoint+buildJsonObject{
        put("id","n102");put("parentId","w334");put("name","演练步行街 · 步行路段")
        put("kind","street_point");put("role","STREET_POINT");put("precision","street_node")
        put("lat",39.91);put("url","https://www.openstreetmap.org/node/102")
    })
    private fun streetWalk(old:Boolean)=JsonObject(fixture.route("walk",old=old)+("destination" to streetArrival))
    private fun streetPacket():JsonObject{
        val packet=fixture.packet()
        val original=packet.getValue("plan").jsonObject
        val day=original.cloudList("days").single().jsonObject
        val stops=day.cloudList("items")
        val visit=JsonObject(stops.last().jsonObject+buildJsonObject{
            put("type","FOOD");put("title","演练步行街");put("point",streetPoint)
            put("entryPoint",JsonObject(streetArrival+("pedestrianOnly" to JsonPrimitive(true))))
            put("entryName","演练步行街 · 步行路段");put("entryReference",true)
            put("route",streetWalk(true))
        })
        val newDay=JsonObject(day+("items" to JsonArray(listOf(stops.first(),visit))))
        val plan=JsonObject(original+("days" to JsonArray(listOf(newDay))))
        return JsonObject(packet+("plan" to plan)+("digest" to JsonPrimitive(plan.planDigest())))
    }

    @Test fun receiptModesAndSingleSegmentRefresh()=exerciseReceipt(street=false)

    @Test fun walkingOnlyStreetRejectsNonPedestrianComparisons()=exerciseReceipt(street=true)

    private fun exerciseReceipt(street:Boolean){
        check(!vm.cloud.privateMode)
        val dir=Files.createTempDirectory(ctx.cacheDir.toPath(),"legs80-").toFile()
        val vault=CloudVault.at(dir,KeyGenerator.getInstance("AES").apply{init(256)}.generateKey())
        val who=vault.ensureIdentity()
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"本地演练",fixture.now*1000L,
            version=1,status="completed",remote="pln_"+"5".repeat(32),hasResult=true,
            search=true,routes=true,approved=true)
        val wire=if(street)streetPacket() else fixture.packet()
        val result=seed.decodeResult(wire)
        val job=seed.copy(resultStatus="completed",resultVersion=1,brief=result.brief)
        val preview=requireNotNull(result.draft).cloudMap("ALONG")
        val requests=CopyOnWriteArrayList<Pair<String,Boolean>>()
        val release=CompletableDeferred<Unit>()
        val service=CloudSync(vault,CloudTransport{request,_->
            check(request.method=="POST" && request.path==job.remotePath()+"/segment")
            val fields=Json.parseToJsonElement(requireNotNull(request.body).decodeToString()).jsonObject
            check(fields.keys==setOf("version","digest","legId","mode","refresh","departureAt"))
            check(fields.cloudString("legId")==fixture.legId && fields.cloudString("departureAt")==fixture.start)
            val mode=requireNotNull(fields.cloudString("mode"))
            val refresh=requireNotNull(fields.cloudBool("refresh"))
            requests.add(mode to refresh)
            if(requests.size==1)release.await()
            val answer=when(mode){
                "walk"->if(street)streetWalk(false) else fixture.route(mode,refresh=refresh)
                "transit"->transfer()
                else->fixture.route(mode,refresh=refresh)
            }
            buildJsonObject{
                put("id",job.remote);put("version",1);put("digest",result.brief.digest)
                put("route",answer);put("routeDigest",answer.planDigest())
            }
        })
        val field=CloudPlan::class.java.getDeclaredField("service").apply{isAccessible=true}
        val original=field.get(vm.cloud)
        try{
            vault.persistIdentity(CloudIdentity(who.client,"usr_"+"8".repeat(32),"9".repeat(64)))
            vault.stageResult(job,wire)
            rule.runOnUiThread{
                field.set(vm.cloud,service)
                vm.cloud.authorizedForSubmission()
                vm.cloud.selected=job.key
                vm.cloud.publish(job.key,job)
                vm.cloud.resources.accept(job,result)
            }
            rule.waitUntil(15_000){
                vm.cloud.resources.segment(preview,preview.route.first(),preview.route.last())!=null
            }
            mounted(preview,"draft-legs",legs=true)
            waitFor(hasText("已过期",substring=true))
            waitFor(hasTestTag("map-credit"))
            shot("map-route")
            openLeg(preview)
            ready()
            header()
            text("偏好").assertDoesNotExist()
            text("已过期，仅供参考",true).assertIsDisplayed()
            check(requests.isEmpty())
            if(street){
                text("演练步行街 · 步行路段").assertIsDisplayed()
                tag("leg-refresh").performClick()
                rule.waitUntil(10_000){requests.size==1}
                release.complete(Unit)
                ready()
                visible("只算到街道步行点")
                tag("leg:proof").assertIsDisplayed()
                shot("street-point")
                for(mode in listOf("骑行","公交","驾车","打车")){
                    tapMode(mode)
                    tag("leg-mode-"+mode).assertIsSelected()
                    tag("leg-refresh").assertDoesNotExist()
                    visible("街道步行点仅用于步行")
                    tag("leg-end-access").performScrollTo().assertIsDisplayed()
                    text("选出入口").assertIsDisplayed()
                }
                shot("street-car")
                tag("leg-end-access").performClick()
                waitFor(hasText("选择附近终点"))
                text("取消").performClick()
                tapMode("步行")
                ready()
                header()
                text("演练步行街 · 步行路段").assertIsDisplayed()
                check(vm.routeChoice==null && requests.toList()==listOf("walk" to true))
                check(vault.readResult(job)==wire && preview.route.last().latitude==39.912)
                return
            }
            shot("preview")
            tag("leg-refresh").performClick()
            rule.waitUntil(10_000){requests.size==1}
            tag("leg-refresh").assertIsNotEnabled()
            tag("leg-mode-公交").assertIsNotEnabled()
            visible("正在查询这段步行交通")
            shot("loading")
            release.complete(Unit)
            ready()
            tag("leg:proof").performScrollTo().assertIsDisplayed()
            shot("walk")
            tapMode("骑行")
            ready()
            tag("leg-mode-骑行").performScrollTo().assertIsSelected().assertTextContains("1.1公里",substring=true)
            shot("bike")
            tapMode("打车")
            ready()
            visible("按驾车路网估算车上时间")
            shot("taxi-estimated")
            tapMode("驾车")
            ready()
            tag("leg-mode-驾车").performScrollTo().assertIsSelected().assertTextContains("不含停车",substring=true)
            shot("car")
            tapMode("打车")
            ready()
            header()
            tag("leg-refresh").performClick()
            ready()
            visible("约 19.2 元")
            shot("taxi")
            tapMode("驾车")
            ready()
            tag("leg-mode-驾车").assertIsSelected().assertTextContains("6分钟",substring=true)
            check(requests.none{it.first=="drive"})
            tapMode("公交")
            ready()
            tag("leg-mode-公交").performScrollTo().assertIsSelected().assertIsDisplayed()
                .assertTextContains("示例12路",substring=true).assertTextContains("3元",substring=true)
            shot("bus")
            tag("leg:step-1").performScrollTo().assertIsDisplayed()
            visible("首班 05:45")
            shot("subway")
            tag("leg:step-4").performScrollTo().assertIsDisplayed()
            visible("总耗时含接驳步行")
            text("上车 中街东口",true).assertIsDisplayed()
            shot("connections")
            tag("route-card").performScrollTo().assertIsDisplayed().performClick()
            waitFor(hasTestTag("route-full"))
            tag("route-full").assertIsDisplayed()
            text("仅画已取得的分段",true).assertIsDisplayed()
            shot("map-full")
            rule.onNodeWithContentDescription("关闭路线").performClick()
            tapMode("公交")
            ready()
            tag("leg-mode-公交").assertIsSelected()
            tapMode("步行")
            ready()
            check(requests.toList()==listOf("walk" to true,"bike" to false,"taxi" to false,
                "taxi" to true,"transit" to false))
            text("步行导航").assertIsDisplayed().performClick()
            waitFor(hasText("查看步行路线"))
            text("复制目的地").assertIsDisplayed()
            check(vm.routeChoice?.exact==true)
            shot("nav")
            if(exists(hasText("本机没有可用地图",substring=true)))shot("nav-empty")
            text("取消").performClick()
            check(vault.readResult(job)==wire)
        }finally{
            release.complete(Unit)
            rule.runOnIdle{
                vm.cloud.publish(job.key,null)
                vm.cloud.selected=null
                vm.selectedNav=null
                field.set(vm.cloud,original)
            }
            vault.discard(job)
            dir.listFiles().orEmpty().filter{it.isFile}.forEach{it.delete()}
            dir.delete()
        }
    }

    @Test fun localTimingAndPreferenceValidation(){
        val b=dayBook(north,south.copy(approach=14,sourceType="手动｜抵达步行"))
        mounted(b,legs=true)
        openLeg(b)
        val details=hasText("看明细") or hasText("看路线")
        rule.onNode(details).assertIsDisplayed().performClick()
        tag("leg-timing").performScrollTo().assertIsDisplayed()
        shot("timing")
        tag("delay-60").performScrollTo().performClick().assertIsSelected()
        tag("leg-timing").performScrollTo().assertIsDisplayed()
        shot("delay")
        tag("delay-0").performScrollTo().performClick().assertIsSelected()
        clickText("偏好")
        rule.onNodeWithContentDescription("预计路程（分钟）").performScrollTo().assertIsDisplayed()
        shot("pref")
        rule.onNode(hasSetTextAction()).performTextReplacement("11000")
        text("预览调整").performClick()
        visible("请输入有效分钟数")
        shot("minutes-invalid")
        check(b.route.last().approach==14 && vm.review==null)
    }

    @Test fun localEntranceAndNoResults(){
        val b=dayBook(north,south)
        mounted(b,legs=true)
        openLeg(b)
        rule.onNode(hasText("看明细") or hasText("看路线")).performClick()
        clickText("更换起点")
        waitFor(hasText("选择附近起点"))
        rule.waitUntil(25_000){!exists(hasText("正在读取离线地图",substring=true))}
        text("选择附近起点").assertIsDisplayed()
        shot("entrance")
        rule.onNode(hasSetTextAction()).performTextReplacement("无此演练地名99887")
        visible("没有匹配的附近地点")
        shot("entrance-empty")
        text("取消").performClick()
        clickText("更换终点")
        text("选择附近终点").assertIsDisplayed()
        rule.waitUntil(25_000){!exists(hasText("正在读取离线地图",substring=true))}
        shot("arrival")
        text("取消").performClick()
    }

    @Test fun skippedAndUnavailableEndpoints(){
        val skipped=stop(2,"临时休息",39.918,116.39).copy(status=ItemStatus.SKIPPED)
        val missing=stop(3,"未知集合点甲乙丙",null,null)
        val b=dayBook(north,skipped,missing)
        mounted(b,legs=true)
        openLeg(b)
        visible("中途有站已跳过")
        shot("skipped")
        rule.onNode(hasText("看明细") or hasText("看路线")).performClick()
        visible("请先确认两端的位置")
        shot("missing")
        rule.onNode(hasText("按名称找终点") or hasText("找终点")).assertIsDisplayed().performClick()
        waitFor(hasText("地点或入口尚未唯一确定",substring=true))
        text("地点或入口尚未唯一确定",true).assertIsDisplayed()
        check(vm.routeChoice?.exact==false)
        shot("nav-search")
        if(exists(hasText("本机没有可用地图",substring=true)))shot("nav-empty")
        text("取消").performClick()
    }

    @Test fun rideChooserAndLocalDisclosure(){
        val b=dayBook(north,south)
        mounted(b,ride=true)
        text("打车去这里").assertIsDisplayed()
        shot("ride")
        clickText("从上一站出发")
        waitFor(hasText("交通信息"))
        tag("leg-mode-打车").performScrollTo().assertIsSelected()
        shot("ride-start")
        val query=hasText("查询驾车路网") or hasText("查驾车")
        waitFor(query)
        rule.onNode(query).assertIsDisplayed().performClick()
        text("同意并查询").assertIsDisplayed()
        visible("查询会将两端地标坐标发送至")
        shot("consent")
        // Leave the consent action untouched. This scene must not reach OSRM.
        check(vm.routeChoice==null)
    }

    @Test fun cameraStationsAndOverlappingStops(){
        mounted(dayBook(north,south))
        val station=hasContentDescription("第1站",substring=true)
        waitFor(station)
        rule.onNode(station).assertIsDisplayed().performClick()
        rule.waitUntil(5_000){vm.focus==north.id}
        shot("point")
        tag("legs80-map").performTouchInput{doubleClick(Offset(center.x*.57f,center.y*.88f))}
        rule.waitForIdle()
        tag("legs80-map").performTouchInput{
            swipe(Offset(center.x*.7f,center.y*.86f),Offset(center.x*1.18f,center.y*.95f),350)
        }
        shot("camera")
        rule.onNodeWithContentDescription("回中").performClick()
        rule.onNodeWithContentDescription("全图").performClick()
        shot("bounds")
        val same=south.copy(title="景山公园集合点",latitude=north.latitude,longitude=north.longitude)
        mounted(dayBook(north,same),"two-meetings")
        val grouped=hasContentDescription("个地点，选择地点",substring=true)
        waitFor(grouped)
        rule.onNode(grouped).assertIsDisplayed().performClick()
        text("选择地点").assertIsDisplayed()
        shot("cluster")
        text("返回").performClick()
    }

    @Test fun denseOverviewPicksTheActualDate(){
        val days=(1..12).map{idx->day.copy(id="d"+idx,dayIndex=idx,sortOrder=idx,
            date=java.time.LocalDate.of(2027,5,idx).toString())}
        val points=days.map{d->north.copy(id="p"+d.id,dayId=d.id)}
        mounted(Book(trip,days,points),"all")
        val badge=hasText("另 ",substring=true) and hasClickAction()
        waitFor(badge)
        rule.onAllNodes(badge).onFirst().performClick()
        tag("overview-date-choices").assertIsDisplayed()
        shot("days")
        val peer=hasAnyAncestor(hasTestTag("overview-date-choices")) and hasClickAction()
        rule.onAllNodes(peer).onFirst().performClick()
        rule.waitUntil(5_000){vm.focus!=null}
        check(points.any{it.id==vm.focus})
    }

    @Test fun protectedInsertKeepsTheImmutableStops(){
        val fixed=dayBook(north.copy(fixedLevel=FixedLevel.HARD),south.copy(fixedLevel=FixedLevel.HARD))
        mounted(fixed)
        waitFor(hasContentDescription("第1站",substring=true))
        tag("legs80-map").performTouchInput{longClick(Offset(center.x*.67f,center.y*.9f))}
        waitFor(hasText("插入行程"))
        rule.onNodeWithContentDescription("落点").assertIsDisplayed()
        shot("pin")
        tag("legs80-map").performTouchInput{click(Offset(center.x*.84f,center.y*.86f))}
        text("插入行程").performClick()
        text("把落点加入行程").assertIsDisplayed()
        rule.onNode(hasSetTextAction()).performTextReplacement("集合点")
        shot("insert")
        clickText("在「"+south.title+"」之前")
        text("预览").assertIsNotEnabled()
        text("不能插在两项受保护的安排之间",true).assertIsDisplayed()
        shot("protected")
        text("继续纠偏").performClick()
        text("取消").performClick()
        check(vm.review==null)
    }

    @Test fun layerCreditAndRegionSearch(){
        mounted(dayBook(north,south))
        waitFor(hasTestTag("map-credit"))
        tag("map-credit").assertIsDisplayed().performClick()
        text("地图与资料").assertIsDisplayed()
        shot("layers")
        visible("地图署名与许可")
        shot("credit")
        clickText("选择地图区域")
        waitFor(hasContentDescription("搜索城市、省份或区县"))
        rule.onNode(hasSetTextAction()).performTextReplacement("北京")
        rule.waitUntil(8_000){exists(hasText("北京",substring=true) and hasClickAction())}
        shot("area")
        rule.onNode(hasSetTextAction()).performTextReplacement("没有此行政区99887")
        text("未找到该区域",true).assertIsDisplayed()
        shot("area-empty")
        text("关闭").performClick()
        check(!layers.getBoolean("tiles",false) && !layers.getBoolean("research",false))
    }

    @Test fun offlineContextAndApproximatePark(){
        val buffer=north.copy(type=ItemType.BUFFER,title="预留休息时间",city="伦敦",
            latitude=null,longitude=null,datum=null)
        val abroad=day.copy(primaryCity="伦敦")
        mounted(Book(trip,listOf(abroad),listOf(buffer)),"draft-abroad")
        waitFor(hasText("城市范围",substring=true))
        waitFor(hasTestTag("physical-map"))
        shot("offline")
        val park=buffer.copy(type=ItemType.SIGHTSEEING,title="龙潭公园",city="柳州")
        mounted(Book(trip,listOf(day.copy(primaryCity="柳州")),listOf(park)),"draft-park")
        waitFor(hasText("1 个片区",substring=true))
        waitFor(hasTestTag("regional-atlas"))
        shot("area-park")
    }

    @Test fun savedCoordinatesNeverShiftAcrossMapSystems(){
        val pin=north.copy(datum="GCJ-02",sourceType="手动落点")
        mounted(dayBook(pin),"poi/crs",focus=pin.id)
        waitFor(hasText("仅高德坐标",substring=true))
        text("仅高德坐标",true).performClick()
        text("已保存高德坐标").assertIsDisplayed()
        shot("crs")
        text("知道了").performClick()
    }

    @Test fun nearbyLandmarkDetailsStayLocal(){
        mounted(dayBook(north),"local-landmarks")
        waitFor(hasContentDescription("第1站",substring=true))
        rule.onNode(hasText("周边") or hasContentDescription("周边")).performClick()
        val nearby=hasClickAction() and SemanticsMatcher("本机周边标记"){node->
            val data=node.config
            if(!data.contains(SemanticsProperties.Text))false else{
                val label=data[SemanticsProperties.Text].singleOrNull()?.text.orEmpty()
                label.length>=2 && label !in setOf("周边","查看在线街道","缩小看区域","选择地图区域") &&
                    '©' !in label && !label.contains("已定位")
            }
        }
        waitFor(nearby)
        shot("nearby")
        rule.onAllNodes(nearby).onFirst().assertIsDisplayed().performClick()
        waitFor(hasText("距地图中心直线约",substring=true))
        text("回到地图").assertIsDisplayed()
        shot("nearby-detail")
        text("回到地图").performClick()
    }
}
