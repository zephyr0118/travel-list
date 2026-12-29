package com.example.tripexecutor

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.tripexecutor.data.AppDatabase
import com.example.tripexecutor.data.FixedLevel
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemStatus
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.PoolState
import com.example.tripexecutor.data.Priority
import com.example.tripexecutor.data.TravelRepository
import com.example.tripexecutor.platform.BackupManager
import com.example.tripexecutor.platform.SettingsStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AcceptanceRepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var database: AppDatabase
    private lateinit var repository: TravelRepository

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repository = TravelRepository(database, database.dao())
    }

    @After fun tearDown() = database.close()

    @Test fun AC01_and_AC02_multi_city_trip_can_remain_undated() = runBlocking {
        val tripId = repository.createTrip("多城市", cities = "大阪 → 京都 → 奈良")
        repository.addDay(tripId, "大阪")
        repository.addDay(tripId, "京都")
        val trip = database.dao().getTrip(tripId)!!
        assertNull(trip.startDate)
        assertEquals("大阪 → 京都", trip.cities)
        assertEquals(listOf(1, 2), database.dao().getDays(tripId).map { it.dayIndex })
    }

    @Test fun AC07_completion_is_one_write_and_records_actual_instant() = runBlocking {
        val tripId = repository.createTrip("执行")
        val dayId = repository.addDay(tripId, "上海")
        val itemId = repository.newItem(tripId, dayId, "外滩", ItemType.SIGHTSEEING, "09:07", 60)
        val before = repository.completeItem(itemId)
        assertEquals(ItemStatus.PLANNED, before.status)
        val after = database.dao().getItem(itemId)!!
        assertEquals(ItemStatus.COMPLETED, after.status)
        assertNotNull(after.actualCompletedAt)
    }

    @Test fun repeatedCheckInPreservesTheFirstObservation() = runBlocking {
        val tripId = repository.createTrip("打卡")
        val dayId = repository.addDay(tripId)
        val itemId = repository.newItem(tripId,dayId,"园林",ItemType.SIGHTSEEING,"09:00",60)
        val dao=database.dao()
        val mark=listOf<suspend ()->ItemEntity>({repository.activateItem(itemId)},{repository.completeItem(itemId)})
        for((index,change) in mark.withIndex()) {
            change()
            val first=requireNotNull(dao.getItem(itemId))
            assertNotNull(first.arrivedAt)
            if(index==1) assertNotNull(first.actualCompletedAt)
            val past="2020-02-02T02:02:00Z"
            val recorded=first.copy(arrivedAt=past,actualCompletedAt=past.takeIf{index==1},updatedAt=past)
            dao.upsertItem(recorded)
            change()
            assertEquals(recorded,dao.getItem(itemId))
        }
    }

    @Test fun AC08_local_edits_work_without_any_network_provider() = runBlocking {
        val tripId = repository.createTrip("离线")
        val dayId = repository.addDay(tripId)
        val itemId = repository.newItem(tripId, dayId, "离线项目", ItemType.NOTE)
        repository.saveItem(database.dao().getItem(itemId)!!.copy(notes = "飞行模式记录"))
        assertEquals("飞行模式记录", database.dao().getItem(itemId)!!.notes)
    }

    @Test fun AC12_collection_and_trip_pool_are_isolated_by_snapshot() = runBlocking {
        val tripId = repository.createTrip("收藏测试")
        val placeId = repository.newPlace("博物馆", "JP", "东京", sourceText = "完整来源")
        val itemId = repository.addPlaceToTrip(placeId, tripId)
        repository.savePlace(database.dao().getPlace(placeId)!!.copy(name = "博物馆新名"))
        val poolItem = database.dao().getItem(itemId)!!
        assertEquals(PoolState.TRIP_POOL, poolItem.poolState)
        assertEquals("博物馆", poolItem.title)
        assertEquals("博物馆新名", database.dao().getPlace(placeId)!!.name)
    }

    @Test fun rapidTapsAndOldSnapshotsDoNotBlockReaddingFavourite() = runBlocking {
        val tripId=repository.createTrip("收藏并发检查")
        val trip=checkNotNull(database.dao().getTrip(tripId))
        val id=repository.newPlace("小馆","CN","北京",address="东门",notes="试吃菜单",suggestedDuration=35)
        val saved=checkNotNull(database.dao().getPlace(id))
        val first=(1..6).map{async{repository.copyFavourite(saved,trip)}}.awaitAll().filterNotNull().single()
        assertEquals(true,repository.isPlaceInTrip(id,tripId))
        repository.deleteItem(first)
        assertEquals(false,repository.isPlaceInTrip(id,tripId))
        val again=checkNotNull(repository.copyFavourite(saved,trip))
        assertEquals(35,database.dao().getItem(again)?.durationMinutes)
        repository.savePlace(saved.copy(address="西门"))
        assertEquals(true,runCatching{repository.copyFavourite(saved,trip)}.isFailure)
        assertEquals("东门",database.dao().getItem(again)?.address)
    }

    @Test fun hard_fixed_and_priority_are_independent_fields() = runBlocking {
        val tripId = repository.createTrip("约束")
        val dayId = repository.addDay(tripId)
        val id = repository.newItem(tripId, dayId, "预约", ItemType.ACTIVITY, "14:03", 30, FixedLevel.HARD, Priority.OPTIONAL)
        val value = database.dao().getItem(id)!!
        assertEquals(FixedLevel.HARD, value.fixedLevel)
        assertEquals(Priority.OPTIONAL, value.priority)
    }

    @Test fun AC17_persisted_completion_survives_database_process_style_reopen() = runBlocking {
        val name = "ac17-recovery.db"; context.deleteDatabase(name)
        val first = Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()
        val firstRepository = TravelRepository(first, first.dao())
        val tripId = firstRepository.createTrip("恢复")
        val dayId = firstRepository.addDay(tripId, "杭州")
        val itemId = firstRepository.newItem(tripId, dayId, "西湖", ItemType.SIGHTSEEING, "09:00", 60)
        firstRepository.completeItem(itemId); first.close()
        val reopened = Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()
        try { assertEquals(ItemStatus.COMPLETED, reopened.dao().getItem(itemId)!!.status) } finally { reopened.close(); context.deleteDatabase(name) }
    }

    @Test fun AC14_versioned_trip_backup_imports_as_non_destructive_copy() = runBlocking {
        val tripId = repository.createTrip("备份", cities = "上海 → 苏州")
        val dayId = repository.addDay(tripId, "上海")
        repository.newItem(tripId, dayId, "外滩", ItemType.SIGHTSEEING, "19:00", 60)
        val backup = BackupManager(context, repository, database, database.dao(), SettingsStore(context))
        val file = backup.exportTrip(tripId)
        val imported = backup.importTrip(file.readText())
        assertEquals(2, database.dao().getAllTrips().size)
        assertEquals("备份（导入副本）", database.dao().getTrip(imported)!!.name)
        assertEquals(1, database.dao().getTripItems(imported).size)
    }

    @Test fun privateConversationAndAttachmentRoundTrip()=runBlocking {
        val dao=database.dao()
        val id=repository.createTrip("无日期备份")
        val day=repository.addDay(id,"杭州")
        val key=repository.newItem(id,day,"杭州东站",ItemType.TRANSIT,"19:00",10,FixedLevel.HARD)
        repository.newPlace("河坊街",null,"杭州")
        val pic=java.io.File(context.filesDir,"attachments/${java.util.UUID.randomUUID()}.png")
        pic.parentFile!!.mkdirs()
        pic.writeBytes(context.assets.open("landmarks/Q1045582.jpg").use{it.readBytes()})
        val uri=androidx.core.content.FileProvider.getUriForFile(context,context.packageName+".files",pic)
        repository.saveItem(dao.getItem(key)!!.copy(photoUri=uri.toString(),purchased=true,reminderMinutesBefore=20,reminderEnabled=true,extraMinutes=10))
        val chat=com.example.tripexecutor.provider.Conversation(preferences="TEST-PRIVATE-DISCUSSION")
        dao.writeNote(chat.row(id))
        val bm=BackupManager(context,repository,database,dao,SettingsStore(context))
        val archive=bm.exportAll()
        java.util.zip.ZipFile(archive).use{zip->
            for(entry in zip.entries()){
                check(!entry.name.contains("notebook"))
                if(!entry.name.startsWith("attachments/"))check("TEST-PRIVATE-DISCUSSION" !in zip.getInputStream(entry).use{it.readBytes()}.decodeToString())
            }
        }
        val corrupt=java.io.File.createTempFile("broken",".zip",context.cacheDir)
        corrupt.writeBytes(archive.readBytes().copyOf(91))
        check(runCatching{bm.restoreAll(corrupt,true)}.isFailure)
        assertEquals(1,dao.getAllTrips().size)
        assertEquals(1,dao.notebooks(id).size)
        val copy=bm.restoreAll(archive,true).single()
        check(id!=copy && dao.getDays(copy).single().date==null)
        check(dao.getPlaces().size==2 && dao.notebooks(copy).isEmpty())
        val stop=dao.getTripItems(copy).single()
        check(stop.purchased==true && stop.reminderEnabled && stop.reminderMinutesBefore==20 && stop.extraMinutes==10 && stop.fixedLevel==FixedLevel.HARD)
        check(context.contentResolver.openInputStream(android.net.Uri.parse(stop.photoUri!!))!!.use{it.readBytes()}.contentEquals(pic.readBytes()))
        dao.deleteTrip(dao.getTrip(id)!!)
        check(dao.note(chat.id)==null)
        corrupt.delete()
        pic.delete()
        archive.delete()
        Unit
    }
}
