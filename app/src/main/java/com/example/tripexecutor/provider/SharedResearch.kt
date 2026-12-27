package com.example.tripexecutor.provider

import java.time.Clock
import kotlinx.coroutines.*

/** A request can still be pending when a provisional draft asks about the
 * same public fact inside a different batch. Claim all keys at once so that
 * two overlapping batches cannot wait on one another. The scope belongs to
 * one planning task and never crosses owners, sessions or forced refreshes. */
internal class SharedResearch(private val clock:Clock) {
    private class Slot{
        val result=CompletableDeferred<Observation>()
        var observed:Long?=null
        var expires:Long?=null
        fun expired(q:PublicQuestion,clock:Clock):Boolean{
            if(!result.isCompleted)return false
            val now=clock.millis()
            val checked=observed
            return if(checked!=null)now<checked || now>=q.expiry(checked,clock)
                else expires?.let{it<=now}==true
        }
    }
    private val table=mutableMapOf<String,Slot>()

    suspend fun lookup(
        questions:List<PublicQuestion>,
        deliver:suspend(PublicQuestion,Observation)->Unit,
        fetch:suspend(List<PublicQuestion>,suspend(PublicQuestion,Observation)->Unit)->Unit
    ){
        if(questions.isEmpty())return
        val direct=linkedMapOf<PublicQuestion,Slot>()
        val shared=linkedMapOf<PublicQuestion,Slot>()
        synchronized(table){
            for(q in questions.distinctBy{it.cacheKey}){
                val old=table[q.cacheKey]
                if(old!=null && !old.expired(q,clock))shared[q]=old
                else{
                    val current=Slot()
                    direct[q]=current
                    table[q.cacheKey]=current
                }
            }
        }
        try{
            coroutineScope{
                shared.forEach{(q,slot)->
                    launch{
                        val previous=slot.result.await()
                        ensureActive()
                        deliver(q,previous.reused(q))
                    }
                }
                if(direct.isNotEmpty()){
                    fetch(direct.keys.toList()){q,item->
                        val slot=direct.getValue(q)
                        currentCoroutineContext().ensureActive()
                        synchronized(table){
                            // Unknown billing and absent citations are sticky
                            // within this task, even if the next group differs.
                            if(item.useful){
                                slot.observed=item.factTime
                                slot.expires=item.expiresAt ?: q.expiry(clock.millis(),clock)
                            }
                        }
                        if(slot.result.complete(item.copy(finishes=null)))deliver(q,item)
                    }
                    check(direct.values.all{it.result.isCompleted})
                }
            }
        }catch(e:Throwable){
            direct.values.forEach{it.result.completeExceptionally(e)}
            throw e
        }
    }
}

internal fun Observation.reused(q:PublicQuestion)=copy(
    stage=PlanningStage.LOCAL,finishes=null,
    message=if(useful)"${q.subject} · 已复用本次核对的${q.topic}资料" else "${q.subject} · 此项仍待核对，未重复查询",
    metrics=if(useful)WorkMetrics(repeated=1) else null)
