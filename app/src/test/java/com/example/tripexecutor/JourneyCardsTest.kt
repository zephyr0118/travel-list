package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import org.junit.Assert.*
import org.junit.Test

class JourneyCardsTest {
    private val trip = TripEntity("t", "到海边", TripStatus.DRAFT, defaultTimezoneId = "Asia/Shanghai",
        createdAt = "", updatedAt = "")
    private val day = DayEntity("d", "t", 1, date = "2027-01-10", sortOrder = 1)
    private val visit = ItemEntity("m", "t", "d", PoolState.SCHEDULED, ItemType.SIGHTSEEING,
        "南京博物院", startLocalTime = "09:00", durationMinutes = 120, sortOrder = 1,
        createdAt = "", updatedAt = "")
    private val book = Book(trip, listOf(day), listOf(visit))

    @Test fun shortMapReservesOnlyTheNavigationAreaInsideItsOwnWindow() {
        // Synthetic 720 px fixture at 1 px/dp and double text on a phone
        // with a 96 px navigation bar. The top pane sits above that bar.
        assertEquals(96, navigationOverlap(1584, 1584, 96))
        assertEquals(96, navigationOverlap(1584, 1600, 96))
        assertEquals(48, navigationOverlap(1584, 1536, 96))
        assertEquals(0, navigationOverlap(1584, 1488, 96))
        assertEquals(0, navigationOverlap(1584, 310, 96))
        assertEquals(0, navigationOverlap(1584, 1584, 0))
        // At first composition a missing window size must be conservative.
        assertEquals(96, navigationOverlap(0, 0, 96))
        val height = 310f
        for (bottom in listOf(0, 48, 96)) {
            val gap = navigationOverlap(1584, 310, bottom)
            val layout = dayDockSpace(height, 720f, gap.toFloat(), 2f)
            assertTrue(layout.lower > 145f)
            assertTrue(height - layout.lower - gap - 24f >= 48f)
        }
    }

    @Test fun layoutComesFromCategoryAsWellAsData() {
        val examples = listOf(
            visit to StopPattern.GALLERY,
            visit.copy(title = "东门到花径", subtype = "trail") to StopPattern.TRAIL,
            visit.copy(title = "历史街区") to StopPattern.STROLL,
            visit.copy(title = "日出拍照机位") to StopPattern.CAMERA,
            visit.copy(title = "街角面馆", type = ItemType.FOOD) to StopPattern.TABLE,
            visit.copy(title = "街角面馆", type = ItemType.FOOD, subtype = "snack") to StopPattern.BITE,
            visit.copy(title = "河畔夜市", type = ItemType.FOOD) to StopPattern.MARKET,
            visit.copy(type = ItemType.HOTEL) to StopPattern.NIGHT,
            visit.copy(type = ItemType.HOTEL, subtype = "check_out") to StopPattern.BAG,
            visit.copy(type = ItemType.TRANSIT, subtype = "flight") to StopPattern.TICKET,
            visit.copy(type = ItemType.TRANSIT, subtype = "metro") to StopPattern.LOCAL_RIDE,
            visit.copy(type = ItemType.BUFFER) to StopPattern.PAUSE,
            visit.copy(type = ItemType.NOTE) to StopPattern.NOTE
        )
        for ((s, expected) in examples) assertEquals(s.title, expected, s.pattern())
    }

    @Test fun unresolvedPlaceOffersAnEditButNamesWithUsableLocationsStillNavigate() {
        assertEquals("补充地点", visit.missingStopAction(null))
        assertNull(visit.missingStopAction("南京"))
        assertNull(visit.copy(address = "南京市中山东路").missingStopAction(null))
        assertNull(visit.copy(latitude = 32.0, longitude = 118.8).missingStopAction(null))
        assertNull(visit.copy(type = ItemType.TRANSIT, subtype = "rail").missingStopAction(null))
        assertNull(visit.copy(type = ItemType.NOTE).missingStopAction(null))
        val bag = visit.copy(type = ItemType.HOTEL, title = "取行李", subtype = "luggage_pickup")
        assertEquals("补充寄存点", bag.missingStopAction("南京"))
        assertNull(bag.copy(title = "玄武门寄存铺").missingStopAction("南京"))
    }

    @Test fun onlyUnambiguousLuggageAndExactHotelMatchesArePaired() {
        val hotel = visit.copy(id = "stay", type = ItemType.HOTEL, title = "南站酒店", city = "南京")
        val drop = hotel.copy(id = "bag", subtype = "luggage_drop")
        val pickup = hotel.copy(id = "take", subtype = "luggage_pickup", startLocalTime = "17:30")
        val second = hotel.copy(id = "again")
        val otherCity = hotel.copy(id = "elsewhere", city = "青岛")
        val state = listOf(hotel, drop, pickup, second, otherCity).stopContexts()
        assertTrue(state.getValue(second.id).returning)
        assertEquals(pickup, state.getValue(drop.id).pair)
        assertEquals(drop, state.getValue(pickup.id).pair)
        assertEquals("17:30 取回", drop.stopCopy(drop.stationView(null), state.getValue(drop.id)).accent)
        assertNull(state[otherCity.id])
        assertTrue(listOf(drop, pickup.copy(city = "青岛")).stopContexts().isEmpty())
        assertTrue(listOf(drop, drop.copy(id = "more"), pickup).stopContexts().isEmpty())
        assertTrue(listOf(drop, pickup.copy(dayId = "e")).stopContexts().isEmpty())
        assertTrue(listOf(drop.copy(status = ItemStatus.SKIPPED), pickup).stopContexts().isEmpty())
    }

