package com.example.tripexecutor.ui

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CloudApproach70Test {
    private fun poi(id:String,title:String,longitude:Double,latitude:Double=38.14)=buildJsonObject{
        put("id",id);put("name",title);put("lat",latitude);put("lon",longitude)
        put("crs","WGS84");put("role","SUBJECT");put("confidence","high")
        put("city","石家庄市");put("district","正定县")
    }
    private fun waypoint(source:JsonObject)=CloudWaypoint(source.cloudString("name")!!,source,source.pointGeo()!!)
    private val from=waypoint(poi("w1","寺院甲",114.57,38.145))
    private val to=waypoint(poi("w2","寺院乙",114.571,38.144))
    private fun frontage(target:CloudWaypoint)=buildJsonObject{
        val id=target.source.cloudString("id")!!
        poi("n"+id,target.title+"临街侧",target.point.longitude).forEach{(key,value)->put(key,value)}
        put("parentId",id);put("precision","street_frontage");put("pedestrianOnly",true)
        put("anchorFor",target.title);put("anchorSourceUrl","https://example.org/site")
        put("role","STREET_POINT")
    }
    private val route=buildJsonObject{
        put("status","routed");put("mode","walk");put("crs","WGS84")
        put("distanceM",88);put("durationMinutes",2);put("checkedAt",1_802_222_222)
        put("advice","沿人行道步行约 88 米，给入园预留 10 分钟。")
        put("fromPoint",frontage(from));put("toPoint",frontage(to))
        put("geometry",Json.parseToJsonElement("[[38.14,114.57],[38.14,114.571]]"))
    }
    @Test fun useTheStreetEndpointsAndNeverDrawToTheTempleCentres(){
        assertNull(route.routed(from.point,to.point))
        val leg=requireNotNull(route.approach(from,to))
        assertEquals("仅到临街侧，入园另计",leg.limit)
        assertEquals("沿人行道步行约 88 米，给入园预留 10 分钟。",leg.advice)
        assertTrue(leg.approximate)
        assertEquals(2,leg.frontage.size)
        assertEquals(leg.line.points.first(),leg.key.from)
        assertEquals(leg.line.points.last(),leg.key.to)
        assertFalse(from.point in leg.line.points)
        assertFalse(to.point in leg.line.points)
    }

    @Test fun onlyTheConfirmedStationGateMayReplaceTheCentreOfAnApproach(){
        val hotel=waypoint(JsonObject(poi("n41","旅店",114.57)+("role" to JsonPrimitive("BRANCH"))))
        val station=waypoint(JsonObject(poi("n52","车站",114.571,38.1409)+mapOf(
            "role" to JsonPrimitive("STATION"),"kind" to JsonPrimitive("metro"),
            "url" to JsonPrimitive("https://www.openstreetmap.org/node/52"))))
        val gate=JsonObject(poi("n53","地面电梯",114.571)+mapOf(
            "role" to JsonPrimitive("GATE"),"kind" to JsonPrimitive("gate"),
            "pedestrianOnly" to JsonPrimitive(true),"parentId" to JsonPrimitive("n52"),
            "parentUrl" to station.source.getValue("url"),"source" to JsonPrimitive("OSM"),
            "url" to JsonPrimitive("https://www.openstreetmap.org/node/53"),
            "anchorSourceUrl" to JsonPrimitive("https://www.openstreetmap.org/relation/55"),
            "wheelchair" to JsonPrimitive("yes")))
        fun walk(entry:JsonObject,mode:String="walk")=JsonObject(route-"fromPoint"+mapOf(
            "toPoint" to entry,"mode" to JsonPrimitive(mode))).approach(hotel,station)
        val result=checkNotNull(walk(gate))
        assertEquals("此处轮椅可达",result.references.single().mobility)
        assertEquals(gate.pointGeo(),result.key.to)
        assertNotEquals(station.point,result.key.to)
        assertTrue(result.approximate)
        assertEquals("步行按车站入口估算，站内换乘另计",result.limit)
        assertNull(walk(gate,"drive"))
        for(field in listOf("parentId","parentUrl","source","pedestrianOnly","confidence","city","url","anchorSourceUrl"))
            assertNull(field,walk(JsonObject(gate-field)))
        assertNull(walk(JsonObject(gate+("parentId" to JsonPrimitive("other")))))
        assertNull(walk(JsonObject(gate+("city" to JsonPrimitive("上海市")))))
        assertNull(walk(JsonObject(gate+("url" to JsonPrimitive("https://www.openstreetmap.org/node/55")))))
        assertNull(walk(JsonObject(gate+("anchorSourceUrl" to JsonPrimitive("https://www.openstreetmap.org/node/53")))))
        assertNotNull(walk(JsonObject(gate+("anchorSourceUrl" to JsonPrimitive("https://www.openstreetmap.org/way/54")))))
        assertNull(walk(JsonObject(gate+("pedestrianOnly" to JsonPrimitive("true")))))
        val shop=station.copy(title="站内餐厅",source=JsonObject(station.source+mapOf(
            "precision" to JsonPrimitive("building"),"anchorFor" to JsonPrimitive("站内餐厅"),
            "anchorSourceUrl" to JsonPrimitive("https://example.org/shops"),"arrivalGate" to JsonPrimitive("n53"))))
        val direct=JsonObject(route-"fromPoint"-"toPoint")
        assertNull(direct.approach(hotel,shop))
        assertNull(JsonObject(direct+("toPoint" to shop.source)).approach(hotel,shop))
        val measured=JsonObject(direct+("toPoint" to gate))
        assertTrue(requireNotNull(measured.approach(hotel,shop)).approximate)
        val opposite=shop.copy(source=JsonObject(shop.source+("arrivalGate" to JsonPrimitive("n59"))))
        assertNull(measured.approach(hotel,opposite))
        assertNull(JsonObject(direct+("toPoint" to JsonPrimitive("GATE"))).approach(hotel,station))
    }

    @Test fun airportPickupAndStreetConnectionAreRoadReferencesOnly(){
        val station=waypoint(JsonObject(from.source+("role" to JsonPrimitive("STATION"))))
        val pickup=JsonObject(frontage(station)-"pedestrianOnly"+mapOf(
            "precision" to JsonPrimitive("pickup_reference"),"kind" to JsonPrimitive("pickup"),
            "role" to JsonPrimitive("PICKUP"),"url" to JsonPrimitive("https://example.org/from"),
            "guideUrl" to JsonPrimitive("https://example.org/guide")))
        val other=JsonObject(pickup+mapOf("id" to JsonPrimitive("n3"),"lat" to JsonPrimitive(38.1401)))
        val street=JsonObject(frontage(to)-"pedestrianOnly"+mapOf(
            "precision" to JsonPrimitive("road_connection"),"kind" to JsonPrimitive("street_point"),
            "url" to JsonPrimitive("https://example.org/to"),"parentUrl" to JsonPrimitive("https://example.org/parent")))
        val drive=JsonObject(route+mapOf("mode" to JsonPrimitive("drive"),"fromPoint" to pickup,
            "toPoint" to street,"assumption" to JsonPrimitive("从候车点估算。请核对上车区。"),
            "alternatives" to buildJsonArray{add(buildJsonObject{
                put("fromPoint",other);put("distanceM",115);put("durationMinutes",4);put("startOffsetM",7)
            })},"durationRangeMinutes" to buildJsonArray{add(2);add(4)},
            "distanceRangeM" to buildJsonArray{add(88);add(115)}))
        val leg=requireNotNull(drive.approach(station,to))
        assertEquals(2,leg.references.size)
        assertTrue(leg.approximate)
        assertTrue(leg.summary.contains("2–4"))
        assertEquals("从候车点估算。请核对上车区。",leg.assumption)
        assertEquals(leg.key.from,leg.line.points.first())
        assertEquals(leg.key.to,leg.line.points.last())
        assertNull(drive.approach(from,to))
        assertNull(JsonObject(drive+("mode" to JsonPrimitive("walk"))).approach(station,to))
        for(bad in listOf("durationRangeMinutes" to buildJsonArray{add(2);add(8)},
            "distanceRangeM" to buildJsonArray{add(0);add(115)},
            "alternatives" to buildJsonArray{add(buildJsonObject{put("fromPoint",pickup)})})){
            val safe=requireNotNull(JsonObject(drive+bad).approach(station,to))
            assertEquals("2",safe.minutesLabel)
            assertEquals(1,safe.pickups.size)
        }
    }

    @Test fun onlyRealMeasuredWalkingLinksCanClaimAvoidingMappedStairs(){
        val enabled=JsonObject(route+("avoidSteps" to JsonPrimitive(true)))
        val avoided=requireNotNull(enabled.approach(from,to))
        assertTrue(avoided.avoidsSteps)
        assertEquals(STEPS_HIGHLIGHT,avoided.stepsNote)
        assertNull(avoided.copy(assumption="仅避开地图已标注台阶，坡度、路缘与电梯状态未经现场核实").stepsNote)
        assertFalse(requireNotNull(route.approach(from,to)).avoidsSteps)
        val stepped=JsonObject(enabled+("stairs" to JsonPrimitive(true)))
        assertFalse(requireNotNull(stepped.approach(from,to)).avoidsSteps)
        val sketch=JsonObject(enabled+("status" to JsonPrimitive("schematic")))
        assertNull(sketch.approach(from,to))
        fun path(leg:JsonObject,status:String="routed",flag:JsonPrimitive=JsonPrimitive(true))=buildJsonObject{
            put("status",status);put("avoidSteps",flag)
            put("nodes",buildJsonArray{add(frontage(from));add(frontage(to))})
            put("legs",buildJsonArray{add(leg)})
        }.insideWalk()!!
        assertTrue(path(route).avoidsSteps)
        assertFalse(path(route,"suggested").avoidsSteps)
        assertFalse(path(sketch).avoidsSteps)
        assertFalse(path(stepped).avoidsSteps)
        assertFalse(path(JsonObject(route+("mode" to JsonPrimitive("drive")))).avoidsSteps)
        assertFalse(path(route,flag=JsonPrimitive("true")).avoidsSteps)
        assertFalse(path(JsonObject(route+("avoidSteps" to JsonPrimitive(false)))).avoidsSteps)
    }

    @Test fun rejectForeignAmbiguousOrUnsupportedAnchors(){
        for((key,invalid) in mapOf(
            "parentId" to JsonPrimitive("w3"),"role" to JsonPrimitive("GATE"),
            "anchorFor" to JsonPrimitive("同名寺院"),"district" to JsonPrimitive("邻县"),
            "pedestrianOnly" to JsonPrimitive(false),"confidence" to JsonPrimitive("suggested"),
            "crs" to JsonPrimitive("GCJ02"),"lat" to JsonPrimitive(39.4),
            "anchorSourceUrl" to JsonPrimitive("file:///private")
        )){
            val altered=JsonObject(route+("fromPoint" to JsonObject(frontage(from)+(key to invalid))))
            assertNull(key,altered.approach(from,to))
        }
        assertNull(JsonObject(route+("mode" to JsonPrimitive("drive"))).approach(from,to))
        assertNull(JsonObject(route+("status" to JsonPrimitive("schematic"))).approach(from,to))
        for(value in listOf("打开 https://example.org","Cookie: secret","使用 @@"+"PLAN","只".repeat(161))){
            val altered=JsonObject(route+("advice" to JsonPrimitive(value)))
            assertNull(requireNotNull(altered.approach(from,to)).advice)
        }
    }
}
