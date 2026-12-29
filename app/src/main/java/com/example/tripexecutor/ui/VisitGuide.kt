package com.example.tripexecutor.ui

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.distanceTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Reviewed stops are keyed by city and a complete local name. A museum
 * branch, a chosen nearby building, a different town or a distant manual
 * pin must not inherit another venue's guide.
 */
@Serializable internal data class VisitorStop(
    val name: String,
    val tip: String,
    val optional: Boolean = false,
    val ref: String? = null,
    val y: Int? = null,
    val x: Int? = null,
    val aliases: List<String> = emptyList(),
    val highlight:Boolean = false,
) {
    val point get() = if (y != null && x != null && y in -85_000_000..85_000_000 &&
        x in -180_000_000..180_000_000 && (x != 0 || y != 0)) GeoPoint(y/1e6,x/1e6) else null
    fun named(text:String)=text==name || text in aliases
}

@Serializable internal data class VisitorGuide(
    val cities: List<String>, val names: List<String>,
    val summary: String, val steps: List<VisitorStop>, val shorter: String,
    val source: String, val url: String,
    val map: String? = null, val mapUrl: String? = null,
    val radius: Int = 800,
) {
    fun matches(row: ItemEntity, city: String?): Boolean {
        if (!row.visitable() || (row.city ?: city)?.trim()?.removeSuffix("市") !in cities ||
            row.routeTitle().trim() !in names) return false
        if (row.latitude == null && row.longitude == null)
            return row.sourceType?.substringBefore("｜")?.trim()!="手动落点"
        if (row.datum != "WGS84") return false
        val pin = GeoPoint(row.latitude ?: return false, row.longitude ?: return false)
        return steps.any { step -> step.point?.let { pin.distanceTo(it) <= radius } == true }
    }
}

internal class VisitorIndex(guides: List<VisitorGuide>) {
    private val byName = guides.flatMap { g -> g.names.map { it to g } }.groupBy({it.first},{it.second})
    fun find(row: ItemEntity, city: String?) =
        byName[row.routeTitle().trim()]?.singleOrNull { it.matches(row,city) }

    /** Old trips can have a separate timed stop for each building. Only use
     * an exact parent + child name and a matching coordinate, never a common
     * word such as "南门" or a nearby restaurant with a similar name. */
    private fun child(row:ItemEntity, city:String?):Pair<VisitorGuide,VisitorStop>? {
        if (!row.visitable() || row.datum!="WGS84") return null
        val pin=GeoPoint(row.latitude ?: return null,row.longitude ?: return null)
        val name=row.routeTitle().trim()
        val answers=mutableListOf<Pair<VisitorGuide,VisitorStop>>()
        for (cut in name.indices) {
            if (name[cut]!=' ' && name[cut]!='·') continue
            val parent=name.take(cut).trim()
            val stop=name.drop(cut+1).trim().removePrefix("·").trim()
            for (guide in byName[parent].orEmpty()) {
                if ((row.city ?: city)?.removeSuffix("市") !in guide.cities) continue
                for (place in guide.steps) {
                    val position=place.point ?: continue
                    if (place.named(stop) && pin.distanceTo(position)<120) answers+=guide to place
                }
            }
        }
        return answers.distinct().singleOrNull()
    }

    fun subTour(row:ItemEntity,city:String?,day:List<ItemEntity>):SiteReading? {
        val (parent,stop)=child(row,city) ?: return null
        val selected=mutableListOf<Pair<ItemEntity,VisitorStop>>()
        for (other in day) {
            if (other.dayId!=row.dayId || other.tripId!=row.tripId) continue
            val hit=child(other,city)
            if (hit?.first===parent && other.editedSteps==null && other.visit()==null &&
                other.operatorGuide()==null && other.visitNotes()?.tips.isNullOrEmpty()) {
                selected+=other to hit.second
            }
        }
        if (selected.none { it.first.id==row.id }) return null
        val separate=selected.size<2 || selected.distinctBy { it.second }.size!=selected.size
        val named=if (separate) listOf(row to stop) else selected
        val order=named.map { (place,step) ->
            val text=place.displayNote()?.removePrefix("规划建议 · ")?.trim()
            VisitRead(step.name,text?.takeIf(String::isNotBlank) ?: step.tip,time=place.startLocalTime)
        }
        return SiteReading(if (separate) null else parent.summary,order,"当天安排",null,null,null,
            parent,null,null,null,parent.reads(),parent.names.first(),
            named.map { it.first.id },named.indexOfFirst { it.first.id==row.id })
    }
}

