package com.example.tripexecutor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.serialization.json.*

/** The two POI pins identify the adjacent rows. The actual street geometry
 * has separate endpoints and must never be extended to an area centroid. */
internal data class CloudWaypoint(val title:String,val source:JsonObject,val point:GeoPoint,val visit:JsonObject?=null) {
    val approximate get()=source.anchorRole()!=null || source.cloudString("role") in atlasAreaRoles
}

internal const val GATE_ACCESS_NOTE="门点标注只指该入口，电梯运行和站内换乘情况需另行核对。"
internal data class RoadReference(val id:String,val name:String,val point:GeoPoint,val precision:String,val guide:String?,
    val mobility:String?=null,val catalogueOffset:Int?=null)
internal data class PickupEstimate(val origin:RoadReference,val meters:Int,val minutes:Int)

internal data class CloudApproach(
    val prior:CloudWaypoint,val next:CloudWaypoint,
    val key:RoadKey,val line:RouteResult,val references:List<RoadReference>,val advice:String?,
    val assumption:String?,val pickups:List<PickupEstimate>,val avoidsSteps:Boolean=false, val proof:LegProof?=null
) {
    val frontage get()=references.filter{it.precision=="street_frontage"}.map{it.name}
    val approximate get()=references.isNotEmpty() || proof==null && (prior.approximate || next.approximate)
    val stepsNote get()=STEPS_HIGHLIGHT.takeIf{avoidsSteps &&
        assumption?.let{"避开" in it && "台阶" in it && ("未经" in it || "确认" in it || "核实" in it)}!=true}
    val limit get()=when{
        pickups.isNotEmpty()->"按候车点估算，请核对上车区"
        references.any{it.precision=="street_node"}->"只算到街道步行点，未核实门店或出入口。街内步行和停留另计。"
        references.any{it.precision=="station_gate"}->"步行按车站入口估算，站内换乘另计"
        references.any{it.precision=="road_connection"}->"道路参考，停车和上下客另核"
        frontage.isNotEmpty()->when{
            frontage.any{"绿道" in it}->"仅核算绿道，过街另计"
            next.visit?.cloudString("type") in setOf("FOOD","HOTEL","SHOPPING")->"仅到临街侧，进店另计"
            else->"仅到临街侧，入园另计"
        }
        approximate->"只核算到附近道路，入口请另行确认"
        else->null
    }
    val minutesLabel get()=if(pickups.size>1 && pickups.minOf{it.minutes}!=pickups.maxOf{it.minutes})
        pickups.minOf{it.minutes}.toString()+"–"+pickups.maxOf{it.minutes} else line.durationMinutes.toString()
    val summary get()=key.mode.legName(proof)+"约"+minutesLabel+"\u00a0分"
    fun matches(book:Book,row:ItemEntity):Boolean{
        val before=book.on(row.dayId).lastOrNull{it.sortOrder<row.sortOrder} ?: return false
        return matchesPair(before,row)
    }
}

private val stationNode=Regex("n[1-9][0-9]{0,18}")
private val stationGuide=Regex("https://www[.]openstreetmap[.]org/(?:relation|way)/[1-9][0-9]{0,18}")
private const val STATION_OSM_NODE="https://www.openstreetmap.org/node/"

/** A separately verified gate may be on a different OSM node from the
 * station. A title, map centre or unreviewed candidate is insufficient.
 * Keep its street geometry independent of any link through the station. */
private fun JsonObject.stationGate(parent:CloudWaypoint,mode:String):RoadReference?{
    val owner=parent.source
    if(mode!="walk" || owner.cloudString("role")!="STATION" ||
        owner.cloudString("kind") !in setOf("metro","station","station_building","subway","railway_station","tram_stop") ||
        cloudString("role")!="GATE" || cloudString("kind")!="gate" || get("pedestrianOnly")!=JsonPrimitive(true))return null
    val id=cloudString("id")?.takeIf(stationNode::matches) ?: return null
    if(!belongsToLine(owner) || owner.containsKey("arrivalGate") && owner.cloudString("arrivalGate")!=id)return null
    val name=cloudString("name")?.cloudMessage(100)?.ifBlank{null} ?: return null
    val parentId=owner.cloudString("id")?.takeIf{it!=id && stationNode.matches(it)} ?: return null
    val parentUrl=owner.cloudString("url")?.takeIf{it==STATION_OSM_NODE+parentId.drop(1)} ?: return null
    val guide=cloudString("anchorSourceUrl")?.takeIf(stationGuide::matches) ?: return null
    if(cloudString("url")!=STATION_OSM_NODE+id.drop(1))return null
    if(cloudString("parentId")!=parentId || cloudString("parentUrl")!=parentUrl ||
        cloudString("city").isNullOrBlank() || cloudString("city")!=owner.cloudString("city") ||
        !owner.cloudString("district").isNullOrBlank() && cloudString("district")!=owner.cloudString("district") ||
        cloudString("source").isNullOrBlank())return null
    val gate=pointGeo()?.takeIf{it.distanceTo(parent.point)<=1_000} ?: return null
    return RoadReference(id,name,gate,"station_gate",guide,wheelchairLabel())
}

