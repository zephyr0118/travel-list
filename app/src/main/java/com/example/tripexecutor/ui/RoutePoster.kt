package com.example.tripexecutor.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.json.*
import java.time.*
import java.io.File

import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import kotlin.math.*

private fun GeoPoint.project():Offset {
    val r=Math.toRadians(latitude.coerceIn(-85.0,85.0))
    return Offset(((longitude+180)/360).toFloat(),((1-asinh(tan(r))/PI)/2).toFloat())
}
private fun Offset.world()=GeoPoint(Math.toDegrees(atan(sinh(PI*(1-2*y)))),x*360.0-180.0)
private fun ItemEntity.geo()=if(latitude!=null && longitude!=null && datum=="GCJ-02" && latitude in -85.0..85.0 && longitude in -180.0..180.0) GeoPoint(latitude,longitude) else null

@Composable fun RoutePoster(vm:MainViewModel,b:Book,list:List<ItemEntity>,height:Int,wide:Boolean=false,select:(ItemEntity)->Unit) {
    if(list.isEmpty()) return
    val scope=rememberCoroutineScope()
    val idx=list.indexOfFirst {it.id==vm.focus}.coerceAtLeast(0)
    val points=remember(list){list.map {it.geo()}}
    val here=points[idx] ?: points.filterNotNull().firstOrNull()
    if(here==null) { ItineraryStrip(b,list,idx,wide,select); return }
    val previous=points.getOrNull(idx-1).takeIf{points[idx]!=null}
    var result by remember(list,idx){mutableStateOf<RouteResult?>(null)}
    var enabled by remember(list){mutableStateOf(false)}
    var ask by remember {mutableStateOf(false)}
    var pending by remember(list,idx){mutableStateOf(false)}
    val dark=C.surface.luminance()<.4f
    val bg=if(dark) Color(0xff132c35) else Color(0xffe6f5f3)
    val ocean=if(dark) Color(0xff71bbff) else Color(0xff176aed)
    val dim=if(dark) Color(0xff377271) else Color(0xffbfdedc)
    val selected by rememberUpdatedState(select)
    BoxWithConstraints(Modifier.fillMaxWidth().height(height.dp).clipToBounds().background(bg)) {
        val density=LocalDensity.current.density
        val w=constraints.maxWidth.toFloat()
        val h=constraints.maxHeight.toFloat()
        var zoom by rememberSaveable(list.first().dayId) {mutableFloatStateOf(1f)}
        var px by rememberSaveable(list[idx].id){mutableFloatStateOf(0f)}
        var py by rememberSaveable(list[idx].id){mutableFloatStateOf(0f)}
        val pan=Offset(px,py)
        val factor=(minOf(2f,970f/max(w,h))).coerceAtLeast(.1f)
        val scale=2.0.pow(14+log2(zoom).roundToInt().coerceIn(-12,3)).toFloat()*256
        val origin=here.project()
        val mid=origin-pan*(factor/scale)
        val coords=remember(list,idx,zoom,pan,w,h) {
            points.map { point -> point?.let { (it.project()-mid)*(scale/factor)+Offset(w/2,h/2) } }
        }
        val key=if(enabled) "$mid/$scale/$w/$h" else null
        var base by remember(key){mutableStateOf<ImageBitmap?>(null)}
        var failure by remember(key){mutableStateOf(false)}
        LaunchedEffect(key) {
            if(key!=null) {
                delay(480)
                base=vm.maps.base(mid.world(),(log2(scale/256)).roundToInt(),(w*factor).roundToInt(),(h*factor).roundToInt())?.asImageBitmap()
                failure=base==null
            }
        }
        base?.let { Image(it,"高德地图",Modifier.matchParentSize(),contentScale=ContentScale.FillBounds) }
        Box(Modifier.fillMaxSize().pointerInput(idx) {
            detectTransformGestures { _,move,f,_ ->
                px=(px+move.x).coerceIn(-w*10,w*10);py=(py+move.y).coerceIn(-h*8,h*8)
                zoom=(zoom*f).coerceIn(.000244f,8f)
            }
        }) {
            Canvas(Modifier.fillMaxSize()) {
                if(base==null) {
                    val step=17.dp.toPx()
                    var x=pan.x%step
                    while(x<w) {
                        var y=pan.y%step
                        while(y<h) { drawCircle(dim,.95.dp.toPx(),Offset(x,y));y+=step }
                        x+=step
                    }
                }
                for (i in 1 until coords.size) {
                    val a=coords[i-1] ?:continue; val z=coords[i] ?:continue
                    val line=Path().apply {
                        moveTo(a.x,a.y)
                        lineTo(z.x,z.y)
                    }
                    drawPath(line,if(dark) Color(0xff193e48) else Color.White.copy(.92f),style=androidx.compose.ui.graphics.drawscope.Stroke(8.dp.toPx()))
                    drawPath(line,if(i<idx) ocean.copy(.65f) else ocean,style=androidx.compose.ui.graphics.drawscope.Stroke(3.5.dp.toPx(),cap=StrokeCap.Round,pathEffect=PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(),5.dp.toPx()))))
                }
                result?.points?.zipWithNext()?.forEach { (a,z)->drawLine(Color(0xff00a28a),(a.project()-mid)*(scale/factor)+Offset(w/2,h/2),(z.project()-mid)*(scale/factor)+Offset(w/2,h/2),4.dp.toPx()) }
            }
            val visible=mutableListOf<Int>()
            coords.indices.sortedBy { abs(it-idx) }.forEach { i->
                val p=coords[i]?:return@forEach
                if(p.x in 0f..w && p.y in 0f..h && visible.none { j -> (p-coords[j]!!).getDistance()<(if(j==idx) 61 else 37)*density }) visible+=i
            }
            visible.reversed().forEach {i->
                val p=coords[i]!!
                val active=i==idx;val item=list[i]
                val show=active
                val dp=if(active) (if(height<195)58 else 72) else if(show)45 else 29
                val d=dp*density
                key(item.id) {
                    Box(Modifier.offset {IntOffset((p.x-d/2).roundToInt(),(p.y-d/2).roundToInt())}.size(dp.dp).shadow(if(active)5.dp else 2.dp,CircleShape).background(if(active) ocean else C.surface,CircleShape).clip(CircleShape).clickable { selected(item) }.padding(if(active) 3.dp else 2.dp),contentAlignment=Alignment.Center) {
                        if(show)Stamp(item.type,item.title,item.photoUri,48)
                        else Head("${i+1}",12,if(i<idx) Sub else Blue)
                    }
                    if(show) Box(Modifier.offset {IntOffset((p.x+d*.16f).roundToInt(),(p.y-d*.60f).roundToInt())}.size(22.dp).background(Color(0xff1264de),CircleShape).border(1.dp,Color.White,CircleShape),contentAlignment=Alignment.Center){Head("${i+1}",11,Color.White)}
                    if(active) Box(Modifier.offset {IntOffset((p.x-99*density).roundToInt(),(p.y+d*.64f).roundToInt())}.width(198.dp),contentAlignment=Alignment.Center) {
                        Text(item.title.substringAfterLast("·").trim(),maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=13.sp,fontWeight=FontWeight.Bold,color=Ink,modifier=Modifier.background(C.surface,Curve).clickable {selected(item)}.padding(horizontal=10.dp,vertical=5.dp))
                    }
                }
            }
        }
        Row(Modifier.padding(9.dp).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Badge(when {
                failure -> "底图不可用 · 坐标示意"
                key!=null && base==null->"加载高德底图…"
                else->"虚线为顺序 · 非导航"
            },Ink,C.surface.copy(.94f))
            Spacer(Modifier.weight(1f))
            RoundIcon(Icons.Rounded.Layers,"高德底图",C.surface,Blue,36){if(enabled)enabled=false else ask=true}
            RoundIcon(Icons.Rounded.ZoomOutMap,"查看整天",C.surface,Ink,42){
                val all=points.filterNotNull().map {it.project()}
                val dx=all.maxOf{it.x}-all.minOf{it.x}
                val dy=all.maxOf{it.y}-all.minOf{it.y}
                val fit=minOf(w*.72f/dx,h*.55f/dy)*factor
                zoom=2.0.pow(floor(log2(fit/256f)).toInt().coerceIn(2,17)-14).toFloat()
                val k=zoom*16384*256/factor
                px=(origin.x-all.minOf{it.x}-dx/2)*k;py=(origin.y-all.minOf{it.y}-dy/2)*k
            }
            Space(5)
            RoundIcon(Icons.Rounded.CenterFocusStrong,"回到选中站",C.surface,Ink,36){zoom=1f;px=0f;py=0f}
        }
        if(previous!=null) Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).background(C.surface,Curve)) {
            Action(result?.let {"${it.distanceMeters} m · ${it.durationMinutes} 分"} ?: if(pending)"查询中" else "查上段步行",enabled=!pending) {
                pending=true
                scope.launch {
                    vm.maps.getRoute(listOf(previous,here)).onSuccess {result=it}.onFailure {vm.report("步行路线不可用，耗时待核实")}
                    pending=false
                }
            }
        }
    }
    if(ask) AlertDialog(onDismissRequest={ask=false},title={ Head("查看高德底图") },text={Text("开启后移动地图会把可视中心坐标和缩放级别发送给高德，使用你的地图密钥。离开此页即关闭。")},confirmButton={Action("查看底图",filled=true){enabled=true;ask=false}},dismissButton={Action("取消"){ask=false}})
}
