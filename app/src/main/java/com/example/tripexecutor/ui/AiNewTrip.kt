package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.safeText
import com.example.tripexecutor.domain.overridesSolo
import com.example.tripexecutor.provider.CityAtlas
import com.example.tripexecutor.provider.PlaceAreas
import com.example.tripexecutor.provider.loadPublicCovers
import kotlinx.coroutines.*
import java.time.LocalDate

internal data class AiPlace(val name:String,val city:String="")
private val placeSaver=listSaver<List<AiPlace>,String>(
    save={rows->rows.flatMap{listOf(it.name,it.city)}},
    restore={values->values.chunked(2).mapNotNull{if(it.size==2)AiPlace(it[0],it[1])else null}}
)

/** Choosing a chip is optional. Keep the original free-form request intact
 * and only add information the traveller explicitly selected. */
internal data class AiJourney(
    val query:String,
    val destinations:List<String>,
    val start:String?,
    val count:Int?,
    val places:List<AiPlace>
){
    fun request()=buildList<String>{
        if(destinations.isNotEmpty())add("目的地 "+destinations.joinToString(" → "))
        if(query.isNotBlank())add(query.trim())
        if(start!=null)add(start+" 出发")
        if(count!=null)add("共 "+count+" 天")
        val towns=(destinations+places.map{it.city}).filter{it.isNotBlank()}.distinct()
        if(places.isNotEmpty())add("想去的地点 "+places.distinct().joinToString("、"){
            if(it.city.isNotBlank() && towns.size>1)it.city+"·"+it.name else it.name
        })
    }.joinToString("\n")

    /** Manual creation uses the same transactional draft importer as the
     * checked itinerary. Places stay in 待计划 until assigned to a day. */
    fun manual(name:String,city:String?,zone:String?):StructuredItinerary{
        val length=count ?: 1
        require(length in 1..366)
        val first=start?.let(LocalDate::parse)
        val pending=places.distinct().map{place->
            ParsedItem(title=place.name,city=place.city.ifBlank{city},alternative=true,
                sourceText=place.name,selected=true)
        }
        return StructuredItinerary(tripName=name.trim(),startDate=start,timezone=zone ?: "Asia/Shanghai",
            days=List(length){index->
                ParsedDay(index+1,date=first?.plusDays(index.toLong())?.toString(),
                    city=city,items=if(index==0)pending else emptyList())
            })
    }
}