private fun JsonObject.roadReference(parent:CloudWaypoint,mode:String,departure:Boolean):RoadReference? {
    val owner=parent.source
    val id=cloudString("id")?.takeIf{it.isNotBlank() && it!=owner.cloudString("id")} ?: return null
    val name=cloudString("name")?.cloudMessage(100)?.takeIf{it.isNotBlank()} ?: return null
    val precision=cloudString("precision") ?: return null
    if(cloudString("parentId").isNullOrBlank() || cloudString("parentId")!=owner.cloudString("id") ||
        cloudString("anchorFor").isNullOrBlank() || cloudString("anchorFor")!=owner.cloudString("name") ||
        cloudString("city").isNullOrBlank() || cloudString("city")!=owner.cloudString("city") ||
        !owner.cloudString("district").isNullOrBlank() && cloudString("district")!=owner.cloudString("district"))return null
    val role=cloudString("role")
    val guide=cloudString("guideUrl")?.takeIf{publicSourceHost(it)!=null}
    val supported=when(precision){
        "street_frontage"->mode=="walk" && role=="STREET_POINT" && cloudBool("pedestrianOnly")==true &&
            cloudString("anchorSourceUrl")?.let(::publicSourceHost)!=null
        "pickup_reference"->mode=="drive" && departure && role=="PICKUP" && owner.cloudString("role")=="STATION" &&
            cloudString("kind")=="pickup" && guide!=null && cloudString("url")?.let(::publicSourceHost)!=null
        "road_connection"->mode=="drive" && role=="STREET_POINT" && cloudString("kind")=="street_point" &&
            cloudBool("pedestrianOnly")!=true && cloudString("parentUrl")?.let(::publicSourceHost)!=null &&
            cloudString("url")?.let(::publicSourceHost)!=null
        else->false
    }
    if(!supported)return null
    val pin=pointGeo()?.takeIf{it.distanceTo(parent.point)<3_000} ?: return null
    val offset=if(precision=="street_frontage" && containsKey("catalogueOffsetM")){
        val value=cloudLong("catalogueOffsetM") ?: return null
        if(value !in 0..3000L || kotlin.math.abs(pin.distanceTo(parent.point)-value)>2.0)return null
        value.toInt()
    }else null
    val source=guide ?: if(offset!=null)cloudString("anchorSourceUrl") else null
    return RoadReference(id,name,pin,precision,source,catalogueOffset=offset)
}

/** A secondary airport estimate is text only. It can widen the estimate
 * only when all candidates agree with the receipt's declared bounds. */
private fun JsonObject.pickupEstimates(
    prior:CloudWaypoint,origin:RoadReference,line:RouteResult
):List<PickupEstimate>{
    val primary=listOf(PickupEstimate(origin,line.distanceMeters,line.durationMinutes))
    val alternatives=cloudList("alternatives")
    if(alternatives.size !in 1..7)return primary
    val rows=primary+alternatives.map{raw->
        val option=raw as? JsonObject ?: return primary
        val pin=(option["fromPoint"] as? JsonObject)?.roadReference(prior,"drive",true)
            ?.takeIf{it.precision=="pickup_reference" && it.guide==origin.guide} ?: return primary
        val meters=option.cloudLong("distanceM")?.takeIf{it in 1..8_000_000}?.toInt() ?: return primary
        val minutes=option.cloudLong("durationMinutes")?.takeIf{it in 1..14_400}?.toInt() ?: return primary
        if(option.cloudLong("startOffsetM")?.let{it in 0..100}!=true)return primary
        PickupEstimate(pin,meters,minutes)
    }
    if(rows.distinctBy{it.origin.id}.size!=rows.size || rows.distinctBy{it.origin.point}.size!=rows.size)return primary
    fun agrees(field:String,values:List<Int>)=cloudList(field).map{(it as? JsonPrimitive)?.intOrNull}==
        listOf(values.minOrNull(),values.maxOrNull())
    return if(agrees("distanceRangeM",rows.map{it.meters}) && agrees("durationRangeMinutes",rows.map{it.minutes}))
        rows else primary
}

