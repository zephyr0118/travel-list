package com.example.tripexecutor.ui

import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.PlaceArea
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class AiJourney80Test {
    @Test fun districtChoicesKeepTheirParentAndPlainCityKeepsTheShortName(){
        fun area(id:String,name:String,city:String,province:String,level:Int=6)=
            PlaceArea(id,level,name,city,province,GeoPoint(31.0,118.0),30.0,117.0,32.0,119.0)
        val areas=listOf(area("a","鼓楼区","南京市","江苏省"),
            area("b","鼓楼区","福州市","福建省"),area("c","北京市","北京市","北京市",4))
        val districts=aiAreaMatches("鼓楼",areas)
        assertEquals(setOf("南京市鼓楼区","福州市鼓楼区"),districts.map{it.destination}.toSet())
        assertEquals("南京市鼓楼区",aiAreaMatches("南京市鼓",areas).single().destination)
        assertEquals(AiDestinationMatch("北京市","北京","北京市"),aiAreaMatches("北京",areas).single())
        assertTrue(aiAreaMatches("帮我去北京玩两天",areas).isEmpty())
    }

    @Test fun rangeIsInclusiveAndCanCrossMonthsAndYears(){
        val date=LocalDate.parse("2028-12-31")
        assertEquals(1,aiDayCount(date,date))
        assertEquals(2,aiDayCount(date,date.plusDays(1)))
        assertEquals(366,aiDayCount(date,date.plusDays(365)))
        assertNull(aiDayCount(date,date.minusDays(1)))
        assertNull(aiDayCount(date,date.plusDays(366)))
    }
    @Test fun freeTextIsPreservedWithoutInventingDates(){
        val text="从杭州去苏州，不赶路\n想逛园林，别安排清晨出发"
        val setup=AiJourney(text,emptyList(),null,null,emptyList())
        assertEquals(text,setup.request())
        val value=setup.copy(count=3,places=listOf(AiPlace("网师园","苏州")))
        assertEquals(text+"\n共 3 天\n想去的地点 网师园",value.request())
        val manual=value.manual("苏州慢游","苏州","Asia/Shanghai")
        assertNull(manual.startDate)
        assertEquals(3,manual.days.size)
        assertTrue(manual.days.all{it.date==null})
    }
    @Test fun selectedSpotsArePendingOnceAndNeverBecomeScheduled(){
        val place=AiPlace("太子湾公园","杭州")
        val plan=AiJourney("",listOf("杭州","苏州"),"2028-02-28",3,
            listOf(place,place,AiPlace("网师园","苏州")))
        val manual=plan.manual("江南三天","杭州","Asia/Shanghai")
        assertEquals(listOf("2028-02-28","2028-02-29","2028-03-01"),manual.days.map{it.date})
        val spots=manual.days.flatMap{it.items}
        assertEquals(listOf("杭州","苏州"),spots.map{it.city})
        assertTrue(spots.all{it.alternative && it.selected && it.startTime==null})
        assertTrue(plan.request().contains("杭州·太子湾公园"))
    }

    @Test fun individualLinesStayNavigableAndNeverSplitASupplementaryCodePoint(){
        val note="某".repeat(159)+"📷"+"园林。".repeat(70)+"\r\n\n第二天\n结尾"
        val rows=note.notePages()
        assertEquals(note,rows.joinToString(""))
        assertTrue(rows.all{it.length in 1..160 && !it.last().isHighSurrogate() && !it.first().isLowSurrogate()})
        assertTrue(rows.none{'\n' in it.dropLast(1)})
        assertEquals("结尾",rows.last())
    }

    @Test fun offlineRecommendationsDeduplicateAndKeepOtherCitiesWhenTogglingAll(){
        val options=aiRecommendedPlaces("北京市",listOf("故宫博物院","天坛公园"),emptyList())
        assertEquals(listOf("故宫博物院","天坛公园","景山公园","什刹海"),options.take(4).map{it.name})
        assertEquals(1,options.count{it.name=="故宫博物院"})
        assertTrue(aiRecommendedPlaces("",listOf("未知地点"),emptyList()).isEmpty())
        val personal=AiPlace("我的收藏","北京")
        val other=AiPlace("网师园","苏州")
        val mixed=listOf(personal,options.first(),other)
        val all=aiTogglePlaces(mixed,options)
        assertEquals(options.size+2,all.size)
        assertEquals(listOf(personal,other),aiTogglePlaces(all,options))
        assertEquals(mixed,aiTogglePlaces(mixed,emptyList()))
    }

    @Test fun removingADestinationDoesNotSilentlyMoveAnAlreadySelectedPlace(){
        val spot=AiPlace("网师园","苏州")
        val trip=AiJourney("",listOf("杭州"),null,1,listOf(spot,spot))
        assertEquals("目的地 杭州\n共 1 天\n想去的地点 苏州·网师园",trip.request())
        assertEquals("苏州",trip.manual("江南","杭州","Asia/Shanghai").days.single().items.single().city)
    }

    @Test fun existingTripAndSelectedMaterialsNeverAskForANewDestination(){
        fun prompt(trip:Boolean=false,station:Boolean=false,adding:Boolean=false,materials:Boolean=false)=
            aiComposerHint("对话",adding,materials,station,trip,false)
        assertTrue("想去哪里" in prompt())
        assertTrue("想改哪一段" in prompt(trip=true))
        assertTrue("这一站" in prompt(trip=true,station=true))
        assertTrue("资料" in prompt(trip=true,station=true,materials=true))
        assertTrue("补充要求" in prompt(trip=true,adding=true))
    }
}
