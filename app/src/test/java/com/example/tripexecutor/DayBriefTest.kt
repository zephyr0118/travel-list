package com.example.tripexecutor

import com.example.tripexecutor.provider.*
import com.example.tripexecutor.data.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.example.tripexecutor.domain.*

class DayBriefTest{
 private fun day(start:String="09:00",minutes:Int=90)=ParsedDay(2,city="太原",items=listOf(
    ParsedItem("晋祠博物馆",startTime=start,durationMinutes=minutes),
    ParsedItem("午餐",ItemType.FOOD,"12:00",durationMinutes=40)))
 @Test fun startAndExitAreInsideStop(){
    val raw="""{"visits":[[1,["献殿","鱼沼飞梁","圣母殿","出园"]],[2,["不可","替换"]]]}"""
    val brief=day().addVisits(raw)
    assertEquals(listOf("09:00","09:10","09:46","10:18"),brief.items.first().guidance.map{it.time})
    assertTrue(brief.items.last().guidance.isEmpty())
    assertEquals("00:01",day("23:50",15).addVisits(raw).items.first().guidance.last().time)
 }
 @Test fun rejectUnverifiedClaimsAndRepeatedIds(){
    listOf("""[[1,["已预约","看展"]]]""","""[[1,["展厅","票价20元"]]]""",
      """[[1,["景点","看展"]],[1,["替换","出去"]]]""","""[[1,["javascript:alert","游览"]]]""",
      """[[1,["09:00","看展"]]]""","""[[5,["位置","出园"]]]""").forEach{
        assertEquals(day(),day().addVisits("""{"visits":$it}"""))
    }
 }
 @Test fun preservesActualCityOnTransfer(){
    val plan=Exchange("一个人特种兵旅行",null).interpret("""方案
@@PLAN
{"days":[{"dayIndex":1,"city":"福州","items":[{"city":"泉州","title":"开元寺"}]}]}""",null).plan!!
    assertEquals("泉州",plan.days.first().items.first().city)
    assertTrue(wantsDetails("太原3天，单人特种兵"))
    assertFalse(wantsDetails("只问一下太原什么时候去好"))
 }
 @Test fun changingLengthKeepsGeneratedBeatsInsideTheVisit(){
    val steps=listOf(Beat("1","07:50","到碑林公园"),Beat("2","08:25","出园"))
    val s=ItemEntity("stop","trip","day",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"碑林公园",
        sourceType="ALONG",editedSteps=Json.encodeToString(steps),durationMinutes=45,startLocalTime="07:50",sortOrder=1,createdAt="x",updatedAt="x")
    val b=Book(TripEntity("trip","太原",TripStatus.DRAFT,createdAt="x",updatedAt="x"),listOf(DayEntity("day","trip",1,sortOrder=1)),listOf(s))
    val changed=b.withChanges(b.propose(listOf(Op("stop","stop",mapOf("durationMinutes" to "30"))),true))
    assertEquals("08:13",changed.route.single().beats().last().time)
    assertEquals("08:20",changed.route.single().finishLabel())
    assertEquals("08:25",s.beats().last().time)
 }
 @Test fun highSpeedHopsAreFlagged(){
    assertTrue(tightLeg(15593,20))
    assertTrue(tightLeg(10396,20))
    assertFalse(tightLeg(2300,35))
 }
 @Test fun otherStopsStayStillWithoutCancellingTheRequestedEdit(){
    assertFalse("只把文昌孔庙缩短至60分钟，别动其他项目，请给出修改".previewOnly())
    assertTrue("先不要修改，看看能不能压缩".previewOnly())
 }
 @Test fun islandMatchesOnlyExactEntity(){
    assertNotNull(islandSite("琼海","中国（海南）南海博物馆"))
    assertNull(islandSite("万宁","日月湾酒店"))
    assertNull(islandSite("太原","文昌站"))
 }
}