private fun JsonObject.travelNote(field:String)=cloudString(field)?.trim()?.takeIf{value->
    value.length in 2..160 && value.cloudMessage()==value && value.none{it.isISOControl()} &&
        !value.contains("://") && !forbiddenCredential.containsMatchIn(value) && !value.personalTravelData() &&
        Regex("[\u4e00-\u9fff]").containsMatchIn(value)
}

internal fun JsonObject.approach(prior:CloudWaypoint,next:CloudWaypoint):CloudApproach? {
    if(prior.source.pointGeo()!=prior.point || next.source.pointGeo()!=next.point)return null
    if(!containsKey("legId") && (containsKey("roadGeometry") ||
            cloudString("provider")?.let{it!="atlas"}==true || cloudString("mode")=="taxi"))return null
    if(containsKey("legId") && (cloudString("provider")!="atlas" || !containsKey("fromPoint") && !containsKey("toPoint")))
        return verifiedLeg(prior,next)
    val references=mutableListOf<RoadReference>()
    val rawMode=cloudString("mode") ?: return null
    val mode=if(rawMode=="taxi" && cloudString("basedOn")=="drive")"drive" else rawMode
    fun endpoint(field:String,station:CloudWaypoint):GeoPoint?{
        // A building or street marker locates the host, not the shop.
        // Require an independent walking endpoint on its verified site.
        val anchor=station.source.anchorRole()!=null
        val fieldValue=get(field)
        if(fieldValue==null || fieldValue is JsonNull){
            if(anchor)return null
            // Atlas may refine just one end of a walk. The other end is
            // still the verified arrival gate, not the attraction's pin.
            return if(containsKey("legId"))boundary(station,field=="fromPoint")?.second else station.point
        }
        val extra=fieldValue as? JsonObject ?: return null
        if(extra.cloudString("precision").isNullOrBlank()){
            if(!anchor && extra.pointGeo()==station.point && extra.cloudString("id")==station.source.cloudString("id"))
                return station.point
            val gate=if(containsKey("legId") && cloudString("provider")=="atlas" && mode=="walk" &&
                !anchor && station.source.cloudString("role")=="STREET" && extra.cloudString("role")=="STREET_POINT"){
                val id=extra.cloudString("id")?.takeIf(stationNode::matches) ?: return null
                val name=extra.cloudString("name")?.cloudMessage(100)?.takeIf{it.isNotBlank()} ?: return null
                val coord=extra.pointGeo()?.takeIf{it.distanceTo(station.point)<3000} ?: return null
                val owner=station.source.cloudString("id")?.takeIf{it.isNotBlank() && it!=id} ?: return null
                if(extra.cloudString("kind")!="street_point" || extra.cloudString("parentId")!=owner ||
                    extra.cloudString("url")!=STATION_OSM_NODE+id.drop(1) ||
                    extra.cloudString("city").isNullOrBlank() || extra.cloudString("city")!=station.source.cloudString("city") ||
                    extra.cloudString("district")!=station.source.cloudString("district") ||
                    extra.cloudString("source").isNullOrBlank())return null
                RoadReference(id,name,coord,"street_node",extra.cloudString("url"))
            }else extra.stationGate(station,mode) ?: return null
            references.add(gate)
            return gate.point
        }
        val reference=extra.roadReference(station,mode,field=="fromPoint") ?: return null
        if(anchor && (reference.precision!="street_frontage" || station.source.containsKey("arrivalGate")))return null
        references.add(reference)
        return reference.point
    }
    val from=endpoint("fromPoint",prior) ?: return null
    val to=endpoint("toPoint",next) ?: return null
    val geometry=if(mode!=rawMode)JsonObject(this+("mode" to JsonPrimitive(mode))) else this
    val (key,line)=geometry.routed(from,to) ?: return null
    if(references.isNotEmpty() && (line.startOffset>100 || line.endOffset>100))return null
    val pickups=references.firstOrNull{it.precision=="pickup_reference"}
        ?.let{pickupEstimates(prior,it,line)}.orEmpty()
    val avoided=mode=="walk" && get("avoidSteps")==JsonPrimitive(true) && !line.stairs
    if(containsKey("legId")){
        return verifiedLeg(prior,next,from,to)?.copy(references=references,assumption=travelNote("assumption"),
            pickups=pickups,avoidsSteps=avoided)
    }
    return CloudApproach(prior,next,key,line,references,travelNote("advice"),travelNote("assumption"),pickups,avoided)
}

