package com.example.tripexecutor.ui

import kotlinx.serialization.json.*

internal data class ReadingReference(val number:Int,val paragraph:Int,val topics:List<String>,val date:String?,val signal:String?){
    fun label():String=listOfNotNull(if(number==0)"截图提取" else "资料 "+number,"第 "+paragraph+" 段",
        date?.let{"文中 "+it},topics.joinToString("、"),when(signal){
            "open"->"提到开放"
            "closed"->"提到关闭"
            else->null
        }).joinToString(" · ")
}
internal data class ReadingSubject(val title:String,val references:List<ReadingReference>){
    val conflicting:Boolean get(){
        val yes=references.filter{it.signal=="open"}.map{it.number}.toSet()
        val no=references.filter{it.signal=="closed"}.map{it.number}.toSet()
        return yes.isNotEmpty() && no.isNotEmpty() && (yes+no).size>1
    }
}

private val topics=setOf("开放","预约","交通","餐饮","摄影","时段","体验")
private val dateInNote=Regex("""20\d\d(?:年\d{1,2}月(?:\d{1,2}日?)?|[-./]\d{1,2}[-./]\d{1,2})""")

/** Author experience is neither an opening-hours receipt nor navigation.
 * Even a malformed response cannot inject extra marks, links, or notes. */
internal fun JsonObject.readingIndex(rows:List<JsonObject>):List<ReadingSubject>{
    val byId=rows.groupBy{it.cloudString("id")}
    return cloudList("readingIndex").take(96).filterIsInstance<JsonObject>().mapNotNull{group->
        val id=group.cloudString("id")?.takeIf{it.isNotBlank()} ?: return@mapNotNull null
        val row=byId[id]?.singleOrNull() ?: return@mapNotNull null
        if(row.cloudString("type") !in setOf("SIGHTSEEING","ACTIVITY","SHOPPING","FOOD"))return@mapNotNull null
        val title=row.cloudString("title")?.cloudMessage(100)?.takeIf{it.isNotBlank()} ?: return@mapNotNull null
        val refs=group.cloudList("refs").take(12).filterIsInstance<JsonObject>().mapNotNull ref@{ptr->
            val n=ptr.cloudLong("n")?.takeIf{it in 0..32} ?: return@ref null
            val p=ptr.cloudLong("paragraph")?.takeIf{it in 1..360000} ?: return@ref null
            val labels=ptr.cloudList("topics").mapNotNull{(it as? JsonPrimitive)?.contentOrNull}
                .filter{it in topics}.distinct()
            if(labels.isEmpty())return@ref null
            ReadingReference(n.toInt(),p.toInt(),labels,ptr.cloudString("date")?.takeIf(dateInNote::matches),
                ptr.cloudString("signal")?.takeIf{it=="open" || it=="closed"})
        }.distinct()
        ReadingSubject(title,refs).takeIf{refs.isNotEmpty()}
    }.sortedByDescending{it.conflicting}
}
