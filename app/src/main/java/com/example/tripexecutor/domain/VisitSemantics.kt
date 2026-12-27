package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

enum class StayAction { AREA, DROP, PICKUP, ARRIVAL, CHECK_IN, EXTEND, CHECK_OUT, HOTEL }
data class StayWindow(val action:StayAction,val summary:String,val nights:Int?)
fun ItemEntity.stayWindow():StayWindow {
    val v=visit()
    val note=listOfNotNull(notes,v?.intro).joinToString()
    val events=beats(v)
    val checkout=events.firstOrNull{"退房" in it.action}
    val time=startLocalTime
    val end=finishLabel()
    val transfer="→" in title && v?.type?.contains("入住")==true &&
        events.any{Regex("出站|上车|接驳|打车").containsMatchIn(it.action)}
    val action=when {
        transfer -> StayAction.ARRIVAL
        "退房" in title || checkout!=null -> StayAction.CHECK_OUT
        "续住" in title -> StayAction.EXTEND
        Regex("寄存|存包|放行李").containsMatchIn(title) -> StayAction.DROP
        Regex("取包|取行李").containsMatchIn(title) && "入住" !in title -> StayAction.PICKUP
        "入住" in title -> StayAction.CHECK_IN
        Regex("先寄存|先存包|建议寄存|寄存行李").containsMatchIn(note) -> StayAction.DROP
        Regex("取行李入住|取包入住").containsMatchIn(note) -> StayAction.CHECK_IN
        Regex("片区|住宿区|选址").containsMatchIn(title) -> StayAction.AREA
        Regex("办理入住|取行李入住|入住休息|取包入住").containsMatchIn(note) -> StayAction.CHECK_IN
        Regex("寄存|存包|放行李").containsMatchIn(title+note) -> StayAction.DROP
        Regex("取包|取行李").containsMatchIn(title+note) -> StayAction.PICKUP
        Regex("片区|住宿区|附近|选址|一带").containsMatchIn(title) -> StayAction.AREA
        else -> StayAction.HOTEL
    }
    val timed=listOfNotNull(time,end).distinct().joinToString("–")
    val summary=when(action){
        StayAction.ARRIVAL -> listOfNotNull(time?.let{"$it 到"+title.substringBefore("→").trim()},end?.let{"预计 $it 办理入住"}).joinToString(" · ")
        StayAction.CHECK_OUT -> (checkout?.time ?: timed)+" 计划退房"
        StayAction.DROP -> "$timed 寄存建议 · 需确认"
        StayAction.PICKUP -> "$timed 计划取行李"
        StayAction.AREA -> "$timed 选址建议"
        StayAction.CHECK_IN -> "$timed 计划入住"
        StayAction.EXTEND -> "$timed 续住"
        else -> "$timed 住宿安排"
    }
    return StayWindow(action,summary.trim(),nights?.takeUnless{action in setOf(StayAction.DROP,StayAction.PICKUP,StayAction.CHECK_OUT)})
}
fun ItemEntity.departureTask()=beats().lastOrNull {
    Regex("联系司机|叫车|返回入口|回到入口|返回街边|退房|取包|检票|出发前").containsMatchIn(it.action)
}
internal fun ItemEntity.isAiSuggestion()=when(sourceType?.substringBefore("｜抵达")){
    "ALONG","导入｜ALONG"->true
    else->false
}
fun ItemEntity.displayNote():String? {
    val raw=notes?.trim()?.takeIf{it.isNotBlank()} ?: return null
    if(raw.removePrefix(startLocalTime.orEmpty()).trimStart(' ','　','·','-')==title || raw==title)return null
    // Keep the raw text in the editor. A geographic index is not evidence of admission or exhibits.
    if(isAiSuggestion() && Regex("""\[R\d+]""").containsMatchIn(raw))
        return "规划建议 · "+raw.split(Regex("""\[R\d+]""")).joinToString("").trim()
    return raw
}
fun ItemEntity.visitIdeas():List<String> {
    val task=departureTask()
    val span=durationMinutes?.let{"$it 分钟"} ?: "这段时间"
    val deadline=finishLabel()?.let{"，$it 必须走"}.orEmpty()
    return when(type){
        ItemType.HOTEL -> listOf("到达、寄存和入住分别在什么时候？","如果晚到，应该先确认什么？")
        ItemType.TRANSIT,ItemType.TRANSPORT -> listOf("晚到 12 分钟，换乘还剩多久？先别改","错过这班怎么办？有哪些备选？")
        else -> listOf("$span 怎么逛"+(task?.let{"，${it.time} 要${it.action}"} ?: "，最值得看什么？"),
            "晚到 10 分钟$deadline，给两个方案先别改","用一分钟讲讲这里，区分资料和建议","下雨时哪些可以省去？")
    }
}
fun overridesSolo(q:String)=Regex("慢游|休闲|走不远|轻松|带娃|妈妈|父母|长辈|老人|孩子|亲子|情侣|两人|夫妻|朋友|不赶|不要特种兵").containsMatchIn(q)
fun travelConditions(q:String,solo:Boolean)=listOfNotNull(
    Regex("[0-9一二两三四五六七八九十]+[天日]").find(q)?.value,
    Regex("妈妈|父母|长辈|亲子|情侣|朋友").find(q)?.value,
    if("走不远" in q || "少走" in q)"少步行 · 留休息" else if(overridesSolo(q))"按本次节奏" else if(solo)"单人快游" else null,
    "不自驾".takeIf{"不自驾" in q},Regex("[0-9]+元").find(q)?.value)

private val luggageAction=Regex("退房|寄存行李|行李寄存|取行李|取包|续住")

fun ItemEntity.isStayTask()=type!=ItemType.TRANSIT && type!=ItemType.TRANSPORT && luggageAction.containsMatchIn(title)