private fun roadLength(meters:Int)=if(meters<1_000)meters.toString()+" 米" else
    String.format(java.util.Locale.ROOT,"%.1f 公里",meters/1000.0)

@Composable internal fun ApproachDetail(leg:CloudApproach,adopted:Boolean){
    val line=leg.line
    val fresh=System.currentTimeMillis()-line.checkedAt in 0L until 86_400_000L
    val context=LocalContext.current
    Column(Modifier.fillMaxWidth().testTag("cloud:road")){
        Gap(4)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){Head("从"+leg.prior.title+"出发",15)}
            Space(8)
            Head(leg.summary,15,Blue)
        }
        if(leg.proof!=null){
            Caption(legDistanceText(line.distanceMeters)+" · "+leg.proof.originLabel+" → "+leg.proof.destinationLabel)
            LegInstructions(leg)
            return@Column
        }
        if(adopted || !fresh)Caption("成稿时的路网估算，出发前请重新核对。")
        if(leg.pickups.isEmpty()){
            val caveat=if(leg.key.mode=="步行")"只计步行，不含停留。" else "不含进出站与等候。"
            Caption("约 "+roadLength(line.distanceMeters)+" · "+caveat+if(line.stairs)"途经台阶。" else "")
        }else{
            Gap(7)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(Tint).padding(11.dp)){
                leg.pickups.forEachIndexed{i,estimate->
                    if(i>0){Gap(7);Line();Gap(7)}
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Caption(estimate.origin.name,Ink)
                            Caption(roadLength(estimate.meters)+if(i==0)" · 见下图" else " · 备选")
                        }
                        Space(9)
                        Head(estimate.minutes.toString()+" 分",16,if(i==0)Blue else Ink)
                    }
                }
            }
            Gap(7)
        }
        if(leg.assumption==null || leg.references.any{it.precision=="station_gate"})
            leg.limit?.let{Caption(it,Blue)}
        leg.assumption?.let{Caption(it,Blue)}
        leg.stepsNote?.let{Caption(it,Blue)}
        // Advice can include clock times. Never display a historical schedule
        // as a live instruction after adoption or when reading an old draft.
        if(!adopted)leg.advice?.takeUnless{it==leg.assumption}?.let{Caption((if(fresh)"规划建议 · " else "原稿建议 · ")+it)}
        if(leg.approximate){
            val names=leg.references.filter{it.precision!="pickup_reference"}.map{ref->
                listOfNotNull(ref.name,ref.mobility,ref.catalogueOffset?.let{"距地点标记直线约 "+it+" 米"}).joinToString(" · ")
            }
            if(names.isNotEmpty())Caption(names.joinToString(" → "))
            if(leg.references.any{it.precision=="station_gate" && it.mobility!=null})Caption(GATE_ACCESS_NOTE)
            if(leg.frontage.isNotEmpty() && leg.assumption==null)Caption("沿人行道通行，过街和进出请以现场标识为准。")
            Gap(6)
            val walk=remember(leg){CloudWalk(listOf(leg.prior.title,leg.next.title),
                listOf(line.points.first(),line.points.last()),listOf(line),"","")}
            CloudPathSketch(walk,0)
            Caption("蓝点出发，深色点抵达。仅画已连通的道路。")
            leg.references.mapNotNull{it.guide}.distinct().forEach{url->
                Menu("查看接驳说明",publicSourceHost(url).orEmpty()){context.openSource(url)}
            }
        }
        Caption(cloudTime(line.checkedAt)+" 核对 · © OpenStreetMap contributors")
    }
}
