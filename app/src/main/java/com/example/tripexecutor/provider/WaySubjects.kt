package com.example.tripexecutor.provider

/** Local catalogue for the subset of the legacy transport collection with a named subject.
 * The remaining travel illustrations never qualify as evidence for a particular place. */
private val subjectCities=mapOf(
    "23" to "广州","25" to "广州","41" to "琼海","50" to "海口","51" to "海口",
    "52" to "琼海","54" to "万宁","58" to "文昌","59" to "万宁"
)

internal fun waySubject(title:String,city:String?):String? {
    val locality=city?.trim()?.removeSuffix("市")?.takeIf{it.isNotBlank()} ?: return null
    val name=title.trim()
    return subjectCities.entries.singleOrNull{(key,town)->
        town==locality && wayPhotos[key]?.name==name
    }?.key
}
