package com.example.tripexecutor.ui

import androidx.compose.runtime.snapshots.SnapshotStateMap
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.semantics.*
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
import androidx.compose.ui.semantics.Role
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

@OptIn(ExperimentalLayoutApi::class)
@Composable fun Options(values:Map<String,String>,selected:String,set:(String)->Unit) {
    if(values.size<=10 && values.values.all { it.length<=16 }) {
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            values.forEach { (k,v) ->
                val on=k==selected
                Column(Modifier.semantics{this.selected=on;role=Role.Tab}.clickable{set(k)}.heightIn(min=48.dp).padding(horizontal=10.dp),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
                    Text(v,color=if(on)coal else Sub,fontSize=15.sp,fontWeight=if(on)FontWeight.Medium else FontWeight.Normal)
                    Gap(5);Box(Modifier.size(23.dp,3.dp).background(if(on)cyanLine else Color.Transparent,CircleShape))
                }
            }
        }
    } else Strip { values.forEach { (k,v) -> Action(v,filled=k==selected){set(k)} } }
}
@Composable fun EditorPage(vm:MainViewModel,b:Book?,title:String) {
    val e=vm.editor
    var category by rememberSaveable {mutableStateOf(false)}
    var details by rememberSaveable {mutableStateOf(false)}
    val entryBook=remember { b }
    val existing=remember { entryBook?.rows(e.kind)?.find { it.str("id")==e.id } }
    val initial=remember { existing?.mapValues { it.value.jsonPrimitive.contentOrNull.orEmpty() }.orEmpty()+e.seed }
    val values=rememberSaveable(saver=mapSaver(
        save={map:SnapshotStateMap<String,String> -> map.toMap()},
        restore={map->mutableStateMapOf<String,String>().apply {map.forEach{(k,v)->put(k,v as String)}}}
    )){ mutableStateMapOf<String,String>().apply { putAll(initial) } }
    val ask=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if(!it) vm.report("通知已关闭，行程仍会保存") }
    val ctx=LocalContext.current
    val photo=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if(e.kind=="trip") { values["coverValue"]=it.toString();values["coverType"]="PHOTO" } else values["photoUri"]=it.toString()
        }.onFailure {vm.report("无法保留访问权限，请换一张照片")} }
    }
    var pickedPoint by rememberSaveable { mutableStateOf(false) }
    fun v(k:String)=values[k].orEmpty()
    val moneyInputs=rememberSaveable(saver=mapSaver(
        save={map:SnapshotStateMap<String,String> -> map.toMap()},
        restore={map->mutableStateMapOf<String,String>().apply {map.forEach{(k,v)->put(k,v as String)}}}
    )) { mutableStateMapOf<String,String>() }
    val moneyUnit=v(if(e.kind=="trip")"baseCurrency" else "currency").trim().uppercase()
        .ifBlank { b?.trip?.baseCurrency ?: "CNY" }
    fun amount(key:String,raw:String):Long? {
        val prior=initial[key]?.toLongOrNull()
        if(prior!=null && raw==moneyAmount(prior,moneyUnit))return prior
        return moneyMinor(raw,moneyUnit)?.takeIf{it in 0L..1000000000000L}
    }
    @Composable fun field(k:String) {
        val money=k.endsWith("Minor")
        val num=money || k in listOf("durationMinutes","minDurationMinutes","nights","people","extraMinutes","approach","gate","reminderMinutesBefore","suggestedDurationMinutes")
        val display=if(money)moneyInputs[k] ?: v(k).toLongOrNull()?.let { moneyAmount(it,moneyUnit) }.orEmpty() else v(k)
        val hint=when(k) { "startLocalTime","lastEntry","closingTime" -> "  HH:mm";"date","startDate","endDate" -> "  YYYY-MM-DD";"timezoneId","defaultTimezoneId","arrivalTimezoneId" -> "  Asia/Shanghai";else -> if(money) "（$moneyUnit）" else "" }
        if(k in listOf("date","startDate","endDate")){
            Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){ Field(v(k),fields[k] ?: k){values[k]=it} }
                Space(6)
                Box(Modifier.padding(top=26.dp)){DateChoice(v(k)){values[k]=it}}
            }
            return
        }
        Field(display,(fields[k] ?: k)+hint,if(k=="notes") 3 else 1,numeric=num) {
            if(money)moneyInputs[k]=it
            if (pickedPoint && it != v(k) && values.forgetPickedPoint(k)) pickedPoint = false
            if(e.kind=="stop" && k=="title" && e.id.isBlank() && v("type").isBlank() && Regex("面馆|餐厅|早餐|午饭|午餐|晚餐|小吃").containsMatchIn(it))values["type"]="FOOD"
            if(!money) values[k]=if(k=="currency" || k=="baseCurrency")it.trim().uppercase() else it
        }
        if(money && display.isNotBlank() && amount(k,display)==null){
            val digits=runCatching{minorUnitDigits(moneyUnit)}.getOrNull()
            Caption(when {
                digits==null->"请核对币种代码"
                digits==0->"$moneyUnit 请填写非负整数"
                digits>2->"金额最多保留两位小数，完整报价可写入票价备注"
                else->"请核对金额，最多保留 $digits 位小数"
            },C.error)
        }
    }
    @Composable fun many(keys:String)=keys.split(" ").forEach { field(it) }
    fun save() {
        if (b!=entryBook) { vm.report("资料已变化，请返回后重开编辑");return }
        for((key,raw) in moneyInputs) {
            val cents=amount(key,raw)
            if(raw.isNotBlank() && cents==null){
                vm.report("请核对${fields[key]}的金额和币种 $moneyUnit")
                return
            }
            values[key]=cents?.toString().orEmpty()
        }
        val changes=values.filter { (k,value) -> value!=existing?.str(k).orEmpty() }.withPickedPoint(values, pickedPoint)
        if(e.kind=="place" && b==null) {
            vm.runAction {
                require(v("name").isNotBlank())
                val p=vm.db.dao().getPlace(e.id)
                if(p!=null) vm.repo.savePlace(p.copy(name=v("name"),city=v("city"),tags=v("tags"),address=v("address"),notes=v("notes")))
                else vm.repo.newPlace(v("name"),null,v("city"),null,v("tags"),v("notes"),v("address"),null,null,null,null,null,null,null)
                vm.back()
            }
            return
        }
        if(b==null || changes.isEmpty()) {vm.back();return}
        if(!changes["reminderMinutesBefore"].isNullOrEmpty() && android.os.Build.VERSION.SDK_INT>=33) ask.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        val ops=runCatching { b.preserveExpenseUnits(b.expandDates(listOf(Op(e.kind,e.id,changes)))) }
            .getOrElse { return vm.report("请核对日期，使用 YYYY-MM-DD") }
        vm.change(b,ops,b.stop(e.id)?.protected()==true || b.stop(e.id)?.actualCostMinor!=null && "currency" in changes || "baseCurrency" in changes || ops.size>1 || e.kind=="day" && e.id.isNotEmpty()) {
            vm.back()
            if(e.kind=="stop" && "dayId" in changes) vm.select(v("dayId").ifBlank { null },e.id.ifBlank { null })
        }
    }
    Column(Modifier.fillMaxSize().background(paper)){
        Row(Modifier.fillMaxWidth().heightIn(min=54.dp).padding(start=5.dp,end=15.dp),
            verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.clip(CircleShape).clickable(role=Role.Button){vm.back()}
                .heightIn(min=48.dp).padding(end=6.dp),verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Outlined.ChevronLeft,"返回",Modifier.size(25.dp),tint=coal)
                Text("取消",fontSize=14.sp,color=coal)
            }
            Text(title,Modifier.weight(1f).padding(horizontal=4.dp).semantics{heading()},
                textAlign=TextAlign.Center,color=coal,fontSize=17.sp,lineHeight=23.sp,
                fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
            TripCapsule("保存",null,Modifier.widthIn(min=62.dp),black=true,height=35,enabled=!vm.saving){save()}
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
            .padding(horizontal=20.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
            when(e.kind) {
                "trip" -> {
                    Frame(vm,coverScene(v("name")+v("cities")),v("coverValue").takeIf {v("coverType")=="PHOTO"},{photo.launch(arrayOf("image/*"))}){
                        values["coverType"]=if(it.isBlank())"AUTO" else "PHOTO";values["coverValue"]=it
                    }
                    many("name cities")
                    Band(Icons.Rounded.CalendarToday,"出行时间")
                    many("startDate endDate defaultTimezoneId")
                    Band(Icons.Rounded.Group,"同行与偏好")
                    many("people pace theme preferences budgetMinor baseCurrency")
                    if(!v("baseCurrency").isBlank() && v("baseCurrency")!=b?.trip?.baseCurrency)
                        Caption("已有项目保留原币金额。请按新币种填写预算并核对汇率。",C.error)
                }
                "day" -> {
                    many("primaryCity title date timezoneId")
                    if(e.id.isNotEmpty() && b!=null) {
                        val i=b.days.indexOfFirst { it.id==e.id }
                        fun swapDay(index:Int) {
                            val x=b.days[i];val y=b.days[index]
                            fun swap(a:DayEntity,z:DayEntity)=Op("day",a.id,mapOf("dayIndex" to z.dayIndex.toString(),"sortOrder" to z.sortOrder.toString(),"date" to z.date.orEmpty()))
                            vm.change(b,listOf(swap(x,y),swap(y,x)),true)
                        }
                        Strip {
                            Action("前移",enabled=i>0){swapDay(i-1)}
                            Action("后移",enabled=i in 0 until b.days.lastIndex){swapDay(i+1)}
                        }
                    }
                    if(e.id.isNotEmpty() && b!=null) Menu("复制到末尾","新的一天不指定日期"){vm.runAction {vm.repo.duplicateDay(e.id);vm.back()}}
                }
                "check" -> many("text notes")
                "place","stop" -> {
                    if(e.kind=="place") many("name tags") else {
                        val day=b?.day(v("dayId"))
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.weight(1f)){if(day!=null) Caption(dayLabel(day)+"    "+day.primaryCity.orEmpty(),muted)}
                            if(e.id.isNotBlank())TripCapsule("问 AI",JourneyIcons.assistant,height=35){
                                vm.openAssistant(e.id,"此项")
                            }
                        }
                        field("title")
                        Row {Box(Modifier.weight(1.2f)){field("startLocalTime")};Space();Box(Modifier.weight(1f)){field("durationMinutes")}}
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            listOf(15,30,60,90).forEach { Action("$it 分",filled=v("durationMinutes")==it.toString()) { values["durationMinutes"]=it.toString() } }
                        }
                        Menu("类别    "+types[ItemType.entries.firstOrNull{it.name==v("type")} ?: ItemType.SIGHTSEEING],icon=Icons.Rounded.Category){category=!category}
                        if(category) Options(types.entries.associate { it.key.name to it.value },v("type").ifEmpty { "SIGHTSEEING" }) { values["type"]=it;category=false }
                        field("notes")
                        Menu(if(details)"收起其他资料" else "改天、照片和其他资料",icon=Icons.Rounded.Tune){details=!details}
                        if(details){
                        Options(mapOf("" to "稍后安排")+b?.days.orEmpty().associate { it.id to dayLabel(it) },v("dayId")) { values["dayId"]=it }
                        Frame(vm,scene(v("title"),ItemType.entries.find {it.name==v("type")},b?.trip?.name.orEmpty()),v("photoUri").ifBlank { null },{photo.launch(arrayOf("image/*"))}){values["photoUri"]=it}
                        Options(mapOf("FLEXIBLE" to "灵活","SOFT" to "尽量不动","HARD" to "锁定"),v("fixedLevel").ifBlank { "FLEXIBLE" }) { values["fixedLevel"]=it }
                        Options(mapOf("PREFER" to "想去","MUST_GO" to "必去","OPTIONAL" to "可舍弃"),v("priority").ifBlank { "PREFER" }) { values["priority"]=it }
                        }
                        if(v("type")=="HOTEL") field("nights")
                        if(v("type") in listOf("TRANSIT","TRANSPORT")) {
                            Head("车票与衔接",18); field("service")
                            Options(mapOf("" to "待核实","false" to "未买","true" to "已购票"),v("purchased")) { values["purchased"]=it }
                            many("boarding dropoff approach gate extraMinutes")
                            if(details || v("arrivalTimezoneId").isNotBlank()){
                                many("timezoneId arrivalTimezoneId")
                                Caption("前一项为出发时区。跨时区时，请填写到达地时区与实际历时，出发和到达各按当地时间显示。")
                            }
                        }
                        if(details)field("section")
                    }
                    if(details || e.kind=="place"){
                    Band(Icons.Rounded.Place,"地点与入口")
                    many("city address")
                    if(e.kind=="stop") {
                        val city = v("city").ifBlank { b?.day(v("dayId"))?.primaryCity.orEmpty() }
                        EditorMapLookup(v("title"), city, v("address"),
                            values.displayedDatum(initial, pickedPoint),
                            cloud = vm.cloud.canSearchPlaces,
                            search = { source, name, town ->
                                when (source) {
                                    MapSearchSource.ALONG -> vm.cloud.searchPlaces(name,town,v("type"))
                                    MapSearchSource.OSM -> vm.openAtlas.find((name + " " + town).trim())
                                    MapSearchSource.AMAP -> vm.maps.searchPlace(name, town).getOrThrow()
                                }
                            }, choose = { place ->
                                values.putAll(place.editorFields())
                                pickedPoint = true
                            }, clear = {
                                values["latitude"] = ""
                                values["longitude"] = ""
                                values["datum"] = ""
                                pickedPoint = false
                            })
                        if(v("type") !in listOf("TRANSIT","TRANSPORT")) many("boarding dropoff approach")
                        many("entranceNote bookingNote")
                        Caption("记录实际入口和预约规则，购票状态请单独填写。")
                        Band(Icons.Rounded.Notifications,"费用与提醒")
                        many("expectedCostMinor actualCostMinor currency payer reminderMinutesBefore")
                        Caption("留空关闭提醒。需设置日期、时区与开始时间，系统可能延后通知。")
                        field("minDurationMinutes")
                        if(v("type") !in listOf("TRANSIT","TRANSPORT"))field("timezoneId")
                    } else { many("notes suggestedDurationMinutes sourceType sourceText") }
                    many("openingHoursRaw lastEntry closingTime localName countryCode priceNote")
                    }
                }
            }
            if(e.id.isNotEmpty() && b!=null){
                if(e.kind!="stop") Menu("问 AI","按现有行程提问",JourneyIcons.assistant){vm.openAssistant(null,"全程")}
                if(e.kind!="trip")Menu("删除此项","先预览，再确认",Icons.Outlined.DeleteOutline){
                    vm.change(b,listOf(Op(e.kind,e.id,delete=true)),true)
                }
            }
            Gap(28)
        }
    }
}

