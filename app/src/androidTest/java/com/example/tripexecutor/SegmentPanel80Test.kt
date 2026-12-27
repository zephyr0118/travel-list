package com.example.tripexecutor

import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.ui.*
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test

/** Disposable debug emulator only. A separate activity-scoped VM and a
 * local test transport exercise the real Compose sheet and encrypted vault.
 * Never change a user's account, register a device or connect to a provider. */
class SegmentPanel80Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val fixture=SegmentFixture80()

    @Test fun comparePreviewAndReopenAdoptedTrip(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("segment80")=="yes")
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug") &&
            (Build.MODEL.contains("sdk",true) || Build.HARDWARE in setOf("ranchu","goldfish")))
        val vm=rule.runOnIdle{ViewModelProvider(rule.activity)["segment-panel-test",MainViewModel::class.java]}
        check(vm.keys.get("ALONG").let{it.isNullOrBlank() || it=="offline-travel-receipt-test"})
        check(!vm.cloud.privateMode)
        runBlocking{vm.cloud.awaitLocalHistory()}
        val dir=Files.createTempDirectory(ctx.cacheDir.toPath(),"segment80-").toFile()
        val vault=CloudVault.at(dir,KeyGenerator.getInstance("AES").apply{init(256)}.generateKey())
        val identity=vault.ensureIdentity()
        val (now,legId,start)=Triple(fixture.now,fixture.legId,fixture.start)
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"本地演练",now*1000,
            version=1,status="completed",remote="pln_"+"9".repeat(32),hasResult=true,
            search=true,routes=true,approved=true)
        val packet=fixture.packet()
        val result=seed.decodeResult(packet)
        val original=seed.copy(resultStatus="completed",resultVersion=1,brief=result.brief)
        val unapproved=original.copy(routes=false)
        val preview=requireNotNull(result.draft).cloudMap("ALONG")
        val visible=mutableStateOf<Book?>(null)
        val requests=CopyOnWriteArrayList<Pair<String,Boolean>>()
        val release=CompletableDeferred<Unit>()
        val service=CloudSync(vault,CloudTransport{request,_->
            check(request.method=="POST" && request.path==original.remotePath()+"/segment")
            val fields=Json.parseToJsonElement(requireNotNull(request.body).decodeToString()).jsonObject
            check(fields.keys==setOf("version","digest","legId","mode","refresh","departureAt"))
            check(fields.cloudString("legId")==legId && fields.cloudString("departureAt")==start)
            val mode=requireNotNull(fields.cloudString("mode"))
            val refresh=requireNotNull(fields.cloudBool("refresh"))
            requests.add(mode to refresh)
            if(requests.size==1)release.await()
            if(mode=="bike")throw cloudHttpError(429)
            val answer=fixture.route(mode,refresh=refresh)
            buildJsonObject{
                put("id",original.remote);put("version",1);put("digest",result.brief.digest)
                put("route",answer);put("routeDigest",answer.planDigest())
            }
        })
        // The debug VM is not the activity's observing VM. Instrumentation
        // substitutes only its transport. Production has no test endpoint.
        val field=CloudPlan::class.java.getDeclaredField("service").apply{isAccessible=true}
        val prior=field.get(vm.cloud)
        fun plan(book:Book)=vm.cloud.resources.segment(book,book.route.first(),book.route.last())
        fun stage(label:String){android.util.Log.i("Segment80Check",label)}
        fun tap(mode:String){
            stage("选择"+mode)
            rule.onNodeWithTag("leg-mode-"+mode).performScrollTo().performClick()
        }
        fun refresh(){
            stage("手动刷新")
            rule.onNodeWithTag("leg-refresh").performScrollTo().assertIsDisplayed().performClick()
        }
        fun textShown(value:String)=rule.onAllNodesWithText(value,substring=true).fetchSemanticsNodes().isNotEmpty()
        fun ready()=rule.waitUntil(15_000){
            rule.onAllNodes(hasTestTag("leg-refresh") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        try{
            vault.stageResult(original,packet)
            rule.runOnUiThread{
                field.set(vm.cloud,service)
                vm.cloud.authorizedForSubmission()
                vm.cloud.selected=original.key
                vm.cloud.publish(original.key,original)
                vm.cloud.resources.accept(original,result)
                rule.activity.setContent{
                    TripExecutorTheme{
                        Surface(Modifier.fillMaxSize().systemBarsPadding()){
                            visible.value?.let{book->
                                LegPanel(vm,book,book.route.first(),book.route.last()){visible.value=null}
                            }
                        }
                    }
                }
            }
            rule.waitUntil(15_000){plan(preview)!=null}
            rule.runOnIdle{visible.value=preview}
            rule.waitUntil(10_000){textShown("已过期")}
            rule.onNodeWithTag("leg-refresh").assertDoesNotExist()
            rule.onNodeWithText("偏好").assertDoesNotExist()
            tap("打车")
            rule.runOnIdle{check(requests.isEmpty())}
            vault.persistIdentity(CloudIdentity(identity.client,"usr_"+"d".repeat(32),"c".repeat(64)))
            vault.save(unapproved)
            rule.runOnIdle{
                vm.cloud.publish(unapproved.key,unapproved)
            }
            rule.onNodeWithTag("leg-refresh").assertDoesNotExist()
            tap("打车")
            rule.runOnIdle{check(requests.isEmpty())}
            vault.save(original)
            rule.runOnIdle{vm.cloud.publish(original.key,original)}
            ready()
            stage("已授权，核对两个独立操作区")
            val refreshControl=rule.onNodeWithTag("leg-refresh").assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            val closeControl=rule.onNodeWithContentDescription("关闭交通信息").assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            val refreshBounds=refreshControl.fetchSemanticsNode().boundsInRoot
            val closeBounds=closeControl.fetchSemanticsNode().boundsInRoot
            check(refreshBounds.right<=closeBounds.left || closeBounds.right<=refreshBounds.left)
            rule.runOnIdle{check(requests.isEmpty())}
            tap("打车")
            rule.waitUntil(5_000){requests.size==1}
            rule.onNodeWithTag("leg-refresh").assertIsNotEnabled()
            release.complete(Unit)
            ready()
            rule.waitUntil(10_000){textShown("按驾车路网估算")}
            check(!textShown("出租车预估"))
            tap("驾车")
            rule.runOnIdle{check(requests.size==1)}
            tap("公交")
            ready()
            rule.waitUntil(10_000){textShown("地铁示例线")}
            rule.onNodeWithTag("leg-mode-公交").performScrollTo().assertIsDisplayed().assertIsSelected()
                .assertTextContains("3元",substring=true).assertTextContains("地铁示例线",substring=true)
            check(textShown("全程票价参考") && textShown("上车 公园站") && textShown("下车 北门站"))
            rule.onNodeWithTag("leg:proof").performScrollTo().assertIsDisplayed()
            tap("打车")
            rule.waitUntil(10_000){textShown("约 18.5 元")}
            check(requests.toList()==listOf("taxi" to false,"transit" to false))
            tap("公交");tap("打车")
            rule.runOnIdle{check(requests.size==2)}
            refresh()
            ready()
            rule.waitUntil(10_000){textShown("约 19.2 元")}
            check(requests.last()==("taxi" to true))
            refresh()
            rule.runOnIdle{check(requests.size==3)}
            tap("步行")
            ready()
            rule.waitUntil(10_000){plan(preview)?.view?.current?.proof?.expired(System.currentTimeMillis())==false}
            tap("骑行")
            ready()
            rule.waitUntil(10_000){textShown("暂") || textShown("限额")}
            tap("骑行")
            rule.runOnIdle{
                check(requests.toList()==listOf("taxi" to false,"transit" to false,"taxi" to true,
                    "walk" to false,"bike" to false))
                check(vm.routeChoice==null)
                check(plan(preview)?.view?.current?.key?.mode=="步行")
                visible.value=null
            }
            val trip=UUID.randomUUID().toString()
            val adopted=preview.copy(trip=preview.trip.copy(id=trip),days=preview.days.map{it.copy(tripId=trip)},
                items=preview.items.map{it.copy(tripId=trip)})
            val saved=original.withAdoption(trip,"已保存到旅行")
            vault.save(saved)
            rule.runOnIdle{
                vm.cloud.publish(saved.key,saved)
                vm.cloud.resources.accept(saved,result)
            }
            rule.waitUntil(15_000){plan(adopted)?.view?.known?.containsKey("打车")==true}
            rule.runOnIdle{visible.value=adopted}
            ready()
            rule.onNodeWithText("偏好").performScrollTo().performClick()
            rule.onNodeWithText("返回").performScrollTo().performClick()
            tap("打车")
            rule.waitUntil(10_000){textShown("约 19.2 元")}
            rule.runOnIdle{check(requests.size==5 && vm.routeChoice==null)}
            check(vault.readResult(saved)==packet)
        }finally{
            stage("结束演练")
            release.complete(Unit)
            rule.runOnIdle{
                visible.value=null
                vm.cloud.publish(original.key,null)
                vm.cloud.selected=null
                field.set(vm.cloud,prior)
            }
            vault.discard(original)
            dir.listFiles().orEmpty().filter{it.isFile}.forEach{it.delete()}
            dir.delete()
        }
    }
}

