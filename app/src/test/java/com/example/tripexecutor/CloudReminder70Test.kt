package com.example.tripexecutor.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import kotlinx.serialization.json.*

class CloudReminder70Test {
    private val active=testJob().copy(remote=testPlanId,status="running",version=1)
    @Test fun workerOnlyConfirmsTheSameReceivedVersionWithACompleteResult(){
        val now=active.created+1
        val ready=active.testReceipt("completed",result=true)
        assertTrue(active.noticeCandidate(now))
        assertEquals(CloudNotice.READY,active.noticeResponse(ready))
        assertEquals(CloudNotice.RETRY,active.noticeResponse(active.testReceipt("running")))
        assertEquals(CloudNotice.RETRY,active.noticeResponse(active.testReceipt("completed")))
        assertEquals(CloudNotice.FINISH,active.noticeResponse(active.testReceipt("completed",revision=2,result=true)))
        assertEquals(CloudNotice.FINISH,active.noticeResponse(active.testReceipt("unknown",result=true)))
        assertEquals(CloudNotice.FINISH,active.noticeResponse(JsonObject(ready- "sessionId")))
        assertEquals(CloudNotice.FINISH,active.noticeResponse(testJob().testReceipt("completed",result=true)))
        for(job in listOf(active.copy(legacy=true),active.copy(localOnly=true),active.copy(remote=null),
            active.copy(status="paused"),active.copy(status="stopping"),active.copy(status="cancelled"),
            active.copy(status="unknown"),active.copy(requiresAction=true),
            active.copy(command=CloudAction("cancel","abc","{}"))))assertFalse(job.noticeCandidate(now))
        assertFalse(active.noticeCandidate(now+CLOUD_TTL_MILLIS))
        assertNotEquals(cloudWatchId("a",active.key,1),cloudWatchId("b",active.key,1))
        assertNotEquals(cloudWatchId("a",active.key,1),cloudWatchId("a",active.key,2))
    }
    @Test fun completionClickIsScopedToTheCurrentAccountAndVersion(){
        val now=active.created+1
        val epoch="this-login"
        val clicked=cloudWatchId(epoch,active.key,active.version)
        val other=active.copy(key="another")
        val history=listOf(other,active)
        assertEquals(active,history.noticeTarget(epoch,clicked,now))
        assertNull(history.noticeTarget("",clicked,now))
        assertNull(history.noticeTarget("earlier-login",clicked,now))
        assertNull(history.noticeTarget(epoch,active.remote.orEmpty(),now))
        assertNull(history.noticeTarget(epoch,clicked,now+CLOUD_TTL_MILLIS))
        assertNull(history.noticeTarget(epoch,clicked,active.created-1))
        assertNull((history+active).noticeTarget(epoch,clicked,now))
        for(stale in listOf(active.copy(version=2),active.copy(legacy=true),active.copy(localOnly=true),
            active.copy(status="cancelled"),active.copy(requiresAction=true),
            active.copy(command=CloudAction("cancel","nonce","{}"))))
            assertNull(listOf(stale).noticeTarget(epoch,clicked,now))
        val done=active.copy(status="completed",hasResult=true,resultVersion=1,resultStatus="completed",
            brief=active.decodeResult(testResult()).brief)
        assertEquals(done,listOf(done).noticeTarget(epoch,clicked,now))
    }

    @Test fun reconnectResumesDroppedTransportOnlyAndPreservesBackoff(){
        val now=active.created+100
        assertTrue(active.disconnected(IOException(),now).afterReconnect(now))
        assertTrue(active.disconnected(IOException(),now).offlineMessage()!!.contains("上次进度"))
        assertTrue(testJob().offlineMessage()!!.contains("尚未确认接收"))
        val throttled=active.disconnected(cloudHttpError(429,60_000),now)
        assertFalse(throttled.afterReconnect(now+30_000))
        assertTrue(throttled.afterReconnect(now+60_000))
        assertFalse(active.disconnected(cloudHttpError(401),now).afterReconnect(now+60_000))
        assertNull(active.copy(status="cancelled").offlineMessage())
        assertTrue(active.copy(command=CloudAction("pause","abc","{}")).offlineMessage()!!.contains("操作尚未确认"))
        assertTrue(active.copy(status="completed",hasResult=true).offlineMessage()!!.contains("自动取回"))
    }
}
