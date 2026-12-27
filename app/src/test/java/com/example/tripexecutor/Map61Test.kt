package com.example.tripexecutor

import androidx.compose.ui.geometry.Offset
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import org.junit.Assert.*
import org.junit.Test

class Map61Test {
    private val a = GeoPoint(30.0, 120.0)
    private val m = GeoPoint(30.001, 120.0)
    private val z = GeoPoint(30.002, 120.0)

    private fun item(id: String, name: String = "西湖风景区") =
        ItemEntity(id, "trip", "d", PoolState.SCHEDULED, ItemType.SIGHTSEEING, name,
            city = "杭州", sortOrder = 1, createdAt = "", updatedAt = "")

    @Test fun unlocatedImportsCanAvoidLegWorkWithoutDiscardingRealSources() {
        val raw = item("raw", "第 2 天的演练地点 5").copy(city = null, sourceType = "导入")
        assertTrue(raw.needsRoadHint(null))
        assertFalse(raw.needsRoadHint("杭州"))
        val known = listOf(raw.copy(type = ItemType.TRANSPORT), raw.copy(type = ItemType.TRANSIT),
            raw.copy(title = "杭州→上海"), raw.copy(boarding = "杭州站"), raw.copy(dropoff = "上海站"),
            raw.copy(city = "杭州"), raw.copy(address = "海口东站"), raw.copy(latitude = 30.0),
            raw.copy(longitude = 120.0), raw.copy(latitude = 30.0, longitude = 120.0, datum = "WGS84"))
        assertTrue(known.none { it.needsRoadHint(null) })
        assertEquals(ArrivalRoad.AUTOMATIC, raw.arrivalRoad())
        assertNull(raw.copy(approach = 0).arrivalRoad())
        assertNull(raw.copy(type = ItemType.TRANSIT).arrivalRoad())
        assertNull(raw.copy(sourceType = "导入｜抵达 公交").arrivalRoad())
        for ((label, mode) in listOf("打车" to ArrivalRoad.DRIVE, "驾车" to ArrivalRoad.DRIVE,
            "骑行" to ArrivalRoad.CYCLE, "步行" to ArrivalRoad.WALK)) {
            val to = raw.copy(id = "to", sourceType = "导入｜抵达 $label", type = ItemType.TRANSPORT,
                boarding = "杭州站", approach = 12)
            assertFalse(to.needsRoadHint(null))
            assertEquals(mode, to.arrivalRoad())
            assertEquals(mode.mode, roadKey(raw, to, a, z)?.mode)
        }
    }

    @Test fun everyVisibleDateHasATargetEvenWhenFiveHundredAndFortyVisitsCoincide() {
        val view = MapViewport(MapCamera(.5,.5,14f),360f,550f,550f)
        for (font in listOf(1f,1.6f,2f)) {
            val groups = (1..540).map { i ->
                DateCandidates(66f*font,listOf(DateTarget("d$i","s$i",Offset(180f,275f))))
            }
            val badges = dateBadges(view,groups,font)
            assertTrue(badges.size in 1..7)
            val shown = badges.flatMap { listOf(it.primary) + it.more }
            assertEquals(540,shown.size)
            assertEquals(groups.map { it.anchors.first() }.toSet(),shown.toSet())
            for ((i,badge) in badges.withIndex()) {
                val hit = badge.touch
                assertTrue(hit.top >= 0 && hit.bottom <= view.visible && hit.left >= 0 && hit.right <= view.width)
                assertTrue(hit.width >= 48f && hit.height >= 48f)
                assertTrue(badges.take(i).none { it.touch.overlaps(hit) })
            }
        }
    }

