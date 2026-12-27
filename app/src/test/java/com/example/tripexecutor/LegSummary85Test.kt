package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LegSummary85Test {
    private fun ride(mode:String,line:String?=null)=LegPart(mode,200,30,line,null,null,null,null,emptyList())

    @Test fun walkingTransfersDoNotEraseTheMainRide(){
        val walk=ride("walk")
        val bus=ride("bus","109路")
        val subway=ride("metro","地铁4号线大兴线")
        assertEquals("公共交通",emptyList<LegPart>().rideLabel())
        assertEquals("公共交通",listOf(walk).rideLabel())
        assertEquals("地铁 4 号线",listOf(walk,subway,walk).rideLabel())
        assertEquals("公交 109路",listOf(walk,bus).rideLabel())
        assertEquals("公交转地铁",listOf(walk,bus,walk,subway,walk).rideLabel())
        assertEquals("地铁转公交",listOf(subway,walk,bus).rideLabel())
        assertEquals("地铁",listOf(subway,walk,ride("metro","地铁8号线")).rideLabel())
        assertEquals("地铁",listOf(subway).rideLabel(false))
        assertEquals("公交",initialLegSelection(null,"公交"))
        assertNull(initialLegSelection(null,"地铁 4 号线"))
    }

    @Test fun independentTravelAndAppointmentClocks(){
        val book=testJob().copy(version=1,status="completed").decodeResult(testResult()).draft!!.cloudMap("ALONG")
        val a=book.items[0]
        val b=book.items[1].copy(startLocalTime="10:45",sourceType="ALONG｜抵达步行",approach=18)
        assertEquals(45L,book.gapTo(a,b))
        val view=book.connectionView(a,b)
        assertEquals("步行 · 用时待核",book.legTiming(a,b).caption(view,false,a,b))
        val live=book.connectionView(a,b,"步行",600,8)
        val timing=book.legTiming(a,b,8)
        assertEquals("步行 · 约 8 分钟 · 600 米",timing.caption(live,true,a,b))
        assertEquals("步行 · 约 8 分钟",timing.caption(live,true,a,b,showDistance=false))
        val old=timing.caption(live,true,a,b,checkedAt=1798379000123L,expired=true)
        assertTrue(old,"参考" in old && ":" in old && "45 分钟" !in old)
        val late=b.copy(startLocalTime="10:04")
        val conflict=book.legTiming(a,late,8).caption(book.connectionView(a,late,"步行",600,8),true,a,late)
        assertEquals("步行 · 约 8 分钟 · 缺 4 分钟",conflict)
        val taxi=b.copy(sourceType="ALONG｜抵达打车")
        val label=timing.caption(book.connectionView(a,taxi,"驾车",3200,8),true,a,taxi)
        assertTrue(label,"打车" in label && "按驾车估算" in label && "不含等车" in label)
        assertEquals("公共交通 · 约 8 分钟",timing.caption(book.connectionView(a,b,"公交",600,8),true,a,b))
    }

    @Test fun theMapTimeAndItsExtraAllowanceAreNotChargedTwice(){
        val sample=testJob().copy(version=1,status="completed").decodeResult(testResult()).draft!!.cloudMap("ALONG")
        val visit="c".repeat(64)
        val from=sample.items[0].copy(travelEvidence=StationSources(emptyList(),cloudVisit=visit).stored())
        val to=sample.items[1].copy(startLocalTime="10:45",sourceType="ALONG",approach=15,extraMinutes=5,
            travelEvidence=StationSources(emptyList(),cloudVisit="b".repeat(64),incomingReceipt="a".repeat(64),
                connectionClock=ConnectionClock("步行",visit,null,211)).stored())
        val book=sample.copy(items=listOf(from,to))
        val timing=book.legTiming(from,to,4)
        assertEquals(15,book.plannedApproach(to))
        assertEquals(4L,timing.travel)
        assertEquals(16L,timing.reserve)
        assertEquals(25L,timing.spare)
        assertEquals(4,book.plannedApproach(to.copy(approach=null)))
        assertEquals(4,book.plannedApproach(to.copy(approach=2)))
        assertEquals(11,book.plannedApproach(to.copy(approach=11,sourceType="ALONG｜抵达打车")))
        assertNull(book.copy(items=listOf(from.copy(travelEvidence=null),to)).plannedApproach(to))
    }

    // Reuse the final 8.0 enhanced cohort only. No planner or route API runs here.
    @Test fun signedOffLegsStayBoundToTheSameTwoVisits(){
        val folder=System.getenv("ALONG_SYNTHETIC_RECEIPTS")?.let(::File) ?: return
        val cohort=folder.listFiles().orEmpty().filter{it.name.matches(Regex("enh08-[BGNSJMRX][.]json|enh04-F[.]json"))}
        if(cohort.isEmpty())return
        assertEquals(9,cohort.size)
        val failures=mutableListOf<String>()
        var total=0
        for(file in cohort){
            val raw=cloudCodec.parseToJsonElement(file.readText()).jsonObject
            val job=testJob().copy(version=raw.cloudLong("version")!!.toInt(),status="completed",
                remote=testPlanId,hasResult=true)
            val result=job.decodeResult(raw)
            val preview=checkNotNull(result.draft).cloudMap("ALONG")
            val adopted=Book(preview.trip.copy(id="local"),
                preview.days.map{it.copy(id="new-"+it.id,tripId="local")},
                preview.items.map{it.copy(id="new-"+it.id,dayId="new-"+it.dayId,tripId="local")})
            val cold=adopted.copy(items=adopted.items.map{planJson.decodeFromJsonElement<ItemEntity>(it.row())})
            val bundle=result.bundle(job)
            val expected=result.plan.cloudRows().mapNotNull{it["route"] as? JsonObject}
                .filter{it.cloudString("status")=="routed" && it.containsKey("legId")}
            total+=expected.size
            for((state,book) in listOf("preview" to preview,"adopted" to adopted,"cold" to cold)){
                for(r in expected){
                    val id=r.cloudString("legId")
                    val why=runCatching{
                        val link=checkNotNull(bundle.segments[r.planDigest()]){"link"}
                        val to=checkNotNull(book.items.singleOrNull{it.stationSources()?.incomingReceipt==link.stamp}){"saved leg"}
                        val from=checkNotNull(book.departureFor(to)){"previous"}
                        val selected=checkNotNull(link.display(from,to,book,emptyList())){"endpoints or zone"}
                        val route=checkNotNull(selected.current){"no selection"}
                        val evidence=route.evidence()
                        val proof=checkNotNull(route.proof)
                        check(proof.id==id && evidence.durationMinutes.toLong()==r.cloudLong("durationMinutes"))
                        val view=book.connectionView(from,to,evidence.mode,evidence.distanceMeters,evidence.durationMinutes)
                        val label=book.legTiming(from,to,evidence.durationMinutes).caption(view,true,from,to,proof)
                        check("间隔" !in label && "待核" !in label && "约 " in label){"caption "+label}
                        if(file.name=="enh08-B.json" && r.cloudString("mode")=="transit")
                            check("公交转地铁 · 约 40 分钟" in label){label}
                        if(evidence.mode=="公交"){
                            val changed=from.copy(durationMinutes=(from.durationMinutes ?: 0)+120)
                            check(link.display(changed,to,book.copy(items=book.items.map{if(it==from)changed else it}),emptyList())?.current==null){"stale"}
                        }
                    }.exceptionOrNull()
                    if(why!=null)failures.add(file.nameWithoutExtension+" "+id+" "+state+" "+why.message)
                }
            }
        }
        assertEquals(22,total)
        assertTrue(failures.joinToString(),failures.isEmpty())
    }
}
