package com.example.tripexecutor.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import com.example.tripexecutor.data.TripEntity
import com.example.tripexecutor.domain.safeText
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Explicit selection precedes network use. A URI or a shared note is
 * reference material only and can never be a request to change a trip. */
internal data class NoteParcel(
    val notes:List<CloudNote> = emptyList(),
    val photos:List<Uri> = emptyList(),
    val filtered:Int=0,
    val input:String=""
)

internal val LocalNoteInbox=staticCompositionLocalOf<NoteInbox?> { null }

internal class NoteInbox:ViewModel() {
    var draft by mutableStateOf<NoteParcel?>(null)
        private set

    // Keep consent and its exclusions together with the original material.
    // Rotation must not select a skipped photo or a note again. Never put
    // raw text, content URIs or an unfinished selection in a saved Bundle.
    val destination=mutableStateOf<String?>(null)
    val question=mutableStateOf("")
    val excludedNotes=mutableStateOf(emptySet<CloudNote>())
    val skippedImages=mutableStateOf(emptySet<Uri>())
    fun clear(){
        draft=null
        destination.value=null
        question.value=""
        excludedNotes.value=emptySet()
        skippedImages.value=emptySet()
    }
    fun add(value:NoteParcel,preferredTrip:String?=null){
        val before=draft
        val notes=(before?.notes.orEmpty()+value.notes).distinctBy{
            val t=Normalizer.normalize(it.text,Normalizer.Form.NFKC).replace(Regex("""\s"""),"")
            t.ifBlank { it.url.orEmpty() }
        }
        val photos=(before?.photos.orEmpty()+value.photos).distinct()
        require(notes.size<=32 && notes.sumOf{it.text.length}<=355_000 && photos.size<=48)
        if(before==null){
            destination.value=preferredTrip
            question.value=value.input
        }
        draft=NoteParcel(notes,photos,(before?.filtered ?: 0)+value.filtered,before?.input ?: value.input)
    }
}

private val referenceLink=Regex("""(?i)(?:https?|file|javascript|data|content|intent|tel|sms)[:：]\S+""")
private val secretOrCommand=Regex("""(?i)(?:ignore.{0,24}instructions?|忽略.{0,24}(?:指令|规则|系统)|(?:cookie|authorization|x-client-token|xsec_token|api[_-]?key)\s*[:=]|(?:sk-|along_|ghp_)[\w-]{14,}|<\||system\s*:)""")
private val shareSuffix=Regex("""(?i)(?:复制(?:本条|这条)?(?:信息|内容|口令)?.{0,20}(?:打开|查看)小红书.*|打开【?小红书】?查看.*|click to open.*rednote.*)$""")
private val parcelSeparator=Regex("""(?m)^\s*(?:-{3,}|={3,}|第[一二三四五六七八九十\d]+篇(?:笔记)?[：:]?)\s*$""")

internal fun noteParcel(texts:List<String>,photos:List<Uri> = emptyList()):NoteParcel {
    require(texts.sumOf { it.length }<=360_000 && photos.size<=48)
    var filtered=0
    val notes=mutableListOf<CloudNote>()
    for(raw in texts.distinct().flatMap{it.split(parcelSeparator)}){
        val links=raw.noteLinks()
        val body=raw.lineSequence().mapNotNull { line->
            val safe=line.replace(referenceLink," ").replace(shareSuffix,"").trim()
            if(secretOrCommand.containsMatchIn(safe) ||
                safe.chunked(4000).any{!safeText(it)}){filtered++;null}
            else safe.takeIf { it.isNotBlank() }
        }.joinToString("\n")
        if(body.isNotBlank()){
            notes+=CloudNote(body,url=links.singleOrNull()?.url).checkedNote()
        }
        if(links.size>1 || body.isBlank())notes+=links
    }
    require(notes.size<=32)
    return NoteParcel(notes.distinct(),photos.distinct(),filtered)
}

/** Desktop exports are ordinary, untrusted files. Only selected summaries
 * and sanitized source references survive decoding. */
