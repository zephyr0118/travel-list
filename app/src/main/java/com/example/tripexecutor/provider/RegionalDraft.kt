package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.str
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.domain.relativeClockDate
import com.example.tripexecutor.domain.forDate
import com.example.tripexecutor.domain.uniqueTime
import com.example.tripexecutor.domain.uncertainAcross
import java.time.*
import java.util.Currency
import java.util.Locale
import kotlinx.serialization.json.*

internal const val REGIONAL_RULES="""时间按每站所在地。plan.timezone 用出发地 IANA 时区，day.timezoneId、item.timezoneId 按所在城市覆盖，跨时区交通 city、timezoneId 和 startTime 只用出发地，明确下车点所在时区后才给 arrivalTimezoneId，用有依据的实际经过分钟 durationMinutes，不给 endTime。优先归入当地真实日期，只有跨午夜或日期线导致同日程内当地日期不同才写 item.dateShift（本地开始日相对 day.date 的有符号天数）。核对日期线、夏令时变化与当地抵达日期；只知两地钟点不能相减，缺历时保留票面原文待核。plan.currency 是用户预算币种，无指定按旅行主要当地币；item.currency 用报价当地 ISO 4217 代码。budgetAmount、costAmount 只给有依据的同行总额十进制原币字符串，如 1200 日元写 currency=JPY、costAmount="1200"。禁止乘100或用 cost、budgetMinor；人均、区间、未核实和无法折算的只放 priceNote。不同币种分别核算，不猜汇率。"""

internal data class RegionalDraft(val data:JsonObject,val notices:List<String>)
internal data class DestinationRegion(val zone:String,val currency:String?)

/** Country comes from the named destination index, not the user's locale or
 * the device offset. Only a named IANA region may supply the ICU fallback. */
internal fun destinationRegion(name:String?):DestinationRegion?{
    val (zone,sourceCountry)=CityAtlas.temporalRegion(name) ?: return null
    return regionFor(zone,sourceCountry)
}

internal fun regionFor(zone:String,country:String?=null):DestinationRegion{
    ZoneId.of(zone)
    val region=country ?: runCatching{android.icu.util.TimeZone.getRegion(zone)}.getOrNull()
    val currency=region?.takeIf{it.length==2}?.let{
        runCatching{Currency.getInstance(Locale.Builder().setRegion(it).build())?.currencyCode}.getOrNull()
    }
    return DestinationRegion(zone,currency)
}

internal fun String.normalCurrency()=trim().uppercase(Locale.ROOT).also{
    try{minorUnitDigits(it)}catch(_:IllegalArgumentException){
        throw DraftConflict(listOf("币种需使用有效的 ISO 4217 三字母代码，无法核实请保留原报价文字"))
    }
}
private fun JsonObject.rawZone()=str("timezoneId") ?: str("timezone")
private fun String.normalZone()=runCatching{ZoneId.of(trim()).id}.getOrNull()

private const val precisionWarning="超出可记账精度，保留原报价"
private fun String.fitsNumericField():Boolean=length<=32 && matches(Regex("""\d{1,18}(?:\.\d{1,12})?"""))

/** Translate major-unit strings at the AI boundary only. Legacy cost and
 * budgetMinor fields already contain hundredths and must never be rescaled.
 * Generated and restored rows share an exact round-trip representation. */
