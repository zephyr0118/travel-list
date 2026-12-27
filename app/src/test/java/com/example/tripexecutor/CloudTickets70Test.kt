package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Neither an upgrade nor a preview should silently turn a city bus into
 * a ticket, or turn a return rail ticket into a compressible transfer. */
class CloudTickets70Test {
    @Test fun crossCityRoadCannotStartAtTheBoardingStation(){
        val station=Json.parseToJsonElement("""
            {"tripName":"京津","days":[{"dayIndex":1,"city":"北京","items":[{
                "title":"北京南站","city":"北京","arrivalCity":"天津","type":"TRANSPORT",
                "startTime":"09:00","durationMinutes":40,"boarding":"北京南站","dropoff":"天津站",
                "point":{"name":"北京南站","city":"北京市","id":"a","source":"地图","confidence":"high",
                    "role":"STATION","crs":"WGS84","lat":39.86,"lon":116.37},
                "arrivalPoint":{"name":"天津站","city":"天津市","id":"b","source":"地图","confidence":"high",
                    "role":"STATION","crs":"WGS84","lat":39.13,"lon":117.21}
            }]}]}
        """).jsonObject
        val day=DayEntity("d","trip",1,primaryCity="北京",sortOrder=1)
        fun read(plan:JsonObject):ItemEntity{
            val result=job.decodeResult(testResult(plan))
            val saved=requireNotNull(result.draft).editedPayload()
            val item=requireNotNull(result.restoreEdited(saved).draft).days.single().items.single()
            return item.itineraryRow("ticket","trip",day,1,"","ALONG")
        }
        val ticket=read(station)
        assertEquals(39.13,ticket.latitude!!,1e-8)
        assertEquals(39.86,ticket.cloudBoardingPoint()!!.latitude,1e-8)
        assertEquals("天津",ticket.cloudBoardingPoint()?.arrivalCity)
        val trip=TripEntity("trip","京津",TripStatus.UPCOMING,defaultTimezoneId="Asia/Shanghai",
            createdAt="",updatedAt="")
        val book=Book(trip,listOf(day),listOf(ticket))
        fun basis(row:ItemEntity)=book.copy(items=listOf(row)).cloudBasis(null,null).projected.cloudRows().single()
        val outgoing=basis(ticket.copy(bookingNote="我的票号 123456789",service="不上传车次",
            notes="私人说明",address="实际住址"))
        assertEquals("北京南站",outgoing.cloudString("boarding"))
        assertEquals("天津站",outgoing.cloudString("dropoff"))
        assertEquals("天津",outgoing.cloudString("arrivalCity"))
        assertFalse(outgoing.toString().contains("123456789"))
        assertTrue(setOf("notes","bookingNote","address","lat","lon","latitude","longitude","service").none{it in outgoing})
        assertNull(basis(ticket.copy(dropoff="另一个站")).cloudString("boarding"))
        assertNull(basis(ticket.copy(sourceType="手动落点")).cloudString("boarding"))
        assertNull(basis(ticket.copy(travelEvidence=ticket.importedSources())).cloudString("dropoff"))
        for(label in listOf("我的酒店门口站","测试公司站","朋友家站","123456789站","私人地址","我家接送站")){
            val custom=read(Json.parseToJsonElement(station.toString().replace("天津站",label)).jsonObject)
            assertNull(label,basis(custom).cloudString("dropoff"))
        }
        val oldMap=mapOf(ticket.id to outgoing)
        assertFalse(book.validRevisionCity(day,null,"12:00",oldMap))
        assertFalse(book.validRevisionCity(day,"天津","08:10",oldMap))
        assertTrue(book.validRevisionCity(day,"北京","08:10",oldMap))
        assertFalse(book.validRevisionCity(day,"天津","09:20",oldMap))
        assertTrue(book.validRevisionCity(day,"天津市","12:00",oldMap))
        assertFalse(book.validRevisionCity(day,"南京","12:00",oldMap))
        assertFalse(book.validRevisionCity(day,"北京","12:00",oldMap))
        val original=requireNotNull(job.decodeResult(testResult(station)).draft)
        assertEquals("天津",original.cloudOutline().cloudRows().single().cloudString("arrivalCity"))
        assertNull(ticket.copy(travelEvidence=ticket.importedSources()).cloudBoardingPoint())
        assertNull(ticket.copy(boarding="北京站").cloudBoardingPoint())
        assertNull(ticket.copy(latitude=25.0,sourceType="手动落点").cloudBoardingPoint())
        val missing=read(Json.parseToJsonElement(station.toString().replace("arrivalPoint","noArrival")).jsonObject)
        assertNull(missing.latitude)
        assertTrue(missing.unconfirmedCloudPlace())
        assertEquals(39.86,missing.cloudBoardingPoint()!!.latitude,1e-8)
        val wrong=read(Json.parseToJsonElement(station.toString().replace("天津市","广州市")).jsonObject)
        assertNull(wrong.latitude)
        val noBoarding=read(Json.parseToJsonElement(station.toString().replace("boarding","notBoarding")).jsonObject)
        assertNull(noBoarding.cloudBoardingPoint())
        assertEquals(39.13,noBoarding.latitude!!,1e-8)
    }
    private val wire=Json.parseToJsonElement("""
        {"tripName":"闽南","startDate":"2027-04-07","timezone":"Asia/Shanghai","currency":"CNY","days":[
          {"dayIndex":1,"city":"泉州","date":"2027-04-07","items":[
            {"id":"bus","title":"市内公交","type":"TRANSIT","subtype":"bus","startTime":"08:00","durationMinutes":25},
            {"id":"hotel","title":"住宿寄存","type":"HOTEL","startTime":"10:00","durationMinutes":30},
            {"id":"ticket","title":"动车","type":"TRANSPORT","subtype":"rail","startTime":"13:00","durationMinutes":50,"gate":30},
            {"id":"return","title":"返程轮渡","type":"TRANSPORT","subtype":"ferry","startTime":"18:00","durationMinutes":50,"locked":true}
          ]}
        ]}
    """).jsonObject
    private val job=testJob().copy(status="completed",version=1,resultVersion=1)
    private val ticketBook by lazy {
        val draft=requireNotNull(job.decodeResult(testResult(wire)).draft)
        val trip=TripEntity("local","闽南",TripStatus.UPCOMING,startDate="2027-04-07",
            endDate="2027-04-07",defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
        val day=DayEntity("day",trip.id,1,trip.startDate,primaryCity="泉州",sortOrder=1000)
        val items=draft.days.single().items.mapIndexed{i,item->
            item.itineraryRow(wire.cloudRows()[i].cloudString("id")!!,trip.id,day,(i+1)*1000,"","ALONG")
        }
        Book(trip,listOf(day),items)
    }

    @Test fun signatureIsCheckedBeforeTheV1OnlyTranslation(){
        val receipt=job.decodeResult(testResult(wire))
        assertEquals(wire,receipt.plan)
        assertEquals(wire.planDigest(),receipt.brief.digest)
        val draft=requireNotNull(receipt.draft)
        val local=listOf(ItemType.TRANSPORT,ItemType.HOTEL,ItemType.TRANSIT,ItemType.TRANSIT)
        assertEquals(local,draft.days.single().items.map{it.type})
        assertEquals(local,ticketBook.route.map{it.type})
        assertEquals(FixedLevel.HARD,ticketBook.route.last().fixedLevel)
        assertTrue(ticketBook.route.none{it.purchased==true})
        assertEquals(listOf("TRANSIT","HOTEL","TRANSPORT","TRANSPORT"),
            draft.cloudOutline().cloudRows().map{it.cloudString("type")})
        assertEquals(wire.cloudRows().map{it.cloudString("type")},
            ticketBook.cloudBasis(null,null).projected.cloudRows().map{it.cloudString("type")})
        val tampered=JsonObject(testResult(wire)+("plan" to draft.cloudOutline()))
        assertTrue(runCatching{job.decodeResult(tampered)}.isFailure)
    }

    @Test fun existingLegacyTaskRetainsStoredTypeAndAllOtherEnumsAreStable(){
        val old=job.copy(legacy=true).decodeResult(testResult(wire)).draft
        assertEquals(wire.cloudRows().map{it.cloudString("type")},old?.days?.single()?.items?.map{it.type.name})
        ItemType.entries.forEach{
            assertEquals(it,it.travelV1Type().travelV1Type())
            if(it !in listOf(ItemType.TRANSIT,ItemType.TRANSPORT))assertEquals(it,it.travelV1Type())
        }
    }

    private fun Book.revise(request:String,extra:List<String> = emptyList()):CloudRevision {
        val basis=cloudBasis(null,null,request)
        val plan=Json.parseToJsonElement(basis.projected.toString().replace("13:00","13:10")).jsonObject
        val revise=job.copy(trip=trip.id,baseVersion=basis.revision,intent="revise",question=request,supplements=extra)
        return revise.revision(this,basis.local,revise.decodeResult(testResult(plan)))
    }

    @Test fun tentativeTicketChangesRequirePreviewAndCannotTouchBookedTickets(){
        val trial=ticketBook.revise("请把建议动车推迟十分钟")
        assertFalse(trial.notes.joinToString(),trial.automatic)
        assertFalse(trial.notes.joinToString(),trial.readOnly)
        assertEquals(trial.notes.joinToString(),listOf("ticket"),trial.changes.map{it.id})
        val revised=ticketBook.withChanges(trial.changes)
        assertEquals("13:10",revised.stop("ticket")?.startLocalTime)
        assertEquals(ticketBook.stop("bus"),revised.stop("bus"))
        assertEquals(ticketBook.stop("hotel"),revised.stop("hotel"))
        assertEquals(ticketBook.stop("return"),revised.stop("return"))
        val purchased=ticketBook.copy(items=ticketBook.items.map{if(it.id=="ticket")it.copy(purchased=true) else it})
        assertTrue(purchased.revise("请把建议动车推迟十分钟").changes.isEmpty())
        assertTrue(ticketBook.revise("请把动车推迟十分钟",listOf("返程别动")).changes.isEmpty())
    }

    @Test fun preservingTheReturnKeepsTheOrdinaryTransferEditable(){
        val base=ticketBook.cloudBasis(null,null,"轻松点，酒店和返程别动").projected.cloudRows()
        assertEquals(listOf(false,true,true,true),base.map{it.cloudBool("locked")})
        val flexible=ticketBook.cloudBasis(null,null).projected.cloudRows()
        assertEquals(listOf(false,true,false,true),flexible.map{it.cloudBool("locked")})
        val all=ticketBook.cloudBasis(null,null,"请保留交通").projected.cloudRows()
        assertTrue(all.all{it.cloudBool("locked")==true})
    }
}

