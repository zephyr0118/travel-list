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
import java.time.*
import java.io.File
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role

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
                Picture(if(i==3)Scene.DAWN else coverScene(name),Modifier.matchParentSize(),large=true,mark=true)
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
                        StationPhoto(s,t,d.primaryCity,s.stationView(null),Modifier.size(61.dp));Space(14)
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

// Persist indices only. Android does not need note text, images or
// coordinates to restore a reviewed set of stations after rotation.
// listSaver uses an empty list to mean no state. A reviewed empty
// selection must stay empty instead of silently selecting all again.
private val draftSelectionSaver=listSaver<androidx.compose.runtime.snapshots.SnapshotStateList<Pair<Int,Int>>,Int>(
    save={selection->selection.flatMap{listOf(it.first,it.second)}.ifEmpty{listOf(-1)}},
    restore={values->values.chunked(2).mapNotNull{pair->
        if(pair.size==2 && pair[0]>=0 && pair[1]>=0)pair[0] to pair[1] else null
    }.toMutableStateList()}
)

@Composable fun Draft(vm:MainViewModel,b:Book?) {
    val draft=vm.draft ?: run{
        Sheet{Caption("草案已关闭，回到规划记录可重新打开。");Action("返回"){vm.back()}}
        return
    }
    PlanningDraftVisible(vm.studio)
    val guide=vm.picking
    val cloudJob=vm.cloud.draftJob
    val latest=cloudJob?.let{vm.cloud.get(it.key)}
    val canSave=cloudJob==null || latest.allowsOpenDraft(cloudJob)
    val target=if(cloudJob==null)vm.appendTo else cloudJob.pendingAppend
    val library by vm.trips.collectAsState()
    val destination=library.firstOrNull{it.id==target}
    val missing=target!=null && vm.libraryReady && destination==null
    var asNew by rememberSaveable(target){mutableStateOf(false)}
    val keys=remember(draft) { draft.days.flatMapIndexed { i,d-> d.items.indices.map { i to it } } }
    val selected=rememberSaveable(guide,cloudJob?.session,cloudJob?.resultVersion,cloudJob?.resultStamp,
        saver=draftSelectionSaver) {
        mutableStateListOf<Pair<Int,Int>>().also{list->
            if(guide && cloudJob!=null)list.addAll(keys.filter{(i,j)->
                val item=draft.days[i].items[j]
                item.selected && !item.alternative && item.confidence!=Confidence.LOW
            })
        }
    }
    if(draft.days.isEmpty()){ Sheet { Caption(vm.studio.live.ifBlank{"尚无可预览的日期"}); Action("返回"){vm.back()} }; return }
    val chosen=if(guide) selected.filter { it in keys } else keys
    var selectedDay by rememberSaveable(vm.studio.activeProposal,cloudJob?.resultKey) {mutableIntStateOf(vm.studio.previewDayAfterSettings())}
    val day=selectedDay.coerceIn(0,draft.days.lastIndex)
    var editing by remember {mutableStateOf<Pair<Int,Int>?>(null)}
    val drafts by vm.repo.drafts.collectAsState(emptyList())
    val positions=key(vm.studio.activeProposal,cloudJob?.resultKey,guide){rememberSaveableStateHolder()}
    val today=draft.days[day]
    val source=vm.draftSource
    val guideBook=remember(guide,draft,cloudJob?.resultKey,source){
        if(guide && cloudJob!=null)draft.cloudMap(source ?: "导入｜ALONG") else null
    }
    val preview=remember(draft.tripName,draft.timezone,draft.currency,today,source){
        val t=TripEntity("preview",draft.tripName,TripStatus.DRAFT,defaultTimezoneId=draft.timezone,
            baseCurrency=draft.currency,createdAt="",updatedAt="")
        val d=DayEntity("previewDay",t.id,today.dayIndex,primaryCity=today.city,date=today.date,
            timezoneId=today.timezoneId,sortOrder=day)
        var previous:ParsedItem?=null
        var previousRow:ItemEntity?=null
        Book(t,listOf(d),today.items.mapIndexed{i,item->
            val row=item.itineraryRow(i.toString(),t.id,d,i,"",source,fallbackCurrency=t.baseCurrency,
                defaultZoneId=t.defaultTimezoneId,previous=previous,previousRow=previousRow)
            if(!item.alternative){
                previous=item
                previousRow=row
            }
            row
        })
    }
    val suggested=remember(preview){
        preview.items.filter{it.dayId!=null}.zipWithNext().mapNotNull{(from,to)->
            to.arrivalGuideFrom(from,preview.days.first())?.let{to.id to it}
        }.toMap()
    }
    val previewNumbers=remember(preview){preview.items.filter{it.dayId!=null}.stationNumbers()}
    val density=LocalDensity.current
    val compact=LocalWindowInfo.current.containerSize.height<620*density.density || density.fontScale>1.4f
    var showMap by rememberSaveable(compact){mutableStateOf(!compact)}
    var wholeMap by rememberSaveable(cloudJob?.resultKey){mutableStateOf(false)}
    var alternate by remember(day,vm.studio.activeProposal){mutableStateOf<ParsedItem?>(null)}
    val selectedOption=alternate?.let{chosenItem->
        today.items.indexOfFirst{it.alternative && it==chosenItem}.takeIf{it>=0}
    }
    val mapped=remember(preview,selectedOption){
        if(selectedOption==null)preview.items.filter{it.dayId!=null}
        else listOf(preview.items[selectedOption].copy(dayId=preview.days.single().id,poolState=PoolState.UNSCHEDULED_DAY))
    }
    fun editEntry(k:Pair<Int,Int>) { vm.studio.pauseForEdit(); editing=k }
    val mapTarget=if(showMap)day to selectedOption else null
    AiDraftViewport(scrollTarget=Triple(mapTarget,wholeMap,canSave),header={mapHeight->
        if(!canSave)Row(Modifier.fillMaxWidth().padding(horizontal=20.dp).testTag("cloud:draft-update"),
            verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){
                Caption(when{
                    latest==null->"这份记录已移除，无法继续保存。"
                    latest.adoptedCurrent->"这份稿件已保存到旅行。"
                    latest.command!=null || latest.replacingDraft->"正在核对最新进展，暂缓保存这份草稿。"
                    else->"云端稿件已更新，请核对新版后保存。"
                },Blue)
            }
            Action(if(latest==null)"看记录" else "看进度",enabled=!vm.saving){
                vm.back()
                if(latest==null)vm.go("规划记录") else vm.cloud.open(latest)
            }
        }
        if(drafts.any { it.rawText.trim()==vm.wish.trim() }) Box(Modifier.padding(horizontal=20.dp)){Caption("已经保存过这段内容，再次保存会新增一份",C.error)}
        if(!guide && showMap)Box(Modifier.fillMaxWidth().height(mapHeight.dp).testTag("draft-map")){
            val base=cloudJob?.let{"draft/cloud/"+it.resultKey+"/"} ?: "draft"
            if(wholeMap && cloudJob!=null){
                val all=remember(draft,source){draft.cloudMap(source ?: "ALONG")}
                World(vm,all,all.route,mapHeight,base+"-all"){stop->
                    val index=all.days.indexOfFirst{it.id==stop.dayId}
                    val position=stop.id.substringAfterLast('-').toIntOrNull()
                    if(index>=0 && position!=null){
                        selectedDay=index;wholeMap=false
                        editEntry(index to position)
                    }
                }
            }else{
                val scope=if(selectedOption==null)base+day else base+day+"-option"+selectedOption
                World(vm,preview,mapped,mapHeight,scope){editEntry(day to it.id.toInt())}
            }
        }
        if(target!=null){
            Column(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=8.dp).testTag("cloud:draft-destination")){
                Text(when{
                    destination!=null->"追加到 "+destination.name
                    missing->"原旅行已移除"
                    else->"正在读取追加目标"
                },fontSize=17.sp,color=Ink,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                Caption(if(missing)"不能追加到其他旅行。可将选中的地点另存为新旅行。"
                    else "选中的地点将添加到原行程之后，保留已有日程。",if(missing)C.error else Sub)
            }
        }
        if(!guide) {
            if(selectedOption!=null)Row(Modifier.fillMaxWidth().padding(start=20.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text("备选 · "+today.items[selectedOption].title,Modifier.weight(1f),fontSize=14.sp,
                    color=Blue,maxLines=1,overflow=TextOverflow.Ellipsis)
                Action("返回当天地图"){alternate=null}
            }else if(compact)Box(Modifier.padding(horizontal=12.dp)){
                Action(if(showMap)"收起地图" else "查看地图",Icons.Rounded.Map){showMap=!showMap}
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    var fullTitle by rememberSaveable(draft.tripName){mutableStateOf(false)}
                    var clipped by remember(draft.tripName){mutableStateOf(false)}
                    val toggle=if(!fullTitle && !clipped)Modifier else Modifier.clickable(
                        onClickLabel="阅读完整标题"){fullTitle=true}
                    Text(draft.tripName,toggle,fontWeight=FontWeight.SemiBold,fontSize=22.sp,lineHeight=29.sp,
                        maxLines=2,overflow=TextOverflow.Ellipsis,onTextLayout={clipped=it.hasVisualOverflow})
                    if(fullTitle)AiSheet(scrollBody=true,onDismissRequest={fullTitle=false},title={Head("旅行标题")},
                        text={Text(draft.tripName)},confirmButton={Action("收起"){fullTitle=false}})
                    Gap(4)
                    Caption(listOfNotNull(if(vm.studio.credit==ParserType.LOCAL)"离线整理" else "AI 草案",
                        draft.people?.let{"$it 人"},draft.budgetMinor?.let{"总预算 ${moneyAmount(it,draft.currency)} ${draft.currency}"},
                        (today.timezoneId ?: draft.timezone).takeIf{it!="Asia/Shanghai" || draft.timezone!=it}).joinToString(" · "))
                    draft.preferences?.let{Text(it,fontSize=13.sp,color=Sub,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)}
                }
                if(cloudJob!=null && draft.days.size>1){
                    TripCapsule(if(wholeMap)"当天地图" else "全程地图",JourneyIcons.route,height=44){
                        alternate=null;wholeMap=!wholeMap;showMap=true
                    }
                }
            }
            DraftVersionNotice(vm.studio,day,!vm.saving)
            if(vm.studio.busy)Row(Modifier.fillMaxWidth().padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(vm.studio.live.ifBlank { "已可编辑" },fontSize=13.sp,lineHeight=19.sp,color=Blue,
                        maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                Action("暂停"){vm.studio.stopDetail()}
            }
            if(!vm.studio.busy && vm.studio.canCompletePreview && draft.gaps(day).isNotEmpty()){
                var retry by remember{mutableStateOf(false)}
                Box(Modifier.padding(horizontal=12.dp)){
                    Action("补齐当天分时建议",Icons.Rounded.Refresh){retry=true}
                }
                if(retry && vm.studio.configured)AiSheet(scrollBody=true,onDismissRequest={retry=false},title={Head("继续补充第 ${day+1} 天？")},
                    text={Text("向已配置的 AI 发送当天地点、时长、偏好与公开资料，只补缺失的时段。保留手动修改和已完成的步骤，可能产生费用。")},
                    confirmButton={Action("继续",filled=true){retry=false;vm.studio.retryDay(day)}},dismissButton={Action("取消"){retry=false}})
                else if(retry)AiSheet(scrollBody=true,onDismissRequest={retry=false},title={Head("连接个人 AI 服务")},
                    text={Text("请在设置里的「AI 和地图服务」配置服务密钥。当前草案和未发送的输入会保留，也可以继续离线查看和编辑。")},
                    confirmButton={Action("去设置",filled=true){retry=false;vm.studio.openPreviewSettings(day)}},
                    dismissButton={Action("继续离线编辑"){retry=false}})
            }
            DraftTimeReview(draft,today,vm.studio.credit!=ParserType.LOCAL,preview.takeIf{cloudJob!=null}){
                editEntry(day to it)
            }
        }
    },rail={
        if(!guide){
            key(vm.studio.activeProposal){
                val rail=rememberLazyListState(initialFirstVisibleItemIndex=day)
                LaunchedEffect(day){
                    if(rail.layoutInfo.visibleItemsInfo.none{it.index==day})rail.scrollToItem(day)
                }
                LazyRow(Modifier.fillMaxWidth().selectableGroup(),state=rail,
                    contentPadding=PaddingValues(horizontal=14.dp),horizontalArrangement=Arrangement.spacedBy(9.dp)){
                    itemsIndexed(draft.days){i,d-> AiTab(friendly(d.date,i+1),day==i && !wholeMap){selectedDay=i;wholeMap=false} }
                }
            }
        }
    }){
        // A visit to another date must not lose the previous station,
        // its pixel offset or an already expanded set of instructions.
        AiDraftList(positions,if(guide)"selection" else "date-"+day){
            items(if(guide)keys else today.items.indices.map { day to it },
                key={k->"draft-"+k.first+"-"+k.second}) { k->
                val d=draft.days[k.first]
                val s=d.items[k.second]
                val attached=guideBook?.stop("station-"+d.dayIndex+"-"+k.second)
                if(guide && k.second==0 && draft.days.size>1){
                    AiSection(friendly(d.date,k.first+1)+"  "+d.city.orEmpty())
                    Gap(14)
                }
                if(!guide && !s.alternative){
                    val row=preview.items[k.second]
                    if(cloudJob!=null)PreviewLeg(vm,preview,row)
                    else suggested[row.id]?.let{direction->
                        Row(Modifier.fillMaxWidth().padding(start=if(compact)8.dp else 70.dp,end=8.dp,bottom=14.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            Icon(JourneyIcons.route,null,Modifier.size(15.dp),tint=muted)
                            Space(8)
                            Text("建议 · $direction",Modifier.weight(1f),fontSize=13.sp,lineHeight=19.sp,color=muted)
                        }
                    }
                    StopCard(row,preview.trip,preview.days.first(),previewNumbers[row.id] ?: 0,false,{editEntry(k)},{editEntry(k)},
                        preview=cloudJob?.let{vm.cloud.resources.preview(it,row,today.city)})
                    if(cloudJob!=null)CloudStationDetails(vm,cloudJob,preview,row)
                    if(s.guidance.isNotEmpty()){
                        var show by rememberSaveable(day,k.second){mutableStateOf(false)}
                        Column(Modifier.fillMaxWidth().padding(start=if(compact)8.dp else 68.dp)
                            .clickable(role=Role.Button){show=!show}.heightIn(min=44.dp).padding(vertical=11.dp)){
                            Caption(if(show)"收起分时建议" else "查看 ${s.guidance.size} 步分时建议",muted)
                            if(show)s.guidance.forEach{Text(it.time+"   "+it.action,fontSize=14.sp,lineHeight=22.sp)}
                        }
                    }
                }else{
                    if(guide && attached!=null && guideBook!=null && !s.alternative)
                        PreviewLeg(vm,guideBook,attached)
                    val toggle=if(guide)Modifier.toggleable(k in selected,role=Role.Checkbox){
                        if(it){if(k !in selected)selected.add(k)}else selected.remove(k)
                    } else Modifier.clickable(role=Role.Button){editEntry(k)}
                    Row(Modifier.fillMaxWidth().clip(Curve).then(toggle).padding(vertical=6.dp),
                        verticalAlignment=Alignment.Top) {
                        if(guide){
                            AiCheck(k in selected,Modifier.padding(top=17.dp))
                            Space(10)
                        }
                        AiDraftSpot(s,d,k.second,preview.trip,source,attached)
                        Space(12)
                        Column(Modifier.weight(1f)) {
                            if(s.alternative)Caption("备选 · 存入待安排",muted)else s.startTime?.let {Caption(it,muted)}
                            Head(s.title,16)
                            val note=s.notes ?: s.sourceText
                            if(guide && !note.isNullOrBlank() && note!=s.title) {
                                Gap(7)
                                Box(Modifier.fillMaxWidth().background(chalk,Curve).padding(10.dp)){
                                    Caption(note,coal)
                                }
                            }
                            else if(!guide) {
                                val travel=s.type==ItemType.TRANSPORT || s.type==ItemType.TRANSIT
                                Caption(listOfNotNull(s.city?.takeIf{it!=d.city},s.durationMinutes?.let {
                                    (if(travel)"参考用时 " else "停留 ")+humanMinutes(it.toLong())
                                } ?: types[s.type],s.approach?.takeIf{it>0}?.let{"转场约 ${it} 分"},s.guidance.size.takeIf{it>0}?.let{"${it} 步攻略"}).joinToString(" · "))
                                if(travel && s.boarding!=null && s.dropoff!=null)Caption("${s.boarding} → ${s.dropoff}")
                                if(!s.notes.isNullOrBlank())Text(s.notes,fontSize=14.sp,lineHeight=21.sp)
                                if(s.guidance.isNotEmpty()) Caption(s.guidance.first().action)
                                if(s.type !in setOf(ItemType.NOTE,ItemType.BUFFER,ItemType.FREE_TIME))
                                    Action(if(selectedOption==k.second)"回到主线" else "查看备选地图",Icons.Rounded.Map){
                                        alternate=if(selectedOption==k.second)null else s
                                        wholeMap=false
                                        showMap=true
                                    }
                            }
                        }
                        IconButton(onClick={editEntry(k)}){Icon(JourneyIcons.note,"修改地点",Modifier.size(18.dp),muted)}
                    }
                }
                if(guideBook!=null && attached!=null && cloudJob!=null && !s.alternative){
                    CloudStationDetails(vm,cloudJob,guideBook,attached)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=11.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            val all=chosen.size==keys.size
            if(guide)TripCapsule(if(all)"清空选择" else "全选",null,Modifier.weight(1f,fill=false)){
                selected.clear()
                if(!all)selected.addAll(keys)
            }
            else TripCapsule("改改想法",JourneyIcons.assistant,Modifier.weight(1f,fill=false)){vm.back()}
            Space(9)
            TripCapsule(when{missing->"另存为新旅行";target!=null->"添加到行程";!guide->"保存行程";else->"安排 ${chosen.size} 个地点"},
                null,Modifier.weight(1.42f),black=true,enabled=chosen.isNotEmpty()&&!vm.saving&&canSave&&(target==null || vm.libraryReady)){
                if(missing)asNew=true else vm.adopt(chosen.toSet(),target!=null,day)
            }
        }
    }
    if(asNew && missing)AiSheet(scrollBody=true,onDismissRequest={asNew=false},title={Head("另存为新旅行？")},
        text={Text("原旅行已移除。这次会用选中的地点新建一趟旅行。其他旅行保持不变。")},
        confirmButton={Action("新建旅行",filled=true,enabled=canSave&&!vm.saving&&chosen.isNotEmpty()){
            asNew=false
            vm.adopt(chosen.toSet(),false,day,separate=true)
        }},dismissButton={Action("返回核对"){asNew=false}})
    editing?.takeIf { it in keys }?.let { k->
        val d=draft.days[k.first]
        val s=d.items[k.second]
        var name by remember {mutableStateOf(s.title)}
        var time by remember {mutableStateOf(s.startTime.orEmpty())}
        var notes by remember {mutableStateOf(s.notes.orEmpty())}
        var minutes by remember {mutableStateOf(s.durationMinutes?.toString().orEmpty())}
        var alt by remember{mutableStateOf(s.alternative)}
        var keepWindow by remember { mutableStateOf(s.travelWindow!=null) }
        var leg by remember{mutableStateOf(s.approach?.toString().orEmpty())}
        val unit=s.currency ?: draft.currency
        val rawExpense=s.cost?.let{moneyAmount(it,unit)}.orEmpty()
        var expense by remember{mutableStateOf(rawExpense)}
        val cents=if(expense==rawExpense)s.cost else moneyMinor(expense,unit)
        val requiresElapsed=s.arrivalTimezoneId!=null && name==s.title && !alt
        val timed=(!requiresElapsed || keepWindow && time.isBlank() && s.travelWindow!=null ||
            time.isNotBlank() && minutes.toIntOrNull() in 1..1440) &&
            (alt || (s.dateShift ?: 0)==0 || time.isNotBlank())
        AiSheet(onDismissRequest={editing=null},title={Head("编辑地点")},text={Column(Modifier.verticalScroll(rememberScrollState())){
            AiField(name,"名称"){name=it}
            Gap()
            AiField(time,"开始时间  HH:mm"){time=it}
            Gap()
            s.travelWindow?.let{window->
                Caption(window.display(d.date!=null))
                if(name!=s.title || alt)Caption("改名或改为备选后将移除建议时段。")
                else AiDraftChoice(keepWindow,"保留选车参考，已有票面可取消"){keepWindow=it}
            }
            AiField(minutes,if(s.type in setOf(ItemType.TRANSPORT,ItemType.TRANSIT))"实际车程分钟" else "停留分钟",
                keyboard=KeyboardType.Number){minutes=it}
            Gap()
            AiField(leg,"路程分钟",keyboard=KeyboardType.Number){leg=it}
            Gap()
            AiField(expense,"同行总费用（$unit）",keyboard=KeyboardType.Decimal){expense=it}
            if(expense.isNotBlank() && cents==null)Caption(
                if(runCatching{minorUnitDigits(unit)}.getOrNull()==0)"$unit 只能填写整数金额"
                else "请用十进制金额，最多可准确记录两位小数。更精确的报价可记在备注里。",C.error)
            if(cents!=null && cents !in 0..1_000_000_000_000L)Caption("请核对金额，应为非负且不超过 100 亿 $unit",C.error)
            s.priceNote?.let{Caption(it)}
            val zone=s.timezoneId ?: d.timezoneId ?: draft.timezone
            if((s.dateShift ?: 0)!=0)Caption(localDayPrefix(s.dateShift?.toLong() ?: 0,d.date?.let(LocalDate::parse))+"按当地日期安排")
            Caption(if(s.arrivalTimezoneId!=null)
                if(keepWindow && time.isBlank())"抵达目标用 ${s.arrivalTimezoneId} 当地时间，选定班次后才计算实际抵达。"
                else "出发按 $zone 当地时刻，分钟填实际历时。抵达按 ${s.arrivalTimezoneId} 换算。"
                else "时间按 $zone 当地时刻填写")
            if(requiresElapsed && !timed)Caption("请填写票面出发时刻和实际车程分钟。"+
                if(s.travelWindow!=null && (s.dateShift ?: 0)==0)"班次未定时可清空时刻并保留选车参考。" else "",C.error)
            Gap()
            if(!s.locked)AiDraftChoice(alt,"放进备选，不占用行程时间"){alt=it}
            AiField(notes,"资料与建议",lines=2){notes=it}
        }},confirmButton={Action("完成",filled=true,enabled=timed && (!s.locked||time.isNotBlank()) && (expense.isBlank() || cents!=null && cents in 0..1000000000000L) && (leg.isBlank() || leg.toIntOrNull() in 0..1440) && (minutes.isBlank() || minutes.toIntOrNull() in 0..1440) && safeText(notes) && name.isNotBlank() && safeText(name) && (time.isBlank() || runCatching {LocalTime.parse(time)}.isSuccess)){
            val items=d.items.toMutableList()
            val base=if(name==s.title) s else s.copy(
                subtype=null,address=null,boarding=null,dropoff=null,service=null,arrivalTimezoneId=null,placeHints=emptyList(),atlasPoint=null,
                bookingNote=null,entranceNote=null,arrivalHint=null,travelWindow=null,evidence=emptyList(),pendingPlace=false,
                lastEntry=null,closingTime=null,priceNote=null,openingHoursRaw=null,gate=null,extraMinutes=null)
            val unchanged=!alt && time==s.startTime.orEmpty() && minutes.toIntOrNull()==s.durationMinutes
            items[k.second]=base.copy(title=name,alternative=alt,approach=leg.toIntOrNull(),cost=cents,notes=notes,durationMinutes=minutes.toIntOrNull(),startTime=time.ifBlank {null},
                dateShift=s.dateShift.takeUnless{alt},arrivalTimezoneId=base.arrivalTimezoneId.takeUnless{alt},
                travelWindow=base.travelWindow.takeIf{keepWindow && !alt},
                endTime=s.endTime.takeIf{unchanged},currency=s.currency ?: unit.takeIf{cents!=null},
                guidance=if(unchanged && name==s.title)s.guidance else emptyList())
            vm.studio.keepDraft(draft.copy(days=draft.days.toMutableList().apply{set(k.first,d.copy(items=items))}))
            editing=null
        }},dismissButton={Action("取消"){editing=null}})
    }
}
