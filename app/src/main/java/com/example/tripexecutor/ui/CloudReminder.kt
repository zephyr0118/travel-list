package com.example.tripexecutor.ui

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import com.example.tripexecutor.MainActivity
import com.example.tripexecutor.R
import com.example.tripexecutor.data.fingerprint
import com.example.tripexecutor.platform.SecureKeyStore
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import java.util.concurrent.TimeUnit

internal enum class CloudNotice { READY, RETRY, FINISH }

internal fun CloudJob.noticeCandidate(now:Long)=!legacy && !localOnly && accepted && !requiresAction &&
    command==null && now-created in 0L until CLOUD_TTL_MILLIS &&
    (status in setOf("running","queued") || status=="completed" && needsResult)

internal fun CloudJob.noticeResponse(packet:JsonObject):CloudNotice {
    if(packet.cloudString("id")!=remote || packet.cloudString("sessionId")!=session ||
        packet.cloudLong("version")!=version.toLong())return CloudNotice.FINISH
    val next=advanceCloud(packet)
    return when{
        next.status=="completed" && packet.cloudBool("hasResult")==true && !next.inFlight->CloudNotice.READY
        next.status in setOf("queued","running","completed")->CloudNotice.RETRY
        else->CloudNotice.FINISH
    }
}

internal fun cloudWatchId(epoch:String,key:String,version:Int)=
    (epoch+"/"+key+"/"+version).encodeToByteArray().fingerprint()

private const val RECEIPT_ACTION=".OPEN_TRAVEL_COMPLETION"
private val receiptAlias=Regex("[0-9a-f]{64}")

/** An opaque one-version lookup, never permission to retrieve a trip.
 * A previous release's launcher PendingIntent remains an ordinary launch. */
internal fun Context.receiptIntent(alias:String):Intent{
    require(receiptAlias.matches(alias))
    return Intent(this,MainActivity::class.java).setAction(packageName+RECEIPT_ACTION)
        .putExtra(CloudAlerts.ALIAS,alias)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
}

internal fun Intent.receiptAliasFor(app:String):String?{
    if(action!=app+RECEIPT_ACTION || component?.packageName!=app ||
        component?.className!=MainActivity::class.java.name || type!=null || data!=null)return null
    return runCatching{if(clipData==null)getStringExtra(CloudAlerts.ALIAS)?.takeIf(receiptAlias::matches) else null}
        .getOrNull()
}

internal fun List<CloudJob>.noticeTarget(epoch:String,alias:String,now:Long):CloudJob?{
    if(epoch.isBlank() || !receiptAlias.matches(alias))return null
    return singleOrNull{job->
        !job.localOnly && !job.legacy && job.accepted && !job.requiresAction && job.command==null &&
            now-job.created in 0L until CLOUD_TTL_MILLIS && (job.confirmedFinal || job.noticeCandidate(now)) &&
            cloudWatchId(epoch,job.key,job.version)==alias
    }
}

/** Wait for the local inbox and Room before consuming the click. Activity
 * recreation can retain the pending reference but cannot replay navigation.
 * Never present an itinerary while the device or application is locked. */
@Composable internal fun OpenCloudNotice(vm:MainViewModel){
    val cloud=vm.cloud
    val alias=cloud.noticeTap ?: return
    if(!cloud.ready || !vm.libraryReady || !LocalWindowInfo.current.isWindowFocused)return
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle,alias){
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            val ctx=vm.context
            if(ctx.getSystemService(KeyguardManager::class.java).isDeviceLocked || cloud.noticeTap!=alias)
                return@repeatOnLifecycle
            cloud.noticeTap=null
            val epoch=cloud.options.alertEpoch
            if(!cloud.canSync || !cloud.authorized || !CloudAlerts.enabled(ctx,epoch))return@repeatOnLifecycle
            val selected=cloud.history.noticeTarget(epoch,alias,System.currentTimeMillis()) ?: return@repeatOnLifecycle
            if(vm.screen!="规划进度" || cloud.selected!=selected.key)cloud.open(selected)
            else if(selected.needsSync)cloud.refresh(selected.key)
        }
    }
}

/** Only a random, non-authorizing generation and a salted reference go into
 * WorkManager. No trip, server task ID, session ID, request text or key. */
