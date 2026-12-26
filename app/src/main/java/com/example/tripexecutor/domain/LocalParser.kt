package com.example.tripexecutor.domain

import com.example.tripexecutor.data.Confidence
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.ParsedDay
import com.example.tripexecutor.data.ParsedItem
import com.example.tripexecutor.data.StructuredItinerary
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.inject.Inject

class LocalParser @Inject constructor() {
    private val dayPattern = Regex("^\\s*(?:day\\s*([0-9]+)|第([一二三四五六七八九十0-9]+)天)(?:\\s*[-—:：]?\\s*(.*))?$", RegexOption.IGNORE_CASE)
    private val timePattern = Regex("(?:^|\\s)([01]?\\d|2[0-3])[:：]([0-5]\\d)(?:\\s*[-–—~至]\\s*([01]?\\d|2[0-3])[:：]([0-5]\\d))?")
    private val fuzzyTimePattern = Regex("(上午|早上|中午|下午|傍晚|晚上)")
    private val datePattern = Regex("(20\\d{2})[-/.年](\\d{1,2})[-/.月](\\d{1,2})日?|(?:(\\d{1,2})月(\\d{1,2})日)")
    private val durationPattern = Regex("(?:约|游览|停留)?\\s*(?:(\\d+(?:\\.\\d+)?)\\s*(?:h|小时)|([0-9]+)\\s*(?:min|分钟)|一个半小时)", RegexOption.IGNORE_CASE)
    private val numbered = mapOf("一" to 1, "二" to 2, "三" to 3, "四" to 4, "五" to 5, "六" to 6, "七" to 7, "八" to 8, "九" to 9, "十" to 10)

    fun parse(raw: String): StructuredItinerary {
        require(raw.length <= 100_000) { "文本超过 100,000 字符，请分批导入；原文尚未写入正式行程。" }
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val days = mutableListOf<MutableDay>()
        var current = MutableDay(1)
        days += current
        normalized.lineSequence().forEach { source ->
            val line = source.trim().trimStart('-', '•', '*').trim()
            if (line.isBlank()) return@forEach
            val dayMatch = dayPattern.matchEntire(line)
            if (dayMatch != null) {
                val numberText = dayMatch.groupValues[1].ifBlank { dayMatch.groupValues[2] }
                val number = numberText.toIntOrNull() ?: numbered[numberText] ?: days.size + 1
                if (current.items.isEmpty() && days.size == 1) {
                    current.index = number
                } else {
                    current = MutableDay(number); days += current
                }
                val suffix = dayMatch.groupValues.getOrNull(3).orEmpty()
                current.date = extractDate(suffix) ?: current.date
                current.city = suffix.replace(datePattern, "").trim(' ', '-', '—', ':', '：').ifBlank { null }
                return@forEach
            }
            extractDate(line)?.let { if (line.replace(datePattern, "").isBlank()) { current.date = it; return@forEach } }
            current.items += parseItem(line)
        }
        val usefulDays = days.filter { it.items.isNotEmpty() || it.date != null || it.city != null }
        return StructuredItinerary(days = (if (usefulDays.isEmpty()) listOf(MutableDay(1)) else usefulDays).map {
            ParsedDay(it.index, it.date, it.city, it.items)
        })
    }

