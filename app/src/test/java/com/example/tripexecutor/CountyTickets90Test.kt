package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CountyTickets90Test {
    private val job=CloudJob("county","synthetic","",0,status="completed",version=1)
    private val station=buildJsonObject{
        put("name","青城山站");put("city","成都市");put("district","都江堰市")
        put("kind","station");put("role","STATION");put("confidence","high")
        put("lat",30.894901);put("lon",103.605081);put("crs","WGS84")
        put("id","n7951474434");put("country","CN");put("source","OSM")
        put("url","https://www.openstreetmap.org/node/7951474434")
    }
    private val cityStation=buildJsonObject{
        put("name","犀浦站");put("city","成都市");put("district","郫都区")
        put("kind","station");put("role","STATION");put("confidence","high")
        put("lat",30.75953);put("lon",103.970459);put("crs","WGS84")
        put("id","n7951474426");put("country","CN");put("source","OSM")
        put("url","https://www.openstreetmap.org/node/7951474426")
    }

    private fun read(outbound:Boolean,pin:JsonObject=station,town:String="成都",county:String="都江堰"):ItemEntity{
        val row=buildJsonObject{
            put("id","train");put("title",if(outbound)"犀浦站" else "青城山站")
            put("type","TRANSPORT");put("city",if(outbound)"成都" else county)
            put("arrivalCity",if(outbound)county else "成都")
            put("boarding",if(outbound)"犀浦站" else "青城山站")
            put("dropoff",if(outbound)"青城山站" else "犀浦站")
            put("startTime","10:20");put("durationMinutes",30);put("countryCode","CN")
            put("point",if(outbound)cityStation else pin)
            put("arrivalPoint",if(outbound)pin else cityStation)
        }
        val plan=buildJsonObject{
            put("tripName","成都市域");put("timezone","Asia/Shanghai");put("currency","CNY")
            put("days",buildJsonArray{add(buildJsonObject{
                put("dayIndex",1);put("city",town);put("items",JsonArray(listOf(row)))
            })})
        }
        val result=job.decodeResult(buildJsonObject{
            put("plan",plan);put("version",1);put("digest",plan.planDigest());put("complete",true)
            put("guide","上下车站分开。")
        })
        return requireNotNull(result.draft).cloudMap("ALONG").route.single()
    }

    @Test fun sameParentAndCountyRecoverBothTicketEndsWithoutCreatingARoute(){
        for(county in listOf("都江堰","都江堰市")){
            val out=read(true,county=county)
            assertEquals(30.894901,requireNotNull(out.latitude),1e-8)
            assertEquals(30.75953,requireNotNull(out.cloudBoardingPoint()).latitude,1e-8)
            assertEquals(county,out.cloudBoardingPoint()?.arrivalCity)
            val back=read(false,county=county)
            assertEquals(30.75953,requireNotNull(back.latitude),1e-8)
            assertEquals(30.894901,requireNotNull(back.cloudBoardingPoint()).latitude,1e-8)
            assertNull(back.stationSources()?.incomingReceipt)
            assertNull(back.approach)
            assertNull(back.purchased)
            assertNull(back.copy(boarding="另一站").cloudBoardingPoint())
        }
    }

    @Test fun sameNameInAnotherCountyOrParentDoesNotProduceANavigationPin(){
        fun bad(key:String,value:String)=JsonObject(station+(key to JsonPrimitive(value)))
        for(pin in listOf(
            bad("district","彭州市"),bad("city","眉山市"),bad("country","JP"),
            bad("name","青城山东站"),bad("role","AREA"),bad("kind","hotel"),
            bad("confidence","low"),bad("crs","GCJ02"),bad("source",""),bad("id",""),
            JsonObject(station-"district"))){
            assertNull(read(true,pin).latitude)
            assertNull(read(false,pin).cloudBoardingPoint())
        }
        for(county in listOf("都江堰","都江堰市")){
            assertNull(read(true,town="眉山市",county=county).latitude)
            assertNull(read(false,town="眉山市",county=county).cloudBoardingPoint())
        }
    }
}