@Composable internal fun AiNewTrip(vm:MainViewModel,addPhoto:(String)->Unit){
    val preferences=remember{vm.context.getSharedPreferences("travel-style",0)}
    var solo by remember {mutableStateOf(preferences.getBoolean("solo",false))}
    var towns by rememberSaveable{mutableStateOf(listOf<String>())}
    var places by rememberSaveable(stateSaver=placeSaver){mutableStateOf(emptyList<AiPlace>())}
    var start by rememberSaveable{mutableStateOf<String?>(null)}
    var count by rememberSaveable{mutableStateOf<Int?>(null)}
    var dialog by rememberSaveable{mutableStateOf("")}
    val focus=LocalFocusManager.current
    val typing=WindowInsets.ime.getBottom(LocalDensity.current)>0
    var searching by remember{mutableStateOf(false)}
    val short=LocalConfiguration.current.screenHeightDp<490
    val raw=vm.wish
    val query=raw.trim()
    val indexed by CityAtlas.indexed.collectAsState()
    val candidate=remember(query,indexed){if(query.length in 1..120)CityAtlas.city(query) else null}
    val exact=candidate?.takeIf{it.removeSuffix("市")==query.removeSuffix("市")}
    val choices=(towns+listOfNotNull(exact)).distinct()
    val city=choices.firstOrNull()
    val zone=city?.let(CityAtlas::forecastZone)
    val hasInput=query.isNotBlank() || towns.isNotEmpty() || places.isNotEmpty()
    val journey=remember(raw,towns,start,count,places){AiJourney(raw,towns,start,count,places)}
    val title=if(towns.isNotEmpty())towns.joinToString(" → ")+(count?.let{it.toString()+"日游"} ?: "")
        else query.lineSequence().firstOrNull{it.isNotBlank()}?.trim() ?: "我的旅行"
    fun show(target:String){focus.clearFocus();dialog=target}
    fun plan(){
        focus.clearFocus()
        if(vm.busy || vm.saving)return
        when{
            hasInput->vm.planWish(journey.request(),solo)
            vm.studio.busy->vm.studio.open(vm.studio.owner)
            else->vm.studio.open(null,fresh=true)
        }
    }
    fun addDestination(value:String){
        val destination=value.trim()
        if(destination.isBlank() || destination in towns)return
        towns=towns+destination
        // Only an explicit pick consumes the typed prefix. Sending a natural
        // language request keeps the original message and all its constraints.
        vm.wish=""
        focus.clearFocus()
    }
    Column(Modifier.fillMaxSize().background(aiBackdrop)){
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal=21.dp)){
            Gap(when{short->12;typing && LocalConfiguration.current.screenHeightDp<630->32;else->66})
            Head("你想去哪里？",22)
            Gap(17)
            AiDestinationField(raw,towns,{vm.wish=it},{towns=towns-it},{searching=it},::plan)
            val match=query.takeIf{it.length in 1..48 && !it.contains('\n') &&
                it !in towns && it.none{c->c in "，,。！？!?"} && safeText(it)}
            val areas=remember(match,indexed){
                if(indexed && match!=null)aiAreaMatches(match,PlaceAreas.all())
                else emptyList()
            }
            if(match!=null)AiDestinationMatches(match,candidate,areas,towns,::addDestination)
            // Keep the first location search focused on the available matches.
            // Free text and existing itinerary choices remain directly editable.
            val pickingCity=searching && match!=null && towns.isEmpty() && places.isEmpty() &&
                (areas.isNotEmpty() || exact!=null)
            if(hasInput && !pickingCity || start!=null || count!=null){
                Gap(32)
                Head("你想去多久？",21)
                Gap(13)
                val dates=when{
                    start!=null && count!=null->start+"  至  "+LocalDate.parse(start).plusDays(count!!.toLong()-1)
                    count!=null->count.toString()+" 天"
                    else->null
                }
                AiJourneyChoice("ai:dates",Icons.Outlined.CalendarToday,dates,"开始日期-结束日期"){show("日期")}
                Gap(42)
                Head("选择想去的地点",21)
                Gap(13)
                if(places.isEmpty())AiJourneyChoice("ai:places",Icons.Outlined.AddLocationAlt,null,
                    "热门地点推荐"){show("地点")}
                else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(paper)
                    .padding(start=12.dp,end=12.dp,bottom=9.dp)){
                    Row(Modifier.fillMaxWidth().testTag("ai:places").clip(Curve)
                        .clickable(role=Role.Button){show("地点")}.heightIn(min=56.dp)
                        .padding(horizontal=7.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Outlined.AddLocationAlt,null,Modifier.size(22.dp),tint=coal)
                        Space(11)
                        Text("已选 "+places.size+" 个地点",Modifier.weight(1f),fontSize=16.sp,
                            fontWeight=FontWeight.SemiBold,color=coal)
                        Icon(Icons.Outlined.ChevronRight,"编辑已选地点",Modifier.size(18.dp),tint=quiet)
                    }
                    places.take(3).forEach{spot->key(spot){AiPlaceTile(spot){show("地点")}}}
                    if(places.size>3)Action("查看全部地点"){show("地点")}
                }
                if(places.isNotEmpty()){
                    Gap(9)
                    Caption("直接创建时，所选地点会保存在待计划。")
                }
            }
            if(!typing){
                Gap(if(hasInput)12 else 26)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.SpaceBetween){
                    Action("粘贴攻略",Icons.Outlined.ContentPaste){
                        val text=journey.request()
                        vm.newWish(true)
                        vm.wish=text
                    }
                    IconButton(onClick={addPhoto(journey.request())}){
                        Icon(Icons.Outlined.AddPhotoAlternate,"识别图片",Modifier.size(22.dp),tint=coal)
                    }
                    VoiceButton{vm.wish=raw+it}
                    IconButton(onClick={show("更多方式")}){
                        Icon(Icons.Outlined.MoreHoriz,"更多方式",Modifier.size(24.dp),tint=coal)
                    }
                }
            }
            if(vm.answer.isNotBlank())Caption(vm.answer,C.error)
            Gap(22)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=if(typing)5.dp else 14.dp),
            verticalAlignment=Alignment.CenterVertically){
            val enabled=!vm.saving && !vm.busy
            TripCapsule("AI帮我规划",JourneyIcons.assistant,Modifier.weight(1f)
                .testTag("ai:plan").semantics{contentDescription="发送"},enabled=enabled,perform=::plan)
            Space(if(LocalConfiguration.current.screenWidthDp>=375 && LocalDensity.current.fontScale<=1.15f)34 else 16)
            TripCapsule(if(hasInput)"确认创建" else "自己安排",null,
                Modifier.weight(1f).testTag("ai:manual"),black=true,enabled=enabled){
                if(hasInput)show("创建")else vm.go("自己安排")
            }
        }
    }
    when(dialog){
        "日期"->AiTravelDates(start,count,zone,{dialog=""}){from,days->start=from;count=days;dialog=""}
        "地点"->AiPlaces(choices,places,{dialog=""}){places=it;dialog=""}
        "创建"->{
            var name by rememberSaveable{mutableStateOf(title)}
            AiSheet(onDismissRequest={dialog=""},title={Head("创建旅行")},scrollBody=true,text={
                Column(Modifier.fillMaxWidth()){
                    AiField(name,"旅行名",Modifier.testTag("ai:new-name")){name=it}
                    Gap(12)
                    Caption(listOfNotNull(start ?: "日期待定",(count ?: 1).toString()+" 天",
                        zone?.let{"当地时区 "+it}).joinToString(" · "))
                    if(places.isNotEmpty()){
                        Gap(8)
                        Caption(places.size.toString()+" 个地点将加入待计划，之后可自行调整。")
                    }
                    if(!safeText(name))Caption("请使用简短的文字作为旅行名。",C.error)
                }
            },confirmButton={
                Action("确认",filled=true,enabled=name.isNotBlank() && safeText(name) && !vm.saving){
                    val plan=journey.manual(name,city,zone)
                    dialog=""
                    vm.runAction{
                        if(vm.saving)return@runAction
                        vm.saving=true
                        try{
                            val id=vm.repo.importItinerary(plan)
                            vm.choose(id)
                            vm.go("日程",true)
                        }finally{vm.saving=false}
                    }
                }
            },dismissButton={Action("取消"){dialog=""}})
        }
        "更多方式"->AiSheet(onDismissRequest={dialog=""},title={Head("更多方式")},scrollBody=true,text={
            Column(Modifier.fillMaxWidth()){
                val overrides=overridesSolo(raw)
                Row(Modifier.fillMaxWidth().toggleable(solo && !overrides,enabled=!overrides,role=Role.Switch){
                    solo=it
                    preferences.edit().putBoolean("solo",it).apply()
                }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Head("单人特种兵",16)
                        Caption(if(overrides)"本次按同行要求安排，不改常用偏好" else "早出晚归 · 慢游也会生成分时攻略")
                    }
                    Switch(solo && !overrides,null,enabled=!overrides,
                        colors=SwitchDefaults.colors(checkedTrackColor=coal,checkedThumbColor=paper))
                }
                FileEntry(vm)
                Menu("查看本地示例",icon=Icons.Outlined.Map){dialog="";vm.go("看看示例")}
                Menu("规划记录",icon=Icons.Outlined.History){dialog="";vm.go("规划记录")}
                Menu("自己安排",icon=Icons.Outlined.EditCalendar){dialog="";vm.go("自己安排")}
            }
        })
    }
}