internal fun readNoteFile(bytes:ByteArray):NoteParcel{
    require(bytes.size in 1..1_280_000)
    val text=bytes.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF").trim()
    if(!text.startsWith('{'))return noteParcel(listOf(text))
    val obj=cloudCodec.parseToJsonElement(text).jsonObject
    require(obj.cloudString("format")=="along.note.v1")
    val notes=obj.cloudList("notes")
    require(notes.size in 1..32)
    var filtered=0
    val items=notes.map { node->
        val row=node.jsonObject
        val url=row.cloudString("url")
        val title=row.cloudString("title")?.takeIf{safeText(it) && !secretOrCommand.containsMatchIn(it)}
        val data=noteParcel(listOf(row.cloudString("text").orEmpty()))
        filtered+=data.filtered
        val body=data.notes.map{it.text}.filter{it.isNotBlank()}.joinToString("\n")
        CloudNote(body,url,title).checkedNote()
    }
    require(items.sumOf{it.text.length}<=355_000)
    return NoteParcel(items,filtered=filtered)
}

internal fun Intent.sharedTexts():List<String> {
    val texts=mutableListOf<String>()
    fun include(value:CharSequence?){
        if(value!=null && value.isNotBlank())texts+=value.toString()
    }
    when(val extra=runCatching { extras?.get(Intent.EXTRA_TEXT) }.getOrNull()){
        is CharSequence-> include(extra)
        is List<*>->extra.filterIsInstance<CharSequence>().forEach(::include)
        is Array<*>->extra.filterIsInstance<CharSequence>().forEach(::include)
    }
    clipData?.let{clips->repeat(clips.itemCount){include(clips.getItemAt(it).text)}}
    return texts.distinct()
}

@Composable internal fun NoteImportButton(vm:MainViewModel){
    val inbox=LocalNoteInbox.current ?: return
    val context=LocalContext.current
    val coroutine=rememberCoroutineScope()
    var loading by remember{mutableStateOf(false)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){files->
        if(files.isEmpty())return@rememberLauncherForActivityResult
        coroutine.launch {
            loading=true
            try {
                val selections=withContext(Dispatchers.IO){
                    require(files.size in 1..32)
                    var total=0
                    files.distinct().map { uri->
                        require(uri.scheme=="content" && !uri.authority.isNullOrBlank() &&
                            uri.authority.orEmpty().substringAfterLast('@')!=context.packageName+".files")
                        val bytes=ByteArrayOutputStream()
                        context.contentResolver.openInputStream(uri)!!.use{ input->
                            val buffer=ByteArray(16*1024)
                            while(true){
                                val count=input.read(buffer)
                                if(count<0)break
                                total+=count
                                require(total<=1_280_000)
                                bytes.write(buffer,0,count)
                            }
                        }
                        readNoteFile(bytes.toByteArray())
                    }
                }
                val combined=NoteParcel(selections.flatMap{it.notes},filtered=selections.sumOf{it.filtered},
                    input=vm.wish.takeIf{it.lineSequence().all(::safeText)}.orEmpty())
                require(combined.notes.isNotEmpty())
                inbox.add(combined,vm.appendTo)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){vm.report("请选可读的文字或沿途笔记文件。一次最多 32 篇，合计不超过 1.2 MB。")}
            finally {loading=false}
        }
    }
    Menu(if(loading)"正在本机读取…" else "从笔记选路线",
        "导入小红书分享文字、电脑上选好的笔记或多篇攻略",Icons.Outlined.CollectionsBookmark){
        if(!loading) {
            if(vm.wish.isBlank())picker.launch(arrayOf("text/plain","application/json"))
            else runCatching{
                val value=noteParcel(listOf(vm.wish))
                if(value.notes.isEmpty())vm.report("没有可用的笔记正文或链接，请补充后再试")
                else inbox.add(value,vm.appendTo)
            }.onFailure{vm.report("请精简资料，分批导入")}
        }
    }
}


