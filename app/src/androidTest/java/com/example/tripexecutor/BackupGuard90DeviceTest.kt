package com.example.tripexecutor

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.platform.BackupManager
import com.example.tripexecutor.platform.SettingsStore
import com.example.tripexecutor.platform.TripExport
import com.example.tripexecutor.ui.Album
import com.example.tripexecutor.ui.Scene
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/** In-memory Room and one fresh, private directory under the debug provider.
 * Only the packaged landmark fixture is used. Never write a personal trip. */
class BackupGuard90DeviceTest {
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db:AppDatabase
    private lateinit var home:File
    private lateinit var bm:BackupManager
    private val dao get()=db.dao()
    private val bytes by lazy{ctx.assets.open("landmarks/Q1045582.jpg").use{it.readBytes()}}
    private lateinit var good:String
    private fun uri(file:File)=FileProvider.getUriForFile(ctx,ctx.packageName+".files",file).toString()
    private fun manager(folder:File):BackupManager{
        val confined=object:ContextWrapper(ctx){override fun getFilesDir()=folder}
        return BackupManager(confined,TravelRepository(db,dao),db,dao,SettingsStore(ctx))
    }
    private fun verifyCopy(reference:String?){
        check(reference!=null && reference!=good)
        check(ctx.contentResolver.openInputStream(Uri.parse(reference))!!.use{it.readBytes()}.contentEquals(bytes))
    }
    @Before fun setup()=runBlocking{
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("backup90")=="yes")
        check(ctx.packageName=="com.example.tripexecutor.debug" &&
            (Build.MODEL.contains("sdk",true) || Build.HARDWARE in setOf("ranchu","goldfish")))
        val root=File(ctx.filesDir,"attachments").apply{check(isDirectory || mkdirs())}
        home=Files.createTempDirectory(root.toPath(),"backup90-").toFile()
        good=uri(File(home,"public-fixture.jpg").apply{writeBytes(bytes)})
        db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        bm=manager(home)
        dao.upsertTrip(TripEntity("t","合成测试",TripStatus.IN_PROGRESS,createdAt="",updatedAt=""))
        dao.upsertDay(DayEntity("d","t",1,"2027-01-20",sortOrder=1))
        dao.upsertItem(ItemEntity("s","t","d",PoolState.SCHEDULED,ItemType.BUFFER,"广州南站",
            subtype="rail",startLocalTime="18:30",durationMinutes=0,purchased=true,fixedLevel=FixedLevel.HARD,
            notes="已取票",photoUri=good,actualCostMinor=11400L,sortOrder=1,createdAt="",updatedAt=""))
        dao.saveRevision(Revision(tripId="t",assistant=false,changes="[]"))
        dao.writeNote(Notebook("m","t","PRIVATE-MESSAGE-90",1L))
        val book=com.example.tripexecutor.domain.Book(dao.getTrip("t")!!,dao.getDays("t"),dao.getTripItems("t"))
        dao.saveVersion(book.packVersion("PRIVATE-VERSION-90"))
        Unit
    }
    @After fun cleanup(){
        if(::db.isInitialized)db.close()
        if(::home.isInitialized){
            check(home.name.startsWith("backup90-") &&
                home.canonicalFile.parentFile==File(ctx.filesDir,"attachments").canonicalFile)
            home.walkBottomUp().forEach{it.delete()}
        }
    }

    @Test fun jsonReusesOnlyOriginalLocalSelectionsAndPreservesTheSource()=runBlocking{
        val second=uri(File(home,"second.jpg").apply{
            ctx.assets.open("landmarks/Q1005878.jpg").use{input->outputStream().use{input.copyTo(it)}}
        })
        val unrelated=uri(File(home,"unrelated.jpg").apply{writeBytes(bytes)})
        val trip=dao.getTrip("t")!!.copy(coverType=CoverType.PHOTO,coverValue=good)
        val stop=dao.getItem("s")!!.copy(notePhotos=listOf(good,second).asPhotos())
        dao.upsertTrip(trip)
        dao.upsertItem(stop)
        val history=dao.historyForTrip("t")
        val value=TripExport(exportedAt="",trip=trip,days=dao.getDays("t"),items=listOf(stop),
            checklist=emptyList(),snapshots=emptyList(),transit=emptyList(),rates=emptyList())
        suspend fun copy(source:TripExport,skipped:Int):Pair<TripEntity,ItemEntity>{
            var missing=0
            val id=bm.importTrip(Json.encodeToString(source)){missing=it}
            check(missing==skipped && id!="t")
            val item=dao.getTripItems(id).single()
            check(item.purchased==true && item.startLocalTime=="18:30" && item.actualCostMinor==11400L)
            return checkNotNull(dao.getTrip(id)) to item
        }
        val (same,kept)=copy(value,0)
        check(same.coverValue==good && kept.photoUri==good && kept.attachments()==listOf(good,second))
        // Even a readable note photo must not silently become the main photo or cover.
        val (altered,partial)=copy(value.copy(trip=trip.copy(coverValue=second),
            items=listOf(stop.copy(photoUri=second,notePhotos=listOf(good,unrelated).asPhotos()))),3)
        check(altered.coverType==CoverType.AUTO && altered.coverValue==null)
        check(partial.photoUri==null && partial.attachments()==listOf(good))
        val (other,moved)=copy(value.copy(trip=trip.copy(createdAt="2027-01-01T00:00:00Z")),4)
        check(other.coverType==CoverType.AUTO && moved.photoUri==null && moved.attachments().isEmpty())
        val (unchanged,renamed)=copy(value.copy(items=listOf(stop.copy(title="另一站"))),3)
        check(unchanged.coverValue==good && renamed.photoUri==null && renamed.attachments().isEmpty())
        check(dao.getTrip("t")==trip && dao.getItem("s")==stop && dao.historyForTrip("t")==history)
        check(dao.versions("t",null).size==1 && dao.notebooks("t").size==1)
        check(ctx.contentResolver.openInputStream(Uri.parse(unrelated))!!.use{it.readBytes()}.contentEquals(bytes))
        Unit
    }

    @Test fun swappedCoverAndMainBlockReplacementButTheCorrectNoteStillImports()=runBlocking{
        val second=uri(File(home,"second.jpg").apply{
            ctx.assets.open("landmarks/Q1005878.jpg").use{input->outputStream().use{input.copyTo(it)}}
        })
        val trip=dao.getTrip("t")!!.copy(coverType=CoverType.PHOTO,coverValue=second)
        val stop=dao.getItem("s")!!.copy(notePhotos=listOf(good).asPhotos())
        dao.upsertTrip(trip)
        dao.upsertItem(stop)
        val history=dao.historyForTrip("t")
        val complete=bm.exportAll()
        val swapped=File(home,"swapped.zip")
        ZipFile(complete).use{source->
            ZipOutputStream(swapped.outputStream()).use{out->
                for(entry in source.entries().asSequence()){
                    out.putNextEntry(ZipEntry(entry.name))
                    source.getInputStream(entry).use{input->
                        if(entry.name=="attachments.json"){
                            val cover="attachments/t/cover"
                            val main="attachments/t/item-s"
                            val metadata=input.readBytes().decodeToString()
                            check(cover in metadata && main in metadata)
                            val exchanged=metadata.replace(cover,"__swap__").replace(main,cover).replace("__swap__",main)
                            out.write(exchanged.encodeToByteArray())
                        }else input.copyTo(out)
                    }
                    out.closeEntry()
                }
            }
        }
        check(runCatching{bm.restoreAll(swapped,false)}.isFailure)
        check(bm.latestSafetyBackup()==null)
        check(home.walkTopDown().none{it.name.startsWith("restored-")})
        var skipped=0
        val id=bm.restoreAll(swapped,true){skipped=it}.single()
        check(id!="t" && skipped==2)
        check(dao.getTrip(id)?.coverType==CoverType.AUTO)
        val restored=dao.getTripItems(id).single()
        check(restored.photoUri==null)
        verifyCopy(restored.attachments().single())
        check(dao.getTrip("t")==trip && dao.getItem("s")==stop && dao.historyForTrip("t")==history)
        check(dao.versions("t",null).size==1 && dao.notebooks("t").size==1)
        Unit
    }

    @Test fun deniedReadInvalidatesBothSizesWithoutRemovingAnyPhoto()=runBlocking{
        val sibling=uri(File(home,"sibling.jpg").apply{writeBytes(bytes)})
        val denied=object:ContextWrapper(ctx){
            override fun getContentResolver():android.content.ContentResolver=throw SecurityException("test only")
        }
        try{
            for(uri in listOf(good,sibling))for(large in listOf(false,true)){
                checkNotNull(Album.load(ctx,Scene.BAY,large,uri))
            }
            check(Album.load(denied,Scene.BAY,true,good)==null)
            check(Album.peek(good+"-true")==null && Album.peek(good+"-false")==null)
            check(Album.peek(sibling+"-true")!=null && Album.peek(sibling+"-false")!=null)
            check(dao.getItem("s")?.photoUri==good)
            checkNotNull(Album.load(ctx,Scene.BAY,true,good))
        }finally{
            Album.evict(good)
            Album.evict(sibling)
        }
        Unit
    }

    @Test fun unreadableCoverBlocksReplacementButMergeRestoresTheOtherAttachment()=runBlocking{
        val complete=bm.exportAll()
        val deleted=File(home,"deleted.jpg").apply{writeBytes(bytes)}
        val gone=uri(deleted)
        check(deleted.delete())
        val original=dao.getItem("s")!!.copy(photoUri=gone,notePhotos=listOf(gone,good).asPhotos())
        dao.upsertTrip(dao.getTrip("t")!!.copy(coverType=CoverType.PHOTO,coverValue=gone))
        dao.upsertItem(original)
        val history=dao.historyForTrip("t")
        check(history.size==1)
        val versions=dao.versions("t",null)
        val notes=dao.notebooks("t")
        check(versions.size==1 && notes.size==1)
        val failed=runCatching{bm.restoreAll(complete,false)}
        check(failed.isFailure && failed.exceptionOrNull()?.message?.contains("安全副本")==true)
        check(dao.getItem("s")==original && dao.historyForTrip("t")==history)
        check(home.walkTopDown().none{it.name.endsWith(".part") || it.name.startsWith("restored-")})
        var skipped=0
        val partial=bm.exportAll{skipped=it}
        check(skipped==3)
        ZipFile(partial).use{z->check(z.entries().asSequence().count{it.name.startsWith("attachments/")}==1)}
        check(runCatching{bm.restoreAll(partial,false)}.isFailure)
        check(dao.getItem("s")==original && dao.historyForTrip("t")==history)
        var missing=0
        val copy=bm.restoreAll(partial,true){missing=it}.single()
        val item=dao.getTripItems(copy).single()
        check(missing==3 && item.photoUri==null && dao.getTrip(copy)?.coverType==CoverType.AUTO)
        verifyCopy(item.attachments().single())
        check(item.purchased==true && item.actualCostMinor==11400L && item.startLocalTime=="18:30")
        check(dao.getItem("s")==original && dao.historyForTrip("t")==history)
        check(dao.versions("t",null)==versions && dao.notebooks("t")==notes)
        check(dao.versions(copy,null).isEmpty() && dao.notebooks(copy).isEmpty())
        Unit
    }

    @Test fun unwritableSafetyDestinationKeepsHistoryAndAReadableSnapshotCanActuallyRestore()=runBlocking{
        val archive=bm.exportAll()
        val changed=dao.getItem("s")!!.copy(notes="修改后取票记录",actualCostMinor=12200L)
        dao.upsertItem(changed)
        val history=dao.historyForTrip("t")
        val blocked=File(home,"blocked").apply{check(mkdir())}
        File(blocked,"backups").writeText("occupied")
        check(runCatching{manager(blocked).restoreAll(archive,false)}.isFailure)
        check(dao.getItem("s")==changed && dao.historyForTrip("t")==history)
        check(File(blocked,"backups").readText()=="occupied")
        check(dao.versions("t",null).size==1 && dao.notebooks("t").size==1)
        check(blocked.walkTopDown().none{it.name.startsWith("restored-")})
        check(bm.latestSafetyBackup()==null)
        check(bm.restoreAll(archive,false)==listOf("t"))
        check(dao.getItem("s")!!.actualCostMinor==11400L)
        check(dao.historyForTrip("t").isEmpty() && dao.versions("t",null).isEmpty() && dao.notebooks("t").isEmpty())
        val safety=checkNotNull(bm.latestSafetyBackup())
        check(safety.name.startsWith("pre-restore-"))
        check(runCatching{bm.mergeSafetyBackup(archive)}.isFailure)
        ZipFile(safety).use{zip->
            for(entry in zip.entries().asSequence()){
                check(listOf("notebooks","revisions","plan_versions").none{it in entry.name})
                if(!entry.name.startsWith("attachments/")){
                    val value=zip.getInputStream(entry).use{it.readBytes().decodeToString()}
                    check("PRIVATE-MESSAGE-90" !in value && "PRIVATE-VERSION-90" !in value)
                }
            }
        }
        dao.saveRevision(Revision(tripId="t",assistant=false,changes="[]"))
        val currentHistory=dao.historyForTrip("t")
        val copy=bm.mergeSafetyBackup(safety).single()
        check(copy!="t" && dao.historyForTrip("t")==currentHistory)
        check(dao.historyForTrip(copy).isEmpty() && dao.versions(copy,null).isEmpty() && dao.notebooks(copy).isEmpty())
        val restored=dao.getTripItems(copy).single()
        check(restored.notes==changed.notes && restored.actualCostMinor==12200L && restored.purchased==true)
        verifyCopy(restored.photoUri)
        Unit
    }
}
