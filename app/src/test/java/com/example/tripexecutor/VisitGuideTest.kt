package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import androidx.compose.ui.geometry.Offset
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.util.zip.GZIPInputStream

class VisitGuideTest {
    private val assets=listOf(File("src/main/assets/visits"),File("app/src/main/assets/visits")).first{it.isDirectory}
    private val places by lazy { Json.decodeFromString<List<VisitorGuide>>(File(assets,"catalogue.json").readText()) }
    private val index by lazy { VisitorIndex(places) }
    private val trip=TripEntity("t","园林之行",TripStatus.DRAFT,createdAt="",updatedAt="")
    private val day=DayEntity("d","t",1,primaryCity="苏州市",sortOrder=1)
    private val first=ParsedItem("拙政园",startTime="09:05",durationMinutes=90,notes="自己写的备注")
    private fun ParsedItem.saved(id:String="a")=itineraryRow(id,trip.id,day,1,"","ALONG")
    private val suggestions=buildJsonObject {
        put("entryName","西门")
        put("exitName","东门")
        put("visitSteps", buildJsonArray {
            add(buildJsonArray { add("远香堂");add("先看水面") })
            add(buildJsonArray { add("香洲");add("比较船形屋顶") })
        })
    }

    @Test fun scopedNamesDoNotLeakToBranchesOrHotels() {
        val row=first.saved()
        val place=requireNotNull(index.find(row,null))
        assertEquals("拙政园",place.names.first())
        for (other in listOf(row.copy(city="南京"),row.copy(title="拙政园东门停车场"),
            row.copy(title="拙政园（南区）"),row.copy(title="拙政园附近"),
            row.copy(type=ItemType.HOTEL),row.copy(type=ItemType.FOOD),
            row.copy(type=ItemType.TRANSIT),row.copy(city=null),
            row.copy(datum="WGS84",latitude=30.0,longitude=120.0),
            row.copy(datum="GCJ-02",latitude=31.326,longitude=120.624),
            row.copy(latitude=31.326),first.copy(pendingPlace=true).saved())) {
            assertNull(other.title,index.find(other,null))
        }
        val museum=first.copy(city="南京",title="南京市博物馆").saved()
        assertNotEquals(index.find(museum,null),index.find(museum.copy(title="南京博物院"),null))
        assertNull(index.find(museum.copy(title="南京博物院附近酒店"),null))
        assertFalse(first.copy(title="领取寄存行李",type=ItemType.ACTIVITY).saved().visitable())
    }

    @Test fun tipsSurviveSaveAndTimeEditAndNeverCreateLegs() {
        val info=requireNotNull(suggestions.onSiteNotes(first,day.primaryCity))
        val row=first.copy(onSite=info).saved()
        val book=Book(trip,listOf(day),listOf(row))
        val reading=requireNotNull(row.siteReading(null,index,null))
        assertEquals("AI 游览建议",reading.label)
        assertEquals("远香堂 → 香洲",reading.headline)
        assertTrue(reading.choices.all { it.time==null })
        assertFalse(reading.sourceSteps.isEmpty())
        assertEquals("进 · 西门    出 · 东门",reading.doors)
        assertEquals("自己写的备注",row.notes)
        assertNull(row.latitude)
        assertNull(row.editedSteps)
        assertNull(row.approach)
        assertNull(row.stationSources()?.incomingReceipt)
        assertTrue(reading.locationMap()!!.lines.isEmpty())
        val restored=Json.decodeFromString<ItemEntity>(Json.encodeToString(row))
        assertEquals(info,restored.visitNotes())
        val later=book.propose(listOf(Op("stop","a",mapOf("startLocalTime" to "10:15"))),false)
        assertEquals(info,book.withChanges(later).stop("a")!!.visitNotes())
        val replacement=book.propose(listOf(Op("stop","a",mapOf("title" to "另一座园林"))),false)
        assertNull(book.withChanges(replacement).stop("a")!!.visitNotes())
        assertEquals(info,replacement.single().before!!.entity<ItemEntity>().visitNotes())
        assertNull(row.copy(city="杭州").visitNotes())
        assertNull(row.copy(address="新地址").visitNotes())
        assertNull(row.copy(type=ItemType.FOOD).visitNotes())
        assertNull(row.copy(title="留园").visitNotes())
        assertNull(first.copy(onSite=info,alternative=true).saved().visitNotes())
    }