    @Test fun crowdedDatesCanUseAnotherVisibleStopBeforeSharingAMenu() {
        val view = MapViewport(MapCamera(.5,.5,14f),360f,550f,550f)
        val groups = (1..12).map { i ->
            val first = DateTarget("d$i","s$i",Offset(100f,265f))
            val alternatives = if (i < 12) listOf(first) else listOf(first,first.copy(itemId="edge",point=Offset(312f,355f)))
            DateCandidates(66f,alternatives)
        }
        val day = dateBadges(view,groups,1f).single { it.primary.dayId=="d12" }
        assertEquals("edge",day.primary.itemId)
        assertTrue(day.more.isEmpty())
    }

    @Test fun endpointVersionsOnlyInvalidateTheirOwnDayAndCity() {
        val visits = List(540) { i ->
            item("row-$i").copy(dayId="day-" + i/10, city=if (i % 2 == 0) "杭州" else "湖州")
        }
        val hints = visits.map { it.city } + "杭州"
        val initial = LongArray(visits.size)
        assertNull(changedMapRows(visits,hints,null,initial))
        assertTrue(changedMapRows(visits,hints,initial,initial.copyOf())!!.isEmpty())
        val gate = initial.copyOf().apply { this[123] = 1 }
        assertEquals(setOf(121,123,125,127,129),changedMapRows(visits,hints,initial,gate))
        val twoCities = gate.copyOf().apply { this[532] = 2 }
        assertEquals(setOf(121,123,125,127,129,530,532,534,536,538),changedMapRows(visits,hints,initial,twoCities))
    }

    @Test fun anEvictionDoesNotClearAVisibleSummaryAndANewKeyCannotInheritIt() = runBlocking {
        val road = RoadKey(a,z,"步行")
        val walk = RouteResult(listOf(a,m,z),4,228,false,"离线 OSM",startOffset=3,endOffset=1,stairs=true)
        val bike = road.copy(mode="骑行")
        val changes = flowOf(mapOf(road to walk), emptyMap(),
            mapOf(bike to walk.copy(distanceMeters=400)),
            mapOf(road to walk.copy(cached=true)),mapOf(road to walk.copy(distanceMeters=252)))
        val seen = changes.legSummaries(road).toList()
        assertEquals(listOf(228,252),seen.map { it.distanceMeters })
        assertTrue(seen.all { it.mode=="步行" && it.startOffset==3 && it.endOffset==1 && it.stairs })
        assertEquals(listOf(400),changes.legSummaries(bike).toList().map { it.distanceMeters })
        assertTrue(changes.legSummaries(road.copy(from=m)).toList().isEmpty())
        assertTrue(changes.legSummaries(road.copy(from=z,to=a)).toList().isEmpty())
    }

    @Test fun overviewKeepsOnlyFreshMeasurementsForTheCurrentGatesAndMode() {
        val now = 1_800_000_000_000L
        val required = (0 until 540).map { index ->
            val start = GeoPoint(30.0, 120.0 + index * .001)
            RoadKey(start, start.copy(latitude = 30.002), "步行")
        }.toSet()
        val measured = required.associateWith { key ->
            RouteResult(listOf(key.from, key.to), 5, 268, false, "OSRM", now)
        }
        val first = roadSnapshot(required, measured, emptyMap(), now)
        val last = required.last()
        val evicted = roadSnapshot(required, mapOf(last to measured.getValue(last)), first.evidence, now + 1)
        assertEquals(540, evicted.evidence.size)
        assertEquals(setOf(last), evicted.geometry.keys)
        val line = required.first().let { MapLine("d1", it.from, it.to, it) }
        assertEquals("268米", mapLength(2, 2, listOf(line), evicted.evidence))
        assertEquals(now + 86_400_000L, evicted.expiresAt)
        for (time in listOf(now - 1, now + 86_400_000L)) {
            val stale = roadSnapshot(required, measured, evicted.evidence, time)
            assertTrue(stale.geometry.isEmpty() && stale.evidence.isEmpty())
            assertNull(stale.expiresAt)
            assertTrue(mapLength(2, 2, listOf(line), stale.evidence).startsWith("直线"))
        }
        val changed = setOf(last.copy(from = m), last.copy(to = m),
            last.copy(from = last.to, to = last.from), last.copy(mode = "骑行"))
        assertTrue(roadSnapshot(changed, measured, first.evidence, now).evidence.isEmpty())
        assertTrue(roadSnapshot(required, emptyMap(), emptyMap(), now).evidence.isEmpty())
        val offline = measured.getValue(last).copy(checkedAt = 0L, source = "离线 OSM")
        val local = roadSnapshot(setOf(last), mapOf(last to offline), evicted.evidence, now + 90_000_000L)
        assertNull(local.expiresAt)
        assertEquals("离线 OSM", local.evidence.getValue(last).source)
    }

