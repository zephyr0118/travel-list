package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*

@Composable internal fun JournalEntry(vm:MainViewModel,b:Book){
    var choosing by remember(b.trip.id){mutableStateOf(false)}
    var selected by remember(b.trip.id){mutableStateOf<String?>(null)}
    Menu("按天整理游记","用已有打卡和照片，在本机整理",Icons.Rounded.AutoStories){choosing=true}
    if(choosing){
        val days=remember(b){b.days.sortedBy{it.dayIndex}.map{b.journal(it)}.filter{it.visits.isNotEmpty()}}
        AiSheet(onDismissRequest={choosing=false},title={Head("选一天写游记")},scrollBody=true,text={
            Column{
                Caption("只整理已完成的站点。会用到计划与打卡时间、实付和本人的照片，不推测未打卡的行程。")
                Caption("在本机生成，文字加密保存在本设备，不随行程备份或自动发布。")
                Gap(10)
                if(days.isEmpty())Caption("暂时没有可整理的打卡。")
                for(record in days)Menu("第 "+record.day.dayIndex+" 天  "+record.day.date.orEmpty(),record.sources){
                    choosing=false;selected=record.day.id
                }
            }
        })
    }
    b.day(selected)?.let{day->key(b.trip.id,day.id){
        DailyJournal(vm,b,remember(b,day){b.journal(day)}){selected=null}
    }}
}

@Composable private fun DailyJournal(vm:MainViewModel,b:Book,entry:DayJournal,close:()->Unit){
    val scope=rememberCoroutineScope()
    val trip=b.trip.id
    val day=entry.day.id
    var original by remember{mutableStateOf<String?>(null)}
    var text by remember{mutableStateOf("")}
    var loaded by remember{mutableStateOf(false)}
    var failure by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var deleting by remember{mutableStateOf(false)}
    var discard by remember{mutableStateOf(false)}
    var preview by remember{mutableStateOf(false)}
    val edited=loaded && text!=(original ?: entry.suggested)
    LaunchedEffect(day){
        try{
            original=withContext(Dispatchers.IO){vm.keys.readJournal(trip,day)}
            text=original ?: entry.suggested
            loaded=true
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failure="这篇游记暂时无法解锁，已保留原文。"}
    }
    fun persist(value:String?){
        if(!loaded || busy)return
        busy=true
        scope.launch{
            try{
                withContext(Dispatchers.IO){
                    check(vm.db.dao().getTrip(trip)!=null)
                    vm.keys.writeJournal(trip,day,original,value)
                }
                original=value
                text=value ?: entry.suggested
                failure=""
                if(value==null){vm.report("已删除游记文字，打卡和照片仍在");close()}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){failure="未能保存。请检查存储空间或重新打开，原始打卡不受影响。"}
            finally{busy=false}
        }
    }
    if(preview){
        PublicJournal(vm,b,entry){preview=false}
        return
    }
    AiSheet(onDismissRequest=close,busy=busy || edited,title={Head("第 "+entry.day.dayIndex+" 天的游记")},
        modifier=Modifier.testTag("journal:private"),scrollBody=true,text={
        Column(Modifier.fillMaxWidth()){
            Caption(listOfNotNull(entry.day.date,entry.day.primaryCity,entry.sources).joinToString(" · "))
            Gap(10)
            if(loaded){
                AiField(text,"我的游记",lines=3,hint="这一天，最想记住什么？",enabled=!busy){if(it.length<=4000)text=it}
                Caption(if(edited)"有修改，保存后可继续分享" else if(original==null)"可编辑的本机草稿" else "已加密保存到本机")
            }
            if(failure.isNotBlank())Caption(failure,C.error)
            Gap(15)
            Head("当天足迹",17)
            if(entry.planned+entry.skipped>0)
                Caption("另有 "+entry.planned+" 站为计划、"+entry.skipped+" 站已跳过，均未计入。")
            for(visit in entry.visits){
                Gap(12)
                Head(visit.row.title,16)
                if(visit.clock.isNotEmpty())Caption(visit.clock)
                visit.paid?.let{Caption("实付 "+it)}
                if(visit.photos.isNotEmpty()){
                    Gap(6)
                    Strip{
                        visit.photos.forEach{uri->
                            RealImage(uri,"个人照片 · 仅本机",Modifier.size(112.dp).clip(RoundedCornerShape(16.dp)))
                        }
                    }
                }
            }
            if(original!=null){
                Gap()
                Action("删除游记文字",Icons.Rounded.DeleteOutline,enabled=!edited && !busy){deleting=true}
            }
        }
    },dismissButton={
        Action(if(edited)"放弃修改" else "分享预览",enabled=!busy && loaded){
            if(edited)discard=true else preview=true
        }
    },confirmButton={
        Action(if(original!=null && !edited)"完成" else "保存游记",filled=true,
            enabled=loaded && !busy && text.isNotBlank()){
            if(original!=null && !edited)close() else persist(text.trim())
        }
    })
    if(deleting)ConfirmRemoval("删除这天的游记文字？","照片、打卡和消费都保留。","删除",cancel={deleting=false}){
        deleting=false;persist(null)
    }
    if(discard)ConfirmRemoval("放弃本次修改？","保留上次保存的文字。","放弃",cancel={discard=false}){
        discard=false;text=original ?: entry.suggested
    }
}

