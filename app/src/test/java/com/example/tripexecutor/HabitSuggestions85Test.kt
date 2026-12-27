package com.example.tripexecutor

import com.example.tripexecutor.data.*
import org.junit.Assert.*
import org.junit.Test

class HabitSuggestions85Test {
    private fun signals(vararg modes:String)=modes.mapIndexed{index,mode->
        val date="2026-11-0"+(index+1)
        CheckInSignal("day"+index,date+"T00:30:00Z",date+"T01:00:00Z","Asia/Shanghai",mode)
    }
    @Test fun onlyRepeatableBehavioursProduceAnEditableSentence(){
        val local=signals("步行","步行 站内 7 分钟","地铁","步行")
        val rows=local.suggestHabits()
        assertEquals(2,rows.size)
        assertEquals("路程合适时优先考虑步行",rows.first().line)
        assertTrue("早上 9 点前" in rows.last().line)
        assertTrue(rows.none{it.line.contains("2026") || it.line.contains("上海") || it.evidence.contains("站内")})
        assertTrue(local.take(2).suggestHabits().isEmpty())
        assertTrue(List(4){local.first()}.suggestHabits().isEmpty())
        assertTrue(local.map{it.copy(finished="bad")}.suggestHabits().isEmpty())
        assertTrue(local.map{it.copy(arrived=it.finished,finished=it.arrived!!)}.suggestHabits().isEmpty())
    }
    @Test fun ignoreUnknownZonesUntrustedNamesAndIsolatedExceptions(){
        val mixed=signals("地铁","地铁","打车","打车","未核验旅店名","地铁")
        assertTrue(mixed.map{it.copy(zone="unknown")}.suggestHabits().isEmpty())
        assertTrue(mixed.map{it.copy(zone="Asia/Tokyo")}.suggestHabits().isEmpty())
        assertTrue(mixed.map{it.copy(zone=null,selection="未核验旅店名")}.suggestHabits().isEmpty())
        assertEquals(1,mixed.suggestHabits().size)
        assertTrue(mixed.map{it.copy(arrived=null)}.suggestHabits().isEmpty())
    }
}
