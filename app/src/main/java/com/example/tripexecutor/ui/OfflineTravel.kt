package com.example.tripexecutor.ui

import android.content.Intent
import android.provider.ContactsContract
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import java.time.*
import java.util.Locale

private fun Long.offlineSize()=when{
    this<=0L->"0 KB"
    this<1048576L->((this+1023)/1024).toString()+" KB"
    else->String.format(Locale.ROOT,"%.1f MB",this/1048576.0)
}
private fun ItemEntity.offlineAddress():String {
    val note=visitNotes()
    val reference=stationAddress()
    return listOfNotNull(localName?.takeIf{it!=title},boarding,
        if(reference!=null)"站址 "+reference.address else address,
        note?.enter?.let{(if(note.enterReference)"入口参考 " else "入口 ")+it}
            ?: if(cloudBuildingAnchor())"楼内位置请现场核对" else entranceNote,
        note?.leave?.let{(if(note.leaveReference)"出口参考 " else "出口 ")+it})
        .filter{it.isNotBlank()}.distinct().joinToString(" · ")
}

@Composable private fun OfflineStop(vm:MainViewModel,tag:String,s:ItemEntity,body:String){
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button){vm.locate(s,"详情")}.padding(vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){
            val bags=s.bagStep()
            val task=when{
                s.packingForLater()->"整理行李"
                s.type==ItemType.HOTEL && "退房" in s.notes.orEmpty() && bags==BagStep.DROP->"退房寄存"
                bags!=null->bags.short
                s.stayDeadline() || s.type==ItemType.HOTEL && "退房" in s.notes.orEmpty()->"退房"
                s.type==ItemType.FOOD->if("早茶" in s.notes.orEmpty())"早茶" else "用餐"
                s.purchased==true->"已购"
                else->null
            }
            StatusCaption(listOfNotNull(tag,s.startLocalTime,task,s.service).joinToString("  ·  "))
            Gap(3)
            Head(s.title,17)
            val address=s.offlineAddress()
            if(address.isNotBlank())StatusCaption(address)
            if(body.isNotBlank()){Gap(4);StatusCaption(body,Ink)}
        }
        Icon(Icons.Rounded.ChevronRight,"查看详情",Modifier.size(18.dp),Sub)
    }
}

