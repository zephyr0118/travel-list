package com.example.tripexecutor.ui

import androidx.compose.ui.geometry.Offset
import com.example.tripexecutor.domain.roadMinutes
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.RouteResult
import com.example.tripexecutor.provider.distanceTo
import com.example.tripexecutor.provider.project
import kotlin.math.abs

internal data class GuideMarker(
    val name: String, val geo: GeoPoint, val number: Int? = null, val detail: String = "",
    val source: String = "", val url: String? = null,
)

internal data class GuideMap(
    val markers: List<GuideMarker>, val lines: List<RouteResult?> = emptyList(),
    val asset: String? = null, val measured: Boolean = false, val facilities: Boolean = false,
    val venueOnly: Boolean = false,
) {
    // Filtering the optional stops can change marker numbers. Match the
    // same landmark in both sheets without guessing by name or index alone.
    fun indexOfPoint(target:GuideMarker?):Int? = target?.let { pin ->
        markers.indexOfFirst { it.name==pin.name && it.geo==pin.geo }.takeIf { it>=0 }
    }
    val positions by lazy { markers.map { it.geo.project() } }
    val roads by lazy { lines.map { it?.points.orEmpty().map(GeoPoint::project) } }
    private val extent by lazy { positions+roads.flatten() }
    /** Keep the largest possible view. Only move the plot if a marker would
     * sit behind the expand/reset button. Horizontal trails can move down,
     * while tall walks are better aligned a little to the left. */
    fun initialView(w:Float,h:Float,interactive:Boolean,footer:Float=0f): MapViewport {
        // On the drawer the expand control and attribution sit *below* the
        // pins. Keep the background edge-to-edge but fit pins above them.
        val upper=if(footer>0) 18.0 else if(interactive) 29.0 else 15.0
        val lower=upper+footer
        fun fit(width:Double,top:Double)=fitCamera(extent,null,width,h.toDouble(),top,lower,
            maxZoom=if(extent.size==1)16.9f else MAX_MAP_ZOOM,fraction=if(interactive) .83 else .81)
        val first=MapViewport(fit(w.toDouble(),upper),w,h,h-footer)
        if (footer>0 || positions.none { first.x(it)>w-68 && first.y(it)<68 }) return first
        val below=fit(w.toDouble(),68.0)
        val side=fit(w-68.0,upper)
        val camera=if (below.zoom>=side.zoom) below else
            MapCamera((side.x+34.0/side.scale()).mod(1.0),side.y,side.zoom)
        return MapViewport(camera,w,h,h)
    }
    val credit by lazy {
        val labels = markers.map { it.source }.filter { it.isNotBlank() && !it.contains("OpenStreetMap",true) }
            .distinct().take(2)
        (listOf("© OpenStreetMap contributors · ODbL 1.0") + labels).joinToString(" · ")
    }
    val estimate get() = if (measured)
        legDistanceText(lines.sumOf { it?.distanceMeters ?: 0 }) + " · 步行约 " +
            roadMinutes(lines.sumOf { it?.durationMinutes?.toLong() ?: 0L }) else null
}

internal fun CloudWalk.routeMap(asset: String? = null): GuideMap {
    val markers = names.mapIndexed { i, name ->
        val next = legs.getOrNull(i)
        val to = names.getOrNull(i+1)
        val role = roles.getOrNull(i)
        val detail = when {
            next != null -> "到 $to · "+legDistanceText(next.distanceMeters)+" · 约 "+roadMinutes(next.durationMinutes.toLong())+
                when {
                    next.stairs -> " · 有台阶"
                    next.slopes -> " · 有坡道"
                    else -> ""
                }
            i == names.lastIndex && circuit -> "回到起点"
            i == names.lastIndex && measured -> "步道终点"
            role == "VISITOR" -> "接驳参考点，另留进出景区的时间"
            role in gatePins -> "门点位置，通行方向以现场为准"
            else -> "位置参考"
        }
        GuideMarker(name,nodes[i],if (measured) i+1 else null,detail,source)
    }
    return GuideMap(markers,legs,asset,measured)
}

private fun VisitPin.marker() = GuideMarker(name,geo,null,when(role) {
    "WC" -> "卫生间"
    "REST" -> "休息点"
    "WATER" -> "饮水点"
    "HELP" -> "游客咨询"
    "VISITOR" -> "接驳参考点，另留入园时间"
    in gatePins -> "门点位置，按现场指引进出"
    else -> "位置参考"
},source,url)

