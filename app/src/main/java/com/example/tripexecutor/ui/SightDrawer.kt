package com.example.tripexecutor.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Only the standalone sightseeing page owns a new header. The itinerary's
// existing drawer continues to own its map, handle, selection and actions.
internal val LocalSightDrawer = staticCompositionLocalOf { false }
internal data class SightFocus(val marker:GuideMarker?,val select:(GuideMarker)->Unit)
internal val LocalSightFocus=compositionLocalOf<SightFocus?> { null }

@Composable internal fun SightDetail(vm: MainViewModel, b: Book, stop: ItemEntity) {
    val reading=currentVisit(vm,b,stop,dayPanel=true)
    val map=remember(reading){reading?.locationMap()}
    var full by rememberSaveable(stop.id){mutableStateOf(false)}
    var active by rememberSaveable(stop.id){mutableIntStateOf(-1)}
    val pin=active.takeIf{it>=0} ?: reading?.focus ?: 0
    if (map!=null && full) FullVisitMap(stop.title,map,pin,{active=it}) { full=false }
    SightDrawer(title=stop.title, close=vm::back, map=map, selected=pin,
        tag="sight", open={active=it;full=true}, action={
            TripCapsule("问 AI",if (LocalDensity.current.fontScale>1.25f) null else JourneyIcons.assistant,height=32) {
                vm.openAssistant(stop.id,"此项")
            }
        }) {
        val focus=remember(map,pin) { map?.let { data->
            SightFocus(data.markers.getOrNull(pin)) { target->
                data.indexOfPoint(target)?.let{active=it}
            }
        } }
        CompositionLocalProvider(LocalSightDrawer provides true, LocalSightFocus provides focus) { Guide(vm,b) }
    }
}

/** Let the map leave the screen before the reading area starts scrolling.
 * Downward swipes return to the map only once the article is at the top. */
@Composable internal fun SightDrawer(
    title:String,close:()->Unit,map:GuideMap?,selected:Int,tag:String,
    open:(Int)->Unit,action:(@Composable ()->Unit)?=null,content:@Composable ()->Unit,
) {
    val density=LocalDensity.current
    val scope=rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize().background(paper)) {
        val wide=maxWidth>=610.dp && maxWidth>maxHeight*1.35f && map!=null
        val compact=maxHeight<440.dp
        val enabled=map!=null && !wide && maxHeight>=390.dp
        val room=if(!enabled) 0.dp else (maxHeight*.38f).coerceAtMost(350.dp)
            .coerceAtMost((maxHeight-if(density.fontScale>1.3f)330.dp else 260.dp).coerceAtLeast(112.dp))
        val upper=if(enabled) 13.dp else 0.dp
        val span=with(density){(room-upper).toPx()}
        var fraction by rememberSaveable { mutableFloatStateOf(1f) }
        var animation by remember { mutableStateOf<Job?>(null) }
        fun drag(dy:Float):Float {
            if(span<=0f || dy==0f)return 0f
            animation?.cancel()
            val old=fraction
            fraction=(old+dy/span).coerceIn(0f,1f)
            return (fraction-old)*span
        }
        fun settle(speed:Float=0f,target:Float?=null) {
            if(span<=0f)return
            val end=target ?: if(speed>420*density.density || speed>=-420*density.density && fraction>=.52f)1f else 0f
            animation?.cancel()
            animation=scope.launch{animate(fraction,end,animationSpec=tween(195)){ value,_->fraction=value }}
        }
        val nested=remember(span,density) { object:NestedScrollConnection {
            override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset {
                if(source!=NestedScrollSource.UserInput || available.y>=0 || fraction<=0f)return Offset.Zero
                return Offset(0f,drag(available.y))
            }
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset {
                if(source!=NestedScrollSource.UserInput || available.y<=0 || fraction>=1f)return Offset.Zero
                return Offset(0f,drag(available.y))
            }
            override suspend fun onPreFling(available:Velocity):Velocity {
                if(fraction<=0f || fraction>=1f || span<=0f)return Velocity.Zero
                settle(available.y)
                return Velocity(0f,available.y)
            }
        } }
        val top=upper+(room-upper)*fraction
        val side=if(wide) (maxWidth*.46f).coerceAtMost(maxWidth-332.dp) else 0.dp
        val show=map!=null && (wide || enabled)
        if(show && map!=null) {
            // Keep a stable projection while dragging. Moving the sheet must
            // never refit the geographic view on every frame.
            Box((if(wide) Modifier.width(side+16.dp).fillMaxHeight()
                else Modifier.fillMaxWidth().height(room+20.dp)).clipToBounds()){
                SightMap(map,selected,tag,wide,open)
            }
        }
        val surface=if (wide) RoundedCornerShape(topStart=26.dp,bottomStart=26.dp)
            else if(enabled)RoundedCornerShape(topStart=27.dp,topEnd=27.dp) else RectangleShape
        val handle=if(enabled) Modifier.draggable(rememberDraggableState {drag(it)},Orientation.Vertical,
            onDragStopped={settle(it)}) else Modifier
        Box(Modifier.fillMaxSize().padding(start=side,top=top)){
            Column(Modifier.fillMaxSize().shadow(if(show)5.dp else 0.dp,surface,
                ambientColor=Color.Black.copy(.12f),spotColor=Color.Black.copy(.10f))
                .background(paper).nestedScroll(nested)) {
                if(enabled) Box(Modifier.fillMaxWidth().height(23.dp).then(handle)
                    .testTag("$tag:handle").semantics{
                        contentDescription="景点详情抽屉"
                        stateDescription=if(fraction<.5f)"已展开" else "半展开"
                    }.clickable(role=Role.Button,onClickLabel=if(fraction<.5f)"查看地图" else "展开详情"){
                        settle(target=if(fraction<.5f)1f else 0f)
                    },contentAlignment=Alignment.Center){
                    Box(Modifier.size(35.dp,3.dp).background(if(paper==Color.White) Color(0xffd5d5d5) else quiet,CircleShape))
                } else Gap(6)
                Row(Modifier.fillMaxWidth().then(handle).padding(start=23.dp,end=9.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Text(title,Modifier.weight(1f).padding(end=5.dp,top=3.dp,bottom=6.dp).semantics{heading()},
                        fontSize=if(enabled)(20f+3f*fraction).sp else 20.sp,lineHeight=29.sp,
                        color=coal,fontWeight=FontWeight.Normal,maxLines=if(compact)1 else 2,
                        overflow=TextOverflow.Ellipsis)
                    if(action!=null)action()
                    if(map!=null && !show)IconButton({open(selected)},Modifier.testTag("$tag:map")){
                        Icon(Icons.Outlined.Map,"查看景点地图",Modifier.size(21.dp),tint=coal)
                    }
                    IconButton(onClick=close,modifier=Modifier.testTag("$tag:close")){
                        Icon(Icons.Outlined.Close,if(tag=="sight")"关闭详情" else "关闭面板",Modifier.size(20.dp),tint=coal)
                    }
                }
                Box(Modifier.fillMaxWidth().weight(1f)){content()}
            }
        }
    }
}

@Composable internal fun SightGroup(modifier:Modifier=Modifier,body:@Composable ColumnScope.()->Unit) {
    val shape=RoundedCornerShape(25.dp)
    Column(modifier.fillMaxWidth().shadow(6.dp,shape,ambientColor=Color.Black.copy(.085f),
        spotColor=Color.Black.copy(.065f)).background(paper)
        .border(.7.dp,hairline.copy(alpha=.52f),shape).padding(horizontal=18.dp,vertical=15.dp),content=body)
}