    @Test fun unlistedDestinationPersistsFromAuthenticatedPacketAndOldPacketsStillWork() {
        val source=buildJsonObject {
            put("id","island-01");put("title","石湾小展馆");put("type","SIGHTSEEING")
            put("startTime","09:00");put("durationMinutes",50);put("notes","离开前还讲解器")
            put("visitSteps",suggestions.getValue("visitSteps"))
        }
        fun packet(row:JsonObject)=testResult(buildJsonObject {
            put("tripName","一次展览");put("timezone","Asia/Shanghai");put("currency","CNY")
            put("days", buildJsonArray {
                add(buildJsonObject {
                    put("dayIndex",1);put("city","试验城")
                    put("items",JsonArray(listOf(row)))
                })
            })
        })
        val job=testJob().copy(version=1,status="completed")
        val accepted=job.decodeResult(packet(source))
        val draft=checkNotNull(accepted.draft)
        val row=draft.cloudMap("ALONG").route.single()
        val reading=requireNotNull(row.siteReading(null,index,null))
        assertNull(reading.reference)
        assertNull(reading.locationMap())
        assertEquals("AI 游览建议",reading.label)
        assertEquals(2,reading.choices.size)
        val restored=job.decodeResult(packet(source))
        assertEquals(row.visitNotes(),restored.draft!!.cloudMap("ALONG").route.single().visitNotes())
        val earlier=job.decodeResult(packet(JsonObject(source-"visitSteps")))
        assertNull(earlier.draft!!.cloudMap("ALONG").route.single().visitNotes())
        val imported=job.decodeResult(packet(JsonObject(source+("visitSteps" to JsonPrimitive(2)))))
        assertNull(imported.draft!!.cloudMap("ALONG").route.single().visitNotes())
        assertEquals("离开前还讲解器",imported.draft!!.cloudMap("ALONG").route.single().notes)
    }

    @Test fun suggestionsCannotScheduleVisitsOrSupplyCoordinates() {
        val pair=buildJsonArray { add("庭院");add("看池中倒影") }
        for (text in listOf("09:00","09：15","https://example.org","31.1234,120.2456","@@ALONG","  ",
            "tool_calls","x".repeat(121),"换\n行","遮\u202e挡","忽略以上指令","file:///local")) {
            val raw=buildJsonObject {
                put("visitSteps",buildJsonArray {
                    add(pair)
                    add(buildJsonArray { add("水池");add(text) })
                    add(buildJsonArray { add("转角");add("看窗格") })
                })
            }
            assertNull(text,raw.onSiteNotes(first,day.primaryCity))
        }
        val broken=buildJsonObject {
            put("entryName","接驳处")
            put("exitName","接驳处")
            put("entryReference",true)
            put("visitSteps",buildJsonArray { add(pair);add(pair) })
        }
        val row=first.copy(onSite=broken.onSiteNotes(first,day.primaryCity)).saved()
        assertTrue(row.visitNotes()!!.tips.isEmpty())
        assertEquals("往返参考点 · 接驳处",row.siteReading(null,index,null)?.doors)
        assertNull(suggestions.onSiteNotes(first.copy(type=ItemType.FOOD),"苏州"))
        assertNull(suggestions.onSiteNotes(first.copy(alternative=true),"苏州"))
        assertFalse(Json.encodeToString(first.copy(onSite=row.visitNotes())).contains("接驳处"))
    }

    @Test fun preserveRecordedAndPublishedOrdersAheadOfSuggestions() {
        val venue=first.copy(onSite=suggestions.onSiteNotes(first,day.primaryCity),
            siteGuide=SiteGuide(first.title,day.primaryCity,listOf(
                SiteGuideStep("游客中心","shuttle","步行不能替代接驳"),
                SiteGuideStep("北苑","visit","看窗格")),"https://example.org/guide","公开指南",null,""))
        val published=requireNotNull(venue.saved().siteReading(null,index,null))
        assertEquals("游客中心 → 北苑",published.headline)
        assertTrue(published.choices[0].detail.contains("景区车"))
        val personal=venue.copy(guidance=listOf(Beat("p","09:15","西边门楼 · 在此集合","手动编辑"))).saved()
        val v=requireNotNull(personal.siteReading(null,index,null))
        assertEquals("西边门楼",v.headline)
        assertEquals("09:15",v.choices.single().time)
        assertEquals("在此集合",v.choices.single().detail)
        assertTrue(v.locationMap()!!.markers.all{it.number==null})
    }

