package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.stationAlbumKey
import java.time.LocalDate
import java.util.Base64
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudAlbum85Test {
    @get:Rule val folder=TemporaryFolder()
    private fun disk()=CloudVault.at(folder.root,SecretKeySpec(ByteArray(32){it.toByte()},"AES"))
    private fun create(job:CloudJob,base:JsonObject?=null)=freezeSubmission(job,LocalDate.parse("2027-04-27"),
        "",base,emptyList(),PreparedImages(),false)
    private fun frozen(job:CloudJob,base:JsonObject?=null)=Json.parseToJsonElement(
        create(job,base).body.decodeToString()).jsonObject.cloudString("media")
    private val plan=Json.parseToJsonElement(testPlan().toString().replace(
        "\"id\":\"first\"","\"id\":\"first\",\"type\":\"SIGHTSEEING\"").replace(
        "\"id\":\"w299409723\"","\"id\":\"w299409723\",\"role\":\"SUBJECT\"")).jsonObject
    private val digest=plan.planDigest()
    private val pixels=ByteArray(1024){it.toByte()}
    private fun packet(row:String="first",point:String="w299409723",serial:Int=3,
                       version:Int=1,proof:String=digest)=buildJsonObject{
        put("id",testPlanId);put("version",version);put("digest",proof)
        put("state","done");put("serial",serial)
        putJsonArray("entries"){addJsonObject{
            putJsonArray("rows"){add(row)}
            put("pointId",point);put("layout","landscape-3x2-1");put("kind","illustration")
            put("sha256",pixels.fingerprint());put("quality",82);put("purpose","cover")
            put("width",1440);put("height",960);put("mime","image/jpeg")
            put("label","AI 示意");put("cached",true);put("content",Base64.getEncoder().encodeToString(pixels))
        }}
    }
    private fun CloudJob.snapshot(state:String="done",serial:Int=3)=JsonObject(testReceipt("completed",1,true)+
        mapOf("albumState" to JsonPrimitive(state),"albumSerial" to JsonPrimitive(serial),
            "resultDigest" to JsonPrimitive(digest)))
    private fun finalJob():Pair<CloudJob,CloudResult>{
        val job=testJob().copy(allowArt=true)
        val received=job.advanceCloud(job.snapshot())
        val result=received.decodeResult(testResult(plan))
        val saved=received.copy(resultVersion=1,resultStatus="completed",brief=result.brief,resultStamp=digest.take(16))
        return saved to result
    }

    @Test fun automaticCreationRequiresSpecificConsentAndFreshPublicTrip(){
        val job=testJob()
        assertFalse(CloudOptions().autoArt)
        assertEquals("real",frozen(job))
        val yes=job.copy(allowArt=true)
        assertEquals("complete",frozen(yes))
        assertNull(frozen(yes.copy(search=false)))
        assertNull(frozen(yes.copy(routes=false)))
        assertEquals("real",frozen(yes.copy(sensitive=true)))
        assertEquals("real",frozen(yes.copy(intent="revise",trip="trip-test")))
        assertEquals("real",frozen(yes,plan))
    }

    @Test fun encryptedOptionalGetSurvivesRestartWithoutResubmitting()=runBlocking{
        val saved=disk()
        saved.persistIdentity(saved.ensureIdentity().registered(buildJsonObject{
            put("accountId","usr_"+"2".repeat(32));put("accessToken","4".repeat(64));put("retentionDays",7)
        }))
        val frozen=create(testJob().copy(allowArt=true))
        saved.stage(frozen)
        val requests=mutableListOf<String>()
        val api=CloudTransport{request,_->
            requests.add(request.method+" "+request.path)
            when{
                request.path=="/plans"->frozen.job.snapshot()
                request.path.endsWith("/result")->testResult(plan)
                request.path.endsWith("/album")->packet()
                else->error("unexpected request")
            }
        }
        CloudSync(saved,api).sync(frozen.job,publish={})
        val job=disk().list().single()
        assertTrue(job.confirmedFinal)
        assertTrue(job.needsSync)
        assertTrue(job.albumReady)
        assertEquals(2,requests.size)
        val old=disk().readResult(job)
        val complete=CloudSync(disk(),api).fetchAlbum(job)
        assertFalse(complete.needsSync)
        assertEquals(3L,complete.albumSaved)
        val restored=disk().list().single()
        assertEquals(old,disk().readResult(restored))
        assertEquals(packet(),disk().album(restored))
        assertEquals(3,requests.size)
        assertTrue(requests.last().startsWith("GET ") && requests.last().endsWith("/album"))
        assertFalse(folder.root.listFiles()!!.any{it.readBytes().decodeToString().contains("AI 示意")})
        disk().discard(restored)
        assertNull(disk().album(restored))
        assertTrue(runCatching{disk().keepAlbum(restored,packet())}.isFailure)
    }

    @Test fun commandsAreScopedAndCannotChangeTheCompletedItinerary(){
        val (job,_)=finalJob()
        val running=job.advanceCloud(job.snapshot("working",4))
        val paused=running.withAction("albumPause")
        val sent=paused.commandRequest()
        assertEquals("POST",sent.method)
        assertTrue(sent.path.endsWith("/album"))
        val body=Json.parseToJsonElement(sent.body!!.decodeToString()).jsonObject
        assertEquals(digest,body.cloudString("digest"))
        assertEquals("pause",body.cloudString("action"))
        assertEquals(1L,body.cloudLong("version"))
        assertEquals(sent.idem,paused.commandRequest().idem)
        val ack=paused.acknowledgeAction(job.snapshot("paused",5))
        assertTrue(ack.confirmedFinal)
        assertEquals("paused",ack.albumState)
        assertTrue(ack.withAction("albumResume").command!=null)
        assertTrue(ack.withAction("albumCancel").command!=null)
        assertEquals("paused",ack.advanceCloud(job.snapshot("working",4)).albumState)
        assertTrue(runCatching{job.withAction("albumCancel")}.isFailure)
        assertTrue(runCatching{CloudRequest("DELETE",sent.path)}.isFailure)
        assertTrue(runCatching{CloudRequest("POST",sent.path,byteArrayOf())}.isFailure)
    }

    @Test fun staleReverseAndPrivateRepliesCannotProvidePictures(){
        val (job,result)=finalJob()
        val adopted=job.copy(adopted="sample",adoptedVersion=1)
        val extra=result.albumContent(adopted,packet()){it.artBytes()?.contentEquals(pixels)==true}
        assertTrue(extra.pictures.isEmpty())
        assertEquals(1,extra.reused)
        val art=extra.art.single()
        assertFalse(art.photo.specific)
        assertTrue(art.photo.uri.isIllustration())
        assertEquals(setOf(stationAlbumKey("sample","杜甫草堂",ItemType.SIGHTSEEING,"成都市",30.662853,104.026229)),art.keys)
        assertTrue(result.bundle(adopted,extra).photos.isEmpty())
        for(bad in listOf(packet(row="second"),packet(point="wrong")))
            assertTrue(result.albumContent(adopted,bad){true}.art.isEmpty())
        for(change in listOf(adopted.copy(decision="已撤销"),adopted.copy(sensitive=true),
            adopted.copy(editedVersion=1),adopted.copy(localOnly=true),adopted.copy(legacy=true)))
            assertTrue(result.albumContent(change,packet()){true}.art.isEmpty())
        for(wrong in listOf(packet(serial=1),packet(version=2),packet(proof="0".repeat(64))))
            assertTrue(runCatching{wrong.validateAlbum(job,3)}.isFailure)
        val next=adopted.advanceCloud(adopted.testReceipt("queued",2))
        assertFalse(next.acceptsAlbum)
        assertEquals(0L,next.albumSerial)
    }

    @Test fun citiesAreNotStationExitsAndIndependentParkSightsKeepTheirOwnIdentity(){
        val row=plan.cloudRows().first()
        val point=row.getValue("point").jsonObject
        val entry=packet().cloudList("entries").first().jsonObject
        fun visit(city:String,name:String,parent:String?=null,role:String="SUBJECT",title:String=name)=
            JsonObject(row+mapOf("title" to JsonPrimitive(title),"point" to buildJsonObject {
                point.forEach{(k,v)->put(k,v)}
                put("city",city);put("name",name);put("kind","attraction");put("role",role)
                if(parent!=null)put("parentId",parent)
            }))
        assertTrue(entry.matchesArtwork(visit("海口","骑楼老街")))
        assertTrue(entry.matchesArtwork(visit("南京市","美龄宫","park-123")))
        assertFalse(entry.matchesArtwork(visit("南京市","美龄宫","park-123",title="钟山风景区")))
        assertFalse(entry.matchesArtwork(visit("南京市","美龄宫",point.cloudString("id"))))
        assertFalse(entry.matchesArtwork(visit("海口","演丰镇","park-123","GATE")))
        assertFalse(entry.matchesArtwork(visit("海口","美兰机场出站口")))
    }

    @Test fun oldItinerariesOfferFillOnlyForMissingPublicSightsAndNeverResendUnknownCharges(){
        val (job,result)=finalJob()
        val old=job.copy(albumSerial=0,albumState="",adopted="trip",adoptedVersion=1)
        val pending=result.albumContent(old,null).missing.single()
        assertEquals("杜甫草堂",pending.title)
        assertEquals(1,pending.stations.size)
        assertEquals("fill",Json.parseToJsonElement(old.withAction("albumFill").command!!.body)
            .jsonObject.cloudString("action"))
        fun absent(art:Boolean):JsonObject {
            val source=packet()
            val first=source.cloudList("entries").first().jsonObject
            val row=buildJsonObject {
                put("rows",first.getValue("rows"));put("pointId",first.getValue("pointId"))
                put("layout",first.getValue("layout"));put("kind","missing");put("code","uncertain")
                if(art)put("purpose","stop")
            }
            return JsonObject(source+("entries" to JsonArray(listOf(row))))
        }
        val retry=result.albumContent(old,absent(false))
        assertEquals(listOf(pending),retry.missing)
        assertFalse(retry.unknown)
        val withheld=result.albumContent(old,absent(true))
        assertTrue(withheld.missing.isEmpty())
        assertTrue(withheld.unknown)
        assertEquals(pending.stations,withheld.blocked)
        assertTrue(result.albumContent(old.copy(sensitive=true),null).missing.isEmpty())
        assertTrue(result.albumContent(old,packet()){true}.missing.isEmpty())
    }

    @Test fun oneBrokenDownloadDoesNotHideOtherSightsAndRestartOnlyGetsMissingBytes()=runBlocking{
        val (job,_)=finalJob()
        val vault=disk()
        vault.persistIdentity(vault.ensureIdentity().registered(buildJsonObject{
            put("accountId","usr_"+"2".repeat(32));put("accessToken","4".repeat(64));put("retentionDays",7)
        }))
        vault.stageResult(job,testResult(plan))
        val other=pixels.reversedArray()
        val one=pixels.fingerprint()
        val two=other.fingerprint()
        val item=packet().cloudList("entries").single().jsonObject
        val entries=listOf(one,two).map {hash->
            JsonObject(item-"content"+mapOf("separate" to JsonPrimitive(true),"sha256" to JsonPrimitive(hash)))
        }
        val manifest=JsonObject(packet()+("entries" to JsonArray(entries)))
        val requests=mutableListOf<String>()
        val api=CloudTransport{req,_->
            assertEquals("GET",req.method)
            requests.add(req.path)
            if(req.path.endsWith("/album"))manifest else {
                val hash=req.path.substringAfter("image=").substringBefore("&")
                assertTrue(req.path.endsWith("&digest="+digest))
                if(hash==one && requests.size==2)throw cloudHttpError(404)
                buildJsonObject {
                    put("id",job.remote);put("version",1);put("digest",digest);put("sha256",hash)
                    put("content",Base64.getEncoder().encodeToString(if(hash==one)pixels else other))
                }
            }
        }
        val partial=CloudSync(vault,api).fetchAlbum(job)
        assertEquals(1,partial.albumPending)
        assertTrue(partial.needsSync && !partial.canFillSights)
        assertArrayEquals(other,disk().imageBytes(partial,two))
        assertEquals(manifest,disk().album(partial))
        val restored=disk().list().single()
        val done=CloudSync(disk(),api).fetchAlbum(restored)
        assertArrayEquals(pixels,disk().imageBytes(done,one))
        assertEquals(4,requests.size)
        assertEquals(requests[1],requests.last())
        assertFalse(done.needsSync)
        assertEquals(0,done.albumFailures)
        assertTrue(runCatching{CloudRequest("DELETE",requests.last())}.isFailure)
        disk().discard(done)
        assertNull(disk().imageBytes(done,two))
    }

    @Test fun noIllustratedDirectionsOrTicketStations(){
        val entry=packet().cloudList("entries").first().jsonObject
        val row=plan.cloudRows().first()
        assertTrue(entry.matchesArtwork(row))
        for(label in listOf("车站","北门","博物馆入口","换乘通道","无障碍坡道","停车场","航站楼","停车位置")){
            assertFalse(label,entry.matchesArtwork(JsonObject(row+("title" to JsonPrimitive(label)))))
        }
        for(kind in listOf("TRANSPORT","TRANSIT","FOOD","HOTEL","BUFFER","NOTE"))
            assertFalse(kind,entry.matchesArtwork(JsonObject(row+("type" to JsonPrimitive(kind)))))
        assertNull(JsonObject(entry+("sha256" to JsonPrimitive("0".repeat(64)))).artBytes())
    }
}