    @Test fun dayBriefIsBoundedAndRespectsSkippedAndCompletedStops() {
        val rows = (1..30).map { visit.copy(id = it.toString(), title = "第 " + it + " 站") }
        val brief = day.brief(rows)
        assertTrue(brief.state.contains("30 项安排"))
        assertTrue(brief.state.contains("09:00"))
        assertEquals(rows.first(), brief.cover)
        assertTrue("第 3 站" in brief.path && "等 30 站" in brief.path)
        assertFalse("第 4 站" in brief.path)
        val skipped = rows.first().copy(status = ItemStatus.SKIPPED)
        val done = rows.last().copy(status = ItemStatus.COMPLETED)
        val changed = day.brief(listOf(skipped, done))
        assertTrue(changed.state.contains("已走完 1 项"))
        assertEquals(done, changed.cover)
        assertTrue(day.brief(listOf(skipped)).path.isEmpty())
        assertNull(day.brief(emptyList()).cover)
    }

    @Test fun bookingWindowsNoticeMondaysSeasonsAndDateChanges() {
        val place = visit.copy(title = "故宫博物院", city = "北京")
        val guide = requireNotNull(place.readingSource(null))
        val winter = requireNotNull(guide.bookingWindow(place, day))
        assertFalse(winter.monday)
        assertTrue("40 元" in winter.price.orEmpty())
        val monday = requireNotNull(guide.bookingWindow(place.copy(dateShift = 1), day))
        assertTrue(monday.monday)
        assertTrue("闭馆" in monday.notice.orEmpty())
        assertTrue("1 月 4 日" in monday.release)
        val summer = requireNotNull(guide.bookingWindow(place, day.copy(date = "2027-04-01")))
        assertTrue("60 元" in summer.price.orEmpty())
        assertTrue("3 月 25 日" in summer.release)
        val changed = requireNotNull(guide.bookingWindow(place.copy(priceNote = "团体票"), day))
        assertNull(changed.price)
        val other = requireNotNull(place.copy(title = "景山公园").readingSource(null))
        assertNull(other.bookingWindow(place, day))
    }

    @Test fun editorialPassagesAreDirectionalAndCannotSurviveAChangedEndpoint() {
        val palace = visit.copy(title = "故宫博物院", city = "北京")
        val park = visit.copy(id = "2", title = "景山公园", city = "北京")
        val suggestion = requireNotNull(park.passageFrom(palace, day))
        assertEquals("神武门 → 景山南门", suggestion.title)
        assertTrue(suggestion.url.orEmpty().startsWith("https://gygl.beijing.gov.cn/"))
        assertEquals("北京景山公园南门", suggestion.destinationName)
        assertNull(palace.passageFrom(park, day))
        assertNull(park.copy(entranceNote = "我想去东门").passageFrom(palace, day))
        assertNull(park.copy(dayId = "x").passageFrom(palace, day))
        assertNull(park.copy(sourceType = "手动落点").passageFrom(palace, day))
        assertNull(park.passageFrom(palace.copy(city = "台北"), day))
        assertNull(park.passageFrom(palace.copy(latitude = 39.9), day))
        assertNull(park.passageFrom(palace.copy(status = ItemStatus.SKIPPED), day))
        assertNull(park.copy(arrivalHint = "旧提示").passageFrom(palace, day))
    }

    @Test fun uncertainRoutesRetainActionableModesWithoutInventingNumbers() {
        val modes = listOf("步行", "打车", "驾车", "公交", "骑行")
        for ((loaded, gate, valid) in listOf(Triple(false, false, false), Triple(true, true, false),
            Triple(true, false, false), Triple(true, false, true))) {
            val hints = modes.map { legModeHint(it, loaded, gate, valid) }
            assertEquals(modes.size, hints.toSet().size)
            assertTrue(hints.all { it.isNotBlank() && "分钟" !in it && "公里" !in it })
        }
    }

    @Test fun alternativeDurationsStayOrderedAndProtectCustomPlans() {
        val guide = requireNotNull(visit.copy(city = "北京", title = "故宫").readingSource("北京"))
        assertEquals(listOf(0, 45, 90), guide.variants(true, 120))
        assertEquals(listOf(0, 45, 90), guide.variants(true, null))
        assertEquals(listOf(0, 45, 90, 120), guide.variants(false, 90))
        assertTrue("偏紧" in guide.dayHighlight(45))
        assertTrue("午门" in guide.dayHighlight(120))
        val temple = visit.copy(city = "北京", title = "天坛公园")
        val highlight = requireNotNull(temple.readingSource(null)).dayHighlight(90)
        val copy = temple.stopCopy(temple.stationView(1, highlight), StopContext())
        assertEquals(listOf("祈年殿", "丹陛桥", "圜丘"), copy.path)
        assertNull(copy.body)
    }

