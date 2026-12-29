package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Editorial itineraries for the two examples in the offline atlas. No
 * opening hours, entrance coordinates or booking claims are inferred here. */
internal fun Spot.walkSuggestion(): VisitSource? = when (city to name) {
    "南京" to "南京博物院" -> VisitSource(
        "看展建议", "", why,
        "按预约时段入馆，先在导览图上找历史馆，确认开放范围与出口。",
        "选一个感兴趣的时期，沿展线看几件与日常生活有关的器物。",
        "找另一时期用途相近的器物，对照材料和造型。还有时间再去看临展。",
        "按现场标识返回出口，取回寄存物品，留意去车站的时间。"
    )
    "青岛" to "青岛邮电博物馆" -> VisitSource(
        "建筑散步建议", "", why,
        "在不挡路的位置看入口、转角和屋顶，找一处邮政标记。",
        "开放时选一组通信器物细看。未开放就留在街边看立面。",
        "换个角度观察转角和窗框，避开车行道，雨天略过室外拍摄。",
        "确认下一站方向，顺着人行道离开。"
    )
    else -> null
}

/** Exact-city fallbacks for the old-city axis. The public links describe
 * the sites, never turn an estimate into a verified route or a reservation. */
private val palace = VisitSource(
    "故宫博物院导览", "https://www.dpm.org.cn/Visit.html",
    "沿中轴从朝会的大殿走进起居的院落，留意门越走越近，庭院越走越小。",
    "从南侧午门检票，向北单向参观。先看现场公告，确认当天开放的院落。",
    "沿中轴到太和殿前，看台阶和屋脊的层次。人多时可从广场侧边看全貌。",
    "顺路看后三宫与御花园。时间吃紧就跳过侧线，不安排额外展馆。",
    "下一站去景山可从北侧神武门出院，往东可选东华门。遵循当天出口指引。"
)
private val jingshan = VisitSource(
    "北京市公园管理中心", "https://gygl.beijing.gov.cn/whgy/whgy_wsgc/201912/t20191206_885562.html",
    "在万春亭朝南看，故宫的殿宇沿中轴排开，适合用全景收进画面。",
    "从故宫方向来，可在景山南门核对入园和登山指引。",
    "沿开放步道上万春亭。台阶湿滑或体力有限，就留在山下看园景。",
    "若视野清晰，再转向北看中轴线。拍照时给台阶和通道留出位置。",
    "预留缓慢下山的时间，按路牌选靠近下一站的出口。"
)
private val tiantan = VisitSource(
    "北京市园林绿化局", "https://yllhj.beijing.gov.cn/ggfw/bjsggml/lsmy/lsmy2/202206/t20220620_2746558.shtml",
    "丹陛桥串起北面的祈年殿和南面的圜丘。从蓝瓦到石坛，祭天建筑的轮廓一路变化。",
    "在入口确认票种覆盖的景点和当日开放范围，先找祈年殿。",
    "开放时，看看祈年殿屋顶与石台。想少走路就只留这一处。",
    "有余力再沿丹陛桥向南去圜丘，途经古柏林可歇脚。",
    "按现场标识去出口。备好返程路线，别把园内步行算成去下一站的路程。"
)
private val shichahai = VisitSource(
    "北京市西城区政府", "https://www.bjxch.gov.cn/zt/schjmp/xxxq/pnidpv932671.html",
    "前海和后海在银锭桥相接。想拍水面和桥影，在岸边稍退几步，留一点前景给游船。",
    "先到前海一侧的岸边，看现场导览，选一小段开放步道。",
    "沿湖走到银锭桥附近，从桥侧看单孔拱形和水里的倒影。人多时避开桥面。",
    "还有时间就沿后海岸边再走一段，想休息可就近折返。",
    "过桥前再确认下一站在湖的哪一侧，避免多绕一圈。"
)

internal fun ItemEntity.readingSource(hint: String?): VisitSource? {
    if (unconfirmedCloudPlace() || type != ItemType.SIGHTSEEING && type != ItemType.ACTIVITY) return null
    visitSource(hint)?.let { return it }
    return when (handbookSite(hint)) {
        "故宫", "故宫博物院" -> palace
        "景山公园" -> jingshan
        "天坛", "天坛公园" -> tiantan
        "什刹海" -> shichahai
        else -> null
    }
}