internal fun SiteReading.services(): GuideMap? {
    val points = walk?.amenities.orEmpty().map { it.marker() }
    return if (points.isNotEmpty()) GuideMap(points, asset=reference?.map, facilities=true) else null
}

private fun String.sameStop(other: String): Boolean =
    trim() == other.trim() || substringAfter(" · ", this) == other.substringAfter(" · ", other)

/** The verified path can be just a fragment, or a different walk. Keep it
 * independently selectable and never splice unconnected points into it. */
internal fun SiteReading.locationMap(short: Boolean = false): GuideMap? {
    val local = reference
    val path = walk?.routeMap(local?.map)
    val places = mutableListOf<GuideMarker>()
    val order = choices.filterNot { short && it.optional }
    fun details(name: String,point: GeoPoint,tip: String,source: String = "",url: String? = null) {
        val i = order.indexOfFirst { it.name.sameStop(name) }
        val step = order.getOrNull(i)
        val number = if (step == null) null else i+1
        val old = places.indexOfFirst { it.geo == point ||
            it.name.sameStop(name) && it.geo.distanceTo(point) < 60 }
        if (old >= 0) return
        places += GuideMarker(name,point,number,step?.detail?.ifBlank { tip } ?: tip,source,url)
    }
    for (stop in local?.steps.orEmpty()) {
        if (short && stop.optional) continue
        val point = stop.point ?: continue
        val url = stop.ref?.let { ref ->
            val type = when (ref.firstOrNull()) { 'n' -> "node"; 'w' -> "way"; else -> null }
            if (type!=null && ref.drop(1).toLongOrNull()!=null)
                "https://www.openstreetmap.org/$type/"+ref.drop(1) else null
        }
        val name=order.firstOrNull { stop.named(it.name) }?.name ?: stop.name
        details(name,point,stop.tip,url=url)
    }
    if (places.isEmpty() && path?.measured==true && !short && (order.isEmpty() ||
            order.size==path.markers.size && order.indices.all { order[it].name.sameStop(path.markers[it].name) })) return path
    for (pin in path?.markers.orEmpty()) {
        if (short && order.none { it.name.sameStop(pin.name) }) continue
        if (pin.name in listOf("门或闸口","看点","观景点") && places.isNotEmpty()) continue
        if (walk?.measured==true && places.isNotEmpty() && order.none { it.name.sameStop(pin.name) }) continue
        details(pin.name,pin.geo,if (path?.measured==true) "" else pin.detail,pin.source,pin.url)
    }
    for (p in walk?.access.orEmpty()) {
        val marker = p.marker()
        details(marker.name,marker.geo,marker.detail,marker.source,marker.url)
    }
    if (places.isEmpty()) return venue?.let { GuideMap(listOf(it),asset=local?.map,venueOnly=true) }
    return GuideMap(places.sortedBy { it.number ?: Int.MAX_VALUE },asset=local?.map)
}

internal data class GuideLabel(val x: Float, val y: Float, val width: Float, val height: Float) {
    fun overlaps(b: GuideLabel) = x < b.x+b.width && b.x < x+width && y < b.y+b.height && b.y < y+height
    operator fun contains(at:Offset) = at.x in x..x+width && at.y in y..y+height
}

/** The dot remains at the surveyed location. Offset only its numbered label
 * when nearby numbers would collide. A short leader joins the two. Dense
 * clusters keep their dots and can always be inspected from the text rail. */
internal data class VisitPins(val dots:List<Offset>,val badges:Map<Int,Offset>) {
    fun nearest(tap:Offset):Int? {
        val target=badges.minByOrNull { (_,p) -> (p-tap).getDistanceSquared() }
        if (target!=null && (target.value-tap).getDistance() <= 16) return target.key
        val dot=dots.indices.minByOrNull { (dots[it]-tap).getDistanceSquared() }
        if (dot!=null && (dots[dot]-tap).getDistance()<=10) return dot
        return target?.key?.takeIf { (target.value-tap).getDistance()<=24 }
    }
}