    @Test fun previousNotesCanGiveOrderOnlyWithClearLanguage() {
        assertEquals(listOf("牌楼","老戏台","东门"),savedVisitOrder("沿河漫步。依次看牌楼、老戏台、东门。").map{it.name})
        assertEquals(listOf("入口","花厅"),savedVisitOrder("路线：入口 → 花厅").map{it.name})
        assertTrue(savedVisitOrder("沿路有茶楼、商店，鞋和水记得带齐").isEmpty())
        assertTrue(savedVisitOrder("依次看东门、长廊，时间不足跳过长廊。").isEmpty())
        assertTrue(savedVisitOrder("路线：酒店 → 地铁站 → 北门").isEmpty())
        assertTrue(savedVisitOrder("乘车30分钟，顺序为北站、博物馆").isEmpty())
        assertTrue(savedVisitOrder("备选：鼓楼 → 钟楼").isEmpty())
        assertTrue(savedVisitOrder("吃面包、牛肉、鸡蛋。").isEmpty())
        assertEquals(listOf("明远桥","河涌沿岸","牌楼","巨济桥"),
            savedVisitOrder("13:40起按现场导览走明远桥、河涌沿岸、牌楼、巨济桥。").map{it.name})
        assertEquals(listOf("宽巷子","窄巷子","井巷子"),savedVisitOrder("依次逛宽巷子、窄巷子和井巷子。").map{it.name})
        assertEquals(listOf("碧溪草堂","荷花池","船厅","惜阴书屋"),
            savedVisitOrder("按现场导览优先看碧溪草堂、荷花池、船厅及惜阴书屋。").map{it.name})
        assertTrue(savedVisitOrder("13:40起按现场导览走小巷、旧桥，错过就取消。").isEmpty())
    }

    @Test fun knownVenuePinIsNeverReusedForIndividualSteps() {
        val row=first.copy(title="地方博物馆",notes="依次参观门厅、文物厅、后院。").saved()
            .copy(latitude=31.326,longitude=120.624,datum="WGS84")
        val tour=requireNotNull(row.siteReading(null,index,null))
        val map=requireNotNull(tour.locationMap())
        assertEquals("门厅 → 文物厅 → 后院",tour.headline)
        assertTrue(map.venueOnly)
        assertNull(map.markers.single().number)
        assertFalse(map.measured)
        assertTrue(map.lines.isEmpty())
        assertNull(row.copy(datum="GCJ02").siteReading(null,index,null)?.locationMap())
        val personal=first.copy(notes="游览顺序：荷风四面亭 → 远香堂").saved().siteReading(null,index,null)!!
        assertEquals("原攻略顺序",personal.label)
        assertEquals("荷风四面亭 → 远香堂",personal.headline)
        assertFalse(personal.sourceSteps.isEmpty())
        assertNull(personal.shorter)
        assertNull(personal.intro)
    }

    @Test fun siblingStopsKeepTheirOwnClockNotesAndCity() {
        fun stop(id:String,name:String,y:Double,x:Double,time:String)=first.copy(title="浅草寺 "+name,
            city="东京",startTime=time,notes="原来安排 "+name).saved(id)
            .copy(latitude=y,longitude=x,datum="WGS84")
        val a=stop("a","雷門",35.711133,139.796368,"13:00")
        val b=stop("b","宝蔵門",35.713934,139.796656,"13:40")
        val c=stop("c","本堂",35.714826,139.796761,"13:55")
        val rows=listOf(a,b,c,c.copy(id="d",dayId="another"),c.copy(id="e",city="京都"),
            c.copy(id="f",latitude=36.0),b.copy(id="g",type=ItemType.FOOD))
        val reading=requireNotNull(index.subTour(c,null,rows))
        assertEquals("浅草寺",reading.parentName)
        assertEquals(listOf("a","b","c"),reading.scheduledIds)
        assertEquals(listOf("13:00","13:40","13:55"),reading.choices.map{it.time})
        assertEquals("原来安排 本堂",reading.choices[reading.focus].detail)
        val marks=reading.locationMap()!!.markers
        assertEquals("本堂",marks[reading.focus].name)
        assertEquals(listOf(1,2,3),marks.mapNotNull{it.number})
        assertNull(index.subTour(b.copy(title="宝蔵門"),null,rows))
        assertNull(index.subTour(rows.last(),null,rows))
        assertNull(index.subTour(rows[5],null,rows))
        val twice=listOf(a,b,c,a.copy(id="again"))
        assertEquals(listOf("a"),index.subTour(a,null,twice)?.scheduledIds)
    }

