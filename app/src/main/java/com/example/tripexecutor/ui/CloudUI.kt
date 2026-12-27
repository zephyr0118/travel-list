package com.example.tripexecutor.ui

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.publicSourceHost
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable internal fun CloudToggle(title:String,subtitle:String,checked:Boolean,onChange:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().testTag("cloud:switch:"+title).toggleable(checked,role=Role.Switch,onValueChange=onChange)
        .heightIn(min=54.dp).padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){
            Head(title,15)
            if(subtitle.isNotBlank())Caption(subtitle)
        }
        Space()
        Switch(checked=checked,onCheckedChange=null)
    }
}

@Composable internal fun CloudSettings(vm:MainViewModel){
    val cloud=vm.cloud
    var confirm by remember{mutableStateOf(false)}
    var models by remember{mutableStateOf(false)}
    val mode=cloud.options
    CloudToggle("仅在本机处理","使用离线草案和本机调整，停止云端同步。已接收的规划仍会在服务器继续。",cloud.privateMode,cloud::privateMode)
    if(cloud.privateMode)return
    if(!vm.studio.configured)return
    Menu("规划模型",cloudModels[mode.model] ?: "自动选择",Icons.Rounded.AutoAwesome){models=!models}
    if(models){
        cloudModels.forEach{(id,label)->
            Row(Modifier.fillMaxWidth().clip(Curve).clickable{cloud.chooseModel(id);models=false}
                .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                RadioButton(mode.model==id,null);Space()
                Text(label,fontSize=15.sp)
            }
        }
        Caption("自动选择会根据任务难度、工具能力和可用性分配模型。问答与绘图沿用个人 AI 服务。")
    }
    Menu("规划记录","云端保留 7 天。已取回的成稿加密保留在本机。",Icons.Rounded.History){vm.go("规划记录")}
    if(cloud.canSync && cloud.ready){
        CloudMemory(vm)
        CloudAlertSetting(vm)
    }
    if(mode.approvedSessions.isNotEmpty())Action("恢复所有会话逐次确认"){cloud.stopApprovals()}
    when{
        mode.revoking->{
            Caption("撤销待确认，已停止读取。请保持联网直至服务器确认。",C.error)
            Action("重试撤销"){cloud.revoke()}
        }
        mode.revoked->Action("重新开启云端规划"){cloud.enable()}
        cloud.authorized->Action("撤销云端授权",Icons.Rounded.Lock){confirm=true}
    }
    if(cloud.warning.isNotBlank())Caption(cloud.warning,C.error)
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Head("撤销这台设备的授权？")},
        text={Text("会停止同步、撤销服务端访问权限，清除这份授权下本机缓存的规划与资料。已保存到旅行的日程和原网关密钥不受影响。")},
        confirmButton={Action("确认撤销"){confirm=false;cloud.revoke()}},
        dismissButton={Action("保留授权"){confirm=false}})
}

@Composable internal fun CloudMemory(vm:MainViewModel){
    val cloud=vm.cloud
    val memory=cloud.options.memory
    var editing by remember(memory){mutableStateOf(false)}
    Menu("常用旅行偏好",if(memory.isBlank())"未保存 · 可在新规划中复用" else "已加密保存在本机 · 查看、修改或删除",
        Icons.Rounded.FavoriteBorder){editing=true}
    if(!editing)return
    var value by remember(memory){mutableStateOf(memory)}
    val valid=value.trim().validCloudMemory()
    AlertDialog(onDismissRequest={editing=false},title={Head("常用旅行偏好")},
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            Caption("只有你在这里保存的内容才会跨会话使用。仅在本机加密保存，发送前可以取消勾选。本次要求优先。")
            Gap()
            Field(value,"例如，爱拍日落，尽量少换酒店",3){value=it}
            Caption(value.length.toString()+" / 800 字")
            if(!valid)Caption("请精简文字并移除链接、证件号码、联系方式或密钥。",C.error)
            if(memory.isNotBlank()){
                Gap()
                Caption("删除会停止今后使用，不影响已提交的规划与单独设置的会话偏好。")
                Action("删除常用偏好",Icons.Rounded.DeleteOutline){
                    cloud.rememberPreferences("")
                    editing=false
                }
            }
        }},confirmButton={Action("保存",filled=true,enabled=valid && value.trim().isNotBlank() && value.trim()!=memory){
            cloud.rememberPreferences(value)
            editing=false
        }},dismissButton={Action("取消"){editing=false}})
}

