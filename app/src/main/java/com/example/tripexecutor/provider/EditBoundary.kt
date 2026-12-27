package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import kotlinx.serialization.json.*

/** An inspect call may read neighbouring dates. It never enlarges the set
 * of IDs available for a change. Each subsequent date needs a new consent. */
internal data class EditBoundary(
    val label:String, val permitted:String, val options:List<DayOption>, val anchor:String,
    val priorDay:Int?=null
){
    val outside get()=options.joinToString("；"){it.note}
    fun instruction()=buildString {
        append("本轮改动范围仅限$label。$permitted。其他站和日期只读，inspect 也不会扩大权限。")
        if(options.isNotEmpty()){
            append("范围外的安排：$outside。只为允许范围提交完整可预览的 changes，在说明中指出哪一站需另选日期。")
            append("不要为了合并不同日期的要求而挪站。无法单独安排时直接说明可执行的取舍。")
        }
        if(priorDay!=null)append("用户从第 $priorDay 天切到$label，只预览所选日期。原日期的延误或打卡进度不可移到新日期。")
    }
    fun fallback()=buildString{
        append("这次只能调整$label。")
        if(options.isNotEmpty())append("$outside，需另选对应日期。")
        if(anchor.isNotBlank())append("\n$anchor")
        append("\n原行程未改动。")
    }
}
internal data class DayOption(val dayId:String,val number:Int,val note:String)

private val longerName=Regex("^(?:[东西南北新总分本]馆|[东西南北]门|地铁站|公交站|车站|站|分店|校区|家属院|小区)")
private fun ItemEntity.mentionedBy(command:String,town:String?):Boolean{
    val city=(city?.takeIf{it.isNotBlank()} ?: town).orEmpty().trim().removeSuffix("市")
    val exact=title.trim()
    val short=if(city.length>=2 && exact.startsWith(city))exact.removePrefix(city).removePrefix("市").trim() else exact
    fun latin(c:Char?)=c!=null && (c.lowercaseChar() in 'a'..'z' || c.isDigit())
    return setOf(exact,short).any{label->
        if(label==city || !label.placeKey().usablePlace())return@any false
        Regex(Regex.escape(label),RegexOption.IGNORE_CASE).findAll(command).any{match->
            val tail=command.substring(match.range.last+1)
            !longerName.containsMatchIn(tail) &&
                !(latin(label.first()) && latin(command.getOrNull(match.range.first-1))) &&
                !(latin(label.last()) && latin(tail.firstOrNull()))
        }
    }
}
private fun ItemEntity.shortLabel()=listOfNotNull(startLocalTime,title.take(90),
    durationMinutes?.takeIf{it>0}?.let{"停留 $it 分钟"}).joinToString(" ")
private fun ItemEntity.displayable()=title.isNotBlank() && safeText(title) &&
    "@@" !in title && title.none{it=='{' || it=='<' || it.isISOControl()}

internal fun Book.editBoundary(question:String,scope:Set<String>?,focus:String?,dayId:String?,
    outsideIds:Set<String> = emptySet(),fromDay:String?=null):EditBoundary? {
    if(scope==null)return null
    val stop=stop(focus)?.takeIf{it.id in scope}
    val selected=day(stop?.dayId ?: dayId) ?: return null
    val dayLabel="第 ${selected.dayIndex} 天"
    val range=stop?.let{dayLabel+"的"+if(it.displayable())it.title.take(90) else "选中站"} ?: dayLabel
    val allowed=if(stop!=null)"只允许 stop id=${stop.id.take(10)}，不可新增或改动 dayId"
        else "仅 dayId=${selected.id.take(10)} 的站，可用该日 ID 新增，不能移动到其他天"
    val command=question.latestCommand()
    val mentioned=route.asSequence().filter{it.id !in scope && it.displayable() &&
        (it.id in outsideIds || it.mentionedBy(command,day(it.dayId)?.primaryCity))}
        .groupBy{it.dayId}.mapNotNull{(id,rows)->
            val d=day(id) ?: return@mapNotNull null
            val names=rows.map{it.shortLabel()}.distinct().joinToString("、")
            DayOption(d.id,d.dayIndex,"第 ${d.dayIndex} 天 $names")
        }.sortedBy{it.number}
    val options=(mentioned+days.filter{it.id in outsideIds && it.id !in scope}.map{
        DayOption(it.id,it.dayIndex,"第 ${it.dayIndex} 天")
    }).distinctBy{it.dayId}.sortedBy{it.number}
    val progress=journeyEvidence(focus,selected.id)
    val anchor=buildString{
        progress.active?.takeIf{it.displayable()}?.let{append("正在进行的站点是${it.title.take(90)}。")}
        progress.constraint?.takeIf{it.displayable()}?.let{
            val before=on(selected.id).takeWhile{row->row.id!=it.id}
                .takeLastWhile{row->row.status==ItemStatus.PLANNED && row.type in setOf(ItemType.BUFFER,ItemType.TRANSIT)}
                .filter{row->row.startLocalTime!=null && row.displayable()}
            if(before.isNotEmpty())append("按原计划预留"+before.joinToString("、"){row->
                listOfNotNull(row.startLocalTime,row.title.take(70)).joinToString(" ")
            }+"。")
            append("先保留${listOfNotNull(it.startLocalTime,it.title.take(90)).joinToString(" ")}")
            if(it.type==ItemType.TRANSPORT || it.type==ItemType.TRANSIT)append("及进站和接驳时间")
            append("。")
        }
    }
    return EditBoundary(range,allowed,options,anchor,day(fromDay)?.dayIndex)
}

/** Inspect IDs before accepting a patch, even when another invalid field
 * would make the parser fail first. Never interpret a model-supplied label
 * or a guessed ID as a real date. */
internal fun Book.excludedChanges(args:JsonObject,scope:Set<String>?):Set<String>{
    if(scope==null)return emptySet()
    val ids=(items.map{it.id}+days.map{it.id}+trip.id)
    fun resolve(value:JsonElement?)=(value as? JsonPrimitive)?.contentOrNull?.takeIf{it.isNotBlank()}?.let{ref->
        ids.singleOrNull{it==ref || it.take(10)==ref}
    }
    val changes=args["changes"] as? JsonArray ?: return emptySet()
    return buildSet{
        for(item in changes){
            val op=item as? JsonObject ?: continue
            resolve(op["id"])?.takeIf{it !in scope}?.let{add(it)}
            resolve((op["set"] as? JsonObject)?.get("dayId"))?.takeIf{it !in scope}?.let{add(it)}
        }
    }
}