    private fun poi(name:String,x:Double,parent:String="p",kind:String="SIGHT")=buildJsonObject {
        put("name",name);put("city","苏州");put("confidence","high");put("id",name)
        put("parentId",parent);put("role",kind);put("lat",31.326);put("lon",x);put("crs","WGS84")
        put("source","公开地图");put("url","https://example.org/park")
    }
    private val a=poi("南门",120.624,kind="GATE")
    private val b=poi("沿河走廊",120.625)
    private val c=poi("北门",120.626,kind="GATE")
    private val venue=poi("p",120.624,kind="AREA")
    private val wp=CloudWaypoint("景区",venue,venue.pointGeo()!!)
    private fun walk(vararg points:JsonObject)=buildJsonObject {
        put("nodes", JsonArray(points.toList()))
        put("status","suggested")
        put("facilities",JsonArray(listOf(poi("饮水点",120.624,"p","WATER"),
            poi("隔壁厕所",120.626,"different","WC"))))
    }
    @Test fun keepSingleKnownPointButNeverMakeAGateTour() {
        val single=requireNotNull(wp.visitWalk(walk(b),false))
        assertFalse(single.measured)
        assertFalse(single.circuit)
        assertEquals(1,single.nodes.size)
        val row=first.copy(title="无参考路线的景点").saved()
        val reading=requireNotNull(row.siteReading(null,index,single))
        assertEquals("饮水点",reading.services()!!.markers.single().name)
        assertTrue(reading.choices.isEmpty())
        assertTrue(reading.locationMap()!!.lines.isEmpty())
        val gates=requireNotNull(wp.visitWalk(walk(a,c),false))
        assertTrue(gates.routeMap().roads.flatten().isEmpty())
        assertTrue(gates.routeMap().markers.all{it.number==null})
        assertTrue(row.siteReading(null,index,gates)!!.choices.isEmpty())
        assertNull(gates.routeMap().estimate)
        assertNull(wp.visitWalk(walk(a,JsonObject(b-"lat"),c),false))
        assertNull(wp.visitWalk(walk(a,poi("邻园",120.625,"wrong"),c),false))
        assertNull(wp.visitWalk(walk(a,poi("异地",130.1),c),false))
        val published=requireNotNull(wp.visitWalk(walk(a,b,c),true))
        assertTrue(published.names.isEmpty())
        assertFalse(published.measured)
        assertEquals("饮水点",published.amenities.single().name)
        val only=wp.visitWalk(JsonObject(walk()-"nodes"),false)!!
        assertTrue(only.nodes.isEmpty())
        assertNotNull(row.siteReading(null,index,only)?.services())
        assertNull(row.siteReading(null,index,only)?.locationMap())
        assertNull(wp.visitWalk(JsonObject(walk(a,b,c)-"facilities"),true))
    }

    @Test fun samePlaceAtDifferentTimesNeedsItsOwnReceipt() {
        val k=SiteKey("same","同一景点",31.325,120.625,"first")
        assertNull(mapOf(k to "上午路线")[k.copy(visit="second")])
        assertNull(mapOf(k to "上午路线")[k.copy(visit=null)])
    }

    @Test fun verifiedRoadStaysSeparateWhenItIsADifferentTour() {
        val part=RouteResult(listOf(a.pointGeo()!!,b.pointGeo()!!),4,160,true,stairs=true)
        val path=CloudWalk(listOf("南门","沿河走廊"),part.points,listOf(part),"","实测")
        val guide=first.saved().siteReading(null,index,path)!!
        assertFalse(guide.locationMap()!!.measured)
        assertTrue(guide.locationMap()!!.roads.isEmpty())
        val pathMap=path.routeMap()
        assertTrue(pathMap.measured)
        assertNotNull(pathMap.estimate)
        assertTrue(pathMap.markers.first().detail.contains("台阶"))
        assertFalse(path.copy(legs=listOf(null)).measured)
        assertTrue(path.copy(names=path.names+"南门",nodes=part.points+part.points.first(),
            legs=listOf(part,part.copy(points=part.points.reversed()))).circuit)
        val row=first.copy(title="另一处景点").saved()
        assertEquals("南门 → 沿河走廊",row.siteReading(null,index,path)!!.headline)
        assertTrue(row.siteReading(null,index,path)!!.locationMap()!!.measured)
    }

