package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CloudRevision70Test {
    private val trip=TripEntity("trip","私人家庭旅程",TripStatus.UPCOMING,startDate="2027-04-27",
        endDate="2027-04-27",defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="",
        preferences="私人小账本",guideInfo="私有照片")
    private val day=DayEntity("day",trip.id,1,"2027-04-27",primaryCity="成都",sortOrder=1000)
    private val one=ItemEntity("first",trip.id,day.id,PoolState.SCHEDULED,ItemType.SIGHTSEEING,
        "杜甫草堂",startLocalTime="09:00",durationMinutes=60,sortOrder=1000,createdAt="a",updatedAt="a",
        notes="家人联系方式",photoUri="content://personal/photo",address="我的私人地址",latitude=30.662853,
        longitude=104.026229,datum="WGS84",sourceType="ALONG")
    private val two=one.copy(id="second",title="浣花溪公园",startLocalTime="11:00",
        latitude=null,longitude=null,datum=null,sortOrder=2000)
    private val baseline=Book(trip,listOf(day),listOf(one,two))

    private fun poolMove(
        original:Book=baseline,actual:Book=original,ids:List<String>?=listOf(two.id),
        label:String="第1天移出浣花溪公园",keep:Boolean=false,preview:Boolean=false
    ):CloudRevision{
        val basis=original.cloudBasis(day.id,null)
        // When the candidate is explicitly kept, the proposed plan must
        // itself be feasible to exercise the ID conflict check.
        val base=basis.changed(one.id to if(keep)"09:15" else "10:45")
        val d=base.cloudList("days").single().jsonObject
        val rows=d.cloudList("items").filter{keep || it.jsonObject.cloudString("id")!=two.id}
        val plan=JsonObject(base+("days" to JsonArray(listOf(JsonObject(d+("items" to JsonArray(rows)))))))
        val job=testJob().copy(question="第一天轻松点，酒店和返程别动",trip=trip.id,baseVersion=basis.revision,
            focusDay=day.id,dayOnly=true,intent=if(preview)"preview" else "revise",status="completed",version=1,resultVersion=1)
        val packet=buildJsonObject{
            testResult(plan).forEach{(key,value)->put(key,value)}
            put("changes",buildJsonArray{add(label)})
            ids?.let{put("movedToPool",buildJsonArray{it.forEach{id->add(id)}})}
        }
        val result=job.decodeResult(packet)
        assertNotNull(result.notices.toString(),result.draft)
        return job.revision(actual,basis.local,result)
    }

    @Test fun confirmedPoolMoveClearsOverlapPreservesPersonalDataAndRequiresEntireReview(){
        for(change in listOf(poolMove(),poolMove(ids=null))){
            assertFalse(change.notes.toString(),change.readOnly)
            assertFalse(change.automatic)
            assertTrue(Review(baseline,change.changes,true).coupled)
            assertEquals(two.id,change.changes.single(Delta::movesToPool).id)
            val summary=baseline.reviewGroups(change.changes).toMap()
            assertEquals(one.title,summary["调整时段"])
            assertEquals(two.title,summary["移到待安排"])
            assertFalse("删除" in summary)
            val after=baseline.withChanges(change.changes)
            assertTrue(after.issues().toString(),after.issues().isEmpty())
            assertEquals("10:45",after.stop(one.id)?.startLocalTime)
            val removed=requireNotNull(after.stop(two.id))
            assertNull(removed.dayId)
            assertNull(removed.startLocalTime)
            assertEquals(PoolState.TRIP_POOL,removed.poolState)
            assertEquals(two.notes,removed.notes)
            assertEquals(two.photoUri,removed.photoUri)
            assertEquals(two.address,removed.address)
        }
        assertTrue(poolMove(preview=true).readOnly)
        assertTrue(runCatching{
            baseline.propose(listOf(Op("stop",two.id,mapOf("dayId" to "","startLocalTime" to ""))),
                true,"第一天轻松点",setOf(two.id,day.id))
        }.isFailure)
    }

    @Test fun reviewSummaryUsesOnlyVerifiedLocalNamesAndGroupsPoolRows(){
        val hotel=one.copy(title="测试酒店",type=ItemType.FOOD)
        val privateBook=baseline.copy(items=listOf(hotel,two))
        val body=privateBook.cloudBasis(null,null).projected
        assertFalse(body.toString().contains(hotel.title))
        assertTrue(body.toString().contains("私人安排 1"))
        val moved=listOf(hotel,two).map{old->
            Delta("stop",old.id,old.row(),old.copy(dayId=null,poolState=PoolState.TRIP_POOL,startLocalTime=null).row())
        }
        val groups=privateBook.reviewGroups(moved)
        assertEquals(listOf("移到待安排" to "测试酒店、浣花溪公园"),groups)
        assertFalse(groups.toString().contains("私人安排"))
        assertEquals(listOf("删除" to "测试酒店"),
            privateBook.reviewGroups(listOf(Delta("stop",hotel.id,hotel.row(),null))))
    }

    @Test fun noImplicitPoolMoveFromAmbiguityReuseOmissionProtectedOrEditedRows(){
        val edited=baseline.copy(items=listOf(one,two.copy(notes="后来补写")))
        val duplicate=baseline.copy(items=listOf(one,two,two.copy(id="third",startLocalTime="13:00")))
        val invalid=listOf(poolMove(ids=emptyList()),poolMove(ids=null,label="可以考虑移出浣花溪公园"),
            poolMove(ids=null,label="第2天移出浣花溪公园"),poolMove(keep=true),
            poolMove(actual=edited),poolMove(original=duplicate,ids=null))
        val locked=listOf(two.copy(fixedLevel=FixedLevel.HARD),two.copy(purchased=true),two.copy(type=ItemType.HOTEL),
            two.copy(type=ItemType.TRANSIT),two.copy(type=ItemType.TRANSPORT),two.copy(actualCostMinor=10L))
        for(change in invalid+locked.map{poolMove(original=baseline.copy(items=listOf(one,it)))}){
            assertTrue(change.changes.none(Delta::movesToPool))
            assertFalse(change.automatic)
        }
        assertTrue(poolMove(ids=emptyList()).readOnly)
    }

    private fun CloudBasis.changed(vararg times:Pair<String,String>):JsonObject{
        val edits=times.toMap()
        val days=projected.cloudList("days").map{d->
            val day=d.jsonObject
            val items=day.cloudList("items").map{r->
                val row=r.jsonObject
                val time=edits[row.cloudString("id")]
                if(time==null)row else JsonObject(row+("startTime" to JsonPrimitive(time)))
            }
            JsonObject(day+("items" to JsonArray(items)))
        }
        return JsonObject(projected+("days" to JsonArray(days)))
    }

    private fun CloudBasis.change(
        book:Book,plan:JsonObject,question:String="请把第一站推迟十分钟",intent:String="revise",
        target:String?=null
    ):CloudRevision{
        val job=testJob().copy(question=question,trip=trip.id,baseVersion=revision,target=target,
            intent=intent,status="completed",version=1,resultVersion=1)
        val result=job.decodeResult(testResult(plan))
        assertNotNull(result.draft)
        return job.revision(book,local,result)
    }

    @Test fun shareOnlyMinimalPlanNeverAddressPhotoOrPayment(){
        val b=baseline.copy(items=listOf(one,two.copy(type=ItemType.HOTEL,title="已预订的酒店",
            actualCostMinor=987654321L,purchased=true,payer="受保护的付款人")))
        val basis=b.cloudBasis(null,null)
        val text=basis.projected.toString()
        listOf("私人家庭旅程","地址","私有照片","content:","私有","家人","付款人","酒店","987654321",
            "latitude","longitude","30.662853","_rowVersions","purchased","actualCostMinor","preferences")
            .forEach{assertFalse("unexpected "+it,text.contains(it))}
        assertTrue(text.contains("杜甫草堂"))
        assertTrue(basis.projected.cloudRows().last().cloudBool("locked")==true)
        assertEquals(b.versionTag(),basis.revision)
        assertEquals(basis.revision,basis.local.cloudString("revision"))
    }

    @Test fun ordinaryExplicitRetimePreservesStableIdsAndPrivateColumns(){
        val basis=baseline.cloudBasis(null,null)
        val result=basis.change(baseline,basis.changed(one.id to "09:10"))
        assertTrue(result.notes.toString(),result.automatic)
        val changed=baseline.withChanges(result.changes)
        assertEquals("09:10",changed.stop(one.id)?.startLocalTime)
        assertEquals(one.photoUri,changed.stop(one.id)?.photoUri)
        assertEquals(one.notes,changed.stop(one.id)?.notes)
        assertEquals(one.address,changed.stop(one.id)?.address)
        assertEquals(one.latitude,changed.stop(one.id)?.latitude)
        assertEquals(two,changed.stop(two.id))
    }

    @Test fun inquiryOrPreviewCanNeverAutoCommit(){
        val basis=baseline.cloudBasis(null,null)
        val change=basis.changed(one.id to "09:10")
        val preview=basis.change(baseline,change,"只看方案，请把第一站推迟十分钟","preview")
        assertTrue(preview.readOnly)
        assertFalse(preview.automatic)
        val question=basis.change(baseline,change,"第一站推迟十分钟可以吗？")
        assertFalse(question.automatic)
        assertFalse(basis.change(baseline,change,"如果第一站推迟十分钟").automatic)
    }

    @Test fun oneManualEditDoesNotBlockUnrelatedSafeDiff(){
        val basis=baseline.cloudBasis(null,null)
        val local=one.copy(notes="刚刚手改",updatedAt="b")
        val next=baseline.copy(items=listOf(local,two))
        val result=basis.change(next,basis.changed(one.id to "09:10",two.id to "11:20"))
        assertFalse(result.automatic)
        assertEquals(listOf(two.id),result.changes.map{it.id})
        val applied=next.withChanges(result.changes)
        assertEquals(local,applied.stop(one.id))
        assertEquals("11:20",applied.stop(two.id)?.startLocalTime)
    }

    @Test fun bookedVisitedLodgingAndHardLocksArePreserved(){
        listOf(one.copy(type=ItemType.HOTEL),one.copy(purchased=true),one.copy(actualCostMinor=7400),
            one.copy(sourceType="手动落点"),one.copy(editedSteps="""[{"origin":"手动编辑"}]"""),
            one.copy(actualCostMinor=0L),one.copy(sourceVisit="private"),one.copy(arrivedAt="now"),
            one.copy(actualCompletedAt="done"),one.copy(fixedLevel=FixedLevel.SOFT),
            one.copy(bookingNote="已经预订，确认信息保存在本机"),one.copy(notes="我已购买门票"),
            one.copy(fixedLevel=FixedLevel.HARD),one.copy(status=ItemStatus.COMPLETED),
            one.copy(priority=Priority.MUST_GO)).forEach{locked->
            val book=baseline.copy(items=listOf(locked,two))
            val basis=book.cloudBasis(null,null)
            val outcome=basis.change(book,basis.changed(one.id to "09:30"))
            assertTrue(basis.projected.cloudRows().first().cloudBool("locked")==true)
            assertTrue(outcome.changes.isEmpty())
            assertFalse(outcome.automatic)
        }
    }

    @Test fun informationalBookingTipsAreNotARecordedPurchase(){
        assertFalse(one.copy(notes="如果已购票可以直接检票").cloudLocked())
        assertFalse(one.copy(bookingNote="建议预约，尚未购票").cloudLocked())
        val booked=one.copy(notes="出发前联系家人。我已经订票，留足进站时间")
        assertTrue(booked.cloudLocked())
        val pending=baseline.cloudBasis(null,null)
        val nowBooked=baseline.copy(items=listOf(one.copy(purchased=true),two))
        val checked=pending.change(nowBooked,pending.changed(one.id to "09:30"))
        assertTrue(checked.changes.isEmpty())
        assertFalse(checked.automatic)
    }

    @Test fun returnProtectionIsNotAMerePreviewInstruction(){
        val text="第三天轻松点，酒店和返程别动"
        assertEquals("revise",cloudIntent(text,"对话",true,false,false))
        val locked=baseline.copy(items=listOf(one,two.copy(type=ItemType.TRANSPORT)))
            .cloudBasis(null,null,text).projected.cloudRows()
        assertEquals(false,locked.first().cloudBool("locked"))
        assertEquals(true,locked.last().cloudBool("locked"))
        assertEquals("preview",cloudIntent("假设第三天轻松点，酒店和返程别动","对话",true,false,false))
    }

    @Test fun removedRowsDuplicateIdsAndChangedDayCannotCauseDeletion(){
        val basis=baseline.cloudBasis(null,null)
        val duplicate=Json.parseToJsonElement(basis.projected.toString().replace("\"second\"","\"first\"")).jsonObject
        assertTrue(basis.change(baseline,duplicate).changes.isEmpty())
        val moved=baseline.copy(days=listOf(day.copy(date="2027-04-28")))
        assertTrue(basis.change(moved,basis.changed(one.id to "09:05")).changes.isEmpty())
        val noLocalOne=baseline.copy(items=listOf(two))
        assertTrue(basis.change(noLocalOne,basis.changed(one.id to "09:05")).changes.isEmpty())
    }
}

