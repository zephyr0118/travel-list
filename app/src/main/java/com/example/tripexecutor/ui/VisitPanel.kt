package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*

@Composable internal fun currentVisit(
    vm: MainViewModel, b: Book, item: ItemEntity, job: CloudJob? = null, dayPanel:Boolean=false,
): SiteReading? {
    if (!remember(item) { item.visitable() }) return null
    val city = item.city ?: b.day(item.dayId)?.primaryCity
    val index = visitorIndex()
    val walk = if (job == null) vm.cloud.resources.site(b.trip.id,item)
        else vm.cloud.resources.station(job,b,item)?.walk
    return remember(item,city,index,walk,b,dayPanel) {
        val sub=if (walk==null && index!=null && (' ' in item.title || '·' in item.title))
            item.dayId?.let { index.subTour(item,city,b.on(it)) } else null
        sub ?: item.siteReading(city,index,walk)?.takeIf {
            it.choices.isNotEmpty() || it.walk != null || it.doors != null || it.intro != null ||
                it.notes!=null || dayPanel && it.venue!=null
        }
    }
}

private class VisitPage(val row: ItemEntity, val reading: SiteReading, val book:Book,
    val pictures:@Composable ()->List<Photo>) {
    val title get()=reading.parentName ?: row.title
}

@Composable private fun VisitLink(
    tag: String, title: String, hint: String, compact: Boolean = false, show: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clip(Curve).testTag(tag)
        .clickable(role=Role.Button,onClick=show).heightIn(min=48.dp)
        .padding(vertical=if (compact) 4.dp else 11.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title,fontWeight=FontWeight.SemiBold,color=if(compact) journeyBlue else coal,
                fontSize=if(compact) 15.sp else 17.sp,lineHeight=23.sp)
            if (hint.isNotBlank()) {
                Gap(3)
                Text(hint,color=muted,fontSize=14.sp,lineHeight=21.sp,
                    maxLines=if (compact) 1 else 2,overflow=TextOverflow.Ellipsis)
            }
        }
        Space(6)
        Icon(Icons.Outlined.ChevronRight,null,Modifier.size(20.dp),tint=muted)
    }
}

@Composable internal fun DayVisits(vm: MainViewModel, job: CloudJob, b: Book, rows: List<ItemEntity>) {
    val pages = mutableListOf<VisitPage>()
    val grouped = mutableSetOf<String>()
    for (row in rows) key(row.id) {
        if (row.id !in grouped) currentVisit(vm,b,row,job,dayPanel=true)?.let {
            val group=it.scheduledIds
            pages += VisitPage(row,it,b) {
                val images=mutableListOf<Photo>()
                for(place in if(group.isEmpty())listOf(row) else rows.filter{p->p.id in group})key(place.id){
                    vm.cloud.resources.preview(job,place,place.city ?: b.day(place.dayId)?.primaryCity)
                        ?.takeIf{photo->photo.specific || photo.uri.isIllustration()}?.let(images::add)
                }
                images.distinctBy{photo->photo.uri}
            }
            grouped.addAll(it.scheduledIds)
        }
    }
    if (pages.isEmpty()) return
    var open by rememberSaveable(job.resultKey,rows.first().dayId) { mutableStateOf(false) }
    val first=pages.first()
    val at=first.reading.headline
    val hint=if (at.isBlank()) pages.joinToString(" · ") { it.title }
        else first.title+" · "+at
    val title=if (pages.all { it.reading.choices.isEmpty() && it.reading.notes==null }) "景点位置" else "逐站怎么玩"
    VisitLink("visit:day",if(pages.size==1) title else title+"  ·  "+pages.size+" 处",hint) { open=true }
    if (open) VisitPanel(pages) { open=false }
}

