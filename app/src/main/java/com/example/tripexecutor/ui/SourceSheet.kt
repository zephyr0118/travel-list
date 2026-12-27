package com.example.tripexecutor.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*

/** One sentence may have multiple sources. Keep a single readable claim,
 * with the date, origin and status of every supporting page underneath. */
private data class Claim(val topic:String,val text:String,val origin:String?,val destination:String?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun SourceSheet(book:Book,item:ItemEntity,now:Long) {
    if(item.travelEvidence==null)return
    val sources=remember(item.travelEvidence){item.stationSources()}
    if(sources==null){
        Caption("参考资料无法读取，请重新核对",C.error)
        return
    }
    // A cloud stop may carry only a geographic scope. It has no articles.
    if (sources.entries.isEmpty()) return
    val claims=remember(sources){sources.entries.groupBy{Claim(it.topic,it.fact,it.fromPlace,it.toPlace)}}
    val review=remember(book,item,now){EvidenceReview(book,item,sources,now)}
    val flags=remember(review){sources.entries.mapNotNull{review.reason(it)}.distinct().sorted()}
    var open by rememberSaveable(item.id){mutableStateOf(false)}
    Gap(12)
    Line()
    Row(Modifier.fillMaxWidth().testTag("open-station-sources")
        .clickable(role=Role.Button){open=true}.heightIn(min=54.dp).padding(top=10.dp,bottom=2.dp),
        verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){
            Text("参考资料 · ${claims.size} 条",color=journeyBlue,fontSize=14.sp,fontWeight=FontWeight.Medium)
            val warning=flags.firstOrNull()
            if(warning==null)Caption("查看检索日期和原文")
            else Caption(warning.label+if(flags.size>1)"等 · 点开核对" else " · 点开核对",C.error)
        }
        Icon(Icons.Outlined.KeyboardArrowRight,null,Modifier.size(20.dp),tint=muted)
    }
    if(!open)return
    val state=rememberModalBottomSheetState(skipPartiallyExpanded=true)
    ModalBottomSheet(onDismissRequest={open=false},sheetState=state,containerColor=C.surface) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.82f)){
            Row(Modifier.padding(start=20.dp,end=8.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)) {
                    Head("参考资料",19)
                    Text(item.title,fontSize=13.sp,color=muted,maxLines=2,overflow=TextOverflow.Ellipsis)
                }
                IconButton(onClick={open=false}){Icon(Icons.Outlined.Close,"关闭参考资料",tint=Ink)}
            }
            Line()
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("station-sources"),
                contentPadding=PaddingValues(start=20.dp,end=20.dp,bottom=24.dp)){
                item {
                    Gap(12)
                    Caption(if(sources.restored)"以下资料随行程导入，来源和内容需自行核对。"
                        else "摘要可能有误。点按域名可在浏览器中核对原文。")
                }
                items(claims.entries.toList()){(claim,pages)->
                    Gap(18)
                    Caption(listOfNotNull(claim.topic,claim.origin?.let{"$it → ${claim.destination}"}).joinToString(" · "),Blue)
                    Gap(4)
                    Text(claim.text,color=Ink,fontSize=15.sp,lineHeight=23.sp)
                    pages.forEach{entry->SourcePage(entry,review.reason(entry))}
                    Line()
                }
            }
        }
    }
}

@Composable private fun SourcePage(page:TravelEvidence,reason:ReviewReason?) {
    val ctx=LocalContext.current
    val host=remember(page.url){publicSourceHost(page.url)} ?: return
    Gap(10)
    reason?.let{Caption(it.label,C.error)}
    Caption(listOfNotNull("检索于 "+page.checked,page.applicableDate?.let{"适用 $it"}).joinToString(" · "))
    page.basis?.let{Caption(it)}
    page.pageTitle?.takeUnless{it==host}?.let{Caption(it)}
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="在浏览器查看原文"){
        ctx.openSource(page.url)
    }.heightIn(min=48.dp).padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
        Text(host,color=journeyBlue,fontSize=14.sp,lineHeight=20.sp,modifier=Modifier.weight(1f,fill=false))
        Spacer(Modifier.width(5.dp))
        Icon(Icons.Outlined.OpenInNew,null,Modifier.size(15.dp),tint=Blue)
    }
}