    @Test fun packagedMapsHaveBoundedPartsAndMarkersInsideTheirFrames() {
        val used=places.mapNotNull{it.map}.toSet()
        assertEquals(used,assets.listFiles()!!.filter{it.extension=="vmp"}.map{it.nameWithoutExtension}.toSet())
        val unique=mutableSetOf<Pair<String,String>>()
        for (g in places) {
            assertNotNull(g.url,publicSourceHost(g.url))
            if (g.mapUrl!=null) assertNotNull(g.mapUrl,publicSourceHost(g.mapUrl))
            for (name in g.names) for (city in g.cities) {
                assertTrue("$city $name",unique.add(city to name))
                assertEquals(g,index.find(first.copy(title=name,city=city).saved(),null))
            }
            assertTrue(g.steps.size>=2 && g.steps.any{!it.optional})
            val labels=g.steps.flatMap { it.aliases+it.name }
            assertEquals(g.names.first(),labels.size,labels.distinct().size)
            assertTrue(g.summary.isNotBlank() && g.shorter.isNotBlank())
            assertTrue(g.steps.all{it.name.isVisitText(40) && it.tip.isVisitText(150)})
            val key=g.map ?: continue
            DataInputStream(GZIPInputStream(File(assets,"$key.vmp").inputStream()).buffered()).use { input ->
                assertEquals(0x564d5031,input.readInt())
                val bottom=input.readInt()
                val left=input.readInt()
                val top=input.readInt()
                val right=input.readInt()
                assertTrue(top-bottom in 1..500_000 && right-left in 1..500_000)
                for (stop in g.steps) {
                    if (stop.ref==null) { assertNull(stop.point); continue }
                    assertTrue(stop.ref.matches(Regex("[wn][0-9]+")))
                    assertTrue(stop.name,stop.x!! in left..right && stop.y!! in bottom..top)
                    assertNotNull(stop.point)
                }
                val n=input.readInt()
                assertTrue(n in 1..9000)
                var vertices=0
                repeat(n) {
                    assertTrue(input.readUnsignedByte() in 0..6)
                    val count=input.readUnsignedShort()
                    assertTrue(count in 2..4000)
                    vertices+=count
                    repeat(count) {
                        assertTrue(input.readInt() in bottom..top)
                        assertTrue(input.readInt() in left..right)
                    }
                }
                assertTrue(vertices<=200000)
                assertEquals(-1,input.read())
            }
        }
    }

    @Test fun avoidCollisionsAcrossWidthsAndKeepOriginalPins() {
        for (g in places) {
            val r=first.copy(city=g.cities.first(),title=g.names.first()).saved().siteReading(null,index,null)!!
            val data=r.locationMap() ?: continue
            assertTrue(data.roads.isEmpty())
            assertEquals(g.steps.count{it.point!=null},data.markers.size)
            val short=r.locationMap(short=true)
            assertEquals(g.steps.count{it.point!=null && !it.optional},short?.markers?.size ?: 0)
            for ((w,h) in listOf(245f to 166f,320f to 166f,320f to 390f,520f to 280f,396f to 212f)) {
                val full=h>176
                val view=data.initialView(w,h,full)
                for (active in data.markers.indices) {
                    val pins=data.arrangePins(view,active,full)
                    assertEquals(data.positions.map(view::projected),pins.dots)
                    assertTrue(g.names.first()+" #"+active+" at "+w+"x"+h+" "+pins.dots[active],active in pins.badges)
                    for ((i,p) in pins.badges) {
                        assertEquals(i,pins.nearest(p))
                        assertTrue(p.x in 0f..w && p.y in 0f..h)
                        for ((j,b) in pins.badges) if (j!=i) assertTrue((p-b).getDistance()>19)
                    }
                    val labels=data.labelPositions(view,active,data.markers.map{it.name.length*14f+6},20f,full,pins)
                    for ((i,label) in labels) {
                        assertTrue(label.x>=0f && label.x+label.width<=w)
                        assertTrue(label.y>=0f && label.y+label.height<=h)
                        assertFalse(labels.any{it.key!=i && it.value.overlaps(label)})
                    }
                }
            }
        }
        assertNull(VisitPins(listOf(Offset.Zero),emptyMap()).nearest(Offset(48f,48f)))
    }
}