    @Test fun pathAndReminderNeverDuplicateBody() {
        val stroll = visit.copy(title = "老街", subtype = "stroll",
            notes = "牌坊 → 染坊 → 石桥\n转角有长椅", lastEntry = "15:00")
        val copy = stroll.stopCopy(stroll.stationView(1), StopContext())
        assertEquals("1.老街", copy.heading)
        assertEquals(listOf("牌坊", "染坊", "石桥"), copy.path)
        assertEquals("最晚 15:00 入场", copy.accent)
        assertEquals("转角有长椅", copy.body)
    }

    @Test fun shortVersionPreservesEntryAndExitAndHasNoFakeTime() {
        val guide = requireNotNull(atlas.single { it.city == "南京" && it.name == visit.title }.walkSuggestion())
        val long = book.readingPlan(visit, guide, 90)
        val short = book.readingPlan(visit, guide, 45)
        assertEquals(4, long.rows.size)
        assertEquals(3, short.rows.size)
        assertEquals(long.rows.first().action, short.rows.first().action)
        assertEquals(long.rows.last().action, short.rows.last().action)
        assertEquals("09:00", short.rows.first().time)
        assertTrue(short.rows.last().time < "09:45")
        val unknown = book.readingPlan(visit.copy(startLocalTime = null), guide, 45)
        assertTrue(unknown.relative)
        assertFalse(short.relative)
    }

    @Test fun offlineRoutesRespectCityVenueAndRealisticTime() {
        val palace = visit.copy(title = "故宫博物院")
        assertNull(palace.readingSource(null))
        assertNull(palace.copy(city = "台北").readingSource("北京"))
        assertNull(palace.copy(title = "故宫博物院东门餐厅", type = ItemType.FOOD).readingSource("北京"))
        assertNull(palace.copy(type = ItemType.HOTEL).readingSource("北京"))
        val guide = requireNotNull(palace.readingSource("北京市"))
        assertEquals(120, guide.suggestedMinutes())
        assertTrue(guide.link.contains("www.dpm.org.cn"))
        val tight = book.readingPlan(palace, guide, 45)
        assertTrue(tight.rows.isEmpty())
        assertTrue(tight.relative)
        assertNotNull(tight.warning)
        val normal = book.readingPlan(palace, guide, guide.suggestedMinutes())
        assertEquals(4, normal.rows.size)
        assertTrue(normal.rows.first().action.contains("午门"))
        assertTrue(normal.rows.last().action.contains("神武门"))
        for (site in listOf("天坛公园", "景山公园")) {
            val route = requireNotNull(visit.copy(title = site, city = "北京").readingSource(null))
            assertTrue(route.link.contains(".beijing.gov.cn/"))
        }
    }

    @Test fun handbookThumbnailsAreAttributableAndCannotCreateALocation() {
        val subject = visit.copy(title = "故宫博物院", city = "北京")
        val images = subject.handbookPhotos(null)
        assertEquals(2, images.size)
        assertTrue(subject.copy(city = "沈阳").handbookPhotos("北京").isEmpty())
        assertTrue(subject.copy(city = "北京", title = "故宫博物院咖啡馆").handbookPhotos(null).isEmpty())
        assertTrue(subject.copy(type = ItemType.FOOD).handbookPhotos(null).isEmpty())
        assertTrue(subject.copy(address = "上海市").handbookPhotos(null).isEmpty())
        assertTrue(subject.copy(latitude = 39.0, longitude = 116.0).handbookPhotos(null).isEmpty())
        assertTrue(subject.copy(sourceType = "手动落点").handbookPhotos(null).isEmpty())
        assertEquals(handbookImages.size, handbookImages.distinctBy { it.file }.size)
        for (record in handbookImages) {
            assertTrue(record.photo.label.contains(record.author))
            assertTrue(record.photo.label.contains(record.license))
            assertTrue(record.source.startsWith("https://commons.wikimedia.org/wiki/File:"))
            assertTrue(record.terms.startsWith("https://creativecommons.org/licenses/"))
            val file = java.io.File("src/main/assets/" + record.photo.uri.removePrefix("asset://"))
            assertTrue(file.isFile)
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            assertEquals(record.digest, sha.joinToString("") { "%02x".format(it) })
        }
    }

    @Test fun photoArrangementUsesMeasurementsAndCount() {
        fun photo(i: Int, portrait: Boolean) = Photo(i.toString(), "旅行照片", width = if (portrait) 400 else 800, height = 600)
        val photos = (1..5).map { photo(it, true) }
        assertEquals(PhotoGrid.NONE, emptyList<Photo>().grid())
        assertEquals(PhotoGrid.SINGLE, photos.take(1).grid())
        assertEquals(PhotoGrid.PAIR, photos.take(2).grid())
        assertEquals(PhotoGrid.PORTRAITS, photos.take(3).grid())
        assertEquals(PhotoGrid.TRIO, (photos.take(2) + photo(0, false)).grid())
        assertEquals(PhotoGrid.STRIP, photos.grid())
    }
}