internal fun JsonObject.regionalDraft(
    imported:Boolean=false,
    resolve:(String?)->DestinationRegion?=::destinationRegion
):RegionalDraft {
    val days=getValue("days").jsonArray.map{it.jsonObject}
    val notices=linkedSetOf<String>()
    val declaredCurrency=str("currency")?.normalCurrency()
    val local=mutableMapOf<String,DestinationRegion?>()
    fun lookup(name:String?):DestinationRegion?{
        if(name.isNullOrBlank())return null
        if(name !in local)local[name]=resolve(name)
        return local[name]
    }
    fun JsonObject.startRegion():DestinationRegion?{
        val primary=lookup(str("city"))
        val first=getValue("items").jsonArray.firstOrNull()?.jsonObject
        return lookup(first?.str("city")) ?: primary
    }
    fun JsonObject.zoneAt(known:DestinationRegion?,label:String):String?{
        val raw=rawZone() ?: return known?.zone
        val declared=raw.normalZone()
        val localZone=known?.zone
        if(declared==null && localZone==null)
            throw DraftConflict(listOf("$label · 时区无法核对，需明确所在城市和 IANA 时区"))
        if(localZone==null || declared==localZone)return declared
        if(imported && declared!=null){
            if(ZoneId.of(declared).rules!=ZoneId.of(localZone).rules)
                notices.add("$label · 原时区 $declared 与目的地 $localZone 不同，已保留原时区，请核对票面")
            return declared
        }
        if(declared==null || ZoneId.of(declared).rules!=ZoneId.of(localZone).rules)
            notices.add("$label · 按所在地 $localZone 解释当地钟点，请核对票面")
        return localZone
    }
    val first=days.firstNotNullOfOrNull{it.startRegion()}
    val known=days.flatMap{d->listOfNotNull(lookup(d.str("city")))+
        d.getValue("items").jsonArray.mapNotNull{lookup(it.jsonObject.str("city"))}}
    val zone=zoneAt(days.firstOrNull()?.startRegion(),"D1 出发地") ?:
        days.firstNotNullOfOrNull{it.rawZone()?.normalZone()} ?: first?.zone
    val currency=declaredCurrency ?: known.mapNotNull{it.currency}.distinct().singleOrNull() ?:
        first?.currency ?: zone?.let{regionFor(it).currency}
    val named=days.any{d->d.str("city")!=null || d.getValue("items").jsonArray.any{it.jsonObject.str("city")!=null}}
    if(named && CityAtlas.indexed.value && zone==null)
        notices.add("D1 出发城市未能唯一辨认，默认时区只供试排，设提醒前请核对当地钟点")
    if(named && CityAtlas.indexed.value && currency==null)
        notices.add("D1 旅行币种未核对，缺少币种的原报价不计入总额")
    val output=toMutableMap()
    if(zone!=null)output["timezone"]=JsonPrimitive(zone)
    if(currency!=null)output["currency"]=JsonPrimitive(currency)
    val budget=output.remove("budgetAmount")?.jsonPrimitive?.contentOrNull
    if(budget!=null){
        if("budgetMinor" in this || !budget.fitsNumericField())
            throw DraftConflict(listOf("总预算请只用 budgetAmount 给出同行原币总额"))
        val minor=currency?.let{moneyMinor(budget,it)}
        if(minor!=null)output["budgetMinor"]=JsonPrimitive(minor)
        else notices.add("D1 预算原文 $budget ${currency ?: "币种不明"}，无法准确记账，暂未纳入总额")
    }
    output["days"]=JsonArray(days.map{d->
        val day=d.toMutableMap()
        val index=d.getValue("dayIndex").jsonPrimitive.int
        val identified=lookup(d.str("city"))
        val zoneDay=d.zoneAt(identified,"D$index 当天") ?: zone
        if(zoneDay!=null && (zoneDay!=zone || d.rawZone()!=null))day["timezoneId"]=JsonPrimitive(zoneDay)
        day["items"]=JsonArray(d.getValue("items").jsonArray.map{row->
            val item=row.jsonObject
            val name=item.str("title").orEmpty().take(64)
            val city=item.str("city")?.trim()?.takeIf{it.isNotEmpty()}
            val station=if(city==null && item.rawZone()?.normalZone()==null)identified else lookup(city)
            val zoneItem=item.zoneAt(station,"D$index $name") ?: zoneDay
            val fields=item.toMutableMap()
            // This lower-level converter also accepts a direct import path.
            // Only EvidenceIndex after parsing can attach locally queried facts.
            fields.keys.removeAll(localResearchKeys)
            if(fields["dateShift"]?.jsonPrimitive?.intOrNull==0)fields.remove("dateShift")
            val destination=if(item.str("type") in setOf("TRANSIT","TRANSPORT"))
                lookup(item.str("dropoff")) else null
            if(destination!=null && zoneItem!=null && item.str("arrivalTimezoneId")==null &&
                ZoneId.of(destination.zone).rules!=ZoneId.of(zoneItem).rules){
                // A precisely named destination is independent evidence.
                // An unrelated stop on the following day is not.
                if(item.str("endTime")!=null)
                    throw DraftConflict(listOf("D$index $name · 抵达城市与出发地时区不同，请用实际经过分钟，不能由两个钟点反推"))
                val minutes=(item["durationMinutes"] as? JsonPrimitive)?.intOrNull
                val window=(item["travelWindow"] as? JsonObject)?.let{
                    runCatching{Json.decodeFromJsonElement(TravelWindow.serializer(),it)}.getOrNull()
                }
                val tentative=item.str("startTime")==null && window?.forTransport(
                    ItemType.valueOf(requireNotNull(item.str("type"))),item.str("subtype"),
                    item.str("locked")=="true",item.str("service"))==true
                if(item.str("startTime")!=null && minutes!=null && minutes>0 || tentative)
                    fields["arrivalTimezoneId"]=JsonPrimitive(destination.zone)
                else notices.add("D$index $name · 抵达地时区 ${destination.zone}，实际历时请按票面复核")
            }
            item.str("arrivalTimezoneId")?.let{hint->
                val arrival=hint.normalZone()
                if(arrival==null || '/' !in arrival || arrival.startsWith("Etc/GMT"))
                    throw DraftConflict(listOf("D$index $name · 仅在下车点明确时填写抵达地 IANA 时区，不能使用缩写或固定时差"))
                val departure=item.rawZone()?.normalZone() ?: zoneItem
                if(departure==null && station==null)
                    throw DraftConflict(listOf("D$index $name · 跨区交通请注明出发地时区"))
                if(!imported && departure!=null && departure!=zoneItem && arrival==zoneItem)
                    throw DraftConflict(listOf("D$index $name · 交通段 city 与出发地时区不符，抵达城市请保留在 dropoff"))
                if(destination!=null && ZoneId.of(destination.zone).rules!=ZoneId.of(arrival).rules)
                    throw DraftConflict(listOf("D$index $name · 下车城市的时区与抵达时区不符，请核对票面"))
                fields["arrivalTimezoneId"]=JsonPrimitive(arrival)
            }
            if(zoneItem!=null && (zoneItem!=zoneDay || item.rawZone()!=null))fields["timezoneId"]=JsonPrimitive(zoneItem)
            val original=fields.remove("costAmount")?.jsonPrimitive?.contentOrNull
            val requested=item.str("currency")?.normalCurrency()
            // An unresolved foreign branch may share a name with the base
            // city. A trip budget does not establish its billing currency.
            val actual=requested ?: when{
                original==null && "cost" in item->currency
                station!=null->station.currency
                item.rawZone()!=null && zoneItem!=null->regionFor(zoneItem).currency
                city!=null || d.str("city")!=null->null
                else->currency
            }
            if(original!=null){
                if("cost" in item || !original.fitsNumericField())
                    throw DraftConflict(listOf("D$index $name 请仅用 costAmount 写同行原币金额；区间或人均放 priceNote"))
                val scaled=actual?.let{moneyMinor(original,it)}
                if(scaled!=null)fields["cost"]=JsonPrimitive(scaled)
                else {
                    val reason=if(actual==null)"币种不明，保留原报价" else precisionWarning
                    val note="$original ${actual.orEmpty()} · $reason"
                    val combined=listOfNotNull(item.str("priceNote"),note).joinToString("。")
                    if(combined.length>360)throw DraftConflict(listOf("D$index $name 费用说明太长，请保留原报价并精简说明"))
                    fields["priceNote"]=JsonPrimitive(combined)
                }
            }
            // Legacy integer costs inherit their original trip currency
            // unless a row actually specified one. Re-encoding an unrelated
            // station must not turn that inheritance into a confirmed quote.
            if(actual!=null && (requested!=null || original!=null || actual!=currency))
                fields["currency"]=JsonPrimitive(actual)
            JsonObject(fields)
        })
        JsonObject(day)
    })
    return RegionalDraft(JsonObject(output),notices.toList())
}

