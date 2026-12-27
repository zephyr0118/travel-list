package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.platform.*
import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class Navigation61Test {
    private fun place(id:String,lat:Double,lon:Double,kind:String?="WGS84")=ItemEntity(
        id,"trip","day",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"站$id &出口#1",sortOrder=0,
        city="市区",latitude=lat,longitude=lon,datum=kind,notes="不应外发",createdAt="",updatedAt="")
    private val a=place("A",30.1,120.2)
    private val b=place("B",30.3,120.4)

    @Test fun bothEndpointsAndModesSurvive(){
        for((mode,expected) in mapOf("步行" to 2,"骑行" to 3,"驾车" to 0,"打车" to 0,"公交" to 1)){
            val request=NavigationRequest(b,a,mode)
            val amap=URI(request.mapLink("amap"))
            assertEquals("amapuri",amap.scheme)
            assertTrue(amap.query.contains("slat=30.1&slon=120.2"))
            assertTrue(amap.query.contains("dlat=30.3&dlon=120.4"))
            assertTrue(amap.query.contains("dev=1&t=$expected"))
            assertTrue(amap.rawQuery.contains("%26"))
            assertNull(amap.fragment)
            val google=URI(request.mapLink("google"))
            assertEquals("www.google.com",google.host)
            assertTrue(google.query.contains("origin=30.1,120.2&destination=30.3,120.4"))
            assertFalse(google.query.contains("不应外发"))
            if(mode=="公交")assertTrue(google.query.contains("travelmode=transit"))
        }
    }

    @Test fun datumSafetyAndSearchFallback(){
        val gcj=b.copy(datum="GCJ-02")
        assertTrue(NavigationRequest(gcj).mapLink("amap").contains("dev=0"))
        assertFalse(NavigationRequest(gcj).mapLink("google").contains("30.3"))
        assertFalse(NavigationRequest(gcj,a,"步行").exact)
        for(row in listOf(b.copy(datum="示意"),b.copy(datum=null),b.copy(latitude=Double.NaN),
            b.copy(latitude=null),b.copy(latitude=0.0,longitude=0.0))){
            assertFalse(NavigationRequest(row).exact)
            assertTrue(NavigationRequest(row).mapLink("amap").startsWith("androidamap://poi?"))
            assertTrue(NavigationRequest(row).mapLink("system").startsWith("geo:0,0?q="))
        }
    }

    @Test fun boardTheCorrectEndOfATicket(){
        val train=b.copy(boarding="南站东口",dropoff="北站",title="南站 → 北站")
        val request=NavigationRequest(train,a.copy(boarding="甲",dropoff="下车处"),"步行")
        val url=URI(request.mapLink("amap")).query
        assertTrue(url.contains("sname=下车处"))
        assertTrue(url.contains("dname=南站东口"))
        assertFalse(url.contains("北站"))
    }
}
