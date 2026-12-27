package com.example.tripexecutor.ui

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tripexecutor.provider.*

@Composable internal fun EvidenceLinks(values:List<String>,captions:List<SourceCaption> = emptyList()){
    val refs=remember(values){values.distinct().mapNotNull{url->citationHost(url)?.let{url to it}}}
    if(refs.isEmpty())return
    val handler=LocalUriHandler.current
    val ctx=LocalContext.current
    fun open(url:String){
        try{handler.openUri(url)}
        catch(_:Exception){Toast.makeText(ctx,"暂时无法打开该来源",Toast.LENGTH_SHORT).show()}
    }
    val keyed=remember(values,captions){
        if(refs.size!=values.size)emptyMap()
        else captions.filter{it.valid(refs.size)}.associateBy{it.link}
    }
    if(keyed.isNotEmpty()){
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(3.dp)){
            refs.forEachIndexed{i,(url,host)->
                val number=i+1
                val caption=keyed[number]
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).heightIn(min=48.dp)
                    .semantics(mergeDescendants=true){contentDescription="用浏览器打开第 $number 条来源 $host"}
                    .clickable(onClickLabel="打开来源"){open(url)}.padding(vertical=8.dp,horizontal=4.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text("〔$number〕 "+(caption?.pageTitle ?: host),color=Blue,
                            fontSize=14.sp,lineHeight=20.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
                        val origin=listOfNotNull(host.takeIf{caption?.pageTitle!=null},caption?.siteLabel).joinToString(" · ")
                        if(origin.isNotEmpty())Text(origin,color=Sub,fontSize=12.sp,lineHeight=18.sp)
                        val check=caption?.clause?.takeIf{it.startsWith("仅供核查")}
                        if(check!=null)Text(check,color=C.error,fontSize=12.sp,lineHeight=18.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew,null,Modifier.size(17.dp),tint=Blue)
                }
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
        refs.forEachIndexed{i,(url,host)->
            val number=i+1
            Row(Modifier.heightIn(min=44.dp).widthIn(max=216.dp).clip(RoundedCornerShape(10.dp))
                .semantics(mergeDescendants=true){contentDescription="用浏览器打开第 $number 条来源 $host"}
                .clickable(onClickLabel="打开来源"){open(url)}
                .padding(horizontal=4.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.AutoMirrored.Rounded.OpenInNew,null,Modifier.size(15.dp),tint=Blue)
                Spacer(Modifier.width(4.dp))
                Text((if(refs.size>1)"$number · " else "")+host,color=Blue,fontSize=13.sp,
                    lineHeight=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable internal fun ResearchNotes(turn:Exchange){
    val notes=remember(turn.research){turn.research.researchNotes()}
    val expiry=turn.task?.observedExpiry.orEmpty()
    var now by remember(turn.research,expiry){mutableLongStateOf(System.currentTimeMillis())}
    LaunchedEffect(expiry,now){
        val next=expiry.values.filter{it>now}.minOrNull() ?: return@LaunchedEffect
        kotlinx.coroutines.delay((next-System.currentTimeMillis()).coerceAtLeast(1L))
        now=System.currentTimeMillis()
    }
    val usable=remember(turn.research,turn.task?.observedFacts,turn.task?.sourceDetails,expiry,now){
        turn.usableResearch(now).toSet()
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)){
        for(note in notes){
            Column(Modifier.fillMaxWidth().background(Tint,Curve)
                .padding(start=12.dp,end=12.dp,top=10.dp,bottom=if(note.links.isEmpty())10.dp else 2.dp)){
                if(note.links.isNotEmpty() && note !in usable &&
                    note.content.researchHeader().getOrNull(1) in researchTopics)
                    Caption("历史资料，使用前请重新核对",C.error)
                if(note.content.isNotEmpty())Text(note.content,fontSize=14.sp,lineHeight=22.sp,color=Ink)
                val refs=remember(turn.task?.sourceDetails,note){turn.task?.sourceDetails?.get(note.fingerprint()).orEmpty()}
                EvidenceLinks(note.links,refs)
            }
        }
        if(notes.isEmpty())Caption("这条旧记录没有可核对的来源")
    }
}
