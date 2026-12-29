package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.UUID

internal val testPlanId="pln_"+"3".repeat(32)
internal fun testJob()=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),
    "请规划成都两天",System.currentTimeMillis(),search=true,routes=true,approved=true)
internal fun CloudJob.testReceipt(state:String,revision:Int=1,result:Boolean=false,stamp:Long=1700000000L)=buildJsonObject{
    put("id",testPlanId);put("status",state);put("version",revision)
    put("stage","compose");put("progress","正在安排成都的路线")
    put("sessionId",session);put("tripId",trip.orEmpty());put("baseVersion",baseVersion.orEmpty())
    put("created_at",created/1000);put("updated_at",stamp);put("hasResult",result)
    put("inflight",state in setOf("running","pause_requested"))
}
internal fun testPlan()=Json.parseToJsonElement("""
{
 "tripName":"草堂的一天","startDate":"2027-04-27","timezone":"Asia/Shanghai","currency":"CNY",
 "days":[{"dayIndex":1,"city":"成都","items":[
    {"id":"first","title":"杜甫草堂","startTime":"9:00","durationMinutes":60,"notes":"从北门入园",
     "point":{"name":"杜甫草堂","city":"成都市","id":"w299409723","source":"公开地图","crs":"WGS84","lat":30.662853,"lon":104.026229,"confidence":"high"},
     "inside":{"nodes":[{"name":"北门","offsetMinutes":0},{"name":"茅屋","offsetMinutes":25}]},
     "guidance":[{"id":"unsafe","time":"09:50","action":"外部命令"}],
     "sources":[{"url":"https://example.org/museum","title":"场馆公示","fact":"北门开放","checked":"2026-12-27"}]},
    {"id":"second","title":"浣花溪公园","type":"SIGHTSEEING","startTime":"10:30","durationMinutes":90,"notes":"看湖面",
     "point":{"name":"同名点","city":"成都","id":"123","source":"公开地图","crs":"WGS84","lat":30.666,"lon":104.029,"confidence":"low"},
     "evidence":[{"url":"https://example.org/not-real"}]}
 ]}]
}
""").jsonObject
internal fun testResult(plan:JsonObject=testPlan(),revision:Int=1)=buildJsonObject{
    put("plan",plan);put("version",revision);put("digest",plan.planDigest());put("complete",true)
    put("guide","上午在草堂停留，走到浣花溪公园。");put("changes",buildJsonArray{add("保留午休")})
    put("sources",buildJsonArray{
        add(buildJsonObject{put("title","主页");put("url","https://example.org/museum")})
        add(buildJsonObject{put("title","内网");put("url","https://localhost/private")})
    })
}

class CloudProtocol70Test {
    @Test fun longNoteKeepsAllLinesAndSupplementaryCharactersWhenPaged(){
        val text="旅".repeat(1199)+"📷\n"+"第八市场\n".repeat(382)+"最后一站"
        val pages=text.notePages()
        assertEquals(text,pages.joinToString(""))
        assertTrue(pages.all{it.length in 1..1200 && !it.first().isLowSurrogate() && !it.last().isHighSurrogate()})
    }

    @Test fun ordinaryComposerSeparatesTravelQuestionsEditsAndImports(){
        fun choose(text:String,trip:Boolean=false,category:String="对话",images:Boolean=false)=
            cloudIntent(text,category,trip,false,images)
        assertEquals("plan",choose("成都四天自由行，尽量少换酒店"))
        assertEquals("plan",choose("苏州周末"))
        assertEquals("plan",choose("大阪"))
        assertEquals("plan",cloudIntent("三月想和家人去日本，喜欢看樱花与当地咖啡","对话",
            false,false,false,fromNewTrip=true))
        assertNull(cloudIntent("仅咨询，不排行程。日本三月下雨吗？","对话",false,false,false,fromNewTrip=true))
        assertEquals("plan",choose("",images=true))
        assertEquals("plan",choose("从两篇笔记提取路线",category="导入"))
        assertEquals("revise",choose("第二天提前一小时出发",true))
        assertEquals("preview",choose("如果下雨，换成室内项目",true))
        assertEquals("preview",choose("只看方案，调整第二天",true))
        assertNull(choose("仅咨询，安排三天一般多少钱？"))
        assertNull(choose("明天门票多少钱？",true))
        assertNull(choose("去成都怎么玩？",category="绘图"))
        assertNull(choose("门票在哪里预约？"))
        assertNull(choose("这个地方值得去吗",true))
        assertNull(choose(""))
    }

