package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CloudPlaces70Test {
    private val first=testPlan().cloudRows().first()
    private val rawPoint=JsonObject(first.getValue("point").jsonObject+mapOf(
        "role" to JsonPrimitive("SUBJECT"),"district" to JsonPrimitive("青羊区"),
        "url" to JsonPrimitive("https://www.openstreetmap.org/way/299409723"),
        "snapshotAt" to JsonPrimitive("2026-12-25T21:21:35Z")))
    private fun decode(row:JsonObject):CloudResult {
        val root=testPlan()
        val day=root.cloudList("days").first().jsonObject
        val items=JsonArray(listOf(row,day.cloudList("items").last()))
        val days=JsonArray(listOf(JsonObject(day+("items" to items))))
        val plan=JsonObject(root+("days" to days))
        return testJob().copy(version=1,status="completed").decodeResult(testResult(plan))
    }
    private fun variant(role:String,id:String,city:String="成都市",parent:String="w299409723")=
        JsonObject(rawPoint+mapOf("role" to JsonPrimitive(role),"id" to JsonPrimitive(id),
            "name" to JsonPrimitive("草堂北门"),"city" to JsonPrimitive(city),"lat" to JsonPrimitive(30.663143),
            "parentId" to JsonPrimitive(parent)))

    @Test fun stationAndBranchLabelsRetainTheirMappedPlaceKind(){
        for((role,kind,label) in listOf(
            Triple("STATION","aerodrome","机场"), Triple("STATION","station","车站"),
            Triple("STATION","metro","地铁站"),
            Triple("STATION","ferry_terminal","码头"),Triple("BRANCH","hotel","住宿地点"),
            Triple("BRANCH","marketplace","市场"),Triple("BRANCH","restaurant","门店"),
            Triple("BRANCH","unknown","地图定位"),Triple("GATE","hotel","门点")
        )){
            assertEquals(label,role.cloudRoleLabel(kind))
            val point=JsonObject(rawPoint+mapOf("role" to JsonPrimitive(role),"kind" to JsonPrimitive(kind)))
            val saved=JsonObject(first+("point" to point)).serverEvidence(null).single{it.topic=="地理位置"}
            assertTrue(saved.fact.startsWith(label+" · "))
        }
    }

    @Test fun areaIsNeverPromotedToEntranceAcrossSaveAndBackup(){
        for(role in listOf("SUBJECT","AREA","STREET","PEAK")){
            val point=JsonObject(rawPoint+("role" to JsonPrimitive(role)))
            val draft=requireNotNull(decode(JsonObject(first+("point" to point))).draft)
            val saved=draft.cloudMap("ALONG").route.first()
            assertTrue(saved.cloudAreaMarker())
            assertTrue(saved.copy(travelEvidence=saved.importedSources()).cloudAreaMarker())
            assertFalse(saved.copy(latitude=30.667).cloudAreaMarker())
            assertFalse(saved.copy(datum="GCJ-02").cloudAreaMarker())
            assertFalse(saved.copy(sourceType="手动落点").cloudAreaMarker())
            assertFalse(saved.copy(latitude=null,longitude=null).cloudAreaMarker())
            assertFalse(saved.copy(travelEvidence=null).cloudAreaMarker())
            assertEquals("2026-12-25",saved.stationSources()!!.entries.single{it.topic=="地理位置"}.checked)
        }
        val old=requireNotNull(decode(first).draft).cloudMap("ALONG").route.first()
        assertFalse(old.cloudAreaMarker())
        assertNotNull(old.worldPoint())
        assertFalse(old.stationSources()!!.stored().contains("areaPoint"))
    }

    @Test fun ambiguousNamesStayUnmappedUntilExplicitChoice(){
        val firstCandidate=JsonObject(rawPoint-"confidence")
        val second=JsonObject(firstCandidate+mapOf("id" to JsonPrimitive("n17"),"city" to JsonPrimitive("上海市"),
            "district" to JsonPrimitive("浦东新区"),"lat" to JsonPrimitive(31.2),"lon" to JsonPrimitive(121.52)))
        val location=buildJsonObject{
            put("status","ambiguous");put("reason","有同名地点")
            put("candidates",JsonArray(listOf(firstCandidate,second,
                JsonObject(second+("lat" to JsonPrimitive(100.0))),JsonObject(rawPoint+("url" to JsonPrimitive("file:/x"))))))
        }
        val row=JsonObject(first-"point"+("location" to location))
        val result=decode(row)
        val draft=checkNotNull(result.draft)
        val entry=draft.days.first().items.first()
        assertNull(entry.atlasPoint)
        val book=draft.cloudMap("ALONG")
        val original=book.route.first()
        assertTrue(original.unconfirmedCloudPlace())
        assertNull(original.worldPoint("成都"))
        assertNull(CityAtlas.point(original,"成都"))
        val manual=original.copy(latitude=30.66,longitude=104.02,datum="WGS84")
        assertFalse(manual.unconfirmedCloudPlace())
        assertEquals(GeoPoint(30.66,104.02),manual.worldPoint())
        val choices=row.placeChoices(entry,"成都")
        assertEquals(2,choices.size)
        val choice=choices.single{it.city=="上海市"}
        val picked=draft.selectCloudPlace(0,0,choice)
        val restored=checkNotNull(result.restoreEdited(picked.editedPayload()).draft)
        val value=restored.days.single().items.first()
        assertEquals("上海市",value.city)
        assertEquals("n17",value.atlasPoint?.selection)
        assertEquals(31.2,requireNotNull(value.atlasPoint).latitude,1e-6)
        assertFalse(value.pendingPlace)
        assertNull(value.approach)
        assertTrue(value.evidence.none{it.fact=="北门开放"})
        assertFalse(picked.editedPayload().contains("latitude"))
        val unsafe=result.restoreEdited(picked.editedPayload().replace("n17","malformed-id"))
        assertNull(unsafe.draft?.days?.first()?.items?.first()?.atlasPoint)
        val renamed=result.restoreEdited(picked.editedPayload().replace("杜甫草堂","新地点"))
        assertNull(renamed.draft?.days?.first()?.items?.first()?.atlasPoint)
    }

    @Test fun accessibilityBelongsToTheGateAndNeverToANearbyStation(){
        val tagged=JsonObject(rawPoint+("wheelchair" to JsonPrimitive("yes")))
        val negative=JsonObject(variant("GATE","entry-a")+("wheelchair" to JsonPrimitive("no")))
        val limited=JsonObject(variant("GATE","entry-b")+("wheelchair" to JsonPrimitive("limited")))
        val other=JsonObject(variant("GATE","entry-c",parent="not-this-station")+("wheelchair" to JsonPrimitive("yes")))
        val untagged=variant("GATE","entry-d")
        val row=JsonObject(first+mapOf("point" to tagged,"access" to JsonArray(listOf(negative,limited,other,untagged))))
        val result=decode(row)
        val draft=requireNotNull(result.draft)
        val item=draft.days.first().items.first()
        val choices=row.placeChoices(item,"成都")
        assertEquals(listOf("此处轮椅不可通行","此处轮椅通行受限",null),choices.map{it.mobility})
        assertTrue(item.evidence.any{"此处轮椅可达" in it.fact && POINT_ACCESS_NOTE in it.fact})
        val selected=draft.selectCloudPlace(0,0,choices.first())
        val restored=requireNotNull(result.restoreEdited(selected.editedPayload()).draft).days.first().items.first()
        assertTrue(restored.evidence.any{"此处轮椅不可通行" in it.fact && POINT_ACCESS_NOTE in it.fact})
        assertFalse(restored.evidence.any{"此处轮椅可达" in it.fact})
        for(invalid in listOf(JsonNull,JsonPrimitive("true"),JsonPrimitive(true),JsonPrimitive(1),JsonPrimitive("YES"))){
            assertNull(JsonObject(rawPoint+("wheelchair" to invalid)).wheelchairLabel())
        }
    }

    @Test fun onlyVerifiedDoorOfTheCorrectPlaceCanOverrideTheArea(){
        val doors=listOf(variant("GATE","door1"),variant("EXIT","door2"),variant("GATE","door3",parent="elsewhere"),
            variant("ENTRANCE","door4",city="北京市"),JsonObject(variant("ENTRANCE","door5")-"confidence"))
        val row=JsonObject(first+mapOf("point" to rawPoint,"access" to JsonArray(doors)))
        val source=decode(row)
        val draft=requireNotNull(source.draft)
        val choices=row.placeChoices(draft.days.single().items.first(),"成都")
        assertEquals("door1",choices.single().id)
        val selected=draft.selectCloudPlace(0,0,choices.single())
        val restored=requireNotNull(source.restoreEdited(selected.editedPayload()).draft)
        val saved=restored.cloudMap("ALONG").route.first()
        assertFalse(saved.cloudAreaMarker())
        assertEquals("草堂北门",saved.entranceNote)
        assertEquals(30.663143,requireNotNull(saved.latitude),1e-7)
        assertTrue(saved.stationSources()!!.entries.any{it.fact=="北门开放"})
        assertTrue(saved.stationSources()!!.entries.none{it.fact.contains("总览")})
    }

    @Test fun exactCountyCanResolveUnderItsPrefectureButWrongCitiesCannot(){
        val row=ParsedItem("杜甫草堂",city="青羊区")
        assertNotNull(rawPoint.receiptPoint(row,"青羊区"))
        assertNotNull(rawPoint.receiptPoint(row,"成都市"))
        assertNull(rawPoint.receiptPoint(row,"北京市"))
        assertNull(rawPoint.receiptPoint(row.copy(city="北京市"),"北京"))
    }

    @Test fun ticketLinksSnapshotsAndClosuresHaveIndependentValidity(){
        val facts=Json.parseToJsonElement("""
            {"operator":"景区服务中心","guideReviewed":"2026-12-27","guideUrl":"https://example.org/visit",
             "bookingUrl":"https://example.org/ticket","applicableDate":"2026-12-28","timezone":"Asia/Shanghai",
             "source":"公共地图","sourceUrl":"https://example.org/place","snapshotAt":"2026-12-24T00:04:00Z",
             "regular":{"openingHours":"09:00–17:00"},
             "notices":[{"scope":"文物馆","validFrom":"2026-12-26","validThrough":"2026-12-30",
                "checked":"2026-12-27","sourceUrl":"https://example.org/closed","fact":"临时闭馆"}]}
        """).jsonObject
        val row=JsonObject(first+mapOf("point" to rawPoint,"facts" to facts))
        val matched=row.serverEvidence("2026-12-28")
        assertEquals(5,matched.size)
        assertTrue(matched.all{it.valid() && it.tentative})
        assertEquals("2026-12-24",matched.single{it.topic=="常规时段"}.checked)
        assertEquals("2026-12-27",matched.single{it.topic=="预约入口"}.checked)
        val closure=matched.single{it.topic=="到访日公告"}
        assertNotNull(closure.expiresAt)
        assertEquals("2026-12-28",closure.applicableDate)
        assertTrue(row.serverEvidence("2026-12-31").none{it.topic=="到访日公告"})
        assertTrue(row.serverEvidence(null).none{it.topic=="到访日公告"})
    }

    @Test fun earlyHotelMealSuffixOnlyPermitsTheSameVerifiedBuilding(){
        val point=JsonObject(rawPoint+mapOf(
            "precision" to JsonPrimitive("building"),"role" to JsonPrimitive("BRANCH"),
            "kind" to JsonPrimitive("hotel"),"name" to JsonPrimitive("测试酒店"),
            "anchorFor" to JsonPrimitive("测试酒店 · 酒店内用餐"),
            "anchorSourceUrl" to JsonPrimitive("https://example.org/dining")))
        fun build(pin:JsonObject,type:String="FOOD")=checkNotNull(decode(JsonObject(first+mapOf(
            "type" to JsonPrimitive(type),"title" to JsonPrimitive("测试酒店"),"point" to pin))).draft)
        val accepted=build(point).cloudMap("ALONG").route.first()
        assertTrue(accepted.cloudBuildingAnchor())
        assertTrue(accepted.entranceNote.orEmpty().contains(BUILDING_ARRIVAL_NOTE))
        assertNull(build(point,"HOTEL").days.first().items.first().atlasPoint)
        for((field,value) in mapOf("kind" to "park","role" to "STREET","city" to "三亚市","name" to "别家酒店",
            "anchorFor" to "测试酒店 · 大堂吧","anchorSourceUrl" to "file:///dining")){
            val altered=JsonObject(point+(field to JsonPrimitive(value)))
            assertNull(field,build(altered).days.first().items.first().atlasPoint)
        }
    }

    @Test fun restaurantAnchorNeverBorrowsHotelPicturesHoursOrDirections(){
        val authority="https://www.marriott.com/hotels/example/dining"
        val point=JsonObject(rawPoint+mapOf(
            "precision" to JsonPrimitive("building"),"name" to JsonPrimitive("测试酒店"),
            "anchorFor" to JsonPrimitive("天府餐厅"),"anchorSourceUrl" to JsonPrimitive(authority)))
        val restaurant=JsonObject(first+mapOf("type" to JsonPrimitive("FOOD"),"title" to JsonPrimitive("天府餐厅"),
            "point" to point,"locationNote" to JsonPrimitive("请到店核实具体楼层"),"sources" to JsonArray(emptyList()),
            "photos" to buildJsonArray{add(buildJsonObject{put("sourceUrl","https://example.org/hotel")})},
            "facts" to buildJsonObject{
                put("regular",buildJsonObject{put("openingHours","全天")})
                put("sourceUrl","https://example.org/hotel");put("snapshotAt","2026-12-27")
            }))
        val result=decode(restaurant)
        val item=checkNotNull(result.draft).cloudMap("ALONG").route.first()
        assertTrue(item.cloudBuildingAnchor())
        assertTrue(item.cloudAreaMarker())
        assertTrue(item.entranceNote.orEmpty().contains(BUILDING_ARRIVAL_NOTE))
        assertTrue(item.entranceNote.orEmpty().contains("楼层"))
        assertNull(item.editedSteps)
        assertEquals(0,result.brief.pictures)
        assertEquals(authority,checkNotNull(item.stationSources()).entries.single().url)
        assertFalse(item.copy(sourceType="手动落点").cloudBuildingAnchor())
        assertTrue(item.copy(travelEvidence=item.importedSources()).cloudBuildingAnchor())
        for(bad in listOf("anchorFor" to JsonPrimitive("另一家餐厅"),"anchorSourceUrl" to JsonPrimitive("file:/abc"))){
            val invalid=JsonObject(restaurant+("point" to JsonObject(point+bad)))
            val stop=checkNotNull(decode(invalid).draft).cloudMap("ALONG").route.first()
            assertTrue(stop.unconfirmedCloudPlace())
            assertFalse(stop.cloudBuildingAnchor())
            assertNull(stop.latitude)
            assertFalse(stop.entranceNote.orEmpty().contains(BUILDING_ARRIVAL_NOTE))
        }
    }

    @Test fun streetCornerIsNotThePreciseLocationOfAShopOrDoor(){
        val url="https://example.org/street"
        val anchor=JsonObject(rawPoint+mapOf(
            "precision" to JsonPrimitive("street_corner"),"name" to JsonPrimitive("小街与西路街口"),
            "role" to JsonPrimitive("STREET_POINT"),"anchorFor" to JsonPrimitive("街角茶室"),
            "anchorReviewed" to JsonPrimitive("2026-12-22"),"anchorSourceUrl" to JsonPrimitive(url)))
        val row=JsonObject(first+mapOf("type" to JsonPrimitive("FOOD"),"title" to JsonPrimitive("街角茶室"),
            "point" to anchor,"sources" to JsonArray(emptyList()),
            "photos" to buildJsonArray{add(buildJsonObject{put("sourceUrl",url)})}))
        val receipt=decode(row)
        val stop=checkNotNull(receipt.draft).cloudMap("ALONG").route.first()
        assertTrue(stop.cloudStreetCorner())
        assertFalse(stop.cloudBuildingAnchor())
        assertTrue(stop.cloudApproximateAnchor() && stop.cloudAreaMarker())
        assertEquals(STREET_CORNER_NOTE,stop.cloudAnchorNote())
        assertEquals(STREET_CORNER_NOTE,stop.entranceNote)
        assertEquals(0,receipt.brief.pictures)
        assertNull(stop.editedSteps)
        val basis=checkNotNull(stop.stationSources()).entries.single()
        assertEquals("2026-12-22",basis.checked)
        assertEquals(url,basis.url)
        assertNull(stop.copy(sourceType="手动落点").cloudAnchorNote())
        assertTrue(stop.copy(travelEvidence=stop.importedSources()).cloudStreetCorner())
        val invalid=JsonObject(row+("point" to JsonObject(anchor-"anchorFor")))
        assertTrue(checkNotNull(decode(invalid).draft).cloudMap("ALONG").route.first().unconfirmedCloudPlace())
    }

    @Test fun operatorSequenceRetainsItsOrderAndSourceWithoutImaginaryNavigation(){
        val url="https://example.org/guide"
        val inside=buildJsonObject{
            put("status","suggested");put("code","guide");put("guideUrl",url)
            put("source","景区管理处");put("guideReviewed","2026-12-27")
            put("guideSteps",buildJsonArray{listOf("shuttle","walk","visit","optional").forEachIndexed{i,mode->
                add(buildJsonObject{put("name","站"+i);put("mode",mode);put("note","以景区指引为准")})}})
            put("nodes",first.getValue("inside").jsonObject.getValue("nodes"))
        }
        fun variant(value:JsonObject)=decode(JsonObject(first+mapOf("inside" to value,"type" to JsonPrimitive("SIGHTSEEING"))))
        val result=variant(inside)
        assertTrue(result.stationLinks.any{it.url==url})
        val draft=checkNotNull(result.draft)
        val restored=checkNotNull(result.restoreEdited(draft.editedPayload()).draft)
        for(data in listOf(draft,restored)){
            val item=data.cloudMap("ALONG").route.first()
            val sequence=checkNotNull(item.operatorGuide())
            assertEquals(listOf("shuttle","walk","visit","optional"),sequence.steps.map{it.mode})
            assertEquals("2026-12-27",sequence.reviewed)
            assertEquals(url,sequence.url)
            assertNull(item.editedSteps)
            assertEquals(sequence,item.copy(travelEvidence=item.importedSources()).operatorGuide())
            assertNull(item.copy(city="海口").operatorGuide())
            assertNull(item.copy(title="其他景点").operatorGuide())
        }
        fun read(version:JsonObject)=checkNotNull(variant(version).draft).cloudMap("ALONG").route.first().operatorGuide()
        val guideMap=JsonObject(inside+mapOf("source" to JsonPrimitive("© OpenStreetMap contributors"),
            "noticeUrl" to JsonPrimitive("https://example.org/news")))
        assertEquals("",checkNotNull(read(guideMap)).source)
        assertEquals("景区管理处",checkNotNull(read(inside)).source)
        assertEquals("市文化局",checkNotNull(read(JsonObject(guideMap+("guideSource" to JsonPrimitive("市文化局"))))).source)
        assertEquals(1,variant(guideMap).stationLinks.count{it.url==url})
        assertEquals(1,variant(guideMap).stationLinks.count{it.url=="https://example.org/news"})
        val broken=JsonObject(guideMap+("noticeUrl" to JsonPrimitive("http://127.0.0.1/private")))
        assertEquals(listOf(url),broken.tourReferences().map{it.url})
        assertEquals(1,JsonObject(guideMap+("noticeUrl" to JsonPrimitive(url+"?utm_medium=test"))).tourReferences().size)
        for(badDate in listOf(JsonPrimitive("2026-02-31"),JsonPrimitive(123),JsonNull))
            assertNull(checkNotNull(read(JsonObject(inside+("guideReviewed" to badDate)))).reviewed)
        assertNull(read(JsonObject(inside+("guideUrl" to JsonPrimitive("https://localhost/test")))))
        assertNull(read(JsonObject(inside+("guideSteps" to buildJsonArray{add(JsonNull);add(JsonNull)}))))
    }

    @Test fun interruptedGuideStaysReadableWithoutBeingEditableOrSubmittingAgain(){
        val plan=buildJsonObject{put("tripName","断流稿");put("days",JsonArray(emptyList()))}
        val reply=JsonObject(testResult(plan)+mapOf("complete" to JsonPrimitive(false),
            "notes" to buildJsonArray{add("路线尚未核定")}))
        val job=testJob().copy(version=1,status="unknown",remote=testPlanId,hasResult=true)
        val result=job.decodeResult(reply)
        assertTrue(result.brief.guideOnly)
        assertNull(result.draft)
        assertTrue(result.guide.contains("草堂"))
        assertFalse(job.canAdd)
        val stored=job.copy(resultStatus=job.status,resultVersion=job.version,brief=result.brief)
        assertFalse(stored.needsSync)
        assertFalse(stored.autoReviewPending)
        assertEquals(result.guide,stored.decodeResult(reply,stored=true).guide)
        val note=job.decodeResult(JsonObject(reply-"guide"))
        assertEquals("路线尚未核定",note.guide)
        assertTrue(runCatching{job.decodeResult(JsonObject(reply-"guide"-"notes"))}.isFailure)
    }

    @Test fun staleCompletionCannotOverruleAcknowledgedStop(){
        val seed=testJob()
        val stopped=seed.advanceCloud(seed.testReceipt("cancelled",1,stamp=123))
        assertEquals("cancelled",stopped.advanceCloud(seed.testReceipt("completed",1,true,stamp=124),true).status)
        val pending=seed.advanceCloud(seed.testReceipt("stopping",1,stamp=123))
        assertEquals("stopping",pending.advanceCloud(seed.testReceipt("completed",1,true,stamp=124)).status)
        assertEquals("cancelled",pending.advanceCloud(seed.testReceipt("cancelled",1,stamp=125)).status)
    }
}
