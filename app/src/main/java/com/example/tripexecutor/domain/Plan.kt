package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.*
import java.util.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*

/** A read-only join with the encrypted receipt cache. Never written into
 * a user's stop, their undo log, a backup or a shared trip. */
data class RouteReading(val from:ItemEntity,val to:ItemEntity,val clock:ConnectionClock)

data class Book(val trip: TripEntity, val days: List<DayEntity>, val items: List<ItemEntity>,
    val checks: List<ChecklistEntity> = emptyList(), val places: List<PlaceEntity> = emptyList(),
    internal val readings:Map<String,RouteReading> = emptyMap()) {
    // One set of indexes per immutable Room snapshot. Reordering creates a
    // new snapshot, so map, detail and summary always see the same order.
    private val dates by lazy { days.associateBy { it.id } }
    private val stops by lazy { items.associateBy { it.id } }
    private val grouped by lazy { items.groupBy { it.dayId }.mapValues { (_,rows)->rows.sortedBy { it.sortOrder } } }
    fun day(id: String?) = dates[id]
    fun stop(id: String?) = stops[id]
    fun on(id: String?) = grouped[id].orEmpty()
    val route by lazy { items.filter { it.dayId != null }.sortedWith(compareBy<ItemEntity> { day(it.dayId)?.dayIndex }.thenBy { it.sortOrder }) }
    val current by lazy { route.firstOrNull { it.status == ItemStatus.ACTIVE } ?: route.firstOrNull { it.status == ItemStatus.PLANNED } }
    // Older saves and a proposal involving a locked stop may still carry a
    // duration for a now-skipped origin. Read such a leg as unknown without
    // changing the stored plan or the undo history. Skipping a note or a
    // rest does not change the physical origin. Never cross a day boundary.
    private val interruptedArrivals by lazy {
        if (items.none { it.status == ItemStatus.SKIPPED }) emptySet<String>()
        else buildSet {
            for ((date, rows) in grouped) {
                if (date == null) continue
                var skipped = false
                for (row in rows) {
                    if (row.type == ItemType.NOTE || row.type == ItemType.BUFFER || row.type == ItemType.FREE_TIME) continue
                    if (row.status == ItemStatus.SKIPPED) skipped = true
                    else if (skipped) {
                        add(row.id)
                        skipped = false
                    }
                }
            }
        }
    }
    private val physicalOrigins by lazy { predecessors() }
    internal fun skippedOrigin(to:ItemEntity):Boolean {
        if(to.id !in interruptedArrivals)return false
        val confirmed=to.stationSources()?.reviewedOrigin ?: return true
        val before=physicalOrigins[to.id] ?: return true
        return confirmed!=to.reviewedOriginKey(before,day(to.dayId) ?: return true)
    }
    private val arrivals by lazy {
        buildMap<String,ItemEntity>{
            for(stops in grouped.values){
                var before:ItemEntity?=null
                for(stop in stops){
                    if(stop.status==ItemStatus.SKIPPED)continue
                    if(before!=null)put(stop.id,before)
                    before=stop
                }
            }
        }
    }
    // Keep a forecast separate from the traveller's original schedule and
    // real check-in. A changed gate, position, time or day breaks the link.
    private val shiftedDepartures by lazy {
        buildMap<String,Int> {
            for(next in route){
                if(next.status!=ItemStatus.PLANNED || next.travelEvidence?.contains("\"departureShift\"")!=true)continue
                val from=arrivals[next.id] ?: continue
                if(from.status!=ItemStatus.ACTIVE)continue
                val shift=next.stationSources()?.departureShift ?: continue
                val date=day(next.dayId) ?: continue
                if(shift.origin==next.shiftOrigin(from,date))put(from.id,shift.minutes)
            }
        }
    }
    internal fun departureOffset(from:ItemEntity):Int {
        if(from.status==ItemStatus.ACTIVE)return shiftedDepartures[from.id] ?: 0
        if(from.status!=ItemStatus.COMPLETED || from.actualCompletedAt==null)return 0
        val end=at(from)?.plusMinutes(from.durationMinutes?.toLong() ?: return 0) ?: return 0
        val real=runCatching{Instant.parse(from.actualCompletedAt)}.getOrNull() ?: return 0
        // A check-in added retrospectively outside the service day is not
        // a live routing time. Round departure up to a whole map minute.
        val elapsed=Duration.between(end.toInstant(),real).toMillis()
        return if(elapsed in -86_400_000L..86_400_000L) -Math.floorDiv(-elapsed,60_000L).toInt() else 0
    }
    internal fun clockFor(to:ItemEntity):ConnectionClock? {
        val latest=readings[to.id]
        if(latest!=null && latest.to==to && latest.from==arrivals[to.id] &&
            (to.preferredMode()==null || to.preferredMode()==latest.clock.mode))return latest.clock
        return to.connectionClock()
    }
    /** A copied cloud transfer is neither a new measurement nor a hand-entered
     * allowance. Only a reading bound to this exact pair can supersede it. */
    internal fun importedApproach(to:ItemEntity):StationSources? {
        if(to.travelEvidence?.contains("\"restored\"")!=true)return null
        val source=to.stationSources()?.takeIf{it.restored && it.incomingReceipt!=null} ?: return null
        val current=readings[to.id]
        return source.takeUnless{current!=null && current.clock===clockFor(to)}
    }
    internal fun plannedApproach(to:ItemEntity):Int? {
        if(to.status==ItemStatus.SKIPPED || skippedOrigin(to) || importedApproach(to)!=null)return null
        val before=arrivals[to.id]
        if(before?.deliversTo(to)==true)return 0
        val clock=clockFor(to)
        if(clock!=null){
            if(before==null || before.stationSources()?.cloudVisit!=clock.fromVisit)return null
            val chosen=to.preferredMode()
            if((chosen==null || chosen==clock.mode) && clock.variable && clock.departure!=null &&
                departureSeconds(before)!=clock.departure)return null
            // Preserve the larger planned transfer allowance without adding
            // it on top of the actual road. A manual selection supersedes it.
            if(chosen==null || chosen==clock.mode && readings[to.id]?.clock===clock)
                return maxOf(to.approach ?: 0,(clock.seconds+59)/60)
        }
        return to.approach
    }

    fun issues(): List<String> = buildList {
        var finish: Instant? = null
        var previous = ""
        for (d in days.sortedBy { it.dayIndex }) {
            var previousZone:ZoneId?=null
            val stops = on(d.id).filter { it.status != ItemStatus.SKIPPED }
            if (d.date == null) finish = null
            for (s in stops) {
                if(s.startLocalTime==null)continue
                val local=s.clockStart(d,trip.defaultTimezoneId)
                if (local==null) { add("${s.title} 时间或时区需确认"); continue }
                if(s.arrivalTimezoneId!=null && ticketArrive(s)==null) {
                    add("${s.title} 到达时间待核，请确认日期、两地时区和实际历时")
                }
                val instant=local.toInstant()
                val need = s.requiredTravel(plannedApproach(s))
                val window=runCatching { VisitWindow(s.lastEntry?.let(LocalTime::parse),s.closingTime?.let(LocalTime::parse)) }
                if(window.isFailure)add("${s.title} · 开放时限需确认")
                window.getOrNull()?.check(local,s.durationMinutes ?: 0)?.let{add("${s.title} · $it")}
                val regional=ZoneId.of(s.timezoneId ?: d.timezoneId ?: trip.defaultTimezoneId ?: "UTC")
                val needsDate=d.date==null && previousZone?.uncertainAcross(regional)==true
                if(needsDate)add("$previous → ${s.title} 跨时区，请先确认日期")
                previousZone=regional
                val shortage = finish?.takeUnless { needsDate }?.let { Duration.between(instant.minusSeconds(60L*need), it).toMinutes() } ?: 0
                if (shortage > 0) add("$previous → ${s.title} 缺 $shortage 分钟")
                finish = instant.plusSeconds(60L*((s.durationMinutes ?: 0)+departureOffset(s)))
                previous = s.title
            }
        }
        val cost = money()
        trip.budgetMinor?.let { if (cost > it) add("已超预算 ${moneyAmount(cost-it,trip.baseCurrency)} ${trip.baseCurrency}") }
    }
}

