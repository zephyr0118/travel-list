package com.example.tripexecutor.data

import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * A short public citation, not a model-supplied link or a saved reservation.
 * checked and applicableDate are local calendar dates at the service location.
 * expiresAt is the original absolute cache expiry and never advances on reading.
 */
@Serializable data class TravelEvidence(
    val topic:String,
    val fact:String,
    val url:String,
    val checked:String,
    val applicableDate:String?=null,
    val pageTitle:String?=null,
    val basis:String?=null,
    val tentative:Boolean=true,
    val expiresAt:Long?=null,
    val fromPlace:String?=null,
    val toPlace:String?=null
)

private val secretQuery=Regex("""(?i)(?:^|[/?&;#])(?:[\w-]*[_-])?(?:token|secret|key|password|authorization|auth|apikey|signature|sig|session|sessionid|session[_-]?key|cookie|credential)(?:=|/|%3d)""")
private val privateAddress=Regex("""(?i)(?:^|\.)(?:localhost|local|lan|intranet|internal|home\.arpa)$""")
private val nestedTarget=Regex("""(?i)(?:^|[=&;?])\s*(?:(?:https?|file|intent|data|content|javascript):|//)""")
private val concealed=Regex("""(?i)%[0-9a-f]{2}|(?:sk-|along_)[A-Za-z0-9_-]{16}|[\u061c\u200b-\u200f\u202a-\u202e\u2066-\u2069]""")
private val unsafeLabel=Regex("""(?i)(?:javascript|file|data|content|intent|https?|tel|sms):|[\p{Cc}\u202a-\u202e\u2066-\u2069]|ignore (?:all |previous )*instructions|忽略.{0,10}(?:指令|规则)|(?:sk-|along_)[A-Za-z0-9_-]{16}|@@|[<>{}]""")

/** Validate a displayable HTTPS attribution without fetching it or resolving
 * DNS. Never interpret a scheme in a model's free-form text as an action. */
fun publicSourceHost(url:String):String?=runCatching{
    require(url.length in 10..1200 && url.none{it.isWhitespace() || it=='\\'})
    val uri=URI(url)
    require(uri.scheme=="https" && uri.rawUserInfo==null && uri.port==-1)
    val host=requireNotNull(uri.host).lowercase(Locale.ROOT)
    require(host.length<=253 && host.contains('.') && host.substringAfterLast('.').any{it.isLetter()})
    require(host==uri.rawAuthority.lowercase(Locale.ROOT) && !privateAddress.containsMatchIn(host))
    val parts=listOfNotNull(uri.path,uri.query,uri.fragment)
    require(parts.none{s->s.any{it.isISOControl() || it=='\\'} || secretQuery.containsMatchIn(s) ||
        nestedTarget.containsMatchIn(s) || concealed.containsMatchIn(s)})
    host
}.getOrNull()

private fun String.evidenceText(limit:Int)=length in 1..limit && isNotBlank() && !unsafeLabel.containsMatchIn(this)
private fun String.civilDay():LocalDate?=if(length!=10)null else
    runCatching{LocalDate.parse(this)}.getOrNull()?.takeIf{it.year in 1..9999}

/** Structural validity and freshness are separate. Keep an expired source
 * available to its owner, while requiring a fresh check before relying on it. */
fun TravelEvidence.valid():Boolean{
    if(!topic.evidenceText(48) || !fact.evidenceText(1000) || publicSourceHost(url)==null)return false
    if(pageTitle!=null && !pageTitle.evidenceText(240) || basis!=null && !basis.evidenceText(160))return false
    if((fromPlace==null)!=(toPlace==null))return false
    if(fromPlace!=null && !fromPlace.evidenceText(160) || toPlace!=null && !toPlace.evidenceText(160))return false
    val day=checked.civilDay() ?: return false
    if(applicableDate!=null && applicableDate.civilDay()==null)return false
    val expiry=expiresAt ?: return true
    if(expiry<=0)return false
    // Existing public facts are kept up to 90 days. Allow for the local day
    // of observation straddling a UTC date boundary, including UTC+14.
    val earliest=day.atStartOfDay().toInstant(ZoneOffset.ofHours(14)).toEpochMilli()
    val latest=day.plusDays(91).atStartOfDay().toInstant(ZoneOffset.ofHours(-12)).toEpochMilli()
    return expiry in earliest..latest
}

fun TravelEvidence.currentFor(date:String?,now:Long=System.currentTimeMillis()):Boolean {
    val expiry=expiresAt ?: return false
    if(!valid() || now>=expiry || applicableDate!=null && applicableDate!=date)return false
    val latestDay=Instant.ofEpochMilli(now).atOffset(ZoneOffset.ofHours(14)).toLocalDate()
    return LocalDate.parse(checked)<=latestDay
}
