package com.example.tripexecutor.provider

/**
 * A completed itinerary can come back for one specific correction. Retain
 * critical, related or newly returned facts in full. An older supporting
 * fact outside this correction stays in the task and can still be replayed
 * verbatim, without expanding every unrelated follow-up packet.
 */
internal class ReviewMemory(
    private val issues:List<PlanningIssue>,previous:Collection<Observation>,editorRequest:String?=null
){
    private val traveler=editorRequest?.normalizedLabel()
    private val initial=previous.asSequence().filter{it.useful && it.subject!=null && it.expiresAt!=null}
        .mapNotNull{it.artifact}.toMutableSet()
    private val meals=issues.any{it.key.startsWith("meal/") || it.key.startsWith("repeatMeal/")}
    private val other=issues.any{!it.key.startsWith("meal/") && !it.key.startsWith("repeatMeal/") &&
        !it.key.startsWith("choice/")}

    fun reopen(value:Observation){value.artifact?.let{initial.remove(it)}}

    private fun pending(subject:CitationSubject):Boolean{
        if(subject.topic in setOf("临时公告","班次","开放预约","寄存","天气"))return true
        if(traveler!=null && (subject.place.normalizedLabel() in traveler ||
            subject.to?.let{it.normalizedLabel() in traveler}==true))return true
        if(traveler!=null && (subject.topic=="站内接驳" ||
            subject.toCity?.let{!sameTown(it,subject.city)}==true))return true
        if(meals && subject.topic=="餐饮分店")return true
        if(other && (subject.topic in connectionTopics || subject.topic=="住宿"))return true
        return issues.any{subject.place in it.description || subject.to?.let{end->end in it.description}==true}
    }

    fun compacted(active:List<Observation>):List<String>{
        if(issues.isEmpty() && traveler==null)return active.map(::plainMemo)
        val full=linkedSetOf<String>()
        val closed=linkedMapOf<String,MutableSet<String>>()
        for(record in active){
            val subject=record.subject
            if(subject==null || !record.useful || record.artifact !in initial || pending(subject)){
                full.add(plainMemo(record))
                continue
            }
            val target=listOfNotNull(subject.city,subject.place,
                subject.to?.let{end->listOfNotNull("→",subject.toCity,end).joinToString(" ")},
                subject.date).joinToString(" ")
            closed.getOrPut(target){linkedSetOf()}.add(subject.topic)
        }
        return buildList{
            if(issues.isNotEmpty())add((if(traveler==null)"已进入草案复核，按原行程只修正受影响项目。"
                else "整程复核中，请一并考虑尚未解决的取舍。")+issues.joinToString("；"){it.description})
            if(closed.isNotEmpty()){
                add("已有出处，重用原查询可查看适用内容，不必重查沿途各段。"+
                    closed.entries.joinToString("；"){(place,topics)->place+" · "+topics.joinToString("、")})
            }
            addAll(full)
        }
    }
}

internal fun plainMemo(record:Observation)=record.memo ?: if(record.useful)record.result else record.message
