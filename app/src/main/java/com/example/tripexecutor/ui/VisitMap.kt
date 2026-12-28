package com.example.tripexecutor.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private fun String.mapName(): String {
    val short = substringAfter(" · ",this).trim()
    return if (short.length>11) short.take(10)+"…" else short
}

@Composable internal fun VisitMapPreview(
    data: GuideMap, selected: Int, modifier: Modifier = Modifier, tag:String="visit:map",open: () -> Unit,
) {
    val summary = data.markers.joinToString("、") { it.name }
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .testTag(tag).clickable(role=Role.Button,onClickLabel="展开景点地图",onClick=open)
        .semantics { contentDescription="景点地图，$summary" }) {
        VisitPlot(data,selected)
        Icon(Icons.Outlined.OpenInFull,null,Modifier.align(Alignment.TopEnd).padding(9.dp)
            .background(paper,CircleShape).padding(7.dp).size(16.dp),tint=coal)
    }
}

@Composable internal fun SightMap(data:GuideMap,selected:Int,tag:String,wide:Boolean,open:(Int)->Unit) {
    val density=LocalDensity.current.density
    var footer by remember(data,density){mutableFloatStateOf(45f)}
    Box(Modifier.fillMaxSize().background(Tint)) {
        Box(Modifier.fillMaxSize().padding(bottom=if(wide)0.dp else 20.dp,end=if(wide)16.dp else 0.dp)
            .testTag("$tag:map").clickable(role=Role.Button,onClickLabel="展开景点地图"){open(selected)}
            .semantics { contentDescription="景点地图，"+data.markers.joinToString("、"){it.name} }) {
            VisitCanvas(data,selected,null,open,footer)
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().onSizeChanged{footer=it.height/density}
                .padding(start=7.dp,end=12.dp,bottom=6.dp),verticalAlignment=Alignment.Bottom){
                Box(Modifier.weight(1f).padding(end=9.dp)){
                    Text(data.credit,Modifier.background(paper.copy(.80f),RoundedCornerShape(4.dp))
                        .padding(horizontal=4.dp,vertical=1.dp),fontSize=10.sp,lineHeight=13.sp,color=muted)
                }
                Icon(Icons.Outlined.OpenInFull,null,Modifier.padding(bottom=5.dp)
                    .background(paper,CircleShape).padding(horizontal=12.dp,vertical=9.dp).size(17.dp),tint=coal)
            }
        }
    }
}

@Composable private fun VisitPlot(data: GuideMap, selected: Int, choose: ((Int) -> Unit)? = null,
    focusRequest:Int=0) {
    // Attribution participates in measurement, including on a narrow screen
    // with large text. It never covers the route or intercepts taps on pins.
    Column(Modifier.fillMaxWidth().background(Tint)) {
        val size=if (choose==null) Modifier.height(166.dp) else Modifier.weight(1f)
        Box(Modifier.fillMaxWidth().then(size).clipToBounds()) {
            VisitCanvas(data,selected,choose,focusRequest=focusRequest)
        }
        Text(data.credit,Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=4.dp),
            fontSize=10.sp,lineHeight=14.sp,color=Ink)
    }
}

