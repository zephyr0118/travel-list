package com.example.tripexecutor.ui

import android.content.Context
import androidx.compose.runtime.snapshotFlow
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.DepartureChecks
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.collect
import java.time.Instant
import java.time.Duration

/** Never send names, private pins or a newly invented endpoint. An eligible
 * old result must already have a server capability for this exact leg. */
internal fun CloudJob.mayFillStored(now:Long)=routeEdition<90 && approved && reviewable() &&
    permitsSegment(now) && intent=="plan" && editedVersion==null

internal data class StoredCheck(
    val view:SegmentView,val from:ItemEntity,val to:ItemEntity,
    val mode:String,val priority:Int,val expiresAt:Long?
){
    val key:String get()=listOf(view.link.stamp,view.link.id,mode,view.window.at,view.link.zone,
        if(expiresAt==null)"missing" else "before-trip").joinToString("/").encodeToByteArray().fingerprint()
}

internal fun Book.storedChecks(job:CloudJob,links:Map<String,SegmentLink>,
    saved:Map<String,List<CloudApproach>>,now:Long):List<StoredCheck>{
    if(!job.mayFillStored(now) || job.resourceTrip!=trip.id || !reviewable())return emptyList()
    val at=Instant.ofEpochMilli(now)
    return buildList{
        for(day in days){
            for((a,z) in on(day.id).filter{it.status!=ItemStatus.SKIPPED}.zipWithNext()){
                if(z.status!=ItemStatus.PLANNED || a.status==ItemStatus.COMPLETED || skippedOrigin(z) ||
                    a.sameBuildingAs(z) || a.deliversTo(z) || z.preferredMode()!=null)continue
                val stamp=z.stationSources()?.incomingReceipt ?: continue
                val link=links[stamp] ?: continue
                val mode=link.mode
                if(!link.allows(mode))continue
                val view=link.display(a,z,this@storedChecks,saved[stamp].orEmpty()) ?: continue
                val departure=view.window.at?.toInstant()
                if(departure==null && (day.date!=null || mode !in setOf("步行","骑行")) ||
                    departure!=null && !departure.isAfter(at))continue
                val known=SegmentChoices(view.known,now).measured(mode)
                val proof=known?.proof
                if(proof!=null && (!proof.expired(now) || known.line.checkedAt>now))continue
                val gap=gapTo(a,z)
                val net=plannedApproach(z)?.let{gap?.minus(z.requiredTravel(it))}
                val rank=ChangedConnection(a,z,ConnectionCause.ENDPOINT,null,gap,net,false).routePriority()
                val critical=rank==0 || z.lastEntry!=null || z.reserved() || proof?.night==true ||
                    net!=null && net<=10 && mode in setOf("公交","驾车","打车")
                if(proof!=null && (!critical || departure==null || Duration.between(at,departure)>Duration.ofHours(3)))continue
                // A missing route is considered once per receipt/window. A
                // critical route has at most one separate pre-departure refresh.
                add(StoredCheck(view,a,z,mode,rank,proof?.validUntil))
            }
        }
    }.distinctBy{it.key}.sortedWith(compareBy<StoredCheck>{it.priority}.thenBy{it.view.window.at?.toInstant()})
}

internal fun StoredCheck.bound(book:Book?)=book!=null && book.reviewable() &&
    book.stop(from.id)==from && book.stop(to.id)==to && book.departureFor(to)==from &&
    view.window==view.link.window(book,from) && view.link.accepts(from,to)

internal fun StoredCheck.unchanged(context:Context,book:Book):Boolean{
    if(!bound(book))return false
    val day=book.day(from.dayId) ?: return false
    val origin=from.mapCity() ?: from.city ?: day.primaryCity
    val destination=to.mapCity() ?: to.city ?: day.primaryCity
    val a=view.link.prior.point
    val z=view.link.next.point
    fun manual(leaving:Boolean)=ChosenAccess.key(from,to,leaving,if(leaving)a else z,if(leaving)z else a,
        if(leaving)origin else destination)?.let{ChosenAccess.stored(context,it)}!=null
    return !manual(true) && !manual(false) && PublicData.choice(context,from,origin)==null &&
        PublicData.choice(context,to,destination)==null
}

