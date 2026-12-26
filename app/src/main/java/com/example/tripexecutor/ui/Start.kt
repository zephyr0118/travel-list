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

fun dayLabel(d:DayEntity?):String=if(d==null)"当天" else friendly(d.date,d.dayIndex)
fun friendly(date:String?,index:Int):String=runCatching {
    val day=LocalDate.parse(date)
    "周"+"一二三四五六日"[day.dayOfWeek.value-1]+"  "+day.monthValue+"月"+day.dayOfMonth+"日"
}.getOrDefault("第 "+index+" 天")
fun humanMinutes(m:Long):String=if(m<60)"$m 分钟" else "${m/60} 小时"+if(m%60==0L)"" else " ${m%60} 分"

@Composable fun Manual(vm:MainViewModel) {
    var name by rememberSaveable {mutableStateOf("")}
    var date by rememberSaveable {mutableStateOf("")}
    var count by rememberSaveable {mutableStateOf("1")}
    var dates by rememberSaveable {mutableStateOf(false)}
    Sheet {
        Head("先定一个目的地",24)
        Caption("日期可以稍后补充")
        Field(name,"目的地或旅行名"){name=it}
        Menu(if(dates)"收起日期" else "日期和天数",if(!dates)"可以以后再定" else "",Icons.Rounded.CalendarToday){dates=!dates}
        if(dates) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)){Field(date,"出发日期"){date=it}}
                DateChoice(date){date=it}
            }
            Field(count,"天数",numeric=true){count=it}
        }
        Action("开始加地点",filled=true,enabled=!vm.saving){vm.create(name.trim().ifBlank {"我的旅行"},CityAtlas.city(name).orEmpty(),date,count.toIntOrNull() ?: 1)}
    }
}

@Composable fun Samples(vm:MainViewModel) {
    Sheet {
        (starterJourneys.map { it.name }+"沿海到东港").forEachIndexed { i,name->
            Box(Modifier.fillMaxWidth().height(155.dp).clip(Curve).clickable {vm.sample=i;vm.go("示例预览")}) {
                Picture(if(i==3)Scene.DAWN else coverScene(name),Modifier.matchParentSize(),large=true)
                DarkFoot()
                Column(Modifier.align(Alignment.BottomStart).padding(16.dp)){
                    Caption(if(i==3)"三天   /   54 站    ·    车船换乘" else starterJourneys[i].cities.distinct().joinToString(" → "),Color.White)
                    Head(name,20,Color.White)
                }
            }
        }
    }
}