internal object CloudAlerts {
    private const val TAG="travel-completion"
    private const val CHANNEL="along_plans"
    private const val ID=700
    const val EPOCH="notice_generation"
    const val ALIAS="notice_reference"
    private fun prefs(ctx:Context)=ctx.getSharedPreferences("travel-local-v1",0)
    private fun manager(ctx:Context)=ctx.getSystemService(NotificationManager::class.java)
    @Volatile var visible=false
    fun permission(ctx:Context)=Build.VERSION.SDK_INT<33 ||
        ContextCompat.checkSelfPermission(ctx,Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED
    fun allowed(ctx:Context)=permission(ctx) && manager(ctx).areNotificationsEnabled() &&
        manager(ctx).getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
    fun enabled(ctx:Context,epoch:String)=epoch.isNotBlank() && prefs(ctx).getString(EPOCH,null)==epoch &&
        !prefs(ctx).getBoolean("offline",false)
    fun start(ctx:Context,epoch:String){
        require(epoch.isNotBlank())
        prefs(ctx).edit().putString(EPOCH,epoch).apply()
    }
    fun stop(ctx:Context){
        if(!prefs(ctx).contains(EPOCH))return
        prefs(ctx).edit().remove(EPOCH).apply()
        runCatching{WorkManager.getInstance(ctx).cancelAllWorkByTag(TAG)}
        dismiss(ctx)
    }
    fun dismiss(ctx:Context){runCatching{manager(ctx).cancel(TAG,ID)}}
    fun update(ctx:Context,epoch:String,prior:CloudJob?,next:CloudJob?){
        if(!enabled(ctx,epoch))return
        val now=System.currentTimeMillis()
        val before=prior?.takeIf{it.noticeCandidate(now)}?.let{cloudWatchId(epoch,it.key,it.version)}
        val after=next?.takeIf{it.noticeCandidate(now)}?.let{cloudWatchId(epoch,it.key,it.version)}
        if(before==after)return
        runCatching{
            val scheduler=WorkManager.getInstance(ctx)
            if(before!=null)scheduler.cancelUniqueWork(TAG+before)
            if(after!=null){
                val request=OneTimeWorkRequestBuilder<CloudCompletionWorker>()
                    .addTag(TAG)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setInitialDelay(45,TimeUnit.SECONDS)
                    .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS)
                    .setInputData(workDataOf(EPOCH to epoch,ALIAS to after)).build()
                scheduler.enqueueUniqueWork(TAG+after,ExistingWorkPolicy.KEEP,request)
            }
        }
    }
    fun contentIntent(ctx:Context,alias:String):PendingIntent=
        PendingIntent.getActivity(ctx,ID,ctx.receiptIntent(alias),
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    @android.annotation.SuppressLint("MissingPermission")
    fun post(ctx:Context,epoch:String,alias:String){
        if(visible || !enabled(ctx,epoch) || !allowed(ctx))return
        val manager=manager(ctx)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"规划完成",NotificationManager.IMPORTANCE_DEFAULT))
        val open=contentIntent(ctx,alias)
        val notification=NotificationCompat.Builder(ctx,CHANNEL).setSmallIcon(R.drawable.ic_app)
            .setContentTitle("旅行规划已完成").setContentText("打开沿途，查看最新攻略与日程。")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build()
        if(!visible && enabled(ctx,epoch))manager.notify(TAG,ID,notification)
    }
}

/** A short, read-only status check. The worker cannot create, enroll,
 * command or modify a trip, and never substitutes for the remote planner. */
class CloudCompletionWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val ctx=applicationContext
        val epoch=inputData.getString(CloudAlerts.EPOCH) ?: return@withContext Result.success()
        val alias=inputData.getString(CloudAlerts.ALIAS) ?: return@withContext Result.success()
        fun active()=!isStopped && CloudAlerts.enabled(ctx,epoch) && CloudAlerts.allowed(ctx)
        if(!active() || CloudAlerts.visible)return@withContext Result.success()
        try{
            val keys=SecureKeyStore(ctx)
            val owner=keys.get("ALONG")?.let{CloudVault.owner(it)} ?: return@withContext Result.success()
            if(!active())return@withContext Result.success()
            val vault=CloudVault.existing(ctx,owner) ?: return@withContext Result.success()
            val options=vault.options()
            if(options.revoking || options.revoked || options.localOnly || options.alertEpoch!=epoch)
                return@withContext Result.success()
            val identity=vault.identity?.takeIf{it.token!=null} ?: return@withContext Result.success()
            val job=vault.list().firstOrNull{it.noticeCandidate(System.currentTimeMillis()) &&
                cloudWatchId(epoch,it.key,it.version)==alias} ?: return@withContext Result.success()
            val transport=CloudHttps(owner){if(active() && !CloudAlerts.visible)keys.get("ALONG") else null}
            val answer=withTimeoutOrNull(42_000){
                transport.request(CloudRequest("GET","/plans/"+job.remote),identity)
            } ?: return@withContext Result.retry()
            ensureActive()
            if(!active() || CloudAlerts.visible)return@withContext Result.success()
            when(job.noticeResponse(answer)){
                CloudNotice.READY->{CloudAlerts.post(ctx,epoch,alias);Result.success()}
                CloudNotice.RETRY->Result.retry()
                CloudNotice.FINISH->Result.success()
            }
        }catch(e:CancellationException){throw e}
        catch(e:CloudFailure){if(e.permanent)Result.success() else Result.retry()}
        catch(_:java.io.IOException){if(active())Result.retry() else Result.success()}
        catch(_:Exception){Result.success()}
    }
}

private fun CloudPlan.setAlerts(value:Boolean){
    val ctx=vm.context
    if(!value)CloudAlerts.stop(ctx)
    if(!canSync || !ready)return
    if(value && !CloudAlerts.allowed(ctx)){
        vm.report("系统通知未开启。可以在系统设置里允许沿途发送通知。")
        return
    }
    launchWork{
        val epoch=if(value)UUID.randomUUID().toString() else ""
        saveOptions{it.copy(alertEpoch=epoch)}
        if(value && canSync && options.alertEpoch==epoch){
            CloudAlerts.start(ctx,epoch)
            history.forEach{CloudAlerts.update(ctx,epoch,null,it)}
        }
        vm.report(if(value)"已开启规划完成提醒" else "已关闭规划完成提醒")
    }
}

@Composable internal fun CloudAlertSetting(vm:MainViewModel){
    val cloud=vm.cloud
    val request=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){allowed->
        if(allowed)cloud.setAlerts(true) else vm.report("系统未允许通知，仍可回到沿途查看结果。")
    }
    val enabled=CloudAlerts.enabled(vm.context,cloud.options.alertEpoch)
    CloudToggle("规划完成提醒","切到后台后按系统调度查询进度。通知隐藏旅行内容，省电或断网时可能延后。",enabled){value->
        if(value && !CloudAlerts.permission(vm.context))request.launch(Manifest.permission.POST_NOTIFICATIONS)
        else cloud.setAlerts(value)
    }
}
