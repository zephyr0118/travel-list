package com.example.tripexecutor.ui

import com.example.tripexecutor.provider.Exchange
import java.io.IOException
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CloudResilience70Test {
    private fun connected():CloudJob {
        val job=testJob()
        return job.advanceCloud(job.testReceipt("running",1))
    }

    @Test fun aLostCommandAndRejectedSupplementKeepTheUsersWords(){
        val text="第二天留一小时给午餐"
        val prepared=connected().withAction("supplement",text)
        val retry=prepared.disconnected(IOException())
        assertNotNull(retry.command)
        assertTrue("操作尚未确认" in retry.failure)
        assertEquals("",retry.heldSupplement)
        assertNull(retry.acceptedLabel)
        val rejected=retry.disconnected(cloudHttpError(409))
        assertNull(rejected.command)
        assertEquals(text,rejected.heldSupplement)
        assertEquals("running",rejected.status)
        val later=rejected.advanceCloud(rejected.testReceipt("running"))
        assertEquals(text,later.heldSupplement)
        val restored=later.withAction("supplement",later.heldSupplement)
        val confirmed=restored.acknowledgeAction(restored.testReceipt("queued",2))
        assertEquals("",confirmed.heldSupplement)
        assertEquals(listOf(text),confirmed.supplements)
        assertFalse(confirmed.requiresAction)
    }

    @Test fun aCompletedReceiptWithAnOlderDraftCannotBeAppliedEvenAtTheSameVersion(){
        val base=connected().copy(status="completed",resultVersion=1,resultStatus="running",hasResult=true,
            trip="trip",intent="revise",brief=CloudBrief("行程",emptyList(),2,0,0,0,"",1,"a".repeat(64)),
            resultStamp="a".repeat(16),partialStamp="b".repeat(16))
        for(pending in listOf(base,base.copy(resultStatus="completed"),base.copy(partialStamp=base.resultStamp))){
            assertTrue(pending.replacingDraft)
            assertFalse(pending.confirmedFinal)
            assertFalse(pending.autoReviewPending)
        }
        val completed=base.copy(resultStatus="completed",partialStamp=base.resultStamp)
        assertEquals(base.resultKey,completed.resultKey)
        assertFalse(base.sameReceipt(completed))
        assertTrue(completed.confirmedFinal)
        assertTrue(completed.autoReviewPending)
        assertFalse(completed.replacingDraft)
    }

    @Test fun aDiscoveredRecordOnlyRestoresItsOriginalSearchScope(){
        val remote=connected().copy(approved=false,sensitive=true,search=true)
        assertTrue(remote.pictureScope)
        assertFalse(remote.autoReviewPending)
        assertFalse(remote.copy(search=false).pictureScope)
        assertFalse(remote.copy(legacy=true).pictureScope)
        assertFalse(remote.copy(localOnly=true).pictureScope)
        assertFalse(remote.copy(remote=null).pictureScope)
    }

    @Test fun olderOpenEditorCannotSaveOverAcknowledgedNewDraftOrPendingActions(){
        val open=connected().copy(trip=null,version=1,resultVersion=1,status="running",resultStatus="running",
            hasResult=true,brief=CloudBrief("行程",emptyList(),2,0,0,0,"",1,"a".repeat(64)),
            resultStamp="a".repeat(16),partialStamp="a".repeat(16))
        assertTrue(open.allowsOpenDraft(open))
        assertFalse(null.allowsOpenDraft(open))
        val complete=open.copy(status="completed",resultStatus="completed")
        assertTrue(complete.allowsOpenDraft(complete))
        assertFalse(complete.allowsOpenDraft(open))
        for(next in listOf(open.copy(version=2),open.copy(partialStamp="b".repeat(16)),
            open.copy(status="completed"),open.copy(status="paused",version=2,hasResult=false))){
            assertTrue(next.replacingDraft)
            assertFalse(next.allowsOpenDraft(open))
        }
        assertFalse(open.copy(command=CloudAction("pause","pause","{}")).allowsOpenDraft(open))
        assertFalse(open.withAdoption("trip","已保存到旅行").allowsOpenDraft(open))
        assertFalse(open.copy(trip="other").allowsOpenDraft(open))
        assertTrue(open.copy(status="expired",localOnly=true).allowsOpenDraft(open))
    }

    @Test fun onlyCurrentAndApprovedReceiptsAreEligibleForAutomaticRecovery(){
        val finished=connected().copy(status="completed",resultVersion=1,resultStatus="completed",
            trip="trip",intent="revise",brief=CloudBrief("行程",emptyList(),2,0,0,0,"",1,"a".repeat(64)))
        assertTrue(finished.autoReviewPending)
        listOf(finished.copy(intent="preview"),finished.copy(requiresAction=true),finished.copy(version=2),
            finished.copy(status="stopping"),finished.copy(status="partial"),finished.copy(status="unknown"),
            finished.copy(sensitive=true),finished.copy(localOnly=true),finished.copy(approved=false),
            finished.copy(autoChecked=finished.resultKey),finished.withAdoption("trip","已采纳",321),
            finished.withAdoption("trip","已撤销")
        ).forEach{assertFalse(it.autoReviewPending)}
        val adopted=finished.withAdoption("trip","已采纳",321)
        assertNull(finished.resourceTrip)
        assertEquals("trip",adopted.resourceTrip)
        assertNull(adopted.copy(decision="已撤销",revisionId=null).resourceTrip)
        assertNull(adopted.copy(resultVersion=2).resourceTrip)
        assertEquals("321",adopted.revisionId)
        assertTrue(adopted.adoptedCurrent)
        val update=adopted.copy(resultVersion=2,version=2)
        assertFalse(update.adoptedCurrent)
        assertTrue(update.autoReviewPending)
        assertNotEquals(adopted.marker(),update.marker())
    }

    @Test fun pendingPauseNeverPretendsThatTheWorkerIsFrozen(){
        val chosen=connected().withAction("pause")
        assertEquals("正在请求暂停",chosen.label)
        assertTrue(chosen.inFlight)
        assertNull(chosen.acceptedLabel)
        val draining=chosen.acknowledgeAction(chosen.testReceipt("pause_requested"))
        assertEquals("暂停中",draining.label)
        assertTrue(draining.inFlight)
        val interrupt=draining.withAction("pause",interrupt=true)
        val body=Json.parseToJsonElement(interrupt.command!!.body).jsonObject
        assertTrue(body.cloudBool("interrupt")==true)
        assertTrue(runCatching{draining.withAction("pause")}.isFailure)
        val done=interrupt.acknowledgeAction(draining.testReceipt("completed",1,true))
        assertEquals("completed",done.status)
        assertTrue(done.needsResult)
        assertFalse(done.active)
        assertTrue(runCatching{done.withAction("resume")}.isFailure)
    }

    @Test fun dialogueChronologyCannotPutALaterQuestionAboveAnOldReceipt(){
        val a=connected().copy(created=20)
        val b=connected().copy(created=40)
        val turns=listOf(Exchange("咨询",null,at=10),Exchange("继续咨询",null,at=30),
            Exchange("再咨询",null,at=50))
        val timeline=messageRows(turns,listOf(b,a))
        assertEquals(listOf(10L,20L,30L,40L,50L),timeline.map{it.stamp})
        assertEquals("再咨询",timeline.last().turn?.question)
        assertEquals(5,timeline.distinctBy{it.key}.size)
    }

    @Test fun consultedPagesDoNotBecomeCitationsOrMingleWithLocationRecords(){
        val checked=JsonArray(listOf(
            buildJsonObject{put("url","https://example.org/museum?utm_source=search");put("title","已引用")},
            buildJsonObject{put("url","https://another.example.org/news");put("title","仅浏览")},
            buildJsonObject{put("url","https://another.example.org/news#top");put("title","重复页面")},
            buildJsonObject{put("url","https://localhost/secret");put("title","私有地址")}
        ))
        val packet=JsonObject(testResult()+mapOf("checkedSources" to checked,
            "guide" to JsonPrimitive("可参考这张地图。(another.example.org)")))
        val result=connected().copy(status="completed").decodeResult(packet)
        assertEquals(1,result.brief.sources)
        assertEquals("https://example.org/museum",result.sources.single().url)
        assertEquals("仅浏览",result.checkedSources.single().title)
        assertTrue(result.blocks.single().links.isEmpty())
    }

    @Test fun anInactiveOrUnauthenticatedRecordCannotDispatchNewCommands(){
        val running=connected()
        val local=running.copy(localOnly=true)
        val pending=testJob()
        listOf(local,pending).forEach{job->
            listOf("pause","cancel","resume","undo","supplement","delete").forEach{action->
                assertTrue(runCatching{job.withAction(action,"调整第二天")}.isFailure)
            }
        }
        assertTrue(runCatching{running.withAction("supplement","Cookie: private")}.isFailure)
        assertTrue(runCatching{running.withAction("supplement","https://localhost/not-public")}.isFailure)
        assertTrue(runCatching{running.withAction("delete")}.isFailure)
    }
}