internal fun GuideMap.arrangePins(view:MapViewport,selected:Int,interactive:Boolean):VisitPins {
    val dots=positions.map(view::projected)
    val badges=linkedMapOf<Int,Offset>()
    val pad=if(interactive) 16f else 13f
    fun usable(c:Offset):Boolean = c.x in pad..view.width-pad && c.y in pad..view.visible-pad &&
        (view.visible<view.height || c.x<view.width-49-pad || c.y>49+pad)
    fun radius(i:Int)=if (markers[i].number==null) { if(i==selected) 9f else 6f }
        else if (interactive) { if(i==selected) 15f else 12f } else if(i==selected) 12f else 10f
    fun clear(i:Int,p:Offset)=badges.none { (j,b) ->
        (p-b).getDistance() < radius(i)+radius(j)+2
    }
    val order=dots.indices.sortedBy { when { it==selected -> 0; markers[it].number!=null -> 1; else -> 2 } }
    for (i in order) {
        val p=dots[i]
        if (usable(p) && clear(i,p)) badges[i]=p
    }
    for (i in order) {
        val p=dots[i]
        if (i in badges || p.x !in 0f..view.width || p.y !in 0f..view.height ||
            markers[i].number==null && i!=selected) continue
        val dx=if(p.x<view.width/2) 1f else -1f
        val dy=if(p.y<view.height/2) 1f else -1f
        val dist=if(interactive) 32f else 25f
        val offsets=listOf(Offset(dx,0f),Offset(-dx,0f),Offset(0f,dy),Offset(0f,-dy),
            Offset(dx*.78f,dy*.78f),Offset(-dx*.78f,dy*.78f),
            Offset(dx*.78f,-dy*.78f),Offset(-dx*.78f,-dy*.78f))
        for (delta in offsets) {
            val pos=p+delta*dist
            if (usable(pos) && clear(i,pos) && dots.none { (it-pos).getDistance() < radius(i)+3 }) {
                badges[i]=pos
                break
            }
        }
    }
    return VisitPins(dots,badges)
}

/** Layout uses dp throughout. Labels never obscure markers, other labels,
 * the reset/expand affordance or the edge of the viewport. */
internal fun GuideMap.labelPositions(
    view: MapViewport, selected: Int, widths: List<Float>, height: Float, interactive: Boolean,
    pins: VisitPins = arrangePins(view,selected,interactive),
): Map<Int,GuideLabel> {
    val forbidden = mutableListOf<GuideLabel>()
    if(view.visible==view.height) forbidden += GuideLabel(view.width-53,0f,53f,53f)
    pins.dots.forEach { p -> forbidden += GuideLabel(p.x-4f,p.y-4f,8f,8f) }
    for ((i,p) in pins.badges) {
        val size=if(i==selected)16f else 12f
        forbidden += GuideLabel(p.x-size,p.y-size,2*size,2*size)
    }
    val result = mutableMapOf<Int,GuideLabel>()
    val cap = if (interactive) 12 else 5
    for ((i,p) in pins.badges) {
        if (p.x !in 0f..view.width || p.y !in 0f..view.height) continue
        if (result.size>=cap) break
        val w = widths[i]
        val space = if (i==selected) 17f else 13f
        val dx = if (view.width-p.x > p.x) 1 else -1
        val x1 = p.x+space
        val x2 = p.x-space-w
        val y = p.y-height/2
        val options = listOf(p.x-w/2 to p.y+space,(if (dx==1) x1 else x2) to y,
            (if (dx==1) x2 else x1) to y,p.x-w/2 to p.y-space-height)
        for ((left,top) in options) {
            if (left < 3 || top < 3 || left+w > view.width-3 || top+height > view.visible-3) continue
            val rect = GuideLabel(left,top,w,height)
            if (forbidden.none { it.overlaps(rect) }) {
                result[i] = rect
                forbidden += rect
                break
            }
        }
    }
    return result
}

/** In a cluster, keep the selected stop on top. Every marker remains
 * reachable through the text list even when it shares a gate with another. */
internal fun GuideMap.touchable(view: MapViewport, selected: Int,
    pins:VisitPins=arrangePins(view,selected,true)): List<Int> {
    val screen = pins.badges
    val result = mutableListOf<Int>()
    for (i in screen.keys.sortedByDescending { it == selected }) {
        val p = screen.getValue(i)
        if (p.x !in 23f..view.width-23 || p.y !in 23f..view.height-24 ||
            p.x > view.width-70 && p.y < 71) continue
        if (result.none { abs(screen.getValue(it).x-p.x) < 48 && abs(screen.getValue(it).y-p.y) < 48 }) result.add(i)
    }
    return result
}