private object OfflineVisits {
    private val lock = Mutex()
    @Volatile var data: VisitorIndex? = null
    suspend fun open(context: Context): VisitorIndex = lock.withLock {
        data ?: withContext(Dispatchers.IO) {
            val places = try {
                context.assets.open("visits/catalogue.json").bufferedReader().use {
                    Json.decodeFromString<List<VisitorGuide>>(it.readText())
                }
            } catch (_: java.io.IOException) { emptyList() }
            catch (_: IllegalArgumentException) { emptyList() }
            VisitorIndex(places).also { data = it }
        }
    }
}

@Composable internal fun visitorIndex(): VisitorIndex? {
    val context = LocalContext.current.applicationContext
    return produceState(OfflineVisits.data,context) { value = OfflineVisits.open(context) }.value
}

private val serviceStop = Regex("寄存|寄放|取行李|取包|托运|宅配|手荷物|行李柜|退房|取票柜台")
internal fun ItemEntity.visitable(): Boolean {
    if (type != ItemType.SIGHTSEEING && type != ItemType.ACTIVITY ||
        unconfirmedCloudPlace() || cloudApproximateAnchor()) return false
    if (type == ItemType.ACTIVITY && (serviceStop.containsMatchIn(title) ||
            pattern() in setOf(StopPattern.LOCAL_RIDE,StopPattern.TICKET,StopPattern.BAG,StopPattern.PAUSE))) return false
    return true
}

internal data class VisitRead(
    val name: String, val detail: String = "", val optional: Boolean = false, val time: String? = null,
)

internal data class SiteReading(
    val intro: String?,
    val choices: List<VisitRead>,
    val label: String,
    val shorter: String?,
    val doors: String?,
    val notes: String?,
    val reference: VisitorGuide?,
    val guide: SiteGuide?,
    val walk: CloudWalk?,
    val original: VisitSource?,
    val sourceSteps: List<VisitRead> = emptyList(),
    val parentName: String? = null,
    val scheduledIds: List<String> = emptyList(),
    val focus: Int = 0,
    val venue: GuideMarker? = null,
) {
    val headline: String get() {
        val names = choices.map { it.name }.filter { it.isNotBlank() }.distinct()
        return if (names.size <= 4) names.joinToString(" → ")
            else (names.take(2) + "…" + names.last()).joinToString(" → ")
    }
}

private val routeCue = Regex("""(?:依次(?:游览|参观|看|逛|走|欣赏)?|按(?:顺序|(?:现场)?导览(?:图)?)(?:走|看|参观|游览)?|(?:游览)?顺序[为是：:]|路线[为是：:]|优先看)([^。！？；\n，,]{5,160})""")
private val startOfTour=Regex("""^(?:[01]?\d|2[0-3])[:：][0-5]\d\s*(?:起|开始)?\s*(?=按(?:现场)?导览|依次|按顺序)""")
private val noStops = Regex("""(?:不去|不走|不进|放弃|取消|跳过|可选|错过|如果|可能|改去|方案|备用|或是|备选|不含|留意|留出|[0-9]{1,2}[:：]|公交|地铁|打车|乘车|换乘|分钟|元/|步行约)""")
private val ending = Regex("(?:依次游览|向北游览|向南游览|一带|游览|一路游览|参观|走一圈)$")

/** Conservative recovery of an explicit sequence from an older note. No
 * general comma/period splitting, no implicit gates, coordinates or times. */
internal fun savedVisitOrder(text: String?): List<VisitRead> {
    if (text.isNullOrBlank()) return emptyList()
    for (sentence in text.take(3000).split('。','！','？','；','\n')) {
        val line=sentence.trim().replaceFirst(startOfTour,"")
        if (noStops.containsMatchIn(line)) continue
        val explicit = line.trim().removePrefix("游览顺序：").removePrefix("路线：").shortNodes()
        val list = if (explicit.isNotEmpty()) explicit else {
            val body = routeCue.find(line)?.groupValues?.get(1)?.removePrefix("优先看")
                ?.removePrefix("依次参观")?.removePrefix("依次走")?.removePrefix("依次看") ?: continue
            val stops=body.replace(ending,"")
            // A conjunction inside a proper name (e.g. 和平饭店) isn't a separator.
            stops.replace(Regex("(?<=[^、]{2})[和及](?=[^、]{2,12}$)"),"、").split('、').map(String::trim)
        }
        if (list.size in 2..14 && list.all { it.length in 2..18 && it.isVisitText(18) &&
                it.none { ch -> ch in "，,。.；：:?？/|→" } } && list.distinct().size > 1) {
            return list.map { VisitRead(it) }
        }
    }
    return emptyList()
}

private fun VisitSource.reads(): List<VisitRead> =
    listOf(first,main,extra,leave).mapIndexed { i, text ->
        VisitRead(landmarkFor(text) ?: listOf("抵达后","重点看","有余力再去","离开前")[i],text,i==2)
    }

