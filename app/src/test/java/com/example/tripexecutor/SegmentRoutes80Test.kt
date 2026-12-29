package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.io.File
import java.time.OffsetDateTime
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SegmentRoutes80Test {
    @get:Rule val folder=TemporaryFolder()
    private val now=System.currentTimeMillis()/1000L
    private val stamp="b".repeat(64)
    private val zone="Asia/Shanghai"
    private val leg="leg_"+"a".repeat(22)
    private val departure="2027-05-01T10:00+08:00"
    private val job=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"我的私人文件",now*1000L,
        search=true,routes=true,approved=true,remote="pln_"+"e".repeat(32),status="completed",version=3,
        updated=now,hasResult=true,resultVersion=3,resultStatus="completed",resultStamp=stamp.take(16),
        brief=CloudBrief("旅行",listOf("北京"),2,2,0,0,"",1,stamp))
    private fun point(id:String,name:String,lat:Double)=buildJsonObject{
        put("id",id);put("name",name);put("lat",lat);put("lon",116.39);put("crs","WGS84")
        put("confidence","high");put("role","ENTRANCE");put("city","北京");put("source","地图")
    }
    private val a=point("n1","第一站北门",39.90)
    private val z=point("n2","第二站南门",39.91)
    private fun waypoint(id:String,pin:JsonObject,time:String)=CloudWaypoint(id,pin,requireNotNull(pin.pointGeo()),
        buildJsonObject{put("id",id);put("startTime",time);put("durationMinutes",30);put("point",pin)})
    private val prior=waypoint("first",a,"09:30")
    private val next=waypoint("second",z,"11:00")
    private fun road(mode:String="walk",whenAt:String=departure)=buildJsonObject{
        put("status","routed");put("provider","amap");put("sourceCrs","GCJ02");put("crs","WGS84")
        put("distanceM",1120);put("durationSeconds",600);put("durationMinutes",10);put("mode",mode)
        put("checkedAt",now);put("validUntil",now+900);put("timezoneId",zone)
        put("legId",leg);put("previousId","first");put("nextId","second")
        put("fromPointId","n1");put("toPointId","n2");put("origin",a);put("destination",z)
        put("evidence",if(mode=="taxi")"driving_estimate" else "network_estimate")
        if(mode=="taxi")put("basedOn","drive")
        put("departureAt",whenAt);put("arrivalAt",OffsetDateTime.parse(whenAt).plusMinutes(10).toString())
        put("geometry",Json.parseToJsonElement("[[39.9,116.39],[39.91,116.39]]"))
    }
    private val original=road()
    private val link=requireNotNull(original.segmentLink(prior,next,original.approach(prior,next)))
    private fun row(p:CloudWaypoint,i:Int)=ItemEntity(p.title,"trip","day",PoolState.SCHEDULED,ItemType.SIGHTSEEING,
        title=p.title,city="北京",latitude=p.point.latitude,longitude=p.point.longitude,datum="WGS84",
        address="个人地址",sortOrder=i,createdAt="",updatedAt="",startLocalTime=p.visit?.cloudString("startTime"),
        durationMinutes=30,travelEvidence=StationSources(emptyList(),cloudVisit=p.visit?.visitStamp(),
            incomingReceipt=if(i==2)link.stamp else null).stored())
    private val first=row(prior,1)
    private val second=row(next,2)
    private val book=Book(TripEntity("trip","假期",TripStatus.DRAFT,defaultTimezoneId=zone,createdAt="",updatedAt=""),
        listOf(DayEntity("day","trip",1,date="2027-05-01",sortOrder=1)),listOf(first,second))
    private val view get()=requireNotNull(link.display(first,second,book,emptyList()))
    private fun packet(route:JsonObject)=buildJsonObject{
        put("id",job.remote);put("version",3);put("digest",stamp);put("route",route);put("routeDigest",route.planDigest())
    }
    private fun JsonObject.patch(field:String,value:JsonElement)=JsonObject(this+(field to value))

    @Test fun oldAreaKeepsItsPinWhileAnExplicitLookupMeasuresTheRealGate(){
        val core=point("w88","第二站",39.911).patch("role",JsonPrimitive("AREA"))
        val place=waypoint("second",core,"11:00")
        val previous=JsonObject(road()-"toPointId"-"fromPointId"-"geometry")
            .patch("destination",core).patch("status",JsonPrimitive("schematic"))
        val area=requireNotNull(previous.segmentLink(prior,place,null))
        val request=job.segmentRequest(view.copy(link=area),"步行",false)
        assertTrue(area.repairableAccess)
        assertTrue(Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject.cloudBool("resolveAccess")==true)
        val measured=road().patch("resolvedAccess",buildJsonObject { put("destination","w88") })
        val answer=packet(measured)
        val leg=requireNotNull(area.decode(job,answer,"步行",view.window))
        assertEquals(z.pointGeo(),leg.key.to)
        assertEquals(core.pointGeo(),leg.next.point)
        assertEquals("第二站南门",leg.proof?.destination)
        assertEquals(area.stamp,leg.proof?.anchor)
        assertEquals(leg,decodeSegments(job,listOf(area),listOf(answer))[area.stamp]?.single())
        assertFalse(requireNotNull(place.visit).containsKey("entryPoint"))
        assertNull(area.decode(job,packet(road())))
        assertNull(link.decode(job,answer))
        for(bad in listOf(z.patch("name",JsonPrimitive("第二站大学东门")),
            z.patch("role",JsonPrimitive("EXIT")),z.patch("city",JsonPrimitive("南京")),
            z.patch("parentId",JsonPrimitive("some-other-park"))))
            assertNull(area.decode(job,packet(measured.patch("destination",bad))))
    }

    @Test fun nativeStreetWalkingNodeIsSeparateFromTheWayAndCannotBecomeACarStop(){
        fun JsonObject.attr(k:String,v:String)=patch(k,JsonPrimitive(v))
        val osm="© OpenStreetMap contributors · ODbL 1.0"
        val core=point("w334","演练大街",39.912).attr("role","STREET").attr("kind","street")
            .attr("precision","street").attr("district","演练区").attr("source",osm)
            .attr("url","https://www.openstreetmap.org/way/334")
        val node=z.attr("name","演练大街 · 步行路段").attr("role","STREET_POINT").attr("kind","street_point")
            .attr("precision","street_node").attr("district","演练区").attr("source",osm).attr("parentId","w334")
            .attr("url","https://www.openstreetmap.org/node/2").patch("pedestrianOnly",JsonPrimitive(true))
        val copy=JsonObject(node-"pedestrianOnly")
        fun visit(gate:JsonObject=node,site:JsonObject=core,reference:Boolean=true):CloudWaypoint{
            val place=waypoint("second",site,"11:00")
            val row=requireNotNull(place.visit).patch("entryPoint",gate).patch("entryReference",JsonPrimitive(reference))
                .attr("entryName","演练大街 · 步行路段")
            return place.copy(visit=row)
        }
        fun raw(visible:JsonObject=copy,mode:String="walk")=road(mode).patch("destination",visible)
        val place=visit()
        val route=requireNotNull(raw().approach(prior,place))
        assertEquals("演练大街 · 步行路段",route.proof?.destinationLabel)
        assertFalse(requireNotNull(route.proof).destinationMeeting)
        assertEquals("street_node",route.references.single().precision)
        assertTrue("另计" in requireNotNull(route.limit))
        assertEquals(z.pointGeo(),route.key.to)
        assertNotEquals(core.pointGeo(),route.key.to)
        val segment=requireNotNull(raw().segmentLink(prior,place,route))
        assertTrue(segment.streetEnd && !segment.streetStart)
        val bound=view.copy(link=segment)
        assertTrue(segment.allows("步行"))
        assertNotNull(job.segmentRequest(bound,"步行",true))
        for(mode in listOf("公交","驾车","打车","骑行")){
            assertFalse(segment.allows(mode))
            assertTrue(runCatching{job.segmentRequest(bound,mode,false)}.isFailure)
        }
        for(mode in listOf("drive","taxi","bike","transit"))
            assertNull(raw(mode=mode).approach(prior,place))
        for((key,value) in listOf("parentId" to "w4","name" to "演练大街东门","role" to "GATE",
                "precision" to "forecourt","kind" to "street","district" to "异区","city" to "上海",
                "url" to "https://www.openstreetmap.org/node/3","source" to "其他地图","provider" to "amap")){
            val bad=node.attr(key,value)
            assertNull(key,raw(bad).approach(prior,visit(bad)))
            assertNull(key,raw(copy.attr(key,value)).approach(prior,place))
        }
        assertNull(raw().approach(prior,visit(reference=false)))
        assertNull(raw().approach(prior,visit(node.patch("pedestrianOnly",JsonPrimitive(false)))))
        assertNull(raw().approach(prior,visit(node.patch("interior",JsonPrimitive(true)))))
        assertNull(raw().approach(prior,visit(site=core.attr("url","https://www.openstreetmap.org/way/8"))))
        assertNull(raw().approach(prior,visit(site=core.patch("lat",JsonPrimitive(39.910001)))))
        assertNull(raw().approach(prior,visit(site=core.patch("lat",JsonPrimitive(40.0)))))
        assertNull(raw().patch("toPoint",node).approach(prior,place))
        val leave=waypoint("first",core.patch("lat",JsonPrimitive(39.902)),"09:30")
        val departing=node.attr("id","n1").patch("lat",JsonPrimitive(39.90))
            .attr("url","https://www.openstreetmap.org/node/1")
        val row=requireNotNull(leave.visit).patch("exitPoint",departing).patch("exitReference",JsonPrimitive(true))
            .attr("exitName","演练大街 · 步行路段")
        val outbound=road().patch("origin",JsonObject(departing-"pedestrianOnly"))
        val linked=leave.copy(visit=row)
        val outboundRoute=requireNotNull(outbound.approach(linked,next))
        assertEquals("演练大街 · 步行路段",outboundRoute.proof?.originLabel)
        assertTrue(requireNotNull(outbound.segmentLink(linked,next,outboundRoute)).streetStart)
    }

    @Test fun aNamedForecourtRequiresTheExactAdjacentSiteAndRemainsAMeetingPoint() {
        fun JsonObject.attr(k:String,v:String)=patch(k,JsonPrimitive(v))
        val site=point("site","宽窄巷子",39.912).attr("role","AREA")
            .attr("city","北京市").attr("district","演练区").attr("provider","amap")
        val plaza=z.attr("role","VISITOR").attr("name","宽窄巷子东广场").attr("kind","visitor")
            .attr("precision","forecourt").attr("district","演练区").attr("provider","amap").attr("parentId","site")
        fun route(gate:JsonObject=plaza,core:JsonObject=site,reference:Boolean=true,
                  title:String?=gate.cloudString("name"),echo:JsonObject=gate):CloudApproach? {
            val dest=waypoint("second",core,"11:00")
            val stop=requireNotNull(dest.visit).patch("entryPoint",gate).patch("entryReference",JsonPrimitive(reference))
                .patch("entryName",JsonPrimitive(title))
            return road().patch("destination",echo).approach(prior,dest.copy(visit=stop))
        }
        val hit=requireNotNull(route()?.proof)
        assertEquals("宽窄巷子东广场",hit.destination)
        assertEquals("宽窄巷子东广场（集合点）",hit.destinationLabel)
        assertTrue("集合点" in hit.short && "出入口" in requireNotNull(hit.meetingNote))
        assertFalse(hit.originMeeting)
        val departing=plaza.attr("id","n1").patch("lat",JsonPrimitive(39.90))
        val leave=waypoint("first",site.patch("lat",JsonPrimitive(39.902)),"09:30")
        val source=requireNotNull(leave.visit).patch("exitPoint",departing)
            .attr("exitName","宽窄巷子东广场").patch("exitReference",JsonPrimitive(true))
        val outgoing=road().patch("origin",departing).approach(leave.copy(visit=source),next)
        assertEquals("宽窄巷子东广场（集合点）",outgoing?.proof?.originLabel)
        for (n in listOf("宽窄巷子广场","宽窄巷子·东门广场","宽窄巷子 - 入口广场","宽窄巷子站前广场"))
            assertNotNull(n,route(plaza.attr("name",n)))
        assertNotNull(route(JsonObject(plaza-"district")))
        assertNull(route(reference=false))
        assertNull(route(title="另一广场"))
        assertNull(route(echo=plaza.attr("provider","other")))
        assertNull(route(core=site.patch("lat",JsonPrimitive(39.92))))
        assertNull(route(core=site.attr("role","BRANCH")))
        assertNull(route(plaza.attr("city","廣州"),site.attr("city","广州市")))
        for ((k,v) in listOf("name" to "宽窄东门广场","name" to "宽窄巷子购物广场",
                "name" to "宽窄巷子广场门","role" to "GATE","kind" to "parking","city" to "其他市",
                "district" to "邻区","parentId" to "another","precision" to "road_connection"))
            assertNull(k+" "+v,route(plaza.attr(k,v)))
        val oldCentre=plaza.attr("name","宽窄巷子游客服务中心").attr("precision","visitor_centre")
        assertTrue(route(oldCentre)?.proof?.destinationMeeting==true)
        val gate=z.attr("role","SUBJECT").attr("name","寬窄巷子南門")
        assertEquals("寬窄巷子南門",route(gate,reference=false)?.proof?.destinationLabel)
    }

    @Test fun missingLineOrStopsDoNotInventRidesAndUnrelatedNightWaitIsRejected(){
        val start=OffsetDateTime.parse(departure)
        val queried=start.minusHours(7).toEpochSecond()
        val raw=JsonObject(road("transit") + buildJsonObject{
            put("provider","baidu_map");put("sourceCrs","BD09");put("timeBasis","query_time")
            put("evidence","transit_reference");put("checkedAt",queried);put("validUntil",queried+900)
            put("geometry",JsonArray(emptyList()))
        })
        val plain=requireNotNull(raw.approach(prior,next))
        assertEquals("公共交通",plain.key.mode.legName(plain.proof))
        assertEquals("换乘待核",plain.proof?.transferText)
        val parts=buildJsonArray{add(buildJsonObject{
            put("mode","metro");put("durationSeconds",600);put("distanceM",1120)
        })}
        val basic=raw.patch("segments",parts)
        val leg=requireNotNull(basic.approach(prior,next))
        assertEquals("地铁",leg.key.mode.legName(leg.proof))
        assertNull(leg.proof?.rides?.single()?.on)
        assertNull(basic.patch("transfers",JsonPrimitive(2)).approach(prior,next))
        val midnight=JsonObject(basic + buildJsonObject{
            put("durationSeconds",25800);put("durationMinutes",430);put("arrivalAt",start.plusMinutes(430).toString())
        })
        assertNull(midnight.approach(prior,next))
        val scheduled=JsonObject(midnight+buildJsonObject{
            put("provider","amap");put("sourceCrs","GCJ02");put("timeBasis","departure_filter")
            put("requestedDeparture",departure)
        })
        assertEquals(430,scheduled.approach(prior,next)?.line?.durationMinutes)
    }

    @Test fun fareIsBoundToTheWholeSupportedTransitReplyAndDoesNotBecomeATaxiPrice(){
        val price=buildJsonObject{put("currency","CNY");put("minor",300)}
        val raw=JsonObject(road("transit") + buildJsonObject{
            put("provider","baidu_map");put("sourceCrs","BD09");put("timeBasis","query_time")
            put("evidence","transit_reference");put("transitFare",price);put("transfers",0)
            put("walkingDistanceM",120);put("geometry",JsonArray(emptyList()))
            put("segments",buildJsonArray{
                add(buildJsonObject{put("mode","walk");put("distanceM",120);put("durationSeconds",100)})
                add(buildJsonObject{
                    put("mode","metro");put("line","地铁示例线");put("stops",2)
                    put("boarding","公园站");put("alighting","南门站");put("direction","南门")
                    put("durationSeconds",500);put("distanceM",1000)
                })
            })
        })
        val leg=requireNotNull(raw.approach(prior,next))
        val checked=requireNotNull(leg.proof)
        assertEquals(300,checked.transitFare)
        assertEquals("3 元",checked.fareText)
        assertEquals("直达",checked.transferText)
        assertFalse(checked.expired((now+899)*1000L))
        assertTrue(checked.expired((now+900)*1000L))
        val quote=TaxiReference(1150,180,listOf("约 19 元"),"百度地图",now*1000,(now+600)*1000)
        val cab=SegmentChoices(mapOf("公交" to leg.copy(proof=checked.copy(taxi=quote))),now*1000).measured("打车")
        assertNotNull(cab)
        assertNull(cab?.proof?.transitFare)
        assertNull(cab?.proof?.fareText)
        assertEquals("约 19 元",cab?.proof?.taxi?.note)
        val dated=raw.patch("provider",JsonPrimitive("amap")).patch("sourceCrs",JsonPrimitive("GCJ02"))
            .patch("timeBasis",JsonPrimitive("departure_filter")).patch("requestedDeparture",JsonPrimitive(departure))
        assertEquals(300,dated.approach(prior,next)?.proof?.transitFare)
        for(bad in listOf(JsonPrimitive(0),JsonPrimitive(-1),JsonPrimitive("300"),JsonPrimitive(5000001),
            JsonPrimitive(2.2),JsonPrimitive(true),JsonNull)){
            val hit=raw.patch("transitFare",price.patch("minor",bad)).approach(prior,next)
            assertNotNull(hit)
            assertNull(hit?.proof?.fareText)
        }
        assertNull(raw.patch("transitFare",price.patch("currency",JsonPrimitive("JPY"))).transitPrice())
        assertNull(raw.patch("mode",JsonPrimitive("taxi")).transitPrice())
        assertNull(raw.patch("provider",JsonPrimitive("tencent_map")).transitPrice())
        assertNull(raw.patch("provider",JsonPrimitive("amap")).transitPrice())
        assertNull(dated.patch("timeBasis",JsonPrimitive("query_time")).transitPrice())
        assertNull(raw.patch("status",JsonPrimitive("schematic")).transitPrice())
    }

    @Test fun aConfirmedStationNoteIsAPickupButNeverARestaurant(){
        val mealPoint=z.patch("role",JsonPrimitive("STATION"))
            .patch("name",JsonPrimitive("演练站")).patch("precision",JsonPrimitive("station_meeting"))
            .patch("kind",JsonPrimitive("railway_station"))
        val meal=waypoint("second",mealPoint,"11:00")
        val stop=meal.copy(visit=requireNotNull(meal.visit).patch("type",JsonPrimitive("FOOD"))
            .patch("title",JsonPrimitive("演练站")))
        val raw=road().patch("destination",mealPoint)
        val route=raw.approach(prior,stop)
        assertEquals("演练站（集合点）",route?.proof?.destinationLabel)
        assertTrue("餐厅" in requireNotNull(route?.proof?.meetingNote))
        for((key,value) in listOf("title" to "演练站餐厅","address" to "站内A区1号店","entryName" to "游客中心",
                "exitName" to "站前广场","type" to "SIGHTSEEING")){
            val changed=stop.copy(visit=requireNotNull(stop.visit).patch(key,JsonPrimitive(value)))
            assertNull(key,raw.approach(prior,changed))
        }
        assertNull(raw.patch("destination",JsonObject(mealPoint-"precision")).approach(prior,stop))
        val earlier=first.copy(id="first",title="更早的地点",sortOrder=0)
        val marker=first.copy(id="marker",title="站内会合",type=ItemType.NOTE)
        val trip=book.copy(items=listOf(earlier,marker,second))
        assertEquals(marker,trip.rideOrigin(second){it.id=="marker"})
        assertEquals(earlier,trip.rideOrigin(second){false})
        assertNull(trip.rideOrigin(second.copy(status=ItemStatus.SKIPPED)){true})
    }

    @Test fun modeRequestHasNoLocationsNamesTextOrOtherToolInputs() {
        assertEquals(OffsetDateTime.parse(departure),view.window.at)
        assertEquals("步行",view.current?.key?.mode)
        val request=job.segmentRequest(view,"打车",true)
        assertEquals("/plans/"+job.remote+"/segment",request.path)
        assertEquals("POST",request.method)
        assertNotNull(request.idem)
        assertNull(request.session)
        val wire=Json.parseToJsonElement(requireNotNull(request.body).decodeToString()).jsonObject
        assertEquals(setOf("version","digest","mode","legId","refresh","departureAt"),wire.keys)
        assertEquals(departure,wire.cloudString("departureAt"))
        assertEquals(leg,wire.cloudString("legId"))
        assertEquals("taxi",wire.cloudString("mode"))
        assertEquals(true,wire.cloudBool("refresh"))
        assertThrows(IllegalArgumentException::class.java){CloudRequest("GET",request.path)}
        assertThrows(IllegalArgumentException::class.java){CloudRequest("POST",request.path,request.body)}
        assertThrows(IllegalArgumentException::class.java){CloudRequest("POST",request.path,ByteArray(1025),request.idem)}
        assertThrows(NoSuchElementException::class.java){job.segmentRequest(view,"自选地址",false)}
    }

    @Test fun requiresCurrentAuthorizedFinalRevision() {
        val then=now*1000
        assertTrue(job.permitsSegment(then))
        assertFalse(job.permitsSegment(then+CLOUD_TTL_MILLIS))
        listOf(job.copy(legacy=true),job.copy(localOnly=true),job.copy(remote=null),job.copy(search=false),
            job.copy(routes=false),job.copy(userCopy=true),job.copy(status="cancelled"),job.copy(requiresAction=true),
            job.copy(version=4),job.copy(decision="已撤销"),job.copy(command=CloudAction("delete","x","{}"))).forEach{
            assertFalse(it.permitsSegment(then))
        }
    }

    @Test fun responsesMustMatchBothVisitsModeTimeGatesAndRevision() {
        val raw=road("drive")
        val result=packet(raw)
        val hit=requireNotNull(link.decode(job,result,"驾车",view.window))
        assertEquals(link.stamp,hit.proof?.anchor)
        assertNotEquals(link.stamp,hit.proof?.stamp)
        assertNull(link.decode(job,result,"打车",view.window))
        assertNull(link.decode(job,result,"驾车",SegmentWindow(null)))
        assertNull(link.decode(job,result.patch("id",JsonPrimitive("another"))))
        assertNull(link.decode(job,result.patch("version",JsonPrimitive(2))))
        assertNull(link.decode(job,result.patch("digest",JsonPrimitive("other"))))
        assertNull(link.decode(job,result.patch("routeDigest",JsonPrimitive("other"))))
        listOf("legId","previousId","nextId","toPointId","fromPointId","timezoneId","sourceCrs").forEach{
            assertNull(it,link.decode(job,packet(raw.patch(it,JsonPrimitive("other")))))
        }
        assertNull(link.decode(job,packet(raw.patch("origin",z))))
        assertNull(link.decode(job,packet(raw.patch("destination",a))))
        assertNull(link.decode(job,packet(raw.patch("geometry",JsonArray(emptyList())))))
        val fallback=JsonObject(raw+("status" to JsonPrimitive("schematic"))-listOf("fromPointId","toPointId"))
        val schematic=requireNotNull(fallback.segmentLink(prior,next,null))
        assertNull(schematic.original)
        assertNull(fallback.patch("origin",z).segmentLink(prior,next,null))
        assertNull(fallback.patch("code",JsonPrimitive("interchange")).segmentLink(prior,next,null))
    }

    @Test fun refreshedTaxiBelongsOnlyToRevisedDepartureAndSurvivesReload(){
        val target=second.copy(sourceType="ALONG｜抵达打车",approach=10)
        val original=book.copy(items=listOf(first,target))
        val edits=original.propose(listOf(Op("stop",first.id,mapOf("durationMinutes" to "45"))),false)
        val draft=Review(original,edits,false)
        val revised=original.withChanges(edits)
        val affected=original.connectionChanges(revised).routeQueue().single()
        assertEquals(ConnectionCause.DEPARTURE,affected.cause)
        val taxi=packet(road("taxi","2027-05-01T10:15+08:00"))
        fun check(raw:JsonObject):ReviewedRoad{
            val approach=requireNotNull(link.decode(job,raw))
            return ReviewedRoad(affected,"打车",approach.line,LegRevision(0,0),null,null,
                accessVersion=0,cloud=approach,packet=raw)
        }
        val accepted=draft.withRoads(listOf(check(taxi)))
        val saved=original.withChanges(accepted.changes)
        assertEquals(10,saved.stop(target.id)?.approach)
        assertEquals(taxi,accepted.routePackets[target.id])
        assertTrue(saved.stop(target.id)!!.sourceType!!.contains("不含等车"))
        assertTrue(original.connectionChanges(saved).routeQueue().isEmpty())
        val clock=checkNotNull(saved.stop(target.id)?.row()?.entity<ItemEntity>()?.connectionClock())
        assertEquals(1120,clock.metres)
        assertTrue(clock.fresh(System.currentTimeMillis()))
        assertEquals(saved.departureSeconds(saved.stop(first.id)!!),clock.departure)
        assertTrue(runCatching{draft.withRoads(listOf(check(packet(road("taxi")))))}.isFailure)
        assertNull(revised.stop(target.id)?.approach)
        assertEquals(target,original.stop(target.id))
    }

    @Test fun comparisonsDoNotChangeTheSavedModeAndExpireOnTimeOrEndpointEdits() {
        val car=requireNotNull(link.decode(job,packet(road("drive"))))
        val changed=second.copy(sourceType="ALONG｜抵达驾车",approach=10)
        assertEquals("步行",link.display(first,second,book,listOf(car))?.current?.key?.mode)
        assertEquals("驾车",link.display(first,changed,book,listOf(car))?.current?.key?.mode)
        assertNull(link.display(first,changed.copy(approach=24),book,listOf(car))?.current)
        val later=first.copy(durationMinutes=45)
        assertNull(link.display(later,changed,book,listOf(car))?.current)
        assertNotNull(link.display(later,second,book,listOf(car))?.current)
        val fresh=requireNotNull(link.decode(job,packet(road("drive","2027-05-01T10:15+08:00"))))
        assertEquals("驾车",link.display(later,changed,book,listOf(fresh))?.current?.key?.mode)
        assertNull(link.display(first.copy(arrivalTimezoneId="Asia/Tokyo"),second,book,listOf(car)))
        assertNull(link.display(first.copy(latitude=39.99),second,book,listOf(car)))
        assertNull(link.display(first,second.copy(status=ItemStatus.SKIPPED),book,listOf(car)))
        assertNull(link.display(first,second.copy(travelEvidence=null),book,listOf(car)))
        val edited=second.copy(travelEvidence=second.stationSources()!!.copy(edited=true).stored())
        assertNull(link.display(first,edited,book,listOf(car)))
        val inserted=second.copy(id="other",sortOrder=1)
        assertNull(link.display(first,second,book.copy(items=listOf(first,inserted,second)),listOf(car)))
    }

    @Test fun taxiPriceIsIndependentOfCarDurationAndNeverFallsBackToTolls() {
        val prices=buildJsonObject{
            put("currency","CNY");put("fares",buildJsonArray{add(buildJsonObject{put("minor",1850)})})
        }
        val packet=road("taxi")
        val older=packet.patch("taxiEstimate",prices)
        val hit=requireNotNull(older.approach(prior,next))
        assertEquals("约 18.5 元",hit.proof?.taxi?.note)
        assertEquals("高德地图",hit.proof?.taxi?.source)
        assertTrue(hit.proof?.carTime==true)
        val underlying=SegmentChoices(mapOf("打车" to hit),now*1000)
        assertFalse(underlying.needsLookup("驾车"))
        assertEquals(hit.line,underlying.results(emptyMap())["驾车"])
        assertFalse(underlying.measured("驾车")!!.proof!!.carTime)
        val blind=prices.patch("provider",JsonPrimitive("baidu_map"))
        val missing=packet.patch("taxiEstimate",blind)
        assertNull(missing.approach(prior,next)?.proof?.taxi)
        val cross=blind.patch("checkedAt",JsonPrimitive(now-120)).patch("validUntil",JsonPrimitive(now+480))
        val separate=packet.patch("taxiEstimate",cross)
        val quote=requireNotNull(separate.approach(prior,next)?.proof?.taxi)
        assertEquals("百度地图",quote.source)
        assertEquals((now-120)*1000,quote.checkedAt)
        assertFalse(quote.fresh((now+480)*1000))
        val encoded=this@SegmentRoutes80Test.packet(road("drive").patch("tolls",JsonPrimitive(3000)))
        val drive=requireNotNull(link.decode(job,encoded,"驾车",view.window))
        val shared=SegmentChoices(mapOf("驾车" to drive),now*1000)
        assertNull(shared.price)
        assertTrue(shared.carTime)
        assertTrue(shared.needsLookup("打车"))
        assertEquals(drive.line,shared.results(emptyMap())["打车"])
        val dedicated=quote.copy(metres=1750,seconds=440)
        val transit=drive.copy(proof=drive.proof!!.copy(taxi=dedicated),key=drive.key.copy(mode="公交"))
        val choices=SegmentChoices(mapOf("公交" to transit,"打车" to hit),now*1000)
        assertFalse(choices.carTime)
        assertFalse(choices.needsLookup("打车"))
        assertEquals(8,choices.results(emptyMap())["打车"]?.durationMinutes)
        assertEquals("约 18.5 元",choices.price?.note)
        val chosen=second.copy(sourceType="ALONG｜抵达打车",approach=8)
        val adopted=requireNotNull(link.display(first,chosen,book,listOf(transit))?.current)
        assertEquals("打车",adopted.key.mode)
        assertTrue(adopted.line.points.isEmpty())
        assertTrue(adopted.proof!!.parts.isEmpty())
        assertFalse(adopted.proof!!.carTime)
        val fromDrive=SegmentChoices(mapOf("驾车" to drive.copy(proof=drive.proof!!.copy(taxi=quote))),now*1000)
        assertTrue(fromDrive.measured("打车")?.proof?.carTime==true)
        assertEquals(quote,fromDrive.price)
        assertNull(older.patch("taxiEstimate",prices.patch("distanceM",JsonPrimitive(1)))
            .approach(prior,next)?.proof?.taxi)
        assertTrue(SegmentChoices(mapOf("公交" to transit),now*1000+481_000).needsLookup("打车"))
    }

    @Test fun newProviderShapeNeedsItsOwnVerifiedReceiptAndKeepsTheWireDigest() {
        for((mode,name) in listOf("walk" to "步行","bike" to "骑行","drive" to "驾车","taxi" to "打车")){
            val old=road(mode)
            val raw=JsonObject(old-"geometry"+("roadGeometry" to old.getValue("geometry")))
            val stamp=raw.planDigest()
            val answer=requireNotNull(link.decode(job,packet(raw),name,view.window))
            assertEquals(stamp,raw.planDigest())
            assertEquals(stamp,answer.proof?.stamp)
            assertEquals(requireNotNull(old.approach(prior,next)).line,answer.line)
            assertEquals(name,answer.key.mode)
            // 7.0 can only consume geometry and otherwise retains a text hint.
            assertFalse(raw.containsKey("geometry"))
            assertNull(raw.routed(prior.point,next.point))
            assertNull(JsonObject(raw-"legId").approach(prior,next))
            assertNull(JsonObject(old-"legId").approach(prior,next))
            assertNull(raw.patch("geometry",JsonArray(emptyList())).approach(prior,next))
            assertNull(raw.patch("roadGeometry",JsonArray(emptyList())).approach(prior,next))
            assertNull(raw.patch("previousId",JsonPrimitive("different")).approach(prior,next))
            assertNull(raw.patch("provider",JsonPrimitive("atlas")).patch("sourceCrs",JsonPrimitive("WGS84"))
                .approach(prior,next))
            val tamper=packet(raw).patch("routeDigest",JsonPrimitive(old.planDigest()))
            assertNull(link.decode(job,tamper,name,view.window))
        }
        val atlas=JsonObject(road().filterKeys{it !in setOf("provider","legId","sourceCrs","evidence",
            "fromPointId","toPointId","previousId","nextId","origin","destination","validUntil")})
        val legacy=requireNotNull(atlas.approach(prior,next))
        assertNull(legacy.proof)
        assertEquals("云端 OSM",legacy.line.source)
        assertEquals(2,legacy.line.points.size)
    }

    @Test fun retainedDrivingComparisonSurvivesDedicatedTaxiRefreshAndReopen() {
        val estimate=packet(road("taxi"))
        val actual=JsonObject(road("taxi").filterKeys{it !in setOf("geometry","basedOn")} + buildJsonObject{
            put("provider","baidu_map");put("sourceCrs","BD09");put("evidence","taxi_estimate")
            put("distanceM",1450);put("durationMinutes",3);put("durationSeconds",180)
            put("arrivalAt",OffsetDateTime.parse(departure).plusMinutes(3).toString())
            put("taxiEstimate",buildJsonObject{
                put("currency","CNY");put("distanceM",1450);put("durationSeconds",180)
                put("fares",buildJsonArray{add(buildJsonObject{put("minor",1920)})})
            })
        })
        val dedicated=packet(actual)
        for((one,two) in listOf(estimate to dedicated,dedicated to estimate)){
            val kept=segmentPackets(listOf(one,one,two),two)
            assertEquals(listOf(two,one),kept)
            val reopened=decodeSegments(job,listOf(link),kept).getValue(link.stamp)
            assertEquals(2,reopened.size)
            val restored=requireNotNull(link.display(first,second,book,reopened))
            val choices=SegmentChoices(restored.known,now*1000)
            val car=requireNotNull(choices.measured("驾车"))
            assertEquals(2,car.line.points.size)
            assertEquals(10,car.line.durationMinutes)
            assertFalse(choices.needsLookup("驾车"))
            assertFalse(choices.needsLookup("打车"))
            assertFalse(choices.carTime)
            assertEquals(3,choices.measured("打车")?.line?.durationMinutes)
            assertEquals("约 19.2 元",choices.price?.note)
            val later=first.copy(startLocalTime="09:45")
            val moved=requireNotNull(link.display(later,second,book,reopened))
            assertTrue(moved.known.keys.none{it=="驾车" || it=="打车"})
        }
    }

    @Test fun currentDrivingTimingOutlivesStaleTaxiAndFreshTaxiStillWins() {
        val instant=now*1000
        val drive=requireNotNull(road("drive").approach(prior,next))
        val fallback=requireNotNull(road("taxi").approach(prior,next))
        val dedicated=TaxiReference(1450,180,listOf("约 18 元"),"百度地图",instant,instant+900_000)
        val cab=fallback.copy(line=fallback.line.copy(points=emptyList(),durationMinutes=3,distanceMeters=1450),
            proof=requireNotNull(fallback.proof).copy(carTime=false,taxi=dedicated,seconds=180))
        fun stale(leg:CloudApproach)=leg.copy(
            line=leg.line.copy(checkedAt=instant-901_000L),
            proof=requireNotNull(leg.proof).copy(validUntil=instant-1000L,
                taxi=leg.proof?.taxi?.copy(checkedAt=instant-901_000L,validUntil=instant-1000L)))
        fun choose(taxi:CloudApproach,car:CloudApproach)=SegmentChoices(mapOf("打车" to taxi,"驾车" to car),instant)
        val live=choose(cab,drive)
        assertFalse(live.carTime)
        assertEquals(3,live.measured("打车")?.line?.durationMinutes)
        assertEquals("约 18 元",live.price?.note)
        val current=choose(stale(cab),drive)
        assertTrue(current.carTime)
        assertEquals(10,current.measured("打车")?.line?.durationMinutes)
        assertNull(current.price)
        assertFalse(current.expired("打车"))
        assertTrue(current.needsLookup("打车"))
        val reverse=choose(fallback,stale(drive))
        assertFalse(reverse.expired("驾车"))
        assertFalse(reverse.needsLookup("驾车"))
        assertEquals(fallback.line,reverse.measured("驾车")?.line)
        val history=choose(stale(cab),stale(drive))
        assertTrue(history.expired("打车"))
        assertTrue(history.expired("驾车"))
        assertEquals(3,history.measured("打车")?.line?.durationMinutes)
        assertNull(history.price)
    }

    @Test fun verifiedNotesCanAnchorMapWithoutGrantingAnAdjacentShortcut() {
        val a=first.copy(type=ItemType.NOTE)
        val b=second.copy(type=ItemType.FREE_TIME)
        val receipt=requireNotNull(view.current)
        val items=listOf(a,b)
        val measurements=mapOf(b.id to receipt)
        val pins=boundNotePins(items,measurements)
        assertEquals(mapOf(0 to prior.point,1 to next.point),pins)
        val lines=itineraryLines(items,listOf(pins[0],pins[1]),listOf(null,null),pins.keys,measurements)
        assertEquals(receipt,lines.single().receipt)
        assertEquals(receipt.key,lines.single().road)
        assertTrue(boundNotePins(items,emptyMap()).isEmpty())
        assertTrue(boundNotePins(items,mapOf(b.id to receipt.copy(proof=null))).isEmpty())
        assertTrue(boundNotePins(listOf(first,second),measurements).isEmpty())
        assertTrue(boundNotePins(items.reversed(),measurements).isEmpty())
        assertTrue(boundNotePins(listOf(a.copy(title="另一站"),b),measurements).isEmpty())
        assertTrue(boundNotePins(listOf(a,b.copy(latitude=null)),measurements).isEmpty())
    }

    @Test fun encryptedCacheIsBoundedIsolatedAndSurvivesRestartWithoutNetwork()=runBlocking {
        val key=SecretKeySpec(ByteArray(32){it.toByte()},"AES")
        fun disk()=CloudVault.at(folder.root,key)
        val initial=disk()
        val result=buildJsonObject{put("digest",stamp)}
        initial.stageResult(job,result)
        val fresh=packet(road("drive"))
        val seen=mutableListOf<String>()
        val client=CloudSync(initial,CloudTransport{request,_->seen.add(request.path);fresh})
        assertTrue(runCatching{client.compareSegment(job,view,"驾车",false)}.isFailure)
        assertTrue(seen.isEmpty())
        val identity=initial.ensureIdentity()
        assertTrue(runCatching{client.compareSegment(job,view,"驾车",false)}.isFailure)
        assertTrue(seen.isEmpty())
        initial.persistIdentity(CloudIdentity(identity.client,"usr_"+"2".repeat(32),"4".repeat(64)))
        val packet=client.compareSegment(job,view,"驾车",false)
        assertEquals(listOf("/plans/"+job.remote+"/segment"),seen)
        assertTrue(initial.segments(job).isEmpty())
        initial.keepSegment(job,packet)
        initial.keepSegment(job,packet)
        val recovered=disk()
        val cached=recovered.segments(job)
        assertEquals(listOf(packet),cached)
        assertEquals(result,recovered.readResult(job))
        assertTrue(recovered.segments(job.copy(key=UUID.randomUUID().toString())).isEmpty())
        assertEquals(1,decodeSegments(job,listOf(link),cached)[link.stamp]?.size)
        assertTrue(decodeSegments(job.copy(remote="other"),listOf(link),cached).isEmpty())
        val encrypted=File(folder.root,job.resultKey+"-segments")
        assertFalse(encrypted.readBytes().decodeToString().contains("第一站北门"))
        val records=(1..65).map{this@SegmentRoutes80Test.packet(road().patch("legId",JsonPrimitive(it.toString())))}
        assertEquals(48,segmentPackets(records,packet).size)
        recovered.options(CloudOptions(revoking=true))
        assertTrue(runCatching{recovered.keepSegment(job,packet)}.isFailure)
        recovered.options(CloudOptions(revoked=true))
        recovered.completeRevocation()
        assertFalse(encrypted.exists())
        assertTrue(runCatching{recovered.keepSegment(job,packet)}.isFailure)
    }

    @Test fun oldApprovedTripsOnlyCheckMissingOrImminentCriticalLegs(){
        val applied=job.copy(adopted=book.trip.id,adoptedVersion=job.version)
        val absent=link.copy(original=null)
        fun check(j:CloudJob,b:Book,l:SegmentLink,whenMs:Long=now*1000L)=
            b.storedChecks(j,mapOf(l.stamp to l),emptyMap(),whenMs)
        val task=check(applied,book,absent).single()
        assertEquals("步行",task.mode)
        assertEquals(64,task.key.length)
        assertTrue(check(applied,book,link).isEmpty())
        for(other in listOf(applied.copy(routeEdition=90),applied.copy(approved=false),applied.copy(sensitive=true),
            applied.copy(routes=false),applied.copy(userCopy=true),applied.copy(adopted=null),
            applied.copy(decision="已撤销"),applied.copy(editedVersion=3),applied.copy(intent="revise"))){
            assertTrue(check(other,book,absent).isEmpty())
        }
        for(changed in listOf(second.copy(status=ItemStatus.COMPLETED),second.copy(sourceType="手动｜抵达驾车"),
            second.copy(title="同城另一家"),second.copy(latitude=39.89),second.copy(travelEvidence=null))){
            assertTrue(check(applied,book.copy(items=listOf(first,changed)),absent).isEmpty())
        }
        val recorded=book.copy(items=listOf(first.copy(notes="个人游记"),second))
        assertEquals(task.key,check(applied,recorded,absent).single().key)
        val scheduled=OffsetDateTime.parse(departure).toInstant().toEpochMilli()
        val freshJob=applied.copy(updated=scheduled/1000L-3600,created=scheduled-3_600_000L)
        val critical=book.copy(items=listOf(first,second.copy(purchased=true)))
        assertTrue(check(freshJob,book,link,scheduled-60_000).isEmpty())
        assertTrue(check(freshJob,critical,link,scheduled-10_801_000).isEmpty())
        assertEquals(0,check(freshJob,critical,link,scheduled-60_000).single().priority)
        assertTrue(check(freshJob,critical,link,scheduled+1000).isEmpty())
    }

    @Test fun missingRouteClaimSurvivesProcessDeathAndCannotRaceOrResurrect(){
        val applied=job.copy(adopted=book.trip.id,adoptedVersion=job.version)
        val key=SecretKeySpec(ByteArray(32){it.toByte()},"AES")
        val disk=CloudVault.at(folder.root,key)
        disk.persistIdentity(CloudIdentity(disk.ensureIdentity().client,"usr_"+"2".repeat(32),"4".repeat(64)))
        disk.stageResult(applied,buildJsonObject{put("digest",stamp)})
        val check=book.storedChecks(applied,mapOf(link.stamp to link.copy(original=null)),emptyMap(),now*1000L).single()
        val handles=(1..6).map{CloudVault.at(folder.root,key)}
        val pool=java.util.concurrent.Executors.newFixedThreadPool(6)
        try{
            val results=handles.map{other->pool.submit<Boolean>{other.claimStoredCheck(applied,check.key)}}
            assertEquals(1,results.count{it.get()})
        }finally{pool.shutdownNow()}
        assertFalse(CloudVault.at(folder.root,key).claimStoredCheck(applied,check.key))
        val marker=File(folder.root,applied.resultKey+"-checks")
        assertFalse(marker.readBytes().decodeToString().contains(check.key))
        disk.options(CloudOptions(revoked=true))
        disk.completeRevocation()
        assertFalse(marker.exists())
        assertTrue(runCatching{handles.first().claimStoredCheck(applied,check.key)}.isFailure)
    }

    private val reviewAt=OffsetDateTime.parse(departure).minusHours(1).toEpochSecond()
    private val adopted=job.copy(adopted=book.trip.id,adoptedVersion=job.version,
        created=reviewAt*1000,updated=reviewAt)
    private val roadFact=DepartureFact("route","2027-05-01",zone,"步行约 10 分钟",1,
        row="second",checkedAt=reviewAt,validUntil=reviewAt+900)
    private val review=DepartureGrant(requireNotNull(adopted.remote),adopted.key,adopted.version,stamp,
        book.trip.id,book.departureStamp(),"7".repeat(32),(reviewAt+3600)*1000,state="active",
        facts=listOf(roadFact),stops=mapOf("first" to first.id,"second" to second.id))

    /** Exercise the real leg decoder with an independent clock and an already
     * received packet. No network transport or Android runtime is involved. */
    private suspend fun retained(
        grant:DepartureGrant=review,at:String=departure,
        latest:suspend ()->Book?={book},allowed:()->Boolean={true},onWrite:(JsonObject)->Unit={}
    ):List<JsonObject>{
        val leg=road(whenAt=at).patch("checkedAt",JsonPrimitive(reviewAt))
            .patch("validUntil",JsonPrimitive(reviewAt+900))
        val answer=packet(leg)
        val reply=buildJsonObject{
            put("state",grant.state);put("version",grant.version);put("digest",grant.digest);put("grant",grant.grant)
            put("facts",buildJsonArray{add(buildJsonObject{
                put("kind","route");put("row","second");put("day","2027-05-01");put("zone",zone)
                put("checkedAt",reviewAt);put("validUntil",reviewAt+900);put("receipt",answer)
            })})
        }
        val written=mutableListOf<JsonObject>()
        grant.retainCurrentRoads(adopted,reply,{listOf(link)},latest,allowed,
            {onWrite(it);written.add(it)},{reviewAt*1000})
        assertTrue(written.all{it==answer})
        return written
    }

    @Test fun savedPreflightRequiresTheSameDirectionDayDepartureAndPermission()=runBlocking{
        assertEquals(1,retained().size)
        assertEquals(1,retained(review.copy(state="done")).size)
        assertTrue(retained(at="2027-05-01T10:01+08:00").isEmpty())
        assertTrue(retained(review.copy(stops=review.stops+("first" to second.id))).isEmpty())
        assertTrue(retained(review.copy(facts=listOf(roadFact.copy(day="2027-05-02")))).isEmpty())
        assertTrue(retained(review.copy(expires=reviewAt*1000)).isEmpty())
        assertTrue(retained(review.copy(state="paused")).isEmpty())
        assertTrue(retained(review.command("pause")).isEmpty())
        assertTrue(retained(review.command("stop")).isEmpty())
        var permission=true
        assertTrue(retained(latest={permission=false;book},allowed={permission}).isEmpty())
    }

    @Test fun preflightDropsLateRepliesAfterDeleteArchiveOrReschedule()=runBlocking{
        val day=book.days.single()
        for(latest in listOf(null,book.copy(trip=book.trip.copy(archived=true)),
            book.copy(days=listOf(day.copy(date="2027-05-02"))),
            book.copy(items=listOf(first.copy(durationMinutes=65),second)),
            book.copy(items=listOf(first,second.copy(status=ItemStatus.COMPLETED))),
            book.copy(items=listOf(first,second.copy(status=ItemStatus.SKIPPED))),
            book.copy(items=listOf(first,second.copy(latitude=39.89))))){
            assertTrue(retained(latest={latest}).isEmpty())
        }
        val journal=book.copy(items=listOf(first.copy(notes="私人日记"),second))
        assertEquals(1,retained(latest={journal}).size)
    }

    @Test fun pauseOrStopWinsWhileTheEarlierGetOwnsTheMonitorLock()=runBlocking{
        val pending=PendingReviewStops()
        for(command in listOf("pause","stop")){
            val reading=CompletableDeferred<Unit>()
            val resume=CompletableDeferred<Unit>()
            val worker=launch{
                val writes=retained(latest={reading.complete(Unit);resume.await();book},
                    allowed={!pending.waiting(review.grant)})
                assertTrue(writes.isEmpty())
            }
            kotlinx.coroutines.withTimeout(5000){reading.await()}
            pending.submitting(review.command(command)){
                assertTrue(pending.waiting(review.grant))
                assertFalse(pending.waiting("other-grant"))
                resume.complete(Unit)
                worker.join()
            }
            assertFalse(pending.waiting(review.grant))
        }
    }

    @Test fun storedRouteClaimCannotAttachAfterAChangeOfWindow(){
        val missing=link.copy(original=null)
        fun queue(b:Book)=b.storedChecks(adopted,mapOf(link.stamp to missing),emptyMap(),reviewAt*1000)
        val task=queue(book).single()
        val later=book.copy(days=listOf(book.days.single().copy(date="2027-05-02")))
        assertTrue(task.bound(book))
        assertFalse(task.bound(null))
        assertFalse(task.bound(later))
        assertFalse(task.bound(book.copy(items=listOf(first,second.copy(sourceType="手动｜抵达驾车")))))
        assertNotEquals(task.key,queue(later).single().key)
    }

    @Test fun onlyTheCurrentPreflightRoadSurvivesARealVaultReopen()=runBlocking{
        val key=SecretKeySpec(ByteArray(32){it.toByte()},"AES")
        fun reopen()=CloudVault.at(folder.root,key)
        val vault=reopen()
        val stored=adopted.copy(created=job.created,updated=job.updated)
        val original=buildJsonObject{put("digest",stamp)}
        vault.persistIdentity(CloudIdentity(vault.ensureIdentity().client,"usr_"+"2".repeat(32),"4".repeat(64)))
        vault.stageResult(stored,original)
        val keep:(JsonObject)->Unit={vault.keepNewerSegment(stored,it)}
        retained(latest={null},onWrite=keep)
        retained(review.command("pause"),onWrite=keep)
        retained(at="2027-05-01T10:01+08:00",onWrite=keep)
        assertTrue(reopen().segments(stored).isEmpty())
        val accepted=retained(onWrite=keep)
        retained(onWrite=keep)
        val disk=reopen()
        val receipts=disk.segments(stored)
        assertEquals(1,receipts.size)
        assertEquals(accepted,receipts)
        assertEquals(original,disk.readResult(stored))
        assertEquals(1,decodeSegments(stored,listOf(link),receipts)[link.stamp]?.size)
    }

    @Test fun acceptedSyntheticReceiptsProvideMatchingVisitAndMode() {
        val root=System.getenv("ALONG_SYNTHETIC_RECEIPTS")?.let(::File) ?: return
        val errors=mutableListOf<String>()
        for(file in root.listFiles().orEmpty().filter{it.extension=="json"}){
            val raw=cloudCodec.parseToJsonElement(file.readText()).jsonObject
            val sample=job.copy(remote=null,version=raw.cloudLong("version")!!.toInt(),
                localOnly=true,brief=null,resultVersion=null,resultStamp="",resultStatus="")
            val result=sample.decodeResult(raw)
            val preview=result.draft?.cloudMap("ALONG") ?: continue
            val bundle=result.bundle(sample)
            val links=bundle.segments
            for(station in bundle.stations.values){
                val route=station.route ?: continue
                val proof=route.proof ?: continue
                val end=preview.route.singleOrNull{it.stationSources()?.incomingReceipt==proof.stamp}
                val start=end?.let{preview.departureFor(it)}
                val match=if(start!=null)links[proof.stamp]?.display(start,end,preview,emptyList()) else null
                if(match?.current?.proof?.stamp!=proof.stamp)errors.add(file.name+" "+proof.id+" "+route.key.mode)
            }
        }
        assertTrue(errors.joinToString(),errors.isEmpty())
    }
}