    private fun parseItem(line: String): ParsedItem {
        val time = timePattern.find(line)
        val fuzzy = fuzzyTimePattern.find(line)?.value
        val start = time?.let { "%02d:%02d".format(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
            ?: fuzzy?.let(::fuzzyStart)
        val end = time?.takeIf { it.groupValues[3].isNotBlank() }?.let { "%02d:%02d".format(it.groupValues[3].toInt(), it.groupValues[4].toInt()) }
        val duration = durationPattern.find(line)?.let { match ->
            when {
                match.value.contains("一个半") -> 90
                match.groupValues[1].isNotBlank() -> (match.groupValues[1].toDouble() * 60).toInt()
                else -> match.groupValues[2].toIntOrNull()
            }
        } ?: if (start != null && end != null) minutesBetween(start, end) else null
        val label = line.replace(timePattern, " ").replace(fuzzyTimePattern, " ").replace(durationPattern, " ").trim()
        // Station names, pedestrian streets and transport museums are destinations in their own right.
        val venue = Regex("""(?:博物馆|博物院|纪念馆|展览馆|步行街|火车站|高铁站|地铁站|公交站|汽车站|轮渡码头)$""").containsMatchIn(label)
        val scheduled = !venue && (Regex("""高铁|动车|火车|卧铺|硬卧|软卧|飞机|航班|列车|新干线|轮渡|渡轮|客轮|船票|渡船""").containsMatchIn(label) ||
            Regex("""(?<![A-Za-z0-9])[GDCZKTSY][0-9]{1,5}(?![0-9路])""",RegexOption.IGNORE_CASE).containsMatchIn(label))
        val isTransit = scheduled || listOf("→", "->", "前往", "乘").any(line::contains) ||
            (!venue && Regex("""地铁|轻轨|轨道交通|公交|巴士|公共汽车|专线|[0-9]+路(?:车|公交)?$|步行(?!街)|打车|网约车|出租车|骑行|自驾""").containsMatchIn(label))
        val type = when {
            !isTransit && Regex("寄存行李|行李寄存|取包|取行李|预约|核销|取票").containsMatchIn(label) -> ItemType.NOTE
            scheduled -> ItemType.TRANSIT
            isTransit -> ItemType.TRANSPORT
            line.contains("酒店") || line.contains("入住") -> ItemType.HOTEL
            line.contains("午餐") || line.contains("晚餐") || line.contains("早餐") || line.contains("餐厅") -> ItemType.FOOD
            line.contains("购物") || line.contains("商场") -> ItemType.SHOPPING
            line.contains("自由") || label in setOf("休息","午休","小憩","歇脚") -> ItemType.FREE_TIME
            label.endsWith("演出") || label.endsWith("音乐会") || label.endsWith("体验课") -> ItemType.ACTIVITY
            line.contains("缓冲") || line.contains("机动") -> ItemType.BUFFER
            line.startsWith("备注") -> ItemType.NOTE
            else -> ItemType.SIGHTSEEING
        }
        val title = line.replace(timePattern, " ").replace(fuzzyTimePattern, " ").replace(durationPattern, " ")
            .replace(Regex("[（(]\\s*[）)]|(?:游览|停留)"), " ").trim(' ', '-', '—', ':', '：', ',', '，')
            .ifBlank { if (isTransit) "交通" else "待确认地点" }
        val confidence = when { time != null && title != "待确认地点" -> Confidence.HIGH; fuzzy != null || title.length >= 2 -> Confidence.MEDIUM; else -> Confidence.LOW }
        return ParsedItem(title, type, start, end, duration, sourceText = line, confidence = confidence)
    }

    private fun extractDate(value: String): String? {
        val m = datePattern.find(value) ?: return null
        return try {
            val year = m.groupValues[1].toIntOrNull() ?: LocalDate.now().year
            val month = (m.groupValues[2].ifBlank { m.groupValues[4] }).toInt()
            val day = (m.groupValues[3].ifBlank { m.groupValues[5] }).toInt()
            LocalDate.of(year, month, day).format(DateTimeFormatter.ISO_DATE)
        } catch (_: DateTimeParseException) { null } catch (_: IllegalArgumentException) { null }
    }
    private fun fuzzyStart(value: String) = when (value) { "早上" -> "08:00"; "上午" -> "09:00"; "中午" -> "12:00"; "下午" -> "14:00"; "傍晚" -> "18:00"; else -> "19:00" }
    private fun minutesBetween(start: String, end: String): Int { val s = toMinutes(start); var e = toMinutes(end); if (e < s) e += 1440; return e - s }
    private fun toMinutes(value: String) = value.substringBefore(':').toInt() * 60 + value.substringAfter(':').toInt()
    private data class MutableDay(var index: Int, var date: String? = null, var city: String? = null, val items: MutableList<ParsedItem> = mutableListOf())
}