// Guard possible commitments, including ambiguous rules and questions.
// This is deliberately broader than the evidence needed to mark a task done.
private val bookingProof=Regex("已(?:预约|预订|订票|预定|出票|付款|购票|购入|买票|购买)|"+
    "(?:预约|预订|订票|购票|出票|付款)成功|不可更改")
internal fun ItemEntity.reserved()=bookingNote?.let{bookingProof.containsMatchIn(it.filterNot(Char::isWhitespace))}==true
fun ItemEntity.protected() = fixedLevel == FixedLevel.HARD || purchased == true || reserved() ||
    arrivedAt!=null || actualCompletedAt!=null ||
    priority == Priority.MUST_GO || status != ItemStatus.PLANNED || bufferLocked
fun ItemEntity.destination() = boarding ?: address ?: routeTitle()
fun String.plusMinutesSafe(minutes: Int): String {
    val n = LocalTime.parse(this).toSecondOfDay()/60 + minutes
    require(n in 0..1439) { "调整将跨日，请先选目标日期" }
    return LocalTime.ofSecondOfDay(n*60L).toString()
}

data class Connection(val leave: ZonedDateTime, val arrival: ZonedDateTime, val slack: Long, val departure: ZonedDateTime) {
    fun label(): String {
        val clock = java.time.format.DateTimeFormatter.ofPattern("MM/dd HH:mm")
        return "最晚 ${clock.format(leave)} 出发\n预计 ${clock.format(arrival)} 到站 · " + when {
            arrival >= departure -> "可能赶不上，请核对班次"
            slack < 0 -> "已占用 ${-slack} 分钟缓冲"
            slack >= 1440 -> "余 ${slack/1440} 天 ${slack%1440/60} 小时 ${slack%60} 分"
            slack >= 60 -> "余 ${slack/60} 小时 ${slack%60} 分"
            else -> "余 $slack 分钟"
        }
    }
}
fun connection(departure: ZonedDateTime, now: Instant, approach: Int?, gate: Int?, buffer:Int=0): Connection? {
    if (approach == null || gate == null) return null
    val leave = departure.minusMinutes(approach.toLong()+gate+buffer)
    // The itinerary and its countdown display whole clock minutes. Sample them together.
    val minute = now.truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
    return Connection(leave, minute.atZone(departure.zone).plusMinutes(approach.toLong()),
        Duration.between(minute,leave).toMinutes(),departure)
}
fun Book.connectionTo(s: ItemEntity, now: Instant) = runCatching {
    val d = day(s.dayId)!!
    val local=LocalDate.parse(d.date).plusDays(s.dateShift?.toLong() ?: 0).atTime(LocalTime.parse(s.startLocalTime))
    val zone=ZoneId.of(s.timezoneId ?: d.timezoneId ?: trip.defaultTimezoneId)
    require(zone.rules.getValidOffsets(local).size==1)
    connection(local.atZone(zone),now,approachTo(s,now.toEpochMilli())?.doorMinutes,s.gate,s.extraMinutes ?: 0)
}.getOrNull()

