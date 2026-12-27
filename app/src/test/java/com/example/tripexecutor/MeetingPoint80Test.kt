package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MeetingPoint80Test {
    private val base=Json.parseToJsonElement("""
        {"id":"a56","name":"新原星湖国际机场-二号航站楼","kind":"terminal","role":"STATION",
         "crs":"WGS84","lat":31.0,"lon":119.0,"confidence":"high","source":"地图资料","city":"新原市"}
    """).jsonObject
    private fun JsonObject.field(key:String,value:String)=JsonObject(this+(key to JsonPrimitive(value)))

    @Test fun aPrintedTerminalOnlyMatchesItself() {
        assertTrue(base.ticketNameMatches("新原星湖机场 T2","AB2003"))
        assertTrue(base.ticketNameMatches("新原星湖国际机场T2航站楼","AB2003"))
        for(label in listOf("新原星湖机场","新原星湖机场T1","星湖机场T2","新原星湖机场T2停车场","新原星湖机场T2A"))
            assertFalse(label,base.ticketNameMatches(label,null))
        for((field,value) in listOf("confidence" to "low","kind" to "bus_stop","role" to "BRANCH",
            "crs" to "GCJ02","source" to "","id" to "")){
            assertFalse(base.field(field,value).ticketNameMatches("新原星湖机场T2",null))
        }
    }

    @Test fun aMealInTheStationHasNoRestaurantFacts() {
        val point=base.field("name","新原东站").field("kind","station").field("precision","station_meeting")
        val meal=ParsedItem("新原东站",type=ItemType.FOOD,city="新原")
        assertNotNull(point.receiptPoint(meal,"新原"))
        assertNull(point.receiptPoint(meal.copy(title="新原东站餐厅"),"新原"))
        assertNull(point.receiptPoint(meal.copy(city="旧城"),"旧城"))
        assertNull(point.receiptPoint(meal.copy(type=ItemType.SIGHTSEEING),"新原"))
        assertNull(point.field("role","EXIT").receiptPoint(meal,"新原"))
        val packet=buildJsonObject {
            put("point",point)
            put("facts",buildJsonObject {put("applicableDate","2030-01-01");put("openingHours","全天")})
        }
        assertTrue(packet.serverEvidence("2030-01-01").isEmpty())
    }
}
