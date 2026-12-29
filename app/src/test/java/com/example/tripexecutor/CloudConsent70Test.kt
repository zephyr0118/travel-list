package com.example.tripexecutor.ui

import com.example.tripexecutor.data.StructuredItinerary
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class CloudConsent70Test {
    private val ordinary=CloudPrompt(
        session="session-a",intent="plan",question="去桂林三天",raw="去桂林三天",
        previous=null,prior=null,trip=null,book=null,target=null,day=null,appendTo=null,
        notes=emptyList(),images=emptyList(),imported=false,refresh=false,preferences="",additional=false)
    private val minimal=false to false

    @Test fun oneTimeSuggestionsCannotReuseAStandingApprovalOrChangeMemory(){
        val request=ordinary.copy(preferences="少折返")
        val settings=CloudOptions(memory=request.preferences).allow(request,minimal)
        val choice=checkNotNull(request.withPreferences(false,"开门后早点去"))
        assertEquals("仅这次参考 开门后早点去",choice.preferences)
        assertFalse(settings.permits(choice,minimal))
        assertTrue(settings.permits(request,minimal))
        assertEquals("少折返",settings.memory)
        assertEquals(request,request.withPreferences(true,""))
        assertEquals("",request.withPreferences(false,"")?.preferences)
        assertNull(request.withPreferences(false,"用户电话 12345678900"))
        assertNull(request.withPreferences(true,"file:///local"))
    }

    @Test fun optInMemoryIsExplicitScopedAndRevocable(){
        val saved=CloudOptions(memory="爱拍日落，少换酒店")
        val restored=cloudCodec.decodeFromString<CloudOptions>(cloudCodec.encodeToString(saved))
        assertEquals(saved.memory,restored.cloudPreferences(""))
        assertEquals(saved.memory,restored.cloudPreferences(saved.memory))
        assertTrue(restored.cloudPreferences("这次看日出").endsWith("这次看日出"))
        assertEquals("",restored.copy(memory="").cloudPreferences(""))
        assertEquals("",restored.copy(revoked=true).cloudPreferences(""))
        assertEquals("",restored.copy(revoking=true).cloudPreferences(""))
        assertEquals("",restored.copy(localOnly=true).cloudPreferences(""))
        assertFalse(restored.toString().contains(saved.memory))
        assertFalse("我的联系电话 13000000000".validCloudMemory())
        assertFalse("file:///sdcard/ignored".validCloudMemory())
        assertFalse("Cookie: SECRET".validCloudMemory())
        assertFalse("不".repeat(801).validCloudMemory())
        assertTrue("".validCloudMemory())
        val request=ordinary.copy(preferences=saved.memory)
        val allowed=restored.allow(request,minimal)
        assertTrue(allowed.permits(request,minimal))
        assertFalse(allowed.permits(ordinary,minimal))
        assertFalse(allowed.withdraw().permits(request,minimal))
    }

    @Test fun directChatApprovalCannotFollowAKeyChangeOrAnotherThread(){
        val old=CloudVault.owner("synthetic-account-A")
        val other=CloudVault.owner("synthetic-account-B")
        val grant=checkNotNull(instantChatGrant(old,"thread-a"))
        assertEquals(64,grant.length)
        assertFalse(grant.contains("synthetic"))
        assertEquals(grant,instantChatGrant(old,"thread-a"))
        assertNotEquals(grant,instantChatGrant(other,"thread-a"))
        assertNotEquals(grant,instantChatGrant(old,"thread-b"))
        assertNull(instantChatGrant(null,"thread-a"))
        assertNull(instantChatGrant(old,""))
    }

    @Test fun persistentPermissionSurvivesRestartOnlyWithinTheSameScope(){
        val stored=cloudCodec.encodeToString(CloudOptions().allow(ordinary,minimal))
        val loaded=cloudCodec.decodeFromString<CloudOptions>(stored)
        assertTrue(loaded.permits(ordinary.copy(question="去桂林四天"),minimal))
        listOf(ordinary.copy(session="different"),ordinary.copy(sessionTrip="private-trip"),
            ordinary.copy(trip="private-trip"),ordinary.copy(preferences="饮食习惯"),
            ordinary.copy(previous=testJob()),ordinary.copy(additional=true),ordinary.copy(refresh=true),
            ordinary.copy(uncertain=true))
            .forEach{assertFalse(loaded.permits(it,minimal))}
        assertFalse(loaded.permits(ordinary,true to false))
        assertFalse(loaded.permits(ordinary,true to true))
        assertFalse(loaded.copy(revoked=true).permits(ordinary,minimal))
        assertFalse(loaded.copy(revoking=true).permits(ordinary,minimal))
        assertFalse(loaded.copy(localOnly=true).permits(ordinary,minimal))
        val retained=CloudOptions().allow(ordinary.copy(preferences="看海"),minimal)
        assertFalse(retained.permits(ordinary.copy(preferences="不吃辣"),minimal))
    }

    @Test fun privateMaterialsAndNewWriteAccessAlwaysRequireReview(){
        val read=ordinary.copy(trip="a",sessionTrip="a",intent="preview")
        val saved=CloudOptions().allow(read,minimal)
        assertFalse(saved.permits(read.copy(intent="revise"),minimal))
        assertFalse(saved.permits(read.copy(trip="b"),minimal))
        listOf(read.copy(imported=true),read.copy(notes=listOf(CloudNote("游记"))),
            read.copy(prior=StructuredItinerary(days=emptyList())),
            read.copy(previous=testJob().copy(sensitive=true))).forEach{
            assertFalse(saved.permits(it,minimal))
            assertTrue(runCatching{saved.allow(it,minimal)}.isFailure)
        }
    }

    @Test fun scopeUpgradeAndRevocationCannotReactivateAnOldGrant(){
        val previous=CloudOptions(approvedSessions=setOf(ordinary.session))
        assertFalse(previous.permits(ordinary,minimal))
        val second=ordinary.copy(session="second")
        val allowed=previous.allow(ordinary,minimal).allow(second,minimal)
        val removed=allowed.withdraw(ordinary.session)
        assertTrue(removed.permits(second,minimal))
        assertFalse(removed.permits(ordinary,minimal))
        assertTrue(removed.withdraw().approvedScopes.isEmpty())
        assertTrue(removed.withdraw().approvedSessions.isEmpty())
        assertFalse(removed.withdraw().permits(second,minimal))
    }

    @Test fun explicitConsultationCannotBecomeAPlanOrRunningSupplement(){
        listOf("请先仅咨询，不用规划成都三日行程","这次只想问，如何安排三天比较轻松",
            "我只是问一下，行程需要重排吗？","请仅回答有关国庆旅行计划的问题",
            "上海两天自由行，不用帮我排日程").forEach{q->
            assertTrue(q,q.consultationOnly())
            assertNull(q,cloudIntent(q,"对话",false,false,false,fromNewTrip=true))
            assertNull(q,cloudIntent(q,"对话",true,false,false))
            assertNull(q,cloudIntent(q,"对话",true,false,true))
            assertNull(q,cloudIntent(q,"对话",false,false,true))
        }
        assertEquals("plan",cloudIntent("只想去海边，安排三天两夜","对话",false,false,false))
        assertEquals("revise",cloudIntent("请将返程提前一小时","对话",true,false,false))
    }

    @Test fun attachmentOnlyInAnExistingTripStartsReadOnly(){
        assertEquals("preview",cloudIntent("","对话",true,false,true))
        assertEquals("preview",cloudIntent("请参考这两篇笔记","对话",true,false,true))
        assertEquals("plan",cloudIntent("","对话",false,false,true))
        assertEquals("plan",cloudIntent("","导入",false,false,true))
        assertEquals("revise",cloudIntent("把第二天下午换成这里","对话",true,false,true))
    }

    @Test fun coldStartSelectsTheMatchingTripAndStopAndSkipsLocalCopies(){
        val focused=testJob().copy(trip="a",sessionTrip="a",target="stop",status="running",created=250)
        val global=focused.copy(session="other",target=null,status="completed",unread=true,created=220)
        val old=global.copy(legacy=true)
        val copy=global.copy(userCopy=true)
        val active=focused.copy(session="third",target=null,status="running",created=240)
        val rows=listOf(old,copy,focused,global,active)
        assertEquals(focused,rows.resumeThread("a","stop"))
        assertEquals(global,rows.resumeThread("a",null))
        assertNull(rows.resumeThread("b",null))
        assertNull(rows.resumeThread(null,null))
        assertTrue(active.precedesLocalResume(900))
        assertTrue(global.precedesLocalResume(210))
        assertFalse(global.precedesLocalResume(230))
        assertFalse(old.precedesLocalResume(100))
        assertFalse(copy.precedesLocalResume(100))
        assertFalse(null.precedesLocalResume(null))
    }
}

