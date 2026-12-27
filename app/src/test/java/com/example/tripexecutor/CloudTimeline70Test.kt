package com.example.tripexecutor.ui

import java.io.IOException
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class CloudTimeline70Test {
    private fun CloudJob.page(status:String,revision:Int,ids:List<Int>,next:Long?=null,stamp:Long=55L,
                              hidden:Set<Int> = emptySet()):JsonObject{
        val packet=testReceipt(status,revision,stamp=stamp)
        return JsonObject(packet+mapOf("events" to buildJsonArray{
            ids.forEach{id->
                add(buildJsonObject{
                    put("seq",id);put("version",revision);put("ts",stamp)
                    put("type",if(id in hidden)"reasoning" else "place")
                    put("message",if(id in hidden)"不可显示" else "地点核对 "+id)
                })
            }
        },"next" to JsonPrimitive(next ?: (ids.maxOrNull()?.toLong() ?: 0L))))
    }

    @Test fun shuffledDuplicateEventPagesRetainTheLastOrderedVisibleWindow(){
        val random=Random(73)
        var state=testJob()
        val expected=mutableListOf<Long>()
        repeat(80){index->
            val offset=index*97
            val ids=(1..75).map{it+offset}
            val hidden=ids.filter{it%5==0}.toSet()
            val page=(ids+ids.take(17)).shuffled(random)
            val packet=state.page("running",1,page,stamp=100L+index,hidden=hidden)
            state=state.advanceCloud(packet,true)
            state=state.advanceCloud(packet,true)
            expected.addAll(ids.filterNot{it in hidden}.map{it.toLong()})
            assertEquals(ids.max().toLong(),state.cursor)
            assertEquals(expected.takeLast(120),state.events.map{it.seq})
            assertTrue(state.events.none{it.message=="不可显示"})
        }
        assertEquals(120,state.events.size)
    }

    @Test fun aBogusNextCannotSkipAVisiblePageOrRegressToQueue(){
        var current=testJob()
        current=current.advanceCloud(current.page("running",1,listOf(4,7,6),next=800),true)
        assertEquals(7L,current.cursor)
        current=current.advanceCloud(current.page("queued",1,listOf(4,6,7)),true)
        assertEquals("running",current.status)
        current=current.advanceCloud(current.page("running",1,listOf(10,9),next=3,hidden=setOf(9,10)),true)
        assertEquals(10L,current.cursor)
        current=current.advanceCloud(current.page("paused",1,listOf(12,11)),true)
        current=current.advanceCloud(current.page("running",1,listOf(6,7,9)),true)
        assertEquals("paused",current.status)
        assertEquals(listOf(4L,6L,7L,11L,12L),current.events.map{it.seq})
    }

    @Test fun lateVersionEventsNeverReopenOrOverwriteAnAcknowledgedCancellation(){
        val start=testJob()
        val running=start.advanceCloud(start.page("running",1,listOf(1,2)),true)
        val cancelled=running.withAction("cancel").acknowledgeAction(running.testReceipt("cancelled",1,stamp=56))
        val late=cancelled.advanceCloud(cancelled.page("completed",2,listOf(8,9),stamp=58),true)
        assertEquals(cancelled,late)
        assertEquals("cancelled",late.status)
        assertFalse(late.needsSync)
        assertFalse(late.canUndo || late.canAdd)
    }

    @Test fun aReplayOfAnOlderVersionCannotAcknowledgeANewRequirement(){
        val seed=testJob()
        val request=seed.advanceCloud(seed.testReceipt("running",4)).withAction("supplement","新要求")
        val failure=runCatching{request.acknowledgeAction(request.testReceipt("running",4))}
            .exceptionOrNull() as CloudFailure
        val uncertain=request.disconnected(failure)
        assertEquals(409,failure.code)
        assertEquals(request.command,uncertain.command)
        assertTrue(uncertain.needsSync)
        val confirmed=uncertain.acknowledgeAction(request.testReceipt("queued",5))
        assertNull(confirmed.command)
        assertEquals(listOf("新要求"),confirmed.supplements)
    }

    @Test fun telemetryUsesOnlyAnAnonymousProcessAndEventPointer(){
        val seed=testJob()
        val request=seed.advanceCloud(seed.page("running",1,listOf(4,7)),true).restarted()
        assertSame(request,request.restarted())
        val dropped=request.withAction("supplement","家庭行程，包含私有信息").disconnected(IOException("private diagnostic"))
        val trace=dropped.traces.last()
        assertEquals(7L,trace.seq)
        assertEquals(8,trace.worker.length)
        assertEquals(trace.worker,request.traces.single().worker)
        assertFalse(dropped.traces.toString().contains("家庭行程"))
        assertFalse(dropped.traces.toString().contains("private"))
        val replayed=dropped.copy(traces=listOf(trace.copy(worker="previous")))
        assertEquals(2,replayed.restarted().traces.size)
        val thundering=(1..90).fold(dropped){job,_->job.disconnected(cloudHttpError(429,90_000))}
        assertEquals(48,thundering.traces.size)
        assertTrue(thundering.traces.all{it.code==429})
        assertTrue(thundering.retryAt-System.currentTimeMillis()>85_000)
    }

    @Test fun elapsedTimeComesFromSubmissionAndNeverPredictsCompletion(){
        val job=testJob().copy(created=1_000_000)
        val submitted=job.advanceCloud(job.testReceipt("queued"))
        assertEquals("",job.elapsedLabel(1_000_010))
        assertEquals("",submitted.elapsedLabel(100))
        assertTrue(submitted.elapsedLabel(1_000_010).contains("不足 1 分钟"))
        assertTrue(submitted.elapsedLabel(1_000_000L+67*60_000).contains("1 小时 7 分钟"))
        assertTrue(submitted.elapsedLabel(1_000_000L+25*60*60_000).contains("1 天 1 小时"))
        assertEquals("",submitted.copy(status="completed").elapsedLabel(1_050_000))
    }

    @Test fun adoptedAndCrossTripDialogsAreBoundToTheCorrectOwner(){
        val detached=testJob()
        assertTrue(detached.belongsTo(null))
        assertFalse(detached.belongsTo("another"))
        val separate=detached.copy(sessionTrip="original")
        assertTrue(separate.belongsTo("original"))
        assertFalse(separate.belongsTo(null))
        val moved=separate.copy(adopted="saved")
        assertTrue(moved.belongsTo("original") && moved.belongsTo("saved"))
        assertFalse(moved.belongsTo("unrelated"))
        val bound=detached.copy(trip="target",sessionTrip="target")
        assertFalse(bound.belongsTo(null))
        assertTrue(bound.belongsTo("target"))
    }
}
