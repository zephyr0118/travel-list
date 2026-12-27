package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class GuideRepairTest {
    private val first=ParsedItem("城门观景台",startTime="08:15",durationMinutes=50,notes="沿河一侧",
        sourceText="导览员署名与资料出处",priceNote="现场核实",address="河畔路")
    private val second=ParsedItem("石桥故事馆",startTime="09:30",durationMinutes=65,city="水城",
        notes="重点看桥墩结构，10:35离开",sourceText="文化馆资料")
    private val third=ParsedItem("南岸步道",startTime="11:30",durationMinutes=45,
        guidance=listOf(Beat("fixed","11:30","沿西岸找水鸟","当地向导")))
    private val day=ParsedDay(1,date="2027-05-08",city="水城",items=listOf(first,second,third))
    private val plan=StructuredItinerary(days=listOf(day),startDate="2027-05-08",warnings=listOf("保留原提醒"))
    private val turn=Exchange("按河边顺序游玩",null,plan=plan)
    private val mixed="""{"visits":[[1,[[0,"08:15 观察城门洞"],[40,"沿台阶下到河边"]]],[2,[[0,"看石拱桥"],[55,"记得10:35离开"]]]]}"""
    private val fixed="""{"visits":[[1,[[0,"先到桥头看桥身"],[48,"往出口走"]]]]}"""

    @Test fun onlyAnExactRedundantTimeHeadingCanBeRemoved(){
        val issues=mutableMapOf<Int,GuideIssue>()
        val filled=day.addVisits(mixed,true){i,reason->issues[i]=reason}
        assertEquals("观察城门洞",filled.items.first().guidance.first().action)
        assertEquals(mapOf(1 to GuideIssue.TIME),issues)
        assertTrue(filled.items[1].guidance.isEmpty())
        val mismatch=day.addVisits(mixed.replace("08:15","08:16"),true)
        assertEquals(day,mismatch)
        val stays=day.addVisits(mixed.replace("08:15 观察城门洞","08:15 已预约"),true)
        assertEquals(day,stays)
    }

    @Test fun rechecksOnlyDefectiveRowsPreservingDatesCreditsAndCompletedSteps()=runBlocking{
        val signals=mutableListOf<PlanningSignal>()
        val versions=mutableListOf<StructuredItinerary>()
        var sent=0
        val done=completeVisitsWithUsage(turn,null,{signals.add(it)},{versions.add(it.plan!!)}){_,data,repair->
            when(++sent){
                1->{assertFalse(repair);Answer(mixed,Meter(total=500))}
                2->{
                    assertTrue(repair)
                    assertTrue("石桥故事馆" in data && "含额外时刻" in data)
                    assertFalse("★2" in data || "沿河一侧" in data || "观察城门洞" in data)
                    Answer(fixed,Meter(total=189))
                }
                else->error("no further charge expected")
            }
        }.plan!!
        assertEquals(2,sent)
        assertEquals(2,versions.size)
        assertEquals(versions.first().days.single().items[0],done.days.single().items[0])
        assertEquals(third,done.days.single().items[2])
        assertTrue(done.gaps().isEmpty())
        assertEquals(plan,done.copy(days=done.days.map{d->d.copy(items=d.items.mapIndexed{i,item->
            if(i<2)item.copy(guidance=emptyList()) else item
        })}))
        assertTrue(signals.any{"修正 1 站" in it.message && "已补齐" in it.message})
        assertFalse(signals.any{"token" in it.message})
        assertTrue(signals.none{"10:35" in it.message || "观察城门洞" in it.message})
    }

    @Test fun unknownUsageOrTransportFailureNeverTriggersAnUnapprovedReplay()=runBlocking{
        for(kind in 0..2){
            var calls=0
            val partial=completeVisitsWithUsage(turn,null,{},{}){_,_,_->
                calls++
                when(kind){
                    0->Answer(mixed,Meter())
                    1->throw IOException("disconnect")
                    else->Answer(mixed.replace("记得10:35离开","https://example.org"),Meter(total=123))
                }
            }
            assertEquals(1,calls)
            assertTrue(partial.plan!!.gaps().isNotEmpty())
            assertEquals(third,partial.plan!!.days.single().items[2])
        }
    }

    @Test fun repeatedStructuralErrorRetainsSuccessAndStopsWithNoFurtherCharge()=runBlocking{
        var attempts=0
        val partial=completeVisitsWithUsage(turn,null,{},{}){_,_,repair->
            attempts++
            check(attempts<=2)
            Answer(if(!repair)mixed else fixed.replace("[48,","[65,"),Meter(total=125))
        }.plan!!
        assertEquals(2,attempts)
        assertEquals(listOf(second.title),partial.gaps().map{it.item.title})
        assertEquals(plan.warnings.first(),partial.warnings.first())
    }

    @Test fun itineraryLengthAndADaySpecificDeadlineRemainDistinctEchoes(){
        val facts=com.example.tripexecutor.ui.constraintEcho("南京、镇江、扬州七天，公交加火车。第七天下午四点前回到苏州站，别把苏州北当成苏州站。")
        assertTrue(listOf("南京、镇江、扬州七天","公交加火车","第七天下午四点前回到苏州站","别把苏州北当成苏州站").all{it in facts})
        val single=com.example.tripexecutor.ui.constraintEcho("第二天下午五点前结束")
        assertEquals("第二天下午五点前结束",single)
    }

    @Test fun routeLineKeepsDistinctRolesInsideOneHotelAndDoesNotMergeTransfers(){
        val meal=ParsedItem("湖边客栈",ItemType.FOOD,"08:00",durationMinutes=30,city="临江")
        val checkout=meal.copy(type=ItemType.HOTEL,startTime="08:30",subtype="check_out")
        val route=day.copy(items=listOf(meal,checkout,first))
        assertEquals("湖边客栈 · 用餐、退房 → 城门观景台",route.compactRoute())
        assertEquals(3,route.items.size)
        for(change in listOf(checkout.copy(city="上游"),checkout.copy(address="异地分店"),checkout.copy(type=ItemType.TRANSIT))){
            assertEquals("湖边客栈 → 湖边客栈",route.copy(items=listOf(meal,change)).compactRoute())
        }
    }
}
