package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Exercise the 7.0 encrypted edit-file format after an 8.0 upgrade.
 * No request, enrolment or device account is needed. */
class SegmentUpgrade80Test {
    @get:Rule val directory=TemporaryFolder()
    private val job=testJob().copy(remote=testPlanId,status="completed",version=1,hasResult=true)
    private val now=System.currentTimeMillis()/1000
    private val line=Json.parseToJsonElement("[[39.9,116.39],[39.91,116.39]]")
    private fun JsonObject.with(key:String,value:JsonElement)=JsonObject(this+(key to value))

    private fun plan(firstShape:JsonElement=line,legacy:Boolean=false)=buildJsonObject{
        put("tripName","两次到站");put("startDate","2027-04-27")
        put("timezone","Asia/Shanghai");put("currency","CNY")
        put("days",buildJsonArray{
            for(d in 1..2){
                val date="2027-04-"+(26+d)
                fun place(i:Int)=buildJsonObject{
                    put("id","n"+i);put("name",if(i==1)"演练公园北门" else "演练火车站")
                    put("city","北京");put("source","公开地图")
                    put("role",if(i==1)"ENTRANCE" else "STATION")
                    put("lat",if(i==1)39.90 else 39.91);put("lon",116.39)
                    put("confidence","high");put("crs","WGS84")
                }
                val from=place(1)
                val to=place(2)
                val path=buildJsonObject{
                    put("status","routed");put("mode","walk");put("crs","WGS84");put("checkedAt",now)
                    put("distanceM",1120);put("durationMinutes",10);put("hint","从北门步行至火车站")
                    if(legacy){
                        put("geometry",line);put("code","osm_graph");put("source","© OpenStreetMap contributors")
                    }else{
                        put("provider","amap");put("source","高德地图");put("sourceCrs","GCJ02")
                        put("evidence","network_estimate");put("durationSeconds",600);put("validUntil",now+600)
                        put("timezoneId","Asia/Shanghai");put("legId","leg_"+d.toString().repeat(22))
                        put("previousId","start-"+d);put("nextId","end-"+d)
                        put("origin",from);put("destination",to);put("fromPointId","n1");put("toPointId","n2")
                        put("departureAt",date+"T09:30+08:00");put("arrivalAt",date+"T09:40+08:00")
                        put("roadGeometry",if(d==1)firstShape else line)
                    }
                }
                add(buildJsonObject{
                    put("dayIndex",d);put("date",date);put("city","北京")
                    put("items",buildJsonArray{
                        add(buildJsonObject{
                            put("id","start-"+d);put("title","演练公园北门");put("type","SIGHTSEEING")
                            put("address","演练公园北侧");put("point",from);put("startTime","09:00")
                            put("durationMinutes",30)
                        })
                        add(buildJsonObject{
                            put("id","end-"+d);put("title","演练火车站");put("type","BUFFER")
                            put("address","演练广场");put("startTime","11:00");put("durationMinutes",10)
                            put("subtype","rail");put("gate",40);put("locked",true)
                            if(!legacy){put("fixedDeparture",true);put("purchased",true)}
                            put("point",to);put("route",path)
                        })
                    })
                })
            }
        })
    }

    private fun read(plan:JsonObject=plan()):CloudResult{
        val decoded=job.decodeResult(testResult(plan))
        checkNotNull(decoded.draft){decoded.notices.joinToString()}
        return decoded
    }

    private fun CloudResult.changeFirstDay(change:(Int,ParsedItem)->ParsedItem):CloudResult{
        val data=requireNotNull(draft)
        val day=data.days.first()
        return restoreEdited(data.copy(days=listOf(day.copy(items=day.items.mapIndexed(change)))+data.days.drop(1))
            .editedPayload())
    }

    @Test fun cityScriptVariantsKeepTheOriginalPointAndAdjacentReceiptOnlyForTheSameArea(){
        val source=plan()
        val rows=source.cloudList("days")
        val first=rows.first().jsonObject
        val data=first.cloudList("items")
        val start=data.first().jsonObject
        val end=data.last().jsonObject
        val point=start.getValue("point").jsonObject.with("city",JsonPrimitive("臺北"))
            .with("country",JsonPrimitive("TW")).with("district",JsonPrimitive("中正區"))
        val stop=ParsedItem("演练公园北门",city="台北市")
        assertEquals("台北市",point.receiptPoint(stop,"台北")?.city)
        assertNull(point.receiptPoint(stop,"台北",buildJsonObject{put("countryCode","JP")}))
        assertNull(point.receiptPoint(stop.copy(city="台北县"),"台北"))
        assertNull(point.receiptPoint(stop.copy(city="台-北"),"台北"))
        assertNull(point.receiptPoint(stop.copy(city="新北"),"台北"))
        assertFalse("東京都".sameReceiptArea("東京"))
        // The host city and the adjacent OSM point use different scripts.
        val pin=start.getValue("point").jsonObject.with("city",JsonPrimitive("東京"))
        val station=end.getValue("point").jsonObject.with("city",JsonPrimitive("东京"))
        val route=end.getValue("route").jsonObject.with("origin",pin).with("destination",station)
        val day=first.with("city",JsonPrimitive("东京")).with("items",JsonArray(listOf(
            start.with("point",pin),end.with("point",station).with("route",route))))
        val result=read(source.with("days",JsonArray(listOf(day)+rows.drop(1))))
        val parsed=requireNotNull(result.draft).days.first().items.first()
        assertEquals("东京",parsed.atlasPoint?.city)
        assertNotNull(result.bundle(job).stations[1 to 1]?.route?.proof)
    }

