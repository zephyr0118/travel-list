package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.publicSourceHost
import kotlinx.coroutines.launch

private enum class Pane(val label:String){GUIDE("攻略"), MAP("地图"), SOURCES("来源"), HISTORY("进展")}

/** Positions contain no travel text or URLs. Retained while opening a day,
 * editing a draft, changing the screen orientation or revisiting a result. */
internal class CloudReadingState {
    var tab:String?=null
    var day by mutableIntStateOf(0)
    val offsets=mutableMapOf<String,Pair<Int,Int>>()
    val tables=mutableMapOf<Int,Int>()
}

private fun GuideText.styled()=buildAnnotatedString{
    runs.forEach{run->
        if(run.strong)withStyle(SpanStyle(fontWeight=FontWeight.Bold)){append(run.text)}
        else append(run.text)
    }
}

@Composable private fun GuideLine(text:GuideText,size:Int=16,weight:FontWeight=FontWeight.Normal){
    Text(remember(text){text.styled()},fontSize=size.sp,lineHeight=(size+if(size>17)7 else 10).sp,
        letterSpacing=0.sp,color=Ink,fontWeight=weight)
}

@Composable private fun GuideTable(rows:List<List<GuideText>>,index:Int,state:CloudReadingState){
    val scroll=rememberScrollState(state.tables[index] ?: 0)
    DisposableEffect(state,index,scroll){onDispose{state.tables[index]=scroll.value}}
    val scale=LocalDensity.current.fontScale.coerceIn(.85f,2f)
    val widths=remember(rows,scale){
        rows.first().indices.map{col->
            val largest=rows.maxOf{r->r[col].plain.fold(0){sum,c->sum+if(c.code<128)8 else 15}}
            val maximum=if(col==0)151 else 248
            (22+(largest.coerceIn(44,maximum)*scale)).dp
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("cloud:guide-table")){
        val fit=widths.size==2 && maxWidth>=260.dp*scale
        val actual=if(fit){
            val first=minOf(widths[0],maxWidth*.40f)
            listOf(first,maxWidth-first)
        }else widths
        val total=actual.fold(0.dp){sum,w->sum+w}
        val extra=(maxWidth-total).coerceAtLeast(0.dp)
        val overflow=!fit && total>maxWidth
        Column(Modifier.fillMaxWidth()){
            Column(Modifier.fillMaxWidth().clip(Curve).border(.75.dp,C.outlineVariant,Curve).background(paper).horizontalScroll(scroll)){
                rows.forEachIndexed{r,cells->
                    Row(Modifier.background(when{
                        r==0->Tint
                        r%2==0->chalk
                        else->paper
                    })){
                        cells.forEachIndexed{c,value->
                            Text(remember(value){value.styled()},Modifier
                                .width(actual[c]+if(c==cells.lastIndex)extra else 0.dp)
                                .padding(horizontal=10.dp,vertical=9.dp),
                                color=if(r==0)coal else Ink,fontSize=14.sp,lineHeight=21.sp,
                                fontWeight=if(c==0 || r==0)FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
            if(overflow){
                Gap(5)
                Caption("左右滑动表格可查看其余列")
            }
        }
    }
}

@Composable private fun GuideParagraph(block:GuideBlock,index:Int,reading:CloudReadingState,links:List<CloudSource>,compactTitle:Boolean){
    val value=block.text
    Column(Modifier.fillMaxWidth().testTag("cloud:block-"+index)){
        if(block.kind==GuideType.TABLE)GuideTable(block.table,index,reading)
        else if(block.kind==GuideType.LINE)Line()
        else if(value!=null && value.plain.isNotBlank()){
            SelectionContainer{
                when(block.kind){
                    GuideType.HEADING->Column(Modifier.fillMaxWidth().semantics{heading()}){
                        if(block.level<=2 && index>0)Gap(7)
                        if(compactTitle)GuideLine(value,16,FontWeight.Medium)
                        else GuideLine(value,when(block.level){1->23;2->20;3->18;else->16},FontWeight.SemiBold)
                    }
                    GuideType.QUOTE->Row(Modifier.fillMaxWidth().clip(Curve).background(chalk).padding(14.dp)){
                        Text("“",fontSize=24.sp,color=muted,fontWeight=FontWeight.Bold)
                        Space(7)
                        Box(Modifier.weight(1f)){GuideLine(value,15)}
                    }
                    GuideType.LIST->Row(Modifier.fillMaxWidth()){
                        Text(block.prefix,Modifier.widthIn(min=23.dp).padding(end=5.dp),color=muted,
                            fontSize=16.sp,fontWeight=FontWeight.SemiBold,lineHeight=27.sp)
                        Box(Modifier.weight(1f)){GuideLine(value)}
                    }
                    else->GuideLine(value)
                }
            }
        }
        if(block.links.isNotEmpty()){
            val context=LocalContext.current
            var open by remember(block){mutableStateOf(false)}
            val refs=block.links.mapNotNull{links.getOrNull(it)}
            val host=refs.firstOrNull()?.url?.let(::publicSourceHost).orEmpty().removePrefix("www.")
            if(refs.isNotEmpty()){
                Row(Modifier.clip(Curve).clickable{open=!open}.heightIn(min=44.dp).padding(horizontal=4.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Icon(Icons.Outlined.Link,null,Modifier.size(17.dp),muted);Space(5)
                    Text(if(open)"收起引用" else host+if(refs.size>1)" 等 "+refs.size+" 条来源" else "",
                        color=muted,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(open)refs.forEach{ref->
                    Menu(ref.title,publicSourceHost(ref.url).orEmpty(),Icons.AutoMirrored.Rounded.OpenInNew){context.openSource(ref.url)}
                }
            }
        }
    }
}

@Composable private fun TableOfContents(blocks:List<GuideBlock>,index:Int,close:()->Unit,jump:(Int)->Unit){
    val headings=remember(blocks){blocks.withIndex().filter{
        it.value.kind==GuideType.HEADING && it.value.level<=3 && !it.value.text?.plain.isNullOrBlank()
    }}
    val active=headings.indexOfLast{it.index<=index}.coerceAtLeast(0)
    AiSheet(onDismissRequest=close,title={Head("攻略目录",21)},
        modifier=Modifier.testTag("cloud:outline-panel"),text={
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.72f),
            state=rememberLazyListState((active-1).coerceAtLeast(0)),contentPadding=PaddingValues(vertical=8.dp)){
            itemsIndexed(headings){i,heading->
                Row(Modifier.fillMaxWidth().clip(Curve).clickable{jump(heading.index)}
                    .heightIn(min=48.dp).padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.size(3.dp,17.dp).background(if(i==active)cyanLine else Color.Transparent,Curve))
                    Space(if(heading.value.level>=3)26 else 10)
                    Text(heading.value.text?.plain.orEmpty(),Modifier.weight(1f),
                        fontWeight=if(heading.value.level<=2 || i==active)FontWeight.SemiBold else FontWeight.Normal,
                        fontSize=if(heading.value.level<=2)17.sp else 15.sp,
                        color=if(i==active || heading.value.level<=2)coal else muted,lineHeight=23.sp)
                    Icon(Icons.Outlined.ChevronRight,null,Modifier.size(17.dp),tint=quiet)
                }
            }
        }
    })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun CloudReader(vm:MainViewModel,job:CloudJob,result:CloudResult,
                                     history:@Composable ()->Unit){
    val cloud=vm.cloud
    val state=remember(job.resultKey){cloud.reading(job.resultKey)}
    val blocks=result.blocks
    val compactTitle=remember(result){
        val draft=result.draft
        draft!=null && draft.days.isNotEmpty() && blocks.compactTripTitle(draft.tripName)
    }
    val notices=remember(result.notices){result.notices.guideNotices()}
    // The optional forecast sits between the introduction and the article.
    val firstBlock=if(result.weather.isEmpty())1 else 2
    val panes=remember(job.resultKey,blocks){
        listOfNotNull(Pane.GUIDE.takeIf{blocks.isNotEmpty()},Pane.MAP.takeIf{result.draft!=null},
            Pane.SOURCES.takeIf{result.sources.isNotEmpty() || result.checkedSources.isNotEmpty() ||
                result.stationLinks.isNotEmpty()},Pane.HISTORY)
    }
    var pane by rememberSaveable(job.resultKey){
        mutableStateOf(panes.firstOrNull{it.name==state.tab} ?: if(job.active || job.status=="waiting")Pane.HISTORY else panes.first())
    }
    var outline by rememberSaveable(job.resultKey){mutableStateOf(false)}
    var bookmark by rememberSaveable(job.resultKey){mutableStateOf<Pair<Int,Int>?>(null)}
    var expanded by rememberSaveable(job.resultKey){mutableStateOf(false)}
    var visited by rememberSaveable(job.resultKey){mutableStateOf(false)}
    var stations by rememberSaveable(job.resultKey){mutableStateOf(false)}
    var comparing by rememberSaveable(job.resultKey){mutableStateOf(false)}
    val context=LocalContext.current
    val focus=LocalFocusManager.current
    val scope=rememberCoroutineScope()
    val hasOutline=remember(blocks){blocks.count{it.kind==GuideType.HEADING && it.level<=3}>1}
    // Each mounted pane owns its list. A closing lazy layout can remeasure
    // against the next pane's content during disposal. Never copy those
    // transient indices back over the reader's explicit bookmark.
    val currentPane=pane
    val list=remember(state,currentPane){
        val start=state.offsets[currentPane.name]
        LazyListState(start?.first ?: 0,start?.second ?: 0)
    }
    DisposableEffect(state,currentPane,list){
        onDispose{
            if(pane==currentPane && currentPane!=Pane.HISTORY)
                state.offsets[currentPane.name]=bookmark ?: (list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        }
    }
    fun switchTo(target:Pane){
        if(pane==target)return
        if(pane!=Pane.HISTORY)state.offsets[pane.name]=bookmark ?:
            (list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        focus.clearFocus(force=true)
        outline=false
        bookmark=null
        pane=target
    }
    fun dismissOutline(target:Pair<Int,Int>?){
        outline=false
        bookmark=target
        if(target==null)return
        // The Android back key restores keyboard focus after the modal
        // closes. Wait until the sheet has left the window before restoring
        // the article, so a focused table cannot scroll itself into view.
        scope.launch{
            withFrameNanos{}
            focus.clearFocus(force=true)
            withFrameNanos{}
            if(pane==Pane.GUIDE && !outline && bookmark==target){
                list.scrollToItem(target.first,target.second)
                bookmark=null
            }
        }
    }
    SideEffect{state.tab=pane.name}
    // On a rotated phone the title, tabs and separate outline bar used
    // half the screen. Keep the outline available in the tab row instead.
    val window=LocalWindowInfo.current.containerSize
    val density=LocalDensity.current
    val width=window.width/density.density
    val crowding=width<105+56*density.fontScale+panes.size*(30*density.fontScale+10)
    val compactTabs=crowding && density.fontScale>=1.55f && width<112+panes.size*(28*density.fontScale+5)
    fun openOutline(){
        bookmark=list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        outline=true
    }
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(horizontal=if(compactTabs)3.dp else 10.dp,vertical=3.dp),verticalAlignment=Alignment.CenterVertically){
            if(pane==Pane.GUIDE && hasOutline){
                IconButton(onClick=::openOutline,modifier=Modifier.testTag("cloud:outline")){
                    Icon(Icons.Outlined.Menu,"攻略目录",Modifier.size(21.dp),tint=coal)
                }
            }
            panes.forEach{entry->
                AiTab(entry.label,entry==pane,
                    Modifier.weight(1f).testTag("cloud:tab-"+entry.name.lowercase()),compact=compactTabs){switchTo(entry)}
            }
            if(result.draft!=null){
                if(!compactTabs)Space(6)
                val label=if(job.trip==null && !job.replacingDraft && !job.adoptedCurrent && !job.imported)
                    "编辑草稿" else job.primaryAction()
                val editDay={ cloud.preview(job,(state.day-1).coerceAtLeast(0)) }
                if(crowding)FilledIconButton(onClick=editDay,enabled=!job.replacingDraft,
                    colors=IconButtonDefaults.filledIconButtonColors(containerColor=coal,contentColor=paper)){
                    Icon(when{
                        job.replacingDraft->Icons.Rounded.Refresh
                        job.adoptedCurrent->Icons.Rounded.Map
                        else->Icons.Rounded.Edit
                    },contentDescription=label)
                }else TripCapsule(label,null,height=38,black=true,enabled=!job.replacingDraft){editDay()}
            }
        }
        Line()
        if((job.active || job.failure.isNotEmpty() || job.needsResult) && pane!=Pane.HISTORY)
            Row(Modifier.fillMaxWidth().clickable{switchTo(Pane.HISTORY)}.background(chalk)
                .padding(horizontal=16.dp,vertical=9.dp)){
                val hint=when{
                    job.failure.isNotEmpty()->"同步未完成，当前显示本机已保存的内容"
                    job.replacingDraft && job.status=="completed" && job.resultVersion==job.version->"此处是阶段稿，正在核验完整成稿"
                    else->job.label+" · 当前展示第 "+job.resultVersion+" 版"
                }
                Caption(hint+"，点按查看进度",Blue)
            }
        if(pane==Pane.HISTORY){
            history()
        }else key(pane,job.resultKey){
            if(pane==Pane.GUIDE && hasOutline){
                if(outline)TableOfContents(blocks,(bookmark?.first ?: state.offsets[Pane.GUIDE.name]?.first ?: 0)-firstBlock,
                    {dismissOutline(bookmark)}){
                    dismissOutline((it+firstBlock) to 0)
                }
            }
            val readingTop by remember(list){derivedStateOf{
                list.firstVisibleItemIndex==0 && list.firstVisibleItemScrollOffset==0 && !list.isScrollInProgress
            }}
            LazyColumn(Modifier.fillMaxSize().testTag("cloud:detail"),
                state=list,contentPadding=PaddingValues(horizontal=20.dp,vertical=12.dp),
                verticalArrangement=Arrangement.spacedBy(11.dp)){
                when(currentPane){
                    Pane.GUIDE->{
                        item{
                            if(job.status=="unknown"){
                                Caption("规划中断，计费结果未知。以下为已保存的内容，未自动重试。",Blue)
                                Gap(8)
                            }
                            notices.lead?.let{note->
                                Text(note,fontSize=14.sp,lineHeight=21.sp,
                                    color=if(note.startsWith("未自动落点"))Blue else C.error)
                                Gap(8)
                            }
                            CloudLead(vm,job,result,state,readingTop){day->
                                state.day=day
                                state.offsets.remove(Pane.MAP.name)
                                switchTo(Pane.MAP)
                            }
                            if(result.changes.isNotEmpty()){
                                var changed by rememberSaveable(job.resultKey){mutableStateOf(false)}
                                Row(Modifier.fillMaxWidth().heightIn(min=44.dp).clip(Curve).clickable{changed=!changed},
                                    verticalAlignment=Alignment.CenterVertically){
                                    Text("本次变化",color=coal,fontSize=14.sp,fontWeight=FontWeight.Medium)
                                    Space(10)
                                    Text(if(changed)"收起" else result.changes.first(),Modifier.weight(1f),
                                        maxLines=1,overflow=TextOverflow.Ellipsis,color=Sub,fontSize=13.sp)
                                    Icon(if(changed)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                        null,Modifier.size(18.dp),tint=muted)
                                }
                                if(changed)result.changes.forEach{Gap(5);Caption(it,Ink)}
                            }
                            if(job.sensitive || job.imported)
                                Caption("个人笔记只作体验参考。票价、预约和营业安排请再核对运营方公告。")
                            if(notices.more.isNotEmpty()){
                                Gap(9)
                                Row(Modifier.fillMaxWidth().clip(Curve).clickable{expanded=!expanded}
                                    .background(chalk).heightIn(min=48.dp).padding(horizontal=12.dp,vertical=9.dp),
                                    verticalAlignment=Alignment.CenterVertically){
                                    Text("出发前再核对 "+notices.more.size+" 项",Modifier.weight(1f),color=Ink,fontSize=14.sp)
                                    Caption(if(expanded)"收起" else "查看",Blue)
                                }
                                if(expanded)notices.more.forEach{Gap(5);Caption(it)}
                            }
                        }
                        if(result.weather.isNotEmpty())item("weather"){WeatherPanel(result.weather)}
                        itemsIndexed(blocks,key={i,_->"guide-"+i}){i,block->
                            GuideParagraph(block,i,state,result.sources,i==0 && compactTitle)
                        }
                        item{
                            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                                if(result.draft!=null && job.confirmedFinal)ShareGuide(vm,job,result)
                                Action("复制攻略",Icons.Rounded.ContentCopy){vm.copyTravelText(result.withWeatherCredit())}
                                if(Pane.SOURCES in panes)Action("查看来源"){switchTo(Pane.SOURCES)}
                                Action("回到开头"){scope.launch{list.scrollToItem(0)}}
                            }
                        }
                    }
                    Pane.MAP->{
                        item{CloudOverview(vm,job,result,state)}
                        item{CloudGallery(vm,job,result)}
                        if(result.draft!=null && job.confirmedFinal)item{ShareGuide(vm,job,result)}
                    }
                    Pane.SOURCES->{
                        item{
                            AiSection("资料来源")
                            Gap(6)
                            Caption(result.brief.overview())
                            Gap(6)
                            Caption("个人笔记仅作体验参考，营业时间与临时变更以运营方公告为准。")
                            Gap(9)
                        }
                        if(result.reading.isNotEmpty()){
                            val conflicts=result.reading.count{it.conflicting}
                            item{
                                Menu("多份资料对照 · "+result.reading.size+" 处",
                                    if(comparing)"收起" else if(conflicts>0)conflicts.toString()+" 处有不同说法，点开比对"
                                        else "按原资料序号和段落回看"){comparing=!comparing}
                                if(comparing)Caption("按选中的资料定位线索。日期取自原文，不代表核实日期，截图按识别后的段落编号。")
                            }
                            if(comparing)items(result.reading){subject->
                                Gap(12)
                                Head(subject.title,16)
                                if(subject.conflicting)Caption("不同资料提到开放和关闭，请核对适用日期和官方公告。",C.error)
                                for(ref in subject.references){Gap(4);Caption(ref.label())}
                                Gap(8)
                            }
                        }
                        item{
                            if(result.sources.isNotEmpty())Head("攻略引用 · "+result.sources.size,17)
                            else Caption("这份攻略没有附直接引用的公开网页。")
                        }
                        itemsIndexed(result.sources,key={_,s->s.url}){i,source->
                            val domain=publicSourceHost(source.url).orEmpty()
                            Menu((i+1).toString()+"  "+source.title,domain.takeUnless{it==source.title}.orEmpty(),
                                Icons.AutoMirrored.Rounded.OpenInNew){context.openSource(source.url)}
                        }
                        if(result.stationLinks.isNotEmpty()){
                            item{Menu("地图与场馆参考",result.stationLinks.size.toString()+" 条 · "+
                                if(stations)"收起" else "查看位置与运营方入口"){stations=!stations}}
                            if(stations)items(result.stationLinks,key={it.url}){s->
                                Menu(s.title,publicSourceHost(s.url).orEmpty(),Icons.AutoMirrored.Rounded.OpenInNew){context.openSource(s.url)}
                            }
                        }
                        if(result.checkedSources.isNotEmpty()){
                            item{
                                Menu("检索时查过的页面",result.checkedSources.size.toString()+" 条 · "+
                                    if(visited)"收起" else "点按展开"){visited=!visited}
                                if(visited)Caption("这些页面只记录检索范围。攻略没有直接引用，页面内容仍需核实。")
                            }
                            if(visited)items(result.checkedSources,key={it.url}){s->
                                Menu(s.title,publicSourceHost(s.url).orEmpty(),Icons.AutoMirrored.Rounded.OpenInNew){context.openSource(s.url)}
                            }
                        }
                    }
                    else->Unit
                }
            }
        }
    }
}
