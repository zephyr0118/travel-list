package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.LocalDate

internal enum class ReviewReason(val label:String) {
    EDITED("站点资料已改，原文供对照"),
    CONNECTION("前一站已变，需重查这段路"),
    DATE("适用日期不同"),
    NO_DATE("出行日期待定"),
    EXPIRED("资料已过复核期"),
    UNDATED("时效待核"),
    RESTORED("来自导入记录"),
    CAUTION("线索待核")
}

internal class EvidenceReview(book:Book,item:ItemEntity,val sources:StationSources,val now:Long) {
    private val day=book.day(item.dayId)
    private val date=day?.date?.let{date->
        runCatching{LocalDate.parse(date).plusDays(item.dateShift?.toLong() ?: 0).toString()}.getOrNull()
    }
    private val differentOrigin=if(item.type in setOf(ItemType.TRANSPORT,ItemType.TRANSIT))false else {
        val before=book.on(item.dayId).takeWhile{it.id!=item.id}.lastOrNull{it.status!=ItemStatus.SKIPPED}
        day==null || before==null || before.title!=sources.previousName ||
            (before.city ?: day.primaryCity)!=sources.previousCity
    }

    fun reason(entry:TravelEvidence):ReviewReason?=when {
        sources.edited -> ReviewReason.EDITED
        entry.fromPlace!=null && differentOrigin -> ReviewReason.CONNECTION
        entry.applicableDate!=null && date==null -> ReviewReason.NO_DATE
        entry.applicableDate!=null && entry.applicableDate!=date -> ReviewReason.DATE
        entry.expiresAt!=null && now>=entry.expiresAt -> ReviewReason.EXPIRED
        !entry.currentFor(date,now) -> ReviewReason.UNDATED
        sources.restored -> ReviewReason.RESTORED
        entry.tentative -> ReviewReason.CAUTION
        else -> null
    }
}