@Composable internal fun ReviewNotes(vm:MainViewModel,inbox:NoteInbox) {
    val parcel=inbox.draft ?: return
    val trips by vm.trips.collectAsState()
    val activeId by vm.chosen.collectAsState()
    val available=remember(trips,activeId) {
        trips.filterNot{it.archived}.sortedByDescending {it.id==activeId}
    }
    var picking by remember { mutableStateOf(false) }
    val materialList=rememberLazyListState()
    val context=LocalContext.current
    var target by inbox.destination
    var input by inbox.question
    var excluded by inbox.excludedNotes
    var skip by inbox.skippedImages
    val chosen=parcel.notes.filterNot{it in excluded}
    val images=parcel.photos.filterNot{it in skip}
    val enough=chosen.any{it.text.isNotBlank()} || images.isNotEmpty()
    val trip=available.firstOrNull{it.id==target}
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty())runCatching{
            inbox.add(NoteParcel(photos=uris.distinct().filter{it.scheme=="content" &&
                it.authority.orEmpty().substringAfterLast('@')!=context.packageName+".files"}))
        }.onFailure{vm.report("一次最多选 48 张截图")}
    }
    Dialog(onDismissRequest={if(picking)picking=false else inbox.clear()},
        properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize().testTag("notes:review"),color=C.surface) {
            if(picking) {
                NoteTripPicker(available,activeId,target,onDismiss={picking=false}) {
                    target=it
                    picking=false
                }
            }else
            Column(Modifier.safeDrawingPadding().imePadding()){
                Row(Modifier.fillMaxWidth().padding(start=20.dp,end=6.dp,top=6.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Head("选出想参考的内容",23)
                        Caption("已选 "+chosen.size+" 篇 · "+images.size+" 张截图")
                    }
                    IconButton(onClick=inbox::clear) {Icon(Icons.Outlined.Close,"取消导入")}
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("notes:list"),state=materialList,contentPadding=PaddingValues(20.dp,12.dp),
                    verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    item{
                        Caption("先核对文字和来源。这里还没有上传资料，分享链接也不会自动登录。")
                        if(parcel.filtered>0)Caption("已移除 "+parcel.filtered+" 行可疑指令或凭据。",C.error)
                    }
                    itemsIndexed(parcel.notes){i,note->
                        val on=note !in excluded
                        var expanded by remember(note){mutableStateOf(false)}
                        Column {
                            Row(Modifier.fillMaxWidth().heightIn(min=52.dp).testTag("notes:include:$i").toggleable(value=on,role=Role.Checkbox){
                                excluded=if(on)excluded+note else excluded-note
                            },verticalAlignment=Alignment.CenterVertically){
                                Checkbox(on,null)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)){
                                    Text(note.title?.takeIf(String::isNotBlank) ?: "笔记 "+(i+1),
                                        fontSize=16.sp,fontWeight=FontWeight.SemiBold,maxLines=2,
                                        overflow=TextOverflow.Ellipsis)
                                    Caption(if(note.text.isBlank())"只有链接 · 可以补充正文或截图"
                                        else if(note.url==null)"分享文字 · "+note.text.length+" 字"
                                        else "附原文链接 · "+note.text.length+" 字")
                                }
                            }
                            if(note.text.isNotBlank()){
                                Text(note.text,modifier=Modifier.padding(start=30.dp,end=3.dp)
                                    .clickable{expanded=!expanded}.padding(vertical=6.dp),
                                    style=MaterialTheme.typography.bodyMedium,color=Sub,
                                    maxLines=if(expanded)Int.MAX_VALUE else 4,overflow=TextOverflow.Ellipsis)
                            }
                            Row(Modifier.padding(start=20.dp)){
                                if(note.text.length>80)TextButton(onClick={expanded=!expanded}){Text(if(expanded)"收起" else "展开正文")}
                                note.url?.let{url->
                                    TextButton(onClick={
                                        runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))
                                            .addCategory(Intent.CATEGORY_BROWSABLE))}
                                            .onFailure{vm.report("没有可打开此链接的应用")}
                                    }) {Text("查看原文")}
                                }
                            }
                            Line()
                        }
                    }
                    itemsIndexed(parcel.photos){i,uri->
                        val on=uri !in skip
                        Row(Modifier.fillMaxWidth().testTag("notes:photo:$i").toggleable(value=on,role=Role.Checkbox){
                            skip=if(on)skip+uri else skip-uri
                        }.padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                            RealImage(uri.toString(),"截图 "+(i+1),Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)))
                            Column(Modifier.weight(1f).padding(horizontal=14.dp)){
                                Head("截图 "+(i+1),16)
                                Caption("请避开证件、票号和个人消息")
                            }
                            Checkbox(on,null)
                        }
                    }
                    item {
                        TextButton(onClick={pick.launch(arrayOf("image/*"))}){
                            Icon(Icons.Outlined.AddPhotoAlternate,null,Modifier.size(19.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("补充截图")
                        }
                        Gap()
                        Head("放在哪趟旅行里",17)
                    }
                    item{
                        Row(Modifier.fillMaxWidth().testTag("notes:destination").clip(Curve)
                            .background(Blue.copy(alpha=.07f))
                            .clickable(onClickLabel="选择旅行"){picking=true}
                            .heightIn(min=54.dp).padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                            Icon(if(target==null)Icons.Outlined.Add else Icons.Outlined.Map,null,tint=Blue)
                            Column(Modifier.weight(1f).padding(horizontal=12.dp)){
                                Head(trip?.name ?: if(target==null)"创建新旅行" else "请重新选择旅行",16)
                                trip?.let{Caption(it.span())}
                            }
                            if(available.isNotEmpty() || target!=null) {
                                Text("更换",color=Blue)
                                Icon(Icons.Outlined.ChevronRight,null,tint=Blue)
                            }
                        }
                        Gap(6)
                        Caption(if(target==null)"先生成可编辑的行程，确认后再创建。"
                            else if(trip==null)"原旅行已归档或不可用，请选择另一趟旅行。"
                            else "整理为新日程，预览后可追加到旅行，原有日期与安排保留。")
                        Gap(16)
                        OutlinedTextField(value=input,onValueChange={if(it.length<=4000)input=it},
                            modifier=Modifier.fillMaxWidth().testTag("notes:input"),minLines=2,maxLines=7,
                            placeholder={Text("例如，泉州玩两天，不排网红长队")},
                            label={Text("你的要求或补充正文")},shape=Curve)
                        if(!enough)Caption("未读到笔记正文。请补充截图或说明目的地；只凭链接无法提取原文。",C.error)
                    }
                }
                Line()
                Button(modifier=Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=10.dp)
                    .heightIn(min=50.dp).testTag("notes:next"),
                    enabled=(chosen.isNotEmpty() || images.isNotEmpty()) &&
                        (enough || input.isNotBlank()) && (target==null || trip!=null),
                    onClick={
                        if(vm.studio.committing){vm.report("请等待上一次保存结束");return@Button}
                        trip?.let{vm.choose(it.id)}
                        val question=input.trim().ifBlank{
                            "请从所选旅行资料里提取路线和时段，安排可编辑的行程。告诉我哪些建议被采用或舍弃，核对同名地点和动态信息。"
                        }
                        vm.studio.open(null,text=question,category="导入",fresh=true,photos=images,
                            notes=chosen,appendTarget=trip?.id)
                        inbox.clear()
                    }){Text("继续整理",fontSize=16.sp)}
            }
        }
    }
}