internal fun String.notePages():List<String>{
    val text=this
    return buildList{
        var from=0
        while(from<text.length){
            var end=(from+1200).coerceAtMost(text.length)
            if(end<text.length){
                val newline=text.lastIndexOf('\n',end-1)
                if(newline>=from+600)end=newline+1
                if(text[end-1].isHighSurrogate() && text[end].isLowSurrogate())end--
            }
            add(text.substring(from,end))
            from=end
        }
    }
}

@Composable internal fun MaskSelection(images:List<android.net.Uri>){
    LazyRow(Modifier.fillMaxWidth().testTag("cloud:mask-preview"),
        horizontalArrangement=Arrangement.spacedBy(6.dp)){
        itemsIndexed(images.distinct(),key={_,uri->uri.toString()}){index,uri->
            var ratio by remember(uri){mutableFloatStateOf(0f)}
            Box(Modifier.size(96.dp,124.dp).background(Tint,RoundedCornerShape(8.dp)),contentAlignment=Alignment.Center){
                RealImage(uri.toString(),"第"+(index+1)+"张的遮挡预览",Modifier.matchParentSize(),
                    scale=ContentScale.Fit,onRatio={ratio=it})
                if(ratio>0f){
                    val w=minOf(96f,124f*ratio)
                    Box(Modifier.size(w.dp,(.2f*w/ratio).dp).background(Color.Black))
                }
            }
        }
    }
}

@Composable internal fun CloudImages(studio:Studio,compact:Boolean){
    val photos=remember(studio.images){studio.images.distinct().mapIndexed{index,uri->
        Photo(uri.toString(),"待发送的图片 "+(index+1))
    }}
    var selected by rememberSaveable(studio.thread.id,photos){mutableStateOf<Int?>(null)}
    selected?.takeIf{it in photos.indices}?.let{PhotoViewer(photos,it){selected=null}}
    if(compact){
        Action(photos.size.toString()+" 张图片",Icons.Rounded.PhotoLibrary){selected=0}
        return
    }
    LazyRow(Modifier.fillMaxWidth(),contentPadding=PaddingValues(start=14.dp,end=10.dp),
        horizontalArrangement=Arrangement.spacedBy(3.dp),verticalAlignment=Alignment.CenterVertically){
        itemsIndexed(photos,key={_,it->it.uri}){i,picture->
            Box(Modifier.size(92.dp,85.dp)){
                RealImage(picture.uri,picture.label,Modifier.align(Alignment.BottomStart).size(79.dp,72.dp)
                    .border(1.dp,Ink.copy(alpha=.13f),RoundedCornerShape(13.dp))
                    .clip(RoundedCornerShape(13.dp)).background(Tint).testTag("cloud:attachment:"+i)
                    .clickable(role=Role.Button,onClickLabel="放大查看"){selected=i})
                IconButton(onClick={studio.images=studio.images.filterNot{it.toString()==picture.uri}},
                    modifier=Modifier.align(Alignment.TopEnd).size(48.dp)){
                    Icon(Icons.Rounded.Close,"移除第"+(i+1)+"张图片",
                        Modifier.size(25.dp).background(Ink.copy(alpha=.84f),CircleShape).padding(4.dp),
                        tint=C.surface)
                }
            }
        }
        item{
            Text(photos.size.toString()+" 张\n点图核对",Modifier.padding(horizontal=5.dp),
                fontSize=12.sp,color=Sub,lineHeight=18.sp)
        }
    }
}

