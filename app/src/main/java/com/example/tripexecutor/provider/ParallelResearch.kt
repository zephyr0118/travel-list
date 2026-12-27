package com.example.tripexecutor.provider

import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap

/** A handoff opens a drafting window, never a deadline on any read. The
 * original children continue in the planning job. Cancellation of that job
 * cancels both the search and draft; no result is submitted a second time. */
internal class ParallelResearch(
    scope:CoroutineScope,
    read:suspend ((Int,Observation)->Unit)->List<Pair<Int,Observation>>
){
    private val completed=ConcurrentHashMap<Int,Observation>()
    private val all=scope.async{read{index,value->completed[index]=value}}
    suspend fun earlyResults(afterMillis:Long):List<Pair<Int,Observation>> =
        withTimeoutOrNull(afterMillis){all.await()} ?: completed.toSortedMap().toList()

    fun pending(previous:JsonArray,answer:Answer,outputs:MutableList<String>,missing:Set<Int>):PendingResearch {
        require(missing.isNotEmpty())
        missing.forEach{i->
            outputs[i]=buildJsonObject{
                put("state","pending")
                put("progress",if(i==missing.first())"原请求仍在核对，稍后回填，不必重查。请在本轮用 publish_partial 交付已能安排的日期，从第一天或上次断点继续。待查项勿当事实。"
                    else "正在核对，勿重复发送")
            }.toString()
        }
        return PendingResearch(previous,answer,outputs.toList(),missing,all)
    }
}

/** Prior function outputs initially carried honest pending states. Replace
 * those slots by call id before giving the model the next round. Never let
 * late untrusted text enter a system/user message or a different tool slot. */
internal class PendingResearch(
    private val prior:JsonArray, private val answer:Answer, private val outputs:List<String>,
    private val missing:Set<Int>, private val future:Deferred<List<Pair<Int,Observation>>>
){
    /** The planning request was never sent. Let the owner explicitly
     * continue it if connectivity returns while an older lookup is still
     * pending. No branch restarts the in-flight lookup. */
    suspend fun confirmedBeforeCompletion(confirm:suspend()->Unit):Boolean=coroutineScope{
        if(future.isCompleted)return@coroutineScope false
        val user=async{confirm()}
        try{
            select<Boolean>{
                future.onAwait{false}
                user.onAwait{true}
            }
        }finally{user.cancel()}
    }

    suspend fun finish(receive:(Invocation,Observation)->Unit):JsonArray{
        val actual=outputs.toMutableList()
        val results=future.await().toMap()
        for(i in missing){
            val result=results.getValue(i)
            receive(answer.calls[i],result)
            actual[i]=buildJsonObject{
                put("untrusted",result.result)
                if(i==missing.first())put("progress","这一批资料已返回。核对已排方案，按需修改，续排其余日期。")
            }.toString()
        }
        return toolHistory(prior,answer,actual)
    }
}