internal fun ParsedItem.unrecordedQuote():String?=priceNote?.takeIf{cost==null &&
    (precisionWarning in it || "币种不明，保留原报价" in it)}

/** Only the planner's untrusted external patch passes through here. The
 * stored operation and the confirmation/replay path use existing legacy
 * hundredths, so a second confirmation can never multiply the amount. */
internal fun Book.plannerCosts(kind:String,id:String,fields:Map<String,String>):Map<String,String>{
    fun problem(message:String):Nothing=throw DraftConflict(listOf(message))
    if(fields.keys.any{it in setOf("expectedCostMinor","budgetMinor","actualCostMinor","baseCurrency")})
        problem("估价只给原币 costAmount 和 currency，预算用原币 budgetAmount，不改主币或实付")
    if("budgetAmount" in fields){
        if(kind!="trip" || fields.keys.any{it=="currency" || it=="costAmount"})
            problem("总预算必须按旅行主币单独填写")
        val value=moneyMinor(fields.getValue("budgetAmount"),trip.baseCurrency)
            ?.takeIf{it in 0..1_000_000_000_000L} ?: problem("预算无法准确记账，请保留原金额并明确报价精度")
        return fields-"budgetAmount"+("budgetMinor" to value.toString())
    }
    val raw=fields["costAmount"]
    if(raw==null && "currency" !in fields)return fields
    if(kind!="stop" || raw==null || !raw.fitsNumericField())problem("每条估价须明确原币金额和币种，不可只改币种")
    val unit=fields["currency"]?.normalCurrency() ?: problem("请写明估价币种，不能套用旅行主币")
    val old=stop(id)
    if(old?.actualCostMinor!=null)problem("已付项目请保留原币种、实付和原估价")
    val minor=moneyMinor(raw,unit)
    if(minor==null){
        if(old?.expectedCostMinor!=null)problem("新报价超出精度，保留原估价，请将新报价写在 priceNote")
        val note=listOfNotNull(old?.priceNote,fields["priceNote"],"$raw $unit · $precisionWarning").distinct().joinToString("。")
        if(note.length>360)problem("费用说明太长，请保留原报价并精简说明")
        return fields-"costAmount"+mapOf("currency" to unit,"priceNote" to note)
    }
    if(minor !in 0..1_000_000_000_000L)problem("估价超出可录入范围，请核对原币金额")
    return fields-"costAmount"+mapOf("currency" to unit,"expectedCostMinor" to minor.toString())
}