@Composable internal fun CloudNotes(studio:Studio,compact:Boolean=false){
    var viewing by rememberSaveable(studio.thread.id){mutableStateOf(false)}
    var reading by rememberSaveable(studio.thread.id,studio.notes){mutableStateOf<Int?>(null)}
    if(viewing && studio.notes.isNotEmpty()){
        val full=reading?.let{studio.notes.getOrNull(it)}
        if(full!=null){
            val sections=remember(full){full.text.notePages()}
            AlertDialog(onDismissRequest={reading=null},
                title={Text(full.title ?: "资料全文",fontSize=18.sp,fontWeight=FontWeight.Bold,
                    maxLines=2,overflow=TextOverflow.Ellipsis)},
                text={
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max=440.dp).testTag("cloud:full-note")){
                        full.url?.let{url->item{Caption(url,Blue);Gap()}}
                        items(sections){part->Text(part,color=Ink,fontSize=15.sp,lineHeight=23.sp)}
                    }
                },
                confirmButton={Action("返回资料"){reading=null}},
                dismissButton={Action("移除这条",Icons.Rounded.DeleteOutline){
                    studio.notes=studio.notes-full
                    reading=null
                }})
        }else AlertDialog(onDismissRequest={viewing=false},title={Head("核对 "+studio.notes.size+" 条资料")},
            text={
                LazyColumn(Modifier.fillMaxWidth().heightIn(max=440.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                    itemsIndexed(studio.notes){i,note->
                        Column(Modifier.fillMaxWidth()){
                            Head((i+1).toString()+" · "+(note.title ?: "旅行资料"),16)
                            note.url?.let{Caption(it,Blue)}
                            if(note.text.isNotBlank()){
                                Gap(6)
                                Text(note.text.take(240),color=Ink,fontSize=14.sp,lineHeight=21.sp,
                                    maxLines=if(note.text.length>100)7 else Int.MAX_VALUE,overflow=TextOverflow.Ellipsis)
                                if(note.text.length>100 || note.text.count{it=='\n'}>3)
                                    Action("查看全文 · "+note.text.length+" 字",Icons.Rounded.Article){reading=i}
                            }
                            Action("移除第"+(i+1)+"条",Icons.Rounded.DeleteOutline){
                                studio.notes=studio.notes.filterIndexed{index,_->index!=i}
                            }
                            Line()
                        }
                    }
                }
            },confirmButton={Action("完成",filled=true){viewing=false}})
    }
    if(compact){
        Action("核对 "+studio.notes.size+" 条资料",Icons.Rounded.List){viewing=true}
        return
    }
    LazyRow(Modifier.fillMaxWidth(),contentPadding=PaddingValues(horizontal=14.dp),
        horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
        item{Action("核对 "+studio.notes.size+" 条资料",Icons.Rounded.List){viewing=true}}
        itemsIndexed(studio.notes){index,note->
            Row(Modifier.widthIn(max=260.dp).clip(Curve).background(Tint).clickable{viewing=true}.padding(start=10.dp),
                verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Rounded.BookmarkBorder,null,Modifier.size(18.dp),tint=Blue);Space(6)
                Text(note.title ?: note.url?.let(::publicSourceHost) ?: note.text.take(30),
                    Modifier.widthIn(max=147.dp),color=Ink,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                IconButton(onClick={studio.notes=studio.notes.filterIndexed{i,_->i!=index}}){
                    Icon(Icons.Rounded.Close,"移除第"+(index+1)+"条资料",Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable internal fun CloudPermission(vm:MainViewModel,disclosure:CloudDisclosure){
    val studio=vm.studio
    val cloud=vm.cloud
    val request=disclosure.request
    val selected=disclosure.permissions
    val library by vm.trips.collectAsState()
    val destination=library.firstOrNull{it.id==request.appendTo}
    val sending=cloud.preparing!=null
    val configured=studio.configured && cloud.canSync
    val includePreferences=disclosure.includePreferences
    fun submit(always:Boolean){
        if(!configured){studio.cloudConsent=null;vm.go("设置");return}
        cloud.send(if(includePreferences)request else request.copy(preferences=""),always,studio.mask,studio.localOcr,selected)
    }
    AlertDialog(
        modifier=Modifier.testTag("cloud:permission"),
        onDismissRequest={if(!sending)studio.cloudConsent=null},
        title={Head(when{
            !studio.configured->"连接个人 AI 服务"
            !cloud.canSync->"云端规划尚未开启"
            request.intent=="preview"->"只看调整建议"
            request.intent=="revise"->"让云端接着调整"
            else->"让云端安排这趟旅行"
        })},
        text={
            Column(Modifier.verticalScroll(rememberScrollState())){
                Text("收到云端回执后就可以关机。云端会继续规划、检查行程，结果保留 7 天。回到沿途即可取回。",color=Ink)
                if(request.additional){
                    Gap(6)
                    Caption("上一份规划仍在继续。确认后会开始一份新规划，另计本次用量。",C.error)
                }
                if(request.uncertain){
                    Gap(6)
                    Caption("上次规划的计费结果未知，未自动重试。确认后会新建任务，可能重复产生费用。",C.error)
                }
                Gap()
                Head("这次会发送",15)
                Caption(listOfNotNull("本次要求",if(includePreferences)"已选偏好" else null,
                    if(request.trip!=null)"当前行程的站名、日期、时间、锁定范围和接驳余量，以及已核对的公共上下车站名和所在城市" else null,
                    if(request.previous!=null || request.prior!=null)"上个草案的时间、公开站名及已核对的上下车站和城市" else null,
                    if(request.notes.isNotEmpty())request.notes.size.toString()+" 条所选资料" else null,
                    if(request.images.isNotEmpty())request.images.size.toString()+" 张所选图片或识别文字" else null
                ).joinToString("、")+"。不自动附上其他旅行、私人备注、实付金额或实时位置。")
                if(request.preferences.isNotBlank()){
                    Gap(6)
                    CloudToggle("带上旅行偏好",request.preferences,includePreferences){if(!sending)disclosure.includePreferences=it}
                }
                if(request.appendTo!=null){
                    Gap(6)
                    Caption(if(destination!=null)"先预览，确认后追加到 "+destination.name+"。追加目标只在本机使用。"
                        else "追加目标暂不可用，请重新选择旅行。")
                }
                if(request.intent=="revise" && request.trip!=null){
                    Gap(6)
                    Caption("明确要求的普通时间调整通过校验后会自动写入，可撤销。涉及冲突、预订或锁定站点时保留原计划，先看差异。")
                }
                if(request.notes.isNotEmpty()){
                    Gap(6)
                    request.notes.forEachIndexed{i,note->
                        val summary=note.title ?: note.url?.let(::publicSourceHost) ?:
                            note.text.lineSequence().firstOrNull{it.isNotBlank()}.orEmpty()
                        Text((i+1).toString()+" · "+summary,color=Sub,fontSize=14.sp,lineHeight=20.sp,
                            maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                    Caption("分享链接只作资料。无法读取时使用已选正文和截图，不会在后台代你发帖。")
                }
                if(request.images.isNotEmpty()){
                    Gap(6)
                    Caption("请检查截图中的票号和个人资料。识别失败的部分会按图片发送。")
                    CloudToggle("遮住图片正中 20% 高度","保留首尾，请核对遮挡范围。",studio.mask){studio.mask=it}
                    if(studio.mask)MaskSelection(request.images)
                    CloudToggle("优先本机识别长截图","ML Kit 可能上报使用与性能信息。",studio.localOcr){studio.localOcr=it}
                }
                Gap(8)
                Line()
                CloudToggle("查公开资料与配图","允许按公开地名核对开放时间、票务与资料来源。关闭后仅用已有资料和公共离线索引。",selected.online,selected::research)
                if(selected.online)CloudToggle("查实际道路","向公开路网服务发送公开地点坐标和出行方式。",selected.routes,selected::routing)
                Caption("沿途云端 · "+(cloudModels[cloud.options.model] ?: "自动选择")+"。模型和搜索按服务商规则计费。")
                if(!studio.configured)Caption("先在设置中填写个人服务密钥。离线草案无需密钥。",C.error)
                if(!cloud.canSync)Caption("请前往设置检查本机模式及云端授权。",C.error)
                if(!request.sensitive && configured && (request.preferences.isBlank() || includePreferences)){
                    Caption("持续允许只适用于本会话的这类内容。添加图片、笔记或改变发送范围时会重新确认。")
                    Action("本会话持续允许",Icons.Rounded.DoneAll,enabled=!sending){submit(true)}
                }
                if(sending)CloudPreparing(cloud)
                if(studio.lastError.isNotBlank())Caption(studio.lastError,C.error)
            }
        },
        confirmButton={Action(if(configured)"仅这次发送" else "去设置",filled=true,enabled=!sending){submit(false)}},
        dismissButton={Action("保持离线",enabled=!sending){cloud.local(studio)}}
    )
}

@Composable internal fun CloudPreparing(cloud:CloudPlan){
    Row(Modifier.fillMaxWidth().testTag("cloud:preparing").padding(horizontal=14.dp,vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically){
        CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp);Space()
        Caption(cloud.submitting+"，请先保持联网。",Blue)
    }
}

internal fun cloudTime(stamp:Long):String{
    if(stamp<=0)return "等待同步"
    val exact=if(stamp>9_999_999_999L)Instant.ofEpochMilli(stamp) else Instant.ofEpochSecond(stamp)
    return DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(ZoneId.systemDefault()).format(exact)
}

internal fun CloudJob.elapsedLabel(now:Long):String{
    if(!accepted || created<=0 || now<created || !active)return ""
    val age=(now-created)/1000
    val text=when{
        age<60 -> "不足 1 分钟"
        age<3600 -> (age/60).toString()+" 分钟"
        age<86400 -> (age/3600).toString()+" 小时 "+age%3600/60+" 分钟"
        else -> (age/86400).toString()+" 天 "+age%86400/3600+" 小时"
    }
    val last=events.lastOrNull()?.ts?.takeIf{it>0} ?: updated
    return "提交至今 "+text+if(last>0)"  ·  最近进展 "+cloudTime(last).takeLast(5) else ""
}

@Composable private fun CloudElapsed(job:CloudJob){
    if(!job.active || !job.accepted)return
    val now by produceState(System.currentTimeMillis(),job.key,job.status){
        while(true){delay(30_000);value=System.currentTimeMillis()}
    }
    val timing=job.elapsedLabel(now)
    if(timing.isNotBlank())Caption(timing)
}

@Composable private fun CloudMark(icon:ImageVector){
    Box(Modifier.size(38.dp).clip(CircleShape).background(C.primaryContainer),contentAlignment=Alignment.Center){
        Icon(icon,null,Modifier.size(21.dp),Blue)
    }
}

/** We submit a neutral itinerary title for edits and resolve the private
 * trip name only when displaying the result on this device. */
@Composable internal fun CloudJob.displayTitle(vm:MainViewModel,fallback:String):String {
    val id=trip ?: return brief?.title ?: fallback
    val trips by vm.trips.collectAsState()
    return trips.firstOrNull{it.id==id}?.name?.takeIf{it.isNotBlank()}
        ?: brief?.title?.takeUnless{it=="当前行程"} ?: fallback
}

@Composable internal fun CloudLanding(vm:MainViewModel){
    val cloud=vm.cloud
    val job=cloud.foreground ?: return
    Row(Modifier.fillMaxWidth().testTag("cloud:home").clickable{cloud.open(job)}
        .padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
        CloudMark(if(job.brief!=null)Icons.Rounded.Map else Icons.Rounded.AutoAwesome)
        Space(12)
        Column(Modifier.weight(1f)){
            Text(job.displayTitle(vm,job.label),fontSize=15.sp,fontWeight=FontWeight.SemiBold,
                maxLines=1,overflow=TextOverflow.Ellipsis,color=Ink)
            Text(when{
                cloud.privateMode->"仅本机 · 上次同步 "+cloudTime(job.updated)
                job.failure.isNotBlank()->job.failure
                job.brief?.guideOnly==true->job.label+" · 查看已存内容"
                job.brief!=null->job.label+" · "+job.brief.days+" 天"
                else->job.acceptedLabel ?: job.progress.ifBlank{job.question}
            },fontSize=13.sp,color=Sub,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if(job.brief!=null && !job.brief.guideOnly){
            if(job.replacingDraft)Action("看进度",filled=true){cloud.open(job)}
            else Action(job.primaryAction(),filled=true){cloud.preview(job)}
        }else Icon(Icons.Rounded.ChevronRight,"查看规划进度",tint=Blue)
    }
}

internal fun CloudJob.primaryAction()=when{
    adoptedCurrent ->"打开旅行"
    replacingDraft ->"待取回"
    trip!=null ->"查看差异"
    imported ->"挑选地点"
    status!="completed" ->"看已有稿"
    else->"查看行程"
}

@Composable internal fun CloudEntry(vm:MainViewModel,job:CloudJob){
    val cloud=vm.cloud
    Column(Modifier.fillMaxWidth().testTag("cloud:job")){
        Text(job.question,Modifier.align(Alignment.End).widthIn(max=302.dp)
            .clip(RoundedCornerShape(18.dp,18.dp,5.dp,18.dp)).background(C.primaryContainer)
            .padding(horizontal=15.dp,vertical=11.dp),fontSize=15.sp,lineHeight=23.sp,color=Ink,
            maxLines=5,overflow=TextOverflow.Ellipsis)
        Gap(15)
        Row(verticalAlignment=Alignment.CenterVertically){
            CloudMark(if(job.status=="completed")Icons.Rounded.Check else Icons.Rounded.AutoAwesome)
            Space(10)
            Column(Modifier.weight(1f)){
                Text(job.label,fontWeight=FontWeight.Bold,fontSize=17.sp,color=Ink)
                if(job.acceptedLabel!=null && job.failure.isEmpty())
                    Text(requireNotNull(job.acceptedLabel),Modifier.testTag("cloud:accepted"),color=Blue,
                        fontSize=14.sp,fontWeight=FontWeight.Medium)
                else Caption(if(job.legacy && job.localOnly)"旧版记录" else cloudTime(job.updated.takeIf{it>0} ?: job.created))
            }
        }
        Gap(9)
        CloudStatus(vm,job)
        val info=job.brief
        if(info!=null){
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Tint)
                .clickable{cloud.open(job)}.padding(15.dp)){
                Head(job.displayTitle(vm,job.label),19)
                Caption(info.overview())
                if(info.heading.isNotBlank()){
                    Gap()
                    Text(info.heading,maxLines=3,overflow=TextOverflow.Ellipsis,color=Ink,fontSize=15.sp,lineHeight=22.sp)
                }
            }
        }
        CloudControls(vm,job,compact=true)
    }
}

internal fun CloudBrief.overview()=listOfNotNull(
    if(days>0)"$days 天" else null,if(count>0)"$count 站" else null,
    if(points>0)"$points 处定位" else null,if(sources>0)"$sources 条来源" else null,
    if(pictures>0)"$pictures 张配图" else null
).joinToString("  ·  ")

@Composable internal fun CloudStatus(vm:MainViewModel,job:CloudJob){
    if(vm.cloud.working(job.key) && job.command==null)
        Caption("正在核对最新状态，请等候操作回执。",Blue)
    val latest=job.progress.ifBlank{job.events.lastOrNull{it.version==0 || it.version==job.version}?.message.orEmpty()}
    if(latest.isNotBlank() && latest!=job.label){
        AnimatedContent(targetState=latest,label="云端最新进度"){message->
            Text(message,fontSize=15.sp,lineHeight=23.sp,color=Ink)
        }
    }
    CloudElapsed(job)
    if(job.status=="pause_requested" && job.inFlight)Caption("已阻止后续步骤，仍有 1 个请求在收尾。")
    if(job.status=="stopping" && job.inFlight)Caption("正在等服务端确认。已发出的上游请求可能产生费用。")
    if(job.status=="sending")Caption("只有收到回执后，服务器才能独立继续。")
    val offline=if(!vm.cloud.privateMode && !vm.cloud.connected)job.offlineMessage() else null
    if(offline!=null)Caption(offline,Blue)
    if(job.heldSupplement.isNotBlank()){
        Caption("补充未确认，已在本机保留原文。",C.error)
        androidx.compose.foundation.text.selection.SelectionContainer{
            Text(job.heldSupplement,fontSize=14.sp,lineHeight=22.sp,color=Ink)
        }
    }
    if(job.error.isNotEmpty())Caption(job.error,C.error)
    if(job.failure.isNotEmpty() && offline==null)Caption(job.failure,C.error)
    if(job.resultVersion!=null && job.resultVersion!=job.version)
        Caption("保留了第 "+job.resultVersion+" 版。新要求仍在处理中。",Blue)
    if(vm.cloud.privateMode)Caption("本机模式已暂停同步，以上为最近一次回执。")
    if(job.supplements.isNotEmpty()){
        Gap(6)
        Caption("最近补充 · "+job.supplements.last().take(120))
    }
}

@Composable internal fun CloudControls(vm:MainViewModel,job:CloudJob,compact:Boolean=false,showPrimary:Boolean=true){
    val cloud=vm.cloud
    var confirm by remember(job.key){mutableStateOf("")}
    val enabled=cloud.canSync && !cloud.working(job.key)
    val act=job.command==null && enabled
    Strip{
        if(showPrimary && job.brief?.guideOnly==false)
            Action(job.primaryAction(),filled=true,enabled=!job.replacingDraft){cloud.preview(job)}
        if(job.accepted && !job.localOnly){
            if(job.status=="queued" || job.status=="running" && !job.legacy)
                Action("暂停",Icons.Rounded.Pause,enabled=act){cloud.command(job.key,"pause")}
            if(job.status=="pause_requested" && job.inFlight && !job.legacy)
                Action("立即中断",enabled=act){confirm="interrupt"}
            if(job.status=="paused" || !job.legacy && job.status in setOf("waiting","partial"))
                Action("继续",Icons.Rounded.PlayArrow,filled=true,enabled=act){cloud.command(job.key,"resume")}
            if((job.active || job.status=="partial") && job.status!="stopping")
                Action("停止",Icons.Rounded.Stop,enabled=act){confirm="cancel"}
        }
        if(compact)Action(if(job.brief==null)"进度明细" else "攻略与来源"){cloud.open(job)}
        if(!job.localOnly && (job.active || job.needsResult || job.failure.isNotBlank() || !compact))
            Action("刷新",Icons.Rounded.Refresh,enabled=enabled){cloud.refresh(job.key)}
        if(job.canUndo)
            Action("撤回补充",Icons.Rounded.Undo,enabled=act){cloud.command(job.key,"undo")}
        if(job.revisionId!=null)Action("撤销调整",Icons.Rounded.Undo){cloud.undoChange(job)}
        if(!compact)Action("回到会话",Icons.Rounded.ChatBubbleOutline){cloud.openConversation(job)}
        if(!compact && (!job.active || !job.accepted)){
            Action(if(job.accepted && !job.legacy && !job.localOnly)"删除规划" else "移除记录",
                enabled=job.command==null && (!job.accepted || job.localOnly || job.legacy || enabled)){confirm="delete"}
        }
    }
    if(confirm.isNotEmpty()){
        val title=when(confirm){"interrupt"->"立即中断本次请求？";"cancel"->"停止这次规划？";else->"删除这份规划记录？"}
        val message=when(confirm){
            "interrupt"->"服务端会尝试中断在途请求。继续时会从检查点重做未完成的片段，可能重复计费。"
            "cancel"->"停止后不再发起新步骤，保留已有草案。已发出的请求仍可能产生费用。"
            else->if(job.userCopy)"会移除这份本机编辑稿，云端版本和已保存的旅行仍保留。"
                else if(job.accepted && !job.legacy && !job.localOnly)
                "会删除云端规划和本机缓存，已保存的旅行不受影响。" else if(job.accepted)
                "仅从本机移除已有记录，不更改已保存的旅行。"
                else "尚未收到回执。移除后将无法使用原提交编号重试，服务端可能已接收，请先检查规划记录。"
        }
        AlertDialog(onDismissRequest={confirm=""},title={Head(title)},text={Text(message)},
            dismissButton={Action("返回"){confirm=""}},
            confirmButton={Action(when(confirm){"cancel"->"确认停止";"interrupt"->"确认中断";else->"确认删除"}){
                when(confirm){
                    "interrupt"->cloud.command(job.key,"pause",interrupt=true)
                    "cancel"->cloud.command(job.key,"cancel")
                    "delete"->if(job.accepted && !job.legacy && !job.localOnly)cloud.command(job.key,"delete")
                        else cloud.forget(job.key)
                }
                confirm=""
            }})
    }
}