@Composable internal fun OfflineTravel(vm:MainViewModel,book:Book){
    val ctx=vm.context
    val trip=book.trip.id
    val resources=vm.cloud.resources
    val b=resources.timed(book)
    val days=b.days.sortedBy{it.dayIndex}
    if(days.isEmpty()){
        Sheet{Head("还没有安排日期");StatusCaption("安排好日程后，这里会显示可离线使用的资料。")}
        return
    }
    val now by produceState(vm.journeyClock.instant(),trip){
        while(true){delay(30_000);value=vm.journeyClock.instant()}
    }
    fun zone(d:DayEntity)=runCatching{ZoneId.of(d.timezoneId ?: b.trip.defaultTimezoneId)}.getOrDefault(ZoneId.systemDefault())
    var selected by rememberSaveable(trip){mutableStateOf<String?>(null)}
    val d=days.firstOrNull{it.id==selected} ?: days.firstOrNull{it.date==now.atZone(zone(it)).toLocalDate().toString()}
        ?: b.day(vm.dayId) ?: b.day(b.current?.dayId) ?: days.first()
    val zone=zone(d)
    val brief=remember(b,d,now){b.offlineDay(d,now)}
    val updates by OfflinePins.changes.collectAsState()
    val paused=remember(trip,updates){OfflinePins.picturesPaused(ctx,trip)}
    val available=resources.offlineCatalogue(trip)
    val refreshing=available.keys.any{resources.loading[it.key]==true}
    val space by produceState<Pair<Map<String,OfflinePin>,OfflineMedia>?>(null,b,d,available,refreshing,updates){
        value=null
        value=withContext(Dispatchers.IO){
            OfflinePins.saved(ctx,trip,days.map{it.id}) to b.offlineMedia(ctx,d,available)
        }
    }
    val pins=space?.first.orEmpty()
    val saved=pins[d.id]
    val media=space?.second
    val scope=rememberCoroutineScope()
    var progress by remember(trip){mutableStateOf<String?>(null)}
    var feedback by remember(d){mutableStateOf("")}
    var release by remember(d){mutableStateOf(false)}
    fun save(target:List<DayEntity>){
        if(progress!=null)return
        if(OfflinePins.picturesPaused(ctx,trip))OfflinePins.pausePictures(ctx,trip,false)
        feedback=""
        progress="正在检查本机资料"
        scope.launch{
            try{feedback=vm.saveOffline(book,target){progress=it}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){feedback="行程与票务仍在本机，图片可稍后继续保存"}
            finally{progress=null}
        }
    }
    val list=rememberLazyListState()
    LaunchedEffect(d.id){list.scrollToItem(0)}
    LazyColumn(Modifier.fillMaxSize().testTag("offline:days"),state=list,
        contentPadding=PaddingValues(start=20.dp,end=20.dp,top=8.dp,bottom=40.dp)){
        item{
            Strip{
                for(day in days)Action("第 "+day.dayIndex+" 天",filled=day.id==d.id){selected=day.id}
            }
            Gap(16)
            StatusCaption(listOfNotNull(d.date,d.primaryCity,
                if(vm.cloud.connected)"按本机记录" else "当前离线").joinToString("  ·  "))
            Gap(5)
            Head("这一天怎么走",23)
            Gap(6)
            if(brief.rows.isEmpty())StatusCaption("当天暂无安排。")
            val first=brief.first
            val next=brief.next
            val last=brief.last
            if(first!=null && first!=last)OfflineStop(vm,
                if(first==brief.rows.firstOrNull())"第一站" else if(first.status==ItemStatus.ACTIVE)"当前站" else "接下来",first,"")
            if(next!=null && next!=last){
                OfflineStop(vm,"下一站",next,brief.nextText(b,zone))
            }
            if(last!=null){
                val advice=brief.ticketClock
                val from=b.departureFor(last)
                val history=b.historicalTicket(last,now)
                val deadline=advice?.latest?.let{
                    "最晚 "+advice.clock(now.atZone(it.zone).toLocalDate())+" 从 "+from?.title+" 动身"+
                        (if(advice.measured)" · 按已核路线" else " · 按计划估算")
                } ?: history?.offlineText(zone) ?: advice?.reason ?: if(last.status==ItemStatus.COMPLETED)"已完成" else "请核对到站时间和接驳"
                val reserves=listOfNotNull(last.gate?.let{"进站预留 "+it+" 分钟"},
                    last.extraMinutes?.takeIf{it>0}?.let{"另留 "+it+" 分钟"}).joinToString(" · ")
                Surface(shape=RoundedCornerShape(20.dp),color=chalk){
                    Box(Modifier.padding(horizontal=14.dp,vertical=4.dp).testTag("offline:last")){
                        OfflineStop(vm,if(last==next)"下一站 · 末次交通" else "末次交通",last,
                            listOf(deadline,reserves).filter{it.isNotEmpty()}.joinToString("\n"))
                    }
                }
            }
            Gap(5)
            DayLoadRow(b,d,now)
            Line()
            Gap(16)
            Head(when{
                saved==null->"已在本机"
                paused || media?.missing?.isNotEmpty()==true->"当天行程已保存"
                else->"当天已保存"
            },18)
            Gap(5)
            StatusCaption("行程、票务和已收录的游览步骤可离线查看。实时路况、余票与在线底图需要联网。")
            if(brief.historical>0)StatusCaption("另有 "+brief.historical+" 段历史路线已过期，未用于倒计时。",C.error)
            if(media!=null){
                val missing=media.missing.size
                StatusCaption(listOfNotNull("公开配图 "+media.sizes.size+" 张",media.bytes.offlineSize(),
                    if(missing>0)"待续存 "+missing+" 张" else null,
                    if(pins.isNotEmpty())"已保存 "+pins.size+" / "+days.size+" 天" else null).joinToString(" · "),Ink)
                if(saved!=null)StatusCaption("本机更新于 "+saved.savedAt.offlineDate(zone)+" · "+zone.id)
            }
            Gap(10)
            StatusActions{
                val title=when{
                    paused->"继续保存当天"
                    saved==null->"保存当天"
                    media?.missing?.isNotEmpty()==true->"继续保存"
                    else->"检查当天"
                }
                Action(title,Icons.Rounded.OfflinePin,true,progress==null){save(listOf(d))}
                if(days.size>1)Action(if(paused)"继续保存整趟" else "保存整趟",Icons.Rounded.Download,
                    enabled=progress==null){save(days)}
            }
            if(!paused && (progress!=null || refreshing)){
                Action("暂停图片下载"){
                    OfflinePins.pausePictures(ctx,trip,true)
                    feedback=""
                }
            }
            if(paused){
                Gap(6)
                StatusCaption(if(progress!=null || refreshing)"已暂停本趟图片下载，正在传输的图片仍会保存"
                    else "本趟公开图片下载已暂停，已存图片、文字与票务保留",Ink)
            }else if(progress!=null || feedback.isNotEmpty()){
                Gap(6)
                StatusCaption(progress ?: feedback,Ink)
            }
            if(saved!=null)Action("移除当天保存",enabled=progress==null){release=true}
            Gap(10)
            Menu("在路上","离线打卡、记账或试算改程",Icons.Rounded.DirectionsWalk){vm.go("跟走")}
            Menu("重要联系人","打开系统通讯录，沿途不会读取联系人",Icons.Rounded.Contacts){
                try{ctx.startActivity(Intent(Intent.ACTION_VIEW,ContactsContract.Contacts.CONTENT_URI)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
                catch(_:Exception){vm.report("此设备没有可用的通讯录，请使用系统电话应用")}
            }
            if(b.trip.guide()!=null)Menu("原攻略的离线资料","原文、路线和参考出处",Icons.Rounded.FolderOpen){vm.go("离线资料")}
            Gap(12)
            Head("全部站点",18)
            StatusCaption("按行程当地时间显示，点开可查看已收录的来源与步骤。")
            Gap(6)
        }
        items(brief.rows,key={it.id}){s->
            val guide=s.operatorGuide()
            val steps=guide?.steps?.map{it.name} ?: resources.site(trip,s)?.names
            val source=s.stationSources()?.takeUnless{it.edited}?.entries?.maxByOrNull{it.checked}
            val info=listOfNotNull(s.offlineAddress().ifBlank{null},steps?.takeIf{it.isNotEmpty()}?.joinToString(" → "),
                s.stationAddress()?.let{"站址据 "+it.source+" · "+it.checked+"，请按车票核对进站口"},
                guide?.let{listOfNotNull(it.source,it.reviewed).joinToString(" · ")}
                    ?: source?.let{listOfNotNull(publicSourceHost(it.url),it.checked).joinToString(" · ")}).joinToString("\n")
            Menu(listOfNotNull(s.startLocalTime,s.title).joinToString("  "),info){vm.locate(s,"详情")}
        }
        item{
            Gap(12)
            StatusCaption("只保留允许离线使用的公开图片，共享文件按当天去重计数。图片可在设置中清理。手机关机时，云端完成的内容会在下次打开并同步后更新。")
        }
    }
    if(release)ConfirmRemoval("移除当天的离线保存？",
        "取消当天公开图片的缓存保护。其他日期、行程、票务、个人照片和原攻略均保留。",
        "移除",cancel={release=false}){
        release=false
        vm.runAction{OfflinePins.release(ctx,trip,d.id);vm.report("已移除当天保存")}
    }
}
