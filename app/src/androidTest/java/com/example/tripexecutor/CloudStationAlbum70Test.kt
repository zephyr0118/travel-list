package com.example.tripexecutor

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.platform.ReminderScheduler
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.*
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

/** A licensed asset is returned by an isolated, in-memory media transport.
 * Reopen the encrypted result with both network transports forbidden.
 * No app account, existing trips or pre-existing pictures are used. */
class CloudStationAlbum70Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()

    @Test fun privateImportedTripRebindsOfflineAndLosesTheReferenceOnRevoke(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("along70Album")=="yes")
        val target=InstrumentationRegistry.getInstrumentation().targetContext
        check(target.packageName.endsWith(".debug") &&
            (Build.MODEL.contains("sdk",true) || Build.HARDWARE in setOf("goldfish","ranchu")))
        val vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        rule.waitUntil(20_000){vm.cloud.ready}
        check(!vm.studio.configured && !vm.cloud.authorized && !vm.cloud.privateMode)
        val run="album70-"+UUID.randomUUID()
        val parent=File(target.filesDir,"attachments")
        val folder=File(parent,run)
        val used=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        check(!folder.exists())
        val ctx=object:ContextWrapper(target){
            override fun getApplicationContext():Context=this
            override fun getFilesDir()=folder
            override fun getCacheDir()=File(folder,"cache")
            override fun getNoBackupFilesDir()=File(folder,"no-backup")
            override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
                val n=run+"-"+name
                used+=n
                return target.getSharedPreferences(n,mode)
            }
        }
        val db=Room.inMemoryDatabaseBuilder(target,AppDatabase::class.java).build()
        val attempts=AtomicInteger()
        val denied=AtomicInteger()
        val ref=handbookImages.first{it.caption=="太和殿"}
        val bytes=target.assets.open("journey70/"+ref.file+".jpg").use{it.readBytes()}
        assertEquals(ref.digest,bytes.fingerprint())
        val first=CloudResources(vm,ctx){photo->
            check(photo.image==ref.digest)
            attempts.incrementAndGet()
            bytes
        }
        val offline=CloudResources(vm,ctx){denied.incrementAndGet();error("No external media after import")}
        val store=File(folder,"vault")
        val master=KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
        fun reopen()=CloudVault.at(store,master)
        val place="太和殿"
        val plan=buildJsonObject{
            put("tripName","离线授权图像回读");put("timezone","Asia/Shanghai");put("currency","CNY")
            put("days",buildJsonArray{add(buildJsonObject{
                put("dayIndex",1);put("city","北京")
                put("items",buildJsonArray{add(buildJsonObject{
                    put("title",place);put("startTime","10:00");put("durationMinutes",45)
                    put("type","SIGHTSEEING")
                    put("point",buildJsonObject{
                        put("name",place);put("city","北京市");put("id","test-palace")
                        put("source","公开样本");put("role","SUBJECT");put("crs","WGS84")
                        put("lat",39.917389);put("lon",116.390712);put("confidence","high")
                    })
                    put("photos",buildJsonArray{add(buildJsonObject{
                        put("url","https://140.83.39.23/along-travel/media/"+ref.digest+".jpg")
                        put("sha256",ref.digest);put("width",ref.width);put("height",ref.height)
                        put("author",ref.author);put("license",ref.license);put("licenseUrl",ref.terms)
                        put("sourceUrl",ref.source);put("checkedAt",System.currentTimeMillis()/1000)
                    })})
                })})
            })})
        }
        val packet=buildJsonObject{
            put("plan",plan);put("version",1);put("digest",plan.planDigest());put("complete",true)
            put("guide","按现场通行指示参观。")
        }
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"从笔记导入",
            System.currentTimeMillis(),remote="pln_"+"c".repeat(32),status="completed",version=1,
            hasResult=true,approved=true,sensitive=true,imported=true,search=true)
        try{
            val pref=ctx.getSharedPreferences("layers04",0)
            check(pref.edit().putBoolean("research",true).commit())
            val result=seed.decodeResult(packet)
            val book=runBlocking{
                val key=TravelRepository(db,db.dao()).importItinerary(requireNotNull(result.draft),source="导入｜ALONG")
                PlanStore(db,db.dao(),ReminderScheduler(target)).read(key)
            }
            val job=seed.copy(brief=result.brief,resultVersion=1,resultStatus="completed",
                adopted=book.trip.id,adoptedVersion=1)
            val row=book.route.single()
            assertNull(row.lookupKey("北京"))
            assertNotNull(row.stationAlbumKey(book.trip,"北京"))
            fun visible()=PublicData.stationMedia(ctx,row,book.trip,"北京")
            reopen().stageResult(job,packet)
            rule.runOnIdle{first.accept(job,result)}
            rule.waitUntil(15_000){first.photos[job.key]?.size==1 && first.loading[job.key]!=true}
            assertEquals(1,attempts.get())
            assertEquals(ref.digest,visible().single().image)
            assertTrue(PublicData.media(ctx,"北京|太和殿").isEmpty())
            assertTrue(ctx.getSharedPreferences("public_media70",0).all.isEmpty())
            rule.runOnIdle{first.reset()}
            assertTrue(visible().isEmpty())
            check(pref.edit().putBoolean("research",false).commit())
            val vault=reopen()
            val saved=vault.list().single()
            val local=CloudSync(vault,CloudTransport{_,_->denied.incrementAndGet();error("No server reread")})
            val restored=runBlocking{local.read(saved)}
            rule.runOnIdle{offline.accept(saved,restored)}
            rule.waitUntil(15_000){offline.photos[job.key]?.size==1 && offline.loading[job.key]!=true}
            val credited=visible().single()
            assertEquals(ref.digest,credited.image)
            assertEquals(ref.author,credited.artist)
            assertEquals(ref.license,credited.license)
            assertEquals(ref.source,credited.page)
            assertTrue(credited.available(ctx,true))
            val uri=credited.uri(ctx)
            val view=row.gallery(ctx,book.trip,"北京").single{it.uri==uri}
            assertEquals(ref.terms,view.licenseUrl)
            assertEquals(ref.source,view.source)
            assertTrue(view.label.contains(ref.author))
            assertTrue(PublicData.stationMedia(ctx,row.copy(latitude=37.0),book.trip,"北京").isEmpty())
            assertTrue(PublicData.stationMedia(ctx,row.copy(title="另一个地点"),book.trip,"北京").isEmpty())
            assertEquals(0,denied.get())
            rule.runOnIdle{offline.reset()}
            assertTrue(visible().isEmpty())
            assertTrue(PublicData.media(ctx,"北京|太和殿").isEmpty())
            // Purging the isolated cache must invalidate pending writes and
            // must not enqueue a fresh download when an old receipt reopens.
            check(ctx.filesDir.canonicalFile==folder.canonicalFile && ctx.cacheDir.canonicalFile.parentFile==folder.canonicalFile)
            val before=publicWrites.generation()
            assertTrue(runBlocking{PublicData.clearMedia(ctx)}>0)
            assertNotEquals(before,publicWrites.generation())
            assertFalse(credited.available(ctx,true))
            check(pref.edit().putBoolean("research",true).commit())
            val preview=checkNotNull(restored.draft).cloudMap("导入｜ALONG")
            rule.runOnIdle{offline.accept(saved,restored)}
            rule.waitUntil(15_000){
                offline.station(saved,preview,preview.route.single())!=null && offline.loading[job.key]!=true
            }
            assertTrue(offline.photos[job.key].isNullOrEmpty())
            assertTrue(visible().isEmpty())
            assertEquals(0,denied.get())
            rule.runOnIdle{offline.reset();first.accept(job,result,retry=true)}
            rule.waitUntil(15_000){first.photos[job.key]?.size==1 && first.loading[job.key]!=true}
            assertEquals(2,attempts.get())
            assertEquals(ref.digest,visible().single().image)
            rule.runOnIdle{first.reset()}
            assertTrue(visible().isEmpty())
        }finally{
            rule.runOnIdle{first.reset();offline.reset()}
            db.close()
            used.forEach{target.deleteSharedPreferences(it)}
            check(folder.canonicalFile.parentFile==parent.canonicalFile && folder.name==run)
            if(folder.exists())check(folder.deleteRecursively())
        }
    }
}