    @Test fun journeyCrossesTheDateLineOnTheShortSide() {
        val points = listOf(GeoPoint(-17.0, 179.75), GeoPoint(-17.1, -179.85)).map { it.project() }
        val fit = fitCamera(points, null, 360.0, 570.0, 68.0, 42.0)
        val view = MapViewport(fit, 360f, 570f, 552f)
        assertTrue(fit.zoom > 8f)
        assertEquals(216f, abs(view.x(points[0]) - view.x(points[1])), .1f)
        assertEquals(298f, (view.y(points[0]) + view.y(points[1])) / 2, .1f)
        assertTrue(points.all { view.x(it) in 52f..308f })
        for (p in points) {
            val q = view.at(view.x(p), view.y(p))
            assertEquals(p.first, q.first, 1e-8)
            assertEquals(p.second, q.second, 1e-8)
        }
    }

    @Test fun pinchKeepsTheSameLocationAndDragWrapsLongitude() {
        val camera = MapCamera(.99999, .52, 13f)
        val view = MapViewport(camera, 360f, 340f, 322f)
        val p = view.at(280f, 100f)
        val moved = camera.move(-44.0, 16.0, 100.0, -70.0, 2f)
        val after = MapViewport(moved, view.width, view.height, view.visible)
        assertEquals(236f, after.x(p), .02f)
        assertEquals(116f, after.y(p), .02f)
        assertTrue(moved.x in 0.0..0.001)
        assertEquals(14f, moved.zoom, 0f)
        assertTrue(fitCamera(emptyList(), null, 0.0, 0.0, 100.0, 200.0).zoom.isFinite())
    }

    @Test fun denseGridDoesNotLoseItemsOnZoomOrSelection() {
        val pins = List(540) { PinPosition(it, (it % 18) * 10f, (it / 18) * 10f) }
        val groups = groupPins(pins, 372)
        assertEquals(372, groups.first().centre.index)
        assertEquals(pins.indices.toList(), groups.flatMap { it.indices }.sorted())
        val duplicate = groupPins(List(7) { PinPosition(it, 166f, 100f) }, -1).single()
        assertFalse(duplicate.separable(List(7) { a.project() }))
        assertEquals("7处", clusterLabel(duplicate.indices, false))
        assertEquals("2-3", clusterLabel(listOf(2, 3), true))
        assertEquals("2处", clusterLabel(listOf(1, 3), true))
        assertEquals("2处", clusterLabel(listOf(null, 2), true))
    }

    @Test fun aLongDottedLineIsClippedBeforeItIsDrawn() {
        val end = Offset(100f, 100f)
        val (left, right) = requireNotNull(clippedLine(Offset(-1_000_000f, 100f), end, 360f, 480f))
        assertEquals(-5f, left.x, .2f)
        assertEquals(end, right)
        assertNull(clippedLine(Offset(80f, -30f), Offset(350f, -10f), 360f, 480f))
    }

