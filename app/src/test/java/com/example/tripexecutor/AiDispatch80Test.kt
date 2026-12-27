package com.example.tripexecutor.ui

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AiDispatch80Test {
    private fun read(text:String)=Json.parseToJsonElement(text).jsonObject.aiDispatchReceipt()

    @Test fun attemptsDoNotDoubleCountTheirOwnDecisions() {
        val row=read("""{"dispatch":{
            "attempts":[
              {"provider":"amap","endpoint":"walk","kind":"request","outcome":"ok","attempts":3,"units":3},
              {"provider":"amap","endpoint":"walk","kind":"request","outcome":"unsent","attempts":1,"units":1},
              {"provider":"amap","endpoint":"walk","kind":"request","outcome":"timeout","attempts":2,"units":2}],
            "decisions":[
              {"provider":"amap","endpoint":"walk","outcome":"sent","n":5},
              {"provider":"amap","endpoint":"walk","outcome":"unsent","n":1},
              {"provider":"amap","endpoint":"walk","outcome":"joined","n":4},
              {"provider":"amap","endpoint":"walk","outcome":"hit","n":7},
              {"provider":"amap","endpoint":"walk","outcome":"budget","n":1}]
        }}""").single()
        assertEquals("高德地图 · 步行",row.label)
        assertEquals(5L,row.attempts)
        assertEquals(5L,row.estimates.getValue("request"))
        assertEquals(2L,row.uncertain)
        assertEquals(7L,row.reused)
        assertEquals(4L,row.joined)
        assertEquals(2L,row.withheld)
    }

    @Test fun mcpUpperBoundAndLocalOperationsAreSeparate() {
        val rows=read("""{"dispatch":{"attempts":[
            {"provider":"rail","endpoint":"timetable","kind":"mcp_max","outcome":"ok","attempts":2,"units":12},
            {"provider":"notes","endpoint":"compare_selected","kind":"local","outcome":"ok","attempts":3,"units":3}
        ]}}""")
        assertEquals(2L,rows.first().attempts)
        assertTrue("最多 12 次工具操作" in rows.first().summary)
        assertEquals(0L,rows.last().attempts)
        assertEquals(3L,rows.last().local)
        assertTrue(rows.last().estimates.isEmpty())
    }

    @Test fun untrustedNamesAndBadCountsDoNotLeakOrInventCharges() {
        val row=read("""{"dispatch":{"attempts":[
            {"provider":"PRIVATE","endpoint":"PRIVATE","kind":"PRIVATE","attempts":1,"units":0},
            {"provider":"rail","endpoint":"stations","kind":"request","attempts":-10,"units":30},
            null
        ],"decisions":[{"provider":"notes","outcome":"hit","n":9223372036854775807}]}}""").single()
        assertFalse("PRIVATE" in row.label+row.summary)
        assertTrue(row.unknownUnits)
        assertTrue(row.estimates.isEmpty())
        assertTrue(read("{}").isEmpty())
    }

    @Test fun ticketMarkerDoesNotReplaceTheGuide() {
        val guide="第一天\n@@TICKET {test:true}\n第二天\n@@PLAN hidden".safeCloudGuide(emptyList())
        assertEquals("第一天\n第二天",guide)
    }

    @Test fun localRetrievalTimeCannotExtendPlanningDuration(){
        val accepted=CloudEvent(1,1_750_000_000L,"accepted","已接收",1)
        val done=CloudEvent(20,1_750_000_080L,"completed","成稿",2)
        val job=CloudJob("k","s","旅行",1_750_000_000_000L,
            remote="synthetic",version=2,status="completed",updated=1_750_012_345L,
            events=listOf(accepted,done))
        assertEquals("云端接收到成稿共 1 分 20 秒（含等待）",job.completedInterval())
        assertNull(job.copy(version=3).completedInterval())
        assertNull(job.copy(status="running").completedInterval())
        assertNull(job.copy(events=listOf(done)).completedInterval())
        assertNull(job.copy(events=listOf(accepted,done.copy(ts=accepted.ts-1))).completedInterval())
    }

    @Test fun estimatedOrPartialAmountsCannotBeDisplayedAsSettlement(){
        val estimate=Json.parseToJsonElement("""{"charge":{"amount":3,"currency":"CNY","estimated":true}}""")
        val partial=Json.parseToJsonElement("""{"unknown":1,"charge":{"amount":3,"currency":"CNY"}}""")
        assertNull(estimate.jsonObject.cloudMeter().charge)
        assertNull(partial.jsonObject.cloudMeter().charge)
    }
}
