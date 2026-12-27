package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.publicDraftPlaces
import org.junit.Assert.assertEquals
import org.junit.Test

class DraftMediaTest {
    @Test fun deduplicatePublicTitlesOnly() {
        val public=ParsedItem("山西博物院",notes="个人备注不外发",address="私人联系地址")
        val plan=StructuredItinerary(days=listOf(
            ParsedDay(1,city="太原市",items=listOf(
                public,public.copy(notes="不重复"),ParsedItem("朋友家附近"),ParsedItem("私人公寓"),
                ParsedItem("不公开",ItemType.NOTE),ParsedItem("太原站",ItemType.TRANSIT),
                ParsedItem("古城酒店",ItemType.HOTEL),ParsedItem("晋祠",alternative=true))),
            ParsedDay(2,items=listOf(ParsedItem("未提供城市"),ParsedItem("个园",city="扬州")))))
        assertEquals(linkedSetOf("太原|山西博物院","扬州|个园"),plan.publicDraftPlaces())
    }
}
