package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

/** One shared toolbar, including the pages reached from secondary actions. */
@Composable
internal fun AlongTopBar(vm:MainViewModel,page:String,title:String,root:Boolean,hasTrip:Boolean){
    val back=!root && page!="旅行" && page!="我的"
    val showAction=hasTrip && (page in setOf("跟走","总览","清单","收藏","票宿","待安排","花费") ||
        page=="详情" && vm.focus!=null)
    val home=page=="旅行"
    val question=page=="出发灵感" && !vm.guideInput
    val assistant=page=="助手" && vm.studio.thread.turns.isEmpty() &&
        vm.cloud.session(vm.studio.thread.id,vm.studio.owner).isEmpty()
    Row(Modifier.fillMaxWidth().background(if(question || assistant)aiBackdrop else paper).statusBarsPadding()
        .heightIn(min=54.dp).padding(start=if(back)4.dp else if(home)8.dp else 20.dp,
            end=if(home || page=="我的")16.dp else 6.dp), verticalAlignment=Alignment.CenterVertically) {
        if(back){
            IconButton(onClick=vm::back){ Icon(Icons.Outlined.ChevronLeft,"返回",Modifier.size(28.dp),coal) }
        }else if(home) Brand()
        val centered=back && !showAction && page!="助手"
        Text(if(question)"" else title,Modifier.weight(1f),fontWeight=if(back)FontWeight.Medium else FontWeight.SemiBold,
            fontSize=if(back)17.sp else 20.sp,lineHeight=if(back)22.sp else 26.sp,letterSpacing=0.sp,
            textAlign=if(centered)androidx.compose.ui.text.style.TextAlign.Center else null,
            color=coal,maxLines=if(page=="总览")2 else 1,overflow=TextOverflow.Ellipsis)
        when{
            home->{
                IconButton(onClick={vm.go("设置")}){Icon(Icons.Outlined.Settings,"设置",Modifier.size(22.dp),coal)}
                NewMenu(vm)
            }
            page=="我的"->{
                IconButton(onClick={vm.go("规划记录")}){
                    Box{
                        Icon(Icons.Outlined.History,"规划记录",Modifier.size(23.dp),coal)
                        if(vm.cloud.unread)Box(Modifier.align(Alignment.TopEnd).size(7.dp).background(cyanLine,CircleShape))
                    }
                }
                Row(Modifier.heightIn(min=48.dp).clip(CircleShape).clickable(role=Role.Button){vm.go("设置")}
                    .padding(start=8.dp,end=3.dp),verticalAlignment=Alignment.CenterVertically){
                    Icon(Icons.Outlined.Settings,null,Modifier.size(20.dp),coal)
                    Space(4)
                    Text("设置",fontSize=14.sp,fontWeight=FontWeight.Medium,color=coal)
                }
            }
            page=="助手"-> AiTools(vm)
            showAction->TripCapsule("问 AI",JourneyIcons.assistant,black=true,height=36){
                val stop=page=="跟走" || page=="详情"
                vm.openAssistant(if(stop)vm.focus else null,
                    if(stop)"此项" else if(page=="票宿")"票宿" else "全程")
            }
            centered->Space(48)
        }
    }
}

/** Settings and itinerary overview share a single inset, very light border and radius. */
@Composable internal fun PaperGroup(
    modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit
){
    val shape=RoundedCornerShape(23.dp)
    Column(modifier.fillMaxWidth().clip(shape).background(paper).border(.8.dp,C.outlineVariant,shape)
        .padding(horizontal=16.dp,vertical=4.dp),content=content)
}

@Composable internal fun PaperRow(title:String,icon:ImageVector?,supporting:String?=null,
    end:String?=null,expanded:Boolean?=null,click:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clickable(role=Role.Button,onClick=click)
        .padding(vertical=11.dp),verticalAlignment=Alignment.CenterVertically){
        if(icon!=null){Icon(icon,null,Modifier.size(20.dp),coal);Space(12)}
        Column(Modifier.weight(1f)){
            Text(title,color=coal,fontWeight=FontWeight.Medium,fontSize=16.sp,lineHeight=22.sp)
            if(!supporting.isNullOrBlank()){
                Gap(3)
                Text(supporting,color=Sub,fontSize=13.sp,lineHeight=18.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
        }
        if(!end.isNullOrBlank()){
            Space(6);Text(end,color=Sub,fontSize=13.sp,maxLines=1)
        }
        Space(4)
        Icon(when(expanded){true->Icons.Outlined.ExpandLess;false->Icons.Outlined.ExpandMore
            else->Icons.Outlined.ChevronRight},null,Modifier.size(19.dp),muted)
    }
}

@Composable internal fun GroupHeading(label:String){
    Text(label,Modifier.padding(top=8.dp).semantics{heading()},fontSize=14.sp,lineHeight=20.sp,color=muted)
}

@Composable internal fun TravelSwitch(active:Boolean,change:(Boolean)->Unit,label:String){
    Switch(active,change,Modifier.semantics{contentDescription=label},
        colors=SwitchDefaults.colors(checkedTrackColor=cyanLine,checkedThumbColor=Color.White,
            checkedBorderColor=Color.Transparent,uncheckedTrackColor=if(paper==Color.White) Color(0xffe9e9ea) else Tint,
            uncheckedThumbColor=paper,uncheckedBorderColor=hairline))
}
