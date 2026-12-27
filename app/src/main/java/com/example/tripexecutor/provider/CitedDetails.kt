package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.safeText
import java.time.LocalTime

/**
 * The model may suggest a missing field. Only an exact local match to
 * authority, subject, branch, travel date and a cited statement can populate
 * an additional value here. Narrative claims remain available as evidence.
 */
private enum class Property(val label:String) {
    ADDRESS("地址"),ENTRANCE("入口"),PRICE("票价"),BOOKING("预约"),HOURS("开放"),
    LAST("最后入场"),CLOSE("闭馆"),WALK("步行耗时"),SECURITY("安检余量")
}
private val propertyLabel=Regex("""^([^｜|：:]{1,8})\s*[｜|：:]\s*(.+)$""")
private val clockOnly=Regex("""[0-2]?\d[:：][0-5]\d""")
private val elapsedOnly=Regex("""(\d{1,4})\s*分(?:钟)?""")
private val unknownValue=Regex("""(?:暂无|待核|待查|未核实|未知|不详|无资料|待确认|未确认|未查到)""")
private val transport=setOf(ItemType.TRANSPORT,ItemType.TRANSIT)
private val localStop=setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.HOTEL,ItemType.FOOD,ItemType.SHOPPING)
private val venueTopics=setOf("开放预约","临时公告","展览","餐饮分店","住宿","寄存")
private val labelPrefix=Regex("""^【[^】]{1,28}】""")
private data class Detail(val field:Property,val value:String,val tentative:Boolean)

private fun CitedStatement.detail():Detail?{
    val full=labelPrefix.replaceFirst(proof.fact,"").trim().trimEnd('。','；','!','！',';')
    val body=if(source.topic=="餐饮分店" && full.startsWith(source.place)){
        val tail=full.removePrefix(source.place).trimStart()
        if(tail.startsWith('｜') || tail.startsWith('|'))tail.drop(1).trimStart() else full
    }else full
    val parts=propertyLabel.matchEntire(body) ?: return null
    val field=Property.entries.firstOrNull{it.label==parts.groupValues[1].trim()} ?: return null
    val raw=parts.groupValues[2].trim()
    if(raw.isBlank() || raw.length>320 || !safeText(raw) || unknownValue.matches(raw))return null
    val topic=source.topic
    if(field!=Property.ENTRANCE && field !in setOf(Property.WALK,Property.SECURITY) && topic !in venueTopics)return null
    if(field in setOf(Property.LAST,Property.CLOSE)){
        if(proof.tentative || !clockOnly.matches(raw))return null
        val t=runCatching{LocalTime.parse(raw.replace('：',':').padStart(5,'0')).toString()}.getOrNull() ?: return null
        return Detail(field,t,false)
    }
    if(field in setOf(Property.WALK,Property.SECURITY)){
        val end=source.to ?: return null
        if(proof.tentative || topic !in connectionTopics)return null
        val exact=if(field==Property.WALK){
            val heading=proof.pageTitle.orEmpty().normalizedLabel().replace(" ","")
            val from=source.place.normalizedLabel().replace(" ","")
            val to=end.normalizedLabel().replace(" ","")
            val complete=from in heading && heading.indexOf(from)<heading.lastIndexOf(to) && "步行" in heading
            val label=source.place+"→"+end
            val duration=raw.replace(" ","")
            if(duration.startsWith(label))duration.removePrefix(label).trimStart('，','：',':')
            else if(complete)raw else return null
        }else raw
        val minutes=elapsedOnly.matchEntire(exact)?.groupValues?.get(1)?.toIntOrNull()?.takeIf{it in 1..1440} ?: return null
        return Detail(field,minutes.toString(),false)
    }
    return Detail(field,raw,proof.tentative)
}

private fun String.locationIn(city:String):String = normalizedLabel().let{name->
    val town=city.normalizedLabel()
    if(name.startsWith(town) && name.length>=town.length+2)
        name.removePrefix(town).trimStart() else name
}

private class PublicNames {
    private val aliases=mutableMapOf<Pair<String,String>,String>()
    private fun canonical(city:String,name:String):String{
        return aliases.getOrPut(city to name){
            if(!CityAtlas.indexed.value || !publicName(name) || !publicName(city))name
            else runCatching{PublicQuestion(name,city,"内部路线",null)
                .byKnownAliases{town,label->CityAtlas.match(town,label)}.place}.getOrDefault(name)
        }
    }
    fun matches(city:String?,name:String?,expectedTown:String,expected:String):Boolean{
        if(city==null || name==null || !sameTown(city,expectedTown))return false
        val a=canonical(city,name)
        val b=canonical(expectedTown,expected)
        if(a.normalizedLabel()==b.normalizedLabel())return true
        val stem=city.removeSuffix("市").takeIf{it.length>=2} ?: city
        return a.locationIn(stem)==b.locationIn(stem)
    }
}