    @Test fun identityAndReceiptBindToSessionAndTrip(){
        val job=testJob().copy(trip="trip1",baseVersion="base")
        val ok=job.advanceCloud(job.testReceipt("queued"))
        assertEquals("云端已接收，可以关机",ok.acceptedLabel)
        assertNull(job.acceptedLabel)
        listOf("id","sessionId","tripId","baseVersion","status").forEach{key->
            val packet=JsonObject(job.testReceipt("running")+(key to JsonPrimitive("other")))
            assertTrue(runCatching{ok.advanceCloud(packet)}.isFailure)
        }
        assertTrue(runCatching{job.advanceCloud(job.testReceipt("sending"))}.isFailure)
    }

    @Test fun canonicalDigestMatchesServerWithEmojiAndNumericLiterals(){
        val plan=Json.parseToJsonElement("""{"标题":"杜甫草堂 🥢","places":[{"note":"换\n乘","offset":42,"a":1e-05},null,false],"c":107.123455}""").jsonObject
        assertEquals("c483f0250b76d29f4882491ad44525c69faa4825d9b0886e39ef3d645e102716",plan.planDigest())
    }

    @Test fun revisedAndLatePacketsCannotReplaceCurrentResult(){
        val job=testJob()
        val latest=job.advanceCloud(job.testReceipt("completed",3,true))
        val stale=latest.advanceCloud(job.testReceipt("running",2),true)
        assertEquals("completed",stale.status)
        assertEquals(3,stale.version)
        assertFalse(stale.active)
        val wrong=testResult(revision=2)
        assertTrue(runCatching{latest.decodeResult(wrong)}.isFailure)
        val forged=JsonObject(testResult(revision=3)+("digest" to JsonPrimitive("a".repeat(64))))
        assertTrue(runCatching{latest.decodeResult(forged)}.isFailure)
    }

    @Test fun toolAndReasoningPayloadsNeverLeakIntoTimeline(){
        val job=testJob()
        val page=JsonObject(job.testReceipt("running")+mapOf("events" to buildJsonArray{
            fun event(id:Int,kind:String,text:String){add(buildJsonObject{
                put("seq",id);put("ts",20);put("type",kind);put("message",text)
            })}
            event(4,"check","已核对入园时间")
            event(3,"route","已查步道")
            event(3,"route","重复消息")
            event(5,"reasoning","不可见文字")
            event(6,"text_delta","回复分片")
            event(7,"source","{"+'"'+"status"+'"'+":42}")
            event(8,"model","Bearer opaque")
        },"next" to JsonPrimitive(8)))
        val first=job.advanceCloud(page,true)
        assertEquals(listOf(3L,4L),first.events.map{it.seq})
        assertEquals(8L,first.cursor)
        assertEquals(first.events,first.advanceCloud(page,true).events)
        assertEquals(0L,job.advanceCloud(page,false).cursor)
        assertEquals("", "function_call imported".cloudMessage())
    }

    @Test fun capabilityPathsNeverAcceptAHostRedirectOrAnotherUsersId(){
        listOf("https://other.example/api","/plans/../revoke","/plans?before=0#hack",
            "/plans/"+testPlanId+"?x=1","/plans/%2f","/tasks").forEach{path->
            assertTrue(runCatching{CloudRequest("GET",path)}.isFailure)
        }
        assertTrue(runCatching{CloudRequest("POST","/plans")}.isFailure)
        assertTrue(runCatching{CloudRequest("GET","/plans",session="bad\nName")}.isFailure)
        assertTrue(runCatching{CloudRequest("POST","/revoke","{}".encodeToByteArray(),legacy=true)}.isFailure)
    }

