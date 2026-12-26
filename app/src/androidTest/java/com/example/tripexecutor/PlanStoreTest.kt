package com.example.tripexecutor

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.*

class PlanStoreTest {
    @Test fun undoEditThenUndoCreation() = runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try {
            val store=PlanStore(db,db.dao(),ReminderScheduler(ctx))
            val id=db.island()
            val original=store.read(id)
            val add=original.propose(listOf(Op("stop",set=mapOf("title" to "老街面馆","dayId" to original.days.first().id,"startLocalTime" to "12:00"))),false)
            store.commit(original,add,false)
            val b=store.read(id)
            val stop=add.single().id
            val change=b.propose(listOf(Op("stop",stop,mapOf("startLocalTime" to "13:00"))),false)
            store.commit(b,change,false)
            store.undo(id)
            assertEquals("12:00",store.read(id).stop(stop)?.startLocalTime)
            store.undo(id)
            assertEquals(original,store.read(id))
        } finally {db.close()}
    }
    @Test fun multiTurnAndStalePreview() = runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try {
            val store=PlanStore(db,db.dao(),ReminderScheduler(ctx))
            val id=db.island()
            val b=store.read(id)
            assertEquals(54,b.items.size)
            assertEquals(7,b.items.count { it.type==ItemType.TRANSIT })
            val lunch=b.route.single { "阿禾" in it.title }
            val q="这个放到明天中午，原来的店别删，放进备选。把酒店前台集合提醒改到提前二十分钟，其他别动"
            val patch=b.propose(b.local(q,lunch.id,lunch.dayId).changes,true,q)
            store.commit(b,patch,true)
            assertTrue(runCatching { store.commit(b,patch,true) }.isFailure)
            val after=store.read(id)
            assertEquals(after.days.last().id,after.stop(lunch.id)?.dayId)
            val first=after.route.first()
            store.commit(after,after.propose(listOf(Op("stop",first.id,mapOf("address" to "南门"))),false),false)
            store.undo(id,true,lunch.id)
            val restored=store.read(id)
            assertEquals(lunch.dayId,restored.stop(lunch.id)?.dayId)
            assertEquals("南门",restored.stop(first.id)?.address)
            assertEquals(20,restored.items.single { "酒店前台" in it.title }.reminderMinutesBefore)
            assertTrue(restored.on(null).isNotEmpty())
            val backup=BackupManager(ctx,TravelRepository(db,db.dao()),db,db.dao(),SettingsStore(ctx))
            val json=backup.exportTrip(id).readText()
            val copied=store.read(backup.importTrip(json))
            assertEquals(restored.items.size,copied.items.size)
            assertEquals(restored.companion(null,false),copied.companion(null,false))
        } finally { db.close() }
    }
    @Test fun zipRoundTripAndReminders() = runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        val dao=db.dao()
        val alarms=ReminderScheduler(ctx)
        val store=PlanStore(db,dao,alarms)
        val pending=mutableSetOf<String>()
        try {
            val id=db.island()
            val initial=store.read(id)
            val day=initial.days.first()
            val item=initial.route.first()
            val dir=java.io.File(ctx.filesDir,"attachments").apply { mkdirs() }
            val image=java.io.File.createTempFile("demo",".png",dir)
            image.outputStream().use { output ->
                android.graphics.Bitmap.createBitmap(2,2,android.graphics.Bitmap.Config.ARGB_8888)
                    .compress(android.graphics.Bitmap.CompressFormat.PNG,100,output)
            }
            val uri=androidx.core.content.FileProvider.getUriForFile(ctx,ctx.packageName+".files",image)
            dao.upsertItem(item.copy(photoUri=uri.toString(),reminderEnabled=true,reminderMinutesBefore=15))
            pending.add(item.id)
            dao.upsertChecklist(ChecklistEntity("test_check",id,item.id,"水",checked=true,sortOrder=1))
            dao.upsertRate(ExchangeRateEntity(id,"EUR","CNY",7.5,"now"))
            val manager=BackupManager(ctx,TravelRepository(db,dao),db,dao,SettingsStore(ctx))
            val file=manager.exportAll()
            val copy=manager.restoreAll(file,true).single()
            val restored=store.read(copy)
            val saved=restored.route.first()
            pending.add(saved.id)
            assertNotEquals(uri.toString(),saved.photoUri)
            assertArrayEquals(image.readBytes(),ctx.contentResolver.openInputStream(android.net.Uri.parse(saved.photoUri!!))!!.use { it.readBytes() })
            assertEquals(saved.id,restored.checks.single().itemId)
            assertTrue(restored.checks.single().checked)
            assertEquals(7.5,dao.getRates(copy).single().rate,0.0001)
            val invalid=java.io.File.createTempFile("invalid",".zip",ctx.cacheDir)
            java.util.zip.ZipOutputStream(invalid.outputStream()).use {
                it.putNextEntry(java.util.zip.ZipEntry("manifest.json"));it.write("{}".toByteArray());it.closeEntry()
            }
            assertTrue(runCatching { manager.restoreAll(invalid,false) }.isFailure)
            assertEquals(2,dao.getAllTrips().size)
            val zone=java.time.ZoneId.of("Asia/Shanghai")
            val date=java.time.LocalDate.now(zone).plusDays(3)
            val future=day.copy(date=date.toString(),timezoneId=zone.id)
            dao.upsertDay(future)
            val original=dao.getItem(item.id)!!
            val expected=date.atTime(5,45).atZone(zone).toInstant().toEpochMilli()
            assertEquals(expected,alarms.schedule(original,future).getOrThrow())
            alarms.cancel(original.id)
            alarms.restore(dao)
            fun registered()=android.app.PendingIntent.getBroadcast(ctx,original.id.hashCode(),
                android.content.Intent(ctx,ReminderReceiver::class.java).setData(android.net.Uri.fromParts("trip",original.id,null)),
                android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_IMMUTABLE)
            assertNotNull(registered())
            val b=store.read(id)
            store.commit(b,b.propose(listOf(Op("stop",item.id,mapOf("reminderMinutesBefore" to ""))),false),false)
            assertNull(registered())
            store.undo(id)
            assertNotNull(registered())
        } finally {
            pending.forEach(alarms::cancel)
            db.close()
        }
    }
    @Test fun stress() = runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try {
            val store=PlanStore(db,db.dao(),ReminderScheduler(ctx))
            val id=db.island(30)
            val rows=(1..1000).map {PlaceEntity("p$it","太原周末 $it",createdAt="now",updatedAt="now")}
            db.withTransaction { rows.forEach { db.dao().upsertPlace(it) } }
            val times=mutableListOf<Long>()
            repeat(10) {
                val b=store.read(id)
                assertEquals(540,b.items.size)
                assertEquals(1000,b.places.size)
                val s=b.route[20]
                val a=android.os.SystemClock.elapsedRealtime()
                store.commit(b,b.propose(listOf(Op("stop",s.id,mapOf("durationMinutes" to (20+it).toString()))),false),false)
                times+=android.os.SystemClock.elapsedRealtime()-a
            }
            android.util.Log.i("TravelQA","localCommitMs=$times")
            Unit
        } finally { db.close() }
    }
}
