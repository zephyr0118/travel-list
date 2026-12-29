package com.example.tripexecutor

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import java.io.File
import java.nio.file.Files
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator

/** Disposable, offline debug emulator only. Supports a synthetic album returned
 * by the real worker. Neither an account nor a transport is installed on disk. */
class Journey85DeviceTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    private val vm by lazy {rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}}
    private val cloud get()=vm.cloud
    private val field=CloudPlan::class.java.getDeclaredField("service").apply{isAccessible=true}
    private val master=KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
    private val requests=CopyOnWriteArrayList<String>()
    private val root by lazy {Files.createTempDirectory(context.cacheDir.toPath(),"private-85-").toFile()}
    private val cohort get()=InstrumentationRegistry.getArguments().getString("receipt85")?.takeIf{
        it.matches(Regex("A?[BGNSJMRXF]|Gnew|G90|blind[1-3]"))
    }
    private val evidence by lazy {
        val late=InstrumentationRegistry.getArguments().getString("impact85")=="yes"
        val stage=InstrumentationRegistry.getArguments().getString("visitRun")?.takeIf{
            it.matches(Regex("[A-Za-z0-9-]{1,30}"))
        }
        val batch=stage?.let{"visit-$it-"} ?: "rep85-"
        File(context.cacheDir,if(late)"impact85" else cohort?.let{batch+it} ?: "journey85").apply{mkdirs()}
    }
    private val id by lazy {coldRun?.let{UUID.nameUUIDFromBytes(("offline90-"+it).toByteArray()).toString()}
        ?: UUID.randomUUID().toString()}
    private var trip:String?=null
    private lateinit var job:CloudJob
    private lateinit var vault:CloudVault
    private lateinit var result:CloudResult

    @Before fun start(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("journey85")=="yes")
        check(context.packageName.endsWith(".debug") && Build.MODEL.contains("sdk",true))
        val app=vm
        rule.waitUntil(20_000){app.libraryReady && cloud.ready && !cloud.connected}
        check(field.get(cloud)==null && !cloud.authorized && cloud.history.isEmpty() && !vm.studio.configured)
        vault=testDisk()
        vault.persistIdentity(CloudIdentity(vault.ensureIdentity().client,"usr_"+"5".repeat(32),"6".repeat(64)))
    }

    private fun load(){
        val disk=testDisk()
        val next=disk.list().single()
        check(next.key==id && next.sameReceipt(job))
        val service=CloudSync(disk,CloudTransport{request,_->
            requests.add(request.method)
            error("no requests allowed")
        })
        val checked=runBlocking{service.read(next)}
        check(checked.brief.digest==result.brief.digest)
        rule.runOnIdle{
            field.set(cloud,service)
            cloud.publish(id,next)
            cloud.selected=id
            cloud.resources.accept(next,checked)
        }
        vault=disk
        job=next
        rule.waitUntil(15_000){cloud.resources.expected.containsKey(id)}
    }
    private fun display(wire:JsonObject,album:JsonObject?=null,allowArt:Boolean=album!=null){
        val base=CloudJob(id,UUID.randomUUID().toString(),"只读演练",System.currentTimeMillis(),
            version=wire.cloudLong("version")!!.toInt(),remote="pln_"+"5".repeat(32),approved=true,
            search=true,routes=true,allowArt=allowArt,status="completed",hasResult=true)
        result=base.decodeResult(wire)
        checkNotNull(result.draft){"expected editable draft"}
        if(cohort!=null)prepareMedia(result.bundle(base))
        val serial=album?.cloudLong("serial") ?: 0L
        job=base.copy(resultVersion=base.version,resultStatus="completed",brief=result.brief,
            resultStamp=result.brief.digest.take(16),albumState=if(album!=null)"done" else "",albumSerial=serial)
        vault.stageResult(job,wire)
        if(album!=null){
            job=job.copy(albumSaved=serial)
            // Replay the existing credited QA receipt via the separate image
            // format used by full albums. Exercise real encrypted JPEG storage.
            val packet=JsonObject(album+("id" to JsonPrimitive(job.remote)))
            if(cohort!=null)prepareMedia(result.bundle(job,result.albumContent(job,packet)))
            val entries=packet.cloudList("entries").map { raw->
                val entry=raw.jsonObject
                val hash=entry.cloudString("sha256")
                if(hash==null || entry.cloudString("kind")!="illustration")entry else {
                    vault.keepImage(job,hash,JsonObject(entry+packet.filterKeys{it in setOf("id","version","digest")}))
                    JsonObject(entry-"content"+("separate" to JsonPrimitive(true)))
                }
            }
            vault.keepAlbum(job,JsonObject(packet+("entries" to JsonArray(entries))))
        }
        load()
        rule.runOnIdle{
            cloud.detail=result
            vm.go("规划进度",true)
        }
        tag("cloud:tab-guide").assertIsDisplayed()
    }
    private fun adopt(fromReaderDay:Int?=null,checkPreview:()->Unit={}):Book{
        if (fromReaderDay==null) rule.runOnIdle{cloud.preview(job)}
        else node(hasText("编辑草稿") or hasContentDescription("编辑草稿")).performClick()
        tag("draft-stops").assertIsDisplayed()
        if (fromReaderDay!=null) check(vm.studio.cloudDay==fromReaderDay-1)
        shot("draft")
        checkPreview()
        node(hasText("保存行程")).assertIsEnabled().performClick()
        rule.waitUntil(28_000){vm.screen=="日程" && cloud.get(id)?.adopted!=null && !vm.saving}
        job=checkNotNull(cloud.get(id))
        val saved=checkNotNull(job.resourceTrip)
        trip=saved
        rule.waitUntil(15_000){vm.book.value?.trip?.id==saved && cloud.resources.expected.containsKey(id)}
        return runBlocking{vm.store.read(saved)}
    }
    private fun reopen(){
        rule.runOnIdle{cloud.resources.reset()}
        load()
        check(requests.isEmpty())
    }
    private fun node(matcher:SemanticsMatcher):SemanticsNodeInteraction{
        val all=rule.onAllNodes(matcher)
        rule.waitUntil(10_000){all.fetchSemanticsNodes().isNotEmpty()}
        return all.onFirst()
    }
    private fun tag(key:String)=node(hasTestTag(key))
    private fun shot(name:String){
        rule.waitForIdle()
        SystemClock.sleep(380)
        val image=checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try{File(evidence,name+".png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}}
        finally{image.recycle()}
    }
    private fun reach(matcher:SemanticsMatcher){
        tag("cloud:detail").performScrollToNode(matcher)
        node(matcher).assertIsDisplayed()
    }
    private fun read(name:String)=Json.parseToJsonElement(File(context.cacheDir,"along70/"+name+".json").readText()).jsonObject

    @After fun clear(){
        if(!::vault.isInitialized || keepOffline)return
        rule.runOnIdle{
            cloud.clearDraft()
            vm.draft=null
            vm.go("旅行",true)
            cloud.resources.drop(id)
            cloud.publish(id,null)
            cloud.selected=null
            field.set(cloud,null)
        }
        if(::job.isInitialized){
            val saved=trip
            runBlocking{
                if(saved!=null){
                    val record=vm.db.dao().getDraft(job.marker())
                    check(record!=null && Json.parseToJsonElement(record.structuredJson).jsonObject.cloudString("tripId")==saved)
                    if(coldRun!=null)OfflinePins.release(context,saved)
                    vm.repo.deleteTrip(vm.store.read(saved).trip)
                    vm.db.dao().deleteDraft(record)
                }
            }
            vault.discard(job)
            check(vault.album(job)==null)
        }
        if(coldRun!=null){
            val own=File(coldDirectory,"travel-cloud/"+CloudVault.owner("offline90-"+coldRun))
            own.listFiles().orEmpty().filter{it.isFile}.forEach{it.delete()}
            own.delete();own.parentFile?.delete();coldDirectory.delete()
        }
        root.listFiles().orEmpty().filter{it.isFile}.forEach{it.delete()}
        root.delete()
        check(requests.isEmpty() || coldRun!=null && requests.all{it=="GET"}){requests.size.toString()+" unexpected calls"}
    }

    private fun checkLegs(list:String,stage:String,ids:List<String>){
        val labels=listOf("步行" to 8, "打车" to 18, "公交" to 21, "地铁" to 16, "公交转地铁" to 40)
        check(ids.size==labels.size)
        ids.forEachIndexed{index,leg->
            val (mode,minutes)=labels[index]
            val row=hasTestTag("leg:"+leg)
            tag(list).performScrollToNode(row)
            val item=node(row)
            if(!item.isDisplayed())item.performScrollTo()
            val summary=hasText(mode,substring=true) and hasText("约 "+minutes+" 分钟",substring=true)
            try{
                item.assertIsDisplayed().assertHasClickAction().assert(summary)
                item.assert(!hasText("可用间隔",substring=true))
            }catch(e:AssertionError){shot(stage+"-failed-"+index);throw e}
            if(index in listOf(0,2,4))shot(stage+"-"+index)
            if(index==0 && stage=="saved"){
                item.performClick()
                node(hasText("交通信息")).assertIsDisplayed()
                shot("saved-walk-panel")
                Espresso.pressBack()
                rule.waitForIdle()
                item.assert(summary)
            }
        }
        check(requests.isEmpty())
    }

    private fun prepareMedia(bundle:ResourceBundle){
        // Use the release JPEG verifier, with permission confined to this
        // temporary context. The app itself stays offline throughout.
        check(!context.publicInfoEnabled())
        val sandbox="offline-85-"+id
        val ctx=object:ContextWrapper(context){
            override fun getSharedPreferences(name:String,mode:Int):SharedPreferences=
                super.getSharedPreferences(if(name=="layers04")sandbox else name,mode)
        }
        try{
            check(ctx.getSharedPreferences("layers04",0).edit().putBoolean("research",true).commit())
            for(item in bundle.photos){
                val img=item.photo
                val bytes=File(context.cacheDir,"along70/"+img.image+".jpg").readBytes()
                runBlocking{PhotoCache.accept(ctx,img,bytes,publicWrites.generation())}
                check(img.available(context,true) && !context.publicInfoEnabled())
            }
        }finally{context.deleteSharedPreferences(sandbox)}
    }

    private fun audit(message:String)=File(evidence,"counts.tsv").appendText(message+"\n")
    private fun waitMedia(){
        rule.waitUntil(30_000){cloud.resources.loading[id]!=true && cloud.resources.expected.containsKey(id)}
        val photos=cloud.resources.photos[id].orEmpty()
        check(photos.size==cloud.resources.expected[id])
        check(photos.none{it.uri.isIllustration() || it.shareCredit.isNullOrBlank()})
    }

    private fun verifyReceipts(stage:String,book:Book){
        var good=0
        var assigned=0
        for(row in book.route){
            val before=book.departureFor(row) ?: continue
            val link=cloud.resources.measured(before,row,book) ?: continue
            val proof=checkNotNull(link.proof)
            check(proof.seconds in 1..864000 && (proof.seconds+59)/60==link.line.durationMinutes)
            val timing=book.legTiming(before,row,link.line.durationMinutes)
            val summary=timing.caption(book.connectionView(before,row,link.key.mode,link.line.distanceMeters,
                link.line.durationMinutes),true,before,row,proof,link.line.checkedAt,proof.expired(System.currentTimeMillis()))
            check("可用间隔" !in summary)
            if(book.plannedApproach(row)!=null)assigned++
            audit("leg\t"+stage+"\t"+row.title+"\t"+summary+"\t"+link.line.durationMinutes+"\t"+book.plannedApproach(row))
            good++
        }
        val expected=result.plan.cloudRows().count{(it["route"] as? JsonObject)?.cloudString("status")=="routed"}
        audit("roads\t"+stage+"\t"+good+"\t"+expected+"\t"+assigned)
    }

    @Test fun departureChecksStayOnAdoptedReceipt(){
        Assume.assumeTrue(cohort!=null)
        display(read("case-"+cohort))
        val saved=adopt()
        val time=System.currentTimeMillis()
        val review=job.grant(saved,result,false,time)
        val calls=mutableListOf<String>()
        val sync=CloudSync(vault,CloudTransport{request,_->
            calls+=request.path
            check(request.path=="/plans/"+job.remote+"/preflight")
            check(request.body!!.size<256)
            buildJsonObject{
                put("state","active");put("next",time/1000+120);put("pending",2)
                put("digest",job.brief!!.digest);put("version",job.version);put("grant",review.grant)
                put("expires",time/1000+3600);put("facts",JsonArray(emptyList()))
            }
        })
        val next=runBlocking{review.decode(sync.checkDeparture(review),time)}!!
        check(next.available(saved,time) && calls.size==1)
        vault.departures(listOf(next))
        val resumed=CloudVault.at(root,master).departures().single()
        check(resumed==next && resumed.matches(job))
        val moved=saved.copy(days=saved.days.map{it.copy(date="2030-01-20")})
        check(!resumed.available(moved,time))
        rule.runOnIdle{vm.go("清单",true)}
        node(hasText("行前复核")).performClick()
        tag("departure:panel").assertIsDisplayed()
        shot("departure")
        node(hasText("完成") and hasClickAction()).performClick()
        rule.runOnIdle{vm.locate(saved.route.first(),"跟走")}
        tag("onroad:day").performScrollTo().performClick()
        shot("load")
        check(requests.isEmpty())
        check(runBlocking{vm.store.read(saved.trip.id)}==saved)
        audit("receipt\tverified\t"+resumed.stops.size+"\t"+calls.size)
    }

    /** Local acknowledgement is a dated checklist item, never a purchase. */
    @Test fun showAdoptedReview(){
        Assume.assumeTrue(cohort=="G90")
        display(read("case-G90"))
        waitMedia()
        val adopted=adopt()
        val tripId=adopted.trip.id
        val first=adopted.days.single{it.dayIndex==1}
        val visit=adopted.on(first.id).single{"逢简水乡" in it.title}
        val note="需预约，未预约成功"
        // Keep this replay repeatable after the original receipt dates pass.
        // Only the synthetic Room copy may be dated; never alter the wire.
        val today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"))
        val start=maxOf(java.time.LocalDate.parse(first.date),today.plusDays(1))
        fun readBook()=runBlocking{vm.store.read(tripId)}
        fun applyTo(book:Book,ops:List<Op>){
            runBlocking{vm.store.commit(book,book.propose(ops,false),false)}
        }
        val calendar=if(start.toString()==first.date)emptyList() else
            adopted.expandDates(listOf(Op("trip",tripId,mapOf("startDate" to start.toString()))))
        applyTo(adopted,calendar+Op("stop",visit.id,mapOf("bookingNote" to note)))
        val base=readBook()
        val train=base.route.single{it.purchased==true}
        check(train.fixedLevel==FixedLevel.HARD && train.startLocalTime=="18:30" && train.gate==45)
        fun tasks(book:Book)=book.preparations(java.time.Instant.now())
        val pending=tasks(base).filter{it.section==PrepSection.ACTION}
        val task=pending.single{it.item.id==visit.id}
        val label=checkNotNull(task.label)
        check(task.detail==note && task.item.protected() && task.item.purchased!=true && task.check==null)
        check(tasks(base).any{it.item==train && it.section==PrepSection.DONE})
        val inside=hasAnyAncestor(hasTestTag("departure:panel"))
        fun open(book:Book){
            rule.waitUntil(12_000){vm.book.value?.let{it.days==book.days && it.route==book.route && it.checks==book.checks}==true}
            rule.runOnIdle{vm.go("清单",true)}
            node(hasText("行前复核")).performClick()
            tag("departure:panel").assertIsDisplayed()
        }
        fun close(){
            node(inside and hasText("完成") and hasClickAction()).performClick()
            rule.waitUntil(8_000){rule.onAllNodes(hasTestTag("departure:panel")).fetchSemanticsNodes().isEmpty()}
        }
        fun showTask(){
            node(inside and hasText("需我操作")).assertIsDisplayed()
            node(inside and hasText(visit.title) and hasText(note)).performScrollTo().assertIsDisplayed()
        }
        open(base)
        showTask()
        shot("01-unconfirmed")
        val ticks=rule.onAllNodes(inside and hasText("标为已核对") and hasClickAction())
        check(ticks.fetchSemanticsNodes().size==pending.size)
        ticks[pending.indexOf(task)].performScrollTo().assertIsEnabled().performClick()
        rule.waitUntil(12_000){!vm.saving && vm.book.value?.checks?.any{it.text==label && it.checked}==true}
        val marked=readBook()
        val tick=marked.checks.single{it.text==label && it.checked}
        check(marked.route==base.route && marked.checks.size==base.checks.size+1)
        check(tasks(marked).single{it.item.id==visit.id && it.section==PrepSection.DONE}.check==tick)
        close()
        reopen()
        open(marked)
        node(inside and hasText("已解决 · ",substring=true) and hasClickAction()).performScrollTo().performClick()
        node(inside and hasText(visit.title) and hasText("已在清单核对")).performScrollTo().assertIsDisplayed()
        node(inside and hasText(train.title) and hasText("已有购票或预订记录")).performScrollTo().assertIsDisplayed()
        shot("02-checked")
        close()
        // Change only day one. The locked return on day two is not retimed.
        val moved=start.minusDays(1).toString()
        applyTo(marked,listOf(Op("trip",tripId,mapOf("startDate" to moved)),Op("day",first.id,mapOf("date" to moved))))
        val revised=readBook()
        val todo=tasks(revised).single{it.item.id==visit.id && it.section==PrepSection.ACTION}
        check(todo.label!=label && todo.check==null && revised.checks==marked.checks)
        check(revised.stop(train.id)==train && revised.day(train.dayId)==marked.day(train.dayId))
        open(revised)
        showTask()
        shot("03-new-date")
        close()
        runBlocking{vm.store.undo(tripId)}
        val restored=readBook()
        check(restored.days==marked.days && restored.stop(train.id)==train && restored.checks==marked.checks)
        check(tasks(restored).single{it.item.id==visit.id && it.section==PrepSection.DONE}.check==tick)
        check(requests.isEmpty() && !cloud.connected)
        audit("brief\tunconfirmed=true\tchecked=1\tpurchaseUnchanged=true\tnewDatePending=true\toldCheckRetained=true\tundo=true\tlocked=18:30\trequests=0")
    }

    @Test fun independentSiteGuidesAfterAdoption(){
        Assume.assumeTrue(cohort!=null)
        display(read("case-"+cohort))
        waitMedia()
        shot("visit-lead")
        val known=cohort in listOf("N","B","G","X")
        fun exists(key:String)=rule.onAllNodes(hasTestTag(key)).fetchSemanticsNodes().isNotEmpty()
        fun back(key:String){
            Espresso.pressBack()
            rule.waitUntil(6000){!exists(key)}
        }
        if(known || exists("visit:day")){
            tag("visit:day").performScrollTo().performClick()
            tag("visit:sheet").assertIsDisplayed()
            shot("visit-today")
            if(cohort=="J"){
                check(exists("visit:step-2"))
                node(hasText("13:55",substring=true)).assertExists()
            }
            if (cohort=="G"){
                tag("visit:layer-PATH").performScrollTo().performClick()
                tag("visit:node-0").assertExists()
                shot("visit-path")
                tag("visit:node-0").performScrollTo().performClick()
                tag("visit:full").assertIsDisplayed()
                shot("visit-path-map")
                back("visit:full")
                tag("visit:layer-SERVICE").performScrollTo().performClick()
                tag("visit:node-0").assertExists()
                shot("visit-service")
                tag("visit:layer-PLAN").performScrollTo().performClick()
            }
            if(exists("visit:site-1")){
                tag("visit:site-1").performClick()
                tag("visit:site-1").assertIsSelected()
                shot("visit-second")
            }
            back("visit:sheet")
        }
        if(cohort in listOf("N","G","J")){
            tag("cloud:lead-day-2").performScrollTo().performClick()
            tag("cloud:tab-map").performClick()
            tag("cloud:map-day-2").assertIsSelected()
            tag("cloud:tab-guide").performClick()
            tag("cloud:lead-day-2").assertIsSelected()
            shot("visit-lead-d2")
            tag("visit:day").performScrollTo().performClick()
            tag("visit:sheet").assertIsDisplayed()
            shot("visit-today-d2")
            back("visit:sheet")
        }
        val saved=adopt(if (cohort in listOf("N","G","J")) 2 else 1)
        tag("journey-stream").assertIsDisplayed()
        reopen()
        waitMedia()
        shot("visit-adopted")
        if(known){
            val place=saved.route.first{it.type==ItemType.SIGHTSEEING}
            val match=hasTestTag("station:"+place.id)
            tag("journey-stream").performScrollToNode(match)
            node(hasAnyAncestor(match) and hasText(place.title,substring=true) and hasClickAction()).performClick()
            tag("guide-scroll").performScrollToIndex(0)
            val entrance=tag("visit:link-"+place.id)
            entrance.performScrollTo().performClick()
            tag("visit:sheet").assertIsDisplayed()
            shot("visit-from-station")
            back("visit:sheet")
            node(hasContentDescription("关闭详情")).performClick()
            tag("journey-stream").assertIsDisplayed()
        }
        for((i,s) in saved.route.filter{it.type==ItemType.SIGHTSEEING || it.type==ItemType.ACTIVITY}.withIndex()){
            rule.runOnIdle{vm.locate(s,"详情")}
            tag("guide-scroll").performScrollToIndex(0)
            rule.waitForIdle()
            SystemClock.sleep(500)
            check(vm.focus==s.id)
            shot("visit-"+i)
            if(i==0 && cohort=="N"){
                // Select the labelled stop in the compact map before opening
                // the same park's full walkthrough.
                val pin=rule.onNodeWithTag("sight:pin-1",useUnmergedTree=true)
                pin.performTouchInput{click()}
                tag("visit:full").assertIsDisplayed()
                tag("visit:point-1").assertIsSelected()
                shot("visit-selected-gate")
                back("visit:full")
            }
            val link="visit:link-"+s.id
            if(known || exists(link)){
                tag(link).performScrollTo().performClick()
                tag("visit:sheet").assertIsDisplayed()
                shot("visit-"+i+"-inside")
                if(exists("visit:map")){
                    val step=(0..6).map{"visit:step-"+it}.firstOrNull{key->
                        rule.onAllNodes(hasTestTag(key) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()}
                    tag(step ?: "visit:map").performScrollTo().performClick()
                    tag("visit:full").assertIsDisplayed()
                    shot("visit-"+i+"-map")
                    if(i==0 && cohort=="N"){
                        tag("visit:full").performTouchInput{swipe(center,center.copy(x=width*.23f),400)}
                        tag("visit:reset").performClick()
                        tag("visit:pin-3").performTouchInput{click()}
                        tag("visit:point-3").assertIsSelected()
                        tag("visit:points").performScrollToIndex(0)
                    }
                    if(exists("visit:point-1")){
                        tag("visit:point-1").performClick()
                        tag("visit:point-1").assertIsSelected()
                        if(i==0)shot("visit-"+i+"-pin")
                    }
                    back("visit:full")
                    tag("visit:body").assertIsDisplayed()
                }
                if(i==0 && cohort=="N"){
                    tag("visit:time").performScrollTo().performClick()
                    tag("visit:minutes").performTextReplacement("40")
                    tag("visit:reserve").performTextReplacement("10")
                    tag("visit:exit").performTextReplacement("博爱坊")
                    tag("visit:pace-LONG").performClick()
                    tag("visit:pace-CORE").performClick()
                    shot("visit-window-40")
                    node(hasText("查看走法")).performClick()
                    tag("visit:time").assertExists()
                    tag("visit:done-0").performScrollTo().performClick()
                    tag("visit:time").performScrollTo()
                    tag("visit:done-0").assertExists()
                    rule.onNodeWithTag("visit:done-1").assertDoesNotExist()
                    shot("visit-window-check")
                    tag("visit:time").performClick()
                    node(hasText("恢复全部")).performClick()
                    tag("visit:done-0").performScrollTo().assert(hasAnyDescendant(hasText("已看过")) or hasText("已看过"))
                    tag("visit:done-0").performClick()
                }
                if(exists("visit:short")){
                    tag("visit:short").performScrollTo().performClick()
                    node(hasText("全部看点")).assertIsDisplayed()
                    tag("visit:short").performClick()
                }
                val last=(0..12).map{"visit:step-"+it}.lastOrNull{exists(it)}
                if(last!=null){
                    tag(last).performScrollTo()
                    shot("visit-"+i+"-order")
                }
                back("visit:sheet")
                tag(link).assertIsDisplayed()
            }
            rule.runOnIdle{vm.go("日程",true)}
            rule.waitForIdle()
        }
        check(requests.isEmpty() && !context.publicInfoEnabled())
        check(runBlocking{vm.store.read(saved.trip.id)}.route==saved.route)
    }

    @Test fun answerPlanningQuestionsWithoutReplanning(){
        val demo=CloudJob(id,UUID.randomUUID().toString(),"周末去海边，喜欢坐船，不要太赶。",
            System.currentTimeMillis(),remote="pln_"+"5".repeat(32),version=1,status="waiting",
            error="clarify",progress="""请补充 **出发城市和返程到达城市**，再确认以下两点：
1. **往返**：从哪个城市出发？返程要回到哪个城市？
2. **交通**：坐船上岛，岛内坐公交，可以接受吗？
3. **时间安排**：是否接受以下安排？
| 日期 | 行程 |
|---|---|
| 周六 | 坐船上岛，沿海岸散步 |
| 周日 | 逛渔村，午饭后返程 |""")
        rule.runOnIdle{cloud.publish(id,demo);cloud.selected=id;vm.go("规划进度",true)}
        fun hit(name:String)=tag(name).performScrollTo().performClick()
        fun next()=hit("questions:next")
        tag("questions:panel").assertIsDisplayed()
        tag("cloud:supplement").performTextInput("厦门")
        Espresso.closeSoftKeyboard()
        shot("question-place")
        next()
        hit("questions:choice-0")
        next()
        hit("questions:choice-0")
        shot("question-choice")
        next()
        hit("questions:choice-0")
        tag("questions:days").assertIsDisplayed()
        shot("question-days")
        next()
        tag("questions:revise-0").performScrollTo().assertIsDisplayed()
        shot("question-review")
        hit("questions:revise-1")
        tag("cloud:supplement").performTextInput("泉州")
        Espresso.closeSoftKeyboard()
        hit("questions:manual")
        tag("cloud:supplement").performTextInput("两天都在市区")
        Espresso.closeSoftKeyboard()
        hit("questions:manual")
        tag("cloud:supplement").assertTextContains("泉州")
        check(requests.isEmpty() && cloud.get(id)?.command==null)
    }

    @Test fun newVisitOutsideTheCatalogueSurvivesPreviewAndReopen(){
        val plan=Json.parseToJsonElement("""
            {"tripName":"江畔游览","timezone":"Asia/Shanghai","currency":"CNY",
             "days":[{"dayIndex":1,"city":"试验城","items":[
              {"id":"vessel","title":"石湾船艺馆","type":"SIGHTSEEING","startTime":"09:00",
               "durationMinutes":55,"notes":"闭馆前归还讲解器，随后到码头集合。",
               "visitSteps":[["木船展厅","先看完整船体，再从船尾观察舵与篙。"],
                   ["工具长廊","找出前一厅用到的工具，对照说明看木板如何拼接。"],
                   ["临河窗边","从窗前认出停泊的船，和入口的旧照片做比较。"]]}]}]}
        """.trimIndent()).jsonObject
        display(buildJsonObject {
            put("plan",plan);put("digest",plan.planDigest());put("complete",true);put("version",1)
            put("guide","上午从船艺馆开始，先看船体，再读工具，最后看河道。")
        })
        tag("visit:day").performScrollTo().performClick()
        tag("visit:step-1").assertExists()
        Espresso.pressBack()
        rule.waitForIdle()
        val saved=adopt {
            val p=hasTestTag("visit:link-station-1-0") or hasTestTag("visit:link-0")
            tag("draft-stops").performScrollToNode(p)
            node(p).performClick()
            tag("visit:step-2").assertExists()
            Espresso.pressBack()
            rule.waitForIdle()
        }
        reopen()
        val only=saved.route.single()
        check(only.latitude==null && only.editedSteps==null && only.visitNotes()?.tips?.size==3)
        rule.runOnIdle{vm.locate(only,"详情")}
        tag("visit:link-"+only.id).performScrollTo().performClick()
        tag("visit:sheet").assertIsDisplayed()
        node(hasText("AI 游览建议")).assertExists()
        tag("visit:step-0").assertHasNoClickAction()
        rule.onNodeWithTag("visit:map").assertDoesNotExist()
        shot("visit-unlisted")
        check(requests.isEmpty() && !context.publicInfoEnabled())
    }

    @Test fun offlineCohortUsesLicensedPixelsAndTheSameRoads(){
        Assume.assumeTrue(cohort!=null)
        File(evidence,"counts.tsv").writeText("")
        display(read("case-"+cohort))
        waitMedia()
        val book=checkNotNull(result.draft).cloudMap("ALONG")
        val original=result.plan.cloudRows()
        val attachments=original.filter{it.cloudList("photos").isNotEmpty()}.associateBy{it.visitStamp()}
        audit("packet\t"+original.size+"\t"+attachments.size+"\t"+cloud.resources.photos[id].orEmpty().size)
        verifyReceipts("map",book)
        shot("cover")
        val cover=rule.onAllNodes(hasTestTag("cloud:cover")).fetchSemanticsNodes().isNotEmpty()
        audit("cover\t"+cover)
        if(cover){
            tag("cloud:cover").performClick()
            tag("viewer-photo-0").assertIsDisplayed()
            shot("source")
            Espresso.pressBack()
            rule.waitForIdle()
        }
        tag("cloud:route-lead").performClick()
        for(day in book.days){
            val linked=book.on(day.id).filter{it.stationSources()?.cloudVisit in attachments}
            if(linked.isEmpty())continue
            tag("cloud:detail").performScrollToIndex(0)
            rule.waitForIdle()
            val selector=tag("cloud:map-day-"+day.dayIndex)
            selector.performScrollTo().assertIsDisplayed().performClick()
            selector.assertIsSelected()
            rule.waitForIdle()
            shot("map-"+day.dayIndex)
            for(stop in linked){
                val ticket=stop.stationView(null,day=day,defaultZoneId=book.trip.defaultTimezoneId).face==StopFace.TICKET
                if(ticket){audit("ticket\t"+stop.title);continue}
                val matcher=hasTestTag("station-image:"+stop.id)
                val widgets=rule.onAllNodes(matcher,useUnmergedTree=true)
                if(widgets.fetchSemanticsNodes().isEmpty())SystemClock.sleep(700)
                val visible=widgets.fetchSemanticsNodes().isNotEmpty()
                if(visible){
                    widgets.onFirst().performScrollTo().assertIsDisplayed()
                    shot("cell-"+stop.id)
                }
                audit("cell\t"+stop.title+"\t"+visible)
            }
        }
        val initialIssues=book.issues()
        val saved=adopt{
            if(cohort=="X" && initialIssues.isNotEmpty()){
                // Preserve the unedited packet. The 42-minute street route
                // cannot fit a 40-minute gap. Edit this visit, not the map.
                check(initialIssues.any{"缺 2 分钟" in it})
                node(hasText("接驳至少缺 2 分钟")).performClick()
                node(hasText("已知时长至少缺 2 分钟",substring=true)).assertIsDisplayed()
                shot("02-conflict")
                node(hasText("调整到达时间")).performClick()
                node(hasText("15:15") and hasSetTextAction()).performTextReplacement("15:30")
                node(hasText("75") and hasSetTextAction()).performTextReplacement("60")
                node(hasText("完成")).performClick()
                rule.waitUntil(8_000){vm.draft?.days?.first()?.items?.last()?.startTime=="15:30"}
                check(checkNotNull(vm.draft).cloudMap("ALONG").issues().isEmpty())
                shot("03-corrected")
                audit("userEdit\tarrival 15:15→15:30\tstay 75→60\tfixed end 16:30\trequests="+requests.size)
            }
        }
        waitMedia()
        verifyReceipts("saved",saved)
        if(cohort=="X" && initialIssues.isNotEmpty()){
            check(saved.issues().isEmpty() && saved.route.last().startLocalTime=="15:30")
            check(saved.route.last().durationMinutes==60 && saved.route.first().durationMinutes==95)
            check(saved.clockFor(saved.route.last())?.streetOnly==true)
            check(saved.usableGap(saved.route.first(),saved.route.last(),OffsetDateTime.now().toInstant())==null)
            check(requests.isEmpty())
        }
        fun accepted(stage:String){
            for(row in saved.route){
                val visit=row.stationSources()?.cloudVisit
                val origin=attachments[visit] ?: continue
                val town=saved.day(row.dayId)?.primaryCity
                val credits=runBlocking{row.loadGallery(context,saved.trip,town)}.filter{it.specific}
                val refs=origin.cloudList("photos").map{it.jsonObject.cloudString("sourceUrl")}.toSet()
                val count=credits.count{p->refs.any{ref->ref!=null && (ref==p.source || ref in p.shareCredit.orEmpty())}}
                audit(stage+"\t"+row.title+"\t"+count+"\t"+credits.size+"\t"+row.type)
                if(row.title in setOf("美龄宫","逢简水乡") && origin.cloudList("photos").any{
                        it.jsonObject.cloudList("cropHints").size==6}){
                    check(count==refs.size){"配图丢失 "+row.title+" "+count+"/"+refs.size}
                    if(stage=="reopened"){
                        rule.runOnIdle{vm.locate(row,"详情")}
                        rule.waitUntil(8000){vm.screen=="详情"}
                        shot("gallery-"+if(row.title=="美龄宫")"villa" else "village")
                        rule.runOnIdle{vm.go("日程",true)}
                        rule.waitForIdle()
                    }
                }
            }
        }
        accepted("adopted")
        shot("adopted")
        reopen()
        waitMedia()
        verifyReceipts("reopen",saved)
        accepted("reopened")
        shot("reopened")
        check(requests.isEmpty() && !context.publicInfoEnabled())
    }

    /** Real synthetic two-day receipt. The user adds a ticket; no purchase
     * or external reminder is made by this test. The photograph is delivered
     * separately after adoption, while the device is still offline. */

    private val coldRun get()=InstrumentationRegistry.getArguments().getString("offline90")?.takeIf{
        it.matches(Regex("[a-z0-9-]{1,30}")) && cohort=="G90"
    }
    private val coldDirectory by lazy {File(context.cacheDir,"flight90-"+checkNotNull(coldRun))}
    private val coldContext by lazy {
        object:ContextWrapper(context){
            override fun getNoBackupFilesDir()=coldDirectory
        }
    }
    private fun testDisk():CloudVault=if(coldRun==null)CloudVault.at(root,master)
        else CloudVault.create(coldContext,CloudVault.owner("offline90-"+coldRun))
    private var keepOffline=false
    private fun openOffline(saved:Book){
        val d=saved.days.single{it.dayIndex==2}
        rule.runOnIdle{vm.select(d.id);vm.go("清单",true)}
        node(hasText("旅行离线包")).performScrollTo().performClick()
        tag("offline:days").assertIsDisplayed()
        node(hasText("第 2 天")).performClick()
        tag("offline:last").assertIsDisplayed()
        node(hasText("18:30",substring=true)).assertIsDisplayed()
        node(hasText("南站北路",substring=true)).assertIsDisplayed()
        node(hasText("15:55",substring=true)).assertIsDisplayed()
    }
    @Test fun noRoomOffersAConditionalWindowWithoutMovingTheTrain(){
        val date="2027-01-10"
        val key=runBlocking{vm.repo.createTrip("园林与归程",date,date,"Asia/Shanghai")}
        try{
            val before=runBlocking{
                val day=vm.repo.addDay(key,"佛山市",date,"Asia/Shanghai")
                val park=ItemEntity(UUID.randomUUID().toString(),key,day,PoolState.SCHEDULED,
                    ItemType.SIGHTSEEING,"园林",startLocalTime="09:00",durationMinutes=60,
                    sortOrder=1,status=ItemStatus.ACTIVE,createdAt="",updatedAt="")
                val shop=park.copy(id=UUID.randomUUID().toString(),title="步行街",type=ItemType.SHOPPING,
                    startLocalTime="10:30",durationMinutes=50,minDurationMinutes=50,approach=10,extraMinutes=5,
                    priority=Priority.OPTIONAL,sortOrder=2,status=ItemStatus.PLANNED)
                val train=park.copy(id=UUID.randomUUID().toString(),title="返程",type=ItemType.TRANSIT,
                    boarding="广州南站",dropoff="长沙南站",startLocalTime="12:25",durationMinutes=30,
                    purchased=true,gate=45,approach=20,sortOrder=3,status=ItemStatus.PLANNED)
                listOf(park,shop,train).forEach{vm.repo.saveItem(it)}
                vm.repo.setTripStatus(key,TripStatus.IN_PROGRESS)
                vm.store.read(key)
            }
            val first=checkNotNull(before.current)
            rule.runOnIdle{vm.choose(key);vm.locate(first,"跟走")}
            rule.waitUntil(10_000){vm.book.value==before}
            node(hasText("晚了30分钟")).performScrollTo().performClick()
            rule.waitUntil(10_000){vm.screen=="改计划"}
            node(hasText("还差 15 分钟",substring=true)).assertIsDisplayed()
            node(hasText("步行街 → 广州南站 最多 5 分钟",substring=true)).assertIsDisplayed()
            shot("01-gate-limit")
            node(hasText("60 分")).performScrollTo().performClick()
            node(hasText("还差 45 分钟",substring=true)).assertIsDisplayed()
            node(hasText("园林 → 广州南站 最多 40 分钟",substring=true)).assertIsDisplayed()
            shot("02-pool-limit")
            node(hasText("将「步行街」移到待安排")).performClick()
            rule.waitUntil(10_000){vm.screen=="助手" && "最多 40 分钟" in vm.studio.input}
            check(vm.scope=="当天" && vm.assistantTarget==first.id && !vm.studio.busy)
            check(!cloud.connected && requests.isEmpty() && vm.review==null)
            check(runBlocking{vm.store.read(key)}==before)
            audit("noRoom\tshort=15/45\tbudget=5/40\tchanges=0\trequests=0")
        }finally{
            rule.runOnIdle{if(vm.screen=="助手")vm.back();vm.go("旅行",true)}
            runBlocking{vm.repo.deleteTrip(vm.store.read(key).trip)}
        }
    }

    @Test fun creditedFillAndMeasuredWalks(){
        Assume.assumeTrue(cohort=="G90")
        display(read("case-G90"),read("album-G90"),allowArt=false)
        waitMedia()
        fun verifyAlbum(){
            val extra=checkNotNull(cloud.resources.supplements[id])
            audit("cached\t"+listOf(extra.pictures.size,extra.missingPhotos.size,extra.cacheEligible,
                extra.dispatched,cloud.resources.expected[id]).joinToString("\t"))
            check(!job.allowArt && extra.dispatched==0 && extra.art.isEmpty() && !extra.cacheEligible)
            check(extra.pictures.size==3 && extra.missingPhotos.size==4)
            val (sights,others)=extra.missingPhotos.partition{it.sight}
            check(sights.map{it.title}.toSet()==setOf("华盖山栈道","金榜上街"))
            check(others.size==2 && others.any{"酒店" in it.title} && others.any{"民信老铺" in it.title})
        }
        verifyAlbum()
        tag("cloud:tab-map").performClick()
        reach(hasText("查看缺图原因"))
        node(hasText("查看缺图原因")).performScrollTo().performClick()
        node(hasText("景点 · 2 处")).performScrollTo().assertIsDisplayed()
        node(hasText("其他地点 · 仅查实景")).performScrollTo().assertIsDisplayed()
        node(hasText("华盖山栈道 · 暂无可核实且可使用的实景")).performScrollTo()
        shot("01-reasons")
        val saved=adopt()
        waitMedia()
        reopen()
        waitMedia()
        verifyAlbum()
        fun verifyWalk(day:Int,index:Int,source:String,whenAt:String,meters:Int,minutes:Int){
            val stops=saved.on(saved.days.single{it.dayIndex==day}.id)
            val link=checkNotNull(cloud.resources.segment(saved,stops[index-1],stops[index])?.view?.link)
            val packet=read(source)
            val at=OffsetDateTime.parse(whenAt)
            val walk=checkNotNull(link.decode(job,packet,"步行",SegmentWindow(at))){"walk missing "+source}
            check(walk.line.distanceMeters==meters && walk.line.durationMinutes==minutes)
            check(walk.frontage.isNotEmpty() && walk.limit!=null && walk.approximate)
            check(link.decode(job,packet,"步行",SegmentWindow(at.plusMinutes(1)))==null)
            check(link.decode(job,packet,"公交",SegmentWindow(at))==null)
            audit("walk\t"+listOf(day,index,walk.line.distanceMeters,walk.line.durationMinutes,walk.limit).joinToString("\t"))
        }
        verifyWalk(2,3,"leg12-G90","2026-12-31T11:50+08:00",445,8)
        verifyWalk(1,7,"leg7-G90","2026-12-30T20:10+08:00",114,2)
        val matched=saved.route.filter{it.title in setOf("逢简水乡","大良华盖路商业步行街")}
        check(matched.size==3)
        for(row in matched){
            val images=runBlocking{row.loadGallery(context,saved.trip,saved.day(row.dayId)?.primaryCity)}
            val credited=images.single{it.specific && !it.uri.isIllustration() && !it.shareCredit.isNullOrBlank()}
            check(credited.source?.contains(if(row.title=="逢简水乡")"ZeonSiPaaiFong" else "Huagai") == true)
        }
        rule.runOnIdle{vm.locate(matched.last(),"详情")}
        rule.waitUntil(8000){vm.screen=="详情"}
        shot("02-street")
        check(matched.last().type==ItemType.FOOD)
        node(hasText("还能排多久？")).performScrollTo().performClick()
        node(hasText("请 AI 核对这顿饭")).performScrollTo().assertIsDisplayed()
        shot("03-meal")
        check(requests.isEmpty() && !cloud.connected)
        audit("adoptedReopened\t3\trequests=0")
    }

    @Test fun storeStreetReceiptsOffline(){
        Assume.assumeTrue(coldRun!=null)
        check(vault.list().isEmpty())
        display(read("case-G90"))
        waitMedia()
        val saved=adopt()
        waitMedia()
        val d=saved.days.single{it.dayIndex==2}
        val garden=saved.on(d.id)[2]
        val delayed=runBlocking{
            vm.repo.setTripStatus(saved.trip.id,TripStatus.IN_PROGRESS)
            val ready=vm.store.read(saved.trip.id)
            vm.store.commit(ready,ready.propose(listOf(Op("stop",garden.id,mapOf("status" to "ACTIVE"))),false),false)
            val before=vm.store.read(saved.trip.id)
            val plan=before.local("清晖园多逛 35 分钟",garden.id,d.id)
            vm.store.commit(before,before.propose(plan.changes,true),true)
            vm.store.read(saved.trip.id)
        }
        rule.waitUntil(10_000){vm.book.value==delayed}
        check(delayed.current?.id==garden.id)
        for((day,index,name) in listOf(Triple(2,3,"leg12-G90"),Triple(1,7,"leg7-G90"))){
            val stops=delayed.on(delayed.days.single{it.dayIndex==day}.id)
            val plan=checkNotNull(cloud.resources.segment(delayed,stops[index-1],stops[index]))
            val packet=read(name)
            val walk=checkNotNull(plan.view.link.decode(job,packet,"步行",plan.view.window)){"$name ${plan.view.window.at}"}
            check(walk.frontage.isNotEmpty())
            vault.keepSegment(job,packet)
        }
        check(vault.segments(job).size==2 && requests.isEmpty() && !cloud.connected)
        OfflinePins.pausePictures(context,saved.trip.id,true)
        check(OfflinePins.picturesPaused(context,saved.trip.id))
        audit("streetSaved\tpid="+android.os.Process.myPid()+"\trequests=0")
        keepOffline=true
    }

    @Test fun showStreetReceiptsAfterDeath(){
        Assume.assumeTrue(coldRun!=null)
        job=vault.list().single()
        val tripId=checkNotNull(job.resourceTrip)
        trip=tripId
        result=job.decodeResult(vault.readResult(job))
        load()
        waitMedia()
        rule.waitUntil(15_000){vm.book.value?.trip?.id==tripId}
        val saved=runBlocking{vm.store.read(tripId)}
        val d=saved.days.single{it.dayIndex==2}
        val firstDay=saved.days.single{it.dayIndex==1}
        val today=saved.on(d.id)
        val yesterday=saved.on(firstDay.id)
        val timed=cloud.resources.timed(saved)
        check(OfflinePins.picturesPaused(context,tripId))
        val fresh=maxOf(checkNotNull(timed.clockFor(today[3])?.checkedAt),
            checkNotNull(timed.clockFor(yesterday[7])?.checkedAt))+1000
        val at=java.time.Instant.ofEpochMilli(fresh)
        rule.runOnIdle{vm.journeyClock=java.time.Clock.fixed(at,java.time.ZoneOffset.UTC)}
        for((day,index,meters) in listOf(Triple(d,3,445),Triple(firstDay,7,114))){
            val stops=timed.on(day.id)
            val row=stops[index]
            val brief=timed.offlineDay(day,at)
            val route=checkNotNull(brief.legs[row.id])
            check(route.streetOnly && route.metres==meters)
            check(timed.usableGap(stops[index-1],row,at)==null)
            check(timed.departureAdvice(stops[index-1],at)?.latest==null)
            val timeline=timed.legTiming(stops[index-1],row,(route.seconds+59)/60)
            check(timeline.streetOnly && timeline.latestStart==null && timeline.arrival==null && timeline.spare==null)
            check(row.id !in timed.offlineDay(day,java.time.Instant.ofEpochMilli(checkNotNull(route.validUntil))).legs)
        }
        check(timed.offlineDay(d,at).next?.id==today[3].id)
        rule.runOnIdle{vm.select(d.id);vm.go("清单",true)}
        node(hasText("旅行离线包")).performScrollTo().performClick()
        tag("offline:days").assertIsDisplayed()
        node(hasText("第 2 天")).performClick()
        val summary=node(hasText("445 米",substring=true) and hasText("8 分钟",substring=true))
        summary.assertIsDisplayed()
        shot("01-street")
        summary.assert(hasText("仅到临街侧，进出另计",substring=true))
        summary.assert(!hasText("余量",substring=true))
        check(today.last().startLocalTime=="18:30" && today.last().purchased==true)
        tag("offline:days").performScrollToNode(hasText("继续保存当天"))
        node(hasText("继续保存当天")).performScrollTo().assertIsEnabled()
        shot("02-paused")
        node(hasText("继续保存当天")).performClick()
        rule.waitUntil(12_000){!OfflinePins.picturesPaused(context,tripId) &&
            d.id in OfflinePins.saved(context,tripId,listOf(d.id))}
        audit("pauseRecovered\tresume=true\trequests="+requests.size)
        rule.runOnIdle{vm.locate(today[3],"详情")}
        rule.waitUntil(8000){vm.screen=="详情"}
        node(hasText("从上一站抵达")).performScrollTo().performClick()
        node(hasText("查看站间交通")).performScrollTo().performClick()
        val mode=tag("leg-mode-步行")
        mode.performScrollTo().assertIsDisplayed()
        mode.assert(hasText("仅到临街侧，进出另计",substring=true))
        mode.assert(!hasText("余 ",substring=true))
        shot("03-timing")
        check(requests.isEmpty() && !cloud.connected)
        audit("streetRestored\tpid="+android.os.Process.myPid()+"\tstreet=445/114\trequests=0")
    }

    @Test fun offlineBundleAfterAdoption(){
        Assume.assumeTrue(coldRun!=null)
        check(vault.list().isEmpty())
        display(read("case-G90"))
        waitMedia()
        val saved=adopt()
        waitMedia()
        openOffline(saved)
        shot("01-ticket")
        val days=saved.days.map{it.id}
        val single=saved.days.single{it.dayIndex==2}
        fun pins()=OfflinePins.saved(context,saved.trip.id,days)
        fun press(text:String){
            tag("offline:days").performScrollToNode(hasText(text))
            node(hasText(text)).performScrollTo().assertIsEnabled().performClick()
        }
        press("保存当天")
        rule.waitUntil(12_000){pins().keys==setOf(single.id)}
        node(hasText("当天已保存")).assertExists()
        shot("01-day")
        press("保存整趟")
        shot("02-saving")
        rule.waitUntil(12_000){pins().size==2}
        val cache=pins()
        val files=cache.values.flatMap{it.images}.toSet()
        check(files.size==2 && OfflinePins.protectedImages(context).containsAll(files))
        check(requests.isEmpty() && !cloud.connected)
        tag("offline:days").performScrollToNode(hasText("移除当天保存"))
        shot("02-locked")
        audit("saved\tpid="+android.os.Process.myPid()+"\tfiles="+files.size+"\tdays="+cache.size)
        check(vault.list().single().resourceTrip==saved.trip.id)
        keepOffline=true
    }

    @Test fun offlineColdStartAndChange(){
        Assume.assumeTrue(coldRun!=null)
        val restored=vault.list().single()
        check(restored.key==id && restored.approved && restored.resourceTrip!=null)
        job=restored
        val tripId=checkNotNull(job.resourceTrip)
        trip=tripId
        rule.waitUntil(15_000){vm.book.value?.trip?.id==tripId}
        val saved=runBlocking{vm.store.read(tripId)}
        val ids=saved.days.map{it.id}
        fun pins()=OfflinePins.saved(context,tripId,ids)
        val persisted=pins()
        check(persisted.size==2 && persisted.values.flatMap{it.images}.toSet().size==2)
        result=job.decodeResult(vault.readResult(job))
        load()
        waitMedia()
        openOffline(saved)
        shot("03-cold")
        val d=saved.days.single{it.dayIndex==2}
        val brief=saved.offlineDay(d,java.time.Instant.now())
        val first=checkNotNull(brief.first)
        val next=checkNotNull(brief.next)
        val ticket=checkNotNull(brief.last)
        node(hasText(first.title,substring=true)).assertIsDisplayed()
        node(hasText(next.title,substring=true)).assertIsDisplayed()
        node(hasText("07:45",substring=true)).assertIsDisplayed()
        node(hasText("08:25",substring=true)).assertIsDisplayed()
        check(ticket.title=="广州南站" && ticket.purchased==true && ticket.gate==45)
        val origin=checkNotNull(saved.departureFor(ticket))
        val edit=runBlocking{
            val diff=saved.propose(listOf(Op("stop",origin.id,mapOf("durationMinutes" to "33"))),false)
            vm.store.commit(saved,diff,false)
            vm.store.read(tripId)
        }
        val seq=runBlocking{vm.db.dao().lastRevision(tripId,false)!!.seq}
        rule.waitUntil(15_000){vm.book.value==edit && pins()[d.id]?.stamp!=persisted[d.id]?.stamp}
        val locked=checkNotNull(edit.stop(ticket.id))
        val expectedAfterEdit=ticket.withoutIncomingLeg()
        val changed=ticket.row().keys.filter{locked.row()[it]!=ticket.row()[it]}.sorted()
        audit("ticketBeforeUndo\tchanged="+changed.joinToString(",")+"\tapproach="+edit.plannedApproach(locked))
        // Invalidation must clear the stale approach in the same transaction.
        // Every other persisted ticket field (including the receipt) is invariant.
        check(ticket.approach==55 && locked==expectedAfterEdit){changed.joinToString()}
        check(locked.purchased==true && locked.startLocalTime=="18:30" && locked.gate==45 && locked.extraMinutes==35)
        check(locked.approach==null && edit.plannedApproach(locked)==null && edit.plannedApproach(ticket)==null)
        check(edit.historicalTicket(locked,java.time.Instant.now())==null)
        check(persisted[ids.first()]==pins()[ids.first()])
        check(rule.onAllNodes(hasText("15:55",substring=true)).fetchSemanticsNodes().isEmpty())
        shot("04-changed")
        audit("reopen\tpid="+android.os.Process.myPid()+"\tchange=1\totherDayUnchanged=true\toldRoadGone=true")
        File(evidence,"ready").writeText("now")
        if(InstrumentationRegistry.getArguments().getString("reconnect90")=="yes"){
            rule.waitUntil(35_000){cloud.connected}
            rule.waitForIdle()
            check(vm.book.value==edit && edit.stop(origin.id)?.durationMinutes==33)
            check(vm.book.value!!.stop(ticket.id)==expectedAfterEdit)
            check(vm.book.value!!.plannedApproach(locked)==null && vm.book.value!!.plannedApproach(ticket)==null)
            check(vm.book.value!!.items.filter{it.reminderEnabled}==edit.items.filter{it.reminderEnabled})
            shot("05-connected")
            audit("reconnect\tconnected=true\tversion=true\treminders=true")
            File(evidence,"connected").writeText("done")
            rule.waitUntil(35_000){!cloud.connected}
        }
        rule.runOnIdle{vm.undo(false,expectedSeq=seq)}
        rule.waitUntil(15_000){vm.book.value?.stop(origin.id)?.durationMinutes==origin.durationMinutes}
        node(hasText("15:55",substring=true)).assertIsDisplayed()
        val reverted=runBlocking{vm.store.read(tripId)}
        // The persisted revision keeps the editor's write timestamp on
        // the edited row. The locked ticket must match byte for byte.
        val writeStamp=checkNotNull(edit.stop(origin.id)).updatedAt
        val restoredRow=checkNotNull(reverted.stop(origin.id))
        val differences=origin.row().keys.filter{restoredRow.row()[it]!=origin.row()[it]}.sorted()
        audit("undo\toriginDiff="+differences.joinToString(",")+"\tticketExact="+(reverted.stop(ticket.id)==ticket))
        check(reverted.stop(ticket.id)==ticket)
        check(writeStamp!=origin.updatedAt && restoredRow==origin.copy(updatedAt=writeStamp)){differences.joinToString()}
        check(reverted.plannedApproach(ticket)==55)
        shot("06-undo")
        rule.waitUntil(8000){rule.onAllNodes(hasText("已撤销")).fetchSemanticsNodes().isEmpty()}
        tag("offline:days").performScrollToNode(hasText("重要联系人"))
        node(hasText("移除当天保存")).performScrollTo().assertIsEnabled().performClick()
        node(hasText("移除")).performClick()
        rule.waitUntil(10_000){pins().keys==setOf(ids.first())}
        check(vm.book.value?.stop(ticket.id)==ticket)
        check(!cloud.connected && requests.none{it=="POST" || it=="PUT" || it=="PATCH"})
        audit("verified\tundo=true\tlocked=true\twriteRequests=0\treadRequests="+requests.size)
    }

    @Test fun localJournalAndSharePreview(){
        Assume.assumeTrue(cohort=="G90")
        display(read("case-G90"))
        waitMedia()
        val base=adopt()
        waitMedia()
        val day=base.days.single{it.dayIndex==2}
        val garden=base.on(day.id).single{"清晖园博物馆" in it.title}
        val trip=base.trip.id
        val secret="私密测试文字，绝不公开"
        val updated=runBlocking{
            vm.store.commit(base,base.propose(listOf(Op("stop",garden.id,mapOf(
                "status" to "COMPLETED","actualCostMinor" to "1500","notes" to secret))),false),false)
            vm.store.read(trip)
        }
        val journal=updated.journal(day)
        check(journal.visits.single().paid!=null)
        check(journal.publicEntries().single().first.id==garden.id)
        rule.waitUntil(12_000){vm.book.value==updated}
        try{
            rule.runOnIdle{vm.go("回顾",true)}
            node(hasText("按天整理游记")).performScrollTo().performClick()
            node(hasText("选一天写游记")).assertIsDisplayed()
            shot("01-scope")
            node(hasText("第 2 天  ",substring=true)).performClick()
            node(hasContentDescription("我的游记")).performTextReplacement(secret)
            node(hasText("保存游记")).performClick()
            node(hasText("已加密保存到本机")).assertIsDisplayed()
            check(vm.keys.readJournal(trip,day.id)==secret)
            val prefs=context.getSharedPreferences("journals90",android.content.Context.MODE_PRIVATE)
            check(prefs.all.isNotEmpty() && !prefs.all.toString().contains(secret))
            check(runCatching{vm.keys.writeJournal(trip,day.id,null,"冲突")}.isFailure)
            check(vm.keys.readJournal(trip,day.id)==secret)
            shot("02-local")
            node(hasText("分享预览")).performClick()
            val preview=tag("journal:public")
            preview.assertIsDisplayed()
            val inside=hasAnyAncestor(hasTestTag("journal:public"))
            rule.onAllNodes(inside and (hasText(secret) or hasText(garden.routeTitle()))).assertCountEquals(0)
            shot("03-safe")
            tag("cloud:switch:附上已打卡的公开景点").performClick()
            node(inside and hasText(garden.routeTitle())).assertIsDisplayed()
            shot("04-opt-in")
            val file=runBlocking{guideFile(context,journal.publicEntries().map{it.second},Scene.CANAL,null,true,true)}
            try{
                val body=file.readText()
                check("沿途游记" in body && garden.routeTitle() in body && secret !in body &&
                    "CNY" !in body && "18:30" !in body && "酒店" !in body && "content://" !in body)
            }finally{file.delete()}
            node(hasText("返回游记")).performClick()
            node(hasText("删除游记文字")).performScrollTo().performClick()
            node(hasText("删除")).performClick()
            rule.waitUntil(8000){vm.keys.readJournal(trip,day.id)==null}
            check(runBlocking{vm.store.read(trip)}==updated)
            audit("journal\t1 completed\t1 amount\tencrypted\tpublic by opt-in\tno private export\tremoved")
        }finally{vm.keys.eraseJournals(trip)}
    }

    @Test fun shundeReceiptWithIncompleteTransfers(){
        Assume.assumeTrue(cohort=="G90")
        display(read("case-G90"))
        waitMedia()
        val base=adopt()
        waitMedia()
        val day=base.days.single{it.dayIndex==2}
        val stops=base.on(day.id)
        val garden=stops.single{"清晖园博物馆" in it.title}
        val ticket=stops.single{it.purchased==true}
        val bag=stops.single{it.type==ItemType.BUFFER && it.handlesBags()}
        val next=stops[stops.indexOf(garden)+1]
        check(stops.any{it.type==ItemType.HOTEL && it.handlesBags()})
        check(ticket.departureAnchor() && ticket.startLocalTime=="18:30" && ticket.gate==45 &&
            ticket.fixedLevel==FixedLevel.HARD && ticket.extraMinutes==35)
        val trip=base.trip.id
        val before=runBlocking{
            vm.repo.setTripStatus(trip,TripStatus.IN_PROGRESS)
            val ready=vm.store.read(trip)
            vm.store.commit(ready,ready.propose(listOf(Op("stop",garden.id,mapOf("status" to "ACTIVE"))),false),false)
            vm.store.read(trip)
        }
        val here=checkNotNull(before.current)
        check(here.id==garden.id && here.arrivedAt!=null)
        rule.waitUntil(12_000){vm.book.value?.current==here}
        rule.runOnIdle{vm.locate(here,"跟走")}
        val siteTitle=node(hasText(here.title)).fetchSemanticsNode().boundsInRoot
        val ticketTop=node(hasText("最晚出发")).fetchSemanticsNode().boundsInRoot.top
        check(siteTitle.width>siteTitle.height && siteTitle.bottom<ticketTop){"标题或车票被遮挡 $siteTitle $ticketTop"}
        shot("01-current")
        for(s in before.on(day.id))audit("before\t"+listOf(s.title,s.startLocalTime,s.durationMinutes,
            before.plannedApproach(s),s.protected(),s.stationSources()?.cloudVisit!=null,s.sourceType,s.handlesBags()).joinToString("\t"))
        val proposal=before.local("清晖园多逛 35 分钟",here.id,day.id)
        audit("impact\t"+proposal.answer)
        check("待核" in proposal.answer && proposal.changes.isNotEmpty()){proposal.answer}
        val expected=before.withChanges(before.propose(proposal.changes,true))
        check(expected.stop(bag.id)==bag && expected.stop(ticket.id)==ticket)
        val affected=proposal.changes.map{it.id}.toSet()
        check(affected.size==3 && next.id in affected)
        for(s in stops.filter{it.id in affected}){
            val changed=checkNotNull(expected.stop(s.id))
            val a=checkNotNull(expected.departureFor(changed))
            check(expected.plannedApproach(changed)==null)
            check(expected.gapTo(a,changed)==before.gapTo(checkNotNull(before.departureFor(s)),s))
            audit("adjusted\t"+listOf(changed.title,changed.startLocalTime,changed.durationMinutes,
                expected.gapTo(a,changed)).joinToString("\t"))
        }
        rule.runOnIdle{vm.delayNow(before,here,35,true)}
        tag("cloud:diff").assertIsDisplayed()
        check(checkNotNull(vm.review).changes.map{it.id}.toSet()==affected)
        val inbound=node(hasText("到站段 · ",substring=true) and hasText("前序 3 段待核",substring=true))
        inbound.assertIsDisplayed()
        inbound.assert(hasText("55 分钟",substring=true) or hasText("15:55",substring=true))
        inbound.assert(!hasText("清晖园博物馆",substring=true))
        val readsBefore=requests.size
        shot("02-preview")
        node(hasText("段接驳有变化",substring=true)).performClick()
        node(hasText("前序 · ",substring=true)).assertIsDisplayed()
        shot("02-legs")
        node(hasText("收起接驳变化")).performClick()
        check(requests.size==readsBefore)
        audit("impact\tarrivalFirst=true\tearlier=3\treadRequestsAdded=0")
        // Bind the actual cached street walk to this preview, without asking
        // the network or writing it into the user's unconfirmed changes.
        val edit=checkNotNull(vm.review)
        val revised=edit.book.withChanges(edit.changes)
        val legs=edit.book.connectionChanges(revised)
        val affectedWalk=legs.single{it.from.id==here.id && it.to.id==next.id}
        val plan=checkNotNull(cloud.resources.segment(revised,affectedWalk.from,affectedWalk.to))
        val window=plan.view.window
        check(window.at==OffsetDateTime.parse("2026-12-31T11:50+08:00")){"unexpected departure "+window.at}
        val receipt=read("leg12-G90")
        val walk=checkNotNull(plan.view.link.decode(plan.job,receipt,"步行",window))
        check(walk.frontage.isNotEmpty() && walk.line.durationMinutes==8 && walk.line.distanceMeters==445)
        val candidate=ReviewedRoad(affectedWalk,"步行",walk.line,LegRevision(0,0),null,null,
            cloud=walk,packet=receipt)
        val preview=RoadPreview(legs,listOf(candidate),emptySet())
        val detail=preview.ticketDetail(cloud.resources.timed(revised),ticket,vm.journeyClock.instant())
        check(preview.pendingCount==2 && "1 段已核未采纳" in preview.summary)
        check("到站段" in detail.lines().first() && "前序 2 段待核、1 段已核未采纳" in detail){detail}
        check("8 分钟" !in detail.lines().first() && "仅到临街侧，进出另计" in candidate.description())
        check(vm.review==edit && edit.routePackets.isEmpty() && readsBefore==requests.size)
        audit("impact\tverifiedOnly=1\tpending=2\tstreetWalk=445m/8min\treadRequestsAdded=0")
        if(walk.proof?.expired(System.currentTimeMillis())==false){
            val combined=edit.withRoads(listOf(candidate))
            val acceptedPreview=edit.book.withChanges(combined.changes)
            val considered=RoadPreview(edit.book.connectionChanges(acceptedPreview),null,combined.routePackets.keys)
            check(considered.proposedCount==1 && considered.pendingCount==2){considered.summary}
            check(acceptedPreview.stop(ticket.id)==ticket && acceptedPreview.stop(bag.id)==bag)
            check(acceptedPreview.stop(next.id)?.connectionClock()?.streetOnly==true)
            check(readsBefore==requests.size && vm.review==edit)
            audit("impact\tpreviewOnly=1\tpending=2\tuncommitted=true")
        }
        node(hasText("放弃")).performClick()
        rule.waitUntil(10_000){vm.screen=="跟走"}
        check(runBlocking{vm.store.read(trip)}==before)
        rule.runOnIdle{vm.openAssistant(here.id,"当天")}
        rule.waitUntil(12_000){vm.screen=="助手" && vm.studio.ready}
        rule.runOnIdle{vm.studio.input="清晖园多逛 35 分钟";vm.studio.ask()}
        tag("cloud:diff").assertIsDisplayed()
        val local=checkNotNull(vm.review)
        check(local.grouped && local.coupled && local.changes.map{it.id}.toSet()==affected)
        check(vm.studio.cloudConsent==null && !vm.studio.consent && requests.isEmpty())
        shot("03-local")
        node(hasText("确认调整")).assertIsEnabled().performClick()
        rule.waitUntil(18_000){!vm.saving && vm.book.value?.stop(next.id)?.startLocalTime==expected.stop(next.id)?.startLocalTime}
        val edited=runBlocking{vm.store.read(trip)}
        val seq=runBlocking{vm.db.dao().lastRevision(trip,true)!!.seq}
        val version=runBlocking{vm.db.dao().versions(trip,null).maxBy{it.seq}}
        check(!version.departure && edited.stop(ticket.id)==ticket && edited.stop(bag.id)==bag)
        verifyReceipts("applied",edited)
        rule.runOnIdle{vm.locate(edited.stop(next.id)!!,"跟走")}
        shot("04-next")
        val paid=runBlocking{
            val change=edited.propose(listOf(Op("stop",garden.id,mapOf("status" to "COMPLETED",
                "actualCostMinor" to "1500","notes" to "保留个人游览笔记"))),false)
            vm.store.commit(edited,change,false)
            checkNotNull(vm.store.read(trip).stop(garden.id))
        }
        check(paid.actualCostMinor==1500L && paid.actualCompletedAt!=null && paid.arrivedAt==here.arrivedAt)
        rule.waitUntil(12_000){vm.book.value?.stop(garden.id)==paid}
        rule.runOnIdle{vm.undo(true,expectedSeq=seq)}
        rule.waitUntil(12_000){vm.book.value?.stop(next.id)?.startLocalTime==next.startLocalTime}
        reopen()
        waitMedia()
        val reset=runBlocking{vm.store.read(trip)}
        check(reset.stop(ticket.id)==ticket && reset.stop(bag.id)==bag && reset.stop(garden.id)==paid)
        for(key in affected)check(reset.stop(key)?.durationMinutes==before.stop(key)?.durationMinutes)
        rule.runOnIdle{vm.locate(ticket,"跟走")}
        val oldDirections=checkNotNull(ticket.notes)
        check("15:55" in oldDirections && "16:50" in oldDirections)
        val warning=hasText("原计划备注 · 交通待重核")
        node(warning).performScrollTo().assertIsDisplayed()
        rule.onAllNodes(hasText(oldDirections)).assertCountEquals(0)
        shot("05-ticket")
        node(warning).performClick()
        node(hasText(oldDirections)).performScrollTo().assertIsDisplayed()
        node(warning).performScrollTo().performClick()
        rule.onAllNodes(hasText(oldDirections)).assertCountEquals(0)
        rule.runOnIdle{vm.go("改程历史")}
        tag("plan:history").performScrollToNode(hasText(version.label))
        shot("06-history")
        node(hasText(version.label)).performClick()
        tag("cloud:diff").assertIsDisplayed()
        shot("07-restore")
        node(hasText("确认调整")).assertIsEnabled().performClick()
        rule.waitUntil(18_000){!vm.saving && vm.book.value?.stop(next.id)?.startLocalTime==edited.stop(next.id)?.startLocalTime}
        val restored=runBlocking{vm.store.read(trip)}
        check(restored.stop(garden.id)==paid && restored.stop(ticket.id)==ticket && restored.stop(bag.id)==bag)
        for(key in affected)check(restored.stop(key)?.durationMinutes==edited.stop(key)?.durationMinutes)
        verifyReceipts("restored",restored)
        check(!cloud.connected && requests.isEmpty())
        audit("confirmed\tdelay=35\tpaid=1500\tlocked=true\tadjusted="+affected.size+"\tdispatches="+requests.size)
    }

    @Test fun shundeDelayUndoAndHistoryWithLateMedia(){
        Assume.assumeTrue(cohort=="Gnew")
        File(evidence,"counts.tsv").writeText("")
        display(read("late-shunde"))
        waitMedia()
        val original=adopt()
        waitMedia()
        val tripId=original.trip.id
        val day=original.days.single{it.dayIndex==2}
        val park=original.on(day.id).single{"清晖园博物馆" in it.title}
        val food=original.on(day.id).single{"仁信" in it.title}
        val street=original.on(day.id).single{it.type==ItemType.SHOPPING}
        val hotels=original.on(day.id).filter{it.type==ItemType.HOTEL}
        check(hotels.size==2 && hotels.any{it.sortOrder>street.sortOrder})
        val before=runBlocking{
            val setup=original.propose(listOf(
                Op("stop",set=mapOf("title" to "演练高铁","dayId" to day.id,"type" to "TRANSIT",
                    "boarding" to "广州南站","dropoff" to "长沙南站","startLocalTime" to "18:30",
                    "durationMinutes" to "150","approach" to "10","gate" to "45",
                    "purchased" to "true","fixedLevel" to "HARD")),
                Op("stop",street.id,mapOf("reminderMinutesBefore" to "10"))),false)
            vm.store.commit(original,setup,false)
            vm.repo.setTripStatus(tripId,TripStatus.IN_PROGRESS)
            val ready=vm.store.read(tripId)
            vm.store.commit(ready,ready.propose(listOf(Op("stop",park.id,mapOf("status" to "ACTIVE"))),false),false)
            vm.store.read(tripId)
        }
        val ticket=before.on(day.id).single{it.title=="演练高铁" && it.purchased==true}
        val current=checkNotNull(before.current)
        check(current.id==park.id && current.arrivedAt!=null)
        rule.waitUntil(15_000){vm.book.value?.current==current}
        rule.runOnIdle{vm.locate(current)}
        shot("01-current")
        for(row in before.on(day.id))audit("base\t"+listOf(row.title,row.startLocalTime,row.durationMinutes,row.minDurationMinutes,before.plannedApproach(row),row.fixedLevel,row.protected()).joinToString("\t"))
        val alternative=before.disruption(day.id,current.id,35,false)
        audit("alternative\t"+alternative.answer+"\t"+alternative.changes.size)
        check(alternative.changes.isNotEmpty()){alternative.answer}
        val expected=before.withChanges(before.delayChanges(current,35))
        check(expected.stop(park.id)==current && expected.stop(ticket.id)==ticket && hotels.all{expected.stop(it.id)==it})
        val affected=listOf(food.id,street.id)
        for(key in affected){
            val row=checkNotNull(expected.stop(key))
            audit("adjusted\t"+row.title+"\t"+row.startLocalTime+"\t"+row.durationMinutes)
        }
        fun preview(){
            rule.runOnIdle{vm.delayNow(before,current,35)}
            tag("cloud:diff").assertIsDisplayed()
            node(hasText("确认调整")).assertIsEnabled()
            val changes=checkNotNull(vm.review).changes
            check(changes.map{it.id}.toSet()==affected.toSet())
            check(changes.map{it.id}.toSet()==alternative.changes.map{it.id}.toSet())
        }
        preview()
        shot("02-preview")
        tag("changes:legs").performScrollTo()
        node(hasText("段接驳有变化",substring=true)).performClick()
        shot("03-impact")
        node(hasText("放弃")).performClick()
        rule.waitUntil(12_000){vm.screen=="日程"}
        check(runBlocking{vm.store.read(tripId)}==before)
        // The normal composer must handle an exact request without a
        // cloud prompt, even if the phone is in ordinary online mode.
        rule.runOnIdle{vm.openAssistant(current.id,"当天")}
        rule.waitUntil(12_000){vm.screen=="助手" && vm.studio.ready}
        rule.runOnIdle{
            vm.studio.input="这站多逛35分钟"
            vm.studio.ask()
        }
        tag("cloud:diff").assertIsDisplayed()
        check(vm.studio.cloudConsent==null && !vm.studio.consent && requests.isEmpty())
        val local=checkNotNull(vm.review)
        check(local.grouped && local.coupled && "多停留 35 分钟" in local.note)
        check(local.changes.map{it.id}.toSet()==affected.toSet())
        shot("03-local")
        node(hasText("放弃")).performClick()
        rule.waitUntil(10_000){vm.screen=="助手"}
        Espresso.pressBack()
        rule.waitUntil(10_000){vm.screen=="日程"}
        check(runBlocking{vm.store.read(tripId)}==before)
        preview()
        node(hasText("确认调整")).performClick()
        rule.waitUntil(18_000){vm.screen=="日程" && !vm.saving &&
            vm.book.value?.stop(street.id)?.startLocalTime==expected.stop(street.id)?.startLocalTime}
        val edited=runBlocking{vm.store.read(tripId)}
        check(edited.stop(ticket.id)==ticket && edited.stop(street.id)?.reminderEnabled==true)
        val seq=runBlocking{vm.db.dao().lastRevision(tripId,true)!!.seq}
        val version=runBlocking{vm.db.dao().versions(tripId,null).maxBy{it.seq}}
        check(!version.departure)
        verifyReceipts("schedule",edited)
        shot("04-applied")
        val late=read("late-pictures")
        check(job.acceptsAlbum){"本次回执不能关联异步相册"}
        val serial=checkNotNull(late.cloudLong("serial"))
        job=job.copy(albumSerial=serial,albumSaved=serial,albumState="done")
        val packet=JsonObject(late+("id" to JsonPrimitive(job.remote)))
        val combined=result.bundle(job,result.albumContent(job,packet))
        prepareMedia(combined)
        check(runCatching{vault.keepAlbum(job,JsonObject(packet+("digest" to JsonPrimitive("a".repeat(64)))))}.isFailure)
        vault.keepAlbum(job,packet)
        // Deliver a new album serial while the itinerary is being read.
        // No route is allowed to disappear while the new bitmaps decode.
        rule.runOnIdle{
            val prior=edited.route.mapNotNull{row->edited.departureFor(row)?.let{cloud.resources.measured(it,row,edited)}}
            check(prior.isNotEmpty())
            cloud.publish(id,job)
            cloud.resources.accept(job,result)
            check(prior==edited.route.mapNotNull{row->edited.departureFor(row)?.let{cloud.resources.measured(it,row,edited)}})
        }
        waitMedia()
        check(cloud.resources.photos[id]?.size==combined.photos.size)
        reopen()
        waitMedia()
        val images=runBlocking{current.loadGallery(context,edited.trip,day.primaryCity)}
        val key=current.stationAlbumKey(edited.trip,day.primaryCity)
        audit("album\t"+listOf(combined.photos.size,cloud.resources.expected[id],
            combined.photos.count{key in it.stationKeys},images.map{listOf(it.specific,it.source!=null,it.shareCredit!=null)}).joinToString("\t"))
        val picture=checkNotNull(images.firstOrNull{it.specific && !it.uri.isIllustration() && !it.shareCredit.isNullOrBlank()})
        val draft=checkNotNull(result.draft).cloudMap("ALONG")
        val subset=draft.shareRows(null,true).indices.filter{draft.shareRows(null,true)[it].first.title!=current.title}
        val allowed=cloud.resources.sharingPhotos(job,draft.sharePictureKeys(job,subset))
        check(allowed.any{it.uri==picture.uri})
        check(cloud.resources.sharingPhotos(job,draft.sharePictureKeys(job,draft.shareRows(null,true).indices.toList()-subset.toSet()))
            .none{it.uri==picture.uri})
        val lines=draft.companion(null,true).filterIndexed{i,_->i !in subset}
        val page=runBlocking{guideFile(context,lines,Scene.CANAL,picture,true)}
        try{
            val exported=page.readText()
            check("data:image/jpeg" in exported && "creativecommons.org/licenses/" in exported &&
                "commons.wikimedia.org/wiki/File:" in exported && current.title in exported &&
                street.title !in exported && "pln_" !in exported && "illustration://" !in exported)
            audit("html\t"+page.length()+"\t1")
        }finally{page.delete()}
        check(runBlocking{vm.store.read(tripId)}==edited)
        rule.runOnIdle{vm.locate(current)}
        shot("05-photo")
        val paid=runBlocking{
            val facts=edited.propose(listOf(Op("stop",park.id,mapOf("status" to "COMPLETED",
                "actualCostMinor" to "1500","notes" to "已取地图，保留本机笔记"))),false)
            vm.store.commit(edited,facts,false)
            vm.store.read(tripId)
        }
        val fact=checkNotNull(paid.stop(park.id))
        check(fact.actualCostMinor==1500L && fact.actualCompletedAt!=null && fact.arrivedAt==current.arrivedAt)
        rule.waitUntil(12_000){vm.book.value?.stop(park.id)==fact}
        rule.runOnIdle{vm.undo(true,expectedSeq=seq)}
        rule.waitUntil(12_000){vm.book.value?.stop(street.id)?.startLocalTime==street.startLocalTime}
        val reset=runBlocking{vm.store.read(tripId)}
        check(reset.stop(park.id)==fact && reset.stop(ticket.id)==ticket && reset.stop(street.id)?.reminderEnabled==true)
        for(key in affected)check(reset.stop(key)?.durationMinutes==before.stop(key)?.durationMinutes)
        shot("06-restored")
        reopen()
        waitMedia()
        verifyReceipts("undo",reset)
        rule.runOnIdle{vm.go("改程历史")}
        tag("plan:history").performScrollToNode(hasText(version.label))
        shot("07-history")
        node(hasText(version.label)).performClick()
        tag("cloud:diff").assertIsDisplayed()
        shot("08-redo")
        node(hasText("确认调整")).assertIsEnabled().performClick()
        rule.waitUntil(18_000){!vm.saving && vm.screen=="日程" &&
            vm.book.value?.stop(street.id)?.startLocalTime==edited.stop(street.id)?.startLocalTime}
        val redo=runBlocking{vm.store.read(tripId)}
        for(key in affected){
            val a=redo.stop(key)!!
            val b=edited.stop(key)!!
            check(a.durationMinutes==b.durationMinutes && a.startLocalTime==b.startLocalTime && a.approach==b.approach)
        }
        check(redo.stop(ticket.id)==ticket && redo.stop(park.id)==fact && redo.stop(street.id)?.reminderEnabled==true)
        check(runBlocking{fact.loadGallery(context,redo.trip,day.primaryCity)}.any{it.specific})
        verifyReceipts("redo",redo)
        shot("09-done")
        check(requests.isEmpty() && !context.publicInfoEnabled())
        audit("verified\t35\tpaid=1500\tlocked=true\tphoto=true\treminder=true\tdispatches="+requests.size)
    }

    @Test fun fiveLegsPreviewAdoptionAndReopen(){
        val packet=read("six")
        display(packet)
        val book=checkNotNull(result.draft).cloudMap("ALONG")
        check(book.route.size==6 && book.gapTo(book.route[0],book.route[1])==45L)
        val routes=book.route.zipWithNext().map{(u,v)->cloud.resources.measured(u,v,book)?.line?.durationMinutes}
        check(routes==listOf(8,18,21,16,40)){"bound legs "+routes}
        check(book.route.drop(1).map{book.plannedApproach(it)}==routes){"planning must use the same five legs"}
        tag("cloud:route-lead").performClick()
        tag("cloud:map-day-1").assertExists()
        checkLegs("cloud:detail","map",book.route.drop(1).map{it.id})
        val saved=adopt{checkLegs("draft-stops","preview",(1..5).map{it.toString()})}
        val ids=saved.route.drop(1).map{it.id}
        checkLegs("journey-stream","saved",ids)
        reopen()
        checkLegs("journey-stream","reopened",ids)
        check(requests.isEmpty() && vault.readResult(job)==packet)
    }

    @Test fun illustrationIsMarkedInEveryCopyAndReopensOffline(){
        val wire=read("water")
        val album=read("illustration")
        display(wire,album)
        check(result.brief.pictures==0 && cloud.resources.photos[id].isNullOrEmpty())
        val art=checkNotNull(cloud.resources.supplements[id]).art.single()
        val photo=art.photo
        tag("cloud:cover").assertIsDisplayed()
        node(hasText("AI 示意")).assertIsDisplayed()
        shot("art-lead")
        tag("cloud:cover").performClick()
        tag("viewer-photo-0").assertIsDisplayed()
        node(hasText("AI 示意")).assertExists()
        shot("art-fullscreen")
        Espresso.pressBack()
        reach(hasText("分享路书"))
        node(hasText("分享路书")).performClick()
        tag("guide:share").assertIsDisplayed()
        node(hasText("分享长图")).assertIsEnabled()
        node(hasText("导出网页")).assertIsEnabled()
        shot("art-share")
        val book=checkNotNull(result.draft).cloudMap("ALONG")
        val lines=book.companion(null,true)
        val png=runBlocking{guideFile(context,lines,Scene.CANAL,photo,false)}
        val page=runBlocking{guideFile(context,lines,Scene.CANAL,photo,true)}
        try{
            val html=page.readText()
            check("AI 示意" in html && "illustration://" !in html && "pln_" !in html && "data:image/jpeg" in html)
            check(book.route.first().title in html)
            val image=BitmapFactory.decodeFile(png.path)
            check(image.width==900 && image.height>540)
            image.recycle()
            png.copyTo(File(evidence,"art-poster.png"),true)
            page.copyTo(File(evidence,"art-page.html"),true)
        }finally{png.delete();page.delete()}
        Espresso.pressBack()
        tag("cloud:tab-map").performClick()
        reach(hasText("只看实景"))
        node(hasText("只看实景")).performClick()
        node(hasText("恢复 AI 示意")).assertIsDisplayed()
        shot("art-hidden")
        check(!JourneyArt.visible(photo.uri))
        val late=art.copy(photo=photo.copy(uri="illustration://"+"7".repeat(64)))
        rule.runOnIdle{
            JourneyArt.register(context,job,AlbumContent(art=listOf(art,late)),vault)
            check(!JourneyArt.visible(late.photo.uri))
            check(!JourneyArt.visible(photo.uri))
        }
        reopen()
        check(!JourneyArt.visible(photo.uri))
        reach(hasText("恢复 AI 示意"))
        node(hasText("恢复 AI 示意")).performClick()
        check(JourneyArt.visible(photo.uri))
        val saved=adopt()
        val key=checkNotNull(saved.route.first().stationAlbumKey(saved.trip,saved.days.single().primaryCity))
        rule.waitUntil(12_000){JourneyArt.at(key)?.uri==photo.uri}
        node(hasText("AI 示意")).assertIsDisplayed()
        shot("art-adopted")
        reopen()
        check(JourneyArt.at(key)?.uri==photo.uri && saved.route.first().photoUri==null)
        check(runBlocking{Album.load(context,Scene.CANAL,true,photo.uri)}?.width==album.cloudList("entries").first().jsonObject.cloudLong("width")!!.toInt())
        check(requests.isEmpty() && Album.retainedBytes()<=22*1024*1024)
        shot("art-restored")
    }
}
