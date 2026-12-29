package com.example.tripexecutor.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.example.tripexecutor.MainActivity
import com.example.tripexecutor.R
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.*
import com.example.tripexecutor.provider.*
import dagger.hilt.android.EntryPointAccessors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun Context.reviewAllowed()=publicInfoEnabled() && autoRoutesEnabled() &&
    !getSharedPreferences("travel-local-v1",0).getBoolean("offline",false)

/** Switching off and back on cannot implicitly restore a previous grant,
 * even after process death or before the next worker gets a network. */
internal fun Context.reviewConsent()=getSharedPreferences("travel-local-v1",0).getLong("reviewEpoch",0).toString()+
    "/"+getSharedPreferences("layers04",0).getLong("reviewEpoch",0)

/** An already-started check can finish after pause or permission withdrawal. */
internal fun DepartureGrant.permitsRiskNotice(settings:CloudOptions,authorized:Boolean,consentNow:String,
    enabled:Boolean,pausing:Boolean,permitted:Boolean)=alerts && permitted && enabled && consentNow==consent &&
    authorized && !settings.revoked && !settings.revoking && !settings.localOnly && !pausing &&
    action==null && state in setOf("active","done")

/** Match the device's fact validity even if no background job runs at midnight.
 * Use the destination's next local midnight, not a fixed 24-hour interval. */
internal fun DepartureFact.riskNoticeUntil(now:Long,expires:Long):Long?{
    if(!isRisk(now) || expires<=now)return null
    val until=validUntil?.takeIf{it in 1..Long.MAX_VALUE/1000} ?: return null
    val end=runCatching{java.time.LocalDate.parse(day).plusDays(1)
        .atStartOfDay(java.time.ZoneId.of(zone)).toInstant().toEpochMilli()}.getOrNull() ?: return null
    return minOf(expires,end,until*1000).takeIf{it>now}
}

/** One encrypted list per account. Serialise the foreground and scheduled
 * workers even when they opened different handles to that vault. No trip
 * identifiers, facts, coordinates or secrets in WorkManager. */
