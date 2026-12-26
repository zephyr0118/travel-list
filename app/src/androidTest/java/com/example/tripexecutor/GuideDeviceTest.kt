package com.example.tripexecutor

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.ui.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.*
import com.example.tripexecutor.provider.*
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.*

class GuideDeviceTest {
 @get:Rule val rule=createAndroidComposeRule<MainActivity>()
 @Test fun verify() {
  val inst=InstrumentationRegistry.getInstrumentation()
  Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("guide03")=="yes")
  val ctx=inst.targetContext
  check(ctx.packageName.endsWith(".debug") && android.os.Build.MODEL.contains("sdk",true))
  val vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
  val folder=File(ctx.cacheDir,"audit03").apply{mkdirs()}
  if(InstrumentationRegistry.getArguments().getString("fixture04")=="yes"){
   val id=runBlocking {
    val draft=GuideReader.read(File(ctx.cacheDir,"guide04.html").readBytes())
    vm.db.dao().imported(draft.guide.hash) ?: vm.db.installGuide(ctx,draft)
   }
   rule.runOnIdle{vm.choose(id)}
  }
  rule.waitUntil(15000){vm.book.value?.trip?.guideInfo!=null}
  val b=vm.book.value!!
  val g=b.trip.guide()!!
  check(b.route.size==54 && b.route.sumOf{it.beats().size}==162 && b.route.all{it.status==ItemStatus.PLANNED && it.purchased!=true && it.actualCostMinor==null})
  check(b.transfers().any{it.gap==20L})
  check(b.at(b.route.first())!!.toLocalDateTime().toString()=="2026-12-31T17:30")
  check(b.at(b.route.last())!!.plusMinutes(760).toLocalDateTime().toString()=="2027-01-04T05:50")
  val output=File(folder,"audit.tsv")
  output.writeText("index\tname\tkey\tlead\tgallery\tgeo\n")
  fun shot(label:String){
   rule.waitForIdle()
   Thread.sleep(320)
   val bitmap=inst.uiAutomation.takeScreenshot()
   File(folder,"$label.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
   bitmap.recycle()
  }
  for((i,s) in b.route.withIndex()){
   val city=b.day(s.dayId)?.primaryCity
   val photos=s.gallery(ctx,b.trip,city)
   check(photos.isNotEmpty()){"missing $i"}
   runBlocking{photos.forEach{check(Album.load(ctx,s.art(b.trip),true,it.uri)!=null)}}
   rule.runOnIdle{vm.locate(s,"详情")}
   rule.waitUntil(10000){rule.onAllNodesWithText(s.title).fetchSemanticsNodes().isNotEmpty()}
   shot("site-"+i.toString().padStart(2,'0'))
   output.appendText(listOf(i,s.title,s.visit()!!.img,photos[0].label,photos.joinToString(" / "){it.label},s.worldPoint(city)).joinToString("\t")+"\n")
   rule.runOnIdle{vm.back()}
  }
  runBlocking{
   val zip=vm.backups.exportAll()
   ZipFile(zip).use{z->g.assets.values.forEach{sha->check(z.getInputStream(z.getEntry("guide/$sha")).readBytes().fingerprint()==sha)}}
   val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
   try{
    val repo=TravelRepository(db,db.dao())
    val manager=BackupManager(ctx,repo,db,db.dao(),vm.settings)
    manager.restoreAll(zip,true)
    val id=db.dao().imported(g.hash)!!
    check(db.dao().getTrip(id)?.guide()==g)
    check(db.dao().getTripItems(id).sortedBy{it.id}.map{it.beats()}==b.items.sortedBy{it.id}.map{it.beats()})
    val bad=File(folder,"invalid.zip").apply{writeBytes(byteArrayOf(80,75,1))}
    check(runCatching{manager.restoreAll(bad,true)}.isFailure)
    check(db.dao().getTripItems(id).size==54)
    File(folder,"backup.txt").writeText("ZIP saved and restored into separate Room database. All source asset digests, guide metadata and steps match. Invalid ZIP refused.")
   }finally{db.close()}
  }
 }
}