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
        it.matches(Regex("A?[BGNSJMRXF]|Gnew|blind[1-3]"))
    }
    private val evidence by lazy {
        val late=InstrumentationRegistry.getArguments().getString("impact85")=="yes"
        val stage=InstrumentationRegistry.getArguments().getString("visitRun")?.takeIf{
            it.matches(Regex("[A-Za-z0-9-]{1,30}"))
        }
        val batch=stage?.let{"visit-$it-"} ?: "rep85-"
        File(context.cacheDir,if(late)"impact85" else cohort?.let{batch+it} ?: "journey85").apply{mkdirs()}
    }
    private val id=UUID.randomUUID().toString()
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
        vault=CloudVault.at(root,master)
        vault.persistIdentity(CloudIdentity(vault.ensureIdentity().client,"usr_"+"5".repeat(32),"6".repeat(64)))
    }

    private fun load(){
        val disk=CloudVault.at(root,master)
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
    private fun display(wire:JsonObject,album:JsonObject?=null){
        val base=CloudJob(id,UUID.randomUUID().toString(),"只读演练",System.currentTimeMillis(),
            version=wire.cloudLong("version")!!.toInt(),remote="pln_"+"5".repeat(32),approved=true,
            search=true,routes=true,allowArt=album!=null,status="completed",hasResult=true)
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
        if(!::vault.isInitialized)return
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
                    vm.repo.deleteTrip(vm.store.read(saved).trip)
                    vm.db.dao().deleteDraft(record)
                }
            }
            vault.discard(job)
            check(vault.album(job)==null)
        }
        root.listFiles().orEmpty().filter{it.isFile}.forEach{it.delete()}
        root.delete()
        check(requests.isEmpty()){requests.size.toString()+" unexpected calls"}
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
        val saved=adopt()
        waitMedia()
        verifyReceipts("saved",saved)
        fun accepted(stage:String){
            for(row in saved.route){
                val visit=row.stationSources()?.cloudVisit
                val origin=attachments[visit] ?: continue
                val town=saved.day(row.dayId)?.primaryCity
                val credits=runBlocking{row.loadGallery(context,saved.trip,town)}.filter{it.specific}
                val refs=origin.cloudList("photos").map{it.jsonObject.cloudString("sourceUrl")}.toSet()
                val count=credits.count{p->refs.any{ref->ref!=null && (ref==p.source || ref in p.shareCredit.orEmpty())}}
                audit(stage+"\t"+row.title+"\t"+count+"\t"+credits.size+"\t"+row.type)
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