/** One foreground coordinator per account, independent of which screen is
 * on top. Claim before dispatch, never on composition. A lost HTTP response
 * is not a reason to submit the same public query on the next cold start. */
internal suspend fun CloudPlan.observeStoredRoutes(){
    val ctx=vm.context
    val dao=vm.db.dao()
    var coolUntil=0L
    val pulse=kotlinx.coroutines.flow.flow{while(currentCoroutineContext().isActive){emit(Unit);delay(900_000L)}}
    combine(pulse,DepartureChecks.changes,snapshotFlow{
        if(ready && connected && canSync && authorizedForSegment && !options.localOnly)
            history.filter{it.mayFillStored(System.currentTimeMillis())}.map{it.key to it.resultKey}
        else emptyList()
    }){_,_,keys->keys}.conflate().collect{keys->
        if(keys.isEmpty() || !ctx.reviewAllowed() || coolUntil>System.currentTimeMillis())return@collect
        val client=requireService()
        val consent=ctx.reviewConsent()
        fun permitted(job:CloudJob)=ready && connected && canSync && authorizedForSegment &&
            !options.localOnly && ctx.reviewAllowed() && ctx.reviewConsent()==consent &&
            get(job.key)?.let{it.resourceTrip==job.resourceTrip && it.remote==job.remote && it.sameReceipt(job) &&
                it.mayFillStored(System.currentTimeMillis())}==true
        for((key,result) in keys){
            val job=get(key)?.takeIf{it.resultKey==result} ?: continue
            val id=job.resourceTrip ?: continue
            try{
                if(!permitted(job))continue
                val grants=DepartureMonitor.read(client.vault)
                if(grants.any{it.trip==id && it.expires>System.currentTimeMillis()})continue
                val queue=withContext(Dispatchers.IO){
                    val book=dao.departureBook(id) ?: return@withContext emptyList()
                    if(!book.reviewable())return@withContext emptyList()
                    val links=client.read(job,edits=false).bundle(job).segments
                    val saved=decodeSegments(job,links.values,client.vault.segments(job))
                    book.storedChecks(job,links,saved,System.currentTimeMillis())
                }
                var received=false
                try{
                    for(task in queue){
                        currentCoroutineContext().ensureActive()
                        if(!permitted(job))break
                        suspend fun matches()=withContext(Dispatchers.IO){
                            val b=dao.departureBook(id)
                            b!=null && task.unchanged(ctx,b) && client.vault.departures().none{it.trip==id}
                        }
                        if(!matches())continue
                        val claimed=withContext(Dispatchers.IO){client.vault.claimStoredCheck(job,task.key)}
                        if(!claimed || !permitted(job) || !matches())continue
                        try{
                            val packet=client.compareSegment(job,task.view,task.mode,false)
                            if(!permitted(job))continue
                            val checked=withContext(Dispatchers.Default){
                                task.view.link.decode(job,packet,task.mode,task.view.window)
                            } ?: continue
                            if(!permitted(job))continue
                            val kept=withContext(Dispatchers.IO){
                                // Decoding can race a reschedule, deletion or revoked consent.
                                if(!matches() || !ctx.reviewAllowed() || ctx.reviewConsent()!=consent)return@withContext false
                                val at=System.currentTimeMillis()
                                if(checked.proof?.expired(at)!=false || checked.line.checkedAt>at)return@withContext false
                                client.vault.keepNewerSegment(job,packet)
                                true
                            }
                            if(kept)received=true
                        }catch(f:CloudFailure){
                            if(f.code==429 || !f.permanent && !connected){
                                coolUntil=System.currentTimeMillis()+maxOf(60_000,f.retryAfter)
                                break
                            }
                            if(f.code in setOf(401,403,404,409))break
                        }
                        yield()
                    }
                }finally{
                    if(received && permitted(job))resources.reloadSegments(job,client)
                }
            }catch(c:CancellationException){throw c}
            catch(_:Exception){ /* Leave the existing read-only receipt and manual lookup available. */ }
            if(coolUntil>System.currentTimeMillis())break
        }
    }
}