@Composable internal fun VisitEntrance(s: ItemEntity, visit: SiteReading, book:Book, compact: Boolean = false,
    pictures:List<Photo> = emptyList()) {
    var open by rememberSaveable(s.id,s.title) { mutableStateOf(false) }
    val map = visit.walk!=null || visit.reference?.steps.orEmpty().any { it.point!=null }
    val title = when {
        visit.parentName!=null -> visit.parentName+" · 景点地图"
        visit.choices.isEmpty() && map -> "景点地图"
        visit.choices.isEmpty() && visit.venue!=null -> "现场安排与位置"
        visit.choices.isEmpty() -> "现场安排"
        map -> "怎么玩 · 景点地图"
        else -> "怎么玩"
    }
    val hint = visit.headline.ifEmpty { visit.doors ?: visit.walk?.names?.joinToString(" · ") ?: visit.intro.orEmpty() }
    if(compact)VisitLink("visit:link-"+s.id,title,hint,true) { open=true }
    else {
        val preview=remember(visit,pictures.isEmpty()) {
            if(pictures.isEmpty()) visit.locationMap() else null
        }
        Gap(19)
        SightGroup(Modifier.testTag("visit:link-"+s.id).clip(RoundedCornerShape(25.dp))
            .clickable(role=Role.Button,onClickLabel="查看完整游览顺序和位置"){open=true}){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(visit.parentName ?: if(visit.choices.isEmpty())"现场安排" else "怎么玩",
                    Modifier.weight(1f),color=coal,fontSize=19.sp,lineHeight=28.sp,fontWeight=FontWeight.Medium)
                if(map){
                    Icon(Icons.Outlined.Map,null,Modifier.size(15.dp),tint=muted)
                    Space(4)
                }
                Text(if(map)"景点地图" else "查看详情",fontSize=13.sp,lineHeight=20.sp,color=muted)
                Icon(Icons.Outlined.ChevronRight,null,Modifier.size(17.dp),tint=quiet)
            }
            if(preview!=null && !LocalSightDrawer.current){
                Gap(12)
                VisitMapPreview(preview,visit.focus,tag="visit:overview-"+s.id) { open=true }
            }
            val first=visit.choices.firstOrNull()
            if(hint.isNotBlank()){
                Gap(13)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top){
                    SightMark(first?.name ?: s.title)
                    Space(11)
                    Column(Modifier.weight(1f)){
                        Text(hint,fontSize=15.sp,lineHeight=23.sp,fontWeight=FontWeight.Medium,color=coal)
                        first?.detail?.takeIf{it.isNotBlank() && it!=hint}?.let{
                            Gap(3)
                            Text(it,fontSize=14.sp,lineHeight=22.sp,color=muted,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
    if (open) VisitPanel(listOf(VisitPage(s,visit,book){pictures})) { open=false }
}

@Composable private fun VisitPanel(pages: List<VisitPage>, close: () -> Unit) {
    var focus by rememberSaveable { mutableStateOf(pages.first().row.id) }
    val index = pages.indexOfFirst { it.row.id==focus }.coerceAtLeast(0)
    val page = pages[index]
    val many = pages.size>1
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Box(Modifier.fillMaxSize().background(paper).safeDrawingPadding().testTag("visit:sheet")){
            key(page.row.id) { VisitBody(page,close) {
            if (many) {
                val rail=rememberLazyListState()
                LaunchedEffect(index) {
                    if (rail.layoutInfo.visibleItemsInfo.none { it.index==index && it.offset>=0 &&
                            it.offset+it.size<=rail.layoutInfo.viewportEndOffset }) rail.scrollToItem(index)
                }
                LazyRow(Modifier.fillMaxWidth().testTag("visit:sites").selectableGroup(),state=rail,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(pages,key={ _,p -> p.row.id }) { i,p ->
                        AiTab(p.title,i==index,Modifier.testTag("visit:site-$i").widthIn(max=280.dp)) {
                            focus=p.row.id
                        }
                    }
                }
                Gap(7)
            }
            } }
        }
    }
}

private enum class Layer(val title: String) { PLAN("看点"), PATH("步道"), SERVICE("服务点") }

@Composable private fun VisitPhotos(images:List<Photo>) {
    if(images.isEmpty())return
    var focus by rememberSaveable{mutableStateOf<String?>(null)}
    val index=images.indexOfFirst{it.uri==focus}
    if(index>=0)PhotoViewer(images,index,onPage={focus=it.uri}){focus=null}
    SightGallery(images,focus,"visit"){focus=it.uri}
}

@Composable internal fun SightGallery(images:List<Photo>,focus:String?,group:String,open:(Photo)->Unit){
    if(images.isEmpty())return
    val state=rememberLazyListState()
    LaunchedEffect(focus,images){
        val index=images.indexOfFirst {it.uri==focus}
        if(index>=0 && state.layoutInfo.visibleItemsInfo.none{
                it.index==index && it.offset>=0 && it.offset+it.size<=state.layoutInfo.viewportEndOffset
            }) state.scrollToItem(index)
    }
    val tag=if(group=="guide") "guide-" else "visit:"
    BoxWithConstraints(Modifier.fillMaxWidth().testTag(tag+"photos")){
        val room=maxWidth
        val hasMany=images.size>1
        val height=if(hasMany)(room*.47f).coerceIn(126.dp,204.dp) else (room*.45f).coerceIn(128.dp,208.dp)
        LazyRow(Modifier.fillMaxWidth(),state=state,horizontalArrangement=Arrangement.spacedBy(7.dp),
            verticalAlignment=Alignment.CenterVertically){
            itemsIndexed(images,key={_,photo->photo.uri}){i,p->
                val ratio=if(p.width>0 && p.height>0)(p.width.toFloat()/p.height).coerceIn(.30f,4f) else 1.42f
                val crop=p.shareCredit!=null || p.uri.isIllustration() || p.uri.startsWith("asset://")
                val w=if(!hasMany && crop && ratio>1.15f)room
                    else (height*ratio).coerceAtMost(if(hasMany)room*.76f else room)
                val h=if(crop)height else (w/ratio).coerceAtMost(height)
                Box(Modifier.clip(RoundedCornerShape(20.dp)).testTag(tag+"photo-"+i).clickable(role=Role.Button,
                    onClickLabel="查看第 "+(i+1)+" 张照片与来源"){open(p)}){
                    RealImage(p.uri,p.label,Modifier.size(w,h),large=true,
                        scale=if(crop)ContentScale.Crop else ContentScale.Fit)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun VisitFacts(page:VisitPage,count:Int) {
    val row=page.row
    val group=page.reading.scheduledIds.size>1
    val time=if(group)page.reading.choices.firstOrNull()?.time else row.startLocalTime
    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),
        verticalArrangement=Arrangement.spacedBy(5.dp)){
        if(count>0)SightPill("$count 处看点",true)
        if(!time.isNullOrBlank())SightPill(time.take(5)+if(group)" 开始" else " 抵达")
        if(!group)row.durationMinutes?.takeIf{it>0}?.let{SightPill(roadMinutes(it.toLong()))}
    }
    Gap(9)
}

@Composable private fun VisitBody(page: VisitPage,close:()->Unit,tabs:@Composable ()->Unit) {
    val s=page.row
    val v=page.reading
    val ctx=LocalContext.current
    val optional=v.choices.any { it.optional } && v.choices.any { !it.optional }
    var shorter by rememberSaveable { mutableStateOf(false) }
    val eligible=v.choices.size>=2 && v.scheduledIds.size<=1
    val stopKeys=remember(s,v){v.stopKeys(s)}
    val prefs=remember(ctx){ctx.getSharedPreferences("visit_progress_90",0)}
    val progressKey=remember(s){listOf(s.tripId,s.id).joinToString("/").encodeToByteArray().fingerprint()}
    val persistent=s.tripId!="preview"
    var completed by remember(progressKey){mutableStateOf(
        if(persistent)prefs.getStringSet(progressKey,emptySet()).orEmpty().toSet() else emptySet())}
    val done=stopKeys.indices.filterTo(mutableSetOf()){stopKeys[it] in completed}
    var timing by rememberSaveable{mutableStateOf(false)}
    var limit by rememberSaveable(s.id,stopKeys,stateSaver=androidx.compose.runtime.saveable.listSaver<VisitLimit?,Any>(
        save={l->if(l==null)emptyList() else listOf(l.budget,l.reserve ?: 0,l.door,l.pace.name,l.began)+l.chosen},
        restore={if(it.isEmpty())null else VisitLimit(it[0] as Int,(it[1] as Int).takeIf{n->n>0},it[2] as String,
            VisitPace.valueOf(it[3] as String),it[4] as Long,it.drop(5).filterIsInstance<String>())})){mutableStateOf(null)}
    val now=if(timing || limit!=null)visitTick() else 0L
    val timed=limit?.takeIf{stopKeys.containsAll(it.chosen)}?.let{l->
        v.tripWindow(l.minutes(now,page.book.visitLimit(s,now)),l.reserve,l.door,l.pace,done,s.durationMinutes,
            stopKeys.indices.filterTo(mutableSetOf()){stopKeys[it] in l.chosen})
    }
    val brief=optional && shorter && timed==null
    val indexes=timed?.indexes ?: v.choices.indices.filterNot{brief && v.choices[it].optional}
    val order=indexes.map{v.choices[it]}
    val plan=remember(v,brief,indexes){v.locationMap(brief)?.let{if(timed!=null)it.forWindow(indexes) else it}}
    val path=remember(v,plan) { v.walk?.takeIf { it.measured && plan?.measured!=true }?.routeMap(v.reference?.map) }
    val services=remember(v) { v.services() }
    val maps=listOfNotNull(plan?.let { Layer.PLAN to it },path?.let { Layer.PATH to it },
        services?.let { Layer.SERVICE to it })
    var layer by rememberSaveable { mutableStateOf(Layer.PLAN) }
    val parentFocus=LocalSightFocus.current
    var chosen by rememberSaveable {
        mutableIntStateOf(plan?.indexOfPoint(parentFocus?.marker) ?: v.focus.coerceAtLeast(0))
    }
    var planChoice by rememberSaveable { mutableIntStateOf(chosen) }
    var full by rememberSaveable { mutableStateOf(false) }
    val current=maps.firstOrNull { it.first==layer } ?: maps.firstOrNull()
    val data=current?.second
    val showingPlan=current==null || current.first==Layer.PLAN || plan==null
    val scroll=rememberScrollState()
    if(timing)VisitTimeSheet(s,page.book,v,limit,done,now,{timing=false}){value->
        val focus=plan?.markers?.getOrNull(chosen)
        val selected=value?.let{v.tripWindow(it.minutes(now,page.book.visitLimit(s,now)),it.reserve,it.door,it.pace,done,s.durationMinutes)}
        val original=v.locationMap()
        val target=if(selected==null)original else original?.forWindow(selected.indexes)
        chosen=target?.indexOfPoint(focus) ?: 0
        planChoice=chosen
        layer=Layer.PLAN
        shorter=false
        limit=value
        timing=false
    }
    if (data!=null && full) FullVisitMap(page.title,data,chosen,{chosen=it}) {
        if(current.first==Layer.PLAN && parentFocus!=null)
            data.markers.getOrNull(chosen)?.let(parentFocus.select)
        full=false
    }
    SightDrawer(page.title,close,data,chosen,"visit",open={chosen=it;full=true}) {
    Column(Modifier.fillMaxSize().padding(horizontal=22.dp)){
        tabs()
        Column(Modifier.fillMaxWidth().weight(1f).testTag("visit:body").verticalScroll(scroll)
            .padding(top=3.dp,bottom=24.dp)) {
        if(timed==null)VisitFacts(page,order.size)
        if(eligible){
            Row(Modifier.fillMaxWidth().clip(Curve).testTag("visit:time")
                .clickable(role=Role.Button){timing=true}.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Outlined.Schedule,null,Modifier.size(18.dp),journeyBlue)
                Space(8)
                Text(timed?.let{"剩 "+it.budget+" 分钟 · "+it.summary} ?: "按剩余时间走",
                    Modifier.weight(1f),color=journeyBlue,fontSize=15.sp,lineHeight=22.sp,fontWeight=FontWeight.Medium)
                Icon(Icons.Outlined.ChevronRight,null,Modifier.size(18.dp),muted)
            }
            if(timed!=null){
                Caption(timed.breakdown)
                val door=limit?.door.orEmpty()
                if(door.isNotBlank())Caption("从"+door+"离开"+if(door!=s.visitNotes()?.leave)" · 重新核对下一段" else "",Ink)
                if(timed.usable && timed.walking==null)Caption("步行和排队另计，通行以现场为准。")
                if(completed.isNotEmpty())Action("已看 "+done.size+" 处 · 查看全部"){limit=null;chosen=0;layer=Layer.PLAN}
            }
        }
        if(timed==null){
            v.intro?.takeUnless{it==v.headline}?.let { ArticleParagraph(it,s.id+"-visit-intro",3); Gap(10) }
            VisitPhotos(page.pictures())
        }
        if (data!=null && maps.size>1) {
            Gap(8)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
                horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                for ((mode,_) in maps) {
                    AiTab(mode.title,current.first==mode,Modifier.testTag("visit:layer-"+mode.name)) {
                        if (mode!=current.first) {
                            if(current.first==Layer.PLAN)planChoice=chosen
                            layer=mode
                            chosen=if(mode==Layer.PLAN)planChoice else 0
                        }
                    }
                }
            }
        }
        if (current!=null && current.first!=Layer.PLAN && data!=null) {
            Gap(12)
            SightGroup {
            SightHeading(if (data.measured) "步道分段" else "服务点位置")
            Gap(2)
            data.markers.forEachIndexed { i,pin ->
                VisitStep(VisitRead(pin.name,pin.detail),i,{
                    chosen=i
                    full=true
                },"node",numbered=pin.number!=null,active=i==chosen)
            }
            }
        }
        if (showingPlan && order.isNotEmpty()) {
            Gap(18)
            SightGroup(Modifier.testTag("visit:order")){
            Row(Modifier.fillMaxWidth().heightIn(min=32.dp),verticalAlignment=Alignment.CenterVertically) {
                SightHeading(v.label,Modifier.weight(1f))
                if (optional && timed==null) {
                    Space(6)
                    Text(if (brief) "全部看点" else "只看重点",Modifier.testTag("visit:short")
                        .clickable(role=Role.Button) {
                            val point=plan?.markers?.getOrNull(chosen)
                            shorter=!shorter
                            layer=Layer.PLAN
                            chosen=v.locationMap(shorter)?.indexOfPoint(point) ?: 0
                        }
                        .heightIn(min=48.dp).padding(vertical=13.dp),color=journeyBlue,fontSize=14.sp,lineHeight=21.sp)
                }
            }
            Gap(5)
            order.forEachIndexed { index, step ->
                val marker = plan?.markers?.indexOfFirst { it.number==index+1 } ?: -1
                VisitStep(step,index,if (marker<0) null else ({
                    layer=Layer.PLAN
                    chosen=marker
                    full=true
                }),last=index==order.lastIndex,active=marker>=0 && marker==chosen,
                    complete=if(eligible)indexes[index] in done else null,
                    toggle={
                        val key=stopKeys[indexes[index]]
                        completed=if(key in completed)completed-key else (completed+key).intersect(stopKeys.toSet())
                        if(persistent)prefs.edit().putStringSet(progressKey,completed).apply()
                        if(timed!=null){chosen=index.coerceAtMost((order.size-2).coerceAtLeast(0));planChoice=chosen}
                    })
            }
            }
        }
        if(data!=null || v.doors!=null) {
            Gap(18)
            SightGroup {
                SightHeading("实用信息")
                Gap(7)
                v.doors?.let{SightFact(Icons.Outlined.Place,"出入口",it)}
                if(data!=null)SightFact(Icons.Outlined.Map,"地图与位置",when {
                    data.facilities -> "服务点位置 · 开放情况以现场为准"
                    data.venueOnly -> "仅标出行程位置 · 请现场核对入口"
                    data.measured -> "已核步道 · "+data.estimate+"，不含游览"
                    else -> "按序号对照看点，通行请以现场标识为准"
                }){full=true}
            }
        }
        if (showingPlan && v.shorter!=null) {
            Gap(14)
            Row(Modifier.fillMaxWidth().clip(Curve).background(chalk).padding(13.dp)){
                Icon(Icons.Outlined.Schedule,null,Modifier.padding(top=2.dp).size(18.dp),tint=muted)
                Space(9)
                Column{
                    Text("时间紧的话",fontWeight=FontWeight.Medium,color=coal,fontSize=15.sp)
                    Gap(4)
                    Text(v.shorter,fontSize=14.sp,lineHeight=22.sp,color=muted)
                }
            }
        }
        if (showingPlan && v.sourceSteps.isNotEmpty()) {
            var more by rememberSaveable { mutableStateOf(false) }
            Menu("更多看点",if(more) "收起" else v.sourceSteps.take(3).joinToString(" · ") { it.name }) { more=!more }
            if (more) v.sourceSteps.forEachIndexed { i,step ->
                val known=v.reference?.steps?.singleOrNull { it.name==step.name }
                val marker=plan?.markers?.indexOfFirst { it.name==step.name || known?.named(it.name)==true } ?: -1
                VisitStep(step,i,if (marker<0) null else ({
                    layer=Layer.PLAN
                    chosen=marker
                    full=true
                }),"extra",numbered=false)
            }
        }
        val walk=v.walk
        if (walk!=null) {
            val notices=buildList {
                if (walk.avoidsSteps) add(STEPS_HIGHLIGHT)
                if (walk.reason.isNotBlank()) add(walk.reason)
                walk.mobility.forEachIndexed { i,info ->
                    if (info!=null) add(walk.names[i]+" · "+info+"。"+POINT_ACCESS_NOTE)
                }
            }
            if (notices.isNotEmpty()) {
                Gap(12)
                ArticleParagraph(notices.distinct().joinToString("\n"),s.id+"-access",3)
            }
        }
        if (showingPlan && !v.notes.isNullOrBlank() && v.notes!=v.intro && v.notes!=v.headline) {
            Gap(18)
            SightGroup {
                SightHeading(if (order.isEmpty()) "现场安排" else "原行程备注")
                Gap(7)
                ArticleParagraph(v.notes,s.id+"-visit",if(order.isEmpty()) 8 else 3)
            }
        }
        Gap(15)
        v.guide?.let { guide ->
            if (guide.reason.isNotBlank() && guide.reason!=walk?.reason) Caption(guide.reason)
            val source=guide.source.takeUnless { it.isBlank() || it.contains("OpenStreetMap",true) }
                ?: publicSourceHost(guide.url).orEmpty()
            Menu("查看导览原文",source+(guide.reviewed?.let { " · $it 核对" }.orEmpty())) { ctx.openSource(guide.url) }
        }
        val ref=v.reference
        if (ref!=null && ref.url!=v.guide?.url) Menu("景点介绍",ref.source) { ctx.openSource(ref.url) }
        ref?.mapUrl?.takeUnless { it==ref.url || it==v.guide?.url }?.let { url ->
            Menu("查看导览图",ref.source) { ctx.openSource(url) }
        }
        walk?.references?.filter { it.url !in listOf(ref?.url,ref?.mapUrl,v.guide?.url) }?.forEach { link ->
            Menu(link.title,publicSourceHost(link.url).orEmpty()) { ctx.openSource(link.url) }
        }
        Gap(8)
        }
    }
    }
}

@Composable private fun VisitStep(step: VisitRead,index: Int,open: (() -> Unit)?,tag: String="step",
    numbered:Boolean=true,last:Boolean=true,active:Boolean=false,
    complete:Boolean?=null,toggle:()->Unit={}) {
    val link=if (open==null) Modifier else Modifier.clickable(role=Role.Button,
        onClickLabel="在地图上查看"+step.name,onClick=open)
    Row(Modifier.fillMaxWidth().testTag("visit:$tag-$index").clip(Curve).then(link)
        .semantics{if (active)stateDescription="地图当前看点"}
        .heightIn(min=48.dp).padding(top=13.dp,bottom=if(last)5.dp else 11.dp)) {
        SightMark(step.name)
        Space(12)
        Column(Modifier.weight(1f)) {
            val prefix=if(numbered)"${index+1}. " else ""
            Text(prefix+step.name,fontSize=16.sp,lineHeight=23.sp,
                fontWeight=FontWeight.Medium,color=coal)
            if (step.detail.isNotBlank()) {
                Gap(3)
                Text(step.detail,fontSize=14.sp,lineHeight=23.sp,color=Ink)
            }
            val label=listOfNotNull(step.time,if(step.optional)"时间够再去" else null).joinToString(" · ")
            if(label.isNotBlank()){Gap(7);SightPill(label)}
            if(complete!=null){
                Row(Modifier.testTag("visit:done-"+index).clip(Curve).clickable(
                    role=Role.Button,onClickLabel=if(complete)"撤销看过"+step.name else "标记看过"+step.name,
                    onClick=toggle).heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                    Icon(if(complete)Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                        null,Modifier.size(17.dp),if(complete)journeyBlue else muted)
                    Space(6)
                    Text(if(complete)"已看过" else "标为看过",fontSize=14.sp,color=if(complete)journeyBlue else muted)
                    Space(12)
                }
            }
        }
        if (open!=null) {
            Space(6)
            Icon(if(active)Icons.Outlined.Place else Icons.Outlined.ChevronRight,null,
                Modifier.padding(top=3.dp).size(17.dp),tint=if(active)journeyBlue else quiet)
        }
    }
}