@Composable private fun AiDestinationField(
    text:String,towns:List<String>,change:(String)->Unit,remove:(String)->Unit,
    setFocused:(Boolean)->Unit,plan:()->Unit
){
    val shape=RoundedCornerShape(30.dp)
    val glow=if(paper==Color.White)Color(0xFFDDEEF8) else C.outlineVariant
    val halo=if(paper==Color.White)Color(0xFF42BFF8) else Blue
    Column(Modifier.fillMaxWidth().shadow(11.dp,shape,
        ambientColor=halo.copy(.16f),spotColor=halo.copy(.15f))
        .clip(shape).background(paper).border(if(towns.isEmpty())2.dp else .7.dp,glow,shape)
        .padding(horizontal=7.dp,vertical=5.dp)){
        if(towns.isNotEmpty()){
            LazyRow(Modifier.fillMaxWidth().padding(start=8.dp,end=8.dp,top=8.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                items(towns,key={it}){label->
                    Row(Modifier.clip(CircleShape).background(aiBackdrop)
                        .clickable(role=Role.Button,onClickLabel="移除目的地"){remove(label)}
                        .heightIn(min=42.dp).padding(horizontal=12.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Text(label,Modifier.widthIn(max=220.dp),color=coal,fontSize=15.sp,
                            fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Space(7)
                        Icon(Icons.Outlined.Close,"移除 "+label,Modifier.size(16.dp),tint=muted)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min=52.dp).padding(start=11.dp),verticalAlignment=Alignment.CenterVertically){
            Icon(Icons.Outlined.Search,null,Modifier.size(26.dp),tint=coal)
            Space(10)
            BasicTextField(text,change,Modifier.weight(1f).testTag("ai:destination")
                .onFocusChanged{setFocused(it.isFocused)}
                .semantics{contentDescription="旅行目的地与要求"}
                .heightIn(min=48.dp,max=136.dp).padding(vertical=12.dp),
                maxLines=5,textStyle=TextStyle(color=coal,fontSize=16.sp,lineHeight=24.sp),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),
                keyboardActions=KeyboardActions(onSend={if(text.isNotBlank() || towns.isNotEmpty())plan()}),
                cursorBrush=SolidColor(Blue),decorationBox={inner->
                    Box(Modifier.fillMaxWidth()){
                        if(text.isEmpty())Text(if(towns.isEmpty())"输入目的地或告诉我你的想法" else "请输入目的地",
                            color=muted,fontSize=16.sp,lineHeight=24.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        inner()
                    }
                })
            if(text.isNotEmpty())IconButton(onClick={change("")}){
                Icon(Icons.Outlined.Close,"清空输入",Modifier.size(23.dp).background(chalk,CircleShape)
                    .padding(5.dp),tint=muted)
            }else Space(8)
        }
    }
}

@Composable private fun AiJourneyChoice(tag:String,icon:ImageVector,value:String?,hint:String,choose:()->Unit){
    Row(Modifier.fillMaxWidth().testTag(tag).clip(RoundedCornerShape(30.dp)).background(paper)
        .clickable(role=Role.Button,onClick=choose).heightIn(min=59.dp)
        .padding(horizontal=21.dp,vertical=13.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(icon,null,Modifier.size(22.dp),tint=coal)
        Space(12)
        Text(value ?: hint,Modifier.weight(1f),color=if(value==null)muted else coal,
            fontSize=16.sp,lineHeight=23.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        Space(7)
        Icon(Icons.Outlined.ChevronRight,null,Modifier.size(18.dp),tint=quiet)
    }
}

@Composable private fun AiPlaces(towns:List<String>,original:List<AiPlace>,
    close:()->Unit,save:(List<AiPlace>)->Unit){
    var input by rememberSaveable{mutableStateOf("")}
    var selected by rememberSaveable(stateSaver=placeSaver){mutableStateOf(original)}
    var personal by rememberSaveable(stateSaver=placeSaver){mutableStateOf(emptyList<AiPlace>())}
    var adding by rememberSaveable{mutableStateOf(towns.isEmpty())}
    val scroll=rememberLazyListState()
    val scope=rememberCoroutineScope()
    var active by rememberSaveable(towns){mutableStateOf(towns.firstOrNull().orEmpty())}
    val context=LocalContext.current.applicationContext
    // Local index only. Opening this list must never dispatch an online search.
    val options by produceState<List<AiPlace>?>(null,active){
        value=null
        val town=active
        if(town.isBlank()){value=emptyList();return@produceState}
        val known=atlas.filter{it.city==town.removeSuffix("市")}.map{it.name}
        val nearby=try{
            CityAtlas.index(context)
            withContext(Dispatchers.IO){loadPublicCovers(context)}
            val center=CityAtlas.center(town)
            if(center==null)emptyList()else PlaceAreas.nearby(context,center,7500.0,120,
                setOf("museum","attraction","park","gallery","ruins","viewpoint"))
        }catch(stopped:CancellationException){throw stopped}
        catch(_:Exception){emptyList()}
        value=aiRecommendedPlaces(town,known,nearby)
    }
    // Switching tabs while editing keeps the original city visible on the field.
    var inputCity by rememberSaveable{mutableStateOf(active)}
    val typed=AiPlace(input.trim(),if(input.isBlank())active else inputCity)
    val canAdd=typed.name.isNotBlank() && safeText(typed.name) && typed !in selected
    val keyboard=LocalFocusManager.current
    val shown=options.orEmpty()
    val extra=(personal+original+selected).distinct().filter{
        it !in shown && (it.city==active || it.city !in towns)
    }
    val manual=adding || options?.isEmpty()==true
    val available=LocalConfiguration.current.screenHeightDp
    val listHeight=(available*.475f).dp.coerceIn(244.dp,490.dp)
    AiSheet(onDismissRequest=close,title={
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){Head(if(towns.isEmpty())"选择想去的地点" else "热门地点推荐",20)}
            if(shown.isNotEmpty())Box(Modifier.clip(CircleShape).clickable(role=Role.Button){
                selected=aiTogglePlaces(selected,shown)
            }.heightIn(min=48.dp).widthIn(min=48.dp).padding(horizontal=7.dp),
                contentAlignment=Alignment.Center){
                Text(if(selected.containsAll(shown))"取消全选" else "全选",
                    fontSize=14.sp,fontWeight=FontWeight.Medium,color=coal)
            }
        }
    },text={
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=listHeight),state=scroll){
            if(towns.size>1)item{
                Strip{towns.forEach{town->AiTab(town,active==town){active=town}}}
            }
            if(manual)item{
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    AiField(input,if(towns.size>1)"添加到 "+typed.city else "输入地点",
                        Modifier.weight(1f).testTag("ai:spot-input")){
                        if(input.isBlank())inputCity=active
                        input=it
                    }
                    Action("添加",enabled=canAdd){
                        selected=selected+typed
                        personal=(personal+typed).distinct()
                        active=typed.city
                        input=""
                        adding=towns.isEmpty()
                        keyboard.clearFocus()
                    }
                }
                if(input.isNotBlank() && !safeText(input))Caption("请填写地点名称，不含链接或密钥。",C.error)
                Gap(9)
            }
            items(extra){spot->
                AiPlaceTile(spot,spot in selected){selected=aiTogglePlaces(selected,listOf(spot))}
            }
            if(options==null)item{Caption("正在查找本地地点")}
            items(shown){spot->
                AiPlaceTile(spot,spot in selected){selected=aiTogglePlaces(selected,listOf(spot))}
            }
            if(options?.isEmpty()==true)item{
                Caption("可以手动添加想去的地点，或让 AI 根据要求查找。")
            }
        }
    },confirmButton={
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){
                if(!manual)IconButton(onClick={adding=true;scope.launch{scroll.scrollToItem(0)}},
                    modifier=Modifier.testTag("ai:add-own-place")){
                    Icon(Icons.Outlined.AddLocationAlt,"手动添加地点",Modifier.size(22.dp),tint=coal)
                }
            }
            TripCapsule(if(selected.isEmpty() && !canAdd)"确定" else "添加地点",null,
                Modifier.testTag("ai:places-confirm").widthIn(min=145.dp,max=164.dp),black=true,enabled=safeText(input)){
                save(if(canAdd)selected+typed else selected)
            }
            Spacer(Modifier.weight(1f))
        }
    })
}