/** Synthetic data used by the two offline Compose suites only. */
internal class SegmentFixture80 {
    val now=System.currentTimeMillis()/1000
    val legId="leg_"+"a".repeat(22)
    private val zone="Asia/Shanghai"
    val start="2027-05-01T10:00+08:00"
    private fun gate(id:String,name:String,lat:Double)=buildJsonObject{
        put("id",id);put("name",name);put("lat",lat);put("lon",116.39);put("crs","WGS84")
        put("confidence","high");put("role","ENTRANCE");put("city","北京");put("source","公开地图")
    }
    private val a=gate("n101","演练公园南门",39.90)
    private val b=gate("n102","演练公园北门",39.91)
    fun route(mode:String,old:Boolean=false,refresh:Boolean=false)=buildJsonObject{
        val transit=mode=="transit"
        val dedicated=mode=="taxi" && refresh
        val baidu=transit || dedicated
        val minutes=when{
            dedicated->3
            transit->4
            mode=="taxi"->6
            else->14
        }
        val checked=if(old)now-1800 else now
        put("status","routed");put("provider",if(baidu)"baidu_map" else "amap")
        put("sourceCrs",if(baidu)"BD09" else "GCJ02");put("crs","WGS84")
        put("distanceM",if(dedicated)1450 else 1120);put("durationSeconds",minutes*60)
        put("durationMinutes",minutes);put("mode",mode);put("checkedAt",checked);put("validUntil",checked+900)
        put("legId",legId);put("previousId","first");put("nextId","second")
        put("origin",a);put("destination",b);put("fromPointId","n101");put("toPointId","n102")
        put("timezoneId",zone);put("departureAt",start)
        put("arrivalAt",java.time.OffsetDateTime.parse(start).plusMinutes(minutes.toLong()).toString())
        if(baidu)put("taxiEstimate",buildJsonObject{
            put("currency","CNY");put("provider","baidu_map");put("checkedAt",now);put("validUntil",now+900)
            put("distanceM",1450);put("durationSeconds",180)
            put("fares",buildJsonArray{add(buildJsonObject{put("minor",if(dedicated)1920 else 1850)})})
        })
        when{
            dedicated->put("evidence","taxi_estimate")
            transit->{
                put("evidence","transit_reference");put("timeBasis","query_time")
                put("transfers",0);put("walkingDistanceM",120)
                put("transitFare",buildJsonObject{put("currency","CNY");put("minor",300)})
                put("segments",buildJsonArray{
                    add(buildJsonObject{put("mode","walk");put("durationSeconds",60);put("distanceM",120)})
                    add(buildJsonObject{
                        put("mode","metro");put("line","地铁示例线");put("stops",2)
                        put("boarding","公园站");put("alighting","北门站");put("direction","北门")
                        put("durationSeconds",180);put("distanceM",1000)
                    })
                })
            }
            else->{
                if(mode=="taxi"){put("basedOn","drive");put("evidence","driving_estimate")}
                else put("evidence","network_estimate")
                put("roadGeometry",Json.parseToJsonElement("[[39.9,116.39],[39.91,116.39]]"))
            }
        }
    }

    fun packet():JsonObject{
        val plan=buildJsonObject{
            put("tripName","演练行程");put("startDate","2027-05-01");put("timezone",zone);put("currency","CNY")
            put("days",buildJsonArray{add(buildJsonObject{
                put("dayIndex",1);put("date","2027-05-01");put("city","北京")
                put("items",buildJsonArray{
                    add(buildJsonObject{
                        put("type","SIGHTSEEING");put("id","first");put("title","演练公园南门");put("point",a)
                        put("startTime","09:30");put("durationMinutes",30)
                    })
                    add(buildJsonObject{
                        put("type","SIGHTSEEING");put("id","second");put("title","演练公园北门");put("point",b)
                        put("startTime","11:00");put("durationMinutes",30);put("route",route("walk",old=true))
                    })
                })
            })})
        }
        return buildJsonObject{
            put("plan",plan);put("complete",true);put("digest",plan.planDigest())
            put("version",1);put("guide","演练公开路线。")
        }
    }
}
