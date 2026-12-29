package com.example.tripexecutor

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.ReminderReceiver
import com.example.tripexecutor.platform.ReminderScheduler
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.runners.MethodSorters
import java.io.File
import java.time.ZonedDateTime
import java.time.ZoneId
import java.util.UUID

/** A fresh offline debug AVD only. Use -e aiCloudProof80 yes.
 * The permission test runs first because Android keeps the grant between activities.
 * The encrypted test store has no cloud identity and cannot authorize a submission. */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AiCloudProof80Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=inst.targetContext
    private val automation get()=inst.uiAutomation
    private val manager get()=context.getSystemService(NotificationManager::class.java)
    private lateinit var vm:MainViewModel
    private val cloud get()=vm.cloud
    private fun id()=UUID.randomUUID().toString()
    private val marker="offline-proof-"+id()
    private val name="北京古建散步"
    private var stored:CloudVault?=null
    private var record:CloudJob?=null
    private var savedTrip:String?=null
    private var alarm:String?=null
    private var markerUsed=false
    private var started=false
    private var media:File?=null
    private var originalFlags:Int?=null

    @Before fun prepare(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("aiCloudProof80")=="yes")
        check(context.packageName=="com.example.tripexecutor.debug" && Build.MODEL.contains("sdk",true))
        vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        rule.waitUntil(25_000){vm.libraryReady && cloud.ready && !cloud.connected}
        rule.runOnIdle{
            check(vm.trips.value.isEmpty() && !vm.studio.configured && !vm.studio.busy)
            check(!cloud.authorized && cloud.history.isEmpty() && !cloud.active && !cloud.privateMode)
            check(CloudAlerts.visible && cloud.options.alertEpoch.isEmpty())
        }
        check(vm.keys.get("ALONG").isNullOrEmpty())
        check(android.provider.Settings.Global.getInt(context.contentResolver,
            android.provider.Settings.Global.AIRPLANE_MODE_ON,0)==1)
        check(!context.publicInfoEnabled())
        started=true
    }

    @After fun release(){
        if(!started)return
        originalFlags?.let{flags->
            // An assertion in the shade must not leave SystemUI covering the next activity.
            try{
                automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                SystemClock.sleep(450)
            }finally{
                automation.serviceInfo=checkNotNull(automation.serviceInfo).apply{this.flags=flags}
            }
        }
        alarm?.let{item->
            ReminderScheduler(context).cancel(item)
            manager.cancel(item.hashCode())
        }
        CloudAlerts.stop(context)
        if(markerUsed){
            check(vm.keys.get("ALONG")==marker)
            vm.keys.delete("ALONG")
        }
        rule.runOnIdle{
            vm.go("旅行",true)
            record?.let{cloud.publish(it.key,null)}
            if(markerUsed)cloud.credentialsChanged()
        }
        savedTrip?.let{trip->
            runBlocking{
                val existing=vm.store.read(trip).trip
                check(existing.id==trip && existing.name==name)
                vm.repo.deleteTrip(existing)
            }
        }
        record?.let{stored?.discard(it)}
        media?.let{file->if(file.isFile)check(file.delete())}
    }

    private fun node(matcher:SemanticsMatcher):SemanticsNodeInteraction{
        rule.waitUntil(15_000){rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()}
        return rule.onNode(matcher)
    }
    private fun tag(key:String)=node(hasTestTag(key))
    private fun tap(text:String){
        val control=node(hasText(text))
        if(!control.isDisplayed())control.performScrollTo()
        control.assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitForIdle()
    }
    private fun shot(label:String){
        // Do not call Compose waitForIdle with a permission dialog or the
        // notification shade in front of an activity that may have stopped.
        SystemClock.sleep(560)
        val folder=File(context.cacheDir,"cloud80").apply{check(isDirectory || mkdirs())}
        val image=checkNotNull(automation.takeScreenshot())
        try{
            File(folder,label+".png").outputStream().use{
                check(image.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }finally{image.recycle()}
    }
    private fun awaitSystem(reason:String,condition:()->Boolean){
        val until=SystemClock.elapsedRealtime()+15_000
        while(!condition()){
            check(SystemClock.elapsedRealtime()<until){reason}
            SystemClock.sleep(90)
        }
    }
    private fun grantButton():AccessibilityNodeInfo?{
        val root=automation.rootInActiveWindow ?: return null
        val pkg=root.packageName?.toString()?.takeIf{it.endsWith("permissioncontroller")} ?: return null
        return root.findAccessibilityNodeInfosByViewId(pkg+":id/permission_allow_button")
            .firstOrNull{it.isVisibleToUser && it.isEnabled}
    }
    private fun grantNotifications(){
        check(checkNotNull(grantButton()).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        awaitSystem("Expected the debug app after allowing its reminders"){
            CloudAlerts.permission(context) && automation.rootInActiveWindow?.packageName==context.packageName
        }
        rule.waitForIdle()
    }
    private fun leaveApp(){
        rule.waitForIdle()
        check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
        awaitSystem("Activity did not enter the background"){
            !CloudAlerts.visible && automation.rootInActiveWindow?.packageName?.let{it!=context.packageName}==true
        }
    }
    // The launcher can stay active underneath the shade. On Android 16 some virtual
    // SystemUI nodes also expose their text only through the accessibility tree.
    private fun shadeLabel(title:String):AccessibilityNodeInfo?{
        if(Build.VERSION.SDK_INT>=33)automation.clearCache()
        fun matches(value:CharSequence?)=value?.toString()?.split('\n',',','，','·','•')
            ?.any{it.trim().trim('\u200e','\u200f')==title}==true
        fun find(node:AccessibilityNodeInfo):AccessibilityNodeInfo?{
            if(node.isVisibleToUser && matches(node.text))return node
            for(i in 0 until node.childCount){
                val child=node.getChild(i) ?: continue
                find(child)?.let{return it}
            }
            // A collapsed row can merge the title and body into its accessible label.
            return node.takeIf{it.isVisibleToUser && matches(it.contentDescription)}
        }
        val windows=automation.windows.sortedByDescending{it.isFocused || it.isActive}
        val roots=windows.mapNotNull{it.root}+listOfNotNull(automation.rootInActiveWindow)
        for(root in roots.distinctBy{it.windowId}){
            if(root.packageName?.toString()!="com.android.systemui")continue
            find(root)?.let{return it}
        }
        return null
    }
    private fun openShade(title:String,body:String,privatePlan:Boolean){
        fun notification()=manager.activeNotifications.singleOrNull{entry->
            entry.packageName==context.packageName &&
                entry.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()==title
        }?.notification
        awaitSystem("The app did not post the expected notification"){notification()!=null}
        val notice=checkNotNull(notification())
        check(notice.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()==body)
        check(notice.contentIntent!=null && (notice.flags and Notification.FLAG_AUTO_CANCEL)!=0)
        if(privatePlan)check(notice.visibility==Notification.VISIBILITY_PRIVATE && name !in body)
        val info=checkNotNull(automation.serviceInfo)
        originalFlags=info.flags
        info.flags=info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo=info
        check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS))
        val opened=SystemClock.elapsedRealtime()
        var reopened=false
        awaitSystem("Notification shade is missing the app alert"){
            val label=shadeLabel(title)
            if(label==null && !reopened && SystemClock.elapsedRealtime()-opened>4500){
                reopened=true
                automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                SystemClock.sleep(550)
                check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS))
            }
            label!=null
        }
    }
    private fun tapNotice(title:String){
        // System notifications can reorder and collapse our row after the screenshot.
        // Focus the matching node, then resolve its live clickable ancestor again.
        shadeLabel(title)?.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
        awaitSystem("No clickable notification row for the expected alert"){
            var action=shadeLabel(title) ?: return@awaitSystem false
            while(!action.isClickable)action=action.parent ?: return@awaitSystem false
            action.isEnabled && action.isVisibleToUser && action.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        awaitSystem("Tapping the notification did not reopen the app"){
            CloudAlerts.visible && automation.rootInActiveWindow?.packageName==context.packageName
        }
        rule.waitForIdle()
        awaitSystem("The opened notification was not dismissed"){
            manager.activeNotifications.none{it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()==title}
        }
    }

    @Test fun arrivalReminderUsesTheSavedTimeAndTheAndroidPermissionDialog(){
        check(Build.VERSION.SDK_INT>=33 && !CloudAlerts.permission(context)){"Run on a fresh API 33+ debug sandbox"}
        // Exercise the real trigger window, including early-delivery rejection.
        // Leave time for the Android permission sheet without changing device time.
        val start=ZonedDateTime.now(ZoneId.of("Asia/Shanghai")).plusMinutes(17).withSecond(0).withNano(0)
        val date=start.toLocalDate().toString()
        val itinerary=StructuredItinerary(tripName=name,startDate=date,timezone="Asia/Shanghai",
            days=listOf(ParsedDay(1,date=date,city="北京",items=listOf(
                ParsedItem("景山公园",startTime=start.toLocalTime().toString(),durationMinutes=65)
            ))))
        val trip=runBlocking{
            val key=vm.repo.importItinerary(itinerary)
            savedTrip=key
            vm.store.read(key)
        }
        val stop=trip.route.single()
        alarm=stop.id
        rule.runOnIdle{
            vm.choose(trip.trip.id)
            vm.select(trip.days.single().id)
            vm.go("日程",true)
        }
        rule.waitUntil(15_000){vm.book.value?.trip?.id==trip.trip.id}
        rule.runOnIdle{vm.edit("stop",stop.id)}
        tap("改天、照片和其他资料")
        val minutes=node(hasContentDescription("提前提醒分钟") and hasSetTextAction())
        minutes.performScrollTo().assertIsDisplayed().performTextReplacement("15")
        minutes.assertTextContains("15")
        Espresso.closeSoftKeyboard()
        minutes.performScrollTo().assertIsDisplayed()
        shot("reminder-minutes")
        node(hasText("保存")).assertIsEnabled().performClick()
        awaitSystem("No Android notification permission dialog"){grantButton()!=null}
        shot("reminder-permission")
        grantNotifications()
        rule.waitUntil(15_000){
            vm.screen=="日程" && vm.book.value?.stop(stop.id)?.let{it.reminderEnabled && it.reminderMinutesBefore==15}==true
        }
        val persisted=runBlocking{vm.store.read(trip.trip.id)}.stop(stop.id)
        check(persisted?.reminderEnabled==true && persisted.reminderMinutesBefore==15)
        val intent=Intent(context,ReminderReceiver::class.java).setData(Uri.fromParts("trip",stop.id,null))
        fun registered()=PendingIntent.getBroadcast(context,stop.id.hashCode(),intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        awaitSystem("The saved reminder was not scheduled"){registered()!=null}
        val pending=checkNotNull(registered())
        leaveApp()
        val at=start.minusMinutes(15).toInstant().toEpochMilli()
        check(at-System.currentTimeMillis()>2000)
        pending.send()
        SystemClock.sleep(1200)
        check(manager.activeNotifications.none{it.id==stop.id.hashCode()})
        SystemClock.sleep((at-System.currentTimeMillis()+500).coerceAtLeast(0))
        // Inexact device alarms may be batched. Deliver only the registered
        // PendingIntent and only after the real user-selected threshold.
        if(manager.activeNotifications.none{it.id==stop.id.hashCode()})pending.send()
        val local=start.format(java.time.format.DateTimeFormatter.ofPattern("MM/dd HH:mm OOOO"))
        openShade("行程提醒",stop.title+" · "+local,false)
        shot("trip-notification")
        tapNotice("行程提醒")
        rule.waitUntil(12_000){vm.book.value?.trip?.id==trip.trip.id && vm.screen=="日程"}
        tag("station:"+stop.id).assertIsDisplayed()
        shot("trip-notification-open")
        ReminderScheduler(context).cancel(stop.id)
        check(registered()==null)
        check(!cloud.connected && cloud.history.isEmpty())
    }

    /** Stage a complete local packet. The marker only names the isolated encrypted
     * test store, with no client identity, token or network registration. */
    private fun seed(includeImage:Boolean,cacheImage:Boolean=includeImage):CloudJob{
        check(!cloud.connected && !cloud.authorized && !context.publicInfoEnabled())
        val ref=handbookImages.single{it.caption=="太和殿"}
        val plan=buildJsonObject{
            put("tripName",name);put("timezone","Asia/Shanghai");put("currency","CNY")
            put("days",buildJsonArray{add(buildJsonObject{
                put("dayIndex",1);put("city","北京")
                put("items",buildJsonArray{add(buildJsonObject{
                    put("title","太和殿");put("type","SIGHTSEEING")
                    put("startTime","10:00");put("durationMinutes",45)
                    put("point",buildJsonObject{
                        put("name","太和殿");put("city","北京市");put("id","test-palace")
                        put("source","公开样本");put("role","SUBJECT");put("crs","WGS84")
                        put("lat",39.917389);put("lon",116.390712);put("confidence","high")
                    })
                    if(includeImage)put("photos",buildJsonArray{add(buildJsonObject{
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
            put("guide","## 从午门进入故宫\n沿中轴向北走，留意太和殿前的铜鼎与石雕。\n\n## 继续游览\n根据当日开放区域向北参观，留足返程时间。")
        }
        val base=CloudJob(id(),id(),"在北京看一看宫殿",System.currentTimeMillis(),
            remote="pln_"+id().replace("-",""),version=1,status="completed",hasResult=true,approved=true,
            sensitive=true,search=includeImage,resultStatus="completed",resultVersion=1,unread=true)
        val result=base.decodeResult(packet)
        val job=base.copy(brief=result.brief)
        check(job.confirmedFinal && !job.localOnly && !job.needsResult)
        if(cacheImage){
            val photo=result.bundle(job).photos.single().photo
            val bytes=context.assets.open("journey70/"+ref.file+".jpg").use{it.readBytes()}
            check(bytes.fingerprint()==photo.image && photo.image==ref.digest)
            val target=File(context.filesDir,"attachments/public61/"+ref.digest)
            check(!target.exists())
            media=target
            // Give only the byte verifier its own local write gate. The real
            // app's network/media lookup preferences remain disabled.
            val sandbox="proof-media-"+id()
            val ctx=object:ContextWrapper(context){
                override fun getSharedPreferences(name:String,mode:Int):SharedPreferences=
                    super.getSharedPreferences(if(name=="layers04")sandbox else name,mode)
            }
            try{
                check(ctx.getSharedPreferences("layers04",0).edit().putBoolean("research",true).commit())
                runBlocking{PhotoCache.accept(ctx,photo,bytes,publicWrites.generation())}
                check(photo.available(context,true) && !context.publicInfoEnabled())
            }finally{context.deleteSharedPreferences(sandbox)}
        }
        vm.keys.put("ALONG",marker)
        markerUsed=true
        val vault=CloudVault.create(context,CloudVault.owner(marker))
        stored=vault
        check(vault.identity==null && vault.list().isEmpty())
        vault.stageResult(job,packet)
        record=job
        rule.runOnIdle{cloud.credentialsChanged()}
        rule.waitUntil(15_000){cloud.ready && cloud.get(job.key)?.confirmedFinal==true}
        check(!cloud.connected && !cloud.authorized && vault.identity==null)
        return job
    }

    @Test fun backgroundCompletionReturnsToTheMatchingPrivatePlan(){
        val job=seed(false)
        rule.runOnIdle{
            // The deep link checks the in-memory account state before opening.
            cloud.authorizedForSubmission()
            vm.go("设置")
        }
        tap("AI 和地图服务")
        val toggle=tag("cloud:switch:规划完成提醒")
        toggle.performScrollTo().assertIsDisplayed().assertIsOff().performClick()
        if(!CloudAlerts.permission(context)){
            awaitSystem("Missing permission request for the test notification"){grantButton()!=null}
            grantNotifications()
        }
        rule.waitUntil(15_000){CloudAlerts.enabled(context,cloud.options.alertEpoch)}
        toggle.assertIsOn()
        val epoch=cloud.options.alertEpoch
        val alias=cloudWatchId(epoch,job.key,job.version)
        check(cloud.history.noticeTarget(epoch,alias,System.currentTimeMillis())?.key==job.key)
        rule.runOnIdle{vm.go("规划记录")}
        tag("cloud:history").assertIsDisplayed()
        leaveApp()
        CloudAlerts.post(context,epoch,alias)
        openShade("旅行规划已完成","打开沿途，查看最新攻略与日程。",true)
        shot("cloud-notification")
        tapNotice("旅行规划已完成")
        rule.waitUntil(20_000){
            vm.screen=="规划进度" && cloud.noticeTap==null && cloud.selected==job.key &&
                cloud.detail?.brief?.digest==job.brief?.digest && cloud.selectedJob?.unread==false
        }
        tag("cloud:tab-guide").assertIsDisplayed()
        rule.onAllNodesWithText("从午门进入故宫",substring=true).onFirst().assertIsDisplayed()
        shot("cloud-notification-open")
        rule.runOnIdle{vm.back()}
        tag("cloud:history").assertIsDisplayed()
        rule.activityRule.scenario.recreate()
        rule.waitForIdle()
        check(vm.screen=="规划记录" && cloud.noticeTap==null)
        check(!cloud.connected && checkNotNull(stored).identity==null)
    }

    @Test fun disabledLookupExplainsMissingImagesWithoutBlockingTheGuide(){
        val job=seed(includeImage=true,cacheImage=false)
        check(job.brief?.pictures==1)
        rule.runOnIdle{vm.go("旅行",true)}
        tag("cloud:home").assertIsDisplayed().performClick()
        tag("cloud:tab-guide").assertIsDisplayed()
        rule.waitUntil(15_000){cloud.resources.photos.containsKey(job.key) && cloud.resources.loading[job.key]!=true}
        tag("cloud:tab-map").performClick()
        val message=hasText("1 张配图未保存在本机。公开资料查询已关闭。")
        tag("cloud:detail").performScrollToNode(message)
        node(message).assertIsDisplayed()
        rule.onAllNodesWithText("重试其余图片").assertCountEquals(0)
        rule.waitUntil(15_000){rule.onAllNodesWithText("正在绘制地图",substring=true).fetchSemanticsNodes().isEmpty()}
        shot("cloud-images-unavailable")
        tag("cloud:tab-guide").performClick()
        rule.onAllNodesWithText("从午门进入故宫",substring=true).onFirst().assertIsDisplayed()
        check(!context.publicInfoEnabled() && !cloud.connected && cloud.resources.photos[job.key].isNullOrEmpty())
        check(checkNotNull(stored).identity==null)
    }

    @Test fun homeProgressToGalleryAndLicensedPhotoSource(){
        val job=seed(true)
        val running=job.copy(status="running",progress="正在整理故宫游览顺序",hasResult=false,
            resultStatus="",resultVersion=null,brief=null,unread=false)
        rule.runOnIdle{
            cloud.publish(job.key,running)
            vm.go("旅行",true)
        }
        tag("cloud:home").assertIsDisplayed()
        node(hasContentDescription("查看规划进度")).assertIsDisplayed()
        shot("home-running")
        rule.runOnIdle{cloud.publish(job.key,job)}
        tag("cloud:home").assertTextContains(name).assertIsDisplayed()
        shot("home-completed")
        tag("cloud:home").assertIsDisplayed().performClick()
        tag("cloud:tab-guide").assertIsDisplayed()
        rule.waitUntil(20_000){
            cloud.selected==job.key && cloud.selectedJob?.unread==false &&
                cloud.resources.photos[job.key]?.size==1 && cloud.resources.loading[job.key]!=true
        }
        val photo=checkNotNull(cloud.resources.photos[job.key]).single()
        val ref=handbookImages.single{it.caption=="太和殿"}
        check(photo.source==ref.source && photo.licenseUrl==ref.terms &&
            ref.author in photo.label && ref.license in photo.label)
        tag("cloud:tab-map").performClick()
        tag("cloud:detail").performScrollToNode(hasTestTag("guide-photos"))
        val item=node(hasContentDescription(photo.label)).performScrollTo().assertIsDisplayed()
        rule.waitUntil(15_000){rule.onAllNodesWithText("正在绘制地图",substring=true).fetchSemanticsNodes().isEmpty()}
        shot("cloud-gallery")
        item.performClick()
        tag("viewer-photo-0").assertIsDisplayed()
        shot("cloud-viewer")
        node(hasText(photo.label)).performClick()
        node(hasText("原图来源")).assertIsDisplayed()
        node(hasText("许可说明")).assertIsDisplayed()
        shot("cloud-credit")
        node(hasContentDescription("关闭图片")).performClick()
        tag("cloud:tab-map").assertIsSelected()
        check(!context.publicInfoEnabled() && !cloud.connected && checkNotNull(stored).identity==null)
    }
}
