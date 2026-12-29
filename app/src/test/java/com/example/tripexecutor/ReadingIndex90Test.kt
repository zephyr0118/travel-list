package com.example.tripexecutor.ui

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ReadingIndex90Test {
    private val rows=listOf(buildJsonObject{
        put("id","one");put("title","清晖园");put("type","SIGHTSEEING")
    })
    private val packet=Json.parseToJsonElement("""
      {"readingIndex":[{"id":"one","refs":[
        {"n":2,"paragraph":3,"topics":["开放","https://unknown"],"signal":"closed","date":"2026-01-12"},
        {"n":0,"paragraph":1,"topics":["摄影"],"signal":"open","date":"手机号"},
        {"n":4,"paragraph":0,"topics":["交通"]},{"n":5,"paragraph":2,"topics":["下单"]}]},
        {"id":"two","refs":[{"n":1,"paragraph":2,"topics":["餐饮"]}]}]}
    """).jsonObject

    @Test fun indexIsOnlyAReferenceAndNeverTrustsTextOrAmbiguousRows(){
        val index=packet.readingIndex(rows).single()
        assertEquals("清晖园",index.title)
        assertTrue(index.conflicting)
        assertEquals(2,index.references.size)
        val shown=index.references.joinToString{it.label()}
        assertTrue(listOf("资料 2","第 3 段","截图提取","2026-01-12").all{it in shown})
        assertFalse(listOf("下单","https","手机号").any{it in shown})
        assertTrue(packet.readingIndex(rows+rows).isEmpty())
        assertTrue(packet.readingIndex(emptyList()).isEmpty())
        assertTrue(JsonObject(emptyMap()).readingIndex(rows).isEmpty())
    }
}