@Serializable data class Op(val kind: String, val id: String = "", val set: Map<String,String> = emptyMap(),
    val delete: Boolean = false, @Transient internal val fromDelay:Int?=null)
@Serializable data class Suggestions(val changes: List<Op> = emptyList(), val answer: String = "")
@Serializable data class Delta(val kind: String, val id: String, val before: JsonObject?, val after: JsonObject?) {
    val label get() = listOfNotNull(after,before).firstNotNullOfOrNull { r -> listOf("title","name","text","primaryCity","dayIndex").firstNotNullOfOrNull { r[it]?.jsonPrimitive?.contentOrNull } } ?: "未命名"
    fun describe(b: Book): String {
        fun value(k: String, v: JsonElement?): String {
            val t = v?.jsonPrimitive?.contentOrNull ?: return "未设"
            if(k=="editedSteps")return Json.decodeFromString<List<Beat>>(t).joinToString("\n"){it.time+"  "+it.action}
            if (k == "dayId") return b.day(t)?.let { "第${it.dayIndex}天" } ?: "待排"
            if(k=="type")return when(t) {
                "SIGHTSEEING"->"景点";"FOOD"->"美食";"HOTEL"->"住宿";"TRANSIT"->"车船";"TRANSPORT"->"市内交通"
                "SHOPPING"->"购物";"ACTIVITY"->"活动";"FREE_TIME"->"休息";"BUFFER"->"机动";"NOTE"->"笔记";else->t
            }
            if(k=="travelWindow")return TravelWindow.decode(t)?.display() ?: "需重新核对"
            if(k=="arrivalContext")return "已关联"
            if(k=="travelEvidence"){
                val data=runCatching{StationSources.decode(t)}.getOrNull() ?: return "需复核"
                data.departureShift?.let{return "前站预计晚 "+it.minutes+" 分钟出发"}
                if(data.edited)return "需复核"
                data.connectionClock?.let{return it.mode+" · "+((it.seconds+59)/60)+" 分钟"}
                return if(data.entries.isEmpty())"按原计划" else "${data.entries.size} 条"
            }
            if(k in listOf("photoUri","coverValue","notePhotos"))return "已关联"
            if(k in listOf("status","coverType","fixedLevel","priority")) return when(t){
                "DRAFT"->"草案";"UPCOMING"->"待出发";"IN_PROGRESS"->"在途中";"ARCHIVED"->"已归档"
                "COMPLETED"->"已完成";"ACTIVE"->"已到达";"PLANNED"->"计划";"SKIPPED"->"已跳过"
                "FLEXIBLE"->"灵活";"SOFT"->"尽量不动";"HARD"->"锁定";"OPTIONAL"->"可舍弃"
                "PREFER"->"想去";"MUST_GO"->"必去";"PHOTO"->"我的照片";"AUTO"->"默认配图";else->t
            }
            if (k.endsWith("Minor")) {
                val row=if(after?.get(k)==v)after else before
                val unit=row?.str("currency") ?: row?.str("baseCurrency") ?: b.trip.baseCurrency
                return moneyAmount(t.toLong(),unit)+" "+unit
            }
            return when(t) { "true" -> "是"; "false" -> "否"; else -> t }
        }
        return when {
            after == null -> "删除 · $label"
            before == null -> "添加 · $label  " + listOf("dayId","startLocalTime","durationMinutes").filter { after[it] != JsonNull && it in after }.joinToString(" · ") { value(it,after[it]) }
            else -> label + "\n" + after.keys.filter {
                // A progress change supplies its own event timestamp. Keep
                // the readable decision, not three internal ISO fields.
                val automatic = kind == "stop" && after["status"] != before["status"] &&
                    it in setOf("skippedAt", "arrivedAt", "actualCompletedAt")
                !automatic && it != "updatedAt" && it != "poolState" && after[it] != before[it]
            }.joinToString("\n") {
                if(it=="editedSteps"){
                    val old=b.stop(id)?.beats().orEmpty()
                    val steps=after[it]?.jsonPrimitive?.contentOrNull?.let{v->Json.decodeFromString<List<Beat>>(v)}.orEmpty()
                    val kept=steps.filter{row->old.any{a->a.time==row.time && a.action==row.action}}
                    (listOf("站内步骤 · 保留 ${kept.size} 步")+
                        old.filter{a->steps.none{r->r.id==a.id}}.map{a->"略过 "+a.action}+
                        (steps-kept.toSet()).map{row->(old.find{a->a.id==row.id}?.time?.let{time->"$time → "} ?: "")+row.time+"  "+row.action}).joinToString("\n")
                }else if(it=="travelEvidence" && value(it,after[it]).startsWith("前站预计晚 "))value(it,after[it])
                else "${fields[it] ?: it}  ${value(it,before[it])} → ${value(it,after[it])}"
            }
        }
    }
}

