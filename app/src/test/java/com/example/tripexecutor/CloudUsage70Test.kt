package com.example.tripexecutor.ui

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CloudUsage70Test {
    @Test fun chatAndResponseCountsNeverDoubleCountCachedOrReasoningSubsets(){
        val chat=Json.parseToJsonElement("""
            {"prompt_tokens":8000,"completion_tokens":1100,"total_tokens":9100,
             "prompt_tokens_details":{"cached_tokens":6000},"completion_tokens_details":{"reasoning_tokens":200}}
        """).jsonObject.cloudMeter()
        val response=Json.parseToJsonElement("""
            {"input_tokens":8000,"output_tokens":1100,"input_tokens_details":{"cached_tokens":6000},
             "output_tokens_details":{"reasoning_tokens":200}}
        """).jsonObject.cloudMeter()
        assertEquals(chat,response)
        assertEquals(9100L,chat.total)
        assertEquals(2000L,chat.uncached)
        assertEquals(6000L,chat.cached)
        assertEquals(200L,chat.reasoning)
        assertNull(chat.charge)
    }

    @Test fun partialUsageDoesNotClaimAZeroOrKnownBill(){
        val value=Json.parseToJsonElement("""
            {"input":100,"output":25,"total":125,"cached":40,"uncachedInput":null,
             "unknown":2,"rounds":3,"charge":null,"reasoning":4}
        """).jsonObject.cloudMeter()
        assertNull(value.charge)
        assertNull(value.uncached)
        assertTrue(value.summary().contains("已知 125"))
        assertTrue(value.summary().contains("2 次用量待确认"))
        assertFalse(value.summary().contains("免费"))
        assertNull(JsonObject(emptyMap()).cloudMeter().total)
    }

    @Test fun impossibleSubsetsOrUnattributedAmountsStayUnknown(){
        val input=buildJsonObject{
            put("input",7);put("cached",9);put("output",3);put("reasoning",30)
            put("charge","0.02")
        }
        val meter=input.cloudMeter()
        assertNull(meter.charge)
        assertNull(meter.cached)
        assertNull(meter.uncached)
        assertNull(meter.reasoning)
        assertEquals(10L,meter.total)
        val charge=buildJsonObject{put("currency","CNY");put("amount","0.25")}
        assertEquals("0.25 CNY",JsonObject(input+("charge" to charge)).cloudMeter().charge)
    }
}
