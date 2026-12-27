package com.example.tripexecutor

import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.MainViewModel
import com.example.tripexecutor.ui.Schedule
import com.example.tripexecutor.ui.TripExecutorTheme
import com.example.tripexecutor.ui.gallery
import com.example.tripexecutor.ui.Album
import com.example.tripexecutor.ui.Scene
import com.example.tripexecutor.ui.loadGallery
import com.example.tripexecutor.ui.readablePhotos
import com.example.tripexecutor.provider.PublicData
import com.example.tripexecutor.provider.uri
import com.example.tripexecutor.provider.lookupKey
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*

/** Opt-in-only, synthetic fixtures on a disposable emulator. No user gallery,
 * account, real trip, API key or signed build is used. */
class JourneySurface70Test {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val args get() = InstrumentationRegistry.getArguments()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext

    private var seeded: Pair<MainViewModel, Book>? = null
    private var keep = false

    @After fun releaseSyntheticTrip() {
        val (vm, b) = seeded ?: return
        if (keep) return
        // This test owns only the newly imported itinerary.
        rule.runOnUiThread { vm.go("旅行", true) }
        runBlocking { vm.repo.deleteTrip(b.trip) }
    }

    private fun fixture(
        media: Boolean = false, sample: StructuredItinerary? = null,
    ): Pair<MainViewModel, Book> {
        Assume.assumeTrue(args.getString("journey70") == "yes")
        check(ctx.packageName.endsWith(".debug") && Build.MODEL.contains("sdk", true))
        val vm = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        val museum = ParsedDay(1, city = "南京", items = listOf(
            ParsedItem("南京博物院", startTime = "09:00", durationMinutes = 120, subtype = "museum",
                notes = "先看历史馆，沿中轴从北侧返回。"),
            ParsedItem("南京站 → 青岛站", ItemType.TRANSIT, "12:30", durationMinutes = 285,
                subtype = "rail", boarding = "南京站", dropoff = "青岛站", service = "演练车次",
                approach = 40, gate = 20, notes = "示例票面，未购票"),
            ParsedItem("青岛邮电博物馆", startTime = "18:00", durationMinutes = 45, city = "青岛",
                subtype = "museum", notes = "先观察建筑外墙上的邮政标记。")
        ))
        val food = ParsedDay(2, city = "南京", items = listOf(
            ParsedItem("河边面馆 · 东街店", ItemType.FOOD, "17:10", durationMinutes = 40,
                subtype = "restaurant", priceNote = "人均约 30 元", notes = "试试小碗阳春面。排队超过 15 分钟就换店。"),
            ParsedItem("桂花糖芋苗", ItemType.FOOD, "18:00", durationMinutes = 10,
                subtype = "snack", priceNote = "约 8 元", approach = 6),
            ParsedItem("河畔夜市", ItemType.SHOPPING, "18:20", durationMinutes = 55,
                subtype = "market", notes = "西门 → 豆花摊 → 石桥\n沿河散步，避开主街的人流。", approach = 6),
            ParsedItem("河边客栈", ItemType.HOTEL, "19:30", durationMinutes = 15,
                subtype = "check_in", notes = "前台办入住，拿房卡和早餐券。"),
            ParsedItem("缓冲", ItemType.BUFFER, "19:45", durationMinutes = 35)
        ))
        val trail = ParsedDay(3, city = "青岛", items = listOf(
            ParsedItem("小鱼山公园", startTime = "06:10", durationMinutes = 65, subtype = "trail",
                notes = "入口 → 观景台 → 原路返回\n带水。风大就不登顶，改走山下的平路。",
                entranceNote = "演练 · 先看入口公告再上山。", lastEntry = "17:00"),
            ParsedItem("日出拍照机位", ItemType.ACTIVITY, "07:30", durationMinutes = 15,
                notes = "朝海边取景，遇大风改到建筑背风侧。"),
            ParsedItem("老城漫步", startTime = "08:00", durationMinutes = 90, subtype = "stroll",
                notes = "街口 → 书店 → 老邮局\n走到转角看门牌与窗格。"),
            ParsedItem("机场线", ItemType.TRANSPORT, "20:00", durationMinutes = 45, subtype = "metro",
                boarding = "青岛站", dropoff = "机场", service = "示例线路"),
            ParsedItem("示例航班", ItemType.TRANSIT, "23:50", durationMinutes = 125,
                subtype = "flight", boarding = "青岛机场", dropoff = "上海机场", gate = 90, approach = 20)
        ))
        val village = ParsedDay(4, items = listOf(
            ParsedItem("河边老集市", startTime = "08:30", durationMinutes = 30,
                notes = "逢集日沿主街慢走，若休市就去河边。"),
            ParsedItem("很长的博物馆分馆名称与 Visitor Center of the Riverside Historic District",
                startTime = "09:30", durationMinutes = 60, subtype = "museum",
                notes = "先看主馆的开放安排，预留安检时间。".repeat(10),
                bookingNote = "演练 · 请核对预约馆区。"),
            ParsedItem("寄存行李", ItemType.HOTEL, "11:00", durationMinutes = 10, subtype = "luggage_drop"),
            ParsedItem("取行李", ItemType.HOTEL, "15:50", durationMinutes = 10, subtype = "luggage_pickup")
        ))
        val gallery = ParsedDay(5, items = listOf("无图", "单张", "双图", "混排", "全竖图", "多图", "坏图", "重复图", "低清图").map {
            ParsedItem(it, notes = "演练相册。", durationMinutes = 15)
        })
        val b = runBlocking {
            val id = vm.repo.importItinerary(sample ?: StructuredItinerary(tripName = "沿途五日手记",
                days = listOf(museum, food, trail, village, gallery)))
            val original = vm.store.read(id)
            if (media) {
                fun attachment(name: String, file: String?): String {
                    val dest = File(ctx.filesDir, "attachments/test-$id-$name.jpg")
                    dest.parentFile!!.mkdirs()
                    if (file != null) ctx.assets.open(file).use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    } else if (name == "low") {
                        val b = android.graphics.Bitmap.createBitmap(72, 60, android.graphics.Bitmap.Config.ARGB_8888)
                        b.eraseColor(android.graphics.Color.rgb(61, 143, 147))
                        dest.outputStream().use { check(b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it)) }
                        b.recycle()
                    } else dest.writeText("Invalid image")
                    return FileProvider.getUriForFile(ctx, ctx.packageName + ".files", dest).toString()
                }
                val hero = attachment("gate", "landmarks/Q1815891.jpg")
                val p1 = attachment("p1", "landmarks/Q4807033.jpg")
                val p2 = attachment("p2", "landmarks/Q8013177.jpg")
                val p3 = attachment("p3", "ways/42.jpg")
                val wide = attachment("wide", "landmarks/Q1065016.jpg")
                val duplicate = attachment("same", "landmarks/Q1815891.jpg")
                val bad = attachment("bad", null)
                val low = attachment("low", null)
                val matrix = listOf(emptyList(), listOf(hero), listOf(hero, p1), listOf(hero, p1, wide),
                    listOf(p1, p2, p3), listOf(hero, wide, p1, p2, p3), listOf(bad), listOf(hero, duplicate), listOf(low))
                original.on(original.days.last().id).forEachIndexed { i, item ->
                    vm.repo.saveItem(item.copy(notePhotos = matrix[i].asPhotos()))
                }
                val camera = original.on(original.days[2].id)[1]
                vm.repo.saveItem(camera.copy(photoUri = p1))
            }
            vm.store.read(id)
        }
        seeded = vm to b
        rule.runOnIdle {
            vm.choose(b.trip.id)
            vm.select(b.days.first().id)
            vm.go("日程", true)
        }
        rule.waitUntil(20000) {
            val visible = vm.book.value
            visible != null && visible.trip.id == b.trip.id &&
                (!media || visible.items.map { it.id to it.notePhotos }.toMap() ==
                    b.items.map { it.id to it.notePhotos }.toMap())
        }
        rule.onNodeWithTag("journey-stream").assertIsDisplayed()
        return vm to b
    }

    private fun shot(name: String) {
        if (args.getString("journeyScreens") != "yes") return
        rule.waitForIdle()
        // A semantics assertion can pass one frame before Android has
        // presented the corresponding surface to takeScreenshot().
        if (Build.VERSION.SDK_INT >= 29) {
            val ready = java.util.concurrent.CountDownLatch(1)
            rule.runOnUiThread {
                val decor = rule.activity.window.decorView
                if (decor.isHardwareAccelerated && decor.hasWindowFocus()) {
                    decor.viewTreeObserver.registerFrameCommitCallback { ready.countDown() }
                    decor.postInvalidateOnAnimation()
                } else {
                    // A modal window owns the visible surface.
                    val frames = android.view.Choreographer.getInstance()
                    frames.postFrameCallback { frames.postFrameCallback { ready.countDown() } }
                }
            }
            check(ready.await(3, java.util.concurrent.TimeUnit.SECONDS)) { "Frame not submitted for $name" }
        }
        val bmp = checkNotNull(inst.uiAutomation.takeScreenshot())
        try {
            val folder = File(ctx.cacheDir, "journey70").apply { mkdirs() }
            File(folder, "$name.png").outputStream().use {
                check(bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bmp.recycle() }
    }

    private fun back() {
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun threeStations() = StructuredItinerary(tripName = "旧行程跳站核对", days = listOf(
            ParsedDay(1, city = "南京", items = listOf(
                ParsedItem("南京博物院", startTime = "09:00", durationMinutes = 120, subtype = "museum"),
                ParsedItem("临时停靠", startTime = "11:10", durationMinutes = 10, approach = 9),
                ParsedItem("南京站 → 青岛站", ItemType.TRANSIT, "12:30", durationMinutes = 285,
                    subtype = "rail", boarding = "南京站", dropoff = "青岛站", approach = 52, gate = 20)
            ))
        ))

    @Test fun skipViaMoreRequiresAReviewAndUndoRecoversBothOriginalLegs() {
        val (vm, b) = fixture(sample = threeStations())
        val (_, stop, ticket) = b.on(b.days.single().id)
        rule.onNodeWithText("2.临时停靠").performScrollTo().performClick()
        rule.onNodeWithTag("station-more").performClick()
        rule.onNodeWithText("跳过本站").performScrollTo().performClick()
        rule.waitUntil(10_000) { vm.screen == "变更预览" }
        check(runBlocking { vm.store.read(b.trip.id) } == b)
        shot("skip-preview")
        rule.onNodeWithText("确认调整").assertIsEnabled().performClick()
        rule.waitUntil(12_000) {
            vm.screen == "日程" && vm.book.value?.stop(stop.id)?.status == ItemStatus.SKIPPED
        }
        rule.waitForIdle()
        if (rule.onNodeWithContentDescription("关闭详情").isDisplayed()) {
            rule.onNodeWithText("恢复此站").assertIsDisplayed()
            shot("skip-recover")
            back()
        }
        val forward = rule.onNodeWithTag("leg:" + ticket.id)
        forward.performScrollTo().assert(hasText("重新核对交通", substring = true))
        check(runBlocking { vm.store.read(b.trip.id) }.stop(ticket.id)?.approach == null)
        shot("skip-committed")
        rule.onNodeWithContentDescription("行程工具").performClick()
        rule.onNodeWithText("撤销上次修改").performScrollTo().performClick()
        rule.waitUntil(12_000) {
            vm.book.value?.stop(stop.id)?.status == ItemStatus.PLANNED &&
                vm.book.value?.stop(ticket.id)?.approach == 52
        }
        val restored = runBlocking { vm.store.read(b.trip.id) }
        check(restored.stop(stop.id)?.approach == stop.approach)
        check(restored.stop(ticket.id)?.approach == ticket.approach)
        // Undo keeps the day position. A leg belongs to the preceding
        // station and may be outside LazyColumn's composition window.
        val stream = rule.onNodeWithTag("journey-stream")
        stream.performScrollToNode(hasTestTag("leg:" + stop.id))
        rule.onNodeWithTag("leg:" + stop.id).performScrollTo().assertIsDisplayed()
        stream.performScrollToNode(hasTestTag("leg:" + ticket.id))
        forward.performScrollTo().assert(hasText("52分钟", substring = true))
        shot("skip-undone")
    }

    @Test fun skippingAStationRechecksOnlyTheNewPairAndRestoringRevealsTheStoredLeg() {
        val (vm, b) = fixture(sample = threeStations())
        val (origin, stop, ticket) = b.on(b.days.single().id)
        check(ticket.approach == 52)
        // Mimic an old Room snapshot that still has the arrival estimate.
        // The ordinary proposal flow may already clear it during a skip.
        fun status(value: ItemStatus) {
            runBlocking { vm.repo.saveItem(stop.copy(status = value)) }
            rule.waitUntil(8000) { vm.book.value?.stop(stop.id)?.status == value }
            rule.waitForIdle()
        }
        status(ItemStatus.SKIPPED)
        val first = rule.onNodeWithTag("leg:" + stop.id)
        val onward = rule.onNodeWithTag("leg:" + ticket.id)
        first.assertDoesNotExist()
        onward.performScrollTo().assertIsDisplayed().assert(hasText("重新核对交通", substring = true))
        rule.onNodeWithText("已跳过", substring = true).assertIsDisplayed()
        shot("skipped-day")
        onward.performClick()
        rule.waitUntil(10000) { rule.onNodeWithTag("leg-timing", useUnmergedTree = true).isDisplayed() }
        rule.onNodeWithText("中途有站已跳过", substring = true).assertIsDisplayed()
        // Both the day list under the modal and the modal itself present
        // the same safe upper bound. Verify the sheet independently.
        val withinSheet = hasAnyAncestor(hasTestTag("leg-timing"))
        rule.onNode(hasText("路上最多 1小时10分钟", substring = true) and withinSheet,
            useUnmergedTree = true).assertIsDisplayed()
        rule.onNode(hasText("52分钟", substring = true) and withinSheet,
            useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("偏好").assertDoesNotExist()
        shot("skipped-leg")
        rule.onNodeWithContentDescription("关闭交通信息").performClick()
        val stream = rule.onNodeWithTag("journey-stream")
        stream.performScrollToNode(hasTestTag("station:" + origin.id))
        val museum = rule.onNodeWithText("1.南京博物院").performScrollTo()
        rule.uncoverStation(museum)
        museum.assertIsDisplayed().performClick()
        rule.onNodeWithTag("guide-scroll").performScrollToNode(hasTestTag("guide-leg"))
        rule.onNodeWithTag("guide-leg").performScrollTo().assert(hasText("重新核对交通", substring = true))
        shot("skipped-guide")
        back()
        check(runBlocking { vm.store.read(b.trip.id) }.stop(ticket.id) == ticket)
        status(ItemStatus.PLANNED)
        stream.performScrollToNode(hasTestTag("leg:" + stop.id))
        first.performScrollTo().assertIsDisplayed()
        stream.performScrollToNode(hasTestTag("leg:" + ticket.id))
        onward.performScrollTo()
        rule.uncoverStation(onward)
        onward.assertIsDisplayed().performClick()
        rule.onNode(hasText("计划路程 52分钟", substring = true) and withinSheet,
            useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("偏好").assertIsDisplayed()
        shot("restored-leg")
        rule.onNodeWithContentDescription("关闭交通信息").performClick()
        check(runBlocking { vm.store.read(b.trip.id) }.stop(ticket.id) == ticket)
    }

    @Test fun ticketReflowsWhenThePaneResizesWithinOneWindow() {
        val flight = ParsedItem("模拟车次", ItemType.TRANSIT, "12:30", durationMinutes = 285,
            subtype = "rail", boarding = "南京站", dropoff = "青岛站", gate = 20)
        val (vm, book) = fixture(sample = StructuredItinerary(tripName = "分屏演练",
            days = listOf(ParsedDay(1, items = listOf(flight)))))
        val row = book.on(book.days.first().id).single()
        val within = hasAnyAncestor(hasTestTag("station:" + row.id))
        val paneWidth = mutableIntStateOf(304)
        val scale = ctx.resources.displayMetrics.widthPixels / 720f
        rule.runOnUiThread {
            rule.activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
                    TripExecutorTheme {
                        Box(Modifier.width(paneWidth.intValue.dp).height(760.dp)) {
                            Schedule(vm, book)
                        }
                    }
                }
            }
        }
        fun verify(size: Int) {
            rule.runOnIdle { paneWidth.intValue = size }
            rule.waitForIdle()
            val title = rule.onNode(hasText("南京站") and within).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val clock = rule.onNode(hasText("12:30") and within).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val end = rule.onNode(hasText("17:15") and within).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            // Both panes use the same vertical timetable, with times aligned on the right.
            val endName = rule.onNode(hasText("青岛站") and within).assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            check(title.right <= clock.left && endName.right <= end.left && end.top >= clock.bottom)
            check(kotlin.math.abs(end.right - clock.right) <= 1f)
            shot("pane-" + size)
        }
        verify(304)
        verify(470)
        verify(315)
        check(runBlocking { vm.store.read(book.trip.id) } == book)
    }

    @Test fun overnightAirportNamesWrapWithoutHidingTheArrivalDay() {
        val origin = "Harbour Exhibition Airport, International Terminal"
        val destination = "Riverside Airport, Arrivals Hall · Terminal Two"
        val flight = ParsedItem("模拟航段", ItemType.TRANSIT, "23:35", durationMinutes = 150,
            subtype = "flight", boarding = origin, dropoff = destination, gate = 75)
        val (vm, book) = fixture(sample = StructuredItinerary(tripName = "跨夜转机演练",
            days = listOf(ParsedDay(1, items = listOf(flight)))))
        val row = book.on(book.days.first().id).single()
        val within = hasAnyAncestor(hasTestTag("station:" + row.id))
        val defects = mutableListOf<String>()
        fun checkText(text: String) {
            val node = rule.onNode(hasText(text) and within, useUnmergedTree = true)
            node.performScrollTo().assertIsDisplayed()
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(results)) }
            val layout = results.single()
            if (layout.hasVisualOverflow || layout.layoutInput.text.text != text) {
                defects += "Expected $text, measured " + layout.layoutInput.text.text +
                    " in " + layout.size + ", paragraph " + layout.multiParagraph.width + "x" +
                    layout.multiParagraph.height + ", lines=" + layout.lineCount +
                    ", constraints=" + layout.layoutInput.constraints
            }
            if (text == origin || text == destination) {
                if (rule.activity.resources.configuration.screenWidthDp <= 360) check(layout.lineCount >= 2)
                check(layout.getLineEnd(layout.lineCount - 1) == text.length)
            }
        }
        checkText("23:35")
        checkText(origin)
        shot("bilingual-departure")
        checkText("次日 02:05")
        checkText(destination)
        shot("bilingual-arrival")
        val endpoint = rule.onNode(hasText(destination) and within).assertHasClickAction()
        rule.uncoverStation(endpoint)
        endpoint.performTouchInput { click(center) }
        rule.waitUntil(8_000) { vm.focus == row.id && rule.onNodeWithContentDescription("关闭详情").isDisplayed() }
        back()
        check(runBlocking { vm.store.read(book.trip.id) } == book)
        check(defects.isEmpty()) { defects.joinToString("\n") }
    }

    @Test fun ticketTargetsAndAccessibleDrawerStayIndependent() {
        val (vm, book) = fixture()
        val (museum, ticket) = book.on(book.days.first().id)
        val density = rule.activity.resources.displayMetrics.density
        val handle = rule.onNodeWithTag("sheet-handle")
        fun checkGrip(label: String, state: String) {
            handle.assertHasClickAction().assert(hasContentDescription(label))
            check(handle.fetchSemanticsNode().config[SemanticsProperties.StateDescription] == state)
        }
        fun chooseHeight(label: String) {
            val action = handle.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
            check(action.label == label)
            rule.runOnIdle { check(action.action()) }
            rule.waitForIdle()
        }
        checkGrip("行程抽屉", "已展开")
        val within = hasAnyAncestor(hasTestTag("station:" + ticket.id))
        for ((time, name) in listOf("12:30" to "南京站", "17:15" to "青岛站")) {
            val clock = rule.onNode(hasText(time) and within)
            val title = rule.onNode(hasText(name) and within)
            val clockRect = clock.assertHasClickAction().fetchSemanticsNode().boundsInRoot
            val nameRect = title.assertHasClickAction().fetchSemanticsNode().boundsInRoot
            for (rect in listOf(clockRect, nameRect)) {
                check(rect.height >= density * 47.5f && rect.width >= density * 47.5f) {
                    "Expected an independent 48dp target for $time and $name, got $rect"
                }
            }
            check(!clockRect.overlaps(nameRect))
        }
        shot("ticket-targets")
        // Send actual touch events to the story, which no longer owns a
        // competing click region. Both must still open the original station.
        for ((text, row) in listOf("示例票面，未购票" to ticket, "先看历史馆，沿中轴从北侧返回。" to museum)) {
            rule.onNodeWithText(text).assertIsDisplayed().performTouchInput { click(center) }
            rule.waitUntil(8_000) { vm.focus == row.id && rule.onNodeWithContentDescription("关闭详情").isDisplayed() }
            checkGrip("详情抽屉", "半展开")
            if (row == museum) {
                chooseHeight("收起并查看地图")
                checkGrip("详情抽屉", "已收起")
                chooseHeight("完全展开")
                checkGrip("详情抽屉", "已展开")
                val step = hasContentDescription("跨时期比较", substring = true)
                rule.onNodeWithTag("guide-scroll").performScrollToNode(step)
                rule.onNode(step).assertHasClickAction().assertIsDisplayed()
                shot("step-voice")
            }
            back()
            checkGrip("行程抽屉", "已展开")
        }
        chooseHeight("展开一半")
        checkGrip("行程抽屉", "半展开")
        handle.performClick()
        checkGrip("行程抽屉", "已展开")
        check(runBlocking { vm.store.read(book.trip.id) } == book)
    }

    @Test fun delayedConnectionIsAReadOnlyPreview() {
        val (vm, b) = fixture()
        val train = b.on(b.days.first().id)[1]
        val leg = rule.onNodeWithTag("leg:" + train.id)
        leg.performScrollTo().performClick()
        val within = hasAnyAncestor(hasTestTag("leg-timing"))
        rule.waitUntil(10000) { rule.onNodeWithTag("leg-timing", useUnmergedTree = true).isDisplayed() }
        for (text in listOf("11:40", "12:10", "30分钟")) {
            rule.onNode(hasText(text) and within, useUnmergedTree = true).assertIsDisplayed()
        }
        shot("timing")
        rule.onNodeWithTag("delay-40").performClick()
        for (text in listOf("12:20", "12:10", "10分钟", "缺口")) {
            rule.onNode(hasText(text) and within, useUnmergedTree = true).assertIsDisplayed()
        }
        rule.onNode(hasText("问 AI") and within, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("delay-alternatives").assertHasClickAction()
        rule.onNodeWithText("路上最多 30分钟", substring = true).assertIsDisplayed()
        shot("timing-delay")
        rule.onNodeWithTag("leg-mode-公交").performScrollTo().performClick()
        rule.onNodeWithText("路上最多 30分钟", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("按时").performClick()
        rule.onNodeWithText("路上最多 1小时10分钟", substring = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭交通信息").performScrollTo().performClick()
        leg.assertIsDisplayed()
        check(runBlocking { vm.store.read(b.trip.id) } == b)
    }

    @Test fun readingRouteAndNeighborReturnToOriginalStation() {
        val (vm, b) = fixture()
        val (museum, train) = b.on(b.days.first().id)
        rule.onNodeWithText("1.南京博物院").performClick()
        rule.waitUntil(10000) { rule.onNodeWithTag("guide-photos").isDisplayed() }
        shot("museum")
        rule.onNodeWithTag("sheet-handle").performTouchInput { swipe(center, center.copy(y = -340f), 480) }
        val route = rule.onNodeWithTag("visit-length-45")
        route.performScrollTo().performClick()
        rule.onNodeWithText("短线略过", substring = true).assertIsDisplayed()
        shot("short-plan")
        rule.onNodeWithTag("visit-length-90").performClick()
        rule.onNodeWithText("短线略过", substring = true).assertDoesNotExist()
        shot("long-plan")
        val reader = rule.onNodeWithTag("guide-scroll")
        reader.performScrollToNode(hasTestTag("guide-next"))
        val next = rule.onNodeWithTag("guide-next")
        next.performScrollTo()
        shot("museum-bottom")
        next.performClick()
        rule.waitUntil(8000) { vm.focus == train.id }
        back()
        rule.waitUntil(8000) { vm.focus == museum.id }
        next.assertIsDisplayed()
        back()
        rule.onNodeWithTag("station:" + museum.id).assertIsDisplayed()
        check(runBlocking { vm.store.read(b.trip.id) } == b)
    }

    @Test fun imagesUseReadableDistinctSourcesAndOpenTheCorrectPage() {
        val (vm, b) = fixture(media = true)
        val rows = b.on(b.days.last().id)
        val counts = listOf(0, 1, 2, 3, 3, 5, 0, 1, 1)
        for ((i, s) in rows.withIndex()) {
            if (i == 0) {
                val stream = rule.onNodeWithTag("journey-stream")
                stream.performScrollToKey("item/" + s.id)
                rule.uncoverStation(rule.onNodeWithTag("station:" + s.id))
                rule.onNodeWithContentDescription(s.title).performClick()
            } else {
                // Enter through the same linked station as a traveller. Direct
                // vm.select would bypass the sheet and its saved reading state.
                rule.onNodeWithTag("guide-scroll").performScrollToNode(hasTestTag("guide-next"))
                rule.onNodeWithTag("guide-next").performScrollTo().performClick()
            }
            rule.waitUntil(8000) { vm.focus == s.id && rule.onNodeWithTag("guide-scroll").isDisplayed() }
            if (counts[i] > 0) {
                try {
                    rule.waitUntil(10000) { rule.onNodeWithTag("guide-photo-0").isDisplayed() }
                } catch (failure: Throwable) {
                    runCatching { shot("gallery-$i-timeout") }
                    throw failure
                }
                val target = if (counts[i] in 2..3) 1 else 0
                rule.onNodeWithTag("guide-photo-$target").performScrollTo().performClick()
                rule.onNodeWithText("" + (target + 1) + "/" + counts[i]).assertIsDisplayed()
                if (counts[i] == 5) {
                    val page = rule.onNodeWithTag("viewer-photo-0")
                    page.performTouchInput {
                        val span = Offset(width * .1f, 0f)
                        pinch(start0 = center - span, start1 = center + span, end0 = center - span * 1.9f,
                            end1 = center + span * 1.9f, durationMillis = 360L)
                    }
                    check("已放大" in page.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
                    page.performTouchInput { swipeLeft() }
                    rule.onNodeWithText("1/5").assertIsDisplayed()
                    shot("viewer-zoom")
                    page.performTouchInput { doubleClick(center) }
                    check("已放大" !in page.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
                    page.performTouchInput { swipeLeft() }
                    rule.onNodeWithText("2/5").assertIsDisplayed()
                }
                rule.onNodeWithContentDescription("关闭图片").performClick()
                val returned = if (counts[i] == 5) 1 else target
                rule.waitUntil(6000) { rule.onNodeWithTag("guide-photo-$returned").isDisplayed() }
                if (counts[i] > 3) rule.onNodeWithText("共 " + counts[i] + " 张").assertIsDisplayed()
            } else {
                rule.waitForIdle()
                rule.onNodeWithTag("guide-photos").assertDoesNotExist()
            }
            shot("gallery-$i")
        }
        check(runBlocking { vm.store.read(b.trip.id) } == b)
    }

    @Test fun returningToAFivePhotoNoteRevealsTheLastViewedPhotoWithoutMovingTheDay() {
        val (vm, b) = fixture(media = true)
        val item = b.on(b.days.last().id)[5]
        val stream = rule.onNodeWithTag("journey-stream")
        val station = rule.onNodeWithTag("station:" + item.id)
        val within = hasAnyAncestor(hasTestTag("station:" + item.id))
        fun picture(n: Int) = rule.onNode(hasTestTag("note-photo-" + n) and within, useUnmergedTree = true)
        stream.performScrollToKey("item/" + item.id)
        rule.waitUntil(10_000) { picture(0).isDisplayed() }
        picture(0).performScrollTo()
        val top = station.fetchSemanticsNode().boundsInRoot.top
        picture(0).performClick()
        for (n in 0..3) {
            rule.onNodeWithTag("viewer-photo-" + n).performTouchInput { swipeLeft() }
            rule.onNodeWithText((n + 2).toString() + "/5").assertIsDisplayed()
        }
        shot("note-viewer-last")
        inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        rule.waitUntil(6_000) { picture(4).isDisplayed() }
        val bounds = picture(4).fetchSemanticsNode().boundsInRoot
        val strip = rule.onNode(hasTestTag("note-photos") and within, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        check(bounds.left >= strip.left && bounds.right <= strip.right)
        check(kotlin.math.abs(station.fetchSemanticsNode().boundsInRoot.top - top) < 3f)
        shot("note-return-last")
        picture(4).performClick()
        rule.onNodeWithText("5/5").assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭图片").performClick()
        check(runBlocking { vm.store.read(b.trip.id) } == b)
    }

    /** Read only this public landmark's cached photos on a seeded debug
     * emulator. Exports counts only, never URIs, coordinates or trip data. */
    @Test fun publicTemplePhotoStages() {
        Assume.assumeTrue(args.getString("journeyMedia70") == "yes")
        check(ctx.packageName.endsWith(".debug") && Build.MODEL.contains("sdk", true))
        val stop = ItemEntity("s", "t", "d", PoolState.SCHEDULED, ItemType.SIGHTSEEING,
            "泉州开元寺", city = "泉州", latitude = 24.917327, longitude = 118.581074,
            datum = "WGS84", sourceType = "ALONG", sortOrder = 1, createdAt = "", updatedAt = "")
        val trip = TripEntity("t", "演练", TripStatus.DRAFT, createdAt = "", updatedAt = "")
        val key = stop.lookupKey("泉州")
        val stages = runBlocking {
            val records = PublicData.media(ctx, "泉州|泉州开元寺")
            val files = records.count { Album.load(ctx, Scene.GATE, false, it.uri(ctx)) != null }
            val candidates = stop.loadGallery(ctx, trip, "泉州").filter { it.specific }
            val thumbs = readablePhotos(ctx, candidates)
            val full = thumbs.count { Album.load(ctx, Scene.GATE, true, it.uri) != null }
            listOf(key == "泉州|泉州开元寺", records.size, files, candidates.size, thumbs.size, full)
        }
        val target = File(ctx.cacheDir, "journey70").apply { mkdirs() }
        File(target, "photo.txt").writeText("key records files gallery previews large\n" + stages.joinToString(" "))
        check(stages.first() == true && stages.drop(1).all { (it as Int) > 0 }) { stages.toString() }
    }

    @Test fun detailsFrameOneAttractionWhileTheDayIncludesAnotherCity() {
        // Synthetic meetup; the temple and railway coordinates are OSM
        // w229531797 and n928056895. The temple is a region, never its gate.
        val temple = "泉州开元寺"
        val warning = "未留间隔 · 请核对步行时间"
        val (vm, b) = fixture(sample = StructuredItinerary(tripName = "泉厦跨城演练", days = listOf(
            ParsedDay(1, city = "泉州", items = listOf(
                ParsedItem("街边集合演练", startTime = "10:00", durationMinutes = 25,
                    atlasPoint = AtlasPoint(24.918, 118.588, "WGS84", "街边集合演练", "泉州", null)),
                ParsedItem(temple, startTime = "10:25", durationMinutes = 100,
                    atlasPoint = AtlasPoint(24.917327, 118.581074, "WGS84", temple, "泉州", null, "SUBJECT")),
                ParsedItem("厦门站", city = "厦门", startTime = "15:00", durationMinutes = 25,
                    atlasPoint = AtlasPoint(24.470335, 118.111099, "WGS84", "厦门站", "厦门", null)),
            ))
        )))
        val stop = b.on(b.days.first().id)[1]
        rule.onNodeWithText(warning).assertIsDisplayed()
        shot("same-time")
        val leg = rule.onNodeWithTag("leg:" + stop.id)
        leg.performClick()
        rule.waitUntil(10_000) { rule.onNodeWithTag("leg-timing", useUnmergedTree = true).isDisplayed() }
        rule.onNode(hasText(warning, substring = true) and hasAnyAncestor(hasTestTag("leg-timing")),
            useUnmergedTree = true).assertIsDisplayed()
        shot("same-time-leg")
        rule.onNodeWithContentDescription("关闭交通信息").performScrollTo().performClick()
        rule.onNodeWithContentDescription(temple).performClick()
        val pin = rule.onNodeWithContentDescription("第2站，" + temple, substring = true)
        rule.waitUntil(15_000) { pin.isDisplayed() }
        pin.assertIsSelected()
        rule.onNodeWithContentDescription("第3站，厦门站", substring = true).assertIsNotDisplayed()
        shot("temple-local")
        back()
        leg.assertIsDisplayed()
        check(runBlocking { vm.store.read(b.trip.id) } == b)
    }

    @Test fun bundledPhotosReachPinnedTripAndShowTheirLicense() {
        val (vm, b) = fixture(sample = StructuredItinerary(tripName = "京津实景演练", days = listOf(
            ParsedDay(1, city = "北京", items = listOf(
                ParsedItem("故宫博物院", startTime = "09:00", durationMinutes = 120, subtype = "museum",
                    notes = "先确认预约，沿中轴线向北走。"),
                ParsedItem("景山公园", startTime = "14:00", durationMinutes = 60, subtype = "stroll",
                    notes = "从南门入园，留出返程时间。"),
            )),
            ParsedDay(2, city = "天津", items = listOf(ParsedItem("海河", durationMinutes = 65)))
        )))
        val previous = rule.runOnIdle { vm.pinnedTrip }
        try {
            rule.runOnIdle { vm.pinTrip(b.trip.id); vm.go("旅行", true) }
            rule.waitUntil(10_000) {
                rule.onNodeWithContentDescription("管理旅行，" + b.trip.name).isDisplayed()
            }
            val cover = rule.onNodeWithContentDescription("封面原图与来源")
            rule.waitUntil(10_000) { cover.isDisplayed() }
            shot("official-home")
            cover.performClick()
            val caption = rule.onNodeWithText("太和殿 · © N509FZ", substring = true)
            rule.waitUntil(10_000) { caption.isDisplayed() }
            caption.performClick()
            rule.onNodeWithText("原图来源").assertHasClickAction().assertIsDisplayed()
            rule.onNodeWithText("许可说明").assertHasClickAction().assertIsDisplayed()
            shot("official-credit")
            rule.onNodeWithContentDescription("关闭图片").performClick()
            cover.assertIsDisplayed()
            check(runBlocking { vm.store.read(b.trip.id) } == b)
        } finally {
            rule.runOnIdle { vm.pinTrip(previous) }
        }
    }

    @Test fun routeAdviceAndEntranceSearchHaveDistinctTargets() {
        val (vm, b) = fixture(sample = StructuredItinerary(tripName = "城门步行演练", days = listOf(
            ParsedDay(1, city = "北京", items = listOf(
                ParsedItem("故宫博物院", startTime = "09:00", durationMinutes = 120, subtype = "museum"),
                ParsedItem("景山公园", startTime = "11:20", durationMinutes = 45),
            ))
        )))
        val (palace, hill) = b.on(b.days.first().id)
        for (stop in listOf(palace, hill)) {
            rule.waitUntil(8_000) {
                rule.onNodeWithTag("station-image:" + stop.id, useUnmergedTree = true).isDisplayed()
            }
        }
        shot("official-daily")
        val leg = rule.onNodeWithTag("leg:" + hill.id)
        leg.performScrollTo().performClick()
        rule.onNodeWithText("看明细").assertIsDisplayed().performClick()
        rule.waitUntil(10_000) { rule.onNodeWithTag("passage-gate").isDisplayed() }
        rule.onNodeWithTag("passage-gate").assertHasClickAction()
        rule.onNode(hasText("神武门 → 景山南门") and hasAnyAncestor(hasTestTag("leg-passage"))).assertIsDisplayed()
        shot("official-leg")
        for (mode in listOf("步行", "骑行", "驾车", "打车", "公交")) {
            rule.onNodeWithTag("leg-mode-" + mode).performScrollTo().assertHasClickAction()
        }
        rule.onNodeWithTag("passage-gate").performScrollTo().performClick()
        rule.waitUntil(8000) { rule.onNodeWithText("查看步行路线").isDisplayed() }
        rule.runOnIdle {
            val request = checkNotNull(vm.routeChoice)
            check(request.start?.id == palace.id && request.end.id == hill.id)
            check(request.start?.title == "北京故宫博物院神武门")
            check(request.query == "北京景山公园南门" && !request.exact)
            check(request.end.latitude == null && request.end.longitude == null)
        }
        shot("official-next-gate")
        rule.onNodeWithText("取消").performClick()
        rule.onNodeWithContentDescription(palace.title).performClick()
        rule.waitUntil(10000) { rule.onNodeWithTag("guide-photo-0").isDisplayed() }
        rule.onNodeWithTag("sheet-handle").performTouchInput { swipe(center, center.copy(y = -340f), 480) }
        val short = rule.onNodeWithTag("visit-length-45")
        short.performScrollTo().performClick()
        short.assertIsSelected()
        shot("official-warning")
        rule.onNodeWithText("官网短线", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("预览替换本站步骤").assertDoesNotExist()
        rule.onNodeWithTag("visit-length-0").performScrollTo().performClick()
        val entrance = rule.onNodeWithTag("guide-entrance")
        entrance.performScrollTo().assertHasClickAction().assertIsDisplayed()
        val gateBefore = entrance.fetchSemanticsNode().boundsInRoot
        shot("official-lower")
        entrance.performClick()
        rule.waitUntil(8000) { rule.onNodeWithText("打开地图").isDisplayed() }
        rule.runOnIdle {
            val request = checkNotNull(vm.routeChoice)
            check(request.start == null && request.end.id == palace.id)
            check(request.query == "北京故宫博物院午门" && !request.exact)
            check(request.end.latitude == null && request.end.longitude == null)
        }
        shot("official-entrance")
        rule.onNodeWithText("取消").performClick()
        rule.waitUntil(8000) { vm.routeChoice == null }
        shot("official-return")
        entrance.assertIsDisplayed()
        val gateAfter = entrance.fetchSemanticsNode().boundsInRoot
        check(kotlin.math.abs(gateAfter.top - gateBefore.top) < 3f) {
            "Entrance moved from " + gateBefore + " to " + gateAfter
        }
        back()
        check(runBlocking { vm.store.read(b.trip.id) } == b)
    }

    @Test fun scrolledOverviewCannotMoveTheFirstDayToTomorrow() {
        val (vm, book) = fixture()
        val stream = rule.onNodeWithTag("journey-stream")
        val first = book.on(book.days.first().id).first()
        val station = rule.onNodeWithTag("station:" + first.id)
        val inRail = hasAnyAncestor(hasTestTag("trip-tabs"))
        val day = rule.onNode(hasText("DAY 1") and inRail)
        day.performClick()
        rule.waitUntil(10_000) { station.isDisplayed() }
        val initial = station.fetchSemanticsNode().boundsInRoot.top
        repeat(2) { round ->
            rule.onNode(hasText("总览") and inRail).performClick()
            stream.performScrollToIndex(0)
            rule.waitUntil(8_000) { rule.onNodeWithTag("overview-day-1").isDisplayed() }
            repeat(3) { stream.performTouchInput { swipeUp() } }
            rule.waitForIdle()
            rule.onNodeWithText("在路上").assertIsDisplayed()
            if (round == 0) shot("overview-bottom")
            day.performClick()
            rule.waitUntil(10_000) { vm.dayId == first.dayId && station.isDisplayed() }
            rule.waitForIdle()
            day.assertIsSelected()
            val after = station.fetchSemanticsNode().boundsInRoot.top
            check(kotlin.math.abs(initial - after) < 3f) { "Moved from " + initial + " to " + after }
            if (round == 0) shot("overview-first")
        }
        check(runBlocking { vm.store.read(book.trip.id) } == book)
    }

    @Test fun overviewReturnsToSelectedDayAndAnUntimedTrailKeepsItsOrder() {
        val (vm, b) = fixture()
        rule.onNode(hasText("总览") and hasAnyAncestor(hasTestTag("trip-tabs"))).performClick()
        rule.onNodeWithTag("overview-day-1").assertIsDisplayed()
        rule.onNodeWithTag("overview-day-2").assertDoesNotExist()
        rule.onNodeWithText("展开全部").performScrollTo().performClick()
        rule.onNodeWithTag("overview-day-2").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("overview-day-3").performScrollTo().performClick()
        val trail = b.on(b.days[2].id).first()
        rule.waitUntil(8000) { vm.dayId == trail.dayId }
        rule.onNodeWithContentDescription(trail.title).performClick()
        rule.waitUntil(8000) { rule.onNodeWithTag("guide-scroll").isDisplayed() }
        rule.onNodeWithTag("guide-trail").performScrollTo().assertIsDisplayed()
        val within = hasAnyAncestor(hasTestTag("guide-trail"))
        for (stop in listOf("入口", "观景台", "原路返回")) {
            rule.onNode(hasText(stop) and within, useUnmergedTree = true).assertIsDisplayed()
        }
        shot("trail-order")
        back()
        rule.onNodeWithTag("station:" + trail.id).assertIsDisplayed()
        check(runBlocking { vm.store.read(b.trip.id) } == b)
    }

    private fun longList() = StructuredItinerary(tripName = "长列表换位演练", days = listOf(
        ParsedDay(1, items = (1..22).map { ParsedItem("沿岸地点 " + it, durationMinutes = 20) })
    ))

    @Test fun holdingTheGripAtTheEdgeScrollsAndCancellationPreservesAllRows() {
        val (vm, b) = fixture(sample = longList())
        rule.onNodeWithText("编辑").performClick()
        val tag = "order:" + b.on(b.days.first().id).first().id
        val grip = rule.onNode(hasContentDescription("拖动换位") and hasAnyAncestor(hasTestTag(tag)))
        rule.waitUntil(8000) { grip.isDisplayed() }
        val first = grip.fetchSemanticsNode().boundsInRoot.center
        val stream = rule.onNodeWithTag("journey-stream").fetchSemanticsNode().boundsInRoot
        val initial = rule.onAllNodesWithContentDescription("拖动换位")
            .fetchSemanticsNodes().count { it.boundsInRoot.height > 0f }
        dragWithinTestWindow(rule.activity, first, first.copy(y = stream.bottom - 8f), 780, hold = 1800) { duration ->
            // Compose's test frame clock is independent from SystemClock. Let
            // the pinned row recompose and run its frame loop before lifting.
            rule.mainClock.advanceTimeBy(duration)
        }
        rule.waitUntil(12000) { vm.screen == "变更预览" }
        val moved = checkNotNull(vm.review).changes.size
        shot("long-drag")
        check(moved > initial) { "Move included $moved rows, originally visible $initial" }
        rule.onNodeWithText("放弃").performClick()
        rule.waitUntil(8000) { vm.screen == "日程" }
        check(runBlocking { vm.store.read(b.trip.id) } == b)
    }

    @Test fun buildingLevelPinDoesNotSupplyRestaurantImagesOrClaimAMatchedEntrance() =
        approximateEntrance("BUILDING", BUILDING_ARRIVAL_NOTE, "楼内分店", "到楼下再查楼层", "building")

    @Test fun streetCornerIsNotPresentedAsATrueShopFront() =
        approximateEntrance("STREET_POINT", STREET_CORNER_NOTE, "街角分店", "按招牌核对店名", "corner")

    private fun approximateEntrance(role: String, note: String, branch: String, extra: String, suffix: String) {
        val name = "练习餐厅 · " + branch
        val city = "北京"
        val (vm, b) = fixture(sample = StructuredItinerary(tripName = "附近抵达演练", days = listOf(
            ParsedDay(1, city = city, items = listOf(
                ParsedItem(name, ItemType.FOOD, "12:00", durationMinutes = 50, subtype = "restaurant",
                    entranceNote = note + "。" + extra,
                    atlasPoint = AtlasPoint(39.9, 116.4, "WGS84", name, city, null, role))
            ))
        )))
        val s = b.on(b.days.first().id).single()
        check(s.cloudApproximateAnchor() && s.cloudAnchorNote() == note)
        check(s.gallery(ctx, b.trip, city).isEmpty())
        val personal = "content://local.test/gallery/one"
        check(s.copy(photoUri = personal).gallery(ctx, b.trip, city).single().uri == personal)
        // An old copy with the name of a known landmark still has only an approximate pin.
        val conflict = s.copy(title = "故宫博物院", type = ItemType.SIGHTSEEING)
        check(conflict.gallery(ctx, b.trip, city).isEmpty())
        rule.onNodeWithTag("station-anchor").assertTextEquals(note).assertIsDisplayed()
        shot(suffix + "-card")
        rule.onNode(hasContentDescription(name) and hasAnyAncestor(hasTestTag("station:" + s.id))).performClick()
        rule.waitUntil(10000) { rule.onNodeWithTag("guide-anchor").isDisplayed() }
        rule.onNodeWithTag("guide-anchor").assertTextEquals(note)
        rule.onNodeWithTag("guide-photos").assertDoesNotExist()
        rule.onNodeWithText(extra).performScrollTo().assertIsDisplayed()
        shot(suffix + "-guide")
        back()
        check(runBlocking { vm.store.read(b.trip.id) } == b)
    }

    @Test fun prepareVisualFixture() {
        Assume.assumeTrue(args.getString("keepFixture") == "yes")
        keep = true
        if (args.getString("longFixture") == "yes") fixture(sample = longList()) else fixture(media = true)
    }
}