val fields = mapOf("travelWindow" to "建议时段","arrivalHint" to "建议走法","arrivalContext" to "接驳站点","travelEvidence" to "参考资料","entranceNote" to "入口说明","bookingNote" to "预约说明","notePhotos" to "备注照片","subtype" to "内容类型","placeHints" to "别名","editedSteps" to "站内步骤","archived" to "归档","datum" to "坐标系","coverValue" to "封面照片","coverType" to "封面","dayIndex" to "天序","name" to "名称","cities" to "目的地","people" to "人数","budgetMinor" to "预算","baseCurrency" to "币种","theme" to "主题","pace" to "强度","preferences" to "偏好","startDate" to "出发日","endDate" to "结束日","defaultTimezoneId" to "旅行时区",
    "primaryCity" to "城市","date" to "日期","timezoneId" to "时区","arrivalTimezoneId" to "到达时区","title" to "名称","durationMinutes" to "停留分钟","minDurationMinutes" to "最短停留","startLocalTime" to "开始","endLocalTime" to "结束","dayId" to "日期","sortOrder" to "顺序","type" to "类别","fixedLevel" to "锁定","priority" to "优先程度","notes" to "私人备注","city" to "城市","address" to "导航地址","boarding" to "上车 / 集合点","dropoff" to "下车 / 出口","service" to "班次","purchased" to "已购票","approach" to "预计路上分钟","gate" to "提前进站分钟","extraMinutes" to "额外缓冲分钟","lastEntry" to "最晚入场","closingTime" to "闭馆时间","section" to "分段标题","nights" to "入住晚数","payer" to "付款人","actualCostMinor" to "实付","expectedCostMinor" to "预计费用","currency" to "币种","openingHoursRaw" to "营业时间","reminderMinutesBefore" to "提前提醒分钟","reminderEnabled" to "开启提醒","status" to "进度","tags" to "收藏分组","text" to "清单内容","checked" to "已打包","latitude" to "纬度","longitude" to "经度","photoUri" to "照片","localName" to "当地名称","countryCode" to "国家","priceNote" to "票价备注","suggestedDurationMinutes" to "建议时长","sourceText" to "原文","sourceType" to "来源")
val allowed = mapOf(
    "trip" to "name cities people budgetMinor baseCurrency theme pace preferences startDate endDate defaultTimezoneId countries archived",
    "day" to "primaryCity date title timezoneId",
    "stop" to "editedSteps title type dayId startLocalTime durationMinutes minDurationMinutes fixedLevel priority notes city address boarding dropoff service purchased approach gate extraMinutes lastEntry closingTime section nights payer expectedCostMinor actualCostMinor currency openingHoursRaw reminderMinutesBefore status localName countryCode priceNote sortOrder",
    "check" to "text notes checked sortOrder",
    "place" to "name tags notes city address openingHoursRaw localName countryCode suggestedDurationMinutes priceNote"
).mapValues { it.value.split(" ") }
val planJson = Json { encodeDefaults=true }
inline fun <reified T> T.row() = planJson.encodeToJsonElement(this).jsonObject
inline fun <reified T> JsonObject.entity(): T = planJson.decodeFromJsonElement(this)
fun Book.rows(kind: String): List<JsonObject> = when(kind) {
    "trip" -> listOf(trip.row())
    "day" -> days.map { it.row() }
    "stop" -> items.map { it.row() }
    "place" -> places.map { it.row() }
    "check" -> checks.map { it.row() }
    else -> error("未知对象")
}
fun JsonObject.str(k: String) = get(k)?.jsonPrimitive?.contentOrNull
fun Book.withChanges(changes: List<Delta>): Book {
    fun <T> merge(kind: String, list: List<T>, id: (T)->String, decode:(JsonObject)->T): List<T> {
        val selected = changes.filter { it.kind == kind }.associateBy { it.id }
        return list.filterNot { id(it) in selected } + selected.values.mapNotNull { it.after?.let(decode) }
    }
    return Book(changes.find { it.kind=="trip" }?.after?.entity() ?: trip,
        merge("day",days,{ it.id },{ it.entity() }).sortedBy { it.dayIndex },
        merge("stop",items,{ it.id },{ it.entity() }), merge("check",checks,{ it.id },{ it.entity() }),
        merge("place",places,{ it.id },{ it.entity() }))
}