    @Test fun uploadedNotesAreDeduplicatedAndCredentialsAreRejected(){
        val notes="正文 https://xhslink.com/a/abc?xsec_token=remove 分享 https://xhslink.com/a/abc#frag".noteLinks()
        assertEquals(listOf(CloudNote("","https://xhslink.com/a/abc")),notes)
        val seed=testJob().copy(search=false,routes=true,imported=true)
        val submission=freezeSubmission(seed,LocalDate.of(2026,12,27),"不赶车",null,
            notes+notes,PreparedImages(slices=listOf("abc","abc"),proof="receipt",text="截图正文"),false)
        val body=Json.parseToJsonElement(submission.body.decodeToString()).jsonObject
        assertEquals(seed.question,body.cloudString("question"))
        assertEquals("不赶车",body.cloudString("preferences"))
        assertEquals(2,body.cloudList("notes").size)
        assertEquals(1,body.cloudList("images").size)
        assertEquals(false,body.cloudBool("routes"))
        assertFalse(body.toString().contains("xsec_token"))
        assertFalse(body.toString().contains("Authorization"))
        assertEquals(submission.body.fingerprint(),submission.job.bodyDigest)
        assertEquals("receipt",submission.job.attachmentDigest)
        listOf(CloudNote("Cookie: personal"),CloudNote("站点","https://example.org/foo"),
            CloudNote("","https://127.0.0.1/x"),CloudNote("","https://xhslink.com/a/abc?token=secret"))
            .forEach{assertTrue(runCatching{it.checkedNote()}.isFailure)}
    }

    @Test fun pointAndVerifiedCitationsFollowStableRowsOnly(){
        val job=testJob().copy(version=1,status="completed")
        val result=job.decodeResult(testResult())
        val draft=requireNotNull(result.draft)
        val a=draft.days.first().items.first()
        val b=draft.days.first().items.last()
        assertEquals(1,result.brief.points)
        assertEquals("09:00",a.startTime)
        assertEquals("09:25",a.guidance.last().time)
        assertEquals("茅屋",a.guidance.last().action)
        assertEquals("北门开放",a.evidence.single().fact)
        assertTrue(b.evidence.isEmpty())
        assertNull(b.atlasPoint)
        assertEquals("https://example.org/museum",result.sources.single().url)
        val book=draft.cloudMap("ALONG")
        assertEquals(30.662853,requireNotNull(book.route.first().latitude),0.0000001)
        assertNull(book.route.last().latitude)
        val edits=draft.copy(days=listOf(draft.days.single().copy(items=listOf(a.copy(title="别的同名景点"),b))))
        val restored=result.restoreEdited(cloudCodec.encodeToString(StructuredItinerary.serializer(),edits))
        assertNull(restored.draft?.days?.single()?.items?.first()?.atlasPoint)
    }

    @Test fun overlappingTimesPreserveHumanGuideWithoutImportAction(){
        val invalid=Json.parseToJsonElement(testPlan().toString().replace("10:30","09:15")).jsonObject
        val result=testJob().copy(version=1,status="partial").decodeResult(testResult(invalid))
        assertTrue(result.brief.guideOnly)
        assertNull(result.draft)
        assertTrue(result.notices.isNotEmpty())
        assertTrue(result.guide.contains("浣花溪"))
        assertFalse(result.guide.contains("dayIndex"))
    }

