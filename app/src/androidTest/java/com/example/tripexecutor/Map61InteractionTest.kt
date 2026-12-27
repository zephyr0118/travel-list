package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import java.util.concurrent.ConcurrentLinkedQueue
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Uses a transient Compose tree. No itinerary writes and no online services. */
class Map61InteractionTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    /** Optional isolated-AVD sample. Capture only frame-stage durations from
     * this activity, never any location, itinerary content or device identity. */
    private fun measured(tag: String, exercise: () -> Unit) {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("scale61") != "yes") {
            exercise()
            return
        }
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug") && android.os.Build.MODEL.contains("sdk",true))
        val handler = HandlerThread("map-frame-sample").apply { start() }
        val frames = ConcurrentLinkedQueue<LongArray>()
        val stages = intArrayOf(FrameMetrics.TOTAL_DURATION,FrameMetrics.UNKNOWN_DELAY_DURATION,
            FrameMetrics.INPUT_HANDLING_DURATION,FrameMetrics.ANIMATION_DURATION,
            FrameMetrics.LAYOUT_MEASURE_DURATION,FrameMetrics.DRAW_DURATION,
            FrameMetrics.SYNC_DURATION,FrameMetrics.COMMAND_ISSUE_DURATION,FrameMetrics.SWAP_BUFFERS_DURATION)
        val listener = Window.OnFrameMetricsAvailableListener { _, sample, missed ->
            val row = LongArray(stages.size + 1) { i ->
                if (i < stages.size) sample.getMetric(stages[i]) else missed.toLong()
            }
            if (row[0] > 0) frames.add(row)
        }
        val window = rule.activity.window
        try {
            rule.runOnIdle { window.addOnFrameMetricsAvailableListener(listener,Handler(handler.looper)) }
            exercise()
        } finally {
            rule.runOnUiThread { window.removeOnFrameMetricsAvailableListener(listener) }
            handler.quitSafely()
            handler.join(3_000)
            val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
            File(folder,"frames-$tag.tsv").bufferedWriter().use { out ->
                out.appendLine("totalNs\tunknownNs\tinputNs\tanimationNs\tlayoutNs\tdrawNs\tsyncNs\tcommandNs\tswapNs\tmissed")
                for (row in frames) out.appendLine(row.joinToString("\t"))
            }
            val ms = frames.map { it[0] / 1_000_000.0 }.sorted()
            if (ms.isNotEmpty()) {
                fun q(p: Double) = ms[(ms.lastIndex * p).toInt()]
                println("map61 $tag frames=${ms.size} medianMs=${q(.5)} p95Ms=${q(.95)} " +
                    "worstMs=${ms.last()} >32ms=${ms.count { it > 32 }} missedSamples=${frames.sumOf { it.last() }}")
            }
        }
    }

    @Test fun emptyMarginsAndHiddenTileRegionsDoNotHideAnAvailableFallback() {
        val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        try {
            assertFalse(bitmap.hasMapInk(1.2f))
            bitmap.setPixel(1, 8, android.graphics.Color.WHITE)
            assertFalse(bitmap.hasMapInk(1.2f))
            bitmap.setPixel(21, 21, android.graphics.Color.BLUE)
            assertTrue(bitmap.hasMapInk(1.2f))
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun onlyLoadsPublicCandidatesOnTapAndDiscardsThemOnRevocation() {
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".debug"))
        val title = androidx.compose.runtime.mutableStateOf("景山西街12号")
        val allowed = androidx.compose.runtime.mutableStateOf(false)
        val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entry = PlaceResult("verified", "景山公园南门", "北京市 · 西城区",
            GeoPoint(39.923,116.396), MapSearchSource.ALONG, "公共地图")
        val calls = mutableListOf<Triple<MapSearchSource,String,String>>()
        val chosen = mutableListOf<Map<String,String>>()
        fun searchButton() = rule.onNodeWithText("用沿途查找地点")
        try {
            rule.runOnUiThread {
                rule.activity.setContent {
                    TripExecutorTheme {
                        androidx.compose.foundation.layout.Column(
                            Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState())
                        ) {
                            EditorMapLookup(title.value, "北京", "这段地址不应发送", "",
                                search = { source, name, city ->
                                    calls.add(Triple(source,name,city))
                                    when (calls.size) {
                                        1 -> pending.await()
                                        2 -> throw java.io.IOException("server-only detail")
                                    }
                                    listOf(entry,entry.copy(name = "其他候选",source = MapSearchSource.OSM))
                                }, choose = { chosen.add(it.editorFields()) }, clear = {}, cloud = allowed.value)
                        }
                    }
                }
            }
            searchButton().assertDoesNotExist()
            rule.runOnIdle { allowed.value = true }
            searchButton().assertIsNotEnabled()
            rule.runOnIdle { title.value = "  景山公园  " }
            searchButton().assertIsEnabled()
            rule.runOnIdle { assertTrue(calls.isEmpty()) }
            searchButton().performClick()
            rule.waitUntil(4_000) { calls.size == 1 }
            rule.runOnIdle { allowed.value = false }
            searchButton().assertDoesNotExist()
            pending.complete(Unit)
            rule.runOnIdle { allowed.value = true }
            rule.onNodeWithText(entry.name).assertDoesNotExist()
            searchButton().performClick()
            rule.onNodeWithText("沿途地点暂时查不到结果",substring = true).assertExists()
            rule.onNodeWithText("server-only detail",substring = true).assertDoesNotExist()
            searchButton().performClick()
            rule.onNodeWithText("其他候选").assertDoesNotExist()
            rule.onNodeWithText("公共地图 · 北京市 · 西城区").assertExists()
            rule.runOnIdle { assertTrue(chosen.isEmpty()) }
            rule.onNodeWithText(entry.name).performScrollTo().performClick()
            rule.runOnIdle {
                assertEquals(List(3) { Triple(MapSearchSource.ALONG,"景山公园","北京") },calls)
                assertEquals("WGS84",chosen.single()["datum"])
                assertEquals("116.396",chosen.single()["longitude"])
            }
        } finally {
            pending.complete(Unit)
            rule.runOnUiThread { rule.activity.setContent {} }
        }
    }

    @Test fun switchingSearchServicesInvalidatesTheOldCandidatesEvenAfterAFailure() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val name = androidx.compose.runtime.mutableStateOf("示例地点")
        val datum = androidx.compose.runtime.mutableStateOf("")
        val waiting = kotlinx.coroutines.CompletableDeferred<Unit>()
        val selections = mutableListOf<Map<String,String>>()
        val first = PlaceResult("a", "甲门", "示例区", GeoPoint(31.0,120.0), MapSearchSource.OSM)
        val second = PlaceResult("b", "乙门", "示例区", GeoPoint(31.2,120.3), MapSearchSource.AMAP)
        var fail = true
        try {
            rule.runOnUiThread {
                rule.activity.setContent {
                    TripExecutorTheme {
                        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
                            EditorMapLookup(name.value, "示例市", "", datum.value, search = { source, title, _ ->
                                if (title == "检索中") waiting.await()
                                when {
                                    source == MapSearchSource.OSM -> listOf(first)
                                    fail -> throw java.io.IOException("discard server detail")
                                    else -> listOf(second)
                                }
                            }, choose = {
                                selections.add(it.editorFields())
                                datum.value = it.datum
                            }, clear = { datum.value = "" })
                        }
                    }
                }
            }
            rule.onNodeWithText("用 OpenStreetMap 搜索").performClick()
            rule.onNodeWithText("甲门").assertIsDisplayed()
            rule.onNodeWithText("用高德搜索地点").performClick()
            rule.onNodeWithText("高德检索不可用",substring=true).assertIsDisplayed()
            rule.onNodeWithText("甲门").assertDoesNotExist()
            rule.runOnIdle { name.value="检索中" }
            rule.onNodeWithText("用 OpenStreetMap 搜索").performClick()
            rule.onNodeWithText("用高德搜索地点").assertIsNotEnabled()
            rule.runOnIdle { name.value="新地点"; fail=false }
            rule.waitForIdle()
            waiting.complete(Unit)
            rule.onNodeWithText("甲门").assertDoesNotExist()
            rule.onNodeWithText("用高德搜索地点").performClick()
            rule.onNodeWithText("乙门").performTouchInput { click() }
            rule.onNodeWithText("移除坐标").performClick()
            rule.runOnIdle { assertEquals("",datum.value) }
            rule.onNodeWithText("用 OpenStreetMap 搜索").performClick()
            rule.onNodeWithText("甲门").performClick()
            rule.runOnIdle {
                assertEquals(listOf("GCJ-02","WGS84"),selections.map { it["datum"] })
                assertEquals(listOf("120.3","120.0"),selections.map { it["longitude"] })
            }
        } finally {
            waiting.complete(Unit)
            rule.runOnUiThread { rule.activity.setContent {} }
        }
    }

    @Test fun areaSearchKeepsSameNameDistrictsAndCitiesWithSpacesOrAliasesSeparate() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".debug"))
        CityAtlas.index(context)
        assertTrue("Packaged areas61 table is missing", PlaceAreas.all().size > 3000)
        assertNotNull("Packaged world61 table is missing", CityAtlas.center("San Francisco"))
        val rows = mapAreas(PlaceAreas.all(), emptyMap())
        fun first(name: String) = requireNotNull(mapAreaSearch(rows, name, true).firstOrNull()) {
            "No offline map match for " + name
        }
        val sf = first("  San    Francisco  ")
        val nyc = first("New York City")
        val beijing = first("Beijing")
        assertEquals(first("北京市").point, beijing.point)
        assertTrue(first("北京市通州区").point.metres(beijing.point) > 15_000)
        assertTrue(sf.point.metres(GeoPoint(37.775, -122.419)) < 1500)
        assertTrue(nyc.point.metres(GeoPoint(40.714, -74.006)) < 1500)
        assertTrue(beijing.point.metres(GeoPoint(39.907, 116.397)) < 20_000)
        assertTrue(mapAreaSearch(rows, "鼓楼区", true).map { it.id }.distinct().size >= 2)
        assertTrue(mapAreaSearch(rows, "南京路口一家小店", true).isEmpty())
    }

    @Test fun overseasDraftWithoutVenueShowsItsGeographyAndNeverPinsTheCityCentre() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val trip = TripEntity("preview","城市概览",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day = DayEntity("overseas",trip.id,1,primaryCity="伦敦",sortOrder=1)
        val buffer = ItemEntity("break",trip.id,day.id,PoolState.SCHEDULED,ItemType.BUFFER,
            "预留休息时间",city="伦敦",sortOrder=1,createdAt="",updatedAt="")
        val book = Book(trip,listOf(day),listOf(buffer))
        try {
            prefs.edit().putBoolean("tiles",false).commit()
            runBlocking { CityAtlas.index(ctx) }
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme {
                        Box(Modifier.fillMaxWidth().height(174.dp)) {
                            World(vm,book,book.items,174,"draft0") {}
                        }
                    }
                }
            }
            rule.waitUntil(25_000) {
                rule.onAllNodesWithTag("physical-map").fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodesWithTag("regional-towns").fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodesWithText("查看在线街道").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("城市范围").assertIsDisplayed()
            rule.onNodeWithContentDescription("第1站",substring=true).assertDoesNotExist()
            rule.onNodeWithText("待定位",substring=true).assertDoesNotExist()
            val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
            val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
            File(folder,"overseas-context.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
            }
            val density = ctx.resources.displayMetrics.density
            repeat(4) {
                rule.onRoot().performTouchInput { doubleClick(Offset(center.x, 76 * density)) }
                rule.waitForIdle()
            }
            rule.waitUntil(12_000) { rule.onAllNodesWithText("缩小看区域").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("缩小看区域").performClick()
            rule.waitUntil(12_000) {
                rule.onAllNodesWithTag("physical-map").fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodesWithTag("regional-towns").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("缩小看区域").assertDoesNotExist()
            assertFalse(prefs.getBoolean("tiles",false))
            rule.onNodeWithContentDescription("全图").performClick()
            rule.waitForIdle()
            rule.onNodeWithText("查看在线街道").performClick()
            rule.onNodeWithText("地图与资料").assertIsDisplayed()
            assertFalse(prefs.getBoolean("tiles",false))
            assertNull(buffer.latitude)
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            if (tiles == null) prefs.edit().remove("tiles").commit()
            else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }


    @Test fun singleParkDraftShowsItsLandWaterAndNamedStopWithoutNetworkAccess() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
        val trip = TripEntity("preview","柳州旅行",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day = DayEntity("park-day",trip.id,1,primaryCity="柳州",sortOrder=1)
        val stop = ItemEntity("park-only",trip.id,day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,
            "龙潭公园",city="柳州",sortOrder=1,createdAt="",updatedAt="")
        val book = Book(trip,listOf(day),listOf(stop))
        val chosen = mutableListOf<String>()
        try {
            prefs.edit().putBoolean("tiles",false).commit()
            runBlocking { CityAtlas.index(ctx) }
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme(darkTheme = false) {
                        Box(Modifier.fillMaxWidth().height(174.dp)) {
                            World(vm,book,book.items,174,"draft0") { chosen.add(it.id) }
                        }
                    }
                }
            }
            rule.waitUntil(20_000) {
                rule.onAllNodesWithText("1 个片区").fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodesWithTag("regional-atlas").fetchSemanticsNodes().isNotEmpty()
            }
            rule.waitForIdle()
            rule.onNodeWithText("正在绘制地图", substring = true).assertDoesNotExist()
            val image = rule.onNodeWithTag("regional-atlas").captureToImage().asAndroidBitmap()
            val map = if (image.config == Bitmap.Config.ARGB_8888) image else
                requireNotNull(image.copy(Bitmap.Config.ARGB_8888, false))
            File(folder,"park-draft.png").outputStream().use {
                assertTrue(map.compress(Bitmap.CompressFormat.PNG,100,it))
            }
            // Check real polygon fills, not the pin, a text count or a tag alone.
            var water = 0
            var park = 0
            val row = IntArray(map.width)
            for (y in 0 until map.height step 4) {
                map.getPixels(row, 0, row.size, 0, y, map.width, 1)
                for (x in row.indices step 4) when (row[x]) {
                    0xffc7efc2.toInt() -> park++
                    0xffc0ecff.toInt() -> water++
                }
            }
            assertTrue("Missing park fill: $park / water: $water", park > 50 && water > 25)
            rule.onNodeWithContentDescription("龙潭公园，片区",substring=true).assertIsDisplayed()
                .performTouchInput { click() }
            rule.runOnIdle { assertEquals(listOf(stop.id),chosen) }
            assertNull(stop.latitude)
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            if (tiles == null) prefs.edit().remove("tiles").commit()
            else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }

    @Test fun draftIntercityTicketKeepsBothPassengerStationsOnTheInitialMap() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
        val trip = TripEntity("preview","跨城预览",TripStatus.DRAFT, createdAt="",updatedAt="")
        val day = DayEntity("ticket-day",trip.id,1,primaryCity="深圳",sortOrder=1)
        val ticket = ItemEntity("1",trip.id,day.id,PoolState.SCHEDULED,ItemType.TRANSPORT,
            "跨城列车",city="深圳",sortOrder=1,createdAt="",updatedAt="",subtype="rail",
            boarding="深圳北站",dropoff="福州南站")
        val book = Book(trip,listOf(day),listOf(ticket))
        val chosen = mutableListOf<String>()
        try {
            prefs.edit().putBoolean("tiles",false).commit()
            runBlocking { CityAtlas.index(ctx) }
            assertEquals("福州",ticket.mapCity())
            assertEquals("深圳",ticket.ticketCity(ticket.boarding,"深圳"))
            val metro = ticket.copy(city="上海",subtype="metro",dropoff="南京西路站")
            assertEquals("上海",metro.mapCity())
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme {
                        Box(Modifier.fillMaxWidth().height(174.dp)) {
                            World(vm,book,book.items,174,"draft0") { chosen.add(it.id) }
                        }
                    }
                }
            }
            rule.onNodeWithText("0/1 站",substring=true).assertDoesNotExist()
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("虚线站序",substring=true).fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodesWithTag("physical-map").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("出发站，深圳北站").assertIsDisplayed()
            val destination = rule.onNodeWithContentDescription("福州南站",substring=true)
            destination.assertIsDisplayed()
            val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
            File(folder,"intercity-draft.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
            }
            destination.performTouchInput { click() }
            rule.runOnIdle { assertEquals(listOf(ticket.id),chosen) }
            assertNull(ticket.latitude)
            assertEquals("深圳",ticket.city)
            val origin = requireNotNull(CityAtlas.namedPassengerStation("深圳","深圳北站"))
            val end = requireNotNull(CityAtlas.namedPassengerStation("深圳","福州南站"))
            assertEquals("n5369745039",origin.id)
            assertEquals("n7719582540",end.id)
            assertEquals(origin.point,ticket.boardingPoint("深圳"))
            assertEquals(end.point,ticket.confirmedPoint(ctx,"福州"))
            assertEquals("n7076314532", CityAtlas.namedPassengerStation("福州","福州南站",metro=true)?.id)
            assertEquals("n9157637257", CityAtlas.namedPassengerStation("福州","东街口站",metro=true)?.id)
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            if (tiles == null) prefs.edit().remove("tiles").commit()
            else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }

    @Test fun aRealParkCanFindAnInternalFeatureBeyondTheNearbyRadiusAndUndoOnePath() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
        val trip = TripEntity("preview","园内导览",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day = DayEntity("park-day",trip.id,1,primaryCity="太原",sortOrder=1)
        val item = ItemEntity("park",trip.id,day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,
            "太原植物园",city="太原",sortOrder=1,createdAt="",updatedAt="")
        val book = Book(trip,listOf(day),listOf(item))
        runBlocking {
            CityAtlas.index(ctx)
            val sheet = loadForRoute(ctx,listOf("太原"))
            val origin = requireNotNull(item.confirmedPoint(ctx,item.city,sheet))
            val graph = requireNotNull(WalkAtlas.around(ctx,origin,margin=.016))
            val area = requireNotNull(siteArea(graph,origin,item.title,item.city,"w415271012",true))
            val feature = area.sights.single { it.ref == 13008462502L }
            assertTrue(feature.ref in area.owned)
            assertEquals("桃花园",feature.label)
            assertTrue(origin.metres(feature.point) > 700)
            val path = requireNotNull(graph.route(origin,feature.point))
            assertTrue(path.metres in 1170..1220)
        }
        fun found(text:String) {
            rule.waitUntil(20_000) { rule.onAllNodesWithText(text,substring=true).fetchSemanticsNodes().isNotEmpty() }
        }
        try {
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme {
                        androidx.compose.foundation.layout.Column(
                            Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState())
                        ) { SiteWalk(vm,book,item) }
                    }
                }
            }
            found("景区内与周边步道")
            rule.onNodeWithText("景区内与周边步道").performClick()
            rule.onNode(hasSetTextAction()).performTextReplacement("桃花园")
            found("✓  桃花园")
            found("选这段，继续走")
            rule.onNodeWithText("范围内 · 直线约",substring=true).assertExists()
            rule.onNodeWithContentDescription("当前地标附近 → 桃花园").performScrollTo().performTouchInput { click() }
            rule.onNodeWithContentDescription("步道全图").assertIsDisplayed().performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodes(hasTestTag("regional-atlas") and hasAnyAncestor(isDialog()),useUnmergedTree=true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.waitForIdle()
            val dialog = rule.onNode(isDialog()).captureToImage().asAndroidBitmap()
            File(folder,"park-internal.png").outputStream().use {
                assertTrue(dialog.compress(Bitmap.CompressFormat.PNG,100,it))
            }
            rule.onAllNodes(hasContentDescription("预览到",substring=true)).onFirst()
                .assertIsDisplayed().performTouchInput { click() }
            rule.onNodeWithText("当前地标附近 → 桃花园").assertDoesNotExist()
            rule.onNodeWithContentDescription("关闭步道").assertIsDisplayed().performClick()
            rule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("桃花园")
            found("✓  桃花园")
            found("选这段，继续走")
            rule.onNodeWithText("选这段，继续走").performScrollTo().performClick()
            found("已选 1 段")
            rule.onNodeWithText("撤回上一段").performScrollTo().performClick()
            rule.onNodeWithText("已选 1 段",substring=true).assertDoesNotExist()
            assertNull(item.latitude)
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
        }
    }

    @Test fun plannerReviewReadsOnlyVerifiedPublicMatchesAlreadyInTheAtlas() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        runBlocking {
            CityAtlas.index(ctx)
            val imported = ItemEntity("r", "preview", "d", PoolState.SCHEDULED, ItemType.SIGHTSEEING,
                "第 2 天的演练地点 5", sourceType = "导入", sortOrder = 0, createdAt = "", updatedAt = "")
            assertTrue(imported.needsRoadHint(null))
            assertFalse(imported.namesRoadCity())
            assertTrue(imported.copy(title = "抵达南京").namesRoadCity())
            assertTrue(imported.copy(title = "杭州").namesRoadCity())
            val entries = listOf(imported, imported.copy(id = "h", city = "杭州"),
                imported.copy(id = "n", title = "南京"))
            val book = Book(TripEntity("preview", "地点演练", TripStatus.DRAFT, createdAt = "", updatedAt = ""),
                listOf(DayEntity("d", "preview", 1, sortOrder = 1)), entries)
            // A miss is cached for the lookup, not for the row. Its own
            // explicit city, day and trip fallback remain independent.
            assertEquals(listOf("南京","杭州","南京","南京"), mapHints(book, entries, "d"))
            Districts.load(ctx, "福州")
            val south = requireNotNull(reviewAccess("福州", "福州南站"))
            assertTrue("铁路 福州南站" in south && "地铁 福州火车南站" in south)
            assertFalse("站站" in south)
            val door = requireNotNull(reviewAccess("福州", "东街口站C口"))
            assertTrue("C口" in door && "鼓楼区" in door)
            assertNull(reviewAccess("福州", "东街口站Z9口"))
            assertNull(reviewAccess("福州", "东街口站C口 https://invalid.example"))
            Districts.load(ctx, "泉州")
            val temple = requireNotNull(reviewAccess("泉州", "开元寺"))
            assertTrue("鲤城区" in temple && "永春县" in temple)
            assertTrue("主入口" in temple && "出口" in temple)
            assertNull(reviewAccess("泉州", "福州南站"))
            val hill = imported.copy(id = java.util.UUID.randomUUID().toString(), tripId = "private-gate-qa",
                title = "清源山", sourceType = null, city = "泉州")
            val entry = hill.placeOptions(ctx, "泉州").first { it.role == PlaceRole.VISITOR }
            val version = PublicData.choiceRevision(ctx, hill, "泉州")
            assertTrue(hill.canShareRoadPoint(ctx, "泉州", version))
            try {
                assertTrue(PublicData.choose(ctx, hill, "泉州", entry))
                assertEquals(entry.point, hill.confirmedPoint(ctx, "泉州"))
                assertFalse(hill.canShareRoadPoint(ctx, "泉州", PublicData.choiceRevision(ctx, hill, "泉州")))
            } finally {
                PublicData.choose(ctx, hill, "泉州", null)
            }
            assertFalse(hill.canShareRoadPoint(ctx, "泉州", version))
            assertTrue(hill.canShareRoadPoint(ctx, "泉州", PublicData.choiceRevision(ctx, hill, "泉州")))
            Districts.load(ctx, "上海")
            val square = requireNotNull(reviewAccess("上海", "人民广场站"))
            assertTrue("多个图点关联同一站条目" in square)
            assertTrue("换乘与通行需另核" in square)
        }
    }

    @Test fun longPressAndChooseAnotherSlotWhenTwoNeighboursAreProtected() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val trip = TripEntity("pin-check","地图落点演练",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day = DayEntity("d",trip.id,1,primaryCity="太原",sortOrder=1)
        val first = ItemEntity("one",trip.id,day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,
            "太原植物园",city="太原",fixedLevel=FixedLevel.HARD,sortOrder=1000,
            latitude=37.746997,longitude=112.459049,datum="WGS84",createdAt="",updatedAt="")
        val second = first.copy(id="two",title="水景园",sortOrder=1001,latitude=37.742996,
            longitude=112.465051,actualCostMinor=100)
        val book = Book(trip,listOf(day),listOf(first,second))
        val vm = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        val density = ctx.resources.displayMetrics.density
        try {
            prefs.edit().putBoolean("tiles",false).commit()
            runBlocking { CityAtlas.index(ctx) }
            rule.runOnUiThread {
                rule.activity.setContent {
                    TripExecutorTheme {
                        Box(Modifier.fillMaxWidth().height(340.dp)) {
                            World(vm,book,book.items,340,day.id) {}
                        }
                    }
                }
            }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("1").fetchSemanticsNodes().isNotEmpty() }
            // The middle is open terrain. The two stations are at the
            // opposite edges and neither should consume the long press.
            rule.onRoot().performTouchInput { longClick(Offset(center.x, 164 * density)) }
            rule.onNodeWithContentDescription("落点").assertIsDisplayed()
            rule.onNodeWithText("插入行程").performClick()
            rule.onNodeWithText("预览").assertIsEnabled()
            rule.onNodeWithText("在「水景园」之前").performScrollTo().performClick()
            rule.onNodeWithText("不能插在两项受保护", substring=true).assertIsDisplayed()
            rule.onNodeWithText("预览").assertIsNotEnabled()
            rule.onNodeWithText("放在最后",substring=true).performScrollTo().performClick()
            rule.onNodeWithText("不能插在两项受保护", substring=true).assertDoesNotExist()
            rule.onNodeWithText("预览").assertIsEnabled()
            rule.onNodeWithText("继续纠偏").performClick()
            rule.onNodeWithContentDescription("落点").assertIsDisplayed()
            rule.onNodeWithText("取消").performClick()
            rule.onNodeWithContentDescription("落点").assertDoesNotExist()
            rule.onNodeWithText("1").assertIsDisplayed()
            rule.onNodeWithText("2").assertIsDisplayed()
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            if (tiles == null) prefs.edit().remove("tiles").commit()
            else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }

    @Test fun collapsedRailDayShowsActualStationThenFullRouteAfterExpansion() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
        val trip = TripEntity("preview","跨城短视野",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day = DayEntity("short-day",trip.id,2,primaryCity="南京",sortOrder=2)
        val ticket = ItemEntity("rail-short",trip.id,day.id,PoolState.SCHEDULED,ItemType.TRANSPORT,
            "跨城列车",city="南京",sortOrder=1,createdAt="",updatedAt="",subtype="rail",
            boarding="南京站",dropoff="青岛站")
        val book = Book(trip,listOf(day),listOf(ticket))
        val height = androidx.compose.runtime.mutableIntStateOf(104)
        val vm = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        fun shot(name: String) {
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("physical-map").fetchSemanticsNodes().isNotEmpty() }
            rule.waitForIdle()
            val image = rule.onRoot().captureToImage().asAndroidBitmap()
            File(folder,"$name.png").outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }
        try {
            prefs.edit().putBoolean("tiles",false).commit()
            runBlocking { CityAtlas.index(ctx) }
            rule.runOnUiThread {
                rule.activity.setContent {
                    TripExecutorTheme {
                        val h = height.intValue
                        Box(Modifier.fillMaxWidth().height((h+18).dp)) {
                            World(vm,book,book.items,h,day.id) {}
                        }
                    }
                }
            }
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("compact-station").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("compact-station").assertIsDisplayed()
            rule.onNodeWithText("虚线站序", substring = true).assertIsDisplayed()
            shot("collapsed-rail")
            rule.runOnIdle { height.intValue = 551 }
            rule.waitForIdle()
            rule.onNodeWithTag("compact-station").assertDoesNotExist()
            rule.onNodeWithContentDescription("出发站，南京站").assertIsDisplayed()
            rule.onNodeWithContentDescription("青岛站", substring = true).assertIsDisplayed()
            shot("expanded-rail")
            // The first expanded frame can precede the 105 ms camera hold.
            // Wait for the geographical midpoint, not just the end of layout.
            val d = ctx.resources.displayMetrics.density
            val expected = (551 + 56) / 2f
            val start = rule.onNodeWithContentDescription("出发站，南京站")
            val end = rule.onNodeWithContentDescription("青岛站", substring = true)
            fun midpointY() = (start.fetchSemanticsNode().boundsInRoot.center.y +
                end.fetchSemanticsNode().boundsInRoot.center.y) / (2 * d)
            rule.mainClock.advanceTimeBy(480)
            rule.waitUntil(5_000) { kotlin.math.abs(midpointY() - expected) < 1.1f }
            for (entry in listOf(start,end)) {
                val hit = entry.fetchSemanticsNode().boundsInRoot
                assertTrue(hit.top / d > 104 && hit.bottom / d < 551 - 48)
            }
            shot("settled-rail")
            rule.runOnIdle { height.intValue = 104 }
            rule.mainClock.advanceTimeBy(480)
            rule.waitUntil(5_000) {
                rule.onAllNodesWithTag("compact-station").fetchSemanticsNodes().isNotEmpty()
            }
            shot("return-rail")
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            if (tiles == null) prefs.edit().remove("tiles").commit() else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }

    @Test fun selectingATicketDepartureRatherThanItsArrivalKeepsItCentredOnReturn() = measured("ticket") {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
        val trip = TripEntity("preview","铁路票两端",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day = DayEntity("tap-day",trip.id,1,primaryCity="深圳",sortOrder=1)
        val ticket = ItemEntity("rail-tap",trip.id,day.id,PoolState.SCHEDULED,ItemType.TRANSPORT,
            "跨城列车",city="深圳",sortOrder=1,createdAt="",updatedAt="",subtype="rail",
            boarding="深圳北站",dropoff="福州南站")
        val book = Book(trip,listOf(day),listOf(ticket))
        val detail = androidx.compose.runtime.mutableStateOf(false)
        val vm = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        val oldFocus = rule.runOnIdle { vm.focus }
        val start = "出发站，深圳北站"
        fun coordinates(): Pair<Float,Float> {
            rule.waitForIdle()
            val marker = rule.onNodeWithContentDescription(start).assertIsSelected()
                .fetchSemanticsNode().boundsInRoot.center
            val container = rule.onRoot().fetchSemanticsNode().boundsInRoot
            val density = ctx.resources.displayMetrics.density
            return (marker.x - container.center.x) / density to (marker.y - container.top) / density
        }
        fun awaitBackdrop() = rule.waitUntil(20_000) {
            rule.onAllNodesWithTag("physical-map").fetchSemanticsNodes().isNotEmpty()
        }
        fun shot(name: String,selectedY: Float) {
            awaitBackdrop()
            val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
            val d = ctx.resources.displayMetrics.density
            // At this scale the southwest edge of this view is open sea
            // south of Hainan. The old partial preview drew a grey strip.
            val sample = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap
                else requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888,false))
            val ocean = sample.getPixel((8*d).toInt(),((selectedY+214)*d).toInt())
            assertTrue("Earth backdrop must reach the left edge",android.graphics.Color.blue(ocean) >
                android.graphics.Color.red(ocean) + 20)
            File(folder,"$name.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }
        try {
            prefs.edit().putBoolean("tiles",false).commit()
            runBlocking { CityAtlas.index(ctx) }
            rule.runOnUiThread {
                vm.focus = null
                rule.activity.setContent {
                    TripExecutorTheme {
                        val full = detail.value
                        val id = if (full) "poi/${day.id}" else day.id
                        Box(Modifier.fillMaxWidth().height(if (full) 790.dp else 569.dp)) {
                            androidx.compose.runtime.key(id) {
                                World(vm,book,book.items,if (full) 316 else 551,id) {
                                    vm.focus = it.id
                                    detail.value = true
                                }
                            }
                        }
                    }
                }
            }
            rule.waitUntil(20_000) { rule.onAllNodesWithContentDescription(start).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("周边").assertIsDisplayed()
            awaitBackdrop()
            rule.onNodeWithContentDescription(start).performTouchInput { click() }
            rule.waitUntil(5_000) { detail.value }
            rule.onNodeWithText("周边").assertDoesNotExist()
            val (dx,y) = coordinates()
            assertEquals(0f,dx,1f)
            assertEquals(185.5f,y,1f)
            shot("detail-departure", y)
            rule.runOnIdle { detail.value = false }
            rule.onNodeWithText("周边").assertIsDisplayed()
            val (returnedX, returnedY) = coordinates()
            assertEquals(0f,returnedX,1f)
            assertTrue(returnedY - y in 90f..135f)
            shot("departure-return", returnedY)
        } finally {
            rule.runOnUiThread {
                rule.activity.setContent {}
                vm.focus = oldFocus
            }
            if (tiles == null) prefs.edit().remove("tiles").commit() else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }

    @Test fun dayCamerasRemainIndependentAcrossTabsAndRestoringTheComposeRegistry() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val trip = TripEntity("preview","视野保留",TripStatus.DRAFT,createdAt="",updatedAt="")
        val days = listOf("成都","拉萨").mapIndexed { i,city ->
            DayEntity("day-$i",trip.id,i+1,primaryCity=city,sortOrder=i+1)
        }
        val stops = listOf(GeoPoint(30.658,104.066),GeoPoint(29.653,91.122)).mapIndexed { i,p ->
            ItemEntity("sample-$i",trip.id,days[i].id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,
                "视野样本$i",city=days[i].primaryCity,sortOrder=1,latitude=p.latitude,longitude=p.longitude,
                datum="WGS84",createdAt="",updatedAt="")
        }
        val book = Book(trip,days,stops)
        val index = androidx.compose.runtime.mutableIntStateOf(0)
        val taps = mutableListOf<String>()
        val vm = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        // MainActivity already has content. Replace it through the same host
        // as the other tests while using the stock Compose restoration driver.
        val host = object : ComposeContentTestRule by rule {
            override fun setContent(composable: @androidx.compose.runtime.Composable () -> Unit) {
                rule.runOnUiThread { rule.activity.setContent(content = composable) }
            }
        }
        val restore = StateRestorationTester(host)
        val density = ctx.resources.displayMetrics.density
        fun markerX(i: Int): Float {
            val selector = "视野样本$i"
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription(selector,substring=true).fetchSemanticsNodes().isNotEmpty()
            }
            val marker = rule.onNodeWithContentDescription(selector,substring=true).fetchSemanticsNode()
            return marker.boundsInRoot.center.x / density
        }
        try {
            prefs.edit().putBoolean("tiles",false).commit()
            runBlocking { CityAtlas.index(ctx) }
            restore.setContent {
                TripExecutorTheme {
                    val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                    val i = index.intValue
                    val id = days[i].id
                    androidx.compose.runtime.key(id) {
                        holder.SaveableStateProvider(trip.id+"/"+id) {
                            Box(Modifier.fillMaxWidth().height(340.dp)) {
                                World(vm,book,listOf(stops[i]),340,id) { taps.add(it.id) }
                            }
                        }
                    }
                }
            }
            val initial = markerX(0)
            rule.onRoot().performTouchInput {
                swipe(androidx.compose.ui.geometry.Offset(141*density,86*density),
                    androidx.compose.ui.geometry.Offset(73*density,86*density),320)
            }
            val shifted = markerX(0)
            assertTrue(initial - shifted in 28f..85f)
            rule.runOnIdle { index.intValue = 1 }
            assertEquals(initial,markerX(1),1f)
            rule.runOnIdle { index.intValue = 0 }
            assertEquals(shifted,markerX(0),1f)
            restore.emulateSavedInstanceStateRestore()
            assertEquals(shifted,markerX(0),1f)
            rule.onNodeWithContentDescription("全图").performClick()
            assertEquals(initial,markerX(0),1f)
            assertTrue(taps.isEmpty())
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            if (tiles == null) prefs.edit().remove("tiles").commit()
            else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }

    @Test fun repeatedVisitsAtTheSameCoordinateRemainSelectableWithLargeText() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val trip = TripEntity("preview","重复到访",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day = DayEntity("same-spot",trip.id,1,primaryCity="太原",sortOrder=1)
        val stops = listOf("竹园上午参观","竹园午后集合").mapIndexed { i, name ->
            ItemEntity("same-$i",trip.id,day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,
                name,city="太原",sortOrder=i,latitude=37.749365,longitude=112.460758,
                datum="WGS84",createdAt="",updatedAt="")
        }
        val book = Book(trip,listOf(day),stops)
        val selected = mutableListOf<String>()
        try {
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    val density = androidx.compose.ui.platform.LocalDensity.current.density
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density,1.6f)
                    ) {
                        TripExecutorTheme {
                            Box(Modifier.fillMaxWidth().height(340.dp)) {
                                World(vm,book,stops,340,day.id) { selected += it.id }
                            }
                        }
                    }
                }
            }
            val label = "2 个地点，选择地点"
            rule.waitUntil(15_000) { rule.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
            for (i in listOf(1,0)) {
                rule.onNodeWithContentDescription(label).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                    .performTouchInput { click() }
                rule.onNodeWithText("选择地点").assertIsDisplayed()
                rule.onNodeWithText(stops[i].title,substring=true).performScrollTo().assertIsDisplayed().performClick()
                rule.waitUntil(5_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            }
            assertEquals(listOf("same-1","same-0"),selected)
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
        }
    }

    @Test fun aCrowdedOverviewStillOpensTheLastDateByItsStableId() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
        val days = (1..25).map { DayEntity("same-day-$it","preview",it,primaryCity="太原",sortOrder=it) }
        val stops = days.map { day ->
            ItemEntity("visit-" + day.dayIndex,"preview",day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,
                "竹园",city="太原",sortOrder=1,latitude=37.749365,longitude=112.460758,
                datum="WGS84",createdAt="",updatedAt="")
        }
        val point = GeoPoint(37.749365,112.460758).project()
        val chosen = mutableListOf<String>()
        try {
            rule.runOnUiThread {
                rule.activity.setContent {
                    TripExecutorTheme {
                        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(360.dp)) {
                            val screen = MapViewport(MapCamera(point.first,point.second,14f),maxWidth.value,360f,360f)
                            OverviewPins(screen,stops,days,List(stops.size) { point },emptyList(),emptyMap(),emptySet()) {
                                chosen += it.id
                            }
                        }
                    }
                }
            }
            val more = rule.onNodeWithText("另 ",substring=true)
            more.assertIsDisplayed().assertHeightIsAtLeast(48.dp).performTouchInput { click() }
            val list = rule.onNodeWithTag("overview-date-choices")
            list.performScrollToNode(hasText("DAY 25"))
            rule.waitForIdle()
            val bitmap = rule.onNode(isDialog()).captureToImage().asAndroidBitmap()
            File(folder,"overview-picker.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
            }
            rule.onNodeWithText("DAY 25").assertIsDisplayed().performTouchInput { click() }
            rule.waitUntil(5_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            rule.runOnIdle { assertEquals(listOf("visit-25"),chosen) }
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
        }
    }

    @Test fun narrowMapsAtDoubleTypeKeepVisibleSourcesSeparateFromEveryControl() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
        val trip = TripEntity("preview","窄屏两地",TripStatus.DRAFT,createdAt="",updatedAt="")
        val day = DayEntity("map-width",trip.id,1,primaryCity="深圳",sortOrder=1)
        val stops = listOf("深圳北站" to GeoPoint(22.609,114.028),"福州南站" to GeoPoint(25.987,119.391))
            .mapIndexed { i, (name,p) ->
                ItemEntity("width-$i",trip.id,day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,name,
                    city=name.take(2),sortOrder=i,latitude=p.latitude,longitude=p.longitude,
                    datum="WGS84",sourceType="手动落点",createdAt="",updatedAt="")
            }
        val book = Book(trip,listOf(day),stops)
        val width = androidx.compose.runtime.mutableIntStateOf(320)
        val pixels = ctx.resources.displayMetrics.widthPixels
        try {
            prefs.edit().putBoolean("tiles",false).commit()
            runBlocking { CityAtlas.index(ctx) }
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    val w = width.intValue
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(pixels.toFloat()/w,2f)
                    ) {
                        TripExecutorTheme {
                            Box(Modifier.fillMaxWidth().height(260.dp).testTag("footer-fixture")) {
                                World(vm,book,stops,260,"draft0") {}
                            }
                        }
                    }
                }
            }
            for (w in listOf(320,270,220)) {
                rule.runOnIdle { width.intValue = w }
                rule.waitUntil(12_000) {
                    rule.onAllNodesWithTag("physical-map").fetchSemanticsNodes().isNotEmpty() &&
                        rule.onAllNodesWithText("GeoNames",substring=true).fetchSemanticsNodes().isNotEmpty()
                }
                rule.waitForIdle()
                val credit = rule.onNodeWithTag("map-credit").assertIsDisplayed()
                val guide = mapFooterSpace(w.toFloat(),2f,false)
                val nearby = if (guide.compactSwitch) rule.onNodeWithContentDescription("周边") else rule.onNodeWithText("周边")
                val controls = listOf(nearby,rule.onNodeWithContentDescription("回中"),rule.onNodeWithContentDescription("全图"))
                val bounds = (controls + credit).map { it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
                bounds.forEachIndexed { i, hit ->
                    for (other in bounds.take(i)) assertFalse("$w overlap $hit / $other", hit.overlaps(other))
                    if (i < controls.size) assertTrue(hit.width >= 48f * pixels / w - 1 && hit.height >= 48f * pixels / w - 1)
                }
                val text = rule.onNodeWithText("© OpenStreetMap",substring=true,useUnmergedTree=true)
                val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                text.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) {
                    assertTrue(it(results))
                }
                assertFalse(results.single().hasVisualOverflow)
                assertTrue(results.single().lineCount <= 2)
                val image = rule.onNodeWithTag("footer-fixture").captureToImage().asAndroidBitmap()
                File(folder,"controls-$w.png").outputStream().use {
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            }
            rule.onNodeWithTag("map-credit").performTouchInput { click() }
            rule.onNodeWithText("地图与资料").assertIsDisplayed()
            rule.onNodeWithText("取消").performClick()
            rule.waitUntil(5_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            if (tiles == null) prefs.edit().remove("tiles").commit()
            else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }

    @Test fun shortDrawerAtDoubleTypeKeepsTheMapAndStationSwipeReachable() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val trip = TripEntity("preview", "横屏地图演练", TripStatus.DRAFT, createdAt = "", updatedAt = "")
        val days = listOf(DayEntity("short-1", trip.id, 1, primaryCity = "太原", sortOrder = 1),
            DayEntity("short-2", trip.id, 2, primaryCity = "太原", sortOrder = 2))
        val stops = listOf("太原植物园" to GeoPoint(37.746997, 112.459049),
            "水景园" to GeoPoint(37.742996, 112.465051), "竹园" to GeoPoint(37.749365, 112.460758))
            .mapIndexed { i, (name, p) ->
                ItemEntity("short-stop-$i", trip.id, days[i/2].id, PoolState.SCHEDULED, ItemType.SIGHTSEEING, name,
                    city = "太原", sortOrder = i, latitude = p.latitude, longitude = p.longitude,
                    datum = "WGS84", sourceType = "手动落点", createdAt = "", updatedAt = "")
            }
        val book = Book(trip, days, stops)
        val vm = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        val previous = rule.runOnIdle { Triple(vm.dayId, vm.focus, vm.openMap) }
        val height = androidx.compose.runtime.mutableIntStateOf(310)
        val scale = ctx.resources.displayMetrics.widthPixels / 720f
        val folder = File(ctx.cacheDir, "map61").apply { mkdirs() }
        fun checkFooter(name: String) {
            rule.waitForIdle()
            val fixture = rule.onNodeWithTag("short-map-fixture")
            val limits = fixture.fetchSemanticsNode().boundsInRoot
            val grip = rule.onNodeWithTag("sheet-handle").fetchSemanticsNode().boundsInRoot
            assertTrue((grip.top - limits.top) / scale > 145f)
            val pager = rule.onNodeWithTag("short-day-pager").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(pager.bottom <= limits.bottom + 1f && pager.top >= grip.bottom - 1f)
            assertTrue(pager.height >= 48f * scale)
            for (icon in listOf("回中", "全图")) {
                val hit = rule.onNodeWithContentDescription(icon).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue(hit.width >= 48f * scale - 1 && hit.height >= 48f * scale - 1)
                assertTrue(hit.bottom <= grip.top + 1f)
            }
            val bitmap = fixture.captureToImage().asAndroidBitmap()
            File(folder, name + ".png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        try {
            prefs.edit().putBoolean("tiles", false).commit()
            runBlocking { CityAtlas.index(ctx) }
            rule.runOnUiThread {
                vm.select(days.first().id, null)
                vm.openMap = false
                rule.activity.setContent {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(scale, 2f)
                    ) {
                        TripExecutorTheme {
                            Box(Modifier.fillMaxWidth().height(height.intValue.dp).testTag("short-map-fixture")) {
                                Schedule(vm, book)
                            }
                        }
                    }
                }
            }
            val handle = rule.onNodeWithTag("sheet-handle")
            val before = handle.fetchSemanticsNode().boundsInRoot.top
            handle.performClick()
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("short-day-pager").fetchSemanticsNodes().isNotEmpty() }
            checkFooter("short-map-310")
            rule.onNodeWithTag("short-day-pager").performTouchInput { swipeLeft() }
            rule.waitUntil(10_000) { vm.focus == stops[1].id }
            rule.runOnIdle { height.intValue = 488 }
            checkFooter("short-map-488")
            rule.runOnIdle { assertEquals(stops[1].id, vm.focus) }
            rule.onNodeWithText("DAY 2").performClick()
            rule.waitUntil(10_000) { vm.focus == stops[2].id }
            handle.performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("short-day-pager").assertDoesNotExist()
            handle.performClick()
            rule.waitForIdle()
            assertEquals(before, handle.fetchSemanticsNode().boundsInRoot.top, 2f)
        } finally {
            rule.runOnUiThread {
                rule.activity.setContent {}
                vm.select(previous.first, previous.second)
                vm.openMap = previous.third
            }
            if (tiles == null) prefs.edit().remove("tiles").commit()
            else prefs.edit().putBoolean("tiles", tiles).commit()
        }
    }

    @Test fun overviewKeepsTheOnlyKnownDepartureSelectable() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val trip = TripEntity("preview", "跨城总览", TripStatus.DRAFT, createdAt = "", updatedAt = "")
        val day = DayEntity("travel", trip.id, 2, primaryCity = "南京", sortOrder = 2)
        val ticket = ItemEntity("rail", trip.id, day.id, PoolState.SCHEDULED, ItemType.TRANSPORT,
            "测试车次", subtype = "rail", boarding = "南京站", dropoff = "抵达站待补录",
            city = "南京", sortOrder = 1, createdAt = "", updatedAt = "")
        val book = Book(trip, listOf(day), listOf(ticket))
        val selected = mutableListOf<String>()
        try {
            prefs.edit().putBoolean("tiles",false).commit()
            runBlocking { CityAtlas.index(ctx) }
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme {
                        Box(Modifier.fillMaxWidth().height(410.dp)) {
                            World(vm, book, book.items, 410, "all") { selected.add(it.id) }
                        }
                    }
                }
            }
            rule.waitUntil(20_000) { rule.onAllNodesWithText("抵达点待核").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("DAY 2").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                .performTouchInput { click() }
            rule.runOnIdle { assertEquals(listOf(ticket.id), selected) }
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            if (tiles == null) prefs.edit().remove("tiles").commit()
            else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }

    @Test fun overviewDatePillsChooseTheCorrectDayWithSeparateTouchTargets() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04",0)
        val tiles = if (prefs.contains("tiles")) prefs.getBoolean("tiles",false) else null
        val folder = File(ctx.cacheDir,"map61").apply { mkdirs() }
        val trip = TripEntity("preview","分日总览",TripStatus.DRAFT,createdAt="",updatedAt="")
        val points = listOf(GeoPoint(37.747,112.459),GeoPoint(36.067,120.38),GeoPoint(32.073,118.79),
            GeoPoint(26.08,119.29), GeoPoint(30.66,104.07))
        val days = points.indices.map { i -> DayEntity("day-$i", trip.id,i+1,sortOrder=i+1) }
        val rows = days.flatMapIndexed { i,d -> List(2) { j ->
            ItemEntity("row-$i-$j",trip.id,d.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,"测试标记",
                sortOrder = j + 1, latitude = points[i].latitude + j*.02, longitude = points[i].longitude,
                datum = "WGS84",approach = 20,createdAt = "",updatedAt = "")
        } }
        val book = Book(trip,days,rows)
        val chosen = mutableListOf<String?>()
        try {
            prefs.edit().putBoolean("tiles", false).commit()
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme {
                        Box(Modifier.fillMaxWidth().height(550.dp)) {
                            World(vm,book,rows,550,"all") { chosen.add(it.dayId) }
                        }
                    }
                }
            }
            rule.waitUntil(18_000) { rule.onAllNodesWithTag("physical-map").fetchSemanticsNodes().isNotEmpty() }
            val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
            File(folder,"overview-days.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
            }
            for (day in days) {
                val button = rule.onNodeWithText("DAY " + day.dayIndex)
                button.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
                button.performTouchInput { click() }
            }
            rule.runOnIdle { assertEquals(days.map { it.id },chosen) }
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            if (tiles == null) prefs.edit().remove("tiles").commit()
            else prefs.edit().putBoolean("tiles",tiles).commit()
        }
    }

    @Test fun realBundledWalkHonoursTheParentAndDoesNotRequireAConnection() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val p = GeoPoint(37.746997, 112.459049)
        val graph = requireNotNull(WalkAtlas.around(ctx, p, margin = .009))
        val garden = graph.sites.single { it.ref == -415271012L }
        val feature = graph.sites.single { it.ref == 13008462503L }
        assertEquals("太原植物园", garden.name)
        assertEquals("水景园", feature.name)
        assertEquals(garden.ref, feature.parentRef)
        val result = requireNotNull(graph.route(garden.point, feature.point))
        assertTrue(result.metres > garden.point.metres(feature.point))
        assertTrue(result.points.size >= 4)
        assertTrue(result.startOffset <= 45 && result.endOffset <= 45)
        val atlas = OpenAtlas(ctx)
        val route = requireNotNull(atlas.suggest(RoadKey(garden.point, feature.point, "步行"), false, false))
        assertEquals("离线 OSM", route.source)
        assertTrue(route.distanceMeters > 0 && route.durationMinutes > 0)
    }


    @Test fun namedAttractionAndLandmarkAreAreasOnlyWhenLocalStreetGeometryAgrees() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        CityAtlas.index(ctx)
        fun row(city: String, name: String) = ItemEntity("area-$name", "street-preview", "day", PoolState.SCHEDULED,
            ItemType.SIGHTSEEING, name, city = city, sortOrder = 1, createdAt = "", updatedAt = "")
        for ((city, name) in listOf("成都" to "春熙路", "北京" to "南锣鼓巷", "上海" to "南京路步行街")) {
            val sheets = loadForRoute(ctx, listOf(city))
            val stop = row(city, name)
            val known = requireNotNull(stop.confirmedPoint(ctx, city, sheets))
            assertTrue(name, stop.isAreaMarker(ctx, city, sheets))
            val fixed = stop.copy(latitude = known.latitude, longitude = known.longitude, datum = "WGS84")
            assertFalse(name, fixed.isAreaMarker(ctx, city, sheets))
        }
        val sheets = loadForRoute(ctx, listOf("南京"))
        assertFalse(row("南京", "南京总统府").isAreaMarker(ctx, "南京", sheets))
        val zone = row("北京", "烟袋斜街")
        val local = LocalResolution(null, emptyList(), PlaceIssue.NONE)
        assertNull(StreetIndex.resolve(ctx, zone.title, local, zone.city, emptyList()))
        val east = GeoPoint(39.937882, 116.389759)
        val west = GeoPoint(39.937929, 116.387440)
        val selected = requireNotNull(StreetIndex.resolve(ctx, zone.title, local, zone.city, listOf(east, west)))
        val route = requireNotNull(streetRoute(selected.runs, east, west))
        assertEquals("西", route.direction)
        assertEquals(listOf(42676210L), route.sources)
    }

    @Test fun namedStreetPreviewStaysOnVerifiedWaysAndReversesWithAdjacentStops() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val folder = File(ctx.cacheDir, "map61").apply { mkdirs() }
        val trip = TripEntity("street-sample", "街段预览", TripStatus.DRAFT, createdAt = "", updatedAt = "")
        val day = DayEntity("street-preview", trip.id, 1, primaryCity = "泉州", sortOrder = 1)
        fun item(order: Int, name: String, p: GeoPoint?) = ItemEntity("street$order", trip.id, day.id, PoolState.SCHEDULED,
            ItemType.SIGHTSEEING, name, city = "泉州", sortOrder = order, createdAt = "", updatedAt = "",
            latitude = p?.latitude, longitude = p?.longitude, datum = if (p == null) null else "WGS84")
        val from = item(1, "开元寺", GeoPoint(24.917327,118.581074))
        val street = item(2, "西街", null)
        val to = item(3, "东侧街口", GeoPoint(24.915315,118.586484))
        val book = Book(trip,listOf(day),listOf(from,street,to))
        runBlocking {
            // Simulate a user returning from other regions. The same city
            // drawing survives while its independently paged POIs roll out.
            val drawing = CityAtlas.load(ctx, "泉州")
            for (district in listOf("定安县","屯昌县","澄迈县","五指山市","保亭黎族苗族自治县",
                "琼中黎族苗族自治县","白沙黎族自治县","陵水黎族自治县","乐东黎族自治县"))
                PoiCatalogue.load(ctx,district)
            assertSame(drawing,CityAtlas.sheet("泉州"))
            val guide = requireNotNull(resolveStreetGuide(ctx, book, street, "泉州"))
            assertEquals(559, guide.route.path.metres)
            assertEquals("东", guide.route.direction)
            assertEquals(2, guide.features.size)
            val other = book.copy(items=listOf(to.copy(sortOrder=1),street,from.copy(sortOrder=3)))
            val reverse = requireNotNull(resolveStreetGuide(ctx, other, street, "泉州"))
            assertEquals(guide.route.path.points.reversed(), reverse.route.path.points)
            assertNull(resolveStreetGuide(ctx, book, street.copy(latitude=24.917,longitude=118.6,datum="WGS84"), "泉州"))
        }
        fun snapshot(tag: String) {
            val child = hasTestTag("regional-atlas") and hasAnyAncestor(hasTestTag(tag))
            rule.waitUntil(20_000) {
                rule.onAllNodes(child, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            rule.waitForIdle()
            val image = rule.onNodeWithTag(tag,useUnmergedTree=true).captureToImage().asAndroidBitmap()
            File(folder,"$tag.png").outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
        }
        try {
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme {
                        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
                            StreetDirections(vm, book, street, "泉州")
                        }
                    }
                }
            }
            rule.waitUntil(20_000) { rule.onAllNodesWithText("沿西街向东走").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("沿西街向东走").performClick()
            snapshot("street-mini")
            rule.onNodeWithTag("street-mini",useUnmergedTree=true).performTouchInput { click() }
            snapshot("street-full")
            rule.onNodeWithContentDescription("关闭街段").performClick()
            rule.onNodeWithTag("street-full",useUnmergedTree=true).assertDoesNotExist()
            assertNull(street.latitude)
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
        }
    }

    @Test fun taxiShortcutAndFullScreenWalkUseTheSelectedProfileAndOnlyLocalMapEvidence() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val folder = File(ctx.cacheDir, "map61").apply { mkdirs() }
        val trip = TripEntity("leg-sample", "预览", TripStatus.DRAFT, createdAt = "", updatedAt = "")
        val day = DayEntity("day-preview", trip.id, 1, primaryCity = "昆明", sortOrder = 1)
        val a = GeoPoint(25.144856, 102.749484)
        val b = GeoPoint(25.142737, 102.744601)
        fun stop(id: Int, name: String, p: GeoPoint) = ItemEntity("walk$id", trip.id, day.id, PoolState.SCHEDULED,
            ItemType.SIGHTSEEING, name, city = "昆明", sortOrder = id, createdAt = "", updatedAt = "",
            latitude = p.latitude, longitude = p.longitude, datum = "WGS84")
        val from = stop(1,"黑龙潭公园",a)
        val to = stop(2,"盆景园",b).copy(sourceType = "测试｜抵达步行")
        val book = Book(trip, listOf(day), listOf(from,to))
        val route = runBlocking {
            CityAtlas.index(ctx)
            requireNotNull(OpenAtlas(ctx).suggest(RoadKey(a,b,"步行"), publicPair = false, allowRemote = false))
        }
        assertEquals("离线 OSM",route.source)
        assertTrue(route.distanceMeters in 791..795)
        fun present(matcher: SemanticsMatcher) =
            rule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun waitFor(matcher: SemanticsMatcher) = rule.waitUntil(20_000) { present(matcher) }
        fun snapshot(tag: String) {
            rule.waitForIdle()
            val picture = rule.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().asAndroidBitmap()
            File(folder, "$tag.png").outputStream().use {
                assertTrue(picture.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }
        try {
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme {
                        LegPanel(vm, book, from, to, initialMode = "打车") {}
                    }
                }
            }
            waitFor(hasText("查询驾车路网"))
            rule.onNodeWithText("步行").performScrollTo().performClick()
            waitFor(hasText("看路线"))
            // The disclosure stays in the fixed footer outside the scrollable
            // sheet. Verify a real touch at its displayed location.
            rule.onNodeWithText("看路线").assertIsDisplayed().performTouchInput { click() }
            waitFor(hasTestTag("route-card"))
            rule.onNodeWithTag("route-card", useUnmergedTree = true).performScrollTo()
            waitFor(hasTestTag("regional-atlas"))
            rule.onNodeWithText("路程尚未确定",substring = true).assertDoesNotExist()
            snapshot("route-card")
            rule.onNodeWithTag("route-card", useUnmergedTree = true).performTouchInput { click() }
            waitFor(hasTestTag("route-full"))
            waitFor(hasTestTag("regional-atlas") and hasAnyAncestor(hasTestTag("route-full")))
            snapshot("route-full")
            rule.onNodeWithContentDescription("关闭路线").performClick()
            rule.onNodeWithTag("route-full", useUnmergedTree = true).assertDoesNotExist()
            assertEquals("步行",to.arrival())
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
        }
    }

    @Test fun streetAndRegionalMapsHaveVisibleDetailOutsideTheOriginalCityPacks() = measured("regional") {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val folder = File(ctx.cacheDir, "map61").apply { mkdirs() }
        data class Sample(val label: String, val point: GeoPoint, val zoom: Float, val dark: Boolean = false)
        val samples = listOf(Sample("chengdu", GeoPoint(30.658, 104.066), 13.75f),
            Sample("beijing", GeoPoint(39.903, 116.402), 14f),
            Sample("lhasa", GeoPoint(29.653, 91.122), 13.3f),
            Sample("xian-dark", GeoPoint(34.262, 108.941), 13.4f, true),
            Sample("sichuan", GeoPoint(30.14, 104.90), 8.5f))
        val sample = androidx.compose.runtime.mutableStateOf(samples.first())
        rule.runOnUiThread {
            rule.activity.setContent {
                val chosen = sample.value
                androidx.compose.runtime.key(chosen.label) {
                    val (x, y) = chosen.point.project()
                    val camera = MapCamera(x, y, chosen.zoom)
                    val root = if (chosen.dark) 0xff1b2937 else 0xfff6f6f6
                    androidx.compose.foundation.layout.BoxWithConstraints(
                        Modifier.fillMaxWidth().height(390.dp).background(androidx.compose.ui.graphics.Color(root))
                    ) {
                        regionalLayer(MapViewport(camera, maxWidth.value, maxHeight.value, maxHeight.value),
                            chosen.dark, emptyList(), emptySet())
                    }
                }
            }
        }
        try {
            for (chosen in samples) {
                rule.runOnIdle { sample.value = chosen }
                rule.waitUntil(20_000) {
                    rule.onAllNodesWithTag("regional-atlas").fetchSemanticsNodes().isNotEmpty()
                }
                rule.waitForIdle()
                val source = rule.onNodeWithTag("regional-atlas").captureToImage().asAndroidBitmap()
                val map = if (source.config == Bitmap.Config.ARGB_8888) source
                    else requireNotNull(source.copy(Bitmap.Config.ARGB_8888, false))
                val palette = mutableSetOf<Int>()
                val row = IntArray(map.width)
                for (y in 0 until map.height step 8) {
                    map.getPixels(row, 0, row.size, 0, y, map.width, 1)
                    for (x in row.indices step 8) palette.add(row[x])
                }
                File(folder, "offline-${chosen.label}.png").outputStream().use {
                    assertTrue(map.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                assertTrue("Offline map is blank near ${chosen.label}", palette.size >= 12)
            }
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
        }
    }

    @Test fun changingThePickupUsesALocalPublicGateAndPreservesTheOriginalSite() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val origin = GeoPoint(32.0731, 118.798)
        val arrival = GeoPoint(32.04527778, 118.79222222)
        val locations = LegOrigins(origin, arrival, true, true)
        val pickup = androidx.compose.runtime.mutableStateOf<RoadAccess?>(null)
        runBlocking {
            CityAtlas.index(ctx)
            CityAtlas.load(ctx, "南京")
        }
        try {
            rule.runOnUiThread {
                rule.activity.setContent {
                    TripExecutorTheme {
                        androidx.compose.foundation.layout.Column {
                            RoadAccessControls(locations, "南京", "南京", pickup.value, null, true) { leaving, choice ->
                                check(leaving)
                                pickup.value = choice
                            }
                        }
                    }
                }
            }
            rule.onNodeWithText("更换起点").assertIsDisplayed().performClick()
            rule.onNode(hasSetTextAction()).performTextReplacement("玄武门")
            val cityGate = hasText("城门 · 距原地点", substring = true)
            rule.waitUntil(20_000) { rule.onAllNodes(cityGate).fetchSemanticsNodes().isNotEmpty() }
            rule.onAllNodes(cityGate)[0].performClick()
            rule.waitForIdle()
            val chosen = requireNotNull(pickup.value)
            assertEquals("城门", chosen.label)
            assertTrue("玄武门" in chosen.name)
            assertTrue(chosen.distanceMetres in 1_300..1_700)
            assertEquals(origin, locations.start)
            assertEquals(arrival, locations.end)
            rule.onNodeWithText("起点 · "+chosen.name).performClick()
            rule.onNodeWithText("恢复行程地点").performClick()
            rule.waitForIdle()
            assertNull(pickup.value)
            rule.onNodeWithText("更换起点").assertIsDisplayed()
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
        }
    }

    @Test fun expandClusterSelectPanAndFitTheWholeDay() = measured("city") {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug"))
        val prefs = ctx.getSharedPreferences("layers04", 0)
        val before = listOf("tiles", "research", "routes61").associateWith { key ->
            if (prefs.contains(key)) prefs.getBoolean(key, false) else null
        }
        val trip = TripEntity("ui-map", "手势用例", TripStatus.DRAFT, createdAt = "", updatedAt = "")
        val day = DayEntity("map-day", trip.id, 1, primaryCity = "太原", sortOrder = 1)
        // An isolated mock schedule using four publicly mapped OSM points.
        val points = listOf("太原植物园" to GeoPoint(37.746997, 112.459049),
            "水景园" to GeoPoint(37.742996, 112.465051),
            "桃花园" to GeoPoint(37.742772, 112.465512),
            "竹园" to GeoPoint(37.749365, 112.460758))
        val stops = points.mapIndexed { i, (name, p) ->
            ItemEntity("m$i", trip.id, day.id, PoolState.SCHEDULED, ItemType.SIGHTSEEING,
                name, city = "太原", sortOrder = i, createdAt = "", updatedAt = "",
                latitude = p.latitude, longitude = p.longitude, datum = "WGS84")
        }
        val folder = File(ctx.cacheDir, "map61").apply { mkdirs() }
        fun shot(name: String) {
            rule.waitForIdle()
            // Allow the label raster and native press animation to finish on real time.
            val until = android.os.SystemClock.elapsedRealtime() + 475L
            rule.waitUntil(2_000) { android.os.SystemClock.elapsedRealtime() >= until }
            rule.waitForIdle()
            val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
            File(folder, "$name.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        val book = Book(trip, listOf(day), stops)
        val clicked = mutableListOf<String>()
        try {
            prefs.edit().putBoolean("tiles", false).putBoolean("research", false)
                .putBoolean("routes61", false).commit()
            runBlocking {
                CityAtlas.index(ctx)
                CityAtlas.load(ctx, "太原")
            }
            rule.runOnUiThread {
                val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
                rule.activity.setContent {
                    TripExecutorTheme {
                        Box(Modifier.fillMaxWidth().height(340.dp)) {
                            World(vm, book, stops, 340, day.id) { clicked += it.id }
                        }
                    }
                }
            }
            rule.waitUntil(12_000) { rule.onAllNodesWithText("2-3").fetchSemanticsNodes().isNotEmpty() }
            rule.waitUntil(12_000) { rule.onAllNodesWithText("路网", substring = true).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("全图").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            rule.onNodeWithContentDescription("回中").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            rule.onNodeWithText("周边").assertHeightIsAtLeast(48.dp)
            shot("cluster")
            rule.onNodeWithText("2-3").performClick()
            rule.waitForIdle()
            assertTrue(clicked.isEmpty())
            shot("expanded")
            rule.onNodeWithText("2").assertIsDisplayed().performClick()
            rule.waitForIdle()
            assertEquals(listOf("m1"), clicked)
            rule.onNodeWithText("3").performTouchInput { swipeLeft() }
            rule.waitForIdle()
            assertEquals(listOf("m1"), clicked)
            rule.onNodeWithContentDescription("全图").performClick()
            rule.onNodeWithText("2-3").assertIsDisplayed()
            shot("recentered")

            // Inject two real pointer streams. Check the distance between
            // map pins and their midpoint, not just the callback count.
            fun centre(n: String) = rule.onNodeWithText(n).fetchSemanticsNode().boundsInRoot.center
            fun midpoint() = (centre("1") + centre("4")) * .5f
            fun span() = (centre("1") - centre("4")).getDistance()
            val initial = span()
            val anchor = midpoint()
            val radius = Offset(minOf(anchor.x * .35f, initial * .78f), 0f)
            rule.onRoot().performTouchInput {
                pinch(start0 = anchor - radius, start1 = anchor + radius,
                    end0 = anchor - radius * 1.8f, end1 = anchor + radius * 1.8f,
                    durationMillis = 320L)
            }
            rule.waitForIdle()
            assertTrue("pinch did not enlarge the map", span() > initial * 1.35f)
            assertTrue("pinch moved its anchor", (midpoint() - anchor).getDistance() < initial * .10f)
            rule.onNodeWithContentDescription("全图").performClick()
            rule.waitForIdle()
            assertEquals(initial, span(), 2f)

            // Tap open terrain beside the pair, clear of both hit targets.
            // A double tap centres the touched point and adds 1.5 zoom levels.
            rule.onRoot().performTouchInput { doubleClick(anchor + Offset(initial * .36f, 0f)) }
            rule.waitForIdle()
            assertEquals(initial * 2.82843f, span(), 5f)
            assertTrue(midpoint().x < anchor.x - initial * .15f)
            assertEquals(listOf("m1"), clicked)
            rule.onNodeWithContentDescription("全图").performClick()
            rule.waitForIdle()
            assertEquals(initial, span(), 2f)
            rule.onNodeWithText("2-3").assertIsDisplayed()
        } finally {
            rule.runOnUiThread { rule.activity.setContent {} }
            val restore = prefs.edit()
            before.forEach { (k, v) -> if (v == null) restore.remove(k) else restore.putBoolean(k, v) }
            restore.commit()
        }
    }
}