    @Test fun offlineReopenAfterLocalNotesEditPreservesOnlyServerBoundTicketsAndReceipts()=runBlocking{
        val usage=buildJsonObject{
            put("input",80);put("output",20);put("total",100);put("cached",30);put("unknown",0)
            put("calls",JsonArray(emptyList()))
            put("dispatch",buildJsonObject{put("edges",JsonArray(emptyList()));put("externalBalance",JsonNull)})
        }
        val wire=testResult(plan()).with("usage",usage)
        val original=job.decodeResult(wire)
        val updated=original.changeFirstDay{_,item-> item.copy(notes="记得带伞")}
        val raw=requireNotNull(updated.draft).editedPayload()
        assertFalse(raw.contains("incomingReceipt") || raw.contains("cloudVisit") || raw.contains("confirmedTicket"))
        val expected=job.copy(brief=original.brief,resultStatus="completed",resultVersion=1,
            editedVersion=1,resultStamp=original.brief.digest.take(16))
        val key=SecretKeySpec(ByteArray(32){13},"AES")
        fun disk()=CloudVault.at(directory.root,key)
        disk().apply{stageResult(expected,wire);keepEdits(expected,raw)}
        val vault=disk()
        val loaded=vault.list().single()
        val sync=CloudSync(vault,CloudTransport{_,_->error("offline preview must never request a plan")})
        val restored=sync.read(loaded)
        assertTrue(loaded.confirmedFinal)
        assertFalse(loaded.needsSync)
        assertEquals(100L,restored.brief.meter?.total)
        assertEquals(50L,restored.brief.meter?.uncached)
        assertNull(restored.brief.meter?.charge)
        assertEquals("记得带伞",restored.draft!!.days[0].items[0].notes)
        val preview=restored.draft!!.cloudMap("ALONG")
        val accepted=loaded.withAdoption("trip-80","已保存到旅行")
        val bundle=restored.bundle(accepted)
        val book=preview.copy(trip=preview.trip.copy(id="trip-80"),
            days=preview.days.map{it.copy(tripId="trip-80")},items=preview.items.map{it.copy(tripId="trip-80")})
        assertEquals(2,bundle.segments.size)
        val proofs=book.days.map{day->
            val (a,b)=book.on(day.id)
            val receipt=requireNotNull(b.stationSources()?.incomingReceipt)
            val hit=requireNotNull(bundle.segments[receipt]?.display(a,b,book,emptyList())?.current)
            assertEquals("高德地图",hit.line.source)
            assertEquals(true,b.purchased)
            assertEquals(FixedLevel.HARD,b.fixedLevel)
            hit.proof!!.id
        }
        assertEquals(2,proofs.distinct().size)
        assertEquals(wire,vault.readResult(loaded))
    }

    @Test fun repeatedStationAddressAndTicketEditsCannotReviveIncomingOrOutgoingMeasurements(){
        val original=read()
        for(index in listOf(0,1)){
            val restored=original.changeFirstDay{i,item->if(index==i)item.copy(address="另一条街的同名地点") else item}
            val days=restored.draft!!.days
            assertNull(days.first().items[index].atlasPoint)
            assertNull(days.first().items[index].cloudVisit)
            assertNull(days.first().items.last().incomingReceipt)
            assertNotNull(days.last().items.last().incomingReceipt)
            assertTrue(days.last().items.last().confirmedTicket)
        }
        val later=original.changeFirstDay{i,item->if(i==1)item.copy(startTime="11:15") else item}
        assertFalse(later.draft!!.days.first().items.last().confirmedTicket)
        assertNull(later.draft!!.days.first().items.last().incomingReceipt)
        val reversed=original.restoreEdited(original.draft!!.copy(days=original.draft!!.days.reversed()).editedPayload())
        assertTrue(reversed.draft!!.days.flatMap{it.items}.all{it.cloudVisit==null && it.incomingReceipt==null &&
            it.atlasPoint==null && !it.confirmedTicket})
    }

    @Test fun unusableShapeLosesOnlyThatRouteAndDoesNotRestartTheJob(){
        val bad=listOf(JsonNull,JsonPrimitive("bad"),JsonArray(emptyList()),
            Json.parseToJsonElement("[[70.0,0.0],[70.1,0.0]]"))
        for(value in bad){
            val result=read(plan(value))
            val resources=result.bundle(job)
            assertEquals(4,result.draft!!.cloudMap("ALONG").route.size)
            assertEquals(1,resources.segments.size)
            assertEquals("leg_"+"2".repeat(22),resources.segments.values.single().id)
            val saved=job.copy(resultVersion=1,resultStatus="completed",brief=result.brief,
                resultStamp=result.brief.digest.take(16))
            assertTrue(saved.confirmedFinal)
            assertFalse(saved.needsResult)
            assertFalse(saved.needsSync)
        }
    }

    @Test fun originalOsmPlanKeepsDayNotesWithoutBecomingAnAuthorizedComparison(){
        val result=read(plan(legacy=true)).changeFirstDay{_,item->item.copy(notes="已复查")}
        val bundle=result.bundle(job)
        assertTrue(bundle.segments.isEmpty())
        assertEquals(2,bundle.stations.values.count{it.route?.line?.source=="云端 OSM"})
        assertEquals("已复查",result.draft!!.days.first().items.first().notes)
        assertTrue(result.draft!!.days.flatMap{it.items}.all{it.incomingReceipt==null && !it.confirmedTicket})
    }
}