private class CardFields(entries:List<CitedStatement>){
    private val details=entries.mapNotNull{it.detail()}.groupBy{it.field}
    val evidence=entries.map{it.proof}.distinct()
    private fun unique(field:Property):String?{
        val records=details[field].orEmpty()
        val confirmed=records.filterNot{it.tentative}
        val eligible=confirmed.ifEmpty{records}
        val raw=eligible.map{it.value}.distinct().singleOrNull() ?: return null
        if(confirmed.isNotEmpty())return raw
        // An uncertain address must never become a geocoding key.
        return if(field==Property.ADDRESS)null else "待核 · $raw"
    }
    fun apply(item:ParsedItem,day:Int,direct:Boolean,security:Boolean):ParsedItem{
        val approach=unique(Property.WALK)?.toIntOrNull()?.takeIf{direct}
        val gate=unique(Property.SECURITY)?.toIntOrNull()?.takeIf{security}
        val known=unique(Property.HOURS)
        // Keep an earlier user restriction. A later candidate than a
        // confirmed cutoff needs an explicit repair before publication.
        val label="D$day "+item.title.take(50)
        val entry=unique(Property.LAST)
        val closing=unique(Property.CLOSE)
        fun guard(value:String?,official:String?,property:Property){
            if(value!=null && official!=null && LocalTime.parse(value)>LocalTime.parse(official)){
                throw DraftConflict(listOf("$label · ${property.label}填为 $value，同日资料为 $official，请按更早时限复核安排"))
            }
        }
        guard(item.lastEntry,entry,Property.LAST)
        guard(item.closingTime,closing,Property.CLOSE)
        return item.copy(
            evidence=(item.evidence+evidence).distinct(),
            address=item.address ?: unique(Property.ADDRESS),
            entranceNote=item.entranceNote ?: unique(Property.ENTRANCE),
            bookingNote=item.bookingNote ?: unique(Property.BOOKING),
            priceNote=item.priceNote ?: unique(Property.PRICE),
            openingHoursRaw=item.openingHoursRaw ?: known,
            lastEntry=item.lastEntry ?: entry,
            closingTime=item.closingTime ?: closing,
            approach=item.approach?.takeIf{it>0} ?: approach ?: item.approach,
            gate=item.gate?.takeIf{it>0} ?: gate ?: item.gate)
    }
}

internal fun StructuredItinerary.withCitedDetails(
    articles:List<CitedStatement>,task:PlanningTask?=null,now:Long=System.currentTimeMillis()
):StructuredItinerary{
    if(articles.isEmpty() || task?.protectedInput==true || task?.tripId!=null)return this
    val names=PublicNames()
    val nextDays=days.mapIndexed{dayRow,day->
        val active=day.items.indices.filter{!day.items[it].alternative}
        val neighbors=active.zipWithNext()
        val preceding=neighbors.associate{it.second to day.items[it.first]}
        val following=neighbors.associate{it.first to day.items[it.second]}
        day.copy(items=day.items.mapIndexed rows@{i,item->
            if(item.alternative || task!=null && task.editedRows.isNotEmpty() && item.editorKey(day.dayIndex) in task.editedRows)return@rows item
            val date=day.localVisitDate(item,startDate)
            val town=item.city ?: day.city ?: return@rows item
            val prev=preceding[i]
            val next=following[i]
            val direct=item.type in localStop && prev!=null && prev.type in localStop
            val after=next?.city ?: if(next!=null)day.city else days.getOrNull(dayRow+1)?.let{
                it.items.firstOrNull{row->!row.alternative}?.city ?: it.city
            }
            val links=articles.filter{article->
                val ref=article.source
                if(ref.date!=date && !(ref.date==null && ref.topic in stableTopics))return@filter false
                if(ref.to==null){
                    if(ref.topic=="餐饮分店" && item.type!=ItemType.FOOD ||
                        ref.topic=="住宿" && item.type!=ItemType.HOTEL)return@filter false
                    return@filter names.matches(town,item.title,ref.city,ref.place)
                }
                val destination=ref.toCity ?: ref.city
                if(item.type in transport){
                    val arrivalTown=if(ref.toCity==null)town else after
                    names.matches(town,item.boarding,ref.city,ref.place) &&
                        names.matches(arrivalTown,item.dropoff,destination,ref.to)
                }else direct && names.matches(prev.city ?: day.city,prev.title,ref.city,ref.place) &&
                    names.matches(town,item.title,destination,ref.to)
            }
            val linked=if(links.isEmpty())item else CardFields(links).apply(
                item,day.dayIndex,direct && links.any{it.source.to!=null},item.type in transport && prev?.type!=ItemType.BUFFER)
            if(item.type !in transport || links.any{it.source.to!=null})return@rows linked
            // A cited intermediate station pair is a travel lead only.
            // Keep it out of CardFields, including its time and fare paths.
            val route=linked.stationReferences(town,after,date,articles,now)
            if(route.isEmpty())linked else linked.copy(evidence=(linked.evidence+route).distinct())
        })
    }
    return if(days==nextDays)this else copy(days=nextDays).checkSchedule()
}
