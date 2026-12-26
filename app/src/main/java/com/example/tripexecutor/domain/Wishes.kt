package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.LocalDate

fun looksLikeGuide(text:String)=Regex("""→|->|[0-9]:[0-9]|第[一二1-9]天""").containsMatchIn(text) ||
    ('\n' in text && !Regex("想|希望|别太|少走|帮我").containsMatchIn(text))

// Suggestions only. Never assign a ticket, a street address, coordinates or live availability.
private val walks=mapOf(
    "泉州" to listOf("开元寺|西街小吃|西街茶馆|泉州钟楼","承天寺|面线糊|中山路骑楼|金鱼巷"),
    "太原" to listOf("晋祠|刀削面|太原古县城","山西博物院|过油肉|汾河公园"),
    "海口" to listOf("水巷口早餐|骑楼老街|海口钟楼","万绿园|海南粉|假日海滩"),
    "万宁" to listOf("石梅湾沙滩|海鲜午餐|凤凰九里书屋","兴隆咖啡|南洋小吃|神州半岛"),
    "厦门" to listOf("南普陀寺|沙茶面|沙坡尾","八市|花生汤|中山路"),
    "福州" to listOf("三坊七巷|鱼丸|林则徐纪念馆","西湖公园|肉燕|福建博物院"),
    "西安" to listOf("西安城墙|肉夹馍|钟楼","大雁塔|油泼面|大唐芙蓉园"),
    "成都" to listOf("人民公园|担担面|宽窄巷子","武侯祠|钟水饺|锦里")
)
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
    require(n in 1..31) {"请先安排 1 到 31 天，长线可以分段补充"}
    val regions=walks.keys.filter { it in raw }.sortedBy {raw.indexOf(it)}.ifEmpty {
        when {
            "海南" in raw -> listOf("海口","万宁")
            "福建" in raw -> listOf("泉州","厦门")
            else -> emptyList()
        }
    }
    val label=regions.joinToString("与").ifEmpty {
        raw.replace(Regex("^(我想|帮我安排|周末|想去|去|计划去|我想去|打算去)+"),"").split(Regex("""[，。！,\s]|[一二两三四五六七八九十\d]+[天日]""")).first().take(15).ifBlank {"我的旅行"}
    }
    val relaxed=Regex("少走|别走|不赶|别太赶|慢|长辈|轻松").containsMatchIn(raw)
    val coast=Regex("海边|看海|沙滩|海岛").containsMatchIn(raw)
    val start=Regex("""20\d\d-\d\d-\d\d""").find(raw)?.value?.let(LocalDate::parse)
    return StructuredItinerary(tripName="$label · "+if("周末" in raw && n==2)"周末漫游" else "${n}日游",startDate=start?.toString(),days=List(n) { i ->
        val city=regions.getOrNull(i*regions.size/n) ?: label
        val localDay=(0 until i).count {regions.getOrNull(it*regions.size/n)==city}
        val itinerary=walks[city]?.getOrNull(localDay)
        val stops=itinerary?.split("|") ?: when {
            coast -> listOf("海边散步","当地小吃","看日落")
            "山" in raw -> listOf("山间步道","当地午餐","山脚休息")
            else -> listOf("街区漫步","当地小吃","下午茶")
        }
        ParsedDay(i+1,start?.plusDays(i.toLong())?.toString(),city,stops.take(if(relaxed)3 else 4).mapIndexed { j,name ->
            val food=j==1 || Regex("茶馆|早餐|咖啡|下午茶").containsMatchIn(name)
            val time=if(name=="看日落") "17:00" else listOf(if(relaxed)"10:00" else "09:00","12:00","14:30","16:30")[j]
            ParsedItem(name,if(food)ItemType.FOOD else ItemType.SIGHTSEEING,time,durationMinutes=if(food)60 else 80,
                notes=if(itinerary==null)"活动建议，具体地点待选" else if(relaxed)"留足休息时间，步行距离与交通待核实" else "开放时间与交通待核实",
                sourceText="建议",confidence=Confidence.MEDIUM)
        })
    })
}

