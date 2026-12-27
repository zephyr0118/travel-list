package com.example.tripexecutor

import com.example.tripexecutor.provider.*
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class Map61StreetTest {
    private fun point(x: Int) = GeoPoint(30.0, 110.0 + x * .001)
    private fun node(id: Int, pos: Int = id) = StreetNode(id.toLong(), point(pos))

    @Test fun orientByNeighbouringStationsAndOnlyFollowAContinuousStreet() = runBlocking {
        val a = StreetRun(15, 3, listOf(node(1), node(2), node(3)))
        val b = StreetRun(25, 3, listOf(node(5), node(4), node(3)))
        val normal = requireNotNull(streetRoute(listOf(a,b), point(0), point(6)))
        assertEquals("东", normal.direction)
        assertEquals(listOf(15L, 25L), normal.sources)
        assertEquals((1..5).map(::point), normal.path.points)
        val backward = requireNotNull(streetRoute(listOf(a,b), point(6), point(0)))
        assertEquals(normal.path.points.reversed(), backward.path.points)
        assertEquals("西", backward.direction)
        assertEquals(normal.path.points, streetRoute(listOf(a,b), null, point(6))?.path?.points)
        assertEquals(normal.path.points, streetRoute(listOf(a,b), point(0), null)?.path?.points)
        // Identical coordinate, different OSM node. No imaginary bridge.
        val split = b.copy(nodes = listOf(node(5), node(4), node(30,3)))
        val partial = requireNotNull(streetRoute(listOf(a,split), point(0), point(6)))
        assertEquals(3, partial.path.points.size)
        assertEquals(1, partial.sources.size)
        assertNull(streetRoute(listOf(a.copy(flags=1)), point(3), point(1)))
        assertNull(streetRoute(listOf(a.copy(flags=7)), point(1), point(3), avoidSteps=true))
        assertNull(streetRoute(listOf(a),point(1),point(1)))
    }

    @Test fun productionStreetGeometryHasRealBlockedNodeAndBothWalkingDirections() = runBlocking {
        val file = listOf(File("src/main/assets/walk61"), File("app/src/main/assets/walk61"))
            .first { it.isDirectory }.resolve("streets.bin")
        val ids = setOf(166164157L, 904695157L)
        val runs = file.inputStream().use { StreetIndex.read(it, ids) }
        assertEquals(ids, runs.map { it.way }.toSet())
        assertFalse(runs.any { it.nodes.any { n -> n.id == 8401750907L } })
        val landmark = GeoPoint(24.917327, 118.581074)
        val crossroad = GeoPoint(24.915315, 118.586484)
        val east = requireNotNull(streetRoute(runs, landmark, crossroad))
        assertEquals(listOf(166164157L), east.sources)
        assertEquals(559, east.path.metres)
        assertEquals(10, east.path.minutes)
        assertEquals("东", east.direction)
        assertEquals(GeoPoint(24.916103, 118.581010), east.start)
        assertEquals(crossroad, east.end)
        val west = requireNotNull(streetRoute(runs, crossroad, landmark))
        assertEquals(east.path.points.reversed(), west.path.points)
        val points = streetFeatures(east.path, listOf(
            Site("定心塔", GeoPoint(24.915161,118.583653),"n12173059642",1,"tower"),
            Site("镇国塔", GeoPoint(24.916450,118.581919),"w904695151",1,"tower"),
            Site("远方地标", point(0),"n11",1,"tower")))
        assertEquals(listOf("镇国塔","定心塔"), points.map { it.site.name })
        assertTrue(points.all { it.offset <= 100 && it.along in 1 until 559 })
        val data = file.inputStream().use { it.readNBytes(18) }
        assertTrue(runCatching { StreetIndex.read(ByteArrayInputStream(data), ids) }.isFailure)
    }

    @Test fun exactNamesNeedLocalEvidenceAndCannotMakeAnAttractionOrStationIntoAGate() = runBlocking {
        val root = listOf(File("src/main/assets/walk61"), File("app/src/main/assets/walk61"))
            .first { it.isDirectory }
        val keys = root.resolve("streetkeys.bin").inputStream().use { StreetNames.read(it) }
        val title = "南锣鼓巷"
        val refs = keys.find(title)
        assertEquals(setOf(4922662L), refs)
        assertTrue(keys.find("南锣鼓").isEmpty())
        assertTrue(keys.find("南锣鼓巷附近").isEmpty())
        val runs = root.resolve("streets.bin").inputStream().use { StreetIndex.read(it, refs) }
        val marker = Site(title, GeoPoint(39.932149,116.396830), "n4315893490", 1, "attraction")
        val empty = LocalResolution(null, emptyList(), PlaceIssue.NONE)
        val centre = GeoPoint(39.9075,116.39723)
        val near = listOf(marker.point)
        assertNull(selectStreet(title, empty, refs, runs, emptyList(), centre))
        assertNull(selectStreet(title, empty, refs, runs, near, GeoPoint(31.23,121.47)))
        assertNull(selectStreet(title, empty, refs, runs, near, null))
        assertNull(selectStreet(title, empty, refs, runs, near, centre, "w99"))
        assertNull(selectStreet(title, empty.copy(issue=PlaceIssue.CONFLICT), refs, runs, near, centre))
        val station = marker.copy(kind="station")
        assertNull(selectStreet(title, LocalResolution(station,listOf(station),PlaceIssue.READY), refs, runs, near, centre))
        val match = LocalResolution(marker,listOf(marker),PlaceIssue.READY)
        val selected = requireNotNull(selectStreet(title,match,refs,runs,emptyList(),centre))
        val actual = requireNotNull(streetRoute(selected.runs,null,null))
        assertEquals(819, actual.path.metres)
        assertEquals("北", actual.direction)
        assertNotEquals(marker.point, actual.start)
        assertEquals(selected, selectStreet(title, empty, refs, runs, near, centre))
        val bytes = root.resolve("streetkeys.bin").inputStream().use { it.readNBytes(10) }
        assertTrue(runCatching { StreetNames.read(ByteArrayInputStream(bytes)) }.isFailure)
    }

    @Test fun repeatedGeometryReadsShareRealAndFilteredWaysAndRetryLoadErrors() = runBlocking {
        val cache = StreetRunCache(4)
        val requests = mutableListOf<Set<Long>>()
        suspend fun read(ids: Set<Long>): List<StreetRun> {
            requests += ids
            yield()
            return ids.filter { it != 5L }.map { StreetRun(it,3,listOf(node(1),node(2))) }
        }
        val first = async { cache.get(setOf(5,2,1), ::read) }
        val second = async { cache.get(setOf(1,5,2), ::read) }
        assertEquals(listOf(1L,2L),first.await().map { it.way })
        assertEquals(first.await(),second.await())
        assertEquals(1,requests.size)
        cache.get(setOf(2,3), ::read)
        assertEquals(setOf(3L),requests.last())
        cache.get(setOf(1,3), ::read)
        assertEquals(setOf(1L),requests.last())
        assertTrue(runCatching { cache.get(setOf(11)) { throw java.io.IOException() } }.isFailure)
        assertEquals(11L, cache.get(setOf(11), ::read).single().way)
    }

    @Test fun compactStreetSelectionExcludesNamesakesAndUnrelatedFeatureRoles() {
        val a = Site("同名街", point(1), "w1", 0, "street")
        val other = a.copy(point=point(40),id="w2")
        val b = a.copy(point=point(3),id="w3")
        val c = a.copy(point=point(7),id="w4",name="另一街")
        val d = a.copy(id="w5",kind="gate")
        assertEquals(setOf(1L,3L),streetWays(a,listOf(a,other,b,c,d)))
        assertTrue(streetWays(d,listOf(a,b)).isEmpty())
    }
}