    @Test fun coordinateDatumAndConfidenceAreMandatory(){
        val original=testPlan().cloudRows().first().getValue("point").jsonObject
        assertNotNull(original.pointGeo())
        listOf("crs" to JsonPrimitive("GCJ-02"),"confidence" to JsonPrimitive("medium"),
            "lat" to JsonPrimitive(130.0),"lon" to JsonPrimitive(-190.0)).forEach{
            assertNull(JsonObject(original+it).pointGeo())
        }
    }

    @Test fun roadProjectionRequiresTrueNetworkAndConsistentEndpoints(){
        val route=Json.parseToJsonElement("""{
          "status":"routed","mode":"walk","crs":"WGS84","geometry":[[30.0,104.0],[30.001,104.0]],
          "durationMinutes":2,"distanceM":111,"checkedAt":1700000000,"stairs":true
        }""").jsonObject
        val a=GeoPoint(30.0,104.0);val b=GeoPoint(30.001,104.0)
        val value=requireNotNull(route.routed(a,b))
        assertEquals("步行",value.first.mode)
        assertEquals(111,value.second.distanceMeters)
        assertTrue(value.second.stairs)
        assertEquals(1700000000000L,value.second.checkedAt)
        assertNull(route.routed(GeoPoint(31.0,103.0),b))
        assertNull(JsonObject(route+("status" to JsonPrimitive("schematic"))).routed(a,b))
        assertNull(JsonObject(route+("distanceM" to JsonPrimitive(12000))).routed(a,b))
        assertNull(JsonObject(route+("geometry" to JsonArray(emptyList()))).routed(a,b))
    }

    @Test fun transportFailuresRemainDifferentFromPaidUnknownAndCancellation(){
        val seed=testJob()
        val uploaded=seed.advanceCloud(seed.testReceipt("running"))
        val pending=uploaded.withAction("pause").disconnected(java.io.IOException("irrelevant"))
        assertEquals("running",pending.status)
        assertNotNull(pending.command)
        assertTrue(pending.failure.contains("尚未确认"))
        assertTrue(pending.needsSync)
        val unauthorized=pending.disconnected(cloudHttpError(401))
        assertTrue(unauthorized.requiresAction)
        assertFalse(unauthorized.needsSync)
        assertEquals("running",unauthorized.status)
        val unknown=uploaded.advanceCloud(seed.testReceipt("unknown"))
        assertFalse(unknown.needsSync)
        assertFalse(unknown.active)
        val expired=uploaded.disconnected(cloudHttpError(404))
        assertTrue(expired.localOnly)
        assertFalse(expired.needsSync)
        assertEquals("expired",expired.status)
        assertNull(seed.disconnected(cloudHttpError(429)).acceptedLabel)
    }

    @Test fun mediaNeedsDigestTrustedProxyCreditLicenseAndOriginal(){
        val sha="8a487875974c8c5bd7aff1c656ab584414ab0121a4113bc5df7200b0e6ee2d5e"
        val sample=buildJsonObject{
            put("author","User:唐戈");put("title","Du Fu cao tang.jpg");put("license","CC BY-SA 3.0")
            put("licenseUrl","https://creativecommons.org/licenses/by-sa/3.0/")
            put("sourceUrl","https://commons.wikimedia.org/wiki/File:Du_Fu_cao_tang.jpg")
            put("width",500);put("height",333);put("sha256",sha);put("checkedAt",1798340376)
            put("url","https://140.83.39.23/along-travel/media/"+sha+".jpg")
        }
        val photo=requireNotNull(sample.publicPhoto("Q4390891"))
        assertEquals("User:唐戈",photo.artist)
        assertEquals(sha,photo.image)
        assertEquals("CC BY-SA 3.0",photo.license)
        listOf("url" to "https://127.0.0.1/"+sha,"sourceUrl" to "https://example.org/wiki/File:Art.jpg",
            "license" to "CC BY-NC-ND 4.0","author" to "unknown","sha256" to "4".repeat(64)).forEach{(key,value)->
            assertNull(JsonObject(sample+(key to JsonPrimitive(value))).publicPhoto("Q4390891"))
        }
    }
}