    @Test fun automaticSuggestionsRejectPrivateImportsAndTicketEndpoints() {
        val public = item("a")
        assertTrue(public.eligibleForAutomaticRouting("杭州"))
        assertFalse(public.copy(latitude = a.latitude, longitude = a.longitude, datum = "WGS84")
            .eligibleForAutomaticRouting("杭州"))
        assertFalse(public.copy(title = "父母家里").eligibleForAutomaticRouting("杭州"))
        assertFalse(public.copy(sourceVisit = "{}").eligibleForAutomaticRouting("杭州"))
        assertFalse(public.copy(sourceType = "手动落点｜抵达 步行").eligibleForAutomaticRouting("杭州"))
        assertFalse(public.copy(sourceType = "导入").eligibleForAutomaticRouting("杭州"))
        assertEquals("杭州|西湖风景区", public.automaticMapLookup("杭州"))
        for (sensitive in listOf(public.copy(tripId = "preview"), public.copy(sourceType = "HTML｜抵达步行"),
            public.copy(sourceType = "导入｜OPENAI"), public.copy(sourceType = "LOCAL"),
            public.copy(sourceText = "本地导入的原文"), public.copy(sourceType = "｜抵达步行", sourceText = "本地导入的原文"))) {
            assertNull(sensitive.automaticMapLookup("杭州"))
            assertFalse(sensitive.eligibleForAutomaticRouting("杭州"))
        }
        assertFalse(public.copy(type = ItemType.HOTEL).eligibleForAutomaticRouting("杭州"))
        assertFalse(public.copy(purchased = true).eligibleForAutomaticRouting("杭州"))
        assertFalse(public.copy(boarding = "杭州东站").eligibleForAutomaticRouting("杭州"))
    }

    @Test fun aRouteIsSpecificToDirectionCoordinatesProfileAndTravelDay() {
        val from = item("a")
        val to = item("b")
        val road = requireNotNull(roadKey(from, to, a, z))
        assertEquals("步行", road.mode)
        assertNotEquals(road, roadKey(from, to, z, a))
        assertNotEquals(road, roadKey(from, to, a, m))
        assertEquals("驾车", roadKey(from, to.copy(sourceType = "建议｜抵达 驾车"), a, z)?.mode)
        val taxi=roadKey(from, to.copy(sourceType = "建议｜抵达 打车"), a, z)
        assertEquals("驾车", taxi?.mode)
        assertEquals(taxi,roadKey(from,to.copy(sourceType="建议｜抵达 驾车"),a,z))
        assertNotEquals(road, road.copy(receipt = "second-visit"))
        assertEquals("骑行", roadKey(from, to.copy(sourceType = "建议｜抵达 骑行"), a, z)?.mode)
        assertNull(roadKey(from, to.copy(dayId = "other"), a, z))
        assertNull(roadKey(from, to.copy(approach = 8), a, z))
        assertNull(roadKey(from, to.copy(sourceType = "建议｜抵达 公交"), a, z))
        assertNull(roadKey(from, to, a, a))
        assertNull(roadKey(from, to, a, GeoPoint(Double.NaN, 121.0)))
    }

    @Test fun unresolvedStopAndOvernightBreakTheLineAndTicketsKeepBothEnds() {
        val from = item("a")
        val ticket = item("b").copy(type = ItemType.TRANSPORT, boarding = "杭州东站", dropoff = "上海虹桥站")
        val to = item("c")
        val list = listOf(from, ticket, to)
        val lines = itineraryLines(list, listOf(a, z, m), listOf(null, m, null))
        assertEquals(listOf(a to m, m to z, z to m), lines.map { it.origin to it.end })
        assertNull(lines[1].road)
        val pins = stationPins(list, listOf(a.project(), z.project(), m.project()),
            listOf(null, m.project(), null), mapOf("a" to 1, "c" to 2), setOf(0))
        assertEquals(listOf(1, null, null, 2), pins.map { it.number })
        assertEquals("杭州东站", pins.single { it.departure }.name)
        assertEquals("上海虹桥站", pins.single { !it.departure && it.item.id == "b" }.name)
        assertTrue(pins.first().area)
        assertTrue(itineraryLines(listOf(from, item("unknown"), to), listOf(a, null, z), List(3) { null }).isEmpty())
        assertTrue(itineraryLines(listOf(from, to.copy(dayId = "next")), listOf(a, z), List(2) { null }).isEmpty())
        assertNull(itineraryLines(listOf(from, to), listOf(a, z), List(2) { null }, setOf(1)).single().road)
        assertNull(itineraryLines(listOf(from, to.copy(sourceType = "｜抵达步行")), listOf(a, z),
            List(2) { null }, setOf(1)).single().road)
        assertTrue(mapLength(3, 3, lines, emptyMap()).startsWith("直线"))
        assertEquals("已定位 2/3", mapLength(3, 2, lines, emptyMap()))
    }