private fun SiteGuide.reads() = steps.map { step ->
    val mode = when (step.mode) {
        "shuttle" -> "景区车"
        "walk" -> "步行换乘"
        else -> null
    }
    VisitRead(step.name,listOfNotNull(mode,step.note.ifBlank { null }).joinToString(" · "),step.mode=="optional")
}

private fun VisitorGuide.reads() = steps.map { VisitRead(it.name,it.tip,it.optional) }

internal fun ItemEntity.siteReading(
    city: String?, index: VisitorIndex?, walk: CloudWalk?,
): SiteReading? {
    if (!visitable()) return null
    val local = index?.find(this,city)
    val source = readingSource(city) ?: atlas.find { it.name == routeTitle() &&
        it.city == (this.city ?: city)?.removeSuffix("市") }?.walkSuggestion()
    val original = visit()
    val recorded = beats(original).map { step ->
        val pair = step.action.split(" · ",limit=2)
        if (pair.size == 2 && pair.first().length <= 24) VisitRead(pair.first(),pair.last(),time=step.time)
        else VisitRead(step.action,"",time=step.time)
    }
    val guide = operatorGuide()
    val ai = visitNotes()
    val note = displayNote()?.removePrefix("规划建议 · ")?.trim()
        ?.substringBefore("原计划（")?.trim()?.takeUnless { it.isBlank() || it == "建议" }
    val extracted = if (recorded.isEmpty() && guide==null && ai?.tips.isNullOrEmpty())
        savedVisitOrder(note) else emptyList()
    val path = walk?.takeIf { it.measured }?.names.orEmpty()
    val (label,steps) = when {
        recorded.isNotEmpty() -> (if (editedSteps != null && !isAiSuggestion()) "我的安排" else "分时安排") to recorded
        guide != null -> "景区导览" to guide.reads()
        !ai?.tips.isNullOrEmpty() -> "AI 游览建议" to ai!!.tips.map { VisitRead(it.name,it.tip) }
        extracted.isNotEmpty() -> "原攻略顺序" to extracted.map { step ->
            // Keep the old name and order, enriching only an unambiguous
            // landmark from this exact site. No minute or route is inferred.
            val known=local?.steps?.singleOrNull { it.named(step.name) }
            if (known==null) step else step.copy(detail=known.tip)
        }
        local != null -> "建议走法" to local.reads()
        source != null -> "建议走法" to source.reads()
        path.isNotEmpty() -> "步道顺序" to path.map { VisitRead(it) }
        else -> "现场玩法" to emptyList()
    }
    val extra = if (local != null && (guide!=null || !ai?.tips.isNullOrEmpty() || recorded.isNotEmpty() || extracted.isNotEmpty())) {
        local.reads().filterIndexed { i,_ ->
            steps.none { step -> local.steps[i].named(step.name) && step.detail==local.steps[i].tip }
        }
    } else emptyList()
    fun String.shortDoor()=removePrefix(routeTitle()+" · ")
    val doors = when {
        ai==null -> null
        ai.enter!=null && ai.enter == ai.leave -> if (ai.enterReference || ai.leaveReference)
            "往返参考点 · "+ai.enter.shortDoor() else ai.enter.shortDoor()+"往返"
        else -> listOfNotNull(ai.enter?.let { (if(ai.enterReference) "抵达参考 · " else "进 · ")+it.shortDoor() },
            ai.leave?.let { (if(ai.leaveReference) "离开参考 · " else "出 · ")+it.shortDoor() })
            .joinToString("    ").ifBlank { null }
    }
    val planned = !ai?.tips.isNullOrEmpty() || recorded.isNotEmpty() || extracted.isNotEmpty() || guide!=null
    val intro = if (planned) original?.intro?.takeIf(String::isNotBlank)
        else local?.summary ?: source?.why ?: original?.intro?.takeIf(String::isNotBlank)
    val details = note ?: original?.detail?.takeIf(String::isNotBlank)
    val venue=if (datum=="WGS84" && latitude!=null && longitude!=null &&
        latitude in -85.0..85.0 && longitude in -180.0..180.0 && (latitude!=0.0 || longitude!=0.0))
        GuideMarker(title,GeoPoint(latitude,longitude),detail=if (cloudAreaMarker())
            "行程中的区域参考点，抵达前请核对入口" else "行程中的位置，出入口请看现场指引") else null
    if (steps.isEmpty() && walk==null && intro==null && details==null && doors==null && venue==null) return null
    return SiteReading(intro,steps,label,local?.shorter?.takeUnless { planned } ?: original?.note?.takeIf(String::isNotBlank),
        doors,details,local,guide,walk,source,extra,venue=venue)
}