internal fun PlaceEntity.savedStop(day:String):Op {
    val values=buildMap {
        put("title",name)
        put("dayId",day)
        city?.let { put("city",it) }
        localName?.let { put("localName",it) }
        countryCode?.let { put("countryCode",it) }
        address?.let { put("address",it) }
        suggestedDurationMinutes?.let { put("durationMinutes",it.toString()) }
        notes?.let { put("notes",it) }
        openingHoursRaw?.let { put("openingHoursRaw",it) }
        priceNote?.let { put("priceNote",it) }
        sourceType?.let { put("sourceType",it) }
        sourceText?.let { put("sourceText",it) }
        if(latitude!=null && longitude!=null){
            put("latitude",latitude.toString())
            put("longitude",longitude.toString())
        }
    }
    return Op("stop","",values)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun AddSavedPlace(
    vm:MainViewModel,place:PlaceEntity,trips:List<TripEntity>,current:String?,dismiss:()->Unit
){
    var copying by remember{mutableStateOf(false)}
    var duplicate by remember(place.id){mutableStateOf<String?>(null)}
    var query by rememberSaveable(place.id){mutableStateOf("")}
    val filtered=trips.filter { query.isBlank() || (it.name+" "+it.cities).contains(query.trim(),true) }
    ModalBottomSheet(onDismissRequest={if(!copying)dismiss()},containerColor=C.surface,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        LazyColumn(Modifier.fillMaxWidth().imePadding(),contentPadding=PaddingValues(start=20.dp,end=20.dp,bottom=26.dp)){
            item {
                Row(verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){Head("加入哪趟旅行？",21)}
                    IconButton(enabled=!copying,onClick=dismiss){Icon(Icons.Rounded.Close,"取消添加收藏")}
                }
                Caption(place.name+" 将放入待安排，原收藏保持不变。")
                Gap(15)
                if(trips.size>5)Field(query,"搜索旅行名或城市"){query=it}
                duplicate?.let{Caption("已在「$it」中，没有重复添加",Blue)}
                if(filtered.isEmpty())Caption("没有找到旅行，请试试其他名称")
            }
            items(filtered,key={it.id}){trip->
                Row(Modifier.fillMaxWidth().clickable(enabled=!copying,onClickLabel="加入 "+trip.name){
                    if(!copying){
                        copying=true
                        vm.runAction {
                            try{
                                val id=vm.repo.copyFavourite(place,trip)
                                if(id==null)duplicate=trip.name
                                else {
                                    dismiss()
                                    if(vm.screen=="收藏"){vm.choose(trip.id);vm.go("待安排")}
                                }
                            }finally{copying=false}
                        }
                    }
                }.padding(vertical=11.dp),verticalAlignment=Alignment.CenterVertically){
                    ShelfPicture(vm,trip)
                    Space(12)
                    Column(Modifier.weight(1f)){
                        Head(trip.name,17)
                        Caption(listOfNotNull("当前旅行".takeIf{current==trip.id},trip.span()).joinToString("  ·  "),
                            if(current==trip.id)Blue else Sub)
                    }
                    Icon(Icons.Rounded.ChevronRight,null,tint=Sub)
                }
            }
        }
    }
}

