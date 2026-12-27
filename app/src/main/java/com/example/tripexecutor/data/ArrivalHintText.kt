package com.example.tripexecutor.data

import com.example.tripexecutor.domain.safeText

private val metricOrSchedule=Regex("""(?i)(?:\d{1,2}[:：]\d{2}|(?:\d+(?:[.．]\d+)?|[一二三四五六七八九十百千万两半]+)\s*(?:小时|分钟|分(?:路程|车程|步行)?(?:钟|[，,。]|$)|公里|千米|米|点半|时(?:许|整)|分鐘|小時|公里|公尺|km\b|min(?:utes?)?\b)|[gdkzc]\d{2,5}\b|已核实|已确认|官方路线|实测|路网测得|已预约|已订票|已购票|支付成功|保证抵达|@@|[<>{}\p{Cc}\u202a-\u202e\u2066-\u2069])""")

/** Optional plain-language directions. They carry no distance, price,
 * timetable, polyline, live status or elapsed duration of their own. */
internal fun String?.asArrivalHint():String?{
    val value=this?.trim()?.takeIf{it.length in 2..180 && safeText(it)} ?: return null
    if(metricOrSchedule.containsMatchIn(value) ||
        value.trimEnd('。','！','!').any{it in "。！？!?"})return null
    return value
}
