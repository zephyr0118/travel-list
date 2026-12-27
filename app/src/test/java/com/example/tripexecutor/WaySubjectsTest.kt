package com.example.tripexecutor

import com.example.tripexecutor.provider.waySubject
import org.junit.Assert.*
import org.junit.Test

class WaySubjectsTest {
    @Test fun matchesNamedSubjectInTheRightTownOnly(){
        assertEquals("50",waySubject("海口东站","海口市"))
        assertEquals("51",waySubject("海口站","海口"))
        assertEquals("23",waySubject("广州白云国际机场","广州"))
        assertNull(waySubject("海口东站附近酒店","海口市"))
        assertNull(waySubject("文昌站","杭州"))
        assertNull(waySubject("酒店","北京"))
        assertNull(waySubject("日月湾",null))
        assertNull(waySubject("海口站 → 海口东站","海口市"))
    }
}
