package com.example.tripexecutor.ui

import com.example.tripexecutor.provider.MapSearchSource
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CloudMapSearch80Test {
    @Test fun payloadOnlyContainsTheChosenPublicPlace(){
        val req=placeSearchRequest(" 雷门 "," 东京 ","SIGHTSEEING")
        assertEquals("/places",req.path)
        assertEquals("POST",req.method)
        assertNull(req.idem)
        assertFalse(req.legacy)
        val payload=Json.parseToJsonElement(req.body!!.decodeToString()).jsonObject
        assertEquals(setOf("city","name","kind"),payload.keys)
        assertEquals("东京",payload.cloudString("city"))
        assertEquals("雷门",payload.cloudString("name"))
        assertTrue(runCatching{CloudRequest("GET","/places")}.isFailure)
        assertTrue(runCatching{CloudRequest("POST","/places",ByteArray(1025))}.isFailure)
        assertTrue(runCatching{CloudRequest("POST","/places",ByteArray(2),legacy=true)}.isFailure)
        assertTrue(runCatching{CloudRequest("POST","/places?name=x",ByteArray(2))}.isFailure)
    }

    @Test fun excludesPrivateNamesBeforeAnEditorRequest(){
        listOf("我家","南路12号","私人地址","13800000000","https://example.com","景山公园\n出发",
            "林间小区","订单 ABC12","甲@乙").forEach{
            assertFalse(publicEditorInput(it,"北京"))
            assertTrue(runCatching {placeSearchRequest("公园",it,"")}.isFailure)
        }
        assertFalse(publicEditorInput("故宫",""))
        assertTrue(publicEditorInput("地铁站2号口","广州"))
    }

    private fun candidate(city:String="東京",crs:String="WGS84",source:String="开放地图",id:String="w12")=
        buildJsonObject{
            put("id",id);put("city",city);put("district","台东区");put("crs",crs)
            put("name","雷门");put("lat",35.71);put("lon",139.79);put("source",source)
        }
    private fun result(vararg points:JsonObject)=buildJsonObject {
        put("status","choices");put("candidates",JsonArray(points.toList()))
    }

    @Test fun acceptsOnlyRelatedNamedWgsChoicesAndPreservesSource(){
        val points=result(candidate(),candidate(),candidate(city="京都",id="other"),
            candidate(crs="GCJ02",id="offset"),candidate(source="https://x.invalid",id="url"))
        val chosen=points.editorChoices("东京").single()
        assertEquals("雷门",chosen.name)
        assertEquals("开放地图",chosen.attribution)
        assertEquals(MapSearchSource.ALONG,chosen.source)
        assertEquals("WGS84",chosen.datum)
        assertEquals("139.79",chosen.editorFields()["longitude"])
        assertTrue(points.editorChoices("北京").isEmpty())
        assertTrue(runCatching { result().editorChoices("东京") }.isFailure)
        assertTrue(runCatching { result(*Array(7){candidate()}).editorChoices("东京") }.isFailure)
    }
}
