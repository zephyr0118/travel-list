package com.example.tripexecutor.provider

import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.StructuredItinerary

internal fun StructuredItinerary.publicDraftPlaces():Set<String> = buildSet {
    for(day in days)for(stop in day.items) {
        if(stop.type!=ItemType.SIGHTSEEING || stop.alternative)continue
        val town=(stop.city?.ifBlank{null} ?: day.city)?.trim()?.removeSuffix("市") ?: continue
        val title=stop.title.trim()
        if(isPublicPlace(town,title))add("$town|$title")
    }
}