fun safeText(s: String): Boolean = s.length <= 4096 && !Regex("""(?i)(?:javascript|file|data|content|intent|https?|tel|sms):|[\u0000-\u0008]|ignore (?:all |previous )*instructions|忽略.{0,10}(?:指令|规则)|(?:sk-|along_)[A-Za-z0-9_-]{16}""").containsMatchIn(s)

/** Changes to the reporting currency must not redenominate historic fares.
 * The original ISO code is materialized in the same reversible edit. */
internal fun Book.preserveExpenseUnits(ops:List<Op>):List<Op> {
    val currency=ops.firstOrNull{it.kind=="trip"}?.set?.get("baseCurrency")?.uppercase()
    if(currency.isNullOrBlank() || currency==trip.baseCurrency)return ops
    val inherited=items.filter{it.currency==null && (it.actualCostMinor!=null || it.expectedCostMinor!=null)}
        .mapTo(mutableSetOf()){it.id}
    if(inherited.isEmpty())return ops
    val pin=mapOf("currency" to trip.baseCurrency)
    return ops.map { op->
        if(op.kind=="stop" && inherited.remove(op.id) && !op.delete)op.copy(set=pin+op.set) else op
    }+inherited.map{Op("stop",it,pin)}
}

internal fun Delta.movesToPool()=kind=="stop" && before?.str("dayId")!=null &&
    after?.str("poolState")=="TRIP_POOL" && after.str("dayId")==null

