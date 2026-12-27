package com.example.tripexecutor

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.stationView
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

/** Local Android storage, FileProvider, JPEG decoder and visible Compose
 * readers. A private file and preference namespace keeps this deterministic
 * even when a second integration suite has its own gallery of this site. */
class JourneyPhotoCache70Test {
    @get:org.junit.Rule val rule = createComposeRule()

    @org.junit.Test fun restoredFileRefreshesOwnerAndBoundAliasWithoutReopening() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("journey70") == "yes")
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        check(target.packageName.endsWith(".debug") && Build.MODEL.contains("sdk", true))
        val scope = "test-gallery-" + UUID.randomUUID()
        val folder = File(target.filesDir, "attachments/" + scope)
        val used = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val ctx = object : ContextWrapper(target) {
            override fun getFilesDir(): File = folder
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val privateName = scope + "-" + name
                used += privateName
                return target.getSharedPreferences(privateName, mode)
            }
        }
        val ref = handbookImages.first { it.caption == "太和殿" }
        val bytes = target.assets.open("journey70/" + ref.file + ".jpg").use { it.readBytes() }
        val photo = OpenPhoto(ref.digest, "Q2047427", ref.title, ref.source, ref.author, ref.license, ref.terms,
            ref.width, ref.height, 1L, cropAllowed = true, redistribution = true)
        val file = File(folder, "attachments/public61/" + photo.image)
        check(!folder.exists())
        val trip = TripEntity("trip", "测试", TripStatus.DRAFT, createdAt = "", updatedAt = "")
        val item = ItemEntity("test", trip.id, "day", PoolState.SCHEDULED, ItemType.SIGHTSEEING,
            "故宫博物院", city = "北京", latitude = 39.917431, longitude = 116.390782, datum = "WGS84",
            sourceType = "ALONG", sortOrder = 1, createdAt = "", updatedAt = "")
        val owner = checkNotNull(item.lookupKey(null))
        val alias = "北京|北京故宫博物院"
        val stale = "北京|故宫"
        val prefix = PLACE_VERSION.toString() + "|"
        val evidence = OpenEvidence(photo.entity, 39.917431, 116.390782, 1L, name = item.title,
            city = "北京", original = item.title, placeId = "n3884441391")
        val approved = buildJsonObject {
            put("diagnostics", buildJsonObject { put("version", PLACE_VERSION) })
            put("evidence", Json.encodeToJsonElement(evidence))
            putJsonArray("spellings") { add(prefix + alias) }
        }
        val generation = publicWrites.generation()
        val bind = mutableStateOf(true)
        val visible = mutableStateOf(item)
        val card = rule.onNodeWithTag("station-image:" + item.id, useUnmergedTree = true)
        val rail = rule.onNodeWithTag("guide-photos")
        val done = java.util.concurrent.atomic.AtomicInteger(-1)
        fun display(size: Int) {
            rule.waitUntil(8_000) { done.get() == size && card.isDisplayed() == (size > 0) &&
                rail.isDisplayed() == (size > 0) }
        }
        fun receive(key: String) = runBlocking {
            val saved = PhotoCache.accept(ctx, photo, bytes, generation)
            PublicData.acceptPublicImage(ctx, key, saved, generation, fileRestored = true)
        }
        try {
            check(ctx.getSharedPreferences("layers04", 0).edit().putBoolean("research", true).commit())
            check(ctx.getSharedPreferences("open_evidence61", 0).edit()
                .putString(prefix + owner, approved.toString())
                .putString("@" + prefix + alias, prefix + owner)
                .putString("@" + prefix + stale, prefix + owner).commit())
            check(PublicData.cached(ctx, alias)?.entity == photo.entity)
            check(PublicData.cached(ctx, stale) == null)
            check(item.gallery(ctx, trip, item.city).isEmpty())
            rule.setContent {
                if (bind.value) CompositionLocalProvider(LocalContext provides ctx) {
                    TripExecutorTheme {
                        val row = visible.value
                        val revision = row.galleryRevision(trip, row.city, pending = false)
                        val photos = row.detailPhotos(ctx, trip, row.city, null, false, revision)
                        SideEffect { done.set(photos?.size ?: -1) }
                        Column {
                            StationPhoto(row, trip, row.city, row.stationView(1))
                            GalleryRail(photos.orEmpty()) {}
                        }
                    }
                }
            }
            display(0)
            receive(alias)
            display(1)
            check(PublicData.media(ctx, owner).single().image == photo.image)
            check(PublicData.media(ctx, stale).isEmpty())
            // Dismiss the detail, evict just its file, retain its metadata.
            rule.runOnIdle { bind.value = false }
            rule.waitForIdle()
            check(file.delete() && PublicData.media(ctx, owner).isEmpty())
            rule.runOnIdle { bind.value = true }
            display(0)
            receive(alias)
            display(1)
            check(PublicData.media(ctx, alias).single().image == photo.image)
            check(PublicData.media(ctx, stale).isEmpty())
            // A different place reusing the same editing ID must not inherit
            // a thumbnail or remain pinned to the previous photo.
            rule.runOnIdle { visible.value = item.copy(title = "另一个未核实场馆") }
            display(0)
            rule.runOnIdle { visible.value = item }
            display(1)

            // The imported stop has no public query key. It can show the
            // licensed snapshot only through its own live trip binding.
            val imported = item.copy(sourceType = "导入｜ALONG")
            check(imported.lookupKey(imported.city) == null)
            val station = checkNotNull(imported.stationAlbumKey(trip, imported.city))
            val album = PublicData.openStationAlbum()
            val saved = runBlocking { PhotoCache.accept(ctx, photo, bytes, generation) }
            fun update() = runBlocking {
                PublicData.acceptStationImage(ctx, album, station, saved, generation, false)
            }
            try {
                rule.runOnIdle { visible.value = imported }
                display(0)
                update()
                display(1)
                val approvedPhoto = imported.gallery(ctx, trip, imported.city).single()
                check(approvedPhoto.source == photo.page && approvedPhoto.licenseUrl == photo.terms)
                // Picking transport changes only the incoming leg. It must
                // not turn an approved local photo into a public lookup or
                // discard it when returning from that comparison.
                val taxi = imported.copy(sourceType = "导入｜ALONG｜抵达打车", approach = 20)
                check(taxi.lookupKey(taxi.city) == null)
                check(taxi.stationAlbumKey(trip, taxi.city) == station)
                check(taxi.gallery(ctx, trip, taxi.city).single().source == photo.page)
                rule.runOnIdle { visible.value = taxi }
                rule.waitForIdle()
                display(1)
                val moved = imported.copy(latitude = 39.923)
                check(moved.gallery(ctx, trip, moved.city).isEmpty())
                check(imported.copy(type = ItemType.FOOD).gallery(ctx, trip, imported.city).isEmpty())
                val otherTrip = trip.copy(id = "other")
                check(imported.copy(tripId = otherTrip.id).gallery(ctx, otherTrip, imported.city).isEmpty())
                rule.runOnIdle { visible.value = moved }
                display(0)
                rule.runOnIdle { visible.value = imported }
                display(1)
            } finally {
                PublicData.closeStationAlbum(album)
            }
            display(0)
            update()
            check(imported.gallery(ctx, trip, imported.city).isEmpty())
            check(PublicData.media(ctx, owner).single().image == photo.image)
        } finally {
            rule.runOnIdle { bind.value = false }
            rule.waitForIdle()
            if (file.isFile) file.delete()
            file.parentFile?.delete()
            file.parentFile?.parentFile?.delete()
            folder.delete()
            used.forEach { target.deleteSharedPreferences(it) }
        }
    }
}