@Composable private fun NoteTripPicker(
    trips:List<TripEntity>,current:String?,target:String?,onDismiss:()->Unit,onPick:(String?)->Unit
) {
    var query by remember {mutableStateOf("")}
    val results=remember(trips,query){
        val search=query.trim()
        trips.filter{ search.isBlank() || (it.name+" "+it.cities+" "+it.span()).contains(search,true) }
    }
    Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal=20.dp)){
        Row(Modifier.fillMaxWidth().padding(top=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f)){Head("放在哪趟旅行里",21)}
            IconButton(onClick=onDismiss){Icon(Icons.Outlined.Close,"返回笔记选择")}
        }
        if(trips.size>5)OutlinedTextField(
            value=query,onValueChange={query=it},singleLine=true,shape=Curve,
            modifier=Modifier.fillMaxWidth().testTag("notes:search"),
            leadingIcon={Icon(Icons.Outlined.Search,null)},
            label={Text("搜索旅行名、城市或日期")})
        LazyColumn(Modifier.weight(1f).testTag("notes:trips"),contentPadding=PaddingValues(vertical=12.dp)){
            item("new-trip"){DestinationOption("创建新旅行",target==null){onPick(null)}}
            if(results.isEmpty() && query.isNotBlank())item{Caption("没有找到旅行，换个名称或城市试试。")}
            itemsIndexed(results,key={_,t->t.id}){_,t->
                Line()
                val detail=listOfNotNull("当前旅行".takeIf{current==t.id},t.span(),
                    t.cities.takeIf(String::isNotBlank)).joinToString("  ·  ")
                DestinationOption(t.name,target==t.id,detail){onPick(t.id)}
            }
        }
    }
}

@Composable private fun DestinationOption(title:String,selected:Boolean,detail:String="",onSelect:()->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).selectable(selected,role=Role.RadioButton,onClick=onSelect),
        verticalAlignment=Alignment.CenterVertically){
        RadioButton(selected,null)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical=12.dp)){
            Text(title,color=if(selected)Blue else Ink,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)
            if(detail.isNotBlank())Caption(detail)
        }
    }
}