fun Book.propose(ops: List<Op>, assistant: Boolean, words: String = "", scope: Set<String>? = null,
                 explicitPoolMoves:Set<String> = emptySet()): List<Delta> {
    require(ops.isNotEmpty()) { "没有有效修改" }
    val now = Instant.now().toString()
    val existing = ops.map { it.kind }.distinct().associateWith { rows(it).associateBy { r -> r.str("id") } }
    val seen = mutableSetOf<String>()
    var newDays = days.maxOfOrNull { it.dayIndex } ?: 0
    val pending=linkedSetOf<String>()
    val explicitRank=mutableSetOf<String>()
    val originals=mutableListOf<Delta>()
    val requested = ops.mapIndexedNotNull { index, op ->
        val id = op.id.ifBlank { UUID.randomUUID().toString() }
        require(seen.add(id)) { "同一对象只能提交一次，请合并改动" }
        val old = existing.getValue(op.kind)[id]
        require(op.id.isBlank() || old != null) { "对象已变化，重新选择" }
        require(scope == null || id in scope || (op.id.isBlank() && op.kind=="stop" && op.set["dayId"] in scope)) { "超出你选的范围" }
        val item = stop(id)
        if (assistant) {
            require(!op.delete) { "删除请在行程里亲自操作" }
            require(op.set.values.all(::safeText)) { "包含不安全文本" }
            if(op.kind=="stop" && (op.set.keys.any { it !in setOf("notes","reminderMinutesBefore","actualCostMinor","payer","purchased","status") } || op.delete) && (item?.type==ItemType.HOTEL && "保留酒店" in words || item?.type==ItemType.TRANSIT && ("保留" in words || Regex("(动|火|列|高铁|车次|票|车票)车?.{0,4}(别动|不动|不改|别改)").containsMatchIn(words)))) error("与保留住宿或车次的要求冲突")
            if(item?.actualCostMinor!=null)require(!op.delete && op.set.keys.none{it in setOf("title","type","dayId","city","purchased")}){"已付项目需要手动确认"}
            if(item?.protected()==true) require(!op.delete && op.set.keys.all { it in setOf("notes","reminderMinutesBefore") }) { "${item.title} 受保护，请先手动调整约束" }
            if ("purchased" in op.set) require((if(op.set["purchased"]=="true") Regex("已购|已买|买了|买好|已出票") else Regex("未买|没买|退票")).containsMatchIn(words) && !Regex("建议|打算|如果|假设|准备|计划买").containsMatchIn(words)) { "请明确说明购票状态" }
            if ("actualCostMinor" in op.set) require(Regex("实付|付了|花了").containsMatchIn(words)) { "请确认实付" }
            if(op.set.keys.any { it in listOf("purchased","actualCostMinor","status") }) {
                require(!Regex("如果|假如|假设|建议|计划|预计|打算|不要|还没|并未|别打卡|没到|没有买|还未|没完成|没付|是否|了吗").containsMatchIn(words)) { "请单独确认实际状态" }
            }
            op.set["status"]?.let { status ->
                val explicit=when(status) {
                    "ACTIVE" -> Regex("到了|到达了|已到达")
                    "COMPLETED" -> Regex("完成了|已完成|打卡")
                    "SKIPPED" -> Regex("跳过|不去了")
                    else -> error("请手动更正历史进度")
                }
                require(explicit.containsMatchIn(words)) { "请明确说明实际进度" }
                require(item==null || item.status in listOf(ItemStatus.PLANNED,ItemStatus.ACTIVE)) { "已经确认过进度，请手动更正" }
            }
            if (op.kind=="day" && items.any { it.dayId==id && (it.protected() || it.actualCostMinor!=null) }) require(!op.delete && "date" !in op.set && "timezoneId" !in op.set) { "当天有保护项" }
            if (op.kind=="trip" && items.any { it.protected() || it.actualCostMinor!=null }) require(op.set.keys.none { it in listOf("startDate","endDate","defaultTimezoneId") }) { "先核对已锁定的日期与时区" }
        }
        if (op.delete) {
            require(old!=null && op.kind!="trip" && op.set.isEmpty())
            require(items.none { it.dayId==id } && checks.none { it.itemId==id }) { "请先移出关联项目" }
            return@mapIndexedNotNull Delta(op.kind,id,old,null)
        }
        // Replaying a check-in must not replace the original observation or
        // add an empty undo step. Keep any other edits made at the same time.
        val sameStatus=op.kind=="stop" && item!=null && item.status.name==op.set["status"]
        if(sameStatus && op.set.size==1)return@mapIndexedNotNull null
        val base = old ?: when(op.kind) {
            "stop" -> ItemEntity(id,trip.id,poolState=PoolState.TRIP_POOL,type=ItemType.SIGHTSEEING,title="",sortOrder=0,createdAt=now,updatedAt=now).row()
            "day" -> DayEntity(id,trip.id,++newDays,sortOrder=newDays*1000).row()
            "place" -> PlaceEntity(id,"",createdAt=now,updatedAt=now).row()
            "check" -> ChecklistEntity(id,trip.id,text="",checked=false,sortOrder=(checks.maxOfOrNull { it.sortOrder } ?: 0)+1000+index).row()
            else -> error("先创建旅行")
        }
        val m=base.toMutableMap()
        for ((k,v) in op.set) {
            require(k in allowed.getValue(op.kind) || (!assistant && op.kind=="stop" && (k in setOf("timezoneId","arrivalTimezoneId","entranceNote","bookingNote"))) || (!assistant && k in listOf("editedSteps","photoUri","notePhotos","latitude","longitude","datum","sourceText","sourceType","coverValue","coverType","dayIndex","sortOrder"))) { "不能修改 $k" }
            m[k]=when {
                v.isBlank() && k in listOf("tags","countries","cities") -> JsonPrimitive("")
                v.isBlank() -> JsonNull
                k=="notePhotos" -> JsonPrimitive(decodePhotos(v).asPhotos())
                k.endsWith("Minor") -> JsonPrimitive(v.toLong().also { require(it in 0..1000000000000L) })
                k in listOf("purchased","checked","archived") -> JsonPrimitive(v.toBooleanStrict())
                k in listOf("latitude","longitude") -> JsonPrimitive(v.toDouble().also { require(it.isFinite() && kotlin.math.abs(it) <= (if(k=="latitude")90 else 180)) })
                k in listOf("sortOrder","dayIndex") -> JsonPrimitive(v.toInt())
                k=="people" || k=="nights" -> JsonPrimitive(v.toInt().also { require(it in 1..999) })
                k.endsWith("Minutes") || k in listOf("approach","gate","reminderMinutesBefore") -> JsonPrimitive(v.toInt().also { require(it in 0..10080) })
                k=="lastEntry" || k=="closingTime" -> JsonPrimitive(LocalTime.parse(v).toString())
                k.endsWith("Date") || k=="date" -> JsonPrimitive(LocalDate.parse(v).toString())
                k.endsWith("TimezoneId") || k=="timezoneId" -> JsonPrimitive(ZoneId.of(v).id)
                k=="startLocalTime" -> JsonPrimitive(LocalTime.parse(v).withSecond(0).withNano(0).toString())
                k=="currency" || k=="baseCurrency" -> JsonPrimitive(Currency.getInstance(v.uppercase()).currencyCode)
                else -> JsonPrimitive(v.trim().also { require(it.length<=12000) })
            }
        }
        if("updatedAt" in m) m["updatedAt"]=JsonPrimitive(now)
        if("archived" in op.set) m["status"]=JsonPrimitive(if(op.set["archived"]=="true") "ARCHIVED" else "DRAFT")
        if(op.kind=="stop") {
            val d=JsonObject(m).str("dayId")
            require(d==null || day(d)!=null) { "请选择有效日期" }
            if(assistant && scope!=null && "dayId" in op.set) {
                val poolMove=d==null && id in explicitPoolMoves && id in scope && item?.dayId in scope &&
                    op.set==mapOf("dayId" to "","startLocalTime" to "")
                require(d in scope || poolMove) { "移出当前范围需要切换到全程" }
            }
            if("dayId" in op.set && d!=item?.dayId)m["dateShift"]=JsonNull
            if("dayId" in op.set && d==null) m["startLocalTime"]=JsonNull
            if(listOf("startLocalTime","durationMinutes").any { it in op.set && old?.str(it).orEmpty()!=JsonObject(m).str(it).orEmpty() }) m["endLocalTime"]=JsonNull
            m["poolState"]=JsonPrimitive(when { d==null -> "TRIP_POOL"; m["startLocalTime"]==JsonNull -> "UNSCHEDULED_DAY"; else -> "SCHEDULED" })
            val transit=m["type"]?.jsonPrimitive?.content in setOf("TRANSIT","TRANSPORT")
            // Only an explicit change of the label of a single stop keeps its
            // map identity. A different destination must lose the old pin,
            // route and imagery even if its display name sounds similar.
            val title=JsonObject(m).str("title")
            val rename=item!=null && ops.size==1 && op.set.keys==setOf("title") &&
                title!=null && title!=item.title &&
                (words.requestedLabel()==title || Regex("改名|更名|名字改|名称改|修改标题|标题改").containsMatchIn(words) &&
                    title in words && !Regex("换成|替换|换个|改去|不要改名|不改名|别改名|别更名").containsMatchIn(words)) &&
                listOf(title,item.title).all{it.length<=240 && safeText(it)}
            val newDestination=op.set.keys.any { it in setOf("dropoff","city","type") && old?.str(it).orEmpty()!=op.set[it].orEmpty() } ||
                (!rename && op.set["title"]?.let { it!=item?.title }==true && (item?.dropoff==null || assistant))
            if(!transit || newDestination && "arrivalTimezoneId" !in op.set)m["arrivalTimezoneId"]=JsonNull
            if("reminderMinutesBefore" in op.set) m["reminderEnabled"]=JsonPrimitive(m["reminderMinutesBefore"]!=JsonNull)
            if(!rename && op.set.keys.any { it in setOf("address","boarding","dropoff","title","city") && old?.str(it).orEmpty()!=op.set[it].orEmpty() } && "latitude" !in op.set) {
                m["latitude"]=JsonNull; m["longitude"]=JsonNull; m["datum"]=JsonNull
            }
            if(!rename && item?.travelWindow!=null && !JsonObject(m).entity<ItemEntity>().matchesBoardingContext(item)){
                m["travelWindow"]=JsonNull
            }
            if(rename && item!=null && title!=null){
                val source=item.stationSources() ?: StationSources(emptyList())
                val original=item.routeTitle()
                val next=source.copy(displayName=if(title==original)null else StationLabel(original,title))
                m["travelEvidence"]=JsonPrimitive(next.stored().takeIf{next!=StationSources(emptyList())})
            }else if(item?.travelEvidence!=null && op.set.keys.any { key->
                key in setOf("title","city","address","boarding","dropoff","type","service","localName",
                    "countryCode","latitude","longitude","timezoneId","arrivalTimezoneId","entranceNote",
                    "bookingNote","openingHoursRaw","lastEntry","closingTime","priceNote") &&
                    old?.str(key).orEmpty()!=JsonObject(m).str(key).orEmpty()
            }){
                val updated=item.stationSources()?.copy(edited=true,displayName=null)
                m["travelEvidence"]=JsonPrimitive(updated?.takeUnless{it==StationSources(emptyList(),edited=true)}?.stored())
            }
            // A replacement must never navigate to the previous place. Keep its private information
            // as labelled history, and let the same revision restore the original links on undo.
            if(assistant && !rename && item!=null && op.set["title"]?.let {it!=item.title}==true) {
                if(item.photoUri!=null || item.notePhotos!=null) {
                    // Keep personal material with the original place. The
                    // replacement and this copy must be accepted together.
                    val keep=item.copy(id=UUID.randomUUID().toString(),dayId=null,poolState=PoolState.TRIP_POOL,
                        startLocalTime=null,endLocalTime=null,dateShift=null,reminderEnabled=false,approach=null,
                        sourceType=item.sourceType?.substringBefore("｜抵达"),travelWindow=null,
                        arrivalHint=null,arrivalContext=null,travelEvidence=item.stationSources()?.withoutLeg(),createdAt=now,updatedAt=now)
                    originals+=Delta("stop",keep.id,null,keep.row())
                }
                val prior=listOfNotNull(item.address,item.boarding,item.dropoff,item.openingHoursRaw,
                    item.entranceNote?.let{"入口 · $it"},item.bookingNote?.let{"预约 · $it"},item.notes).distinct()
                if(prior.isNotEmpty()) {
                    m["notes"]=JsonPrimitive(listOfNotNull(op.set["notes"],"原计划（${item.title}） · "+prior.joinToString("，")).joinToString("\n"))
                }
                for(k in listOf("entranceNote","bookingNote","travelEvidence","arrivalHint","arrivalContext","address","boarding","dropoff","openingHoursRaw","photoUri","notePhotos","subtype","placeHints","localName","lastEntry","closingTime","expectedCostMinor","priceNote")) {
                    if(k !in op.set) m[k]=JsonNull
                }
            }
            // This field is local-only (@Transient). A model response cannot
            // use it to invent a delay or modify a protected stop.
            op.fromDelay?.let{late->
                require(assistant && item!=null && item.status==ItemStatus.PLANNED && !item.protected() &&
                    item.actualCostMinor==null && late in 1..1440 && op.set.keys.all{
                        it in setOf("startLocalTime","durationMinutes","sortOrder")
                    }){"请先核对前站的离开时间"}
                val from=requireNotNull(current?.takeIf{it.status==ItemStatus.ACTIVE && it.dayId==item.dayId})
                require(on(item.dayId).filter{it.status!=ItemStatus.SKIPPED}.dropWhile{it.id!=from.id}.getOrNull(1)?.id==id)
                val source=item.stationSources() ?: StationSources(emptyList())
                val shift=DepartureShift(item.shiftOrigin(from,requireNotNull(day(item.dayId))),late)
                m["travelEvidence"]=JsonPrimitive(source.copy(departureShift=shift).stored().also{StationSources.decode(it)})
            }
            if("status" in op.set && !sameStatus) {
                val status=ItemStatus.valueOf(op.set.getValue("status"))
                m["actualCompletedAt"]=JsonPrimitive(now.takeIf { status==ItemStatus.COMPLETED })
                m["skippedAt"]=JsonPrimitive(now.takeIf { status==ItemStatus.SKIPPED })
                if(status==ItemStatus.ACTIVE) m["arrivedAt"]=JsonPrimitive(now)
                if(status==ItemStatus.PLANNED) m["arrivedAt"]=JsonNull
            }
            val generated=item?.sourceVisit==null && item?.isAiSuggestion()==true && item.editedSteps!=null
            val replaced=generated && !rename && op.set["title"]?.let{it!=item?.title}==true
            if(replaced && "editedSteps" !in op.set)m["editedSteps"]=JsonNull
            if(!replaced && (!assistant || generated) && "editedSteps" !in op.set && item!=null && !item.startLocalTime.isNullOrBlank() && item.durationMinutes!=null && item.durationMinutes>0 && item.beats().isNotEmpty()){
                val changed=JsonObject(m).entity<ItemEntity>()
                if(changed.startLocalTime!=null && changed.durationMinutes!=null && (item.startLocalTime!=changed.startLocalTime || item.durationMinutes!=changed.durationMinutes)){
                    val steps=item.beats().map{step->
                        val offset=elapsedStep(item,step.time)
                        if(offset==null)step else step.copy(time=requireNotNull(stepAt(changed,offset.toLong()*changed.durationMinutes/item.durationMinutes)){"分时步骤跨过时钟调整，请核对日期与时区"},origin="按新时段换算")
                    }
                    m["editedSteps"]=JsonPrimitive(Json.encodeToString(steps))
                }
            }
            val s=JsonObject(m).entity<ItemEntity>()
            if(s.editedSteps!=null || item!=null && item.beats().isNotEmpty() && (s.startLocalTime!=item.startLocalTime || s.durationMinutes!=item.durationMinutes)){
                if(s.startLocalTime!=null && s.durationMinutes!=null && s.beats().isNotEmpty()){
                    val list=s.editedSteps?.let{Json.decodeFromString<List<Beat>>(it)} ?: s.beats()
                    val offsets=list.mapNotNull{elapsedStep(s,it.time)}
                    require(list.all{beat->elapsedStep(s,beat.time)!=null || !assistant && s.visit()?.steps?.any{it.id==beat.id && it.time==beat.time}==true}){"请填写有效的开始时间"}
                    require(list.size in 1..40 && list.all{it.action.isNotBlank() && it.action.length<=360 && safeText(it.action)} && offsets.firstOrNull()==0 && offsets.zipWithNext().all{it.first<it.second} && offsets.last()<s.durationMinutes){"请让步骤从本段起点开始，按时间先后排在本段结束前"}
                }
            }
            if("editedSteps" in op.set)require(s.editedSteps!=null && Json.decodeFromString<List<Beat>>(s.editedSteps).isNotEmpty() && s.startLocalTime!=null && s.durationMinutes!=null){"请先填写开始与停留时间"}
            require(s.title.isNotBlank() && (s.fixedLevel!=FixedLevel.HARD || s.startLocalTime!=null)) { "请输入名称和固定时间" }
            require(s.durationMinutes==null || s.durationMinutes >= (s.minDurationMinutes ?: 0)) { "不能低于最短停留时间" }
            require((s.latitude==null)==(s.longitude==null))
            if("sortOrder" in op.set)explicitRank+=id
            else if(item==null || d!=item.dayId || s.startLocalTime!=item.startLocalTime || s.dateShift!=item.dateShift){
                pending+=id
            }
        }
        Delta(op.kind,id,old,JsonObject(m))
    }
    val changes=completeStationEdits(requested,pending,explicitRank,scope,now)+originals
    val revised=withChanges(changes)
    with(revised) {
        require(trip.name.isNotBlank() && checks.none { it.text.isBlank() } && places.none { it.name.isBlank() })
        require(trip.startDate==null || trip.endDate==null || trip.startDate<=trip.endDate) { "结束日期早于出发日" }
        require(items.count { it.status==ItemStatus.ACTIVE }<=1) { "请先结束正在进行的项目" }
        require(days.map { it.dayIndex }.distinct().size==days.size)
    }
    return refreshConnections(changes, ops.filter { "approach" in it.set && (!assistant || it.set["approach"]!=stop(it.id)?.approach?.toString()) }.mapTo(mutableSetOf()) { it.id }, assistant)
}