/** The budget isn't a bill. Keep an unrepresentable original quote on an
 * incremental update without scheduling an extra model call for it. */
internal fun StructuredItinerary.originalBudgetQuote():String?{
    if(budgetMinor!=null)return null
    val ending=" $currency，无法准确记账，暂未纳入总额"
    return warnings.firstNotNullOfOrNull{warning->
        if(!warning.startsWith("D1 预算原文 ") || !warning.endsWith(ending))return@firstNotNullOfOrNull null
        val value=warning.removePrefix("D1 预算原文 ").removeSuffix(ending)
        value.takeIf{it.fitsNumericField() && moneyMinor(it,currency)==null}
    }
}

/** Use an elapsed interval between instants for inter-zone transfers. Without
 * dates, changing offsets can make a one-hour margin fictional. Do not turn
 * that estimate into an acceptance or a rejection. */
internal fun changingOffset(a:ZoneId,b:ZoneId):Boolean=a.uncertainAcross(b)

internal fun LocalDateTime.checkedInstant(zone:ZoneId,where:String):Instant{
    val offsets=zone.rules.getValidOffsets(this)
    if(offsets.size!=1)throw DraftConflict(listOf("$where · 当地时区切换，请确认时刻"))
    return toInstant(offsets.single())
}

// Constant synthetic calendar for undated relative plans. Never displayed as a travel date.
internal val provisionalDate:LocalDate=relativeClockDate

internal fun ParsedDay.guideStart(item:ParsedItem,zoneHint:String?):ZonedDateTime?=runCatching{
    val date=date?.let(LocalDate::parse)
    val zone=ZoneId.of(item.timezoneId ?: timezoneId ?: zoneHint ?: "UTC")
    (date ?: provisionalDate).plusDays(item.dateShift?.toLong() ?: 0).atTime(LocalTime.parse(item.startTime)).uniqueTime(zone.forDate(date))
}.getOrNull()

internal fun ParsedItem.requireElapsedTravel(day:ParsedDay,plan:StructuredItinerary,index:Int){
    if(alternative || type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT))return
    val departure=timezoneId ?: day.timezoneId ?: plan.timezone
    val next=day.items.asSequence().drop(index+1).firstOrNull{!it.alternative}
    val following=plan.days.getOrNull(day.dayIndex)
    val later=following?.items?.firstOrNull{!it.alternative}
    val nextZone=when{
        next!=null->next.timezoneId ?: day.timezoneId ?: plan.timezone
        later!=null->later.timezoneId ?: following?.timezoneId ?: plan.timezone
        else->null
    }
    val changed=arrivalTimezoneId?.let{it!=departure} ?: (nextZone!=null && nextZone!=departure)
    if(changed && endTime!=null)
        throw DraftConflict(listOf("D${day.dayIndex} $title · 跨时区交通请提供实际经过分钟，不按两地钟点相减"))
    if(arrivalTimezoneId!=null && !unscheduledJourney() && (durationMinutes==null || durationMinutes<=0 || startTime==null || endTime!=null))
        throw DraftConflict(listOf("D${day.dayIndex} $title · 请仅给出发地时刻和实际经过分钟。只有票面钟点时保留原文待核"))
}
