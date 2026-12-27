package com.example.tripexecutor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.ItemEntity
import kotlinx.coroutines.*
import kotlinx.serialization.*
import kotlinx.serialization.json.Json
import kotlin.math.ceil
import kotlin.math.cos
import com.example.tripexecutor.data.ItemType

@Serializable internal data class WalkLeg(val start:String,val end:String,val ref:String,val meters:Int,val offset:Int,
    val ways:List<Long>,val points:List<List<Double>>)
internal fun List<WalkLeg>.walkMinutes()=sumOf{ceil(it.meters/60.0).toInt()}
internal fun List<WalkLeg>.connected()=isNotEmpty() && all{it.meters>0 && it.points.size>1 && it.ways.isNotEmpty()} &&
    zipWithNext().all{(a,b)->a.end==b.start && a.points.last()==b.points.first()} &&
    first().start==last().end && first().points.first()==last().points.last()

/** A bundled route is a catalogue entry, not a rule about what an AI trip must contain. */
internal data class LoopDirectory(val city:String,val names:List<String>,val asset:String,val caption:String,
    val note:String,val labels:List<String>){
    fun matches(city:String?,title:String):Boolean{
        val town=city?.removeSuffix("市")?.trim()
        if(town.isNullOrBlank())return names.any{this.city+it==title}
        return town==this.city && title.trim().removePrefix(town) in names
    }
    companion object {
        fun parse(line:String):LoopDirectory? {
            val f=line.split('\t')
            if(f.size!=6 || !f[2].matches(Regex("[a-z0-9-]+[.]json")))return null
            return LoopDirectory(f[0],f[1].split('|'),f[2],f[3],f[4],f[5].split('|'))
        }
    }
}

@Composable internal fun LocalWalk(s:ItemEntity,city:String?){
    if(s.type !in setOf(ItemType.ACTIVITY,ItemType.SIGHTSEEING))return
    val ctx=LocalContext.current.applicationContext
    val saved by key(s.title,city) {
        produceState<Pair<LoopDirectory,List<List<WalkLeg>>>?>(null) {
            value=withContext(Dispatchers.IO){
                val record=ctx.assets.open("cities/walks.tsv").bufferedReader().useLines{rows->
                    rows.mapNotNull{LoopDirectory.parse(it)}.singleOrNull{it.matches(city,s.title)}
                } ?: return@withContext null
                val loops=ctx.assets.open("cities/"+record.asset).bufferedReader()
                    .use{Json.decodeFromString<List<List<WalkLeg>>>(it.readText())}.filter{it.connected()}
                record to loops
            }
        }
    }
    val (record,routes)=saved ?: return
    if(routes.isEmpty())return
    var index by remember(s.id){mutableIntStateOf(0)}
    val legs=routes[index]
    val walk=legs.walkMinutes()
    val allowance=s.durationMinutes?.minus(walk)
    var expanded by remember{mutableStateOf(false)}
    Menu(record.caption,record.note){expanded=!expanded}
    if(!expanded)return
    Strip{
        routes.indices.forEach{i->val title=record.labels.getOrNull(i) ?: "路线 ${i+1}";Action(title,filled=i==index){index=i}}
    }
    Head("${legs.sumOf{it.meters}} 米   ·   步行约 $walk 分钟",17)
    Caption(when{
        allowance==null->"不含排队、参观及候船时间"
        allowance<=0->"本站时间不足，建议缩短路线"
        else->"本站内还剩 $allowance 分钟供游览、等候和返程缓冲"
    },if(allowance!=null && allowance<=0)C.error else Sub)
    val ink=Blue
    val fill=C.primaryContainer
    val projected=remember(legs){
        val pts=legs.flatMap{it.points}
        val west=pts.minOf{it[1]};val north=pts.maxOf{it[0]}
        val perDegree=111200.0*cos(Math.toRadians(north))
        legs.map{it.points.map{p->Offset(((p[1]-west)*perDegree).toFloat(),((north-p[0])*111200).toFloat())}}
    }
    Canvas(Modifier.fillMaxWidth().height(180.dp).padding(14.dp)){
        val all=projected.flatten()
        val width=all.maxOf{it.x}
        val scale=minOf(size.width/width.coerceAtLeast(1f),size.height/all.maxOf{it.y}.coerceAtLeast(1f))
        fun at(p:Offset)=p*scale+Offset((size.width-width*scale)/2,0f)
        projected.forEach{points->
            val path=Path()
            points.map(::at).forEachIndexed{i,p->if(i==0)path.moveTo(p.x,p.y) else path.lineTo(p.x,p.y)}
            drawPath(path,ink,style=Stroke(width=2.dp.toPx()))
            val dot=at(points.first())
            drawCircle(ink,6.dp.toPx(),dot);drawCircle(fill,3.dp.toPx(),dot)
        }
    }
    Caption("从 "+legs.first().start+" 附近出发")
    legs.forEach{Caption("↓  "+it.meters+" m   "+it.end+"附近 · 路网点距标记 "+it.offset+" m",Ink)}
    Caption("© OpenStreetMap contributors · ODbL 1.0 · 2026-12-25。按每分钟 60 米估算，未核实现场封路或无障碍条件。")
}
