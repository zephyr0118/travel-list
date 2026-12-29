package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

/** Simple, unambiguous statements only. A choice, question, attachment,
 * or additional requirement still follows the ordinary assistant path. */
internal data class ClockRequest(val minutes:Int,val stay:Boolean=false)

private val clockRequest=Regex(
    """(?:我|我们|这站|这里|现在|已经|想|再|预计|临时|刚刚|刚|要|还想|这次|当前站|本站|在这儿|在这里|需要|，|,|\s)*(晚了|延误了?|晚到|迟到|推迟|多逛|多待|多玩|多停留|延长|早了|早到|提前到达|提前到了?|提前)\s*(?:了|约)?\s*(半小时|一刻钟|(?:\d{1,4}|[一二两三四五六七八九十]{1,3})\s*(?:分钟|分|小时))\s*(到达了?|到了)?[。!！]?$"""
)
private val timingWords=Regex("晚了|延误|晚到|迟到|多逛|多待|多玩|多停留|多游览|早了|早到|提前到")
internal fun String.mentionsDelay()=timingWords.containsMatchIn(this)

internal fun String.clockRequest():ClockRequest? {
    if(length !in 3..64)return null
    val (verb,amount,arrived)=clockRequest.matchEntire(trim().replace("多游览","多逛"))?.destructured ?: return null
    if(verb=="提前" && arrived.isEmpty() || verb!="提前" && arrived.isNotEmpty())return null
    val value=when(amount){
        "半小时"->30
        "一刻钟"->15
        else->{
            val number=amount.takeWhile{it.isDigit() || it in "一二两三四五六七八九十"}
            fun digit(c:Char)=if(c=='两')2 else "〇一二三四五六七八九".indexOf(c).takeIf{it>0}
            val n=number.toIntOrNull() ?: when {
                number=="十"->10
                number.length==1->digit(number.first()) ?: return null
                number.count{it=='十'}==1->{
                    val left=number.substringBefore('十')
                    val right=number.substringAfter('十')
                    val tens=if(left.isEmpty())1 else digit(left.singleOrNull() ?: return null) ?: return null
                    val ones=if(right.isEmpty())0 else digit(right.singleOrNull() ?: return null) ?: return null
                    10*tens+ones
                }
                else->return null
            }
            if(amount.endsWith("小时"))n*60 else n
        }
    }
    return ClockRequest(if(verb.startsWith("早") || verb.startsWith("提前"))-value else value,
        verb in setOf("多逛","多待","多玩","多停留","延长"))
}

/** A named visit must resolve to one scheduled identity. Never guess which
 * of two visits to the same place should be extended. */
internal fun Book.namedClock(words:String,dayId:String?=null):Pair<ItemEntity,ClockRequest>? {
    if(words.length !in 5..96 || words.previewOnly())return null
    val verb=timingWords.find(words) ?: return null
    val name=words.take(verb.range.first).trim().removePrefix("在").trim()
    if(name.length !in 2..50 || name.any{it in "？?！!，,、。\n"})return null
    val request=words.substring(verb.range.first).clockRequest() ?: return null
    val visits=route.filter{(dayId==null || dayId==it.dayId) && it.status in setOf(ItemStatus.PLANNED,ItemStatus.ACTIVE)}
    // A branch named "旅馆（古城店）" is not a second visit to 古城.
    // Genuine repeated stops stay ambiguous, including repeated exact names.
    val exact=visits.filter{it.title.trim()==name}
    val matches=exact.ifEmpty{visits.filter{
        val site=it.title.substringBefore('(').substringBefore('（').trim()
        name.length>=3 && name in site && !it.handlesBags() && !it.departureAnchor()
    }}
    return (matches.singleOrNull() ?: return null) to request
}

private val labelRequest=Regex("""(?:把)?(?:这站|这里|这个|这一站|该站|本站|当前站)?(?:的)?(?:改名|更名|名字改|名称改|修改标题|标题改|改叫)(?:为|成|叫|是)?\s*([^，。；！、,;!?？\n]{1,80})[。！!]?$""")
internal fun String.requestedLabel():String?{
    if(length>120 || Regex("换成|替换|改去|不要改名|不改名|然后|同时|改到").containsMatchIn(this))return null
    return labelRequest.matchEntire(trim())?.groupValues?.get(1)?.trim()?.takeIf{it.isNotBlank() && safeText(it)}
}

internal fun Book.proposeClock(request:ClockRequest,focus:String?,dayId:String?):Suggestions {
    val selected=when{
        focus!=null->stop(focus)
        dayId!=null->current?.takeIf{it.dayId==dayId} ?: on(dayId).firstOrNull{it.status==ItemStatus.PLANNED}
        else->current
    } ?: return Suggestions(answer="请先选中要调整的站点")
    val date=selected.dayId ?: return Suggestions(answer="请先把这站排入日程")
    if(dayId!=null && dayId!=date)return Suggestions(answer="请先切到这站所在的日期")
    return disruption(date,selected.id,request.minutes,false,request.stay)
}
