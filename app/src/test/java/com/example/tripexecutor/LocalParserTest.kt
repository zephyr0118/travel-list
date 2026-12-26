package com.example.tripexecutor

import com.example.tripexecutor.data.Confidence
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.domain.LocalParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalParserTest {
    @Test fun separateTravelAndNamedVenues() {
        val input=listOf("太原南站 高铁","地铁2号线","早餐面馆","公交308路","晋祠","步行","午餐","休息","打车","山西博物院","钟楼街购物","酒店入住")
        val parsed=LocalParser().parse(input.joinToString("\n"){"08:00 $it"}).days.single().items
        assertEquals(listOf(ItemType.TRANSIT,ItemType.TRANSPORT,ItemType.FOOD,ItemType.TRANSPORT,ItemType.SIGHTSEEING,
            ItemType.TRANSPORT,ItemType.FOOD,ItemType.FREE_TIME,ItemType.TRANSPORT,ItemType.SIGHTSEEING,ItemType.SHOPPING,ItemType.HOTEL),parsed.map{it.type})
        for(place in listOf("中山路步行街","火车博物馆","轮渡码头","太原火车站","地铁站")){
            assertEquals(ItemType.SIGHTSEEING,LocalParser().parse("15:00 $place 30分钟").days.single().items.single().type)
        }
    }
    @Test fun `AC09 parses multi day times duration and transit`() {
        val parsed = LocalParser().parse("""
            Day 1 - 大阪 2026-10-01
            08:17 大阪城 游览90min
            下午 道顿堀 → 梅田 地铁 30min
            第二天 - 京都
            09:00-10:30 清水寺
            晚上 祇园晚餐 一个半小时
            DAY3 奈良
            10:00 奈良公园 1.5h
        """.trimIndent())
        assertEquals(3, parsed.days.size)
        assertEquals("08:17", parsed.days[0].items[0].startTime)
        assertEquals(90, parsed.days[0].items[0].durationMinutes)
        assertEquals(ItemType.TRANSPORT, parsed.days[0].items[1].type)
        assertEquals(90, parsed.days[1].items[1].durationMinutes)
        assertTrue(parsed.days.flatMap { it.items }.all { it.confidence in Confidence.entries })
    }

    @Test fun `overlong source is rejected without truncating silently`() {
        val error = runCatching { LocalParser().parse("x".repeat(100_001)) }.exceptionOrNull()
        assertTrue(error?.message?.contains("100,000") == true)
    }
}