@Composable fun Places(vm:MainViewModel,b:Book?) {
    val places by vm.repo.places.collectAsState(emptyList())
    val trips by vm.trips.collectAsState()
    var q by rememberSaveable {mutableStateOf("")}
    var expanded by rememberSaveable {mutableStateOf<String?>(null)}
    var adding by rememberSaveable {mutableStateOf<String?>(null)}
    var area by rememberSaveable {mutableStateOf<String?>(null)}
    var batch by rememberSaveable{mutableStateOf(false)}
    var dayMenu by rememberSaveable{mutableStateOf(false)}
    var map by rememberSaveable{mutableStateOf(false)}
    var chosen by rememberSaveable {mutableStateOf(listOf<String>())}
    val cities=remember(places){places.mapNotNull{it.city?.trim()?.ifBlank{null}}.groupingBy{it}.eachCount().toSortedMap()}
    val city=area?.takeIf { it in cities }
    val candidates=remember(places,q,city){
        val terms=q.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        places.filter{p->
            val fields=listOfNotNull(p.name,p.city,p.localName,p.address,p.tags)
            (city==null || p.city?.trim()==city) && terms.all{term->fields.any{it.contains(term,ignoreCase=true)}}
        }.sortedBy{it.city}
    }
    val selection=remember(chosen,places){val byId=places.associateBy{it.id};chosen.mapNotNull(byId::get)}
    // A preview returns through applyReview instead of change's immediate
    // callback. Retain the selection on cancel, clear it on actual persistence.
    var submittedDay by rememberSaveable { mutableStateOf<String?>(null) }
    fun stopSelecting(){ batch=false;dayMenu=false;chosen=emptyList();submittedDay=null }
    LaunchedEffect(submittedDay, b, selection) {
        val target=submittedDay ?: return@LaunchedEffect
        if (b!=null && selection.isNotEmpty() && selection.all { place ->
                b.on(target).any { it.sameSavedPlace(place) }
            }) stopSelecting()
    }
    BackHandler(batch && !dayMenu){stopSelecting()}
    val active=remember(trips,b?.trip?.id){trips.filterNot{it.archived}.sortedByDescending{it.id==b?.trip?.id}}
    places.firstOrNull{it.id==adding}?.let{p->
        AddSavedPlace(vm,p,active,b?.trip?.id){adding=null;expanded=null}
    }
    if(dayMenu && b!=null)TravelChoice(onDismissRequest={dayMenu=false},title={Head("加入 "+b.trip.name)},text={Column(Modifier){
     b.days.forEach{d->Menu(dayLabel(d),d.title.orEmpty()){
      val ops=selection.filterNot { p->b.on(d.id).any { it.sameSavedPlace(p) } }.map{p->p.savedStop(d.id)}
      dayMenu=false
      if(ops.isEmpty())vm.report("这一天已经安排了所选地点")
      else {
          submittedDay=d.id
          vm.change(b,ops,true){stopSelecting()}
      }
     }}
    }},confirmButton={Action("关闭"){dayMenu=false}})

    LazyColumn(contentPadding=PaddingValues(17.dp)) {
        item {
            Head("想去的地方",24)
            Caption(if(places.isEmpty())"按城市或分组找，加入旅行后单独编辑。"
                else listOfNotNull("${places.size} 处收藏","${cities.size} 座城市".takeIf{cities.isNotEmpty()},
                    "已选 ${selection.size} 处".takeIf{batch}).joinToString("  ·  "))
            Gap()
            Field(q,"搜地点、城市、分组"){q=it}
            if(cities.size>1) Strip{
                val options=listOf(null)+cities.keys
                options.forEach { name->
                    val selected=name==city
                    Column(Modifier.clickable {area=name}.heightIn(min=48.dp)
                        .padding(horizontal=9.dp),verticalArrangement=Arrangement.Center){
                        Text(name?.let{"$it  "+cities[it]} ?: "全部城市",color=if(selected)Blue else Sub,
                            fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal,fontSize=15.sp)
                        Gap(4)
                        Box(Modifier.size(22.dp,2.dp).background(if(selected)Blue else Color.Transparent))
                    }
                }
            }
            Strip{
                Action("收藏地点",Icons.Rounded.Add){ vm.edit("place") }
                if(places.isNotEmpty())Action(if(batch)"取消多选" else "多选"){
                    expanded=null
                    if(batch)stopSelecting() else batch=true
                }
                if(b!=null && candidates.isNotEmpty())Action(if(map)"收起地图" else "地图"){map=!map}
            }
            if(batch && selection.isNotEmpty())Strip{
                if(b!=null && b.days.isNotEmpty())Action("加入某天 · ${selection.size}",filled=true){dayMenu=true}
                Action("从收藏规划"){vm.studio.open(null,text="请用这些候选安排旅行，先核对城市和时间。"+selection.joinToString("、"){it.city.orEmpty()+it.name},fresh=true)}
            }
            if(map && b!=null && candidates.isNotEmpty()){
                val list=candidates.take(100).map{p->ItemEntity(p.id,b.trip.id,null,PoolState.TRIP_POOL,ItemType.SIGHTSEEING,p.name,
                    city=p.city,address=p.address,latitude=p.latitude,longitude=p.longitude,sortOrder=0,createdAt="",updatedAt="")}
                Box(Modifier.height(220.dp)){World(vm,b,list,220){s->expanded=s.id;q=s.title;map=false}}
                if(list.size<candidates.size)Caption("地图显示前 100 个，请搜索城市缩小范围。")
            }
            if(places.isEmpty()){
                Head("收下想去的地方",18)
                Caption("添加地点，或从行程中打开一站，点收藏即可。")
                Menu("粘贴攻略或识别截图",icon=Icons.Rounded.ContentPaste){vm.newWish(true)}
                if(b!=null)Menu("从已有旅行挑选",b.trip.name,Icons.Rounded.Map){vm.go("日程")}
            } else if(candidates.isEmpty()) Menu("没有匹配的收藏","清空搜索，看看其他城市",Icons.Rounded.Close){q="";area=null}
        }
        items(candidates,key={it.id}) { p ->
            val marked=p.id in chosen
            val open=expanded==p.id && !batch
            val touch=if(batch) Modifier.toggleable(value=marked,role=Role.Checkbox){
                submittedDay=null
                chosen=if(marked)chosen-p.id else chosen+p.id
            }else Modifier.testTag("favorite:"+p.id)
                .clickable(onClickLabel=if(open)"收起地点" else "展开地点"){expanded=if(open)null else p.id}
            Row(Modifier.fillMaxWidth().then(touch).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                Stamp(ItemType.SIGHTSEEING,p.name,size=67,city=p.city)
                Space(14)
                Column(Modifier.weight(1f)){
                    Head(p.name,17)
                    val detail=listOfNotNull(p.city,p.suggestedDurationMinutes?.let{humanMinutes(it.toLong())},p.tags)
                        .filter(String::isNotBlank).joinToString("  ·  ")
                    if(detail.isNotBlank())Caption(detail,Blue)
                    p.address?.takeIf(String::isNotBlank)?.let{Text(it,fontSize=14.sp,color=Sub,maxLines=if(open)6 else 1,overflow=TextOverflow.Ellipsis)}
                }
                if(batch)Checkbox(marked,null)else Icon(if(open)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,tint=Sub)
            }
            if(open) {
                listOfNotNull(p.localName,p.openingHoursRaw,p.priceNote,p.notes)
                    .filter{it.isNotBlank() && it!=p.name}.distinct().forEach{Caption(it,Ink);Gap(5)}
                Strip {
                    if(active.isNotEmpty())Action("加入旅行",Icons.Rounded.Add,true){adding=p.id}
                    Action("编辑"){vm.edit("place",p.id)}
                    Action("问 AI"){vm.studio.open(null,text="想去"+p.city.orEmpty()+p.name+"，怎样安排？",fresh=true)}
                }
                Gap(10)
                Line()
            }
        }
    }
}