@Composable private fun PublicJournal(vm:MainViewModel,b:Book,entry:DayJournal,back:()->Unit){
    val public=remember(entry){entry.publicEntries()}
    var include by remember(public){mutableStateOf(false)}
    var omit by remember(public){mutableStateOf(emptySet<String>())}
    val rows=if(include)public.filter{it.first.id !in omit} else emptyList()
    val lines=listOf(ShareLine(entry.day.dayIndex,"回顾","这一天，完成了 "+entry.visits.size+" 站。"))+rows.map{it.second}
    val resources=vm.cloud.resources
    val epoch by JourneyArt.changes.collectAsState()
    val covers=vm.cloud.history.filter{it.resourceTrip==b.trip.id && !it.sensitive && it.pictureScope}.flatMap{job->
        val keys=rows.mapNotNull{(row,_)->stationAlbumKey("draft/"+job.resultKey,row.routeTitle(),row.type,
            row.city ?: entry.day.primaryCity,row.latitude,row.longitude)}.toSet()
        val art=resources.supplements[job.key]?.art.orEmpty()
        val drawings=remember(epoch,keys,art,job.allowArt){
            if(!job.allowArt)emptyList() else art.filter{it.previews.any(keys::contains) && JourneyArt.visible(it.photo.uri)}
                .map{it.photo}
        }
        resources.sharingPhotos(job,keys)+drawings
    }.distinctBy{it.uri}
    var selected by remember(include,omit){mutableStateOf<String?>(null)}
    val cover=covers.firstOrNull{it.uri==selected}
    AiSheet(onDismissRequest=back,title={Head("分享预览")},scrollBody=true,modifier=Modifier.testTag("journal:public"),text={
        Column{
            Caption("只导出下面的内容。个人文字、照片、住宿、订单、车票、消费、联系方式和具体时间地点均默认隐藏。")
            if(public.isNotEmpty())CloudToggle("附上已打卡的公开景点","仅包含下方选定的名称，可选公开配图。",include){include=it}
            if(include && public.size>1){
                for((row,line) in public)CloudToggle(line.label,"",row.id !in omit){
                    omit=if(it)omit-row.id else omit+row.id
                }
            }
            if(covers.isNotEmpty()){
                Strip{
                    Action("无图",filled=cover==null){selected=null}
                    covers.forEachIndexed{i,item->Action((if(item.uri.isIllustration())"AI 示意 " else "实景 ")+(i+1),
                        filled=item==cover){selected=item.uri}}
                }
                if(cover!=null){
                    RealImage(cover.uri,cover.label,Modifier.fillMaxWidth().aspectRatio(2.1f).clip(RoundedCornerShape(18.dp)))
                    Caption(if(cover.uri.isIllustration())"AI 示意 · 导出时保留标识" else cover.label)
                }
            }
            Gap(12)
            Head("第 "+entry.day.dayIndex+" 天",17)
            for(line in lines){Gap(8);Text(line.label,color=Ink)}
            Gap(16)
            Caption("请再检查一次。仅在系统分享面板中选定接收方后才会发送。")
        }
    },dismissButton={Action("返回游记"){back()}},confirmButton={
        Action("导出网页",Icons.Rounded.Share,true,enabled=selected==null || cover!=null){
            vm.runAction{
                require(vm.book.value==b && b.trip.id==vm.chosen.value)
                val file=guideFile(vm.context,lines,Scene.CANAL,cover,web=true,journal=true)
                vm.files.emit(file)
            }
        }
    })
}
