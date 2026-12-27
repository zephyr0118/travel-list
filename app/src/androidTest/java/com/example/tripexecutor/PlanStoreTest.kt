package com.example.tripexecutor

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import com.example.tripexecutor.ui.pictureForShelf
import org.junit.Test
import org.junit.Assert.*

class PlanStoreTest {
    @Test fun notebookIndexDoesNotConfuseMissingNotesAndGlobalConversations() = runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try {
            val id=db.island()
            val dao=db.dao()
            assertNull(dao.latestNoteId(null))
            assertNull(dao.ownsNote("erased",null))
            val longText="描述🍎".repeat(54000)
            dao.writeNote(Notebook("related",id,longText,4))
            dao.writeNote(Notebook("first",null,longText,1))
            dao.writeNote(Notebook("next",null,"已完成",3))
            dao.writeNote(Notebook("after",null,"正在处理",3))
            assertEquals(listOf("after","next","first"),dao.noteIds(null))
            assertEquals("related",dao.latestNoteId(id))
            assertEquals("after",dao.latestNoteId(null))
            assertEquals(listOf("related"),dao.noteIds(id))
            assertEquals(true,dao.ownsNote("related",id))
            assertEquals(false,dao.ownsNote("related",null))
            assertEquals(false,dao.ownsNote("first",id))
            assertEquals(true,dao.ownsNote("first",null))
            assertEquals(longText,dao.note("first")!!.payload)
            dao.eraseNote("first")
            assertNull(dao.ownsNote("first",null))
            assertEquals(listOf("after","next"),dao.noteIds(null))
        } finally {db.close()}
    }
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
    @Test fun assistantUndoCannotMoveNewlyPurchasedStopOrOccupyANewerSlot() = runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try {
            val repo=TravelRepository(db,db.dao())
            val store=PlanStore(db,db.dao(),ReminderScheduler(ctx))
            val plan=StructuredItinerary(days=listOf(ParsedDay(1,"2027-02-06","城市",
                listOf(ParsedItem("博物馆",startTime="09:00",durationMinutes=60)))))
            val id=repo.importItinerary(plan,source="ALONG")
            val book=store.read(id)
            val museum=book.route.single()
            val move=book.propose(listOf(Op("stop",museum.id,mapOf("startLocalTime" to "11:00"))),true)
            store.commit(book,move,true)
            val moved=store.read(id)
            store.commit(moved,moved.propose(listOf(Op("stop",museum.id,mapOf("purchased" to "true"))),false),false)
            val paid=store.read(id)
            assertTrue(paid.stop(museum.id)?.purchased==true)
            val failed=runCatching { store.undo(id,true) }.exceptionOrNull()
            assertTrue(failed?.message.orEmpty().contains("锁定"))
            assertEquals(paid,store.read(id))
            store.undo(id)
            store.undo(id,true)
            val reset=store.read(id)
            assertEquals("09:00",reset.stop(museum.id)?.startLocalTime)

            val order=reset.on(museum.dayId).single().sortOrder
            val rank=reset.propose(listOf(Op("stop",museum.id,mapOf("sortOrder" to (order+1000).toString()))),true)
            store.commit(reset,rank,true)
            val ranked=store.read(id)
            val add=ranked.propose(listOf(Op("stop",set=mapOf("title" to "咖啡馆",
                "dayId" to requireNotNull(museum.dayId),"sortOrder" to order.toString()))),false)
            store.commit(ranked,add,false)
            val more=store.read(id)
            assertEquals(2,more.on(museum.dayId).map{it.sortOrder}.distinct().size)
            val blocked=runCatching { store.undo(id,true) }.exceptionOrNull()
            assertTrue(blocked?.message.orEmpty().contains("原位置"))
            assertEquals(more,store.read(id))
            store.undo(id)
            store.undo(id,true)
            assertEquals(order,store.read(id).route.single().sortOrder)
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
    @Test fun adoptedCitationsPersistUndoAndRemainUntrustedAfterCopy() = runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try {
            val repo=TravelRepository(db,db.dao())
            val store=PlanStore(db,db.dao(),ReminderScheduler(ctx))
            val origin=ParsedItem("展馆前站",startTime="08:00")
            val proof=TravelEvidence("步行接驳","步行12分钟","https://example.org/route",
                "2026-02-01","2026-02-06",fromPlace=origin.title,toPlace="展馆")
            val dest=ParsedItem("展馆",startTime="09:00",evidence=listOf(proof),
                bookingNote="提前一天查询",entranceNote="东门",arrivalHint="沿河步行到东门")
            val plan=StructuredItinerary(days=listOf(ParsedDay(1,"2026-02-06","城市",listOf(origin,dest))))
            val id=repo.importItinerary(plan,source="ALONG")
            val book=store.read(id)
            val stop=book.route.last()
            val facts=requireNotNull(stop.stationSources())
            assertEquals(listOf(proof),facts.entries)
            assertEquals(origin.title,facts.previousName)
            assertFalse(facts.restored)
            assertEquals("提前一天查询",stop.bookingNote)
            assertEquals("沿河步行到东门",stop.arrivalGuideFrom(book.route.first(),book.days.single()))
            assertNull(stop.purchased)
            val change=book.propose(listOf(Op("stop",stop.id,mapOf("title" to "新展馆"))),true,"换个展馆")
            store.commit(book,change,true)
            assertNull(store.read(id).stop(stop.id)!!.travelEvidence)
            store.undo(id,true)
            assertEquals(stop,store.read(id).stop(stop.id)!!.copy(updatedAt=stop.updatedAt))
            val backup=BackupManager(ctx,repo,db,db.dao(),SettingsStore(ctx))
            val exported=backup.exportTrip(id)
            val doc=exported.readText()
            val copy=store.read(backup.importTrip(doc))
            val restored=copy.route.last()
            assertEquals("沿河步行到东门",restored.arrivalGuideFrom(copy.route.first(),copy.days.single()))
            assertEquals("东门",restored.entranceNote)
            assertTrue(restored.stationSources()!!.restored)
            assertEquals(proof,restored.stationSources()!!.entries.single())
            assertTrue(runCatching{backup.importTrip(doc.replace(proof.url,"file:///private"))}.isFailure)
            assertEquals(2,db.dao().getAllTrips().size)
            exported.delete()
            val filtered=repo.importItinerary(plan,selected=setOf(0 to 1),source="ALONG")
            val short=store.read(filtered)
            val alone=short.route.single()
            assertNull(alone.arrivalHint)
            assertEquals(ReviewReason.CONNECTION,EvidenceReview(short,alone,alone.stationSources()!!,0).reason(proof))
        } finally { db.close() }
    }

    @Test fun unbookedWindowSurvivesPrivateBackupAndUndoButCannotBecomeAnAlarm() = runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try{
            val repo=TravelRepository(db,db.dao())
            val store=PlanStore(db,db.dao(),ReminderScheduler(ctx))
            val win=TravelWindow("08:10","08:45","09:40")
            val rail=ParsedItem("短途城际",ItemType.TRANSIT,boarding="北站",dropoff="东站",
                subtype="rail",travelWindow=win)
            val plan=StructuredItinerary(days=listOf(ParsedDay(1,"2027-03-08","甲市",listOf(rail))))
            val id=repo.importItinerary(plan,source="ALONG")
            val book=store.read(id)
            val ticket=book.route.single()
            assertEquals(win,ticket.suggestedBoarding())
            assertNull(ticket.startLocalTime)
            assertFalse(ticket.reminderEnabled)
            val confirm=book.propose(listOf(Op("stop",ticket.id,mapOf("service" to "G2781",
                "startLocalTime" to "08:27","purchased" to "true"))),false)
            store.commit(book,confirm,false)
            assertNull(store.read(id).route.single().travelWindow)
            store.undo(id)
            assertEquals(win,store.read(id).route.single().suggestedBoarding())
            val backup=BackupManager(ctx,repo,db,db.dao(),SettingsStore(ctx))
            val export=backup.exportTrip(id)
            try{
                val original=export.readText()
                val restored=store.read(backup.importTrip(original))
                assertEquals(win,restored.route.single().suggestedBoarding())
                assertNull(restored.at(restored.route.single()))
                assertTrue(runCatching{backup.importTrip(original.replace("08:10","88:10"))}.isFailure)
                assertEquals(2,db.dao().getAllTrips().size)
            }finally{export.delete()}
        }finally{db.close()}
    }

    @Test fun libraryPicturesOnlyComeFromMatchingPublicSubjects()=runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try{
            val dao=db.dao()
            val repo=TravelRepository(db,dao)
            val plan=StructuredItinerary(days=listOf(ParsedDay(1,null,"南京",listOf(
                ParsedItem("玄武湖",notes="不作为旅行封面"),
                ParsedItem("南京博物院"),ParsedItem("南京总统府"),
                ParsedItem("休息",ItemType.FREE_TIME),ParsedItem("鸡鸣寺",alternative=true)))))
            val trip=repo.importItinerary(plan,source="ALONG")
            val rows=dao.getTripItems(trip).associateBy{it.title}
            repo.saveItem(rows.getValue("玄武湖").copy(photoUri="content://example/secret",
                notePhotos="""["content://example/attachment"]"""))
            repo.saveItem(rows.getValue("南京博物院").copy(latitude=32.04,longitude=118.8,datum="WGS84"))
            repo.saveItem(rows.getValue("南京总统府").copy(status=ItemStatus.SKIPPED))
            val eligible=repo.highlights(trip).first()
            assertEquals(listOf("玄武湖"),eligible.map{it.title})
            val picture=requireNotNull(eligible.single().pictureForShelf(ctx,trip))
            assertTrue(picture.specific && picture.source?.startsWith("https://")==true)
            assertTrue(picture.uri.startsWith("asset://"))
            assertFalse(picture.label.contains("不作为旅行封面"))
            assertNull(eligible.single().copy(city="苏州",title="未具名的家庭地点").pictureForShelf(ctx,trip))
            repo.saveItem(rows.getValue("玄武湖").copy(sourceType="手动落点"))
            assertTrue(repo.highlights(trip).first().isEmpty())
        }finally{db.close()}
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
