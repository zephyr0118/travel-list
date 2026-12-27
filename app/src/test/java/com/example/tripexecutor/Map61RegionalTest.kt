package com.example.tripexecutor

import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.PoolState
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class Map61RegionalTest {

    @Test fun footerReservesBothTouchTargetsAndTheFullProviderName() {
        for (width in 203..820 step 3) for (scale in listOf(.85f,1f,1.3f,1.6f,2f)) {
            for (detail in listOf(false,true)) {
                val space = mapFooterSpace(width.toFloat(),scale,detail)
                assertTrue(space.contentWidth(width.toFloat()) >= 84f)
                if (space.ownRow) {
                    assertTrue(!detail && width < 256)
                } else {
                    assertTrue(space.right >= 100)
                    if (!detail) assertTrue(space.left >= if (space.compactSwitch) 68f else 71.5f + 25 * scale)
                }
            }
        }
        val reference = mapFooterSpace(360f,1f,false)
        assertEquals(reference.left,reference.right)
        assertFalse(reference.compactSwitch || reference.ownRow)
    }

    @Test fun widerLevelsStopAtRealGeographyAndNeverZoomAnOverviewBackIn() {
        val area = contextZoom(360f,142.0)
        assertTrue(area in 4.5f..6.45f)
        for (start in listOf(18f,15f,13.2f,12.6f,11f,10f)) {
            var current = start
            var tries = 0
            while (true) {
                val next = widerMapLevel(current,area) ?: break
                assertTrue(next < current)
                current = next
                tries++
            }
            assertEquals(area,current)
            assertTrue(tries in 1..3)
        }
        assertNull(widerMapLevel(9.99f,area))
    }

    @Test fun walkIndexRejectsMalformedCellsAndDoesNotReusePrefixesAsRegionNames() {
        val valid = listOf("2427\t10940\tpark\t0\t55","2428\t10940\tpark\t55\t13",
            "2428\t10940\tparks\t0\t88","2428\t10941\tpark\t68\t12")
        val index = WalkIndex.read(valid.asSequence())
        assertEquals(listOf(WalkChunk("park",55,13),WalkChunk("park",68,12),WalkChunk("parks",0,88)),
            index.nearby(2428..2428, 10940..10941))
        for (bad in listOf("12\t41\tpark\t\t2","12\t\tpark\t0\t2","12\t41\t\t2\t2",
            "12\t41\tpark\t2147483648\t5","12\t41\tpark\t0\t3\t4",
            "12\t41\tpark\t0\t2a","12\t41\tpark\t-1\t2","12\t41\tpark\t0\t0",
            "12\t41\tpark\t0","99999\t41\tpark\t0\t5")) {
            assertTrue(bad,runCatching { WalkIndex.read(sequenceOf(bad)) }.isFailure)
        }
    }

    @Test fun collapsedIntercityHeaderUsesOnlyActualStationsAtTheOriginalScale() {
        val pairs = listOf(
            GeoPoint(32.087,118.798) to GeoPoint(36.064,120.311),
            GeoPoint(22.609,114.028) to GeoPoint(25.987,119.391),
            GeoPoint(-18.141,178.441) to GeoPoint(-13.832,-171.752),
        )
        for ((a,b) in pairs) for (width in listOf(320f,360f,420f,680f)) {
            val points = listOf(a.project(), b.project())
            val pose = dayProjection(points,null,points,width,790f,1f,104f)
            val p = requireNotNull(pose.compactPoint)
            assertTrue(p in points)
            fun viewport(height: Float, anchor: Float): MapViewport {
                val window = dayViewport(height, pose.middle, anchor, 1f)
                return MapViewport(pose.at(window), width, height, height-18)
            }
            val collapsed = viewport(122f, pose.compactAnchor)
            val moving = viewport(569f, pose.compactAnchor)
            val expanded = viewport(569f, 551f)
            assertEquals(pose.camera.zoom, expanded.camera.zoom, 0f)
            assertTrue(collapsed.x(p) in 57f..width-110)
            assertTrue(collapsed.y(p) in 54f..86f)
            for (point in points) {
                assertEquals(collapsed.y(point), moving.y(point), .01f)
                assertTrue(expanded.y(point) in 65f..480f)
            }
            assertNull(dayProjection(points,null,emptyList(),width,790f,1f,104f).compactPoint)
        }
        val london = GeoPoint(51.51,-.12).project()
        val noStops = dayProjection(emptyList(),london,emptyList(),360f,790f,1f,104f)
        assertNull(noStops.compactPoint)
        val window = dayViewport(122f,noStops.middle,noStops.compactAnchor,1f)
        assertEquals(68f,MapViewport(noStops.at(window),360f,122f,104f).y(london),.05f)
        val city = listOf(GeoPoint(32.0731,118.798), GeoPoint(32.0452,118.7922)).map { it.project() }
        val pose = dayProjection(city,null,city,360f,790f,1f,104f)
        assertNull(pose.compactPoint)
        assertEquals(pose.middle, pose.compactAnchor, 0f)
    }

    @Test fun overviewFallsBackToTheDepartureButDoesNotClaimAPartialDistance() {
        val ticket = ItemEntity("rail","trip","d",PoolState.SCHEDULED,ItemType.TRANSPORT,
            "动车",subtype="rail",boarding="南京站",dropoff="青岛站",sortOrder=1,createdAt="",updatedAt="")
        val start = GeoPoint(32.088724,118.791746).project()
        val finish = GeoPoint(36.065408,120.307665).project()
        val all = MapViewport(fitCamera(listOf(start, finish), null, 360.0, 380.0, 48.0, 48.0), 360f, 380f, 380f)
        val origin = MapViewport(MapCamera(start.first, start.second, 14f), 360f, 380f, 380f)
        val row = listOf(0)
        val rows = listOf(ticket)
        val known = listOf(finish)
        val left = listOf(start)
        val unknown = listOf<MapXY?>(null)
        assertEquals(all.projected(finish), dayAnchors(all, "d", row, rows, known, left).single().point)
        assertEquals(all.projected(start), dayAnchors(all, "d", row, rows, unknown, left).single().point)
        assertEquals(origin.projected(start), dayAnchors(origin, "d", row, rows, known, left).single().point)
        assertTrue(dayAnchors(origin, "d", row, rows, known, unknown).isEmpty())
        assertNull(partialTicketLabel(row, rows, known, left))
        assertEquals("起止点待核",partialTicketLabel(row, rows, unknown, unknown))
        assertEquals("出发点待核",partialTicketLabel(row, rows, known, unknown))
        assertEquals("抵达点待核",partialTicketLabel(row, rows, unknown, left))
        assertNull(partialTicketLabel(row,listOf(ticket.copy(boarding=null)),known,unknown))
        val amap = ticket.copy(latitude = 36.06, longitude = 120.31, datum = "GCJ-02")
        assertNull(partialTicketLabel(row, listOf(amap), unknown, left))
    }

    @Test fun shortDrawersAlwaysUncoverTheControlsWithoutBuryingTheDateRailOrCard() {
        for (height in listOf(280f, 310f, 320f, 360f, 420f, 480f, 509f))
            for (width in listOf(320f, 360f, 640f, 720f, 1024f))
                for (bottom in listOf(0f, 16f, 24f, 40f, 48f))
                    for (font in listOf(1f, 1.3f, 1.6f, 2f)) {
                        val layout = dayDockSpace(height, width, bottom, font)
                        val middle = dayMiddle(height, font)
                        assertTrue(middle > 82f && middle < layout.lower)
                        assertTrue(layout.lower > 145f)
                        val available = height - layout.lower - bottom - 24
                        val tabs = maxOf(40f, 12f + 18f * font) + 10.5f
                        val pager = if (layout.sideBySide) available else available - tabs
                        assertTrue(available >= tabs)
                        assertTrue(pager - 8f >= 48f)
                    }
        for (height in listOf(510f, 640f, 790f, 892f, 1024f)) for (font in listOf(1f, 1.6f, 2f))
            for (bottom in listOf(0f, 24f, 36f)) {
                val layout = dayDockSpace(height,360f,bottom,font)
                val reserved = 240f + maxOf(0f, bottom - 24) + maxOf(0f, font - 1) * 84
                assertEquals(height - reserved, layout.lower, 0f)
                assertFalse(layout.sideBySide)
            }
    }

    @Test fun narrowSplitKeepsADotAndPrioritisesAReadableTitleWhereOneFits() {
        val pair = listOf(GeoPoint(30.0,115.0).project(), GeoPoint(30.0,120.0).project())
        for (width in listOf(200f, 220f, 245f, 260f, 320f)) for (font in listOf(1f, 1.6f, 2f)) {
            val pose = dayProjection(pair, null, pair, width, 660f, font, 104f)
            val window = dayViewport(122f, pose.middle, pose.compactAnchor, font)
            val view = MapViewport(pose.at(window), width, 122f, 104f)
            val p = requireNotNull(pose.compactPoint)
            assertTrue(p in pair)
            assertTrue(view.x(p) - 5.4f > 39f)
            assertTrue(view.x(p) <= width - 110)
            assertTrue(view.y(p) in 55f..90f)
        }
        val diagonal = listOf(GeoPoint(35.0,119.0).project(), GeoPoint(30.0,123.0).project())
        val pose = dayProjection(diagonal, null, diagonal, 320f, 660f, 2f, 104f)
        val window = dayViewport(122f, pose.middle, pose.compactAnchor, 2f)
        val view = MapViewport(pose.at(window), 320f, 122f, 104f)
        assertEquals(2, compactRoom(320f, view.x(diagonal[0]), 2f))
        assertTrue(compactRoom(320f, view.x(diagonal[1]), 2f) >= 3)
        assertEquals(diagonal[1], pose.compactPoint)
    }

    @Test fun aSavedAmapDestinationIsNotReportedAsAnUnknownPosition() {
        val row = ItemEntity("map","trip","day",PoolState.SCHEDULED,ItemType.SIGHTSEEING,
            "有高德坐标的地点",sortOrder=1,createdAt="",updatedAt="",latitude=31.22,longitude=121.48,datum="GCJ-02")
        assertTrue(row.amapOnly())
        assertFalse(row.copy(datum="WGS84").amapOnly())
        assertFalse(row.copy(longitude=null).amapOnly())
        assertFalse(row.copy(latitude=111.0).amapOnly())
        assertNull(row.worldPoint())
        val missing = listOf(1,3,4)
        val separate = setOf(1,4)
        assertEquals(MapNotice(3,"1站待定位"),mapNotice(missing,separate,-1,false))
        assertEquals(MapNotice(3,"抵达点待确认"),mapNotice(missing,separate,3,true))
        assertEquals(MapNotice(1,"仅高德坐标"),mapNotice(missing,separate,1,true))
        assertEquals(MapNotice(1,"2站仅高德坐标"),mapNotice(listOf(1,4),separate,-1,false))
    }

    @Test fun streetPermissionAloneCannotBlankAnUncoveredCityWhileOffline() {
        val street = MapCamera(.49,.33,12.6f)
        val physical = MapCamera(.49,.328,5.8f)
        val pan = MapCamera(.48,.34,7f)
        for (ready in listOf(true,false)) {
            assertEquals(LayerCameras(physical,null),layerCameras(street,physical,null,false,ready))
            assertEquals(LayerCameras(pan,null),layerCameras(street,physical,pan,false,ready))
            assertEquals(LayerCameras(pan,pan),layerCameras(street,physical,pan,true,ready))
            assertEquals(LayerCameras(street,street),layerCameras(street,null,null,true,ready))
        }
        val events = listOf(false,true,false,false,true)
        val phases = events.map { layerCameras(street,physical,null,true,it) }
        assertEquals(events,phases.map { it.aligned })
        assertEquals(listOf(physical,street,physical,physical,street),phases.map { it.display })
        assertEquals(listOf(street),phases.map { it.request }.distinct())
        assertNull(layerCameras(street,null,pan.copy(zoom=.5f),true,true).request)
    }

    @Test fun aSingleRasterCanCoverTheSourceAndDestinationThroughTheWholeSelection() {
        for (width in listOf(320f,360f,420f,680f)) for (x in listOf(.00001,.38,.99999)) {
            val origin = MapViewport(MapCamera(x,.49,7f),width,569f,551f)
            val point = origin.at(width*.19f,419f)
            val tap = StationTap("trip","day","station",point,false,origin)
            fun verify(move: StationTap,height: Float,target: Double) {
                val span = requireNotNull(move.sweep(height,target))
                assertFalse(span.encloses(span.copy(height=span.height+100)))
                assertFalse(span.encloses(span.copy(camera=span.camera.copy(zoom=8f))))
                for (margin in listOf(1.20f,1.24f,1.26f)) {
                    val ratio = rasterRatio(span.width*margin*3,span.height*margin*3,2048f,4L*1024*1024)
                    val frame = MapCoverage(span.camera.x,span.camera.y,span.scale*3*ratio,
                        (span.width*margin*3*ratio).toInt(),(span.height*margin*3*ratio).toInt(),span.scale*3)
                    for (i in 0..30) {
                        val camera = move.camera(height,target,i / 30f)
                        assertTrue(span.encloses(MapViewport(camera,width,height,height)))
                        assertTrue(frame.score(camera.x,camera.y,camera.scale()*3,width*3,height*3,height*3) >= 2)
                    }
                }
            }
            verify(tap,790f,185.5)
            val detail = MapViewport(tap.camera(790f,185.5,1f),width,790f,316f)
            verify(tap.copy(view=detail,returning=true),569f,299.0)
            // A manual pan to another continent must not request one giant bitmap.
            assertNull(tap.copy(point=origin.at(width*6,419f)).sweep(790f,185.5))
        }
    }

    @Test fun onlyEmptyUnmappedStreetViewsOfferAReturnToRegionalGeography() {
        val eye = MapCamera(.51, .48, 10.7f)
        val view = MapViewport(eye, 360f, 400f, 180f)
        val hidden = listOf(eye.x to eye.y)
        val visible = listOf(eye.x to eye.y - 70 / eye.scale())
        assertTrue(needsAreaOverview(view, hidden, true, false, emptyList()))
        assertFalse(needsAreaOverview(view, visible, true, false, emptyList()))
        assertFalse(needsAreaOverview(view, hidden, false, false, emptyList()))
        assertFalse(needsAreaOverview(view, hidden, true, true, emptyList()))
        val old = listOf(RegionExtent("old", .50, .46, .52, .49))
        assertFalse(needsAreaOverview(view, hidden, true, false, old))
        val earth = MapViewport(eye.copy(zoom = 6f), 360f, 400f, 180f)
        assertFalse(needsAreaOverview(earth, emptyList(), true, false, emptyList()))
    }

    @Test fun lookingUpACityNeverDrawsAStreetPreviewOnTheCaller() {
        // Local resolution can load five cities without showing a map.
        // No Path or Bitmap APIs may run while constructing a sheet.
        val center = GeoPoint(31.25,121.48)
        val sheet = CitySheet(center, emptyList(), emptyMap(), emptyList())
        assertEquals(center,sheet.center)
        assertTrue(sheet.labels.isEmpty())
    }

    @Test fun rasterBudgetPreservesPhoneResolutionAndBoundsLargeAndSquareScreens() {
        val mib = 1024L * 1024
        val screens = listOf(320 to 680,360 to 790,411 to 891,790 to 360,
            680 to 680,1040 to 720,1200 to 1720)
        val layers = listOf(1.20f to 2304f,1.24f to 2048f,1.45f to 2304f)
        for (heap in listOf(64,96,128,192,256,512)) {
            val budget = rasterBudget(heap * mib)
            assertEquals(minOf(12*mib,heap*mib/16),budget)
            for ((w,h) in screens) for (d in listOf(1f,1.5f,2f,2.625f,3f,3.5f,4f)) {
                for ((margin,side) in layers) {
                    val width = w * d * margin
                    val height = h * d * margin
                    val ratio = rasterRatio(width,height,side,budget)
                    val x = (width * ratio).toInt()
                    val y = (height * ratio).toInt()
                    assertTrue(x in 1..side.toInt() && y in 1..side.toInt())
                    assertTrue(4L * x * y <= budget)
                    if (4.0*width*height <= budget && maxOf(width,height) <= side)
                        assertEquals(1f,ratio,0f)
                }
            }
        }
        assertEquals(1f,rasterRatio(864f,1896f,2304f,8*mib),0f)
        assertEquals(0f,rasterRatio(0f,1896f,2304f,8*mib),0f)
    }

    @Test fun aCityContextUsesRankedNamesAndActualTileAvailabilityWithoutInventingStops() {
        val root = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.exists() }
        val towns = WorldTowns.read(File(root,"town61.pack").inputStream())
        val index = RegionTable.read(File(root,"national61/tiles.idx").inputStream())
        fun hasTile(p: GeoPoint) = index.chunks(p.longitude,p.latitude,p.longitude,p.latitude,true).isNotEmpty()
        val london = GeoPoint(51.50853,-.12574)
        val sydney = GeoPoint(-33.86785,151.20732)
        val tokyo = GeoPoint(35.6895,139.69171)
        assertTrue(hasTile(GeoPoint(32.06,118.79)))
        for (city in listOf(london,sydney,tokyo)) {
            val p = city.project()
            assertFalse(hasTile(city))
            assertEquals(p,contextAnchor(emptyList(),p))
            assertEquals(p,contextAnchor(listOf(p,p),null))
            assertTrue(mapBounds(emptyList(),listOf(p),true).isEmpty())
            val zoom = contextZoom(360f,142.0)
            assertTrue(zoom in 5.5f..6.4f)
            val view = MapViewport(MapCamera(p.first,p.second,zoom),360f,174f,174f)
            val labels = towns.visible(view)
            assertTrue(labels.size >= 2)
            assertTrue(labels.any { (_,loc) -> abs(view.x(loc)-180f)<8 && abs(view.y(loc)-87f)<8 })
            assertTrue(labels.all { (_,loc) -> view.x(loc) in 0f..360f && view.y(loc) in 0f..174f })
            if (city == london) assertTrue(labels.any { it.first in setOf("伦敦","倫敦") })
        }
        assertNull(contextAnchor(listOf(london.project(),tokyo.project()),null))
        assertNull(contextAnchor(emptyList(),null))
    }

    @Test fun expandedWalkUsesOneProjectionForKnownChildrenAndKeepsTapTargetsClear() {
        val view = MapViewport(MapCamera(.82,.39,15.5f),340f,500f,500f)
        fun at(x: Float, y: Float) = view.at(x,y).let { mapPoint(it.first,it.second) }
        val first = at(50f,100f)
        val last = at(270f,350f)
        fun marker(id: Long, x: Float, y: Float, owner: Long = -10L, name: String = "子点") =
            WalkSite(id,owner,at(x,y),WalkKind.SIGHT,name)
        val children = listOf(marker(1,140f,120f),marker(2,182f,158f),marker(3,265f,349f),
            marker(4,238f,110f,owner=-20),marker(5,50f,170f,name=""),marker(6,150f,240f),
            marker(7,20f,220f),marker(8,275f,435f),marker(9,158f,480f))
        val area = SiteArea(WalkGraph(emptyList()),first,children,
            children.filter { it.parentRef == -10L }.map { it.ref }.toSet())
        val fixed = listOf(first.project(),last.project())
        assertEquals(listOf(1L,6L),area.touchableChildren(view,fixed).map { it.ref })
        val zoomed = view.copy(camera=view.camera.move(0.0,0.0,-30.0,-130.0,2f))
        val more = area.touchableChildren(zoomed,fixed)
        assertEquals(listOf(1L,2L,6L),more.map { it.ref })
        val p = zoomed.projected(more.first().point.project())
        assertEquals(140f,p.x,.01f)
        assertEquals(120f,p.y,.01f)
        assertTrue(area.copy(owned=emptySet()).touchableChildren(view,fixed).isEmpty())
    }

    @Test fun manualWalkingProviderDoesNotBridgeDisconnectedStepsOrInventAnEndpoint() {
        val from = GeoPoint(30.0,120.0)
        val to = GeoPoint(30.0,120.002)
        fun path(
            first: String = "120.00001,30;120.001,30", second: String = "120.001,30;120.00199,30",
            distance: Int = 192, duration: Int = 180,
        ) = parseAmapWalk(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"route":{"paths":[{"duration":"$duration","distance":"$distance","steps":[{"polyline":"$first"},{"polyline":"$second"}]}]}}"""
        ) as kotlinx.serialization.json.JsonObject,from,to)
        val valid = path()
        assertEquals(3,valid.points.size)
        assertEquals(GeoPoint(30.0,120.00001),valid.points.first())
        assertEquals(GeoPoint(30.0,120.00199),valid.points.last())
        assertEquals(192,valid.metres)
        assertEquals(180,valid.seconds)
        assertTrue(runCatching { path("120.00001,30;invalid;120.001,30") }.isFailure)
        assertTrue(runCatching { path(second = "120.0015,30;120.00199,30") }.isFailure)
        assertTrue(runCatching { path("120.0009,30;120.001,30") }.isFailure)
        assertTrue(runCatching { path(distance = 2) }.isFailure)
        assertTrue(runCatching { path(duration = 0) }.isFailure)
    }

    @Test fun mapSearchRowsNeverBorrowTheOtherProvidersCoordinateSystem() {
        val osm = osmPlaces("""[
            {"place_id":101,"name":"城门","display_name":"城门,区甲","lat":"30.01","lon":"120.01"},
            {"place_id":102,"name":"错误","lat":"91","lon":"120"},
            {"name":"未定位","place_id":104,"lat":[],"lon":"120"},
            {"place_id":103,"display_name":"另一个门,区乙","lat":30.02,"lon":120.02}
        ]""".encodeToByteArray())
        assertEquals(listOf("城门","另一个门"), osm.map { it.name })
        val amap = amapPlaces(kotlinx.serialization.json.Json.parseToJsonElement("""{"pois":[
            {"id":"1","name":"城门","pname":"甲市","cityname":"甲市","adname":"区甲","address":[],"location":"120.03,30.01"},
            {"id":"1","name":"城门","location":"120.03,30.01"},
            {"id":"2","name":"城门","location":"120.03,30.05"},
            {"id":"bad","name":"缺少坐标","location":[]},
            {"id":"bad2","name":"错坐标","location":"-560.0,NaN"}
        ]}""") as kotlinx.serialization.json.JsonObject)
        assertEquals(2, amap.size)
        assertEquals("甲市 · 区甲",amap.first().address)
        assertEquals(GeoPoint(30.01,120.03),amap.first().point)
        assertEquals("GCJ-02",amap.first().editorFields()["datum"])
        assertEquals("WGS84",osm.first().editorFields()["datum"])
        assertEquals(GeoPoint(30.01,120.01), osm.first().point)
        val values = amap.first().editorFields().toMutableMap()
        assertEquals("GCJ-02",values.displayedDatum(values, false))
        assertEquals("",values.displayedDatum(values + ("city" to "原市"), false))
        assertEquals("GCJ-02",values.displayedDatum(values + ("city" to "原市"), true))
        val delta = mapOf("address" to "新地点").withPickedPoint(values, true)
        assertEquals("GCJ-02",delta["datum"])
        assertEquals("30.01",delta["latitude"])
        assertEquals("120.03",delta["longitude"])
        assertFalse(values.forgetPickedPoint("notes"))
        assertTrue(values.forgetPickedPoint("title"))
        assertTrue(values.keys.none { it in setOf("latitude","longitude","datum") })
        assertEquals(mapOf("address" to "新地点"), mapOf("address" to "新地点").withPickedPoint(values,false))
    }

    @Test fun anIntercityDraftFramesBothCitiesButNeverStoresContextPointsAsStops() {
        val towns = listOf(GeoPoint(22.543,114.058),GeoPoint(26.075,119.296)).map { it.project() }
        val known = listOf(GeoPoint(22.61,114.02).project())
        val provisional = mapBounds(known, towns, resolved=false)
        val camera = fitCamera(provisional,null,360.0,174.0,8.0,24.0)
        val view = MapViewport(camera,360f,174f,174f)
        assertTrue(towns.all { view.x(it) in 20f..340f && view.y(it) in 15f..144f })
        assertEquals(1,known.size)
        assertEquals(known,mapBounds(known,towns,resolved=true))
        assertEquals(towns,mapBounds(emptyList(),towns,resolved=true))
        assertEquals(emptyList<MapXY>(),mapBounds(emptyList(),towns.take(1),resolved=false))
        assertEquals("正在定位 6 站",locationProgress(6,0))
        assertEquals("定位中 · 2/6 站",locationProgress(6,2))
        val preview = requireNotNull(detailPreview(towns,360f,790f))
        assertTrue(preview.camera.zoom < 6.6f)
    }

    @Test fun aDistantChildNeedsTheExactNonzeroParentAndANearbyFacilityStaysOutside() {
        val centre = GeoPoint(39.99,116.30)
        fun site(id: Long, owner: Long, latitude: Double, name: String) =
            WalkSite(id,owner,GeoPoint(latitude,centre.longitude),WalkKind.SIGHT,name)
        val tiles = listOf(WalkTile(longArrayOf(),emptyArray(),intArrayOf(),listOf(
            site(-45,0,39.99,"示例园区"),
            site(201,-45,39.998,"山顶亭"),
            site(202,-46,39.998,"另一个园区"),
            site(203,0,39.998,"未核实归属"),
            site(204,-46,39.991,"邻近观景台"),
            site(205,-45,39.99001,"园区中心标签"),
        )))
        val graph = WalkGraph(tiles)
        val byWay = requireNotNull(siteArea(graph,centre,"示例园区","北京","w45",true))
        assertEquals(setOf(201L),byWay.owned)
        assertEquals(listOf(201L,204L),byWay.sights.map { it.ref })
        assertTrue(byWay.sights.first().point.metres(centre) > 700)
        val noSource = requireNotNull(siteArea(graph,centre,"示例园区","北京",null,false))
        assertEquals(byWay.owned,noSource.owned)
        val byGate = requireNotNull(siteArea(graph,centre,"示例园区","北京","n45",true))
        assertTrue(byGate.owned.isEmpty())
        assertEquals(listOf(204L),byGate.sights.map { it.ref })
        val unknown = requireNotNull(siteArea(graph,centre,"示例园区","北京",null,true))
        assertTrue(unknown.owned.isEmpty())
        assertEquals(listOf(204L),unknown.sights.map { it.ref })
    }

    @Test fun hiddenDayPreparesOneBackdropCoveringEveryVisibleStationDetail() {
        val stays = listOf(GeoPoint(32.0731,118.798),GeoPoint(32.04527778,118.79222),
            GeoPoint(32.088583,118.792189)).map { it.project() }
        val screen = 790f
        val visible = screen * .4f
        val preview = requireNotNull(detailPreview(stays, 360f, screen))
        val cached = MapCoverage(preview.camera.x,preview.camera.y,preview.scale * 2,
            (preview.width*2).toInt(),(preview.height*2).toInt(),preview.scale*2)
        val layout = itineraryViewport(360f,screen,visible,screen,detail=true,embedded=false)
        for (stop in stays) {
            val detail = fitCamera(stays,null,360.0,layout.fitHeight,layout.top,layout.bottom,
                centreOn=stop, fraction=.58)
            assertEquals(185.5f,MapViewport(detail,360f,screen,visible).y(stop),.1f)
            val quality = cached.score(detail.x,detail.y,detail.scale()*2,720f,screen*2,visible*2)
            assertTrue("Missing preview for " + stop,quality >= .98)
        }
        assertNull(detailPreview(emptyList(),360f,screen))
        assertNull(detailPreview(stays,0f,screen))
    }

    @Test fun collapsedDayCropsTheSameTownInsteadOfFittingIntoElevenDp() {
        val stops = listOf(GeoPoint(32.0731,118.798), GeoPoint(32.04527778,118.79222),
            GeoPoint(32.088583,118.792189)).map { it.project() }
        val mid = dayMiddle(790f,1f)
        fun frame(visible: Float, anchor: Float): MapViewport {
            val height = visible+18
            val (top,bottom,fitHeight) = dayViewport(height,mid,anchor,1f)
            val camera = fitCamera(stops,null,360.0,fitHeight,top,bottom,fraction=DAY_FRACTION)
            return MapViewport(camera,360f,height,visible)
        }
        val raised = frame(103f,mid)
        val lifted = frame(551f,mid)
        val settled = frame(551f,551f)
        assertTrue(raised.camera.zoom >= 11f)
        assertEquals(raised.camera.zoom,settled.camera.zoom,.001f)
        for (point in stops) {
            assertEquals(raised.y(point),lifted.y(point),.01f)
            assertEquals(113.55f,settled.y(point)-raised.y(point),.1f)
        }
        val ys = stops.map { raised.y(it) }
        assertEquals(190f,(ys.min()+ys.max())/2f,.1f)
        for (screen in listOf(360f,480f,640f,790f,930f)) for (font in listOf(1f,1.6f,2f)) {
            val middle = dayMiddle(screen,font)
            val (top,bottom,fitHeight) = dayViewport(middle,middle,middle,font)
            val camera = fitCamera(stops,null,360.0,fitHeight,top,bottom,fraction=DAY_FRACTION)
            val view = MapViewport(camera,360f,middle,middle)
            for (p in stops) assertTrue(view.y(p) in 18f..middle-18)
        }
        val draft = itineraryViewport(360f,174f,174f,790f,false,true)
        assertEquals(174.0,draft.fitHeight,0.0)
        assertEquals(24.0,draft.bottom,0.0)
    }

    @Test fun selectingAMapStationAndReturningMovesOneProjectionWithoutChangingScale() {
        val height = 790f
        val dayHeight = 569f
        val detail = itineraryViewport(360f,height,316f,height,detail=true,embedded=false)
        val centre = (height + detail.top - detail.bottom) / 2
        val middle = dayMiddle(height,1f)
        val day = dayViewport(dayHeight,middle,551f,1f)
        val back = daySelectionY((dayHeight + day.top - day.bottom) / 2,height,1f)
        assertEquals(185.5,centre,.01)
        assertEquals(113.55,back - centre,.01)
        assertEquals(220,MAP_TAP_MILLIS)
        for (zoom in listOf(4.5f,12.25f,17.5f)) {
            val original = MapViewport(MapCamera(.999999,.41,zoom),360f,dayHeight,551f)
            val target = original.at(317f,275f)
            val witness = original.at(144f,190f)
            val tap = StationTap("t","d","s",target,true,original)
            assertTrue(tap.connects("t","poi/d","s"))
            assertFalse(tap.connects("t","d","s"))
            assertFalse(tap.connects("other","poi/d","s"))
            assertFalse(tap.connects("t","poi/d2","s"))
            assertFalse(tap.connects("t","poi/d","s2"))
            assertFalse(tap.connects("t","poi/d",null))
            var previous = original
            for (frame in 0..20) {
                val progress = frame / 20f
                val cam = tap.camera(height,centre,progress)
                val view = MapViewport(cam,360f,height,316f)
                assertEquals(zoom,cam.zoom,0f)
                assertEquals(317f - 137f * progress,view.x(target),.01f)
                assertEquals(275f - 89.5f * progress,view.y(target),.01f)
                assertEquals(173f,view.x(target) - view.x(witness),.01f)
                assertEquals(85f,view.y(target) - view.y(witness),.01f)
                previous = view
            }
            val returning = tap.copy(view=previous, returning=true)
            assertTrue(returning.connects("t","d","s"))
            assertFalse(returning.connects("t","poi/d","s"))
            for (frame in 0..20) {
                val progress = frame / 20f
                val view = MapViewport(returning.camera(dayHeight,back,progress),360f,dayHeight,551f)
                assertEquals(180f,view.x(target),.01f)
                assertEquals(185.5f + 113.55f * progress,view.y(target),.01f)
                assertEquals(173f,view.x(target) - view.x(witness),.01f)
                assertEquals(85f,view.y(target) - view.y(witness),.01f)
            }
        }
    }

    @Test fun aShortDetailStillHasRoomForTheSelectedPinAndItsLabel() {
        for (h in listOf(126f,147f,183f,316f,440f)) for (font in listOf(1f,1.6f,2f)) {
            val layout = itineraryViewport(360f,790f,h,790f,detail=true,embedded=false,fontScale=font)
            val y = (790.0 + layout.top - layout.bottom) / 2
            assertTrue(y >= 60)
            assertTrue(y + 17 + 15 * font <= h)
        }
    }

    @Test fun aDetailCameraReprojectsTheVisibleDayAndBackPrefersTheMatchingFrame() {
        val day = MapCoverage(.846, .421, 5_000_000.0, 1200, 1120, 5_000_000.0)
        val exact = day.score(.846,.421,5_000_000.0,1000f,925f,880f)
        val preview = day.score(.846,.42117,3_000_000.0,1000f,2240f,896f)
        assertTrue(exact >= 2.0)
        assertTrue(preview > 0.0 && preview < exact)
        assertEquals(0.0, day.score(.846, .42117,500_000.0,1000f,2240f,896f),0.0)
        assertEquals(0.0, day.score(.849, .415,5_000_000.0,1000f,925f,880f),0.0)
        assertTrue(day.copy(x=.999999).score(.000001,.421,5_000_000.0,1000f,925f,880f) >= 2.0)
    }

    @Test fun aRouteLabelCanMoveAboveThePinWhenTheActualPolylineRunsBelowIt() {
        val view = MapViewport(MapCamera(.5,.5,14f),360f,340f,340f)
        val below = androidx.compose.ui.geometry.Rect(55f,110f,105f,130f)
        val above = androidx.compose.ui.geometry.Rect(55f,70f,105f,90f)
        val line = listOf(view.at(80f,100f),view.at(80f,120f),view.at(200f,150f))
        assertTrue(view.routeCrosses(below,line))
        assertFalse(view.routeCrosses(above,line))
        assertFalse(view.routeCrosses(above,emptyList()))
        assertFalse(view.routeCrosses(above,listOf(view.at(40f,100f),view.at(110f,110f),view.at(130f,60f))))
    }

    @Test fun cityAndDistrictCanShareAnOfficeButHaveDifferentMapCentres() {
        val office = GeoPoint(40.0,116.66)
        val city = GeoPoint(40.0,116.4)
        val area = PlaceArea("r1",4,"示例市","示例市","示例市",office,39.0,116.0,41.0,117.0)
        val district = area.copy(id="r2",level=6,name="示例区")
        val rows = mapAreas(listOf(area,district), emptyMap()) { city }
        assertEquals(city, rows[0].point)
        assertEquals(office, rows[1].point)
        assertEquals(office,mapAreas(listOf(area.copy(west=116.50)),emptyMap()) { city }.single().point)
        assertEquals(office,mapAreas(listOf(area),emptyMap()) { GeoPoint(31.23,121.47) }.single().point)
        // A clipped border must not replace an independently verified
        // display centre with the centre of the surviving fragment.
        val clipped = area.copy(center = city, centerSource = "g1234")
        val corrected = mapAreas(listOf(clipped),emptyMap()) { office }.single()
        assertEquals(city,corrected.point)
        assertEquals(area.id,corrected.id)
        assertTrue(corrected.gazetteer)
        val detailed = mapAreas(listOf(clipped),mapOf("示例" to office)) { city }.single()
        assertFalse(detailed.gazetteer)
        assertEquals(office,detailed.point)
    }

    @Test fun legacyFilesFollowTheVisibleGeometryRegardlessOfTheItineraryCity() {
        val data = """{"legacyBounds":{"park.bin":[0.81,0.41,0.82,0.42],"gone.bin":[0.1,0.1,0.2,0.2],
            "invalid.bin":[0.5,0.1,0.2,0.2],"../outside.bin":[0.0,0.0,0.5,0.5]}}"""
        val files = RegionExtent.read(data, setOf("park.bin","invalid.bin","../outside.bin"))
        val region = files.single()
        assertEquals("park.bin", region.file)
        fun at(x: Double, y: Double) = MapViewport(MapCamera(x, y, 10f), 360f, 640f, 320f)
        assertTrue(region.visible(at(0.812,0.411)))
        assertTrue(region.visible(at(0.8203,0.411)))
        assertFalse(region.visible(at(0.824,0.411)))
        assertFalse(region.visible(at(0.81,0.44)))
        val across = RegionExtent("a.bin",0.0,0.3,0.001,0.7)
        assertTrue(across.visible(at(0.9999,0.5)))
        assertFalse(across.visible(at(0.99,0.5)))
    }

    @Test fun aDetailShortcutSelectsTheRequestedProfileWithoutOverwritingSavedTravel() {
        val saved = "步行"
        assertEquals("打车", initialLegSelection("打车", saved))
        assertEquals(saved, initialLegSelection(null, saved))
        assertEquals(saved, initialLegSelection("不存在", saved))
        assertEquals("驾车", initialLegSelection("驾车", null))
        assertEquals("公交", initialLegSelection("公交", "骑行"))
        assertNull(initialLegSelection(null, null))
        assertNull(initialLegSelection("未知", "未知"))
    }

    @Test fun distanceUnitsAreStableWhenOpeningTheRoutePreview() {
        assertEquals("999 米", legDistanceText(999))
        assertEquals("1.0 公里", legDistanceText(1000))
        assertEquals("4.6 公里", legDistanceText(4603))
    }

    @Test fun publicLandmarkFarFromCarNetworkRequiresExplicitEndpointChange() {
        val key = RoadKey(GeoPoint(32.0731, 118.798), GeoPoint(32.04527778, 118.79222222), "驾车")
        assertTrue("overview=full" in key.url())
        assertTrue("overview=simplified" in key.copy(to = GeoPoint(40.0, 115.0)).url())
        val data = """{"code":"Ok","waypoints":[{"distance":237.96},{"distance":66.27}]}"""
        val problem = runCatching { parseOsrm(data.encodeToByteArray(), key, false, 1L) }.exceptionOrNull()
        assertTrue(problem is RoadEndpointMismatch)
        val message = routeFailureMessage(problem as RoadEndpointMismatch)
        assertTrue("起点" in message && "238" in message)
        assertFalse("终点" in message || "118.798" in message)
        val fault = java.io.IOException("https://example.invalid/?from=118.798")
        assertFalse("118.798" in routeFailureMessage(fault))
    }

    @Test fun alternatePointsKeepRolesAndRejectWrongDirectionOrDuplicateSegments() {
        val start = GeoPoint(32.0731, 118.798)
        val gate = Site("玄武门", GeoPoint(32.072639, 118.782380), "w940335843", 1, "city_gate")
        val train = Site("玄武门", GeoPoint(32.072437, 118.779005), "n9164163243", 1, "station")
        val original = listOf(gate, train, gate.copy(name = "同门异名"),
            gate.copy(id = "w2", point = GeoPoint(32.07255, 118.78236)),
            gate.copy(name = "出口", id = "n3", kind = "exit"),
            gate.copy(name = "遥远的门", id = "n4", point = GeoPoint(26.0, 120.0)),
            gate.copy(name = "普通商店", id = "n5", kind = "shop"))
        val from = accessPoints(start, true, original.asSequence())
        val to = accessPoints(start, false, original.asSequence())
        assertEquals(3, from.size)
        assertEquals(setOf("城门", "车站", "出口"), from.map { it.label }.toSet())
        assertEquals(setOf("城门", "车站"), to.map { it.label }.toSet())
        assertTrue(to.all { it.distanceMetres in 1_300..1_900 })
        assertEquals(GeoPoint(32.0731, 118.798), start)
    }


    @Test fun aNamedInternalWalkOutsideTheNineProvincePacksHasARealDirectedPath() = kotlinx.coroutines.runBlocking {
        val root = listOf(File("src/main/assets/walk61"), File("app/src/main/assets/walk61"))
            .first { it.isDirectory }
        val index = File(root, "index.tsv").useLines { WalkIndex.read(it) }
        val chunks = index.nearby(2513..2515, 10274..10275).filter { it.province == "mainland" }
        assertTrue(chunks.isNotEmpty())
        RandomAccessFile(File(root, "mainland.bin"), "r").use { input ->
            val graph = WalkGraph(chunks.map { chunk ->
                input.seek(chunk.offset)
                val bytes = ByteArray(chunk.size)
                input.readFully(bytes)
                WalkTile.decode(bytes)
            })
            val park = graph.sites.single { it.ref == -735432189L }
            val child = graph.sites.single { it.ref == -1030560554L }
            assertEquals(park.ref, child.parentRef)
            assertEquals("黑龙潭公园", park.name)
            assertEquals("盆景园", child.name)
            val path = requireNotNull(graph.route(park.point, child.point))
            assertTrue(path.metres in 791..795)
            assertTrue(path.points.size > 5)
            assertTrue(path.startOffset <= 15 && path.endOffset <= 16)
        }
    }

    @Test fun productionAtlasDecodesAcrossMainlandRegionsIncludingBothZoomTiers() {
        val root = listOf(File("src/main/assets/national61"), File("app/src/main/assets/national61"))
            .first { it.isDirectory }
        val index = RegionTable.read(File(root, "tiles.idx").inputStream())
        val regional = index.chunks(60.0, 0.0, 150.0, 64.0, false)
        val street = index.chunks(60.0, 0.0, 150.0, 64.0, true)
        assertEquals(index.count, regional.size + street.size)
        val sites = listOf(30.66 to 104.07, 39.90 to 116.40, 29.65 to 91.12, 34.26 to 108.94,
            45.76 to 126.64, 25.04 to 102.71, 43.81 to 87.62)
        for (tier in listOf(regional, street)) {
            val file = if (tier === street) "tiles.atlas" else "overview.atlas"
            RandomAccessFile(File(root, file), "r").use { input ->
                var offset = 0L
                for (chunk in tier) {
                    assertEquals(offset, chunk.offset)
                    offset += chunk.size
                }
                assertEquals(input.length(), offset)
                fun inspect(chunk: RegionChunk, visitor: Count) {
                    input.seek(chunk.offset)
                    val bytes = ByteArray(chunk.size)
                    input.readFully(bytes)
                    decodeRegionalTile(bytes, visitor)
                    assertEquals(if (chunk.detailed) 6250 else 2500, visitor.quant)
                    assertTrue(visitor.vertices > 0 || visitor.words > 0)
                }
                listOf(tier.first(), tier.maxBy { it.size }, tier.last()).forEach { inspect(it, Count()) }
                for ((lat, lon) in sites) {
                    val packets = index.chunks(lon - .018, lat - .018, lon + .018, lat + .018, tier === street)
                    assertTrue(packets.isNotEmpty())
                    val visitor = Count()
                    packets.forEach { inspect(it, visitor) }
                    assertTrue("No road near $lat $lon", visitor.roads >= 3)
                    assertTrue("No label near $lat $lon", visitor.words > 0)
                }
            }
        }
    }

    private fun regionKey(x: Int, y: Int) = y * 4096 + x
    private fun detailKey(x: Int, y: Int) = (1 shl 24) + regionKey(x, y)
    private fun index(vararg keys: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(0x52493631)
            output.writeInt(keys.size)
            keys.forEachIndexed { i, key ->
                output.writeInt(key)
                output.writeInt((keys.size - 1 - i) * 64)
                output.writeInt(64)
            }
        }
        return bytes.toByteArray()
    }

    @Test fun theIndexUsesOnlyTheRequestedZoomAndSortsReadsByByteOffset() {
        val a = regionKey(103, 30)
        val b = regionKey(104, 30)
        val c = detailKey(415, 122)
        val d = detailKey(416, 122)
        val bytes = index(a, b, c, d)
        val table = RegionTable.read(ByteArrayInputStream(bytes))
        val regional = table.chunks(103.9, 30.5, 104.1, 30.6, false)
        val street = table.chunks(103.9, 30.5, 104.1, 30.6, true)
        assertEquals(listOf(b, a), regional.map { it.key })
        assertEquals(listOf(d, c), street.map { it.key })
        assertEquals(103.75, street.last().west, 0.0)
        assertEquals(30.5, street.last().south, 0.0)
        assertTrue(table.chunks(-8.0, -3.0, 9.0, 22.0, true).isEmpty())
        assertTrue(table.chunks(177.0, 21.0, 183.0, 33.0, false).isEmpty())
        val corrupt = listOf(index(b, a), index(a, a), bytes.copyOf(bytes.lastIndex), bytes + 0.toByte())
        for (bad in corrupt) assertTrue(runCatching { RegionTable.read(ByteArrayInputStream(bad)) }.isFailure)
    }

    private class Count : RegionVisitor {
        var vertices = 0
        var roads = 0
        var words = 0
        var quant = 0
        var last = 0 to 0
        var name = ""
        override fun grid(n: Int) { quant = n }
        override fun vertex(kind: RegionFeature, x: Int, y: Int, first: Boolean) {
            assertTrue(x in 0..quant && y in 0..quant)
            if (kind.ordinal <= RegionFeature.LOCAL.ordinal && first) roads++
            vertices++
            last = x to y
        }
        override fun label(priority: Int, x: Int, y: Int, text: String) {
            assertTrue(priority in 0..9 && x in 0..quant && y in 0..quant)
            assertTrue(text.isNotBlank())
            name = text
            words++
        }
    }

    private fun tile(bad: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(out)).use {
            it.writeInt(0x52413631)
            it.writeByte(100)
            it.write(byteArrayOf(1, 3, 40, 20, 5, 6, 7, 8))
            repeat(11) { _ -> it.writeByte(0) }
            it.writeByte(1)
            it.writeByte(2)
            it.writeByte(if (bad) 101 else 42)
            it.writeByte(36)
            val text = "地名".encodeToByteArray()
            it.writeByte(text.size)
            it.write(text)
        }
        return out.toByteArray()
    }

    @Test fun deltasKeepTheirSignsAndInvalidMetadataFailsClosed() {
        val count = Count()
        decodeRegionalTile(tile(), count)
        assertEquals(3, count.vertices)
        assertEquals(1, count.roads)
        assertEquals(13 to 17, count.last)
        assertEquals(1, count.words)
        assertEquals("地名", count.name)
        assertTrue(runCatching { decodeRegionalTile(tile(bad = true), Count()) }.isFailure)
        assertTrue(runCatching { decodeRegionalTile(tile().copyOf(18), Count()) }.isFailure)
    }

    @Test fun identicalDistrictNamesKeepSeparateCoordinatesAndSearchableCities() {
        val north = PlaceArea("r1", 6, "鼓楼区", "南京市", "江苏省", GeoPoint(32.07, 118.76),
            32.0, 118.70, 32.12, 118.83)
        val south = PlaceArea("r2", 6, "鼓楼区", "福州市", "福建省", GeoPoint(26.08, 119.30),
            26.0, 119.2, 26.2, 119.4)
        val options = mapAreas(listOf(north, south), emptyMap())
        assertEquals(2, options.count { it.rank("鼓楼区") == 0 })
        assertEquals("福建省 · 福州市", options.single { it.rank("福州市鼓楼区") < 4 }.breadcrumb)
        assertEquals(north.center, options.single { it.rank("南京鼓楼") < 4 }.point)
        assertNotEquals(options[0].id, options[1].id)
    }

    @Test fun worldTripsFitWithRoomForLabelsEvenOnNarrowScreens() {
        val places = listOf(GeoPoint(39.9, 116.4), GeoPoint(51.5, -.12), GeoPoint(40.7, -74.0),
            GeoPoint(-33.8, 151.2), GeoPoint(21.3, -157.8)).map { it.project() }
        val fit = fitCamera(places, null, 300.0, 330.0, 68.0, 45.0)
        val view = MapViewport(fit, 300f, 330f, 310f)
        assertTrue(fit.zoom < 1f)
        for (p in places) {
            assertTrue(view.x(p) in 42f..258f)
            assertTrue(view.y(p) in 68f..285f)
            val roundTrip = view.at(view.x(p), view.y(p))
            assertTrue(abs(roundTrip.first - p.first) < 1e-6)
        }
    }
}
