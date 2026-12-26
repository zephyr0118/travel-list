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

@OptIn(ExperimentalLayoutApi::class)
@Composable fun Options(values:Map<String,String>,selected:String,set:(String)->Unit) {
    if(values.size<=10 && values.values.all { it.length<=16 }) {
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            values.forEach { (k,v) ->
                val on=k==selected
                Column(Modifier.clickable{set(k)}.heightIn(min=48.dp).padding(horizontal=10.dp),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
                    Text(v,color=if(on)Blue else Sub,fontSize=15.sp,fontWeight=if(on)FontWeight.Medium else FontWeight.Normal)
                    Gap(5);Box(Modifier.size(23.dp,3.dp).background(if(on)Blue else Color.Transparent,CircleShape))
                }
            }
        }
    } else Strip { values.forEach { (k,v) -> Action(v,filled=k==selected){set(k)} } }
}
@Composable fun EditorPage(vm:MainViewModel,b:Book?) {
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
    val scope=rememberCoroutineScope()
    var matches by remember { mutableStateOf(emptyList<PlaceResult>()) }
    fun v(k:String)=values[k].orEmpty()
    @Composable fun field(k:String) {
        val money=k.endsWith("Minor")
        val num=money || k in listOf("durationMinutes","minDurationMinutes","nights","people","extraMinutes","approach","gate","reminderMinutesBefore","suggestedDurationMinutes")
        var display by remember(k) { mutableStateOf(if(money) v(k).toBigDecimalOrNull()?.movePointLeft(2)?.toPlainString().orEmpty() else v(k)) }
        val hint=when(k) { "startLocalTime","lastEntry","closingTime" -> "  HH:mm";"date","startDate","endDate" -> "  YYYY-MM-DD";"timezoneId","defaultTimezoneId" -> "  Asia/Shanghai";else -> if(money) "（主单位）" else "" }
        if(k in listOf("date","startDate","endDate")){
            Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){ Field(v(k),fields[k] ?: k){values[k]=it} }
                Space();DateChoice(v(k)){values[k]=it}
            }
            return
        }
        Field(if(money) display else v(k),(fields[k] ?: k)+hint,if(k=="notes") 3 else 1,numeric=num) {
            display=it
            if(e.kind=="stop" && k=="title" && e.id.isBlank() && v("type").isBlank() && Regex("面馆|餐厅|早餐|午饭|午餐|晚餐|小吃").containsMatchIn(it))values["type"]="FOOD"
            values[k]=if(money && it.isNotBlank()) runCatching { it.toBigDecimal().movePointRight(2).longValueExact().toString() }.getOrDefault("无效金额") else it
        }
    }
    @Composable fun many(keys:String)=keys.split(" ").forEach { field(it) }
    fun save() {
        if (b!=entryBook) { vm.report("资料已变化，请返回后重开编辑");return }
        val changes=values.filter { (k,value) -> value!=existing?.str(k).orEmpty() }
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
        val ops=runCatching { b.expandDates(listOf(Op(e.kind,e.id,changes))) }
            .getOrElse { return vm.report("请核对日期，使用 YYYY-MM-DD") }
        vm.change(b,ops,b.stop(e.id)?.protected()==true || ops.size>1 || e.kind=="day" && e.id.isNotEmpty()) {
            vm.back()
            if(e.kind=="stop" && "dayId" in changes) vm.select(v("dayId").ifBlank { null },e.id.ifBlank { null })
        }
    }
    Column {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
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
                        if(day!=null) Caption(dayLabel(day)+"    "+day.primaryCity.orEmpty(),Blue)
                        field("title")
                        Row {Box(Modifier.weight(1.2f)){field("startLocalTime")};Space();Box(Modifier.weight(1f)){field("durationMinutes")}}
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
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
                        }
                        if(details)field("section")
                    }
                    if(details || e.kind=="place"){
                    Band(Icons.Rounded.Place,"地点与入口")
                    many("city address")
                    if(e.kind=="stop") {
                        var osm by remember{mutableStateOf(false)}
                        var searching by remember{mutableStateOf(false)}
                        Caption("点击查询将发送地名和城市给所选服务。核对分店、城市后选择。")
                        Action(if(searching)"查找中" else "用 OpenStreetMap 搜索",Icons.Rounded.Search,enabled=!searching && v("title").isNotBlank()){
                            searching=true;osm=true
                            scope.launch {
                                runCatching{vm.openAtlas.find(v("title")+" "+v("city"))}.onSuccess{
                                    matches=it
                                    if(it.isEmpty())vm.report("没有匹配，请更换关键词")
                                }.onFailure{vm.report("检索暂不可用")}
                                searching=false
                            }
                        }
                        Caption("© OpenStreetMap contributors · Nominatim")
                        Action("用高德搜索地点",Icons.Rounded.Search) {
                            scope.launch {
                                osm=false;vm.maps.searchPlace(v("title"),v("city")).onSuccess { matches=it;if(it.isEmpty())vm.report("没有匹配地点，请补充城市") }.onFailure {vm.report("搜索不可用，请手动填写地址")}
                            }
                        }
                        matches.forEach { p -> Menu(p.name,p.address.orEmpty()) {
                            values["title"]=p.name;values["address"]=p.address.orEmpty()
                            p.point?.let { values["latitude"]=it.latitude.toString();values["longitude"]=it.longitude.toString();values["datum"]=if(osm)"WGS84" else "GCJ-02" }
                            matches=emptyList()
                        } }
                        if(v("type") !in listOf("TRANSIT","TRANSPORT")) many("boarding dropoff approach")
                        Band(Icons.Rounded.Notifications,"费用与提醒")
                        many("expectedCostMinor actualCostMinor currency payer reminderMinutesBefore")
                        Caption("留空关闭提醒。需设置日期、时区与开始时间，系统可能延后通知。")
                        many("minDurationMinutes timezoneId")
                    } else { many("notes suggestedDurationMinutes sourceType sourceText") }
                    many("openingHoursRaw lastEntry closingTime localName countryCode priceNote")
                    }
                }
            }
            if(e.id.isNotEmpty() && b!=null && e.kind!="trip") Menu("删除此项","先预览，再确认") {vm.change(b,listOf(Op(e.kind,e.id,delete=true)),true)}
        }
        Line()
        Row(Modifier.fillMaxWidth().padding(10.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            Action("取消"){vm.back()}
            Action("保存",Icons.Rounded.Check,true,!vm.saving){save()}
        }
    }
}