    @Test fun osrmRejectsASnapOrGeometryForDifferentEndpoints() {
        val key = RoadKey(a, z, "步行")
        val json = """{"code":"Ok","waypoints":[{"distance":1},{"distance":2}],
            "routes":[{"distance":245.1,"duration":181.0,"geometry":{"type":"LineString",
            "coordinates":[[120,30],[120,30.001],[120,30.002]]}}]}"""
        val route = parseOsrm(json.encodeToByteArray(), key, true, 8L)
        assertEquals(245, route.distanceMeters)
        assertEquals(4, route.durationMinutes)
        assertEquals(8L, route.checkedAt)
        assertEquals(listOf(a, m, z), route.points)
        for (bad in listOf(json.replace("30.002", "31.0"), json.replace("245.1", "50.0"),
            json.replace("30.001", "30.5"),
            json.replace("distance\":2}", "distance\":250}"), json.replace("Ok", "NoRoute"))) {
            assertTrue(runCatching { parseOsrm(bad.encodeToByteArray(), key, false, 5L) }.isFailure)
        }
    }

    private fun strip(start: Long, end: Long, from: GeoPoint, to: GeoPoint, flags: Int) =
        WalkTile(longArrayOf(start, end), arrayOf(from, to), intArrayOf(0, 1, flags), emptyList())

    @Test fun tileEdgesRespectDirectionStepsSlopeAndRealNodeIdentity() = runBlocking {
        val graph = WalkGraph(listOf(strip(1, 2, a, m, 5), strip(2, 3, m, z, 11)))
        val route = requireNotNull(graph.route(a, z))
        assertTrue(route.stairs)
        assertTrue(route.slopes)
        assertEquals(4, route.minutes)
        assertEquals(listOf(a, m, z), route.points)
        assertNull(graph.route(z, a))
        val series = requireNotNull(graph.through(listOf(a, m, z)))
        assertEquals(2, series.legs.size)
        assertEquals(4, series.minutes)
        assertNull(graph.through(listOf(m, z, a)))
        assertNull(graph.through(listOf(a, m, z), avoidSteps = true))
        assertNull(graph.route(a, z, avoidSteps = true))
        val bridge = WalkGraph(listOf(strip(1, 2, a, m, 3), strip(4, 3, m, z, 3)))
        assertNull(bridge.route(a, z))
        assertNull(graph.route(GeoPoint(29.95, 120.0), z))
    }

    @Test fun routeSnapsToTheMiddleOfALongSegmentWithoutInventingVertexLinks() = runBlocking {
        val graph = WalkGraph(listOf(strip(1, 2, a, z, 1)))
        val p = GeoPoint(30.0006, 120.00002)
        val q = GeoPoint(30.0013, 120.00001)
        val path = requireNotNull(graph.route(p, q))
        assertEquals(78, path.metres)
        assertEquals(2, path.startOffset)
        assertEquals(1, path.endOffset)
        assertEquals(120.0, path.points.first().longitude, 1e-9)
        assertEquals(2, path.points.size)
        assertNull(graph.route(q, p))
        val steps = WalkGraph(listOf(strip(1, 2, a, z, 7)))
        assertNull(steps.route(p, q, avoidSteps = true))
    }

