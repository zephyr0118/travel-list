package com.example.tripexecutor.ui

import com.example.tripexecutor.provider.GeoPoint
import kotlinx.coroutines.*

/**
 * Main-thread scheduler shared by the visible trip and a planning draft.
 * Delays come from persisted source diagnostics, including Retry-After. A
 * deferred source never occupies a transfer slot or causes a busy wait.
 */
internal class PhotoRequests(
    private val scope:CoroutineScope,
    private val allowed:()->Boolean,
    private val now:()->Long=System::currentTimeMillis,
    private val fetch:suspend (String,GeoPoint?)->Long?
) {
    private class Request(var point:GeoPoint?,var visible:Boolean) {
        var due=0L
        var job:Job?=null
    }
    private val requests=linkedMapOf<String,Request>()
    private var draft=emptySet<String>()
    private var alarm:Job?=null
    private var deadline=Long.MAX_VALUE

    fun plan(keys:Set<String>) {
        if(!allowed())return clear()
        val removed=draft-keys
        val added=keys-draft
        draft=keys
        for(id in removed) {
            val item=requests[id] ?: continue
            if(!item.visible) {
                requests.remove(id)
                item.job?.cancel()
            }
        }
        for(id in added)requests.getOrPut(id){Request(null,false)}
        pump()
    }

    fun show(sites:List<Pair<String,GeoPoint?>>,prioritize:Boolean=true) {
        if(!allowed())return clear()
        val updated=linkedMapOf<String,Request>()
        if(!prioritize)updated.putAll(requests)
        for((id,point) in sites) {
            val entry=requests[id] ?: Request(point,true)
            entry.visible=true
            if(point!=null)entry.point=point
            updated[id]=entry
        }
        if(prioritize)updated.putAll(requests)
        requests.clear()
        requests.putAll(updated)
        pump()
    }

    fun clear() {
        val jobs=requests.values.mapNotNull{it.job}
        draft=emptySet()
        requests.clear()
        alarm?.cancel()
        alarm=null
        deadline=Long.MAX_VALUE
        jobs.forEach{it.cancel()}
    }

    private fun pump() {
        if(!scope.isActive || !allowed())return clear()
        var running=requests.values.count{it.job!=null}
        val instant=now()
        var earliest=Long.MAX_VALUE
        for((id,item) in requests) {
            if(item.job!=null)continue
            if(item.due>instant) {
                earliest=minOf(earliest,item.due)
                continue
            }
            if(running>=2)continue
            running++
            val work=scope.launch(start=CoroutineStart.LAZY) {
                // Start outside the traversal, even if a cache hit is immediate.
                yield()
                var next:Long?=null
                try {
                    if(allowed())next=fetch(id,item.point)
                } catch(e:CancellationException) {
                    throw e
                } catch(_:Exception) {
                    // A photo failure must never make a planned stop disappear.
                } finally {
                    if(requests[id]===item) {
                        item.job=null
                        val at=next
                        if(at!=null && at>now() && at>item.due)item.due=at
                        else requests.remove(id)
                        pump()
                    }
                }
            }
            item.job=work
            work.start()
        }
        if(earliest==deadline)return
        alarm?.cancel()
        deadline=earliest
        alarm=if(earliest==Long.MAX_VALUE)null else scope.launch {
            delay((earliest-now()).coerceAtLeast(1L))
            deadline=Long.MAX_VALUE
            alarm=null
            pump()
        }
    }
}