@Composable fun Places(vm:MainViewModel,b:Book?) {
    val places by vm.repo.places.collectAsState(emptyList())
    val trips by vm.trips.collectAsState()
    var q by rememberSaveable {mutableStateOf("")}
    var item by remember {mutableStateOf<PlaceEntity?>(null)}
    var batch by rememberSaveable{mutableStateOf(false)}
    var dayMenu by remember{mutableStateOf(false)}
    var map by remember{mutableStateOf(false)}
    val chosen=remember{mutableStateListOf<String>()}
    val candidates=remember(places,q){places.filter{q in it.name+it.city+it.tags}.sortedBy{it.city}}
    val selection=candidates.filter{it.id in chosen}
    if(dayMenu && b!=null)AlertDialog(onDismissRequest={dayMenu=false},title={Head("加入 "+b.trip.name)},text={Column(Modifier.verticalScroll(rememberScrollState())){
     b.days.forEach{d->Menu(dayLabel(d),d.title.orEmpty()){
      val ops=selection.map{p->Op("stop","",mapOf("title" to p.name,"city" to p.city.orEmpty(),"address" to p.address.orEmpty(),"notes" to p.notes.orEmpty(),"dayId" to d.id,"durationMinutes" to p.suggestedDurationMinutes?.toString().orEmpty()))}
      dayMenu=false;vm.change(b,ops,true)
     }}
    }},confirmButton={Action("关闭"){dayMenu=false}})

    LazyColumn(contentPadding=PaddingValues(17.dp)) {
        item {
            Head("想去的地方",24)
            Caption("按城市或分组找，加入旅行后单独编辑。")
            Gap()
            Field(q,"搜地点、城市、分组"){q=it}
            Strip{
                Action("收藏地点",Icons.Rounded.Add){ vm.edit("place") }
                if(places.isNotEmpty())Action(if(batch)"取消多选" else "多选"){batch=!batch;chosen.clear()}
                if(b!=null && candidates.isNotEmpty())Action(if(map)"收起地图" else "地图"){map=!map}
            }
            if(batch && selection.isNotEmpty())Strip{
                if(b!=null && b.days.isNotEmpty())Action("加入某天 · ${selection.size}",filled=true){dayMenu=true}
                Action("从收藏规划"){vm.studio.open(null,text="请用这些候选安排旅行，先核对城市和时间。"+selection.joinToString("、"){it.city.orEmpty()+it.name},fresh=true)}
            }
            if(map && b!=null && candidates.isNotEmpty()){
                val list=candidates.take(100).map{p->ItemEntity(p.id,b.trip.id,null,PoolState.TRIP_POOL,ItemType.SIGHTSEEING,p.name,city=p.city,address=p.address,sortOrder=0,createdAt="",updatedAt="")}
                Box(Modifier.height(220.dp)){World(vm,b,list,220){s->item=candidates.find{it.id==s.id};q=s.title;map=false}}
                if(list.size<candidates.size)Caption("地图显示前 100 个，请搜索城市缩小范围。")
            }
            if(places.isEmpty()){
                Head("收下想去的地方",18)
                Caption("添加地点，或从行程中打开一站，点收藏即可。")
                Menu("粘贴攻略或识别截图",icon=Icons.Rounded.ContentPaste){vm.newWish(true)}
                if(b!=null)Menu("从已有旅行挑选",b.trip.name,Icons.Rounded.Map){vm.go("日程")}
            } else if(places.none {q in it.name+it.city+it.tags}) Caption("没找到，试试只输入城市名。")
        }
        items(candidates,key={it.id}) { p ->
            Row(Modifier.fillMaxWidth().clickable {if(batch){if(p.id in chosen)chosen.remove(p.id)else chosen.add(p.id)}else item=if(item==p)null else p}.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                Picture(scene(p.name,region=p.city.orEmpty()),Modifier.size(104.dp,88.dp).clip(Curve))
                Space(14)
                Column(Modifier.weight(1f)){Head(p.name,17);Caption(listOfNotNull(p.city,p.address,p.tags).joinToString("  "))}
                if(batch)Checkbox(p.id in chosen,null)else Icon(if(p==item)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,tint=Sub)
            }
            if(item==p) {
                Strip {
                    Action("编辑"){vm.edit("place",p.id)}
                    Action("问 AI"){vm.studio.open(null,text="想去"+p.city.orEmpty()+p.name+"，怎样安排？",fresh=true)}
                }
                trips.filterNot { it.archived }.forEach { t -> Menu("加入 ${t.name}","复制到待安排"){vm.runAction {
                    if(vm.repo.isPlaceInTrip(p.id,t.id)) vm.report("已经在这趟旅行中")
                    else { vm.repo.addPlaceToTrip(p.id,t.id);vm.choose(t.id);vm.go("待安排") }
                }} }
            }
        }
    }
}

