package com.example.tripexecutor.ui

import android.content.Context
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.domain.needsPin
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** Adjacent mapped stops only. Do not jump over a stop with an unknown
 * location, count an entire ticket as a walk or use a day from the pool. */
internal fun Book.choiceNeighbors(item:ItemEntity):Pair<ItemEntity?,ItemEntity?> {
    if(item.dayId==null)return null to null
    val rows=on(item.dayId).filter{it.status!=ItemStatus.SKIPPED && it.needsPin()}
    val position=rows.indexOfFirst{it.id==item.id}
    if(position<0)return null to null
    val arrival=item.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)
    return rows.getOrNull(position-1).takeUnless{arrival} to rows.getOrNull(position+1)
}

private val unresolvedAreas=setOf(PlaceRole.AREA,PlaceRole.STREET,PlaceRole.PEAK)

internal data class ConnectionHint(
    val before:Int?,val after:Int?,val walking:Boolean,val extra:Int?,
    val stairs:Boolean=false,val slopes:Boolean=false,val offset:Int=0
) {
    fun label():String {
        val heading=if(walking)"步行路网" else "直线"
        val distances=listOfNotNull(before?.let{"前站至此 "+legDistanceText(it)},
            after?.let{"至后站 "+legDistanceText(it)})
        return (listOf(heading)+distances).joinToString(" · ")
    }
    fun caution():String? {
        val details=listOfNotNull(
            extra?.let{if(walking)"同类候选中多走约 "+legDistanceText(it)
                else "同类候选中直线多约 "+legDistanceText(it)},
            "有台阶".takeIf{stairs},"有坡道".takeIf{slopes},
            ("距路网最远 "+legDistanceText(offset)).takeIf{offset>0}
        )
        return details.joinToString(" · ").ifBlank{null}
    }
}

/** Compare like roles on a common basis. If one candidate cannot be routed,
 * compare only straight lines for the entire group. Never infer road time
 * from a straight line, silently select the shortest or share coordinates. */
internal suspend fun compareConnections(
    before:GeoPoint?,after:GeoPoint?,options:List<PlaceOption>,
    route:suspend (GeoPoint,GeoPoint)->WalkPath?
):Map<String,ConnectionHint> {
    val from=before?.takeIf{it.canPlot()}
    val to=after?.takeIf{it.canPlot()}
    if(from==null && to==null)return emptyMap()
    val result=mutableMapOf<String,ConnectionHint>()
    for(group in options.filter{it.role !in unresolvedAreas && it.point.canPlot()}.groupBy{it.role}.values) {
        val pairs=group.associateWith{place->
            listOfNotNull(from?.let{it to place.point},to?.let{place.point to it})
        }
        val paths=mutableMapOf<Pair<GeoPoint,GeoPoint>,WalkPath>()
        var complete=true
        for(pair in pairs.values.flatten().distinct()){
            currentCoroutineContext().ensureActive()
            val (a,b)=pair
            if(a==b)continue
            val walk=route(a,b)
            if(walk==null || walk.metres<1 || walk.startOffset !in 0..60 || walk.endOffset !in 0..60 ||
                walk.points.size<2){
                complete=false
                break
            }
            paths[pair]=walk
        }
        fun metres(pair:Pair<GeoPoint,GeoPoint>)=if(complete)paths[pair]?.metres ?: 0
            else pair.first.distanceTo(pair.second).roundToInt()
        val lengths=pairs.mapValues{(_,legs)->legs.sumOf{metres(it)}}
        val shortestOption=lengths.minByOrNull{it.value} ?: continue
        val shortest=shortestOption.value
        fun offsets(legs:List<Pair<GeoPoint,GeoPoint>>)=legs.sumOf{leg->
            paths[leg]?.let{it.startOffset+it.endOffset} ?: 0
        }
        val nearestUncertainty=offsets(pairs.getValue(shortestOption.key))
        for((option,legs) in pairs){
            val walks=if(complete)legs.mapNotNull{paths[it]} else emptyList()
            val offset=walks.maxOfOrNull{maxOf(it.startOffset,it.endOffset)} ?: 0
            val difference=lengths.getValue(option)-shortest
            // Differences smaller than endpoint uncertainty are not a detour.
            val uncertainty=if(complete)nearestUncertainty+offsets(legs) else 0
            result[option.id]=ConnectionHint(from?.let{metres(legs.first())},to?.let{metres(legs.last())},
                complete,difference.takeIf{it>uncertainty},walks.any{it.stairs},walks.any{it.slopes},offset)
        }
    }
    return result
}

internal suspend fun Book.choiceConnections(ctx:Context,item:ItemEntity,options:List<PlaceOption>)=
    withContext(Dispatchers.Default) {
        val (previous,next)=choiceNeighbors(item)
        suspend fun locate(row:ItemEntity?,outgoing:Boolean):GeoPoint? {
            if(row==null)return null
            val ticket=row.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)
            val dayCity=day(row.dayId)?.primaryCity
            if(ticket && outgoing && row.boarding.isNullOrBlank())return null
            if(ticket && !outgoing && row.dropoff.isNullOrBlank())return null
            val city=if(ticket && outgoing)row.ticketCity(row.boarding,dayCity)
                else row.mapCity() ?: row.city ?: dayCity
            val sheets=loadForRoute(ctx,listOf(city))
            if(ticket && outgoing)return row.boardingPoint(city,sheets)
            return if(row.isAreaMarker(ctx,city,sheets))null else row.confirmedPoint(ctx,city,sheets)
        }
        val a=locate(previous,false)
        val b=locate(next,true)
        compareConnections(a,b,options){start,end->WalkAtlas.around(ctx,start,end)?.route(start,end)}
    }