@Composable fun Toolkit(vm:MainViewModel,b:Book,page:String) {
    val rates by remember(b.trip.id) { vm.repo.rates(b.trip.id) }.collectAsState(emptyList())
    val t=b.trip
    val ticketDays=remember(b){b.route.filter{it.ticketOrDeparture() || it.type==ItemType.HOTEL || it.isStayTask()}
        .mapNotNull{it.dayId}.toSet()}
    var date by rememberSaveable(b.trip.id,vm.dayId,vm.openAllTickets) {
        mutableStateOf(if(vm.openAllTickets)null else vm.dayId?.takeIf{it in ticketDays})
    }
    var unpaid by rememberSaveable { mutableStateOf(false) }
    LazyColumn(contentPadding=PaddingValues(17.dp)) {
        when(page) {
            "清单" -> {
                val packed=b.checks.count {it.checked}
                item {
                    Band(Icons.Rounded.Luggage,"出发前的准备",t.name)
                    DeparturePanel(vm,b)
                    Menu("旅行离线包","查看本机资料，按天或整趟保存",Icons.Rounded.OfflinePin){vm.go("旅行离线包")}
                    Gap();Head("$packed / ${b.checks.size} 已打包",23)
                    Gap();LinearProgressIndicator(progress={packed.toFloat()/b.checks.size.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth().height(9.dp).clip(CircleShape),color=Blue,trackColor=Tint)
                    Gap();Action("添加物品",Icons.Rounded.Add,true){vm.edit("check")};Gap()
                    if(b.checks.isEmpty()){
                        Gap(16);Head("轻装出发",18);Caption("轻点添加常用物品")
                        for(label in listOf("身份证件","充电器和数据线","常用药","雨具")) Row(Modifier.fillMaxWidth().clickable {vm.edit("check",seed=mapOf("text" to label))}.padding(vertical=13.dp),verticalAlignment=Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Add,null,Modifier.size(20.dp),Blue);Space();Head(label,16)
                        }
                    }
                }
                for(group in listOf(false,true)){
                val checks=b.checks.filter {it.checked==group}
                if(checks.isNotEmpty())item {Gap();Caption(if(group)"已收好" else "待准备",Blue)}
                items(checks,key={it.id}) { c ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(c.checked,{vm.change(b,listOf(Op("check",c.id,mapOf("checked" to it.toString()))))})
                        Box(Modifier.weight(1f)) { Menu(c.text,c.notes.orEmpty()){vm.edit("check",c.id)} }
                    }
                }
            }
            }
            "冲突" -> {
                val issues=b.issues()
                item{
                    Gap(6)
                    Head(if(issues.isEmpty())"时间安排没有冲突" else "有 ${issues.size} 处需要确认",23)
                    Caption(if(issues.isEmpty())"出发前也记得复核当天的班次和开门时间。" else "先看赶车和入场，再调整停留与预算。")
                    Gap(12)
                }
                items(issues){issue->
                    val overspent=issue.startsWith("已超预算")
                    val related=if(overspent)null else b.route.filter { it.title in issue }
                        .maxByOrNull { s -> issue.lastIndexOf(s.title)+s.title.length }
                    Menu(issue,when{
                        overspent->"核对预算与已付金额"
                        related!=null->listOfNotNull(b.day(related.dayId)?.let{dayLabel(it)},related.startLocalTime,"查看这一站").joinToString("  ·  ")
                        else->"返回日程核对"
                    },if(overspent)Icons.Rounded.AccountBalanceWallet else Icons.Rounded.Schedule){
                        when{
                            overspent->vm.go("花费")
                            related!=null->vm.locate(related)
                            else->vm.toDay()
                        }
                    }
                    Line()
                }
                item{Gap(14);Action("查看日程",Icons.Rounded.Today,filled=true){vm.toDay()}}
            }
            "回顾","花费" -> {
                val summary=SummaryCalculator().calculate(b.items,rates,t.baseCurrency,b.days)
                item {
                    if(page=="回顾") {
                        Row(verticalAlignment=Alignment.CenterVertically){
                            ShelfPicture(vm,t)
                            Space(14)
                            Column(Modifier.weight(1f)){
                                Head(t.name,17)
                                Gap(3)
                                Caption(t.span())
                            }
                        }
                        Gap(20)
                        Head("走过 ${summary.completed} 站",25)
                        if(summary.completed==0)Caption("在路上确认完成后，足迹会留在这里。")
                        Caption("${summary.visitedCities} 座城市    /    ${if(summary.unconvertedActual.isEmpty())"实付" else "已折算部分"} ${moneyAmount(summary.actualBaseMinor,t.baseCurrency)} ${t.baseCurrency}")
                        if(summary.completed>0)JournalEntry(vm,b)
                        if(summary.completed==0){
                            Gap(14)
                            b.current?.let{next->
                                Menu(next.title,listOfNotNull(b.day(next.dayId)?.let{dayLabel(it)},next.startLocalTime,
                                    "查看下一站").joinToString("  ·  "),Icons.Rounded.DirectionsWalk){vm.locate(next,"跟走")}
                            }
                            Action("查看日程",Icons.Rounded.Today,filled=b.current==null){vm.toDay()}
                        }
                    } else {
                        Spending(b,rates,summary)
                        CostActions(vm,b)
                    }
                    summary.actualByCurrency.forEach { (k,v)->if(k!=t.baseCurrency)Caption("$k  ${moneyAmount(v,k)}"+if(k in summary.unconvertedActual)" · 尚未折算" else " · 已折算") }
                    var open by rememberSaveable {mutableStateOf(false)}
                    if(page=="花费") Menu("汇率快照","${rates.size} 条 · 手动维护",Icons.Rounded.CurrencyExchange){open=!open}
                    if(page=="花费" && open) RateEditor(vm,b,rates,summary)
                }
                items(b.route.filter { if(page=="回顾") it.status!=ItemStatus.PLANNED else it.actualCostMinor!=null || it.expectedCostMinor!=null }) { s ->
                    Row(verticalAlignment=Alignment.CenterVertically){
                        if(page=="花费" && s.type==ItemType.TRANSIT) {
                            Column(Modifier.width(60.dp).background(Tint,Curve).padding(vertical=7.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                Caption("第${b.day(s.dayId)?.dayIndex ?: "–"}天");Head(s.startLocalTime ?: "待定",14,Blue)
                            }
                        } else StationPhoto(s,t,b.day(s.dayId)?.primaryCity,s.stationView(null),Modifier.size(54.dp))
                        Space(12)
                        Menu(s.title,if(page=="回顾") s.progress() else "${s.payer.orEmpty()}  实付 ${s.actualCostMinor?.let { moneyAmount(it,s.currency ?: t.baseCurrency) } ?: "待核"} ${s.currency ?: t.baseCurrency}"){vm.locate(s,"详情")}
                    }
                }
            }
            else -> {

                val values=if(page=="票宿") b.route.filter { if(unpaid) it.ticketOrDeparture() && it.purchased!=true else (it.type==ItemType.HOTEL || it.ticketOrDeparture() || it.isStayTask()) && (date==null || it.dayId==date) }.let {rows->if(vm.focus!=null && !unpaid && date!=null) rows.sortedByDescending {it.id==vm.focus} else rows} else b.on(null)
                item {
                    if(page!="票宿") Head("备选地点",22)
                    if(page=="票宿") {
                        val seats=b.route.filter {it.ticketOrDeparture()}
                        Gap(6);Caption("${seats.size} 段交通   /   ${seats.count{it.purchased!=true}} 张待核对")
                        Strip {
                            if(!unpaid){
                                DayTab("全程",date==null){date=null}
                                b.days.filter {it.id in ticketDays}.forEach {d->DayTab(dayLabel(d),date==d.id){date=d.id}}
                            }
                            if(seats.isNotEmpty())Action(if(unpaid)"显示全部" else "未核票",Icons.Rounded.FilterList){unpaid=!unpaid;if(!unpaid)date=null}
                        }
                    }
                    else Strip { Action("添加备选",Icons.Rounded.Add){vm.edit("stop")};Action("从收藏选"){vm.go("收藏")} }
                    if(values.isEmpty()) {
                        Gap(16)
                        if(page!="票宿")Icon(Icons.Outlined.BookmarkBorder,null,Modifier.size(46.dp)
                            .background(chalk,CircleShape).padding(11.dp),coal)
                        Gap();Head(if(page!="票宿")"还没决定哪天去？" else if(unpaid)"没有待核对的车票" else "还没添加车船或住宿",18)
                        if(page!="票宿")Caption("把感兴趣的地点先放在这里，排好时间后再加到当天。")
                        else if(!unpaid)Action("添加车票或住宿",Icons.Rounded.Add){vm.edit("stop",seed=mapOf("type" to "TRANSIT","dayId" to (date ?: vm.dayId.orEmpty())))}

                    }
                }
                itemsIndexed(values,key={_,s->s.id}) { i,s ->
                    if(page=="票宿") {
                        if(i==0 && s.id==vm.focus) Caption("选中的行程",Blue)
                        if(values.getOrNull(i-1)?.dayId!=s.dayId) b.day(s.dayId)?.let {d->
                            Gap(12);Head(dayLabel(d)+"   "+d.primaryCity.orEmpty(),16)
                        }
                        Ticket(b,s){vm.locate(s,"详情")}
                        return@itemsIndexed
                    }
                    Column(Modifier.clickable { vm.locate(s,"详情") }.padding(vertical=12.dp).fillMaxWidth()) {
                        Row(verticalAlignment=Alignment.Top){
                            StationPhoto(s,t,b.day(s.dayId)?.primaryCity,s.stationView(null),Modifier.size(60.dp))
                            Space(14)
                            Column(Modifier.weight(1f)){
                        Caption(listOfNotNull(b.day(s.dayId)?.let { "D${it.dayIndex}" },s.startLocalTime,s.service,if(s.type==ItemType.TRANSIT) if(s.purchased==true) "已购" else "待核票" else null).joinToString("   "),Blue)
                        Head(s.title,17)
                        Caption(listOfNotNull(s.boarding,s.dropoff,s.nights?.let { "住 $it 晚" },s.actualCostMinor?.let { "实付 ${moneyAmount(it,s.currency ?: t.baseCurrency)} ${s.currency ?: t.baseCurrency}" }).joinToString("  ·  "))
                        if(page=="待安排") Action("安排到当天"){vm.edit("stop",s.id,mapOf("dayId" to (vm.dayId ?: b.days.firstOrNull()?.id.orEmpty())))}
                            }
                        }
                    }
                    Line()
                }
            }
        }
    }
}
@Composable fun Band(icon:ImageVector,label:String,subtitle:String?=null) {
    Row(Modifier.fillMaxWidth().padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(icon,null,Modifier.size(21.dp),coal)
        Space(12);Column(Modifier.weight(1f)){ Head(label,18,coal);subtitle?.let{Caption(it)} }
    }
}
@Composable fun Ticket(b:Book,s:ItemEntity,click:()->Unit) {
    if(s.type==ItemType.HOTEL || s.isStayTask()) {
        Row(Modifier.fillMaxWidth().clickable(onClick=click).padding(vertical=15.dp),verticalAlignment=Alignment.CenterVertically) {
            StationPhoto(s,b.trip,b.day(s.dayId)?.primaryCity,s.stationView(null),Modifier.size(60.dp))
            Space(14)
            Column(Modifier.weight(1f)) {
                val stay=s.stayWindow()
                if(stay.action==StayAction.ARRIVAL){
                    Head(stay.summary.substringBefore(" · "),16)
                    Caption("接驳与步行 ${s.durationMinutes} 分钟")
                    Gap(5)
                    Head(stay.summary.substringAfter(" · ","预计入住时间待核"),15,Blue)
                    Caption(s.title.substringAfter("→").trim()+" · 未确认")
                }else{
                    Head(stay.summary,15,Blue)
                    Head(s.title,17)
                    s.address?.takeIf{it !in s.title}?.let{Caption(it)}
                }
                stay.nights?.let {n->b.day(s.dayId)?.date?.let {date->
                    runCatching{LocalDate.parse(date).plusDays(n.toLong())}.getOrNull()?.let{Caption("预计 $it 退房")}
                }}
                s.actualCostMinor?.let{Caption("实付 ${moneyAmount(it,s.currency ?: b.trip.baseCurrency)} ${s.currency ?: b.trip.baseCurrency}")}
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().clickable(onClick=click).padding(vertical=16.dp)){
            TicketPair(b,s)
            b.trip.guide()?.ticket(s)?.let{
                Gap(9);Caption(it[4]);Caption("原计划 ¥"+it[5]+" · 以实际票面为准")
            }
        }
    }
    Line()
}
@Composable private fun RateEditor(vm:MainViewModel,b:Book,rates:List<ExchangeRateEntity>,summary:TripSummary) {
    val trip=b.trip
    val base=trip.baseCurrency
    val missing=(summary.unconvertedActual+summary.unconvertedExpected).firstOrNull()
    var code by rememberSaveable(trip.id,base){mutableStateOf(missing.orEmpty())}
    var rate by rememberSaveable(trip.id,base){mutableStateOf("")}
    var pending by remember { mutableStateOf<Pair<ExchangeRateEntity,ExchangeRateEntity>?>(null) }
    var saving by remember { mutableStateOf(false) }
    fun commit(value:ExchangeRateEntity,prior:ExchangeRateEntity?=null){
        if(saving)return
        saving=true
        vm.runAction {
            try{
                vm.repo.saveRate(value,forceRecalculate=prior!=null,previous=prior)
                rate=""
                vm.report(if(prior==null)"汇率已保存" else "已重新换算，原币金额不变")
            }finally{saving=false}
        }
    }
    Field(code,"外币代码"){code=it.trim().uppercase()}
    Field(rate,"1 ${code.ifBlank{"单位外币"}} 折合多少 $base",numeric=true){rate=it}
    Action("保存汇率快照",enabled=!saving) {
        val unit=runCatching { minorUnitDigits(code) }.getOrNull()
        val n=rate.toDoubleOrNull()
        when {
            unit==null || code==base->vm.report("请填写不同于 $base 的有效外币代码")
            n==null || !n.isFinite() || n<=0->vm.report("请输入大于零的汇率")
            else->{
                val next=ExchangeRateEntity(trip.id,code,base,n,Instant.now().toString())
                val old=rates.singleOrNull { it.fromCurrency==code && it.toCurrency==base }
                when {
                    old==null->commit(next)
                    old.rate==n->vm.report("这条汇率没有变化")
                    else->pending=old to next
                }
            }
        }
    }
    for(saved in rates){
        Menu("1 ${saved.fromCurrency} = ${saved.rate} ${saved.toCurrency}",saved.capturedAt.take(10)){
            code=saved.fromCurrency
            rate=saved.rate.toString()
        }
    }
    pending?.let { (old,next)->
        val replacement=rates.map{if(it==old)next else it}
        val revised=remember(b,replacement) { SummaryCalculator().calculate(b.items,replacement,base,b.days) }
        val latest=old in rates && next.toCurrency==base
        TravelChoice(onDismissRequest={pending=null},title={Head("重新换算这次旅行的花费")},
            text={Column{
                Text("1 ${next.fromCurrency} 从 ${old.rate} 改为 ${next.rate} $base")
                Gap()
                if(!latest)Caption("汇率已有变化，请取消后重新核对",C.error)
                else if(next.fromCurrency in revised.unconvertedActual || next.fromCurrency in revised.unconvertedExpected)
                    Caption("这次换算超出可显示的金额范围，请核对汇率",C.error)
                else{
                    Text("已折算实付  ${moneyAmount(summary.actualBaseMinor,base)} → ${moneyAmount(revised.actualBaseMinor,base)} $base")
                    Text("已折算预计  ${moneyAmount(summary.expectedBaseMinor,base)} → ${moneyAmount(revised.expectedBaseMinor,base)} $base")
                    Gap()
                    Caption("已完成的行程也会按新汇率重算。每一笔原币金额保留。")
                }
            }},
            confirmButton={Action("确认重算",enabled=latest && !saving && next.fromCurrency !in revised.unconvertedActual &&
                next.fromCurrency !in revised.unconvertedExpected){pending=null;commit(next,old)}},
            dismissButton={Action("取消"){pending=null}})
    }
}

@Composable fun Spending(b:Book,rates:List<ExchangeRateEntity>,sum:TripSummary){
    val t=b.trip
    val parts=remember(b,rates) {b.items.groupBy {when(it.type){
        ItemType.TRANSIT,ItemType.TRANSPORT->"交通"
        ItemType.FOOD->"餐饮"
        ItemType.HOTEL->"住宿"
        else->"游玩及其他"
    }}.mapValues {SummaryCalculator().calculate(it.value,rates,t.baseCurrency,b.days).actualBaseMinor}.filterValues {it>0}.toList().sortedByDescending{it.second} }
    val colors=listOf(Blue,Color(0xff11b3a0),Color(0xffffad51),Color(0xff8986cc))
    Column(Modifier.fillMaxWidth().background(Tint,RoundedCornerShape(20.dp)).padding(18.dp)) {
        Caption((if(sum.unconvertedActual.isEmpty())"已支付" else "实付中已折算的部分")+"    /    "+t.baseCurrency)
        Head(moneyAmount(sum.actualBaseMinor,t.baseCurrency),34)
        Gap();Caption((if(sum.unconvertedExpected.isEmpty())"预计" else "预计中已折算的部分")+
            " ${moneyAmount(sum.expectedBaseMinor,t.baseCurrency)}  ·  预算 ${t.budgetMinor?.let { moneyAmount(it,t.baseCurrency) } ?: "未设"}",Ink)
        val excluded=sum.unconvertedExpected+sum.unconvertedActual
        for(code in excluded) {
            val estimate=sum.expectedByCurrency[code]?.let{"预计 "+moneyAmount(it,code)}
            val paid=sum.actualByCurrency[code]?.let{"实付 "+moneyAmount(it,code)}
            Caption("$code "+listOfNotNull(estimate,paid).joinToString(" · ")+" 暂未计入，请核对汇率",C.error)
        }
        Gap()
        if(parts.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().height(11.dp).clip(CircleShape),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                parts.forEachIndexed { i,p ->Box(Modifier.weight(p.second.toFloat()).fillMaxHeight().background(colors[i])) }
            }
            Gap()
            parts.forEachIndexed { i,p ->Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.size(8.dp).background(colors[i],CircleShape));Space();Caption(p.first,Ink);Spacer(Modifier.weight(1f));Caption(moneyAmount(p.second,t.baseCurrency),Ink)
            }}
        } else if(sum.actualByCurrency.isEmpty())Caption("记下第一笔实付后查看花费分布")
    }
    Gap()
    val pending=b.items.count {it.expectedCostMinor!=null && it.actualCostMinor==null}
    if(pending>0)Caption("还有 $pending 笔预计费用待核对")
}
