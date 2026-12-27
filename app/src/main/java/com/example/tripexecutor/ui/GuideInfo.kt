package com.example.tripexecutor.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import java.time.*
import kotlinx.coroutines.*

@Composable internal fun GuideLead(s:ItemEntity,city:String?,lead:String?) {
    val model=remember(s){s.stationView(null)}
    val tags=listOfNotNull(model.category,city?.takeIf(String::isNotBlank),
        model.status, s.priceNote, s.durationMinutes?.let { shortMinutes(it.toLong()) },
        "AI 建议".takeIf{s.isAiSuggestion()}).distinct()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start=4.dp,end=4.dp,top=2.dp,bottom=4.dp),
        horizontalArrangement=Arrangement.spacedBy(4.dp)){
        tags.forEachIndexed { index,label ->
            val highlight=index==0 && paper==Color.White
            Text(label,Modifier.widthIn(max=224.dp).background(if(highlight)Color(0xfffff7ea) else if(paper==Color.White)Color(0xfff5f5f5) else Tint,
                RoundedCornerShape(4.dp)).padding(horizontal=6.dp,vertical=3.dp),
                color=if(highlight)Color(0xffc77507) else Sub,fontSize=10.sp,lineHeight=14.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
    if(!lead.isNullOrBlank()){
        var expanded by rememberSaveable(s.id){mutableStateOf(false)}
        var clipped by remember(lead){mutableStateOf(false)}
        Text(lead,Modifier.fillMaxWidth().padding(start=4.dp,end=4.dp,top=9.dp),
            color=Ink,fontSize=14.sp,lineHeight=24.sp,maxLines=if(expanded)Int.MAX_VALUE else 4,
            overflow=TextOverflow.Ellipsis,onTextLayout={if(!expanded)clipped=it.hasVisualOverflow})
        if(clipped)Text(if(expanded)"收起介绍" else "展开介绍",Modifier.clickable{expanded=!expanded}
            .padding(horizontal=4.dp,vertical=8.dp),color=Blue,fontSize=13.sp)
    }
}

@Composable internal fun Practical(vm:MainViewModel,b:Book,s:ItemEntity) {
    val model=remember(s,b){s.stationView(null,day=b.day(s.dayId),defaultZoneId=b.trip.defaultTimezoneId)}
    val connection=b.connectionTo(s,vm.journeyClock.instant())
    val clock by produceState(vm.journeyClock.instant(),s.id) {
        while(true){delay(30000);value=vm.journeyClock.instant()}
    }
    val facts=buildList<Pair<String,String>> {
        val zone=s.timezoneId ?: b.day(s.dayId)?.timezoneId
        val date=b.day(s.dayId)?.tabName()
        listOfNotNull(date,model.clock,zone?.takeUnless{it==b.trip.defaultTimezoneId})
            .joinToString("  ").takeIf(String::isNotBlank)?.let{add("计划" to it)}
        if(model.face==StopFace.TICKET) {
            model.origin?.let{add("出发" to it)}
            model.destination?.let{add("抵达" to it)}
            s.service?.let{add("班次" to it+if(s.purchased==true)" · 已购" else " · 以实际票面为准")}
            connection?.let{add("最晚动身" to "${it.leave.toLocalTime()}  路上 ${s.approach} 分，进站 ${s.gate} 分，缓冲 ${s.extraMinutes ?: 0} 分")}
        }
        s.boardingLabel(b.day(s.dayId))?.let{add("选班" to it)}
        s.address?.takeIf{it.isNotBlank() && it!=s.title}?.let{add("地址" to it)}
        s.entranceNote?.let { add("入口" to it) }
        s.openingHoursRaw?.let { add("开放" to it) }
        s.bookingNote?.let { add("预约" to it) }
        model.limit?.let{add("时限" to it)}
        s.priceNote?.let{add("费用" to it)}
        if(s.type==ItemType.HOTEL)s.nights?.takeIf{it>0}?.let{add("住宿" to "计划 $it 晚")}
        s.departureTask()?.let {add("离开前" to it.time+"  "+it.action)}
    }
    Column(Modifier.fillMaxWidth().border(.75.dp,C.outlineVariant,RoundedCornerShape(28.dp))
        .padding(horizontal=20.dp,vertical=14.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("实用信息",Modifier.weight(1f),fontSize=18.sp,lineHeight=24.sp,fontWeight=FontWeight.Medium,color=coal)
            IconButton(onClick={vm.edit("stop",s.id)}) {Icon(Icons.Outlined.Edit,"调整时间和资料",Modifier.size(18.dp),Sub)}
        }
        facts.forEach{(label,value)->
            Row(Modifier.padding(vertical=4.dp)) {
                Text(label,Modifier.width(65.dp),fontSize=13.sp,color=Sub,lineHeight=21.sp)
                Text(value,Modifier.weight(1f),fontSize=14.sp,color=Ink,lineHeight=21.sp)
            }
        }
        val start=b.at(s)
        if(start!=null && s.durationMinutes!=null && start.toInstant()<=clock) {
            val left=Duration.between(clock,start.plusMinutes(s.durationMinutes.toLong()).toInstant()).toMinutes()
            if(left>=0)Caption("距计划离开还有 $left 分钟",Blue)
        }
        if(facts.isEmpty())Caption("暂未安排具体时间或地址")
        if(s.priceNote!=null || s.openingHoursRaw!=null || s.lastEntry!=null || s.closingTime!=null || s.bookingNote!=null || s.entranceNote!=null) {
            Gap(6)
            Caption("以上为行程记录，请以出行日公告为准")
        }
        if(s.editedSteps!=null && s.isAiSuggestion())Caption("分时步骤为 AI 建议",Blue)
        SourceSheet(b,s,clock.toEpochMilli())
    }
}

@Composable internal fun PlaceEvidence(vm:MainViewModel,b:Book,s:ItemEntity,city:String?,key:String?,
    checking:Boolean,photos:Int,revision:Long,refresh:()->Unit) {
    val ctx=vm.context
    val indexed by CityAtlas.indexed.collectAsState()
    val locationTick by PublicData.choiceRevisionTick.collectAsState()
    val facts=key(s,city){
        produceState<PlaceDiagnostics?>(null,s,revision,city,indexed,locationTick) {
            value=withContext(Dispatchers.Default){s.placeDiagnostics(ctx,city)}
        }.value
    }
    val saved=remember(s,revision,city,locationTick){PublicData.choice(ctx,s,city)}
    val enabled=ctx.publicInfoEnabled()
    val options=facts?.candidates.orEmpty()
    var expanded by rememberSaveable(s.id){mutableStateOf(false)}
    val evidence=remember(key,revision){PublicData.cached(ctx,key)}
    val action=rememberCoroutineScope()
    var saving by remember{mutableStateOf(false)}
    fun select(option:PlaceOption?) {
        if(saving)return
        saving=true
        action.launch {
            try{
                val ok=withContext(Dispatchers.IO){PublicData.choose(ctx,s,city,option)}
                vm.report(if(!ok)"地点资料已变化，请重新选择" else if(option==null)"已恢复自动匹配" else "已选用此地点，原行程内容保留")
            }finally{saving=false}
        }
    }
    val caption=when {
        saved!=null -> "手动选择 · "+saved.name
        checking -> "正在核对公开资料"
        options.size>1 -> "有 ${options.size} 个候选地点"
        facts!=null -> facts.summary()
        options.size==1 -> options.first().name+" · "+options.first().source
        evidence!=null -> "已取得地点资料"
        key==null -> "查看地址和定位方式"
        !enabled -> "公开资料检索已关闭"
        else -> PublicData.status(ctx,key) ?: "暂无核实资料"
    }
    val compare=options.size>1
    Menu(when {expanded->"收起地点依据";compare->"比较位置与前后站";else->"查看地点依据"},
        caption,Icons.Outlined.Place){expanded=!expanded}
    if(!expanded)return
    val distances=key(b,s,options,locationTick,indexed){
        produceState<Map<String,ConnectionHint>>(emptyMap()){
            if(compare && indexed)value=try{
                b.choiceConnections(ctx,s,options)
            } catch(cancel:CancellationException){throw cancel}
              catch(_:Exception){emptyMap()}
        }.value
    }
    if(enabled)PublicSourceStatus(placesOnly=true)
    if(facts!=null) {
        val checked=facts.checked.takeIf{it>0}?.let{Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate()}
        Caption(listOfNotNull(facts.location.label,facts.entrance.label.takeUnless { facts.entrance==PlaceIssue.NOT_CHECKED },
            checked?.let{"核对于 $it"}).distinct().joinToString(" · "))
        if(facts.media!=PlaceIssue.NOT_CHECKED)Caption("实景图 · "+facts.media.label)
    }
    if(photos>0)Caption("图集共 $photos 张，点开照片底部可看署名及许可")
    if(distances.isNotEmpty()){
        Gap(8)
        Caption("仅在本机比较相邻站。步行距离按离线路网计算，直线距离只作方位参考。")
    }
    options.forEach{opt->
        val chosen=opt.id==saved?.id
        val role=when(opt.role){
            PlaceRole.ENTRANCE->"入口"
            PlaceRole.EXIT->"出口"
            PlaceRole.VISITOR->"游客中心"
            PlaceRole.AREA->"片区"
            PlaceRole.TICKET->"售票"
            PlaceRole.BRANCH->"分店"
            PlaceRole.PEAK->"山顶"
            PlaceRole.STATION->"站点"
            PlaceRole.STREET->"街道"
            else->"地点中心"
        }
        Column(Modifier.fillMaxWidth().padding(top=10.dp).background(chalk,RoundedCornerShape(16.dp)).padding(14.dp)){
            Text(opt.name,fontWeight=FontWeight.Medium,fontSize=15.sp,color=coal)
            Caption(listOf(opt.area,role,opt.source).filter{it.isNotBlank()}.joinToString(" · "))
            distances[opt.id]?.let { hint->
                Gap(6)
                Caption(hint.label(),Blue)
                hint.caution()?.let { Caption(it) }
            }
            Caption("%.5f, %.5f".format(java.util.Locale.ROOT,opt.lat,opt.lon))
            Strip{
                if(opt.reference.startsWith("https://"))Action("查看来源"){ctx.openSource(opt.reference)}
                if(!chosen)Action("选用该位置",enabled=!saving){select(opt)} else Caption("当前选用",Blue)
            }
        }
    }
    if(saved!=null)Action("恢复自动匹配",enabled=!saving){select(null)}
    if(evidence!=null) {
        val url=evidence.reference.ifBlank{"https://www.wikidata.org/wiki/"+evidence.entity}
        Action("地点原始资料",Icons.Outlined.OpenInNew){ctx.openSource(url)}
    }
    Strip{
        if(key!=null && enabled)Action("重新核对",Icons.Outlined.Refresh,enabled=!checking){refresh()}
        Action("修正地址",Icons.Outlined.EditLocation){vm.edit("stop",s.id)}
    }
}
