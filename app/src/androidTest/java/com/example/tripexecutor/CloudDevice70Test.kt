package com.example.tripexecutor

import android.content.Context
import android.content.Intent
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.distanceTo
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.*
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.crypto.KeyGenerator

/**
 * Explicit debug-emulator rehearsal. No registration secrets in arguments
 * or screenshots. The submit process must finish before the emulator stops.
 * Server-side completion is checked independently, before retrieve starts.
 */
class CloudDevice70Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val args get()=InstrumentationRegistry.getArguments()
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=inst.targetContext
    private val stage get()=args.getString("along70Stage").orEmpty()
    private val scenario get()=args.getString("along70Scenario") ?: "coast"
    private val folder get()=File(context.cacheDir,"along70").apply{
        if(!isDirectory){check(mkdirs() || isDirectory);context.cacheDir.syncCloudDirectory()}
    }
    private fun evidence(name:String)=File(folder,scenario+"-"+name)
    private val coast="帮我规划泉州、厦门三天，从泉州站出发，住在交通方便的区域，最后一天 18:30 前必须到厦门北站。"+
        "全程优先公共交通和步行，想逛开元寺东西塔、西街、鼓浪屿三丘田码头附近。给出景区内部走法、拍照机位、美食和雨天替代。"+
        "联网核验轮渡、预约和关键开放时间，列出来源，核对站间路网，附有授权的实景照片。"
    private val hainan="春节从深圳出发，海南七天，玩得密一点，喜欢拍照，住宿交通吃饭都帮我搞定，最后一天必须赶上返程。"
    private val query get()=if(scenario=="coast")coast else hainan

    @Test fun scenario(){
        Assume.assumeTrue(stage in setOf("legacy","reader","large","attachments","states","answers","frontage","airport","shore","gate","recinte","geo","walks","access","europe","europe3","notice","noticeoffline","rotation","submit","retrieve","adopt","revise","checkRevision","applyRevision","undo"))
        check(scenario=="coast" || scenario=="hainan")
        check((Build.MODEL.contains("sdk",true) || Build.HARDWARE in setOf("ranchu","goldfish")) &&
            context.packageName.endsWith(".debug"))
        val vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        if(stage=="legacy"){legacy();return}
        rule.waitUntil(30_000){vm.cloud.ready}
        val localStages=setOf("reader","large","attachments","states","answers","frontage","airport",
            "shore","gate","recinte","geo","walks","access","europe","europe3","rotation","noticeoffline")
        if(stage in localStages)check(!vm.studio.configured && !vm.cloud.authorized && !vm.cloud.privateMode){
            "The local cloud fixtures require a separate debug emulator with no account and default settings"
        }
        if(stage=="reader" || stage=="large"){reader(vm);return}
        if(stage=="attachments"){attachments(vm);return}
        if(stage=="states"){states(vm);return}
        if(stage=="answers"){answers(vm);return}
        if(stage in setOf("frontage","airport","shore","gate","recinte")){frontage(vm);return}
        if(stage=="geo"){publishedPoints(vm);return}
        if(stage=="walks"){walks(vm);return}
        if(stage=="access"){access(vm);return}
        if(stage=="europe" || stage=="europe3"){europe(vm);return}
        if(stage=="rotation"){rotation(vm);return}
        if(stage=="noticeoffline" || stage=="notice"){notice(vm);return}
        check(vm.studio.configured && vm.cloud.canSync){"需要使用独立的调试模拟器，并预先配置测试账户"}
        when(stage){
            "submit"->submit(vm,false)
            "retrieve"->retrieve(vm)
            "adopt"->adopt(vm)
            "revise"->submit(vm,true)
            "checkRevision","applyRevision"->revision(vm)
            "undo"->undo(vm)
        }
    }

    private fun screenshot(name:String){
        if(name in setOf("map","reader-map","reader-day","editable")){
            rule.waitUntil(15_000){
                rule.onAllNodesWithText("正在绘制地图",substring=true).fetchSemanticsNodes().isEmpty()
            }
        }
        rule.waitForIdle()
        // Dialog window alpha is animated by Android, outside Compose's test
        // clock. Capture an opaque frame for review without delaying actions.
        if(name.startsWith("state-") || name.startsWith("rotate-") || name.startsWith("large-") ||
            name.startsWith("europe") || name.endsWith("-permission") ||
            name in setOf("walk-island","walk-greenway","walk-source","access-gates","access-selected","review-summary","review-pool") ||
            name in setOf("note-review","note-compose","note-consent",
                "note-mask","note-answer-only","answer-only","frontage","airport","shore","gate","recinte","outline","section-dismiss","photo-open","edit-station","difference","reader","after-restart",
                "result","map","editable","saved","revised")){
            android.os.SystemClock.sleep(if(name.startsWith("rotate-") || name.startsWith("state-"))700 else 400)
            inst.waitForIdleSync()
            rule.waitForIdle()
        }
        val bitmap=checkNotNull(inst.uiAutomation.takeScreenshot()){"模拟器未返回截图"}
        try{
            FileOutputStream(evidence(name+".png")).use{out->
                check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out))
                out.fd.sync()
            }
            folder.syncCloudDirectory()
        }
        finally{bitmap.recycle()}
    }
    private fun receipt(name:String,job:CloudJob){
        val record=buildJsonObject{
            put("id",job.remote);put("sessionId",job.session);put("version",job.version)
            put("status",job.status);put("timestamp",System.currentTimeMillis())
            job.brief?.let{
                put("digest",it.digest);put("days",it.days);put("stations",it.count);put("points",it.points)
                put("citations",it.sources);put("photos",it.pictures)
            }
            put("eventCursor",job.cursor)
        }
        saveRecord(name,record)
    }
    private fun saveRecord(name:String,record:JsonObject){
        FileOutputStream(evidence(name+".json")).use{out->
            out.write(record.toString().encodeToByteArray())
            out.fd.sync()
        }
        folder.syncCloudDirectory()
        check(cloudCodec.parseToJsonElement(evidence(name+".json").readText())==record)
    }
    private fun cached(vm:MainViewModel,name:String):CloudJob{
        val row=Json.parseToJsonElement(evidence(name+".json").readText()).jsonObject
        val remote=requireNotNull(row.cloudString("id"))
        val session=requireNotNull(row.cloudString("sessionId"))
        fun find()=vm.cloud.history.singleOrNull{it.remote==remote && it.session==session}
        rule.waitUntil(40_000){find()!=null}
        return requireNotNull(find())
    }
    private fun node(tag:String)=rule.onNodeWithTag(tag)
    private fun waitTag(tag:String){
        rule.waitUntil(30_000){rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
    }
    /** Replay the published pins only; no account or personal trip needed. */
    private fun blockIndex(result:CloudResult,index:Int)=index+if(result.weather.isEmpty())1 else 2

    private fun publishedPoints(vm:MainViewModel){
        check(!vm.studio.configured && !vm.cloud.authorized)
        val days=cloudCodec.parseToJsonElement(File(folder,"published-geo.json").readText()).jsonObject
        val plan=buildJsonObject{
            put("tripName","海南七天公开地点");put("timezone","Asia/Shanghai");put("currency","CNY")
            put("days",days.getValue("days"))
        }
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"海南公开样本",
            System.currentTimeMillis(),version=1,status="completed",localOnly=true)
        val packet=buildJsonObject{
            put("plan",plan);put("digest",plan.planDigest());put("version",1);put("complete",true)
            put("guide","海南七天公开地点校验")
        }
        val result=seed.decodeResult(packet)
        val draft=checkNotNull(result.draft)
        val rows=draft.days.flatMap{it.items}
        val source=plan.cloudRows()
        check(source.count{it["point"] is JsonObject}==30 && rows.size==source.size)
        rows.forEachIndexed{i,row->
            val item=source[i]
            val location=(item["arrivalPoint"] ?: item["point"]) as? JsonObject
            check(row.atlasPoint?.latitude==location?.cloudDouble("lat") &&
                row.atlasPoint?.longitude==location?.cloudDouble("lon")){"Unexpected public pin at index "+i}
        }
        val book=draft.cloudMap("ALONG")
        check(book.route.count{it.cloudBuildingAnchor()}==2)
        check(rows.count{it.departurePoint!=null}==3)
        val projected=book.cloudBasis(null,null).projected.cloudRows()
        check(projected.count{!it.cloudString("boarding").isNullOrBlank() &&
            !it.cloudString("dropoff").isNullOrBlank() && !it.cloudString("arrivalCity").isNullOrBlank()}==3)
        check(projected.none{it.cloudString("title")?.contains("喜来登")==true || "latitude" in it || "longitude" in it})
        val old=book.copy(items=book.items.map{row->
            val dep=row.cloudBoardingPoint() ?: return@map row
            val meta=checkNotNull(row.stationSources())
            row.copy(travelEvidence=meta.copy(departure=dep.copy(arrivalCity=null)).stored())
        })
        check(old.cloudBasis(null,null).projected.cloudRows().none{"arrivalCity" in it})
        val saved=seed.copy(brief=result.brief,resultVersion=1,resultStatus="completed",approved=true)
            .withAdoption(old.trip.id,"已保存到旅行")
        val dir=File(folder,"original-"+UUID.randomUUID())
        try{
            val key=KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
            val vault=CloudVault.at(dir,key)
            vault.stageResult(saved,packet)
            val service=CloudSync(vault,CloudTransport{_,_->error("Encrypted lookup must stay offline")})
            val known=runBlocking{old.originalArrivalCities(listOf(saved),service)}
            check(known.size==3 && old.cloudBasis(null,null,arrivals=known).projected.cloudRows()==projected)
            check(runBlocking{old.originalArrivalCities(listOf(saved.copy(adopted="other")),service)}.isEmpty())
        }finally{
            check(dir.canonicalFile.parentFile==folder.canonicalFile && dir.name.startsWith("original-"))
            if(dir.exists())check(dir.deleteRecursively())
        }
        val day=book.on("day-3")
        val breakfast=day.first()
        val moved=day.filter{it.title=="亚龙湾热带天堂森林公园" || it.title=="鹿回头风景区"}
        check(moved.size==2)
        val changes=listOf(Delta("stop",breakfast.id,breakfast.row(),
            breakfast.copy(startLocalTime="09:00",durationMinutes=45).row()))+
            moved.map{stop->Delta("stop",stop.id,stop.row(),stop.copy(dayId=null,poolState=PoolState.TRIP_POOL,
                startLocalTime=null).row())}
        try{
            rule.runOnIdle{
                vm.cloud.reviewJob=seed.copy(trip="preview",intent="revise")
                vm.review=Review(book,changes,true)
                vm.go("变更预览")
            }
            waitTag("cloud:review-groups")
            val header=hasAnyAncestor(hasTestTag("cloud:review-groups"))
            rule.onNode(hasText(breakfast.title) and header,useUnmergedTree=true).assertIsDisplayed()
            rule.onNodeWithText("私人安排",substring=true).assertDoesNotExist()
            rule.onNodeWithText("移出",substring=true).assertDoesNotExist()
            screenshot("review-summary")
            for(delta in changes.filter{it.movesToPool()}){
                val tag=hasTestTag("cloud:change:"+delta.id)
                node("cloud:diff").performScrollToNode(tag)
                rule.onNode(hasText("移到待安排") and hasAnyAncestor(tag),useUnmergedTree=true)
                    .performScrollTo().assertIsDisplayed()
            }
            screenshot("review-pool")
        }finally{
            rule.runOnIdle{vm.back();vm.review=null;vm.cloud.reviewJob=null}
        }
    }

    /** Three public European stations. The first station and only one of
     * its three entrances carry an affirmative wheelchair tag. */
    private fun access(vm:MainViewModel){
        check(!vm.studio.configured && !vm.cloud.authorized)
        val points=cloudCodec.parseToJsonElement(File(folder,"wheelchair-sample.json").readText()).jsonArray
        check(points.size==3)
        val plan=buildJsonObject{
            put("tripName","西班牙与法国南部");put("timezone","Europe/Madrid");put("currency","EUR")
            put("days",buildJsonArray{
                points.forEachIndexed{index,item->
                    val point=item.jsonObject.getValue("point").jsonObject
                    val city=checkNotNull(point.cloudString("city"))
                    add(buildJsonObject{
                        put("dayIndex",index+1);put("city",city)
                        put("items",buildJsonArray{add(buildJsonObject{
                            put("title",checkNotNull(point.cloudString("name")));put("city",city)
                            put("type","BUFFER");put("startTime","10:00");put("durationMinutes",25)
                            put("point",point);put("access",JsonArray(item.jsonObject.cloudList("access")))
                        })})
                    })
                }
            })
        }
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"公共车站入口",
            System.currentTimeMillis(),version=1,status="completed",localOnly=true)
        val result=seed.decodeResult(buildJsonObject{
            put("plan",plan);put("digest",plan.planDigest());put("version",1);put("complete",true)
            put("guide","按站点核对入口。")
        })
        val draft=checkNotNull(result.draft)
        check(draft.currency=="EUR" && draft.days.flatMap{it.items}.count{it.atlasPoint!=null}==3)
        val row=draft.days.first().items.first()
        val options=plan.cloudRows().first().placeChoices(row,draft.days.first().city)
        check(options.size==3 && options.count{it.mobility=="此处轮椅不可通行"}==2)
        val lift=options.single{it.mobility=="此处轮椅可达"}
        check(lift.id=="n5315385231" && lift.name.contains("电梯"))
        val picked=draft.selectCloudPlace(0,0,lift)
        val saved=checkNotNull(result.restoreEdited(picked.editedPayload()).draft)
        val actual=saved.cloudMap("ALONG").route.first()
        check(actual.entranceNote==lift.name && actual.latitude==lift.geo.latitude &&
            actual.longitude==lift.geo.longitude && actual.stationSources()?.entries?.any{
                it.url==lift.url && it.fact.contains(POINT_ACCESS_NOTE)
            }==true)
        val job=seed.copy(brief=result.brief,resultVersion=1,resultStatus="completed")
        val prior=vm.studio.credit
        try{
            rule.runOnIdle{
                vm.cloud.publish(job.key,job);vm.cloud.draftJob=job;vm.studio.credit=ParserType.ALONG
                vm.draft=draft;vm.picking=false;vm.cloud.resources.accept(job,result);vm.go("导入预览")
            }
            waitTag("draft-stops")
            rule.waitUntil(15_000){rule.onAllNodesWithText("3 个可选位置",substring=true).fetchSemanticsNodes().isNotEmpty()}
            rule.onNodeWithText("3 个可选位置",substring=true).performScrollTo().performClick()
            rule.onNodeWithText("选抵达位置").performScrollTo().performClick()
            rule.onNodeWithText("抵达哪里").assertIsDisplayed()
            rule.onNodeWithText("确认位置").assertIsNotEnabled()
            screenshot("access-gates")
            rule.onNodeWithText(lift.name).performScrollTo().performClick()
            rule.onNodeWithText("确认位置").assertIsEnabled()
            screenshot("access-selected")
            rule.onNodeWithText("取消").performClick()
            rule.runOnIdle{check(vm.draft==draft)}
        }finally{
            rule.runOnIdle{if(vm.screen=="导入预览")vm.back();vm.cloud.publish(job.key,null);vm.studio.credit=prior}
        }
    }

    private fun walks(vm:MainViewModel){
        check(!vm.studio.configured && !vm.cloud.authorized)
        val plan=cloudCodec.parseToJsonElement(File(folder,"walks.json").readText()).jsonObject
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"步道核对",
            System.currentTimeMillis(),trip="sample-trip",version=1,status="completed",localOnly=true)
        val result=seed.decodeResult(buildJsonObject{
            put("plan",plan);put("digest",plan.planDigest());put("version",1);put("complete",true)
            put("guide","三亚海边步行样本。")
        })
        val job=seed.copy(brief=result.brief,resultVersion=1,resultStatus="completed")
        val book=checkNotNull(result.draft).cloudMap("ALONG")
        val first=book.route.first()
        val cloud=vm.cloud
        rule.runOnIdle{
            cloud.publish(job.key,job);cloud.selected=job.key
            cloud.detail=result;cloud.resources.accept(job,result);vm.go("规划进度")
        }
        try{
            waitTag("cloud:tab-map")
            rule.waitUntil(10_000){cloud.resources.station(job,book,book.route.last())?.walk!=null}
            check(cloud.resources.site("sample-trip",first)==null)
            node("cloud:tab-map").performClick()
            waitTag("cloud:route-map")
            rule.onAllNodesWithText("D1 ",substring=true).onFirst().performClick()
            for((index,row) in book.route.withIndex()){
                val walk=checkNotNull(cloud.resources.station(job,book,row)?.walk)
                check(walk.legs.all{it!=null})
                check(walk.legs.sumOf{it?.durationMinutes ?: 0}==if(index==0)80 else 19)
                check(walk.legs.sumOf{it?.distanceMeters ?: 0}==if(index==0)4780 else 1118)
                check(walk.nodes.first().latitude!=row.latitude || walk.nodes.first().longitude!=row.longitude)
                val label="园内 "+walk.nodes.size+" 站"
                rule.onNodeWithText(label,substring=true).performScrollTo().performClick()
                node("cloud:inside").performScrollTo().assertIsDisplayed()
                rule.onAllNodesWithText(walk.reason).assertCountEquals(1)
                rule.onNode(hasText(walk.reason) and hasAnyAncestor(hasTestTag("cloud:inside")))
                    .performScrollTo().assertIsDisplayed()
                screenshot(if(index==0)"walk-island" else "walk-greenway")
                if(index==0){
                    rule.onNodeWithText("查看补充说明").performScrollTo().assertIsDisplayed()
                    node("cloud:published-guide").performScrollTo().assertIsDisplayed()
                    rule.onNodeWithText("查看导览原文").performScrollTo().assertIsDisplayed()
                    screenshot("walk-source")
                }else rule.onNodeWithText("查看游览资料").performScrollTo().assertIsDisplayed()
                rule.onNodeWithText(label,substring=true).performScrollTo().performClick()
            }
            val applied=job.withAdoption("sample-trip","已采纳",88)
            rule.runOnIdle{cloud.publish(job.key,applied);cloud.resources.accept(applied,result)}
            rule.waitUntil(10_000){cloud.resources.site("sample-trip",first)!=null}
            check(cloud.resources.site("another-trip",first)==null)
            rule.runOnIdle{cloud.publish(job.key,applied.copy(decision="已撤销",revisionId=null))}
            check(cloud.resources.site("sample-trip",first)==null)
        }finally{
            rule.runOnIdle{vm.back();cloud.publish(job.key,null);cloud.selected=null}
        }
    }

    /** Exercise the actual Activity intent and the notification's immutable
     * PendingIntent. This does not request or grant notification permission.
     * The positive variant is opt-in on an enrolled synthetic debug account. */
    private fun notice(vm:MainViewModel){
        val cloud=vm.cloud
        val app=context.packageName
        val alias=cloudWatchId("expired","previous",1)
        val launch=context.receiptIntent(alias)
        check(launch.receiptAliasFor(app)==alias && launch.extras?.keySet()==setOf(CloudAlerts.ALIAS))
        check(launch.receiptAliasFor(app+".other")==null)
        check(Intent(launch).setAction(Intent.ACTION_SEND).receiptAliasFor(app)==null)
        check(Intent(launch).setAction(Intent.ACTION_SEND_MULTIPLE).receiptAliasFor(app)==null)
        check(Intent(launch).setType("image/jpeg").receiptAliasFor(app)==null)
        check(Intent(launch).putExtra(CloudAlerts.ALIAS,"bad").receiptAliasFor(app)==null)
        val legacy=Intent(context,MainActivity::class.java)
        check(legacy.receiptAliasFor(app)==null)
        rule.waitUntil(20_000){vm.libraryReady}
        val initial=rule.runOnIdle{vm.screen}
        rule.runOnIdle{
            rule.activity.onNewIntent(launch)
            check(cloud.noticeTap==alias)
            rule.activity.onNewIntent(legacy)
            check(cloud.noticeTap==null)
            rule.activity.onNewIntent(context.receiptIntent(alias))
        }
        rule.waitUntil(10_000){cloud.noticeTap==null}
        check(vm.screen==initial)
        if(stage=="noticeoffline"){
            check(!vm.studio.configured && !cloud.authorized)
            rule.activityRule.scenario.recreate()
            rule.waitForIdle()
            check(vm.screen==initial && cloud.noticeTap==null)
            return
        }
        fun target()=cloud.history.firstOrNull{it.accepted && it.confirmedFinal && !it.localOnly && !it.legacy &&
            !it.requiresAction && it.command==null && System.currentTimeMillis()-it.created in 0L until CLOUD_TTL_MILLIS}
        rule.waitUntil(55_000){cloud.authorized && cloud.canSync && target()!=null}
        val job=checkNotNull(target())
        val original=cloud.options.alertEpoch
        val enabled=CloudAlerts.enabled(context,original)
        val epoch=original.ifEmpty{UUID.randomUUID().toString()}
        val click=cloudWatchId(epoch,job.key,job.version)
        try{
            if(original.isEmpty())runBlocking(Dispatchers.Main){cloud.saveOptions{it.copy(alertEpoch=epoch)}}
            if(!enabled)CloudAlerts.start(context,epoch)
            rule.runOnIdle{vm.go("规划记录")}
            val open=CloudAlerts.contentIntent(context,click)
            open.send()
            rule.waitUntil(30_000){vm.screen=="规划进度" && cloud.selected==job.key &&
                cloud.noticeTap==null && cloud.detail?.brief?.digest==job.brief?.digest}
            waitTag("cloud:tab-guide")
            rule.runOnIdle{vm.back()}
            rule.activityRule.scenario.recreate()
            rule.waitForIdle()
            check(vm.screen=="规划记录" && cloud.noticeTap==null)
        }finally{
            if(!enabled)CloudAlerts.stop(context)
            if(original.isEmpty())runBlocking(Dispatchers.Main){cloud.saveOptions{it.copy(alertEpoch=original)}}
            check(cloud.options.alertEpoch==original && CloudAlerts.enabled(context,original)==enabled)
        }
    }

    /** Public Barcelona/Perpignan service result supplied only on the
     * dedicated emulator. No API key or automatic location selection. */
    private fun europe(vm:MainViewModel){
        check(!vm.studio.configured && !vm.cloud.authorized)
        val packet=cloudCodec.parseToJsonElement(File(folder,stage+".json").readText()).jsonObject
        val version=checkNotNull(packet.cloudLong("version")).toInt()
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"西法跨境公交与铁路",
            System.currentTimeMillis(),version=version,status="completed",localOnly=true)
        val result=seed.decodeResult(packet)
        val job=seed.copy(brief=result.brief,resultVersion=version,resultStatus="completed")
        val book=checkNotNull(result.draft).cloudMap("ALONG")
        check(book.route.size==23)
        check(book.route.count{it.latitude!=null}==21){"Unresolved row indices "+book.route.mapIndexedNotNull{i,row->
            i.takeIf{row.latitude==null}
        }}
        val metro=book.route[1]
        check(metro.cloudBoardingPoint()!=null && metro.latitude==41.379889)
        val lineFacts=checkNotNull(metro.stationSources()).entries
        check(lineFacts.any{it.topic=="线路依据" && it.url.endsWith("/relation/7646625")})
        check(lineFacts.any{it.topic=="站内换乘" && it.fact.contains("L5") && it.url.startsWith("https://noticies.tmb.cat/")})
        check(lineFacts.none{it.url.endsWith("/relation/7646611")})
        for(i in listOf(9,17)){
            val bus=book.route[i]
            check(bus.unconfirmedCloudPlace() && bus.latitude==null && bus.cloudBoardingPoint()==null)
            check(checkNotNull(bus.stationSources()).entries.count{it.topic=="候选上车站台"}==2)
        }
        for(i in listOf(2,19))check(book.route[i].cloudBuildingAnchor())
        if(stage=="europe3")check(book.route[7].cloudBuildingAnchor())
        rule.runOnIdle{
            vm.cloud.publish(job.key,job);vm.cloud.selected=job.key
            vm.cloud.detail=result;vm.cloud.resources.accept(job,result);vm.go("规划进度")
        }
        try{
            waitTag("cloud:tab-map")
            rule.waitUntil(10_000){vm.cloud.resources.station(job,book,metro)!=null}
            val roads=book.route.map{row->vm.cloud.resources.station(job,book,row)?.route?.takeIf{it.matches(book,row)}}
            val expected=if(stage=="europe3")9 else 7
            check(roads.count{it!=null}==expected){"Read road indices "+roads.mapIndexedNotNull{i,leg->i.takeIf{leg!=null}}}
            check(roads.filterNotNull().all{it.avoidsSteps})
            check(roads[1]?.line?.distanceMeters==236 && roads[2]==null)
            check(roads[19]?.references?.last()?.id=="n9293688326")
            node("cloud:tab-map").performClick()
            waitTag("cloud:route-map")
            fun selectDay(day:Int){
                // The date strip scrolls horizontally within the vertical reader.
                // Bring the map item back into view before scrolling along the strip.
                node("cloud:detail").performScrollToIndex(1)
                val tab=node("cloud:map-day-"+day)
                tab.performScrollTo().assertIsDisplayed().assertTextContains("D"+day+" ",substring=true).performClick()
                tab.assertIsSelected()
            }
            fun expand(index:Int){
                val tag="cloud:station-"+book.route[index].id
                waitTag(tag)
                node(tag).performScrollTo().assertIsDisplayed().performClick()
            }
            selectDay(1)
            expand(1)
            rule.onNodeWithText("L5 地铁站厅",substring=true).performScrollTo().assertIsDisplayed()
            screenshot(stage+"-transfer")
            selectDay(2)
            expand(9)
            rule.onNodeWithText("Gare TGV · 东北侧站台").performScrollTo().assertIsDisplayed()
            screenshot(stage+"-platform")
            expand(19)
            node("cloud:road").performScrollTo()
            rule.onNodeWithText("Hall Saint Assiscle · 铁路站房门点",substring=true).performScrollTo().assertIsDisplayed()
            screenshot(stage+"-hall")
        }finally{
            rule.runOnIdle{vm.back();vm.cloud.resources.drop(job.key);vm.cloud.publish(job.key,null)}
        }
    }

    private fun frontage(vm:MainViewModel){
        check(!vm.studio.configured && !vm.cloud.authorized)
        val file=when(stage){"airport"->"road-connection.json";"shore"->"upper-shore.json";"gate","recinte"->stage+".json";else->"street-frontage.json"}
        val original=cloudCodec.parseToJsonElement(File(folder,file).readText()).jsonArray.map{it.jsonObject}
        val samples=if(stage=="airport")listOf(0,1,4,3,2).map{original[it]} else original
        check(samples.size==when(stage){"shore"->4;"gate","recinte"->1;else->5})
        val city=when(stage){"frontage"->"石家庄";"gate","recinte"->"巴塞罗那";else->"三亚"}
        val tips=when(stage){
            "gate","recinte"->"到达车站前核实电梯运行情况。"
            "airport"->"上车前请核对航站楼和现场标识。"
            "shore"->"请沿现场指示过街，留足进出时间。"
            else->"沿人行道前往，入园另留 10 分钟。"
        }
        val places=listOf(samples.first().getValue("origin").jsonObject)+samples.map{it.getValue("destination").jsonObject}
        val plan=buildJsonObject{
            put("tripName",if(stage=="frontage")"正定临街接驳样本" else city+"接驳样本")
            put("timezone",if(city=="巴塞罗那")"Europe/Madrid" else "Asia/Shanghai")
            put("currency",if(city=="巴塞罗那")"EUR" else "CNY")
            put("days",buildJsonArray{add(buildJsonObject{
                put("city",city);put("dayIndex",1)
                put("items",buildJsonArray{
                    places.forEachIndexed{i,pin->add(buildJsonObject{
                        put("title",pin.cloudString("name"));put("type","SIGHTSEEING")
                        put("startTime",(8+i*2).toString().padStart(2,'0')+":00")
                        put("durationMinutes",40);put("point",pin)
                        if(i>0){
                            val leg=samples[i-1].getValue("route").jsonObject
                            put("route",JsonObject(leg+("advice" to JsonPrimitive(tips))))
                        }
                    })}
                })
            })})
        }
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"临街公开样本",
            System.currentTimeMillis(),version=1,status="completed",localOnly=true)
        val result=seed.decodeResult(buildJsonObject{
            put("plan",plan);put("digest",plan.planDigest());put("version",1);put("complete",true)
            put("guide",if(stage=="frontage")"沿正定古城步行，入口请现场核对。" else "在"+city+"慢游，请核对实际接驳点。")
        })
        val job=seed.copy(brief=result.brief,resultVersion=1,resultStatus="completed")
        val book=checkNotNull(result.draft).cloudMap("ALONG")
        rule.runOnIdle{
            vm.cloud.publish(job.key,job);vm.cloud.selected=job.key
            vm.cloud.detail=result;vm.cloud.resources.accept(job,result);vm.go("规划进度")
        }
        try{
            waitTag("cloud:tab-map")
            rule.waitUntil(10_000){vm.cloud.resources.station(job,book,book.route.last())!=null}
            book.route.drop(1).forEachIndexed{i,item->
                val leg=checkNotNull(vm.cloud.resources.station(job,book,item)?.route){"Missing road "+i}
                check(leg.matches(book,item) && leg.advice==tips && leg.references.isNotEmpty())
                if(stage=="gate" || stage=="recinte"){
                    val entry=leg.references.single{it.precision=="station_gate"}
                    check(entry.mobility=="此处轮椅可达" && entry.id=="n5315385231")
                    check(leg.avoidsSteps && leg.assumption?.contains("避开地图已标注台阶")==true)
                    if(stage=="gate"){
                        check(leg.prior.title=="Hotel Sant Pau")
                        check(leg.line.distanceMeters==389 && leg.line.durationMinutes==7)
                    }else{
                        check(leg.prior.title=="Sant Pau Recinte Modernista")
                        check(leg.line.distanceMeters==236 && leg.line.durationMinutes==4)
                        check(leg.references.first().precision=="street_frontage" && leg.prior.point!=leg.key.from)
                    }
                    check(leg.key.to==entry.point && leg.line.points.last().distanceTo(entry.point)<2)
                    check(leg.line.points.last().distanceTo(leg.next.point)>75)
                }else if(stage!="frontage")check(!leg.assumption.isNullOrBlank())
                if(stage=="airport" && i==0)check(leg.pickups.size==2 && leg.summary.contains("37–39"))
                check(!leg.matches(book,item.copy(title="重新选择的同名站")))
                check(!leg.matches(book,item.copy(latitude=35.25)))
                check(leg.prior.point!=leg.key.from || leg.next.point!=leg.key.to)
                check(leg.line.points.size>=2)
            }
            node("cloud:tab-map").performClick()
            waitTag("cloud:route-map")
            rule.onAllNodesWithText("D1 ",substring=true).onFirst().performClick()
            val text=when(stage){"airport"->"按候车点估算";"shore"->"仅核算绿道";"gate","recinte"->"按车站入口估算";else->"仅到临街侧"}
            rule.onAllNodesWithText(text,substring=true).onFirst().performScrollTo().performClick()
            node("cloud:road").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText(tips,substring=true).assertExists()
            if(stage=="gate" || stage=="recinte"){
                rule.onNodeWithText("地面电梯 · 此处轮椅可达",substring=true).performScrollTo().assertIsDisplayed()
                rule.onNodeWithText(GATE_ACCESS_NOTE).performScrollTo().assertIsDisplayed()
                rule.onNodeWithText("避开地图已标注台阶",substring=true).assertIsDisplayed()
                rule.onNodeWithText(STEPS_HIGHLIGHT).assertDoesNotExist()
            }
            screenshot(stage)
        }finally{
            rule.runOnIdle{vm.back();vm.cloud.resources.drop(job.key);vm.cloud.publish(job.key,null)}
        }
    }

    /** The injected provider cannot open a connection. The real composer,
     * journal and result parser must enforce the one-off question boundary. */
    private fun answers(vm:MainViewModel){
        val studio=vm.studio
        check(!studio.configured && !vm.cloud.authorized && !vm.cloud.privateMode)
        val queryText="只想问一下，下雨怎么办？"
        val notes=listOf(CloudNote("笔记甲建议雨天改看室内展。"),CloudNote("笔记乙建议去书店。"))
        val known=vm.cloud.history.map{it.key}
        rule.runOnIdle{studio.open(null,text=queryText,fresh=true,notes=notes)}
        rule.waitUntil(20_000){studio.ready && studio.notes==notes && studio.input==queryText}
        rule.runOnIdle{
            studio.ask()
            check(studio.materialQuestion?.texts?.size==2 && studio.cloudConsent==null)
            studio.notes=notes.take(1)
            studio.dispatch(false,PlannerCall{_,_,_,_,_,_->error("Changed materials must be rejected")})
            check(!studio.busy && !studio.consent && studio.input==queryText)
            studio.notes=notes
            studio.ask()
        }
        rule.onNodeWithText("只问这批资料").assertExists()
        val count=java.util.concurrent.atomic.AtomicInteger()
        val transport=MemoryGateway{request->
            check(request.endpoint=="chat/completions" && request.session==studio.thread.id)
            check(!request.body.containsKey("tools"))
            chatStream(content="下雨时可以去书店。\n@@PLAN {\"days\":[]}")
        }
        rule.runOnIdle{
            studio.dispatch(true,PlannerCall{client,body,turn,b,draw,_->
                check(!draw && b==null && !body.containsKey("tools"))
                check(turn.task?.materialNotes==2 && turn.task?.protectedInput==true)
                check(turn.history==0 && body.getValue("messages").jsonArray.size==2)
                check(body.toString().contains("笔记甲") && body.toString().contains("笔记乙"))
                count.incrementAndGet()
                com.example.tripexecutor.provider.Chat(transport,client.task).consult(context,body,
                    turn.copy(applyRequested=true))
            })
        }
        rule.waitUntil(20_000){!studio.busy}
        rule.runOnIdle{
            val turn=studio.thread.turns.single()
            check(turn.question==queryText && turn.answer.contains("去书店") && !turn.answer.contains("@@"))
            check(turn.plan==null && turn.patch.isEmpty() && !turn.applyRequested && turn.state=="已回复")
            check(count.get()==1 && transport.calls.size==1 && turn.tokens==140)
            check(!studio.consented && studio.notes.isEmpty() && studio.images.isEmpty())
            check(vm.cloud.history.map{it.key}==known && vm.screen=="助手")
        }
        screenshot("answer-only")
    }

    private fun orientation(vm:MainViewModel,landscape:Boolean){
        val target=if(landscape)android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        rule.activityRule.scenario.onActivity{it.requestedOrientation=target}
        val expected=if(landscape)android.content.res.Configuration.ORIENTATION_LANDSCAPE
            else android.content.res.Configuration.ORIENTATION_PORTRAIT
        rule.waitUntil(20_000){
            runCatching{
                rule.activity.resources.configuration.orientation==expected &&
                    rule.activity.lifecycle.currentState==androidx.lifecycle.Lifecycle.State.RESUMED
            }.getOrDefault(false)
        }
        rule.waitForIdle()
        rule.runOnIdle{check(ViewModelProvider(rule.activity)[MainViewModel::class.java]===vm)}
    }

    /** Exercise actual Activity orientation changes, then recreate one
     * more time without a resize. Access choices must stay uncommitted. */
    private fun rotation(vm:MainViewModel){
        check(!vm.studio.configured && !vm.cloud.authorized && !vm.cloud.privateMode)
        val before=vm.cloud.history.map{it.key}
        val original=rule.runOnIdle{rule.activity.requestedOrientation}
        val raw=cloudCodec.parseToJsonElement(File(folder,"reader-sample.json").readText()).jsonObject
        val version=requireNotNull(raw.cloudLong("version")).toInt()
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"旋转核对",
            System.currentTimeMillis(),version=version,status="completed",localOnly=true)
        val result=seed.decodeResult(raw)
        val job=seed.copy(brief=result.brief,resultVersion=version,resultStatus="completed")
        val staged="第一天慢一点，第二天加一个公园。"
        val waiting=seed.copy(key=UUID.randomUUID().toString(),remote="pln_"+"6".repeat(32),
            status="paused",progress="已暂停",localOnly=false)
        try{
            rule.runOnIdle{
                vm.cloud.publish(job.key,job)
                vm.cloud.selected=job.key;vm.cloud.detail=result
                vm.cloud.resources.accept(job,result)
                vm.go("规划进度")
            }
            waitTag("cloud:tab-guide")
            val index=result.blocks.indexOfFirst{it.kind==GuideType.HEADING && it.level==3}
            val tag="cloud:block-"+index
            check(index>0)
            node("cloud:detail").performScrollToIndex(blockIndex(result,index))
            node(tag).assertIsDisplayed()
            screenshot("rotate-guide-before")
            orientation(vm,true)
            waitTag(tag)
            node(tag).assertIsDisplayed()
            screenshot("rotate-guide-wide")
            val outline=node("cloud:outline").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val tabs=node("cloud:tab-guide").fetchSemanticsNode().boundsInRoot
            check(outline.center.y in tabs.top..tabs.bottom){"Landscape outline should share the tab row"}
            node("cloud:outline").performClick()
            waitTag("cloud:outline-panel")
            screenshot("rotate-guide-outline")
            orientation(vm,false)
            waitTag("cloud:outline-panel")
            androidx.test.espresso.Espresso.pressBack()
            rule.waitUntil(5_000){rule.onAllNodesWithTag("cloud:outline-panel").fetchSemanticsNodes().isEmpty()}
            waitTag(tag)
            node(tag).assertIsDisplayed()
            screenshot("rotate-guide-after")
            rule.runOnIdle{
                vm.cloud.publish(waiting.key,waiting)
                vm.cloud.selected=waiting.key;vm.cloud.detail=null
            }
            waitTag("cloud:detail")
            node("cloud:detail").performScrollToNode(hasTestTag("cloud:supplement"))
            val field=node("cloud:supplement").assertIsDisplayed()
            field.performTextInput(staged)
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            rule.waitForIdle()
            orientation(vm,true)
            rule.onNodeWithText(staged).performScrollTo().assertIsDisplayed()
            screenshot("rotate-supplement")
            orientation(vm,false)
            rule.activityRule.scenario.recreate()
            rule.onNodeWithText(staged).assertExists()
            rule.runOnIdle{
                check(vm.cloud.get(waiting.key)?.command==null && vm.cloud.pendingSupplement(waiting).value==staged)
                vm.cloud.publish(job.key,null);vm.cloud.publish(waiting.key,null);vm.cloud.selected=null
                vm.back()
                val file=File(context.cacheDir,"exports/along70/sample-a.jpg")
                check(file.length() in 1L..512_000L)
                val image=FileProvider.getUriForFile(context,context.packageName+".files",file)
                vm.studio.open(null,text="合并这两条笔记做一份泉州一日路线",fresh=true,photos=listOf(image),
                    notes=listOf(CloudNote("上午看古建。"),CloudNote("下午拍日落。")))
            }
            rule.waitUntil(20_000){vm.studio.ready && vm.studio.notes.size==2 && vm.screen=="助手"}
            val studio=vm.studio
            rule.runOnIdle{
                studio.ask()
                studio.cloudConsent=checkNotNull(studio.cloudConsent).copy(preferences="少走回头路")
            }
            waitTag("cloud:permission")
            val pick=node("cloud:switch:带上旅行偏好")
            pick.performScrollTo().assertIsOn().performClick()
            pick.assertIsOff()
            enable("遮住图片正中 20% 高度")
            val disclosure=rule.runOnIdle{checkNotNull(studio.disclosure)}
            val initial=disclosure.permissions.scope()
            enable("查公开资料与配图")
            enable("查实际道路")
            orientation(vm,true)
            waitTag("cloud:permission")
            node("cloud:switch:带上旅行偏好").performScrollTo().assertIsOff()
            screenshot("rotate-consent-wide")
            orientation(vm,false)
            rule.activityRule.scenario.recreate()
            waitTag("cloud:permission")
            node("cloud:switch:带上旅行偏好").performScrollTo().assertIsOff()
            node("cloud:switch:遮住图片正中 20% 高度").assertIsOn()
            node("cloud:switch:查公开资料与配图").assertIsOn()
            node("cloud:switch:查实际道路").assertIsOn()
            screenshot("rotate-consent-after")
            rule.runOnIdle{
                check(studio.disclosure===disclosure)
                check(studio.images.size==1 && studio.notes.size==2 && studio.mask)
                check(vm.cloud.history.map{it.key}==before && vm.cloud.preparing==null)
                studio.cloudConsent=null
                val now=PlannerPermissions(vm.context){}.scope()
                check(now==initial)
            }
        }finally{
            rule.runOnIdle{
                vm.studio.cancelSwitch();vm.studio.cloudConsent=null
                vm.cloud.publish(job.key,null);vm.cloud.publish(waiting.key,null)
            }
            rule.activityRule.scenario.onActivity{it.requestedOrientation=original}
        }
    }

    /** Drive lifecycle and the user-facing status views using synthetic
     * receipts. A real account or active enrollment is never accepted. */
    private fun states(vm:MainViewModel){
        check(!vm.studio.configured && !vm.cloud.authorized && !vm.cloud.privateMode)
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"泉州一日慢游",
            System.currentTimeMillis(),remote="pln_"+"7".repeat(32),status="running",
            version=1,progress="正在核对码头和游览时段",cursor=21,attempt=1,
            events=listOf(CloudEvent(21,System.currentTimeMillis()/1000,"route","正在核对码头和游览时段",1)))
        rule.runOnIdle{
            vm.cloud.publish(seed.key,seed)
            vm.cloud.selected=seed.key
            vm.go("规划进度")
        }
        try{
            waitTag("cloud:detail")
            rule.onNodeWithText("暂停").assertExists()
            screenshot("state-running")
            rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            rule.waitUntil(10_000){!CloudAlerts.visible}
            check(vm.cloud.get(seed.key)?.let{it.status=="running" && it.command==null}==true)
            rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            rule.waitUntil(20_000){CloudAlerts.visible}
            val lost=seed.disconnected(java.io.IOException())
            check(lost.afterReconnect(System.currentTimeMillis()))
            rule.runOnIdle{vm.cloud.publish(seed.key,lost)}
            check("连接已断开" in lost.failure)
            if(vm.cloud.connected)rule.onNodeWithText("连接已断开",substring=true).assertExists()
            else{
                rule.onNodeWithText(checkNotNull(lost.offlineMessage())).assertIsDisplayed()
                rule.onNodeWithText("连接已断开",substring=true).assertDoesNotExist()
            }
            screenshot("state-lost")
            val packets=listOf("pause_requested","paused","waiting","stopping","cancelled","unknown")
            for(state in packets){
                val job=lost.advanceCloud(buildJsonObject{
                    put("id",seed.remote);put("sessionId",seed.session);put("version",1);put("status",state)
                    put("inflight",state=="pause_requested" || state=="stopping")
                    put("progress",when(state){
                        "pause_requested"->"已阻止后续步骤，等待本轮返回"
                        "paused"->"已保留当前步骤，可以继续规划"
                        "waiting"->"需要你选择出发的码头"
                        "stopping"->"已停止新的规划步骤"
                        "cancelled"->"云端已确认停止"
                        else->"上游连接中断，未能确认计费结果"
                    })
                }).copy(unread=false)
                check(job.command==null && job.failure.isEmpty() && job.cursor==seed.cursor)
                rule.runOnIdle{vm.cloud.publish(seed.key,job)}
                rule.onAllNodesWithText(job.label).onFirst().assertExists()
                screenshot("state-"+state)
            }
            // A full guide can finish while the latest incremental plan
            // has exactly the same version and map digest. It still has
            // to replace the body and only then enable review.
            val plan=Json.parseToJsonElement("""{"tripName":"泉州一日慢游","days":[{"dayIndex":1,"city":"泉州",
                "items":[{"title":"开元寺","startTime":"09:00","durationMinutes":60}]}]}""").jsonObject
            val stamp=plan.planDigest().take(16)
            val done=seed.copy(status="completed",trip="offline-case",intent="revise",progress="成稿已完成",
                resultVersion=1,hasResult=true,resultStatus="completed",resultStamp=stamp,partialStamp=stamp)
            fun document(text:String)=done.decodeResult(buildJsonObject{
                put("plan",plan);put("version",1);put("digest",plan.planDigest());put("complete",true)
                put("guide",text)
            })
            val draft=document("上午先看古寺。")
            val staged=done.copy(resultStatus="running",brief=draft.brief)
            rule.runOnIdle{vm.cloud.publish(seed.key,staged);vm.cloud.detail=draft}
            waitTag("cloud:tab-guide")
            rule.onNodeWithText("此处是阶段稿",substring=true).assertIsDisplayed()
            rule.onNode(hasText("待取回") or hasContentDescription("待取回")).assertIsNotEnabled()
            screenshot("state-replacing")
            val final=document("在开元寺看双塔，预留一小时参观。")
            val confirmed=done.copy(brief=final.brief)
            rule.runOnIdle{
                check(staged.resultKey==confirmed.resultKey && confirmed.confirmedFinal)
                vm.cloud.publish(seed.key,confirmed)
                check(vm.cloud.detail==null)
                vm.cloud.detail=final
            }
            waitTag("cloud:tab-guide")
            rule.onNodeWithText("此处是阶段稿",substring=true).assertDoesNotExist()
            rule.onNodeWithText("上午先看古寺。").assertDoesNotExist()
            rule.onNodeWithText("在开元寺看双塔",substring=true).assertIsDisplayed()
            rule.onNode(hasText("查看差异") or hasContentDescription("查看差异")).assertIsEnabled()
            screenshot("state-final")
            // A missing target can only be saved separately with explicit
            // confirmation. Do not touch an existing fixture or submit.
            val missing=UUID.randomUUID().toString()
            val incoming=confirmed.copy(trip=null,intent="plan",imported=true,sensitive=true,
                appendTo=missing,approved=true)
            val prior=vm.studio.credit
            try{
                rule.runOnIdle{
                    vm.cloud.publish(seed.key,incoming)
                    vm.studio.credit=ParserType.ALONG
                    vm.cloud.draftJob=incoming
                    vm.draft=checkNotNull(final.draft)
                    vm.appendTo=missing;vm.picking=true;vm.go("导入预览")
                }
                waitTag("cloud:draft-destination")
                rule.onNodeWithText("原旅行已移除").assertIsDisplayed()
                if(rule.onAllNodesWithText("全选").fetchSemanticsNodes().isNotEmpty())
                    rule.onNodeWithText("全选").performClick()
                rule.onNodeWithText("另存为新旅行").assertIsEnabled().performClick()
                rule.onNodeWithText("另存为新旅行？").assertIsDisplayed()
                screenshot("state-missing")
                rule.onNodeWithText("返回核对").performClick()
                rule.onNodeWithText("清空选择").performClick()
                rule.onNodeWithText("另存为新旅行").assertIsNotEnabled()
                rule.activityRule.scenario.recreate()
                waitTag("cloud:draft-destination")
                rule.onNodeWithText("另存为新旅行").assertIsNotEnabled()
                rule.onNodeWithText("全选").performClick()
                rule.onNodeWithText("另存为新旅行").assertIsEnabled()
                val revised=incoming.copy(version=2,status="running",hasResult=false)
                rule.runOnIdle{vm.cloud.publish(seed.key,revised)}
                waitTag("cloud:draft-update")
                rule.onNodeWithText("另存为新旅行").assertIsNotEnabled()
                screenshot("state-locked-copy")
            }finally{
                rule.runOnIdle{
                    if(vm.screen=="导入预览")vm.back()
                    vm.cloud.publish(seed.key,confirmed);vm.cloud.detail=final;vm.studio.credit=prior
                }
            }
        }finally{
            rule.runOnIdle{vm.cloud.publish(seed.key,null);vm.cloud.selected=null;vm.back()}
        }
    }

    /** The UI exercise stops before consent. No model request or enrollment. */
    private fun attachments(vm:MainViewModel){
        val files=File(context.cacheDir,"exports/along70").apply{check(isDirectory || mkdirs())}
        val uris=listOf("sample-a.jpg","sample-b.jpg").map{name->
            val file=File(files,name)
            check(file.length() in 1L..512_000L)
            FileProvider.getUriForFile(context,context.packageName+".files",file)
        }
        val text="请合并两份资料，按顺路程度列出机位、餐食和避坑事项。"
        val images=runBlocking{prepareImages(context,uris+uris.first(),false,false,UUID.randomUUID().toString(),text)}
        check(images.slices.size>=2 && images.visualPixels>0)
        val longNote=(1..71).joinToString("\n"){index->
            "第"+index+"个备选点，上午从车站出发，保留候车时间和步行余量。"
        }+"\n最后一站需要预约。"
        val parcel=noteParcel(listOf(longNote,"先核对闭馆公告。雨天改看室内展览。"),uris)
        check(parcel.notes.size==2 && parcel.photos.size==2)
        val saved=vm.cloud.history.map{it.key}
        rule.runOnIdle{
            val inbox=ViewModelProvider(rule.activity)[NoteInbox::class.java]
            check(inbox.draft==null)
            inbox.add(parcel.copy(input=text))
        }
        waitTag("notes:review")
        screenshot("note-review")
        node("notes:next").performClick()
        rule.waitUntil(20_000){vm.studio.ready && vm.studio.notes.size==2 && vm.studio.images.size==2}
        waitTag("cloud:attachment:0")
        screenshot("note-compose")
        rule.onNodeWithText("挑拍照机位").performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle{check(vm.studio.input.startsWith(text) && "备选角度" in vm.studio.input)}
        node("cloud:attachment:0").performClick()
        waitTag("viewer-photo-0")
        screenshot("note-photo")
        rule.onNodeWithContentDescription("关闭图片").performClick()
        rule.onNodeWithText("核对 2 条资料").performClick()
        rule.onNodeWithText("查看全文",substring=true).performScrollTo().performClick()
        waitTag("cloud:full-note")
        node("cloud:full-note").performScrollToNode(hasText("最后一站需要预约",substring=true))
        node("cloud:full-note").performScrollToIndex(longNote.notePages().lastIndex)
        screenshot("note-text")
        rule.onNodeWithText("返回资料").performClick()
        rule.onNodeWithText("完成").performClick()
        rule.runOnIdle{
            check(!vm.cloud.privateMode)
            vm.studio.ask()
            check(vm.studio.cloudConsent?.sensitive==true)
        }
        waitTag("cloud:permission")
        screenshot("note-consent")
        node("cloud:switch:遮住图片正中 20% 高度").performScrollTo().performClick()
        node("cloud:mask-preview").performScrollTo().assertIsDisplayed()
        screenshot("note-mask")
        rule.runOnIdle{
            check(saved==vm.cloud.history.map{it.key} && vm.cloud.preparing==null)
            check(vm.studio.mask)
            vm.studio.mask=false
            vm.studio.cloudConsent=null
        }
        rule.onNodeWithContentDescription("移除第2张图片").performClick()
        rule.onNodeWithContentDescription("移除第1条资料").performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle{
            check(vm.studio.images.single()==uris.first())
            check(vm.studio.notes.single()==parcel.notes.last())
            check(saved==vm.cloud.history.map{it.key} && vm.cloud.preparing==null)
        }
        screenshot("note-edited")
        rule.runOnIdle{
            vm.studio.input="仅咨询，笔记里下雨怎么办？先别规划。"
            vm.studio.ask()
            check(vm.studio.materialQuestion?.texts?.size==1)
            check(vm.studio.cloudConsent==null && vm.studio.consent && !vm.studio.busy)
        }
        rule.onNodeWithText("只问这批资料").assertIsDisplayed()
        rule.onNodeWithText("本趟持续允许").assertDoesNotExist()
        screenshot("note-answer-only")
        rule.runOnIdle{
            vm.studio.cancelSwitch()
            check(vm.studio.notes.size==1 && vm.studio.images.size==1)
            check(saved==vm.cloud.history.map{it.key} && vm.cloud.preparing==null)
        }
    }
    /** Set Compose density only for this activity instance. The system
     * font size and the emulator's screen configuration stay untouched. */
    private fun largeReader(vm:MainViewModel){
        check(!vm.studio.configured && !vm.cloud.authorized)
        val width=androidx.compose.runtime.mutableIntStateOf(320)
        val pixels=context.resources.displayMetrics.widthPixels
        rule.runOnUiThread{
            rule.activity.setContent{
                val scale=pixels.toFloat()/width.intValue
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(scale,2f)
                ){
                    TripExecutorTheme{
                        androidx.compose.material3.Surface(Modifier.fillMaxSize().systemBarsPadding()){
                            CloudDetail(vm)
                        }
                    }
                }
            }
        }
        waitTag("cloud:tab-guide")
        val tabs=listOf("guide","map","sources","history").map{
            node("cloud:tab-"+it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        check(tabs.zipWithNext().all{(a,b)->a.right<=b.left+1f && a.width>0 && b.width>0})
        rule.onNodeWithContentDescription("编辑草稿").assertIsDisplayed().assertIsEnabled()
        screenshot("large-toolbar")
        node("cloud:detail").performScrollToNode(hasTestTag("cloud:guide-table"))
        screenshot("large-table")
        node("cloud:outline").performClick()
        waitTag("cloud:outline-panel")
        screenshot("large-outline")
        androidx.test.espresso.Espresso.pressBack()
        rule.waitUntil(5_000){rule.onAllNodesWithTag("cloud:outline-panel").fetchSemanticsNodes().isEmpty()}
        rule.runOnIdle{width.intValue=480}
        node("cloud:tab-sources").performClick()
        node("cloud:tab-history").assertIsDisplayed()
        screenshot("large-sources")
    }

    /** Optional rendering check with a synthetic public result supplied in
     * the test app cache. Never registers, submits or imports the sample. */
    private fun reader(vm:MainViewModel){
        val packet=cloudCodec.parseToJsonElement(File(folder,"reader-sample.json").readText()).jsonObject
        val version=checkNotNull(packet.cloudLong("version")).toInt()
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"公开攻略排版样本",
            System.currentTimeMillis(),version=version,status="completed",localOnly=true)
        val result=seed.decodeResult(packet)
        val job=seed.copy(brief=result.brief,resultVersion=version,resultStatus="completed")
        check(result.draft!=null && result.blocks.any{it.kind==GuideType.TABLE} && result.sources.isNotEmpty())
        rule.runOnIdle{
            vm.cloud.publish(job.key,job)
            vm.cloud.selected=job.key
            vm.cloud.detail=result
            vm.cloud.resources.accept(job,result)
            vm.go("规划进度")
        }
        try{
            waitTag("cloud:tab-guide")
            if(stage=="large"){largeReader(vm);return}
            screenshot("reader")
            node("cloud:detail").performScrollToNode(hasTestTag("cloud:guide-table"))
            screenshot("table")
            val wide=result.blocks.indexOfFirst{it.kind==GuideType.TABLE && it.table.firstOrNull().orEmpty().size>2}
            if(wide>0){
                node("cloud:detail").performScrollToIndex(blockIndex(result,wide))
                node("cloud:block-"+wide).assertIsDisplayed()
                screenshot("wide")
                node("cloud:block-"+wide).performTouchInput{swipeLeft()}
                screenshot("wide-scroll")
            }
            val anchor=result.blocks.indexOfFirst{it.kind==GuideType.HEADING && it.level==3}
            check(anchor>0)
            node("cloud:detail").performScrollToIndex(blockIndex(result,anchor))
            val section="cloud:block-"+anchor
            node(section).assertIsDisplayed()
            val position=node(section).fetchSemanticsNode().boundsInRoot.top
            screenshot("section")
            node("cloud:outline").performClick()
            screenshot("outline")
            androidx.test.espresso.Espresso.pressBack()
            // ModalBottomSheet uses a separate Android window. Its back
            // animation may still be active when Compose reports idle.
            rule.waitUntil(5_000){rule.onAllNodesWithTag("cloud:outline-panel").fetchSemanticsNodes().isEmpty()}
            rule.waitForIdle()
            screenshot("section-dismiss")
            node(section).assertIsDisplayed()
            node("cloud:tab-sources").performClick()
            screenshot("sources")
            val book=rule.runOnIdle{vm.cloud.reading(job.resultKey).offsets["GUIDE"]}
            Assert.assertEquals(blockIndex(result,anchor),book?.first)
            node("cloud:tab-map").performClick()
            waitTag("cloud:route-map")
            node("cloud:route-map").assertIsDisplayed().assertHeightIsAtLeast(200.dp)
            screenshot("reader-map")
            rule.onAllNodesWithText("D1 ",substring=true).onFirst().performClick()
            screenshot("reader-day")
            node("cloud:tab-history").performClick()
            screenshot("reader-history")
            Assert.assertEquals(book,rule.runOnIdle{vm.cloud.reading(job.resultKey).offsets["GUIDE"]})
            node("cloud:tab-guide").performClick()
            screenshot("return-section")
            node(section).assertIsDisplayed()
            Assert.assertEquals(position,node(section).fetchSemanticsNode().boundsInRoot.top,3f)
        }finally{
            rule.runOnIdle{vm.back();vm.cloud.resources.drop(job.key);vm.cloud.publish(job.key,null)}
        }
    }
    private fun enable(label:String){
        val control=node("cloud:switch:"+label)
        control.performScrollTo()
        if(control.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState] !=
            androidx.compose.ui.state.ToggleableState.On)control.performClick()
        control.assertIsOn()
    }

    private fun submit(vm:MainViewModel,revision:Boolean){
        val file=if(revision)"revision" else "receipt"
        if(evidence(file+".json").isFile && args.getString("along70Repeat")!="yes"){
            val existing=cached(vm,file)
            if(existing.active || existing.brief!=null)error("已有回执，不能自动重复创建")
        }
        val wording=if(revision)"第三天轻松点，酒店和返程别动" else query
        val known=vm.cloud.history.map{it.key}.toSet()
        if(revision){
            val saved=cached(vm,"receipt")
            val trip=requireNotNull(saved.adopted)
            rule.runOnIdle{vm.choose(trip)}
            rule.waitUntil(25_000){vm.book.value?.trip?.id==trip}
            rule.runOnIdle{vm.scope="全程";vm.studio.open(trip,fresh=true)}
            rule.waitUntil(25_000){vm.studio.ready}
        }else rule.runOnIdle{vm.newWish()}
        val target=if(revision)"ai:input" else "ai:destination"
        waitTag(target)
        node(target).assertIsDisplayed().performTextReplacement(wording)
        node(target).assertTextContains(wording)
        if(revision)rule.onNodeWithContentDescription("发送").assertIsEnabled().performClick()
        else node("ai:plan").assertContentDescriptionEquals("发送").assertIsEnabled().performClick()
        waitTag("cloud:permission")
        enable("查公开资料与配图")
        enable("查实际道路")
        screenshot(file+"-permission")
        rule.onNodeWithText("仅这次发送").performClick()
        rule.waitUntil(125_000){
            vm.cloud.history.any{it.key !in known && it.accepted && it.question.contains(wording)}
        }
        val job=vm.cloud.history.single{it.key !in known && it.accepted && it.question.contains(wording)}
        check(!job.legacy && job.routes && job.search)
        check(job.intent==if(revision)"revise" else "plan")
        receipt(file,job)
        if(job.status in setOf("queued","running")){
            waitTag("cloud:accepted")
            node("cloud:accepted").assertIsDisplayed()
        }
        screenshot(file+"-accepted")
    }

    private fun retrieve(vm:MainViewModel){
        val seed=cached(vm,"receipt")
        rule.waitUntil(120_000){vm.cloud.get(seed.key)?.confirmedFinal==true}
        val received=requireNotNull(vm.cloud.get(seed.key))
        check(received.brief?.guideOnly==false)
        if(vm.screen=="旅行" && received.unread){
            waitTag("cloud:home")
            screenshot("after-restart")
        }
        rule.runOnIdle{vm.cloud.open(received)}
        waitTag("cloud:detail")
        rule.waitUntil(25_000){vm.cloud.detail?.draft!=null}
        val result=requireNotNull(vm.cloud.detail)
        check(result.brief.digest==received.brief?.digest)
        check(result.guide.isNotBlank())
        check(result.draft?.days?.size==if(scenario=="hainan")7 else 3)
        waitTag("cloud:tab-guide")
        screenshot("result")
        if(result.blocks.any{it.kind==GuideType.TABLE}){
            node("cloud:detail").performScrollToNode(hasTestTag("cloud:guide-table"))
            screenshot("result-table")
        }
        if(result.sources.isNotEmpty()){
            node("cloud:tab-sources").performClick()
            screenshot("result-sources")
        }
        node("cloud:tab-map").performClick()
        node("cloud:detail").performScrollToNode(hasText("全程"))
        node("cloud:route-map").assertIsDisplayed().assertHeightIsAtLeast(200.dp)
        screenshot("map")
        if(result.brief.pictures>0){
            rule.waitUntil(105_000){
                vm.cloud.resources.photos[seed.key]?.isNotEmpty()==true &&
                    vm.cloud.resources.loading[seed.key]!=true
            }
            val photos=vm.cloud.resources.photos[seed.key].orEmpty()
            check(photos.isNotEmpty()){"没有通过许可和内容校验的本机配图"}
            node("cloud:detail").performScrollToNode(hasTestTag("guide-photos"))
            val first=photos.first()
            rule.waitUntil(12_000){rule.onAllNodesWithContentDescription(first.label).fetchSemanticsNodes().isNotEmpty()}
            screenshot("photos")
            rule.onAllNodesWithContentDescription(first.label).onFirst().performClick()
            waitTag("viewer-photo-0")
            screenshot("photo-open")
            androidx.test.espresso.Espresso.pressBack()
        }
        rule.runOnIdle{vm.cloud.preview(received)}
        waitTag("draft-stops")
        screenshot("editable")
        node("draft-stops").performScrollToIndex(0)
        val first=requireNotNull(vm.draft).days.first().items.first()
        // Shared station photos can add an artist and licence after the
        // title. Scope the tap to this station and verify the full editor text.
        val station=hasAnyAncestor(hasTestTag("station:0"))
        val button=station and hasContentDescription(first.title,substring=true) and hasClickAction()
        rule.waitUntil(8_000){rule.onAllNodes(button).fetchSemanticsNodes().isNotEmpty()}
        rule.onNode(button)
            .performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithText("编辑地点").assertIsDisplayed()
        rule.onNode(hasSetTextAction() and hasText(first.title)).assertExists()
        screenshot("edit-station")
        rule.onNodeWithText("取消").performClick()
        receipt("retrieved",received)
    }

    private fun adopt(vm:MainViewModel){
        val seed=cached(vm,"receipt")
        check(seed.adopted==null && seed.brief?.guideOnly==false && seed.confirmedFinal)
        rule.runOnIdle{vm.cloud.preview(seed)}
        waitTag("draft-stops")
        rule.onNodeWithText("保存行程").performClick()
        rule.waitUntil(45_000){vm.screen=="日程" && vm.cloud.get(seed.key)?.adopted!=null}
        val adopted=requireNotNull(vm.cloud.get(seed.key))
        val id=requireNotNull(adopted.adopted)
        val book=runBlocking{vm.store.read(id)}
        check(book.days.isNotEmpty() && book.route.isNotEmpty())
        val locked=book.items.filter{it.cloudLocked() || it.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)}
        val frozen=buildJsonObject{
            locked.forEach{put(it.id,it.row().planDigest())}
        }
        saveRecord("locked",frozen)
        screenshot("saved")
        receipt("adopted",adopted)
    }

    private fun Book.contentDigest()=buildJsonObject{
        put("trip",JsonObject(trip.row()-"updatedAt"))
        put("days",JsonObject(days.associate{it.id to JsonObject(it.row()-"updatedAt")}))
        put("items",JsonObject(items.associate{it.id to JsonObject(it.row()-"updatedAt")}))
        put("checks",JsonObject(checks.associate{it.id to JsonObject(it.row()-"updatedAt")}))
    }.planDigest()

    private fun checkLocked(book:Book){
        val constraints=Json.parseToJsonElement(evidence("locked.json").readText()).jsonObject
        for((id,digest) in constraints){
            check(book.stop(id)?.row()?.planDigest()==digest.jsonPrimitive.content){"受保护站点发生变化"}
        }
    }

    private fun revision(vm:MainViewModel){
        val job=cached(vm,"revision")
        rule.waitUntil(180_000){vm.cloud.get(job.key)?.confirmedFinal==true}
        val current=requireNotNull(vm.cloud.get(job.key))
        check(current.trip==cached(vm,"receipt").adopted)
        rule.runOnIdle{vm.cloud.open(current)}
        waitTag("cloud:tab-guide")
        rule.waitUntil(25_000){vm.cloud.detail?.brief?.digest==current.brief?.digest}
        rule.onNodeWithText("正在取回",substring=true).assertDoesNotExist()
        screenshot("revised")
        val trip=requireNotNull(current.trip)
        val book=runBlocking{vm.store.read(trip)}
        checkLocked(book)
        if(stage=="applyRevision")check(current.revisionId==null)
        if(current.revisionId==null){
            rule.runOnIdle{vm.cloud.preview(current)}
            rule.waitUntil(25_000){vm.screen=="变更预览"}
            waitTag("cloud:diff")
            screenshot("difference")
        }
        receipt("checked",current)
        if(stage!="applyRevision")return
        val review=requireNotNull(vm.review)
        val pool=review.changes.filter{it.movesToPool()}
        check(review.ai && !review.readOnly && review.coupled && pool.isNotEmpty()){"没有可确认的整组待安排改动"}
        check(review.changes.none{it.after==null})
        check(review.book.contentDigest()==book.contentDigest())
        val prediction=book.withChanges(review.changes)
        checkLocked(prediction)
        check((prediction.issues()-book.issues().toSet()).isEmpty())
        saveRecord("beforeRevision",buildJsonObject{
            put("id",current.remote);put("digest",book.contentDigest());put("moves",pool.size)
        })
        pool.forEach{delta->
            val tag=hasTestTag("cloud:change:"+delta.id)
            node("cloud:diff").performScrollToNode(tag)
            rule.onNode(hasText("移到待安排") and hasAnyAncestor(tag),useUnmergedTree=true)
                .performScrollTo().assertIsDisplayed()
        }
        screenshot("pool-preview")
        rule.onNodeWithText("确认调整").assertIsEnabled().performClick()
        rule.waitUntil(35_000){!vm.saving && vm.cloud.get(job.key)?.revisionId!=null}
        val actual=runBlocking{vm.store.read(trip)}
        checkLocked(actual)
        check(actual.contentDigest()==prediction.contentDigest())
        check(actual.items.map{it.id}.containsAll(book.items.map{it.id}))
        pool.forEach{delta->
            val before=requireNotNull(book.stop(delta.id))
            val after=requireNotNull(actual.stop(delta.id))
            check(after.poolState==PoolState.TRIP_POOL && after.dayId==null && after.startLocalTime==null)
            check(before.title==after.title && before.notes==after.notes && before.photoUri==after.photoUri)
        }
        awaitBook(vm,actual)
        screenshot("applied")
        receipt("applied",requireNotNull(vm.cloud.get(job.key)))
    }

    private fun awaitBook(vm:MainViewModel,expected:Book){
        val digest=expected.contentDigest()
        rule.waitUntil(25_000){vm.book.value?.contentDigest()==digest}
        rule.waitForIdle()
        android.os.SystemClock.sleep(400)
    }

    private fun undo(vm:MainViewModel){
        val job=cached(vm,"revision")
        check(job.revisionId!=null)
        val record=Json.parseToJsonElement(evidence("beforeRevision.json").readText()).jsonObject
        check(job.remote==record.cloudString("id"))
        rule.runOnIdle{vm.cloud.undoChange(job)}
        rule.waitUntil(25_000){vm.cloud.get(job.key)?.decision=="已撤销"}
        val restored=runBlocking{vm.store.read(requireNotNull(job.trip))}
        checkLocked(restored)
        check(restored.contentDigest()==record.cloudString("digest")){"撤销时行程内容未完整恢复"}
        awaitBook(vm,restored)
        screenshot("undone")
        receipt("undone",requireNotNull(vm.cloud.get(job.key)))
    }

    private fun legacy(){
        val suffix=UUID.randomUUID().toString()
        val preferences=context.getSharedPreferences("test70-"+suffix,0)
        val wrapper=object:ContextWrapper(context){
            override fun getSharedPreferences(name:String?,mode:Int):SharedPreferences{
                check(name=="cloud-plans-v1");return preferences
            }
        }
        val dir=File(context.cacheDir,"migration-"+suffix)
        val aes=KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
        val old="tsk_"+"1".repeat(32)
        val pending="tsk_"+"2".repeat(32)
        val legacyPlan="""{"tripName":"旧版泉州行程","days":[{"dayIndex":1,"city":"泉州","items":[{"title":"开元寺","startTime":"09:00","durationMinutes":60}]}]}"""
        try{
            check(preferences.edit().putString("history",old).putBoolean("unread",true)
                .putString("result_"+old,legacyPlan).putString("state","running").putString("id",pending)
                .putString("idem",suffix).putLong("cursor",19).putLong("submitted",System.currentTimeMillis()).commit())
            val vault=CloudVault.at(dir,aes)
            check(CloudVault.migrate(wrapper,"synthetic-owner",vault))
            check(preferences.all.isEmpty())
            val recovered=CloudVault.at(dir,aes)
            check(recovered.list().size==2)
            val entry=recovered.list().single{it.remote==old}
            check(entry.legacy && entry.unread && entry.localOnly)
            val offline=CloudSync(recovered,CloudTransport{_,_->error("不得连接线上服务")})
            val result=runBlocking{offline.read(entry)}
            check(result.draft?.tripName=="旧版泉州行程")
            val active=recovered.list().single{it.remote==pending}
            check(active.cursor==19L && active.legacy && active.active)
            check(active.pollRequest().path=="/tasks/"+pending+"/events?after=19")
            check(!CloudVault.migrate(wrapper,"other-owner",recovered))
        }finally{
            context.deleteSharedPreferences("test70-"+suffix)
            dir.listFiles().orEmpty().filter{it.isFile}.forEach{it.delete()}
            dir.delete()
        }
    }
}

