package com.example.tripexecutor.ui

import com.example.tripexecutor.data.ItemStatus
import com.example.tripexecutor.domain.Book
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject

/** A scheduled GET owns the monitor's mutex during transport. Publish the
 * user's pause/stop before waiting for it, so a late reply cannot win. */
internal class PendingReviewStops {
    private val counts=mutableMapOf<String,Int>()
    @Synchronized fun waiting(id:String)=id in counts

    suspend fun <T> submitting(value:DepartureGrant,block:suspend ()->T):T{
        if(value.action !in setOf("pause","stop"))return block()
        val id=value.grant
        synchronized(this){counts[id]=(counts[id] ?: 0)+1}
        try{return block()}finally{
            synchronized(this){
                val remaining=counts.getValue(id)-1
                if(remaining==0)counts.remove(id) else counts[id]=remaining
            }
        }
    }
}

/** An old grant can still name a valid public road. It cannot authorise
 * attaching that road to another day, direction, arrival or departure.
 * Read the live Room snapshot after decoding, just before the local write.
 * No call here can fetch a route, reset its expiry or alter the user's trip. */
internal suspend fun DepartureGrant.retainCurrentRoads(
    job:CloudJob,reply:JsonObject,links:suspend ()->Collection<SegmentLink>,
    readBook:suspend ()->Book?,allowed:()->Boolean,write:(JsonObject)->Unit,
    clock:()->Long=System::currentTimeMillis
){
    if(state !in setOf("active","done") || action!=null || !matches(job) ||
        !allowed() || !job.permitsSegment(clock()) || grant!=reply.cloudString("grant") ||
        version.toLong()!=reply.cloudLong("version") || digest!=reply.cloudString("digest") ||
        state!=reply.cloudString("state"))return
    val started=clock()
    val eligible=facts.filter{it.kind=="route" && it.row!=null && it.valid(started)}
    if(eligible.isEmpty() || reply.cloudList("facts").none{(it as? JsonObject)?.get("receipt") is JsonObject})return
    val byId=links().associateBy{it.id}
    for(raw in reply.cloudList("facts")){
        currentCoroutineContext().ensureActive()
        val row=raw as? JsonObject ?: continue
        if(row.cloudString("kind")!="route")continue
        val packet=row["receipt"] as? JsonObject ?: continue
        val route=packet["route"] as? JsonObject ?: continue
        val fact=eligible.firstOrNull{
            it.row==row.cloudString("row") && it.day==row.cloudString("day") &&
                it.zone==row.cloudString("zone") && it.city==row.cloudString("city") &&
                it.checkedAt==row.cloudLong("checkedAt") && it.validUntil==row.cloudLong("validUntil")
        } ?: continue
        if(route.cloudString("nextId")!=fact.row || route.stamp()!=row.stamp() ||
            route.stamp("validUntil")!=row.stamp("validUntil"))continue
        val link=byId[route.cloudString("legId")] ?: continue
        if(!allowed())return
        val decoded=runCatching{link.decode(job,packet,link.mode)}.getOrNull() ?: continue
        val proof=decoded.proof ?: continue
        val book=readBook() ?: return
        val now=clock()
        if(!book.reviewable() || !available(book,now) || !job.permitsSegment(now))return
        if(!fact.valid(now) || proof.expired(now) || decoded.line.checkedAt>now)continue
        val to=book.stop(stops[fact.row]) ?: continue
        val from=book.departureFor(to) ?: continue
        if(to.status!=ItemStatus.PLANNED || book.reviewSlot(to)?.matches(fact)!=true ||
            stops[route.cloudString("previousId")]!=from.id || !link.accepts(from,to))continue
        val departure=link.window(book,from)?.at ?: continue
        if(proof.departure!=departure)continue
        currentCoroutineContext().ensureActive()
        if(!allowed())return
        write(packet)
    }
}
