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

@Serializable internal data class WalkLeg(val start:String,val end:String,val ref:String,val meters:Int,val offset:Int,
    val ways:List<Long>,val points:List<List<Double>>)
internal fun List<WalkLeg>.walkMinutes()=sumOf{ceil(it.meters/60.0).toInt()}
internal fun List<WalkLeg>.connected()=isNotEmpty() && all{it.meters>0 && it.points.size>1 && it.ways.isNotEmpty()} &&
    zipWithNext().all{(a,b)->a.end==b.start && a.points.last()==b.points.first()} &&
    first().start==last().end && first().points.first()==last().points.last()

@Composable internal fun IslandWalk(s:ItemEntity){
    if(s.title.removePrefix("厦门") !in setOf("鼓浪屿","鼓浪屿风景名胜区","鼓浪屿历史国际社区"))return
    val ctx=LocalContext.current
    val routes by produceState<List<List<WalkLeg>>>(emptyList()){
        value=withContext(Dispatchers.IO){
            ctx.assets.open("cities/island-walk.json").bufferedReader().use{Json.decodeFromString<List<List<WalkLeg>>>(it.readText())}.filter{it.connected()}
        }
    }
    if(routes.isEmpty())return
    var index by remember(s.id){mutableIntStateOf(0)}
    val legs=routes[index]
    val walk=legs.walkMinutes()
    val allowance=s.durationMinutes?.minus(walk)
    var expanded by remember{mutableStateOf(false)}
    Menu("三丘田码头往返 · 岛上步行","起终点均在码头附近，船票与入园另核对"){expanded=!expanded}
    if(!expanded)return
    Strip{
        listOf("快速","精华","深度").forEachIndexed{i,title->Action(title,filled=i==index){index=i}}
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
        legs.map{it.points.map{p->Offset(((p[1]-west)*101200).toFloat(),((north-p[0])*111200).toFloat())}}
    }
    Canvas(Modifier.fillMaxWidth().height(180.dp).padding(14.dp)){
        val all=projected.flatten()
        val width=all.maxOf{it.x}
        val scale=minOf(size.width/width,size.height/all.maxOf{it.y})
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