/** A short, concrete anchor is enough on the day list. Longer descriptions
 * stay in the guide. Never override a personal note or a recorded route. */
internal fun VisitSource.dayHighlight(minutes: Int?): String = when (this) {
    palace -> if (minutes != null && minutes < 120) "官网短线约 2 小时，停留偏紧" else "午门 → 太和殿 → 神武门"
    jingshan -> "登万春亭，向南看故宫中轴"
    tiantan -> if (minutes != null && minutes < 55) "短线先看祈年殿" else "祈年殿 → 丹陛桥 → 圜丘"
    shichahai -> if (minutes != null && minutes < 55) "前海 → 银锭桥" else "前海 → 银锭桥 → 后海"
    else -> why
}

internal fun VisitSource.landmarkFor(action: String): String? {
    val position = when (action) {
        first -> 0
        main -> 1
        extra -> 2
        leave -> 3
        else -> return null
    }
    val labels = when (this) {
        palace -> listOf("午门入院", "太和殿", "后三宫与御花园", "神武门或东华门")
        jingshan -> listOf("景山南门", "万春亭", "向北眺望", "下山")
        tiantan -> listOf("先看票种", "祈年殿", "丹陛桥到圜丘", "留好出园时间")
        shichahai -> listOf("前海", "银锭桥", "后海", "看清返程方向")
        else -> when (name) {
            "看展建议" -> listOf("找历史馆", "看一组器物", "跨时期比较", "取物离馆")
            "建筑散步建议" -> listOf("街角看立面", "看通信器物", "找一个新角度", "沿人行道离开")
            else -> return null
        }
    }
    return labels[position]
}

internal fun VisitSource.entranceByName(): String? = when (this) {
    palace -> "北京故宫博物院午门"
    else -> null
}

internal data class BookingWindow(
    val release: String, val notice: String?, val price: String?, val monday: Boolean,
)

/** Calendar-derived reminders, never an assertion of actual availability. */
internal fun VisitSource.bookingWindow(s: ItemEntity, day: DayEntity?): BookingWindow? {
    if (this != palace) return null
    val date = day?.date?.let {
        runCatching { LocalDate.parse(it).plusDays(s.dateShift?.toLong() ?: 0L) }.getOrNull()
    }
    val monday = date?.dayOfWeek == DayOfWeek.MONDAY
    val release = date?.minusDays(7)?.let { "按常规推算，" + it.monthValue + " 月 " + it.dayOfMonth + " 日 20:00 开约" }
        ?: "通常提前 7 天，20:00 开约"
    val price = when {
        !s.priceNote.isNullOrBlank() -> null
        date == null -> "成人门票通常 40 或 60 元，视季节而定"
        date.monthValue in 4..10 -> "旺季成人门票通常 60 元"
        else -> "淡季成人门票通常 40 元"
    }
    val notice = when {
        !s.openingHoursRaw.isNullOrBlank() -> null
        monday -> "这天是周一，通常闭馆。请核对节假日和临时公告。"
        date == null -> "周一通常闭馆，法定节假日另查。"
        else -> null
    }
    return BookingWindow(release, notice, price, monday)
}

internal const val palaceTickets = "https://ticket.dpm.org.cn/"

@Composable internal fun PalaceBooking(vm: MainViewModel, guide: VisitSource?, s: ItemEntity, day: DayEntity?) {
    if (!s.bookingNote.isNullOrBlank()) return
    val window = guide?.bookingWindow(s, day) ?: return
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "查看故宫预约官网") {
        vm.context.openSource(palaceTickets)
    }.heightIn(min = 48.dp).padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("故宫博物院小程序预约 · 不售当日票", color = journeyBlue, fontSize = 14.sp, lineHeight = 21.sp)
            val warning = window.notice?.takeIf { window.monday }
            Text(warning ?: window.release, color = if (warning == null) muted else C.error,
                fontSize = 13.sp, lineHeight = 20.sp)
        }
        Icon(Icons.Outlined.OpenInNew, null, Modifier.size(17.dp), tint = journeyBlue)
    }
}