internal object DepartureMonitor {
    private const val NAME="along.review.receipts"
    private const val CHANNEL="along_review"
    private val lock=Mutex()
    private val pendingStops=PendingReviewStops()
    val changed=MutableStateFlow(0L)
    private fun alias(g:DepartureGrant)="along-review-"+(g.grant+g.revision).encodeToByteArray().fingerprint()
    private fun manager(ctx:Context)=ctx.getSystemService(NotificationManager::class.java)
    fun clear(ctx:Context,g:DepartureGrant)=manager(ctx).cancel(alias(g),800)
    fun dismissAll(ctx:Context){
        runCatching{manager(ctx).activeNotifications.filter{it.tag?.startsWith("along-review-")==true}.forEach{
            manager(ctx).cancel(it.tag,800)
        }}
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun alerts(ctx:Context,vault:CloudVault,g:DepartureGrant,b:Book?,now:Long):DepartureGrant{
        fun allowed()=g.permitsRiskNotice(vault.options(),vault.hasSegmentAuthorization,ctx.reviewConsent(),
            ctx.reviewAllowed(),pendingStops.waiting(g.grant),CloudAlerts.permission(ctx) &&
                manager(ctx).areNotificationsEnabled() &&
                manager(ctx).getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE)
        val active=if(!g.alerts || b==null || !allowed())emptyList()
            else g.visibleFacts(b,now).mapNotNull{f->f.riskNoticeUntil(now,g.expires)?.let{f to it}}
        val ids=active.mapTo(mutableSetOf()){it.first.fingerprint()}
        if(ids.isEmpty()){
            clear(ctx,g)
            return g.copy(notified=emptySet())
        }
        if(ids==g.notified)return g
        if(g.notified.isNotEmpty())clear(ctx,g)
        if((ids-g.notified).isNotEmpty() && !CloudAlerts.visible){
            manager(ctx).createNotificationChannel(NotificationChannel(CHANNEL,"行前变化",NotificationManager.IMPORTANCE_DEFAULT))
            val open=PendingIntent.getActivity(ctx,800,Intent(ctx,MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val until=active.minOf{it.second}
            val note=NotificationCompat.Builder(ctx,CHANNEL).setSmallIcon(R.drawable.ic_app)
                .setContentTitle("有行前变化需要确认").setContentText("打开沿途，在清单里查看复核结果。")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(open)
                .setTimeoutAfter((until-System.currentTimeMillis()).coerceAtLeast(1L)).setAutoCancel(true).build()
            if(!allowed() || System.currentTimeMillis()>=until)return g.copy(notified=emptySet())
            if(!CloudAlerts.visible)manager(ctx).notify(alias(g),800,note)
        }
        return g.copy(notified=ids)
    }

    private fun schedule(ctx:Context,grants:List<DepartureGrant>,now:Long,fromWorker:Boolean=false){
        val earliest=grants.mapNotNull{g->
            when{
                g.failures>=4 && g.action!="stop"->null
                g.retry>0->g.retry
                g.action!=null->now+30_000L
                g.state=="active"->g.next+20_000L
                else->null
            }?.coerceAtMost(g.expires)
        }.minOrNull()
        val work=WorkManager.getInstance(ctx)
        if(earliest==null){if(!fromWorker)work.cancelUniqueWork(NAME);return}
        val request=OneTimeWorkRequestBuilder<DepartureSyncWorker>()
            .setInitialDelay((earliest-now).coerceAtLeast(30_000L),TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniqueWork(NAME,if(fromWorker)ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,request)
    }

    private fun save(ctx:Context,vault:CloudVault,rows:List<DepartureGrant>,fromWorker:Boolean=false){
        vault.departures(rows)
        changed.value++
        schedule(ctx,rows,System.currentTimeMillis(),fromWorker)
    }

    suspend fun read(vault:CloudVault)=withContext(Dispatchers.IO){lock.withLock{vault.departures()}}

    /** Suppress duplicate local forecast requests while Tokyo owns those
     * exact dates, even if the phone missed the acknowledgement. */
    suspend fun covered(ctx:Context,dao:AppDao):Set<Pair<String,String>> = withContext(Dispatchers.IO){
        if(!ctx.reviewAllowed())return@withContext emptySet()
        val owner=SecureKeyStore(ctx).get("ALONG")?.let{CloudVault.owner(it)} ?: return@withContext emptySet()
        val vault=CloudVault.existing(ctx,owner) ?: return@withContext emptySet()
        if(!vault.hasSegmentAuthorization || vault.options().let{it.revoking || it.revoked || it.localOnly})
            return@withContext emptySet()
        lock.withLock{
            val now=System.currentTimeMillis()
            val grants=vault.departures().filter{it.expires>now && it.consent==ctx.reviewConsent()}
            if(grants.isEmpty())return@withLock emptySet()
            val jobs=vault.list().associateBy{it.key}
            grants.flatMap{g->
                val b=if(g.matches(jobs[g.key]))readBook(dao,g.trip) else null
                if(b!=null && b.reviewable())g.coveredCities(b,now) else emptySet()
            }
                .mapNotNull{s->DepartureChecks.city(s.substringBefore('|'))?.first?.let{it to s.substringAfter('|')}}
                .toSet()
        }
    }

    suspend fun submit(ctx:Context,service:CloudSync,value:DepartureGrant,dao:AppDao){
        pendingStops.submitting(value){
            withContext(Dispatchers.IO){
                lock.withLock{
                    val list=service.vault.departures()
                    val old=list.singleOrNull{it.trip==value.trip}
                    require(value.action=="start" && old==null || value.action!="start" && old?.grant==value.grant)
                    val next=if(old==null)value else old.command(requireNotNull(value.action))
                    if(next.action!="stop")require(ctx.reviewAllowed())
                    save(ctx,service.vault,list.filterNot{it.trip==value.trip}+next)
                    if(next.action in setOf("pause","stop"))clear(ctx,next)
                }
            }
        }
        refresh(ctx,service,dao,value.grant)
    }

    private suspend fun readBook(dao:AppDao,id:String):Book?=dao.departureBook(id)

    suspend fun refresh(ctx:Context,client:CloudSync,dao:AppDao,manual:String?=null,fromWorker:Boolean=false)=withContext(Dispatchers.IO){
        lock.withLock{
            val vault=client.vault
            val before=vault.departures()
            if(before.isEmpty())return@withLock
            val jobs=vault.list().associateBy{it.key}
            val now=System.currentTimeMillis()
            val offline=ctx.getSharedPreferences("travel-local-v1",0).getBoolean("offline",false)
            val after=mutableListOf<DepartureGrant>()
            var issue:CloudFailure?=null
            for(saved in before){
                ensureActive()
                val b=readBook(dao,saved.trip)
                val current=jobs[saved.key]
                if(saved.expires<=now){clear(ctx,saved);continue}
                if(pendingStops.waiting(saved.grant)){after+=saved;continue}
                val permitted=ctx.reviewAllowed() && ctx.reviewConsent()==saved.consent && b!=null && b.reviewable() && saved.matches(current) &&
                    saved.revision==b.departureStamp()
                var g=if(permitted)saved else saved.command("stop")
                val due=g.grant==manual || now>=g.retry && (g.failures<4 || g.action=="stop") && (g.action!=null ||
                    g.state=="active" && g.next<=now && now>=g.synced+30_000L && g.failures<4)
                if(!offline && due){
                    try{
                        val packet=client.checkDeparture(g)
                        ensureActive()
                        val next=g.decode(packet,System.currentTimeMillis())
                        if(next==null){clear(ctx,g);continue}
                        fun allowed()=!pendingStops.waiting(saved.grant) && next.consent==ctx.reviewConsent() &&
                            ctx.reviewAllowed() && vault.hasSegmentAuthorization &&
                            vault.options().let{!it.revoking && !it.revoked && !it.localOnly}
                        val pausing=g.action=="pause" || next.state=="paused"
                        if(current!=null && !pausing && next.matches(current) && allowed()){
                            try{
                                client.retainDepartures(current,next,packet,{readBook(dao,saved.trip)},::allowed)
                            }catch(c:CancellationException){throw c}
                            catch(_:Exception){ /* An unreadable optional line never hides a warning. */ }
                        }
                        g=if(pausing)next.copy(facts=saved.facts) else next
                    }catch(c:CancellationException){throw c}
                    catch(e:Exception){
                        val failure=e as? CloudFailure
                        if(failure?.code in setOf(403,404,409,422)){
                            clear(ctx,g)
                            if(g.grant==manual && g.action!="stop")issue=if(failure?.code==422)
                                CloudFailure("原稿保留期内没有需要复核的日期，已保留本机核对。",true) else failure
                            continue
                        }
                        val count=g.failures+1
                        val wait=when(count){1->60_000L;2->300_000L;else->3_600_000L}
                        g=g.copy(failures=count,retry=now+wait)
                        if(g.grant==manual)issue=CloudFailure(if(g.action=="stop")
                            "停止尚未确认，恢复联网后继续确认。" else "暂未同步，保留上次结果。")
                    }
                }
                // The trip or switch may change while a network read is in flight.
                val latest=if(due)readBook(dao,g.trip) else b
                if(pendingStops.waiting(saved.grant)){after+=saved;continue}
                if(latest==null || !ctx.reviewAllowed() || g.consent!=ctx.reviewConsent() ||
                    !latest.reviewable() || g.revision!=latest.departureStamp())
                    g=if(g.action=="stop")g else saved.command("stop")
                after+=alerts(ctx,vault,g,latest,System.currentTimeMillis())
            }
            if(vault.options().let{it.revoked || it.revoking} || !vault.hasSegmentAuthorization)return@withLock
            if(after!=before)save(ctx,vault,after,fromWorker)
            else if(!offline && fromWorker)schedule(ctx,after,now,true)
            issue?.let{throw it}
        }
    }
}

class DepartureSyncWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val ctx=applicationContext
        try{
            val keys=SecureKeyStore(ctx)
            val owner=keys.get("ALONG")?.let{CloudVault.owner(it)} ?: return@withContext Result.success()
            val vault=CloudVault.existing(ctx,owner) ?: return@withContext Result.success()
            val prefs=vault.options()
            if(prefs.revoked || prefs.revoking || prefs.localOnly || !vault.hasSegmentAuthorization ||
                ctx.getSharedPreferences("travel-local-v1",0).getBoolean("offline",false))return@withContext Result.success()
            val dao=EntryPointAccessors.fromApplication(ctx,DepartureData::class.java).dao()
            val sync=CloudSync(vault,CloudHttps(owner){keys.get("ALONG")})
            DepartureMonitor.refresh(ctx,sync,dao,fromWorker=true)
            Result.success()
        }catch(c:CancellationException){throw c}
        catch(_:Exception){if(runAttemptCount<2)Result.retry() else Result.failure()}
    }
}