@Composable fun SamplePreview(vm:MainViewModel) {
    val (t,days,items)=remember(vm.sample){ starterJourneys.getOrNull(vm.sample)?.rows(Instant.now()) ?: islandPreview() }
    Column {
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=16.dp)){
            item {Head(t.name);Caption("虚构行程和票务，仅供体验。选用后可编辑。");Gap()}
            days.forEach { d->
                item {Gap();Head(dayLabel(d)+"   "+d.title.orEmpty(),17,Blue)}
                items(items.filter {it.dayId==d.id}) { s->
                    Row(Modifier.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                        Picture(s.art(t),Modifier.size(61.dp).clip(Curve));Space(14)
                        Column {Caption(s.startLocalTime.orEmpty());Head(s.title,16)}
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.End){
            Action("使用这份行程",filled=true,enabled=!vm.saving){vm.useSample(vm.sample)}
        }
    }
}

@Composable fun Draft(vm:MainViewModel,b:Book?) {
    val draft=vm.draft ?: return
    val guide=vm.picking
    val keys=remember(draft) { draft.days.flatMapIndexed { i,d-> d.items.indices.map { i to it } } }
    val selected=remember {mutableStateListOf<Pair<Int,Int>>().apply{if(!guide)addAll(keys)}}
    var day by rememberSaveable {mutableIntStateOf(0)}
    var editing by remember {mutableStateOf<Pair<Int,Int>?>(null)}
    val drafts by vm.repo.drafts.collectAsState(emptyList())
    val scroll=rememberLazyListState()
    val today=draft.days[day]
    Column {
        if(!guide) {
            Row(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(draft.tripName,fontWeight=FontWeight.Bold,fontSize=20.sp,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Caption(listOfNotNull(if(vm.studio.credit==ParserType.LOCAL)"离线整理" else "AI 草案",draft.people?.let{"$it 人"},draft.budgetMinor?.let{"总预算 ${it/100.0} ${draft.currency}"}).joinToString(" · "))
                    draft.preferences?.let{Text(it,fontSize=13.sp,color=Sub,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)}
                }

            }
            if(vm.studio.busy)Row(Modifier.fillMaxWidth().padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){Caption(vm.studio.live.takeIf{it.startsWith("正在补充")} ?: "已可编辑 · 正在整理游览建议",Blue)}
                Action("暂停"){vm.studio.stopDetail()}
            }
            if(!vm.studio.busy && vm.studio.activeProposal!=null && today.items.any{!it.alternative && it.guidance.isEmpty() &&
                it.type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING) && (it.durationMinutes ?: 0) in 15..360 && it.startTime!=null}){
                var retry by remember{mutableStateOf(false)}
                Action("补齐当天分时建议",Icons.Rounded.Refresh){retry=true}
                if(retry)AlertDialog(onDismissRequest={retry=false},title={Head("继续补充第 ${day+1} 天？")},
                    text={Text("向已配置的 AI 发送当天地点、时长、偏好与公开资料，请求一次。已完成步骤及手动修改保留。")},
                    confirmButton={Action("继续"){retry=false;vm.studio.retryDay(day)}},dismissButton={Action("取消"){retry=false}})
            }
            val warnings=draft.warnings.filter{it.contains("D${day+1} ")}
            var risks by remember(day){mutableStateOf(false)}
            if(warnings.isNotEmpty()){
                Row(Modifier.fillMaxWidth().clickable{risks=true}.padding(horizontal=18.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                    Icon(Icons.Rounded.Info,null,tint=C.error,modifier=Modifier.size(17.dp));Space()
                    Text("当天有 ${warnings.size} 处需要核对",color=C.error,fontSize=14.sp)
                    Spacer(Modifier.weight(1f));Caption("查看",Blue)
                }
                if(risks)AlertDialog(onDismissRequest={risks=false},title={Head("行程提醒")},text={Column(Modifier.verticalScroll(rememberScrollState())){
                    warnings.forEach{Text(it,lineHeight=23.sp);Gap()}
                    Caption("直线只用于筛查，不能代替实际交通和场馆公告。")
                }},confirmButton={Action("知道了"){risks=false}})
            }
            LazyRow(contentPadding=PaddingValues(horizontal=10.dp)){
                itemsIndexed(draft.days){i,d-> DayTab(friendly(d.date,i+1),day==i){day=i} }
            }
            val preview=remember(draft,day){
                val t=TripEntity("preview",draft.tripName,TripStatus.DRAFT,createdAt="",updatedAt="")
                val d=DayEntity("previewDay",t.id,day+1,primaryCity=today.city,sortOrder=1)
                Book(t,listOf(d),today.items.mapIndexed{i,item->
                    ItemEntity(i.toString(),t.id,d.id,PoolState.SCHEDULED,item.type,item.title,city=item.city ?: today.city,sortOrder=i,createdAt="",updatedAt="")
                })
            }
            Box(Modifier.fillMaxWidth().height(174.dp)){
                World(vm,preview,preview.items,210,"draft$day"){editing=day to it.id.toInt()}
            }
            LaunchedEffect(day){scroll.scrollToItem(0)}
        }
        if(drafts.any { it.rawText.trim()==vm.wish.trim() }) Box(Modifier.padding(horizontal=15.dp)){Caption("已经保存过这段内容，再次保存会新增一份",C.error)}
        LazyColumn(Modifier.weight(1f),state=scroll,contentPadding=PaddingValues(horizontal=16.dp,vertical=4.dp)) {
            items(if(guide)keys else today.items.indices.map { day to it }) { k->
                val d=draft.days[k.first]
                val s=d.items[k.second]
                if(guide && k.second==0 && draft.days.size>1) Head(friendly(d.date,k.first+1)+"  "+d.city.orEmpty(),16,Blue)
                if(!guide && !s.alternative){
                    val trip=TripEntity("preview",draft.tripName,TripStatus.DRAFT,createdAt="",updatedAt="")
                    val date=DayEntity("previewDay",trip.id,d.dayIndex,date=d.date,primaryCity=d.city,sortOrder=day)
                    val row=ItemEntity(k.second.toString(),trip.id,date.id,PoolState.SCHEDULED,s.type,s.title,
                        startLocalTime=s.startTime,durationMinutes=s.durationMinutes,notes=s.notes,sourceType="ALONG",
                        city=s.city ?: d.city,sortOrder=k.second,createdAt="",updatedAt="")
                    StopCard(row,trip,date,k.second+1,false,{editing=k},{editing=k})
                    if(s.guidance.isNotEmpty()){
                        var show by rememberSaveable(day,k.second){mutableStateOf(false)}
                        Column(Modifier.fillMaxWidth().clickable{show=!show}.padding(horizontal=6.dp,vertical=9.dp)){
                            Caption(if(show)"收起分时建议" else "查看 ${s.guidance.size} 步分时建议",Blue)
                            if(show)s.guidance.forEach{Text(it.time+"   "+it.action,fontSize=14.sp,lineHeight=22.sp)}
                        }
                    }
                    Line()
                }else Row(Modifier.fillMaxWidth().clickable {
                    if(!guide)editing=k else if(k in selected)selected.remove(k) else selected.add(k)
                }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                    if(guide)Checkbox(k in selected,null,Modifier.padding(end=10.dp)) else {
                        Node(k.second+1);Space(10)
                    }
                    Stamp(s.type,s.title,city=s.city ?: d.city);Space(13)
                    Column(Modifier.weight(1f)) {
                        if(s.alternative)Caption("备选 · 存入待安排",Blue)else s.startTime?.let {Caption(it,Blue)}
                        Head(s.title,17)
                        val note=s.notes ?: s.sourceText
                        if(guide && note!=s.title) Caption(note)
                        else if(!guide) {
                            Caption(listOfNotNull(s.city?.takeIf{it!=d.city},s.durationMinutes?.let {"停留 "+humanMinutes(it.toLong())} ?: types[s.type],s.approach?.takeIf{it>0}?.let{"转场约 ${it} 分"},s.guidance.size.takeIf{it>0}?.let{"${it} 步攻略"}).joinToString(" · "))
                            if(s.guidance.isNotEmpty()) Caption(s.guidance.first().action)
                        }
                    }
                    IconButton(onClick={editing=k}){Icon(Icons.Rounded.Edit,"修改地点",Modifier.size(18.dp),Sub)}
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            if(guide)Action(if(selected.size==keys.size)"清空选择" else "全选"){val all=selected.size==keys.size;selected.clear();if(!all)selected.addAll(keys)}
            else Action("改改想法"){vm.back()}
            Action(if(!guide)"保存行程" else if(vm.appendTo!=null)"添加到行程" else "安排 ${selected.size} 个地点",filled=true,enabled=selected.isNotEmpty()&&!vm.saving){vm.adopt(selected.toSet(),vm.appendTo!=null,day)}
        }
    }
    editing?.let { k->
        val d=draft.days[k.first]
        val s=d.items[k.second]
        var name by remember {mutableStateOf(s.title)}
        var time by remember {mutableStateOf(s.startTime.orEmpty())}
        var notes by remember {mutableStateOf(s.notes.orEmpty())}
        var minutes by remember {mutableStateOf(s.durationMinutes?.toString().orEmpty())}
        var alt by remember{mutableStateOf(s.alternative)}
        var leg by remember{mutableStateOf(s.approach?.toString().orEmpty())}
        var expense by remember{mutableStateOf(s.cost?.let{(it/100.0).toString()}.orEmpty())}
        val cents=runCatching{expense.toBigDecimal().movePointRight(2).longValueExact()}.getOrNull()
        AlertDialog(onDismissRequest={editing=null},title={Head("编辑地点")},text={Column(Modifier.verticalScroll(rememberScrollState())){
            Field(name,"名称"){name=it};Gap();Field(time,"开始时间  HH:mm"){time=it};Gap()
            Field(minutes,"停留分钟",numeric=true){minutes=it}; Gap()
            Field(leg,"路程分钟",numeric=true){leg=it};Gap()
            Field(expense,"同行总费用（${draft.currency}）"){expense=it};Gap()
            if(!s.locked)Row(verticalAlignment=Alignment.CenterVertically){Checkbox(alt,{alt=it});Text("放进备选，不占用行程时间")}
            Field(notes,"资料与建议",2){notes=it}
        }},confirmButton={Action("完成",enabled=(!s.locked||time.isNotBlank()) && (expense.isBlank() || cents!=null && cents in 0..1000000000000L) && (leg.isBlank() || leg.toIntOrNull() in 0..1440) && (minutes.isBlank() || minutes.toIntOrNull() in 0..1440) && safeText(notes) && name.isNotBlank() && safeText(name) && (time.isBlank() || runCatching {LocalTime.parse(time)}.isSuccess)){
            val items=d.items.toMutableList()
            items[k.second]=s.copy(title=name,alternative=alt,approach=leg.toIntOrNull(),cost=cents,notes=notes,durationMinutes=minutes.toIntOrNull(),startTime=time.ifBlank {null},
                guidance=if(!alt && name==s.title && time==s.startTime && minutes.toIntOrNull()==s.durationMinutes)s.guidance else emptyList())
            vm.studio.keepDraft(draft.copy(days=draft.days.toMutableList().apply{set(k.first,d.copy(items=items))}))
            editing=null
        }},dismissButton={Action("取消"){editing=null}})
    }
}