@Composable fun Toolkit(vm:MainViewModel,b:Book,page:String) {
    val rates by remember(b.trip.id) { vm.repo.rates(b.trip.id) }.collectAsState(emptyList())
    val t=b.trip
    var date by rememberSaveable(vm.dayId) { mutableStateOf(vm.dayId?.takeIf {id-> b.on(id).any{it.type in listOf(ItemType.TRANSIT,ItemType.HOTEL)}}) }
    var unpaid by rememberSaveable { mutableStateOf(false) }
    LazyColumn(contentPadding=PaddingValues(17.dp)) {
        when(page) {
            "清单" -> {
                val packed=b.checks.count {it.checked}
                item {
                    Band(Icons.Rounded.Luggage,"出发前的准备",t.name)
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
            "冲突" -> items(b.issues()) { Menu(it,"查看相关日程") { b.route.lastOrNull { s -> it.contains(s.title) }?.let { vm.locate(it) } ?: vm.go("花费") } }
            "回顾","花费" -> {
                val summary=SummaryCalculator().calculate(b.items,rates,t.baseCurrency,b.days)
                item {
                    if(page=="回顾") {
                        Picture(t.art(),Modifier.fillMaxWidth().height(161.dp).clip(Curve),t.mine(),true,true);Gap()
                        Head("走过 ${summary.completed} 站",25)
                        if(summary.completed==0)Caption("在路上确认完成后，足迹会留在这里。")
                        Caption("${summary.visitedCities} 座城市    /    实付 ${summary.actualBaseMinor/100.0} ${t.baseCurrency}")
                    } else Spending(b,rates,summary)
                    summary.actualByCurrency.forEach { (k,v)->if(k!=t.baseCurrency)Caption("$k  ${v/100.0}") }
                    var open by rememberSaveable {mutableStateOf(false)}
                    if(page=="花费") Menu("汇率快照","${rates.size} 条 · 手动维护",Icons.Rounded.CurrencyExchange){open=!open}
                    if(page=="花费" && open) {
                        var cur by remember {mutableStateOf("")};var rate by remember {mutableStateOf("")}
                        Field(cur,"外币代码"){cur=it.uppercase()}
                        Field(rate,"1 外币折合 ${t.baseCurrency}",numeric=true){rate=it}
                        Action("保存汇率快照") {vm.runAction {
                            val n=rate.toDouble()
                            require(n.isFinite() && n>0)
                            vm.repo.saveRate(ExchangeRateEntity(t.id,java.util.Currency.getInstance(cur).currencyCode,t.baseCurrency,n,Instant.now().toString()))
                            vm.report("已保存")
                        }}
                        rates.forEach { Caption("${it.fromCurrency} → ${it.toCurrency}   ${it.rate}") }
                    }
                }
                items(b.route.filter { if(page=="回顾") it.status!=ItemStatus.PLANNED else it.actualCostMinor!=null || it.expectedCostMinor!=null }) { s ->
                    Row(verticalAlignment=Alignment.CenterVertically){
                        if(page=="花费" && s.type==ItemType.TRANSIT) {
                            Column(Modifier.width(60.dp).background(Tint,Curve).padding(vertical=7.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                Caption("第${b.day(s.dayId)?.dayIndex ?: "–"}天");Head(s.startLocalTime ?: "待定",14,Blue)
                            }
                        } else Picture(s.art(t),Modifier.size(54.dp).clip(Curve),s.photoUri)
                        Space(12)
                        Menu(s.title,if(page=="回顾") s.progress() else "${s.payer.orEmpty()}  实付 ${s.actualCostMinor?.let { it/100.0 } ?: "待核"} ${s.currency ?: t.baseCurrency}"){vm.locate(s,"详情")}
                    }
                }
            }
            else -> {

                val values=if(page=="票宿") b.route.filter { if(unpaid) it.type==ItemType.TRANSIT && it.purchased!=true else (it.type in listOf(ItemType.HOTEL,ItemType.TRANSIT) || it.isStayTask()) && (date==null || it.dayId==date) }.let {rows->if(vm.focus!=null && !unpaid && date!=null) rows.sortedByDescending {it.id==vm.focus} else rows} else b.on(null)
                item {
                    if(page!="票宿") Head("备选地点",22)
                    if(page=="票宿") {
                        val seats=b.route.filter {it.type==ItemType.TRANSIT}
                        Gap(6);Caption("${seats.size} 段车船   /   ${seats.count{it.purchased!=true}} 张待核对")
                        Strip {
                            if(!unpaid){
                                DayTab("全程",date==null){date=null}
                                b.days.filter {d->b.route.any{it.dayId==d.id && it.type in setOf(ItemType.HOTEL,ItemType.TRANSIT)}}.forEach {d->DayTab(dayLabel(d),date==d.id){date=d.id}}
                            }
                            if(seats.size>1)Action(if(unpaid)"显示全部" else "未核票",Icons.Rounded.FilterList){unpaid=!unpaid}
                        }
                    }
                    else Strip { Action("添加备选",Icons.Rounded.Add){vm.edit("stop")};Action("从收藏选"){vm.go("收藏")} }
                    if(values.isEmpty()) {
                        Gap(16)
                        if(page!="票宿")Picture(Scene.NIGHT,Modifier.fillMaxWidth().height(163.dp).clip(Curve),large=true,mark=true)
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
                        Picture(s.art(t),Modifier.fillMaxWidth().height(112.dp).clip(Curve),s.photoUri,true,true)
                        Caption(listOfNotNull(b.day(s.dayId)?.let { "D${it.dayIndex}" },s.startLocalTime,s.service,if(s.type==ItemType.TRANSIT) if(s.purchased==true) "已购" else "待核票" else null).joinToString("   "),Blue)
                        Head(s.title,17)
                        Caption(listOfNotNull(s.boarding,s.dropoff,s.nights?.let { "住 $it 晚" },s.actualCostMinor?.let { "实付 ${it/100.0} ${s.currency ?: t.baseCurrency}" }).joinToString("  ·  "))
                        if(page=="待安排") Action("安排到当天"){vm.edit("stop",s.id,mapOf("dayId" to (vm.dayId ?: b.days.firstOrNull()?.id.orEmpty())))}
                    }
                    Line()
                }
            }
        }
    }
}
@Composable fun Band(icon:ImageVector,label:String,subtitle:String?=null) {
    Row(Modifier.fillMaxWidth().padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(43.dp).background(C.primaryContainer,Curve),contentAlignment=Alignment.Center){Icon(icon,null,Modifier.size(23.dp),Blue)}
        Space(12);Column(Modifier.weight(1f)){ Head(label,19);subtitle?.let{Caption(it)} }
    }
}
@Composable fun Ticket(b:Book,s:ItemEntity,click:()->Unit) {
    if(s.type==ItemType.HOTEL || s.isStayTask()) {
        Row(Modifier.fillMaxWidth().clickable(onClick=click).padding(vertical=15.dp),verticalAlignment=Alignment.CenterVertically) {
            Picture(s.art(b.trip),Modifier.size(95.dp,89.dp).clip(Curve),s.photoUri)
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
                s.actualCostMinor?.let{Caption("实付 ${it/100.0} ${s.currency ?: b.trip.baseCurrency}")}
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().clickable(onClick=click).padding(vertical=16.dp)){
            Row(verticalAlignment=Alignment.CenterVertically) {
                Icon(if(s.art(b.trip)==Scene.FERRY)Icons.Rounded.DirectionsBoat else Icons.Rounded.Train,null,tint=Blue)
                Space()
                Box(Modifier.weight(1f)){Head(s.service ?: s.title,17)}
                Caption(if(s.purchased==true)"已购票" else "待核票",if(s.purchased==true) Sub else C.error)
            }
            b.trip.guide()?.ticket(s)?.let{Caption(it[4]);Caption("原计划 ¥"+it[5]+" · 以实际票面为准")}
            Gap(10)
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Head(s.dayLabel()+(s.startLocalTime ?: "待定"),20)
                    Head(s.boarding ?: s.address ?: s.title,15)
                }
                Icon(Icons.Rounded.East,null,Modifier.padding(horizontal=10.dp),Blue)
                Column(Modifier.weight(1f),horizontalAlignment=Alignment.End){
                    if(s.finishLabel()!=null)Head(s.finishLabel()!!,20) else Caption("到达待核")
                    Head(s.dropoff ?: "下车点待定",15)
                }
            }
            Gap(9)
            if(s.service!=null && s.sourceVisit==null && s.title!=s.boarding)Caption(s.title)
            Caption(listOfNotNull(s.approach?.let{"路上约 $it 分"},s.gate?.let{"提前 $it 分进站"},s.actualCostMinor?.let{"实付 ${it/100.0} ${s.currency ?: b.trip.baseCurrency}"}).joinToString("  ·  "))
        }
    }
    Line()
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
        Caption("已支付    /    ${t.baseCurrency}")
        Head(java.math.BigDecimal.valueOf(sum.actualBaseMinor,2).toPlainString(),34)
        Gap();Caption("预计 ${sum.expectedBaseMinor/100.0}  ·  预算 ${t.budgetMinor?.let { it/100.0 } ?: "未设"}",Ink)
        Gap()
        if(parts.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().height(11.dp).clip(CircleShape),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                parts.forEachIndexed { i,p ->Box(Modifier.weight(p.second.toFloat()).fillMaxHeight().background(colors[i])) }
            }
            Gap()
            parts.forEachIndexed { i,p ->Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.size(8.dp).background(colors[i],CircleShape));Space();Caption(p.first,Ink);Spacer(Modifier.weight(1f));Caption("${p.second/100.0}",Ink)
            }}
        } else Caption("记下第一笔实付后查看花费分布")
    }
    Gap()
    Caption("${b.items.count {it.expectedCostMinor!=null && it.actualCostMinor==null}} 笔预计费用待核对 · 无汇率的外币单列")
}