@Composable internal fun BookingDetails(vm: MainViewModel, window: BookingWindow, s: ItemEntity) {
    val times = if (s.bookingNote.isNullOrBlank()) "上午票最迟 12:00 检票，下午票 11:00 起可进。请带预约所用证件原件。" else null
    val notes = listOfNotNull(window.notice, times).joinToString("")
    if (notes.isBlank() && window.price == null) return
    Gap(10)
    window.price?.let {
        Text(it, fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = coal)
        Gap(6)
    }
    if (notes.isNotBlank()) Text(notes, color = Ink, fontSize = 14.sp, lineHeight = 23.sp)
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "核对故宫常规票务政策") {
        vm.context.openSource(palaceTickets)
    }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("故宫票务须知 · 2026.12.27 核对，出发前复查", Modifier.weight(1f, fill = false),
            color = journeyBlue, fontSize = 13.sp, lineHeight = 20.sp)
        Space(5)
        Icon(Icons.Outlined.OpenInNew, null, Modifier.size(15.dp), tint = journeyBlue)
    }
}

internal fun VisitSource.minimumVisitMinutes():Int?=if(this==palace)120 else null

internal fun VisitSource.suggestedMinutes(): Int = when (this) {
    palace -> 120
    tiantan -> 90
    else -> 45
}

internal data class ReadingPlan(val rows: List<Beat>, val relative: Boolean, val warning: String? = null)

/** Do not pretend an undated, missing or invalid local clock was midnight.
 * Relative versions are read-only and cannot overwrite the saved schedule. */
internal fun Book.readingPlan(s: ItemEntity, guide: VisitSource, minutes: Int): ReadingPlan {
    // Do not squeeze an entire palace visit into a few minutes or save
    // arbitrary times into a visit with no meaningful time budget.
    if (guide == palace && minutes < 120) return ReadingPlan(emptyList(), true,
        "官网短线按两小时安排。只剩 $minutes 分钟时，未入院建议改期。已入院就略过支线，沿指引去神武门或东华门。")
    if (minutes !in 12..240) return ReadingPlan(emptyList(), true,
        "当前停留时间不适合分时安排，可切换其他时长查看建议。")
    val start = s.clockStart(day(s.dayId), trip.defaultTimezoneId)
    val rows = guide.steps("00:00", minutes)
    val dated = rows.mapNotNull { step ->
        val offset = LocalTime.parse(step.time).toSecondOfDay() / 60
        val clock = start?.clockAfter(offset.toLong()) ?: return@mapNotNull null
        step.copy(time = clock.toString())
    }
    return if (dated.size != rows.size) ReadingPlan(rows, true) else ReadingPlan(dated, false)
}