@Composable private fun VisitCanvas(data: GuideMap, selected: Int, choose: ((Int) -> Unit)?,
    expand:((Int)->Unit)?=null,footer:Float=0f,focusRequest:Int=0) {
    val night = paper.luminance()<.5f
    val full = choose!=null || expand!=null
    val ink = if (night) Color(0xffe3ecf4) else Color(0xff222222)
    val halo = if (night) Color(0xff1b2634) else Color.White
    val blue = if(night)Color(0xff007fa9) else Color(0xff19bafb)
    val density = LocalDensity.current
    val labels = remember(data) { data.markers.map { it.name.mapName() } }
    val font = remember(full,density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            textSize = (if (full) 13 else 11) * density.density * density.fontScale.coerceIn(.95f,1.35f)
            textAlign=Paint.Align.CENTER
            strokeJoin=Paint.Join.ROUND
        }
    }
    val metrics = remember(labels,font) { labels.map { font.measureText(it)/density.density+7f } }
    val height = (font.descent()-font.ascent())/density.density+5
    val numbers = remember(full,density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isFakeBoldText=true
            textSize=(if (full) 12f else 10f)*density.density
            textAlign=Paint.Align.CENTER
        }
    }
    val key = remember(data) { labels.toSet() }
    BoxWithConstraints(Modifier.fillMaxSize().background(if (night) Color(0xff202c37) else Color(0xfff5f5f7))) {
        val w=maxWidth.value
        val h=maxHeight.value
        val initial=remember(data,w,h,full,footer) { data.initialView(w,h,full,footer.coerceAtMost(h*.5f)) }
        val fit=initial.camera
        var manual by remember(data,fit) { mutableStateOf<MapCamera?>(null) }
        val view=initial.copy(camera=manual ?: fit)
        val active=selected.coerceIn(0,data.markers.lastIndex)
        val pins=remember(data,view,active,full) { data.arrangePins(view,active,full) }
        val positions=remember(data,view,active,metrics,height,full) {
            data.labelPositions(view,active,metrics,height,full,pins)
        }
        val onSelect by rememberUpdatedState(choose)
        val onExpand by rememberUpdatedState(expand)
        val focused by rememberUpdatedState(active)
        val display by rememberUpdatedState(pins)
        val names by rememberUpdatedState(positions)
        val transform=if (choose==null) Modifier else Modifier.pointerInput(data,fit,w,h) {
            detectTransformGestures { at,pan,zoom,_ ->
                val current=manual ?: fit
                val moved=current.move(pan.x/density.density.toDouble(),pan.y/density.density.toDouble(),
                    at.x/density.density.toDouble()-w/2,at.y/density.density.toDouble()-h/2,zoom)
                if (moved.zoom >= fit.zoom-.5f) manual=moved
            }
        }
        val gestures=if(!full) Modifier else transform.pointerInput(data,density) {
            detectTapGestures { at ->
                val point=at/density.density
                val index=names.entries.firstOrNull { point in it.value }?.key ?: display.nearest(point)
                if(onExpand!=null) onExpand?.invoke(index ?: focused)
                else if(index!=null) onSelect?.invoke(index)
            }
        }
        LaunchedEffect(active,fit,focusRequest) {
            val pin=data.positions[active]
            val at=view.projected(pin)
            if (full && manual!=null && (at.x !in 30f..w-30 || at.y !in 35f..h-40 ||
                    at.x>w-70 && at.y<71))
                manual=MapCamera(pin.first,pin.second,view.camera.zoom)
        }
        Box(Modifier.fillMaxSize().then(gestures)) {
            VisitBackground(data.asset,view,night,data.positions,key)
            val indices=remember(data,active) { data.markers.indices.sortedBy { it==active } }
            Canvas(Modifier.fillMaxSize()) {
                for ((i,line) in data.roads.withIndex()) {
                    if (line.isNotEmpty()) walkRibbon(view,line,if (i==active || i+1==active) blue else blue.copy(.72f))
                }
                val canvas=drawContext.canvas.nativeCanvas
                val d=this.density
                for (i in indices) {
                    val dot=pins.dots[i]
                    val badge=pins.badges[i]
                    if (dot==badge) continue
                    if (badge!=null) {
                        drawLine(halo,dot*d,badge*d,3.2f*d)
                        drawLine(ink,dot*d,badge*d,1f*d)
                    }
                    drawCircle(halo,4*d,dot*d)
                    drawCircle(if (i==active) blue else ink,2.7f*d,dot*d)
                }
                for ((i,box) in positions) {
                    val x=(box.x+box.width/2)*d
                    val y=(box.y+box.height/2)*d-(font.ascent()+font.descent())/2
                    font.color=halo.toArgb()
                    font.strokeWidth=3.4f*d
                    font.style=Paint.Style.STROKE
                    canvas.drawText(labels[i],x,y,font)
                    font.style=Paint.Style.FILL
                    font.color=ink.toArgb()
                    canvas.drawText(labels[i],x,y,font)
                }
                for (i in indices) {
                    val p=pins.badges[i]?.times(d) ?: continue
                    val number=data.markers[i].number
                    val chosen=i==active
                    val r=(if (number==null) { if (chosen) 8 else 5 }
                        else if (chosen) { if(full) 14 else 11 }
                        else if (full) 11 else 9)*d
                    if (chosen) drawCircle(blue.copy(.13f),r+5*d,p)
                    drawCircle(Color.White,r+1.8f*d,p)
                    drawCircle(if (chosen) Color(0xff151515) else blue,r,p)
                    if (number!=null) {
                        numbers.color=android.graphics.Color.WHITE
                        canvas.drawText(number.toString(),p.x,p.y-(numbers.ascent()+numbers.descent())/2,numbers)
                    }
                }
            }
            if (choose!=null || expand!=null) {
                val visible=remember(view,data,active) { data.touchable(view,active,pins) }
                for (i in visible) {
                    val pt=pins.badges.getValue(i)
                    val name=data.markers[i].name
                    Box(Modifier.absoluteOffset((pt.x-24).dp,(pt.y-24).dp).size(48.dp).clip(CircleShape)
                        .testTag(if(expand==null)"visit:pin-$i" else "sight:pin-$i").semantics {
                            contentDescription="定位到$name"
                            role=Role.Button
                            this.selected=i==active
                            onClick { (expand ?: choose)?.invoke(i); true }
                        })
                }
            }
        }
        if (choose!=null) IconButton(onClick={manual=null},modifier=Modifier.align(Alignment.TopEnd).padding(5.dp)
            .background(paper,CircleShape).testTag("visit:reset")) {
            Icon(Icons.Outlined.CropFree,"显示全部点位",Modifier.size(21.dp),tint=coal)
        }
    }
}

