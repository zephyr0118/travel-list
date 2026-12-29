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

@Composable fun ItineraryStrip(b:Book,list:List<ItemEntity>,index:Int,wide:Boolean,select:(ItemEntity)->Unit) {
    val state=rememberLazyListState()
    val w=with(LocalDensity.current){LocalWindowInfo.current.containerSize.width.toDp()/3f}
    LaunchedEffect(index,list.first().id){state.scrollToItem(index)}
    Column(Modifier.fillMaxWidth().background(Tint).padding(vertical=10.dp)){
        Row(Modifier.padding(horizontal=16.dp).fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Caption("站序示意  ·  非导航")
            Caption("${index+1} / ${list.size}")
        }
        Gap(9)
        LazyRow(state=state,contentPadding=PaddingValues(horizontal=w)) {
            itemsIndexed(list,key={_,s->s.id}){i,s->
                val active=index==i
                Column(Modifier.width(w).clickable {select(s)},horizontalAlignment=Alignment.CenterHorizontally) {
                    Stamp(s.type,s.title,s.photoUri,if(wide)66 else 40,s.city ?: b.day(s.dayId)?.primaryCity)
                    Gap(5)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.weight(1f).height(2.dp).background(if(i==0)Color.Transparent else Blue.copy(.45f)))
                        Node(i+1,active,s.status==ItemStatus.COMPLETED)
                        Box(Modifier.weight(1f).height(2.dp).background(if(i==list.lastIndex)Color.Transparent else Blue.copy(.45f)))
                    }
                    Gap(3)
                    Text(s.title.substringAfterLast("·").trim(),Modifier.padding(horizontal=5.dp),textAlign=TextAlign.Center,style=LocalTextStyle.current.copy(lineBreak=LineBreak.Heading),maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=14.sp,lineHeight=19.sp,color=if(active)Blue else Ink,fontWeight=FontWeight.Medium)
                    if(s.status == ItemStatus.SKIPPED) Caption("已跳过") else if(wide)Caption(s.startLocalTime ?: "时间待定")
                }
            }
        }
        val s=list[index]
        val n=list.asSequence().drop(index+1).firstOrNull { it.status != ItemStatus.SKIPPED }
        if(n!=null && s.status != ItemStatus.SKIPPED && n.dayId == s.dayId){
            val gap=b.gapTo(s,n)
            Box(Modifier.padding(top=5.dp).align(Alignment.CenterHorizontally)){
                val leg=b.currentApproach(s,n)
                Caption("下一段   "+(if(leg?.covered==true)"上一段已到站" else leg?.displayMinutes?.let {"路上约 $it 分"} ?: gap?.let {"间隔 $it 分 · 路耗待核"} ?: "路耗待核"))
            }
        }
    }
}
@Composable fun RouteKey(stops:List<ItemEntity>,selected:Int,pick:(Int)->Unit) {
    val state=rememberLazyListState()
    LaunchedEffect(selected){if(selected !in state.layoutInfo.visibleItemsInfo.map{it.index})state.scrollToItem((selected-1).coerceAtLeast(0))}
    Column(Modifier.fillMaxWidth().background(Tint).padding(vertical=10.dp)) {
        Box(Modifier.padding(horizontal=16.dp)){Caption("站点顺序  ·  非道路导航")}
        LazyRow(state=state,contentPadding=PaddingValues(horizontal=6.dp)){
            itemsIndexed(stops,key={_,s->s.id}) {i,s->
                Column(Modifier.width(86.dp).clickable {pick(i)}.padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).height(2.dp).background(if(i==0)Color.Transparent else Blue.copy(.4f)))
                        Node(i+1,i==selected)
                        Box(Modifier.weight(1f).height(2.dp).background(if(i==stops.lastIndex)Color.Transparent else Blue.copy(.4f)))
                    }
                    Gap(6);Text(s.title,Modifier.padding(horizontal=4.dp),fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis,color=if(i==selected)Blue else Ink)
                }
            }
        }
    }
}