internal fun VisitSource.variants(editorial: Boolean, scheduled: Int?): List<Int> {
    val recorded = if (editorial) scheduled ?: suggestedMinutes() else null
    return listOf(0, 45, 90, 120).filterNot { it > 0 && it == recorded }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun GuideRoute(
    vm: MainViewModel, b: Book, s: ItemEntity, guide: VisitSource?, beats: List<Beat>,
    editorial: Boolean, preview: Int, onPreview: (Int) -> Unit, edit: (Beat) -> Unit,
) {
    if (beats.isEmpty() && guide == null) return
    var stepAt by rememberSaveable(s.id, preview) { mutableIntStateOf(-1) }
    var editing by rememberSaveable(s.id) { mutableStateOf(false) }
    val chosen = when {
        guide == null -> null
        preview > 0 -> preview
        editorial -> s.durationMinutes ?: guide.suggestedMinutes()
        else -> null
    }
    val plan = remember(s, guide, chosen, beats, b.trip.defaultTimezoneId, b.day(s.dayId)) {
        if (guide == null || chosen == null) ReadingPlan(beats, false)
        else b.readingPlan(s, guide, chosen)
    }
    val heading = when (s.pattern()) {
        StopPattern.GALLERY -> "参观路线"
        StopPattern.MARKET, StopPattern.TABLE, StopPattern.BITE -> "按这个顺序吃"
        StopPattern.CAMERA -> "机位与拍摄顺序"
        StopPattern.LOCAL_RIDE, StopPattern.TICKET -> "乘车安排"
        else -> "建议走法"
    }
    GuideSubhead(heading, chosen?.let {
        when {
            preview != 0 -> "试走 $it 分钟"
            s.durationMinutes != null -> "计划停留 " + shortMinutes(it.toLong())
            else -> "建议 " + shortMinutes(it.toLong())
        }
    })
    if (guide != null) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            val variants = guide.variants(editorial, s.durationMinutes)
            for (minutes in variants) {
                val on = preview == minutes
                val title = if (minutes == 0) {
                    if (s.durationMinutes != null || !editorial) "原计划" else "建议路线"
                } else "$minutes 分钟"
                Column(Modifier.selectable(selected = on, role = Role.Tab) {
                    onPreview(minutes)
                    editing = false
                }.heightIn(min = 48.dp).testTag("visit-length-$minutes"),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(title, color = if (on) journeyBlue else muted,
                        fontSize = 14.sp, lineHeight = 22.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                    Gap(5)
                    Box(Modifier.size(20.dp, 2.dp).background(if (on) journeyBlue else Color.Transparent, CircleShape))
                }
            }
        }
    }
    plan.warning?.let {
        Text(it, color = muted, fontSize = 14.sp, lineHeight = 22.sp)
        Gap(7)
    }
    val tight = chosen != null && chosen < 55 && guide != null && plan.warning == null
    if (tight) {
        val extra = guide!!.landmarkFor(guide.extra) ?: guide.extra.substringBefore("。")
        Text("短线略过「" + extra + "」", color = muted, fontSize = 13.sp, lineHeight = 20.sp)
        Gap(8)
    }
    val rule = hairline
    val rows = plan.rows
    if (s.editedSteps != null && s.isAiSuggestion() && preview == 0)
        Caption("分时步骤为 AI 建议", journeyBlue)
    rows.forEachIndexed { index, beat ->
        val on = index == stepAt
        val landmark = if (editorial || preview > 0) guide?.landmarkFor(beat.action) else null
        val time = if (plan.relative) {
            val minute = LocalTime.parse(beat.time).toSecondOfDay() / 60
            if (minute == 0) "起步" else "+$minute 分"
        } else beat.time
        val begin = if (plan.relative) null else b.elapsedStep(s, beat.time)
        val end = if (index == rows.lastIndex) chosen ?: s.durationMinutes
            else if (plan.relative) null else b.elapsedStep(s, rows[index + 1].time)
        val length = if (begin != null && end != null && end > begin) " · " + shortMinutes((end - begin).toLong()) else ""
        val line = Modifier.drawBehind {
            val x = 6.dp.toPx()
            val dot = 19.dp.toPx()
            if (index != 0) drawLine(rule, Offset(x, 0f), Offset(x, dot), 1.35.dp.toPx())
            if (index != rows.lastIndex) drawLine(rule, Offset(x, dot), Offset(x, size.height), 1.35.dp.toPx())
        }
        // A partially scrolled row can remain actionable after its child
        // text is clipped. Give the complete step to the parent as well.
        val spoken = listOfNotNull(time, landmark, beat.action,
            if (on && !editing) beat.origin + length else null).joinToString("，")
        Row(Modifier.fillMaxWidth().then(line).semantics {
            contentDescription = spoken
        }.clickable(role = Role.Button,
            onClickLabel = if (editing) "编辑步骤" else if (on) "收起步骤来源" else "查看步骤来源与用时") {
            if (editing) edit(beat) else stepAt = if (on) -1 else index
        }.heightIn(min = 48.dp).padding(top = 7.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 8.dp, start = 2.dp).size(8.dp)
                .background(if (index == 0 || on) journeyBlue else paper, CircleShape)
                .border(1.5.dp, journeyBlue, CircleShape))
            Space(13)
            val stacked = LocalDensity.current.fontScale > 1.4f || journeyWidth() < 330.dp
            if (!stacked) {
                Text(time, Modifier.widthIn(min = 58.dp, max = 90.dp), style = numberStyle,
                    fontWeight = FontWeight.Bold, color = journeyBlue, fontSize = 15.sp, lineHeight = 24.sp)
                Space(8)
            }
            Column(Modifier.weight(1f)) {
                if (stacked) Text(time, style = numberStyle, fontWeight = FontWeight.Bold,
                    color = journeyBlue, fontSize = 16.sp, lineHeight = 25.sp)
                if (landmark != null) {
                    Text(landmark, color = coal, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 24.sp)
                    Gap(2)
                }
                Text(beat.action, fontSize = 15.sp, lineHeight = 24.sp, color = if (landmark == null) coal else Ink)
                if (on && !editing) {
                    Gap(3)
                    Text(beat.origin + length, color = muted, fontSize = 13.sp, lineHeight = 20.sp)
                }
            }
            if (editing) Icon(Icons.Outlined.Edit, "编辑此步骤", Modifier.size(18.dp), tint = journeyBlue)
        }
    }
    val canEdit = preview == 0 && !plan.relative && beats.isNotEmpty()
    val published = guide != null && guide.link.isNotBlank() && (editorial || preview > 0)
    if (published || canEdit) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            if (published && guide != null) {
                TextButton({ vm.context.openSource(guide.link) }, contentPadding = PaddingValues(0.dp)) {
                    Text(guide.name.substringBefore(" · ") + " · 原文", Modifier.weight(1f, fill = false),
                        color = journeyBlue, fontSize = 13.sp, lineHeight = 19.sp)
                    Space(5)
                    Icon(Icons.Outlined.OpenInNew, null, Modifier.size(14.dp), tint = journeyBlue)
                }
            }
            if (canEdit) {
                TextButton({ editing = !editing }, contentPadding = PaddingValues(0.dp)) {
                    Text(if (editing) "完成" else "编辑步骤", color = if (editing) journeyBlue else muted,
                        fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
        }
    }
    if (preview != 0 && guide != null && plan.warning == null) {
        val next = remember(b, s) { b.nextVisit(s) }
        if (next != null && s.startLocalTime != null) {
            val route = if (b.skippedOrigin(next)) null else rememberLeg(vm, s, next, s.city ?: b.day(s.dayId)?.primaryCity,
                next.city ?: b.day(next.dayId)?.primaryCity, b)?.takeIf { it.isNetworkRoute }
            val walk = if(b.skippedOrigin(next))null else rememberMeasured(vm,s,next,b)
            val expires = walk?.proof?.validUntil ?: b.clockFor(next)?.validUntil
            val stale = expires?.let{rememberReceiptExpired(it)}==true
            val trial=s.copy(durationMinutes=preview)
            val changedWindow=preview!=s.durationMinutes &&
                (next.timeSensitiveLeg() || route?.mode in setOf("公交","驾车","打车"))
            val timing = b.legTiming(trial, next,
                if(stale || changedWindow)null else route?.durationMinutes ?: b.approachEvidence(trial,next)?.minutes,
                streetOnly=walk?.frontage?.isNotEmpty())
            val target = next.boarding ?: next.title
            val spare = when {
                stale -> "去「$target」的路线已过期，请重核"
                timing.streetOnly -> listOfNotNull(STREET_ONLY_NOTICE,timing.margin).joinToString(" · ")
                timing.margin != null -> "去「" + target + "」" + timing.margin
                timing.needsGate -> "去「" + target + "」的" + timing.needsEarlyArrival
                timing.travel == null -> "去「" + target + "」的路程待查"
                else -> "下一站时间待核"
            }
            Caption("按 $preview 分钟试走，" + spare, if (timing.conflict) C.error else muted)
        }
        if (!plan.relative) TextButton(onClick = {
            vm.change(b, listOf(Op("stop", s.id, mapOf("durationMinutes" to preview.toString(),
                "editedSteps" to Json.encodeToString(rows)))), true)
        }, contentPadding = PaddingValues(0.dp)) { Text("预览替换本站步骤", color = journeyBlue) }
    } else if (canEdit && editing) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { vm.studio.open(b.trip.id, s.id, "这站少留 15 分钟，保留必要看点和离开时间，先给我预览。") }) { Text("缩短") }
            TextButton(onClick = { vm.studio.open(b.trip.id, s.id, "延长 15 分钟，先检查对下一站的影响，给我预览。") }) { Text("延长") }
            TextButton(onClick = { vm.edit("stop", s.id) }) { Text("设提醒") }
        }
    }
}