@Composable private fun MapReference(label:String,url:String) {
    val context=LocalContext.current
    Row(Modifier.clip(CircleShape).clickable(role=Role.Button) { context.openSource(url) }
        .heightIn(min=46.dp).padding(horizontal=5.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(label,fontSize=13.sp,lineHeight=20.sp,color=muted)
        Space(3)
        Icon(Icons.Outlined.OpenInNew,null,Modifier.size(14.dp),tint=muted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun VisitSelection(data: GuideMap, selected: Int, choose: (Int) -> Unit, modifier: Modifier) {
    val rail=rememberLazyListState()
    val pin=data.markers[selected]
    LaunchedEffect(rail,selected) {
        if (rail.layoutInfo.visibleItemsInfo.none { it.index==selected && it.offset>=0 &&
                it.offset+it.size <= rail.layoutInfo.viewportEndOffset }) rail.scrollToItem(selected)
    }
    Column(modifier) {
        LazyRow(Modifier.fillMaxWidth().selectableGroup().testTag("visit:points"),state=rail,
            contentPadding=PaddingValues(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
            itemsIndexed(data.markers) { i,p ->
                val on=i==selected
                Column(Modifier.widthIn(max=245.dp).testTag("visit:point-$i").selectable(on,role=Role.Tab) {
                    choose(i)
                }.heightIn(min=48.dp).padding(horizontal=9.dp),verticalArrangement=Arrangement.Center,
                    horizontalAlignment=Alignment.CenterHorizontally) {
                    Text((p.number?.let { "$it  " } ?: "")+p.name,
                        color=if (on) coal else muted,fontSize=15.sp,lineHeight=21.sp,
                        maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=if (on) FontWeight.Bold else FontWeight.Medium)
                    Gap(4)
                    Box(Modifier.size(22.dp,3.dp).background(if (on) cyanLine else Color.Transparent,CircleShape))
                }
            }
        }
        val scroll=key(selected) { rememberScrollState() }
        Column(Modifier.fillMaxWidth().weight(1f,fill=false).verticalScroll(scroll)
            .padding(start=20.dp,end=20.dp,bottom=8.dp).semantics { liveRegion=LiveRegionMode.Polite }) {
            val hero=if (data.measured) data.estimate else null
            val note=when {
                data.facilities -> "服务点位置 · 开放情况以现场为准"
                hero!=null -> "已核步道 · $hero，不含游览停留"
                data.venueOnly -> "仅标出行程位置"
                else -> "位置参考 · 请按现场标识通行"
            }
            Gap(6)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top) {
                SightMark(pin.name)
                Space(10)
                Column(Modifier.weight(1f)){
                    if (pin.name.length>11 || pin.detail.isBlank() || pin.detail==pin.name) {
                        Text(pin.name,fontSize=16.sp,lineHeight=23.sp,color=coal,fontWeight=FontWeight.Medium)
                        Gap(3)
                    }
                    if (pin.detail.isNotBlank() && pin.name!=pin.detail) {
                        Text(pin.detail,fontSize=14.sp,lineHeight=23.sp,color=Ink)
                        Gap(5)
                    }
                    Caption(note)
                }
            }
            Gap(10)
            HorizontalDivider(color=hairline.copy(alpha=.65f),thickness=.7.dp)
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                if(pin.url!=null)MapReference("查看点位来源",pin.url)
                MapReference("地图数据与许可","https://www.openstreetmap.org/copyright")
            }
        }
    }
}

@Composable internal fun FullVisitMap(
    title: String, data: GuideMap, selected: Int, choose: (Int) -> Unit, close: () -> Unit,
) {
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Column(Modifier.fillMaxSize().background(paper).safeDrawingPadding().testTag("visit:full")) {
            Row(Modifier.fillMaxWidth().padding(start=20.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=18.sp,lineHeight=24.sp,
                    maxLines=1,overflow=TextOverflow.Ellipsis,color=coal)
                IconButton(onClick=close,modifier=Modifier.testTag("visit:close-map")) {
                    Icon(Icons.Outlined.Close,"关闭景点地图",tint=coal)
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val active=selected.coerceIn(0,data.markers.lastIndex)
                var focusRequest by remember(data){mutableIntStateOf(0)}
                val selectTab:(Int)->Unit={ i->choose(i);focusRequest++ }
                val paneWidth=(maxWidth*.4f).coerceIn(235.dp,400.dp)
                // A stable map height keeps the user's manual zoom when the
                // next point has a longer description or additional credit.
                val paneHeight=(223.dp*LocalDensity.current.fontScale.coerceIn(1f,1.4f)).coerceAtMost(maxHeight*.44f)
                if (maxWidth>560.dp && maxWidth>maxHeight*1.6f) Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp))) {
                        VisitPlot(data,active,choose,focusRequest)
                    }
                    VisitSelection(data,active,selectTab,Modifier.fillMaxHeight().width(paneWidth))
                } else Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(16.dp))) {
                        VisitPlot(data,active,choose,focusRequest)
                    }
                    VisitSelection(data,active,selectTab,Modifier.height(paneHeight))
                }
            }
        }
    }
}
