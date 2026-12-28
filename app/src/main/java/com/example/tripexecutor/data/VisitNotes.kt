package com.example.tripexecutor.data

import com.example.tripexecutor.domain.safeText
import kotlinx.serialization.Serializable

/**
 * Text for one visit, independent of ticket/arrival fields and the user's
 * timed steps. Only authenticated draft decoding may add this to a ParsedItem.
 * A backup may restore text, never a pin or an instruction to call a provider.
 */
@Serializable
data class VisitTip(val name: String, val tip: String) {
    internal fun valid() = name.isVisitText(48) && tip.isVisitText(120) && name != tip &&
        !absolute.containsMatchIn(name) && !absolute.containsMatchIn(tip)
}

private val absolute = Regex("""\d{1,2}[:：]\d{2}|-?\d{1,3}\.\d{4,}\s*[,，/ ]\s*-?\d{1,3}\.\d{4,}""")
private val unsafeVisit = Regex("""[\p{Cc}\u202a-\u202e\u2066-\u2069]|@@(?:ALONG|PLAN|PATCH)|function_call|tool_calls|(?i:Bearer )""")
internal fun String.isVisitText(limit: Int) =
    length in 1..limit && isNotBlank() && trim() == this && !unsafeVisit.containsMatchIn(this) && safeText(this)

@Serializable
data class VisitNotes(
    val station: String,
    val city: String?,
    val address: String?,
    val enter: String? = null,
    val leave: String? = null,
    val tips: List<VisitTip> = emptyList(),
    val enterReference:Boolean = false,
    val leaveReference:Boolean = false,
) {
    internal fun valid() = station.isVisitText(180) && city?.isVisitText(80) != false &&
        address?.isVisitText(360) != false && enter?.isVisitText(120) != false && leave?.isVisitText(120) != false &&
        (tips.isNotEmpty() || enter != null || leave != null) &&
        (tips.isEmpty() || tips.size in 2..8 && tips.all { it.valid() } &&
            tips.zipWithNext().none { (a,b) -> a.name == b.name })

    internal fun matches(title: String, town: String?, location: String?, type: ItemType) =
        (type == ItemType.SIGHTSEEING || type == ItemType.ACTIVITY) &&
            station == title && city == town && address == location && valid()
}

internal fun ItemEntity.visitNotes(): VisitNotes? {
    if (travelEvidence?.contains("\"onSite\"") != true) return null
    val proof = stationSources() ?: return null
    return proof.onSite?.takeUnless { proof.edited || unconfirmedCloudPlace() || cloudApproximateAnchor() }
        ?.takeIf { it.matches(routeTitle(), city, address, type) }
}
