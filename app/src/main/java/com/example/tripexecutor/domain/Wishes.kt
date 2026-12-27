package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.LocalDate
import com.example.tripexecutor.provider.CityAtlas
import com.example.tripexecutor.provider.PoiCatalogue
import com.example.tripexecutor.provider.landmarks

fun looksLikeGuide(text:String)=Regex("""→|->|[0-9]:[0-9]|第[一二1-9]天""").containsMatchIn(text) ||
    ('\n' in text && !Regex("想|希望|别太|少走|帮我").containsMatchIn(text))

/** Purely offline candidates, separate from the online planner. An unknown town
 * never borrows the attractions of a better-covered town in the same province. */
internal fun offlineTowns(text:String):List<String> {
    val known=CityAtlas.options.filter{it in text}
    val parts=text.split(Regex("[→、，,。/\\s]+")).mapNotNull{part->
        val place=part.removePrefix("周末").removePrefix("我想").removePrefix("想").removePrefix("去")
        CityAtlas.city(place)?.takeIf{place.startsWith(it)}
    }
    return (known+parts).distinct().sortedWith(compareBy<String>{text.indexOf(it)}.thenByDescending{it.length})
        .filter{city->(known+parts).none{it.length>city.length && it.startsWith(city) && text.indexOf(it)==text.indexOf(city)}}
}

private fun offlineOptions(town:String,raw:String):List<Pair<String,String>> {
    val curated=curatedPlaces(town).map{(place,source)->place to source.why}
    val sites=PoiCatalogue.names(town).orEmpty().values.asSequence().flatten()
        .filter{it.kind in setOf("museum","attraction","gallery","park","historic","viewpoint") && it.name.isNotBlank()}
        .distinctBy{it.id}.sortedByDescending{it.rank}.map{it.name to "离线地图候选，开放时间和入口待核实"}
    val named=landmarks.asSequence().filter{it.city==town && !it.name.endsWith("站")}
        .map{it.name to "离线地标，开放时间和交通待核实"}
    return (curated.asSequence()+named+sites).distinctBy{it.first}.toList()
        .sortedByDescending{(name,_)->name in raw}
}

fun LocalParser.arrange(raw:String,guide:Boolean):StructuredItinerary {
    if(guide) {
        val parsed=parse(raw.replace(Regex("""→|->|[；;]|(?<=[^\d\s])、"""),"\n"))
        val days=parsed.days.map { d ->
            val unique=linkedMapOf<Pair<String,String?>,ParsedItem>()
            for(item in d.items) {
                val name=item.title.replace(Regex("""^[0-9]+[.、]\s*"""),"").substringBefore("（").substringBefore("(").substringBefore("｜").trim().ifBlank {item.title}
                val qualifier=Regex("""[（(]([^）)]*(?:市|区|县|店|馆|路|街道)[^）)]*)[）)]""").find(item.title)
                val label=if(qualifier!=null)item.title else name
                val key=label to item.startTime
                val prior=unique[key]
                val note=listOfNotNull(prior?.notes,item.sourceText).distinct().joinToString("\n")
                unique[key]=item.copy(title=label,notes=note,selected=false)
            }
            d.copy(city=d.city ?: unique.values.firstNotNullOfOrNull{com.example.tripexecutor.provider.CityAtlas.city(it.title)},items=unique.values.toList())
        }
        require(days.any {it.items.isNotEmpty()}) {"请粘贴地点，每行一个或用箭头隔开"}
        return parsed.copy(tripName=days.firstNotNullOfOrNull{it.city}?.plus("之旅") ?: days.first {it.items.isNotEmpty()}.items.first().title.take(16)+"等地",days=days)
    }
    val days=Regex("""(\d{1,3}|[一二两三四五六七八九十])\s*[天日]""").find(raw)?.groupValues?.get(1)
    val n=days?.let { it.toIntOrNull() ?: "一二三四五六七八九十".indexOf(it.replace("两","二"))+1 } ?: if("周末" in raw) 2 else 1
    require(n in 1..366) { "请在一年内选择旅行天数" }
    val regions=offlineTowns(raw)
    val label=regions.joinToString("与").ifEmpty {
        raw.removePrefix("我想").removePrefix("周末").removePrefix("去")
            .split(Regex("""[，。！,\s]|[一二两三四五六七八九十\d]+[天日]""")).first().take(28).ifBlank {"我的旅行"}
    }
    val relaxed=Regex("少走|别走|不赶|别太赶|慢游|长辈|轻松").containsMatchIn(raw)
    val start=Regex("""20\d\d-\d\d-\d\d""").find(raw)?.value?.let(LocalDate::parse)
    val available=regions.associateWith{offlineOptions(it,raw).toMutableList()}
    val schedule=List(n){i->regions.getOrNull(i*regions.size/n) ?: label}
    val remaining=schedule.groupingBy{it}.eachCount().toMutableMap()
    return StructuredItinerary(tripName="$label · ${n}日游",startDate=start?.toString(),days=schedule.mapIndexed { i,city ->
        val choices=available[city].orEmpty()
        val daysLeft=remaining.getValue(city)
        remaining[city]=daysLeft-1
        val count=if(choices.isEmpty())0 else ((choices.size+daysLeft-1)/daysLeft).coerceAtMost(if(relaxed)2 else 4)
        val candidates=List(count){available.getValue(city).removeAt(0)}
        val items=buildList{
            candidates.forEachIndexed { j,(name,why) ->
                if(j==1)add(ParsedItem("午餐 · 餐馆待选",ItemType.FOOD,"12:00",durationMinutes=60,
                    notes="预留用餐时间，未选定门店",sourceText="本机建议",confidence=Confidence.LOW))
                val slot=if(j==0){if(relaxed)"10:00" else "09:00"}else java.time.LocalTime.of(13,30).plusHours((j-1)*2L).toString()
                add(ParsedItem(name,ItemType.SIGHTSEEING,slot,durationMinutes=80,
                    notes=why,sourceText="离线候选",confidence=Confidence.MEDIUM,city=city))
            }
        }
        ParsedDay(i+1,start?.plusDays(i.toLong())?.toString(),city,items)
    },warnings=listOf("离线候选未核验营业和接驳。无匹配的日期留空。"))
}