@Composable internal fun GuideNext(
    vm: MainViewModel, b: Book, s: ItemEntity, next: ItemEntity, show: (ItemEntity) -> Unit, previewing: Boolean,
) {
    val day = b.day(next.dayId) ?: return
    val recheck = b.skippedOrigin(next)
    val route = if (recheck) null else rememberLeg(vm, s, next, s.city ?: day.primaryCity,
        next.city ?: day.primaryCity, b)?.takeIf { it.isNetworkRoute }
    val measured = if(recheck)null else rememberMeasured(vm,s,next,b)
    val proof = measured?.proof
    val expires = proof?.validUntil ?: b.clockFor(next)?.validUntil
    val expired = expires?.let { rememberReceiptExpired(it) } == true
    val timing = remember(b, s, next, route, measured, expired) {
        b.legTiming(s,next,route?.durationMinutes ?: b.approachEvidence(s,next)?.minutes,
            streetOnly=measured?.frontage?.isNotEmpty()).let{
            if(expired)it.copy(spare=null,arrival=null,latestStart=null) else it
        }
    }
    val mode=route?.mode ?: if(recheck)null else rememberReceiptMode(vm,b,s,next)
    val view = remember(b, s, next, route,mode) {
        b.connectionView(s, next, mode, route?.distanceMeters, route?.durationMinutes)
    }
    var open by rememberSaveable(s.id, next.id) { mutableStateOf(false) }
    GuideSubhead(if (previewing) "下一站 · 原计划" else "下一站", timing.latestStart?.takeIf { !timing.includesApproach && (timing.boarding || timing.conflict) }?.let { "最迟 $it 动身" })
    Row(Modifier.fillMaxWidth().testTag("guide-next").clickable(role = Role.Button,
        onClickLabel = "查看下一站") { show(next) }.heightIn(min = 55.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val model = remember(next, day) { next.stationView(null, day = day, defaultZoneId = b.trip.defaultTimezoneId) }
        StationPhoto(next, b.trip, next.city ?: day.primaryCity, model, Modifier.size(48.dp), radius = 12, frame = 0.dp)
        Space(12)
        Column(Modifier.weight(1f)) {
            Text(next.title, fontSize = 16.sp, lineHeight = 23.sp, color = coal, fontWeight = FontWeight.SemiBold)
            val summary = listOfNotNull(model.clock, model.status, next.boardingLabel(day)).joinToString(" · ")
            if (summary.isNotEmpty()) Text(summary, color = muted, fontSize = 13.sp, lineHeight = 20.sp)
        }
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(19.dp), tint = muted)
    }
    if (hasLegEntry(vm,b,s,next)) {
        if (!recheck && proof==null) rememberPassage(vm, s, next, day)?.let { PassageNote(vm, it) }
        Row(Modifier.fillMaxWidth().testTag("guide-leg").clickable(role = Role.Button,
            onClickLabel = "查看去下一站的交通信息") { open = true }.heightIn(min = 54.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(legIcon(view.mode.legName(proof,false)), null, Modifier.size(18.dp), tint = muted)
            Space(8)
            Column(Modifier.weight(1f)) {
                val description = listOfNotNull(if (recheck) "重新核对交通" else null,
                    timing.caption(view,route!=null,s,next,proof,route?.checkedAt ?: 0L,expired,
                        loading=!recheck && route==null && vm.cloud.resources.readingRoute(next))).joinToString(" · ")
                Text(description, color = if (timing.conflict) C.error else journeyBlue,
                    fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
                if(proof!=null)Text(proof.short,color=Sub,fontSize=13.sp,lineHeight=19.sp,
                    maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (timing.boarding && timing.arrival != null && timing.target != null)
                    Text("预计 " + timing.arrival + " " + timing.destinationLabel + " · " + timing.targetLabel + " " + timing.target, color = muted,
                        fontSize = 13.sp, lineHeight = 20.sp)
            }
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = journeyBlue)
        }
    }
    if (open) LegPanel(vm, b, s, next) { open = false }
}