    @Test fun whenTheCentroidIsUnreachableOnlyOfferARealConnectedWalk() = runBlocking {
        val graph = WalkGraph(listOf(strip(1, 2, a, m, 3), strip(2, 3, m, z, 3)))
        val site = WalkSite(17, 0, z, WalkKind.SIGHT, "亭子")
        val gate = WalkSite(18, 0, a, WalkKind.GATE, "南门")
        val away = GeoPoint(30.01, 120.0)
        assertNull(graph.route(away, z))
        val one = requireNotNull(graph.alternative(away, site, listOf(gate, site), false, true))
        assertEquals(gate, one.start)
        assertEquals(site, one.end)
        assertEquals(listOf(a, m, z), one.path.points)
        assertNull(graph.alternative(away, site, listOf(gate, site), false, false))
        val bridge = WalkGraph(listOf(strip(1, 2, a, m, 3), strip(4, 5, m, z, 3)))
        assertNull(bridge.alternative(away, site, listOf(gate, site), false, true))
        val other = WalkSite(19, 0, away, WalkKind.SIGHT, "湖心")
        val two = requireNotNull(graph.alternative(a, other, listOf(site, other), false, false))
        assertNull(two.start)
        assertEquals(site, two.end)
    }

    @Test fun stepFreePreviewCanUseANearbyMappedPathAndReportsAnyOffset() = runBlocking {
        val parallelA = GeoPoint(a.latitude, a.longitude + .00008)
        val parallelZ = GeoPoint(z.latitude, z.longitude + .00008)
        val graph = WalkGraph(listOf(strip(1, 2, a, z, 7), strip(3, 4, parallelA, parallelZ, 3)))
        assertTrue(requireNotNull(graph.route(a, z)).stairs)
        val alternate = requireNotNull(graph.route(a, z, true))
        assertFalse(alternate.stairs)
        assertTrue(alternate.startOffset in 6..9 && alternate.endOffset in 6..9)
        assertEquals(listOf(parallelA, parallelZ), alternate.points)
    }

    @Test fun independentlyCompressedProductionTilesAreReadableInEveryRegion() {
        val root = listOf(File("src/main/assets/walk61"), File("app/src/main/assets/walk61")).first { it.isDirectory }
        val table = File(root, "index.tsv").readLines().map { it.split('\t') }
        val index = File(root, "index.tsv").useLines { WalkIndex.read(it) }
        assertTrue(index.nearby(0..0, -1..1).isEmpty())
        val provinces = table.groupBy { it[2] }
        assertTrue(provinces.size >= 9)
        for ((area, chunks) in provinces) {
            RandomAccessFile(File(root, "$area.bin"), "r").use { input ->
                var offset = 0L
                chunks.forEach { row ->
                    assertEquals(offset, row[3].toLong())
                    offset += row[4].toInt()
                }
                assertEquals(offset, input.length())
                val samples = listOf(chunks.first(), chunks.maxBy { it[4].toInt() }, chunks.last())
                for (row in samples) {
                    val y = row[0].toInt()
                    val x = row[1].toInt()
                    val id = index.nearby(y..y, x..x).single { it.province == area }
                    assertEquals(row[3].toLong(), id.offset)
                    assertEquals(row[4].toInt(), id.size)
                    input.seek(id.offset)
                    val data = ByteArray(row[4].toInt())
                    input.readFully(data)
                    val tile = WalkTile.decode(data)
                    assertTrue(tile.edges.isNotEmpty() || tile.sites.isNotEmpty())
                    for (p in tile.sites) {
                        assertEquals(row[0].toInt(), floor(p.point.latitude * 100 + 1e-7).toInt())
                        assertEquals(row[1].toInt(), floor(p.point.longitude * 100 + 1e-7).toInt())
                    }
                }
            }
        }
    }
}
