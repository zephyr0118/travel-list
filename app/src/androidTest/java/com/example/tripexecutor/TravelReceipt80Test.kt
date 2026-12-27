package com.example.tripexecutor

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import java.io.File
import java.util.UUID

/** Only for synthetic, publicly named journeys on a disposable emulator.
 * No session identifiers or provider keys are accepted by this harness. */
class TravelReceipt80Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val args get()=InstrumentationRegistry.getArguments()

    @Test fun journey(){
        Assume.assumeTrue(args.getString("receipt80")=="yes")
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug") && Build.MODEL.contains("sdk",true))
        val vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        val sentinel="offline-travel-receipt-test"
        check(vm.keys.get("ALONG").let{it.isNullOrEmpty() || it==sentinel})
        val f=File(ctx.filesDir,"receipt80.json")
        check(f.isFile && f.length() in 10..8_388_608)
        val packet=cloudCodec.parseToJsonElement(f.readText()).jsonObject
        val number=packet.cloudLong("version")!!.toInt()
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"路程验收",
            System.currentTimeMillis(),version=number,status="completed",localOnly=true,hasResult=true)
        val result=seed.decodeResult(packet)
        val draft=checkNotNull(result.draft)
        val source=packet.getValue("plan").jsonObject.cloudRows()
        val preview=draft.cloudMap(ParserType.ALONG.name)
        val bundle=result.bundle(seed)
        val expected=source.mapNotNull{(it["route"] as? JsonObject)?.takeIf{r->r.cloudString("status")=="routed"}}
        val legs=bundle.stations.values.mapNotNull{it.route}
        val bad=expected.filter{r->legs.none{it.proof?.id==r.cloudString("legId") &&
            it.line.distanceMeters.toLong()==r.cloudLong("distanceM") &&
            it.line.durationMinutes.toLong()==r.cloudLong("durationMinutes")}}
        check(bad.isEmpty()){"Lost roads "+bad.map{listOf(it.cloudString("mode"),it.cloudString("provider"),it.cloudLong("distanceM"),it.cloudString("legId"))}}
        val visits=preview.route
        check(visits.size==source.size)
        for((i,row) in visits.withIndex()){
            val raw=source[i]
            if(raw.cloudBool("fixedDeparture")==true){
                check(row.protected() && row.startLocalTime==raw.cloudString("startTime") &&
                    row.gate?.toLong()==raw.cloudLong("gate") && row.needsPin() && row.face()!=StopFace.NOTE)
                if(raw.cloudBool("purchased")==true)check(row.purchased==true)
            }
            val station=bundle.stations[preview.day(row.dayId)!!.dayIndex to row.id.substringAfterLast('-').toInt()]
            if(station?.route!=null)check(station.route!!.matches(preview,row)){"Receipt detached at row $i"}
        }
        val vault=CloudVault.create(ctx,CloudVault.owner(sentinel))
        val old=vault.list().firstOrNull{it.brief?.digest==result.brief.digest && it.adoptedCurrent}
        val book=runBlocking{
            val trip=old?.adopted ?: vm.repo.importItinerary(draft,source=ParserType.ALONG.name)
            vm.store.read(trip)
        }
        val job=old ?: seed.copy(resultVersion=number,brief=result.brief,resultStatus="completed")
            .withAdoption(book.trip.id,"已保存到旅行")
        if(old==null){
            vault.stageResult(job,packet)
            vm.keys.put("ALONG",sentinel)
        }
        val restored=job.decodeResult(vault.readResult(job),stored=true)
        check(restored.brief.digest==result.brief.digest)
        rule.runOnIdle{
            vm.cloud.publish(job.key,job)
            vm.cloud.resources.accept(job,restored)
            vm.choose(book.trip.id);vm.select(book.days.first().id);vm.go("日程",true)
        }
        rule.waitUntil(25_000){vm.book.value?.trip?.id==book.trip.id}
        rule.waitUntil(25_000){
            book.route.zipWithNext().count{(a,b)->vm.cloud.resources.measured(a,b)!=null}==legs.size
        }
        val stream=rule.onNodeWithTag("journey-stream").assertIsDisplayed()
        val proofRows=buildJsonArray{
            book.days.forEach{day->
                val rows=book.on(day.id)
                rows.zipWithNext().forEachIndexed { index,(a,b)->
                    val leg=rule.runOnIdle{vm.cloud.resources.measured(a,b)} ?: return@forEachIndexed
                    val id=leg.proof?.id
                    val raw=source[book.route.indexOf(b)].getValue("route").jsonObject
                    val line=leg.line
                    check(id==raw.cloudString("legId") && line.distanceMeters.toLong()==raw.cloudLong("distanceM") &&
                        line.durationMinutes.toLong()==raw.cloudLong("durationMinutes"))
                    if (id!=null) {
                        check(leg.proof!!.seconds.toLong()==raw.cloudLong("durationSeconds"))
                        check(leg.proof!!.parts.size==raw.cloudList("segments").size || leg.key.mode!="公交")
                    }
                    val checked=old!=null && args.getString("legProof80")=="yes"
                    if(checked){
                        rule.runOnIdle { if(vm.dayId!=day.id) vm.select(day.id) }
                        rule.waitForIdle()
                        val target=hasTestTag("leg:"+b.id)
                        stream.performScrollToNode(target)
                        val row=rule.onNode(target).performScrollTo().assertIsDisplayed()
                        rule.uncoverStation(row)
                        row.performClick()
                        rule.waitUntil(8_000){rule.onNodeWithText("交通信息").isDisplayed()}
                        val choice=rule.onNodeWithTag("leg-mode-"+leg.key.mode)
                        val distance=legDistanceText(line.distanceMeters).replace(" ","")
                        choice.performScrollTo().assertIsDisplayed().assertIsSelected().assertTextContains(distance,substring=true)
                        rule.onNodeWithText("看路线").performClick()
                        if(id!=null){
                            val proof=checkNotNull(leg.proof)
                            proof.parts.forEachIndexed { n,part->
                                val step=hasTestTag("leg:step-"+n)
                                rule.onNode(step).performScrollTo().assertIsDisplayed()
                                listOfNotNull(part.line,part.direction,part.on,part.off,part.entrance,part.exit).forEach{value->
                                    rule.onAllNodes(hasAnyAncestor(step) and hasText(value,substring=true)).onFirst()
                                        .performScrollTo().assertIsDisplayed()
                                }
                            }
                            val origin=hasAnyAncestor(hasTestTag("leg:proof")) and
                                hasText("当地时间查询",substring=true) and !hasText("报价来源",substring=true)
                            rule.onNode(origin).performScrollTo().assertIsDisplayed().assertTextContains(line.source,substring=true)
                        }
                        if(line.points.size>=2){
                            val caption=leg.key.mode+" "+legDistanceText(line.distanceMeters)+"，约 "+line.durationMinutes+" 分钟"
                            rule.onNodeWithTag("route-card").performScrollTo().assertIsDisplayed()
                                .assert(hasContentDescription(caption)).performClick()
                            val full=rule.onNodeWithTag("route-full")
                            rule.waitUntil(8_000){full.isDisplayed()}
                            full.assert(hasContentDescription(caption))
                            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                            rule.waitUntil(8_000){!full.isDisplayed()}
                        }
                        rule.onNodeWithContentDescription("关闭交通信息").performClick()
                        rule.waitUntil(8_000){stream.isDisplayed() && !rule.onNodeWithText("交通信息").isDisplayed()}
                    }
                    add(buildJsonObject{
                        if(id!=null)put("legId",id) else {put("dayIndex",day.dayIndex);put("itemIndex",index+2)}
                        put("persisted",true)
                        if(old!=null)put("reopened",true)
                        put("distanceM",line.distanceMeters);put("durationMinutes",line.durationMinutes)
                        raw.cloudString("provider")?.let{put("provider",it)}
                        raw.cloudString("mode")?.let{put("mode",it)}
                        if(checked){
                            put("displayed",true)
                            if(line.points.size>=2)put("map",true)
                        }
                    })
                }
            }
        }
        check(proofRows.size==legs.size)
        val report=buildJsonObject{
            put("platform","android");put("digest",checkNotNull(result.brief.digest));put("legs",proofRows)
            put("stops",book.route.size);put("routed",legs.size)
            put("walking",legs.count{it.key.mode=="步行"});put("transit",legs.count{it.key.mode=="公交"})
            put("locked",book.route.count{it.protected()});put("reopened",old!=null)
            put("pieces",legs.sumOf{it.proof?.parts?.size ?: 0})
        }
        File(ctx.filesDir,"proof80.json").writeText(report.toString())
    }
}
