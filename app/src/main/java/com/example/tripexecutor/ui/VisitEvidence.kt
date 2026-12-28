package com.example.tripexecutor.ui

import com.example.tripexecutor.data.isVisitText
import com.example.tripexecutor.data.publicSourceHost
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.distanceTo
import kotlinx.serialization.json.JsonObject

/** Display only. No marker on a site plan can move a visit, serve as a
 * station endpoint, or turn a piece of itinerary prose into a position. */
internal data class VisitPin(
    val name: String, val geo: GeoPoint, val role: String = "SIGHT",
    val source: String = "", val url: String? = null,
)

internal val gatePins = setOf("ENTRANCE", "EXIT", "GATE", "VISITOR")
internal val facilityPins = setOf("WC", "REST", "WATER", "HELP")

private fun CloudWaypoint.accessPin(field: String): VisitPin? {
    val row = visit ?: return null
    val ref = row[field + "Point"] as? JsonObject ?: return null
    val role = ref.cloudString("role")?.takeIf { it in gatePins } ?: return null
    if (field == "entry" && role == "EXIT") return null
    if (role == "VISITOR" && !meeting(field == "exit")) return null
    val name = ref.cloudString("name")?.takeIf { it.isVisitText(100) } ?: return null
    val place = ref.pointGeo()?.takeIf { it.distanceTo(point) <= 4800 } ?: return null
    val owner = source.cloudString("id") ?: return null
    val origin = ref.cloudString("source")?.takeIf { it.isVisitText(140) } ?: return null
    val url = ref.cloudString("url")?.takeIf { publicSourceHost(it) != null } ?: return null
    if (!ref.cloudString("city").sameReceiptArea(source.cloudString("city"))) return null
    val country = ref.cloudString("country")
    if (!country.isNullOrBlank() && !source.cloudString("country").isNullOrBlank() &&
        !country.equals(source.cloudString("country"),true)) return null
    // Providers have different parent identifiers. Accept a cross-index gate
    // only when its full printed name agrees with the requested point.
    val selected = row.cloudString(field + "Name") ?: return null
    fun String.gateName() = filter { it.isLetterOrDigit() }
    if (ref.cloudString("parentId") != owner && (ref.cloudString("provider").isNullOrBlank() ||
        ref.cloudString("provider") == source.cloudString("provider") || name.gateName() != selected.gateName() ||
        name.gateName().length < 4)) return null
    return VisitPin(name,place,role,origin,url)
}

internal fun CloudWaypoint.visitWalk(inside: JsonObject?, published: Boolean): CloudWalk? {
    val owner = source.cloudString("id") ?: return null
    val gates = listOfNotNull(accessPin("entry"),accessPin("exit")).distinctBy { it.geo }
    val checked = inside?.insideWalk()?.takeIf { value ->
        value.nodes.all { it.distanceTo(point) < 50_000 } &&
            inside.cloudList("nodes").all { node ->
                val ref = node as? JsonObject ?: return@all false
                ref.cloudString("parentId")?.let { it == owner } != false
            }
    }
    val walk = checked?.takeIf { !published || it.measured }
    val facilities=inside?.takeIf { checked!=null || it.cloudList("nodes").isEmpty() }
    val extras = facilities?.cloudList("facilities").orEmpty().take(12).mapNotNull {
        val ref = it as? JsonObject ?: return@mapNotNull null
        if (ref.cloudString("parentId") != owner) return@mapNotNull null
        if (ref.cloudString("city")!=null &&
            !ref.cloudString("city").sameReceiptArea(source.cloudString("city"))) return@mapNotNull null
        val name = ref.cloudString("name")?.takeIf { label -> label.isVisitText(65) } ?: return@mapNotNull null
        val geo = ref.pointGeo()?.takeIf { p -> p.distanceTo(point) < 10_000 } ?: return@mapNotNull null
        val role = ref.cloudString("role")?.takeIf { kind -> kind in facilityPins } ?: return@mapNotNull null
        VisitPin(name,geo,role,ref.cloudString("source")?.cloudMessage(140).orEmpty(),
            ref.cloudString("url")?.takeIf { url -> publicSourceHost(url) != null })
    }.distinctBy { it.geo }
    if (walk != null) return walk.copy(access=gates.filter { it.geo !in walk.nodes }, amenities=extras)
    if (gates.isEmpty() && extras.isEmpty()) return null
    return CloudWalk(gates.map { it.name },gates.map { it.geo },List((gates.size-1).coerceAtLeast(0)) { null },
        "",gates.map { it.source }.distinct().joinToString(" · "),roles=gates.map { it.role },amenities=extras)
}
