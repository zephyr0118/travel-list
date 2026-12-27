package com.example.tripexecutor

import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.Site
import com.example.tripexecutor.provider.accessFacts
import org.junit.Assert.*
import org.junit.Test

class MapAccessTest {
    private val p = GeoPoint(30.0, 110.0)
    private val train = Site("市民广场", p, "n1", 1, "station", "甲区")
    private val metro = train.copy(id = "n2", kind = "metro", entity = "Q358")
    private val exit = Site("C · 出入口", p.copy(latitude = 29.999), "n3", 1, "subway_entrance",
        parentName = metro.name, parentId = metro.id)

    @Test fun onlyProvenRelationshipsSurviveAndDoNotProveAnInterchange() {
        assertNull(accessFacts(listOf(train), listOf(exit)))
        assertNull(accessFacts(listOf(train), listOf(exit.copy(parentId = train.id))))
        val report = requireNotNull(accessFacts(listOf(train, metro), listOf(exit)))
        assertTrue("铁路 市民广场" in report && "地铁 市民广场" in report)
        assertTrue("C口（主体图点南侧）" in report)
        assertTrue("换乘与通行需另核" in report)
        val next = metro.copy(id = "w4", point = p.copy(longitude = 110.004))
        val same = requireNotNull(accessFacts(listOf(metro,next),emptyList()))
        assertTrue("关联同一站条目" in same)
        for (other in listOf(next.copy(entity = "Q9"),next.copy(point = GeoPoint(31.5,110.0)))) {
            val ambiguous = requireNotNull(accessFacts(listOf(metro,other),emptyList()))
            assertTrue("同名图点" in ambiguous)
            assertFalse("同一站条目" in ambiguous)
        }
    }

    @Test fun reviewRejectsUntrustedIdentifiersUnsupportedBusinessesAndContactStrings() {
        assertNull(accessFacts(listOf(metro),emptyList()))
        val doors = listOf(exit.copy(name = "https://invalid.example", id = "n42"),
            exit.copy(id = "private"), exit.copy(name = "00000123", id = "w18"),
            exit.copy(name = "A\nB", id = "n16"), exit.copy(name = "D口", id = "n5", parentId = "n999"))
        assertNull(accessFacts(listOf(metro), doors))
        assertNull(accessFacts(listOf(metro.copy(id = "manual")),listOf(exit.copy(parentId = "manual"))))
        assertNull(accessFacts(listOf(train.copy(kind = "hotel"), metro),emptyList()))
        val attraction = train.copy(kind = "attraction")
        val label = requireNotNull(accessFacts(listOf(attraction), listOf(
            exit.copy(parentId = train.id, kind = "exit", name = "南门"))))
        assertTrue("南门 出口" in label)
        assertFalse("入口" in label)
    }
}
