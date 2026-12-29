package com.example.tripexecutor.ui

/** Keep every paragraph in the original list. A trip heading still has to
 * be readable, selectable and reachable through its original outline index. */
internal fun List<GuideBlock>.compactTripTitle(tripName:String?):Boolean {
    val first=firstOrNull() ?: return false
    if(size<2 || tripName.isNullOrBlank() || first.kind!=GuideType.HEADING ||
        first.level!=1 || first.links.isNotEmpty())return false
    val title=first.text?.plain ?: return false
    fun String.words()=filterNot{it.isWhitespace() || it in "·｜|"}
    // Separator differences in a trip name must not join separate numbers.
    fun String.numbers()=Regex("""\d+""").findAll(this).map{it.value}.toList()
    val name=tripName.words()
    return name.isNotEmpty() && name==title.words() && tripName.numbers()==title.numbers()
}

internal data class GuideNotices(val lead:String?,val more:List<String>)

/** Promote an existing receipt verbatim. Never infer a departure, ticket
 * purchase or a safety margin from the article or the user's question. */
internal fun List<String>.guideNotices():GuideNotices {
    val notes=distinct()
    val lead=notes.firstOrNull{"现有锁定票的预留少于" in it || "固定出发，路上时间未核实" in it ||
        "固定出发，站内步行与检票口待核" in it}
        ?: notes.firstOrNull{"为夜间接驳，班次未核实" in it}
        ?: notes.firstOrNull{it.startsWith("未自动落点，请核对同名地点 ")}
    return GuideNotices(lead,notes.filterNot{it==lead})
}

internal data class GuideWeather(
    val first:WeatherSnapshot?,val currentDays:Int,val outsideWindow:Int,val alerts:List<String>
)

internal fun WeatherSnapshot.isCurrent(now:Long)=now>=from && now<until

/** Forecasts expire per location. An alert has its own publication and
 * expiry window, so it can outlive the daily forecast and vice versa. */
internal fun List<WeatherSnapshot>.guideWeather(now:Long):GuideWeather {
    val live=filter{it.isCurrent(now)}
    return GuideWeather(live.firstOrNull(),live.sumOf{it.days.size},size-live.size,
        flatMap{f->f.currentWarnings(now).map{f.place+" · "+it}}.distinct())
}
