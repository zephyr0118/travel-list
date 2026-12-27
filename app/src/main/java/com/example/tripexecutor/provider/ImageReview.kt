package com.example.tripexecutor.provider

import com.example.tripexecutor.domain.safeText
import java.security.MessageDigest

/** A line and rectangles are short-lived in-memory OCR observations. Only the
 * exact salted-by-session content fingerprint reaches the task notebook. */
internal data class ScanLine(
    val text:String,val confidence:Float,
    val top:Int,val bottom:Int,val left:Int,val right:Int
)
internal data class ScanDecision(
    val text:String,val visualRanges:List<IntRange>,val masks:List<IntRange>,
    val trusted:List<ScanLine> = emptyList(),val agreed:Int=0,
    val packBlankRows:Boolean=false
)

private val confirmVisually=Regex("""[0-9]{1,2}[:：/.-][0-9]{1,2}|[0-9]{3,}|[0-9]\s*[月日时分元号]|[¥￥\u0024€]|班次|车次|航班|检票|预约|入场|闭馆|闭园|截止|身份证|乘车|登机""")
internal fun ScanLine.certain()=confidence in .83f..1f

internal fun canCrossCheck(width:Int,height:Int,lines:List<ScanLine>):Boolean{
    if(lines.size<5 || lines.none{!it.certain()})return false
    val broad=lines.count{it.right-it.left>=width/3 && it.bottom-it.top>=height/150}
    return broad*2>=lines.size && lines.sumOf{it.text.count{ch->ch in '\u3400'..'\u9fff'}}>=48
}

/** A second scale can help locate a line, not certify it. Repeated lines
 * need one-to-one agreement in both position and exact text. */
internal fun corroborated(first:List<ScanLine>,second:List<ScanLine>):Set<ScanLine>{
    fun ScanLine.matches(other:ScanLine):Boolean{
        val h=minOf(bottom,other.bottom)-maxOf(top,other.top)
        val w=minOf(right,other.right)-maxOf(left,other.left)
        return h>0 && w>0 && h*2>=maxOf(bottom-top,other.bottom-other.top) &&
            w*4>=3*maxOf(right-left,other.right-other.left) && text.trim()==other.text.trim()
    }
    return first.filter{a->
        val b=second.singleOrNull{it.matches(a)} ?: return@filter false
        first.singleOrNull{it.matches(b)}==a
    }.toSet()
}

private val identifiers=Regex("""(?i)身份证|证件号|护照号|订单[编号号码]|取票码|验证码|乘车人|旅客姓名|联系人|联系电话|手机号码?|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[a-z]{2,}|(?<!\d)1[3-9][\s\-]?(?:\d[\s\-]?){9}(?!\d)|(?<!\d)\d{17}[\dXx](?!\d)|(?<!\d)\d{14,19}(?!\d)""")
private fun List<IntRange>.coalesce(maxGap:Int):List<IntRange>{
    val merged=mutableListOf<IntRange>()
    for(range in sortedBy{it.first}){
        val previous=merged.lastOrNull()
        if(previous!=null && range.first<=previous.last+maxGap)
            merged[merged.lastIndex]=previous.first..maxOf(previous.last,range.last)
        else merged.add(range)
    }
    return merged
}

/** OCR can remove an image only for a dense, confident Chinese text tile.
 * Photos, maps, foreign scripts and uncertain text remain visual input. */
internal fun reviewScan(width:Int,height:Int,observed:List<ScanLine>,second:List<ScanLine>?=null):ScanDecision {
    require(width>0 && height>0)
    val ranges=observed.filter{it.bottom>it.top && it.right>it.left && it.bottom>0 && it.top<height}
    fun ScanLine.band(pad:Int)=(top-pad).coerceAtLeast(0)..(bottom+pad).coerceAtMost(height-1)
    val private=(ranges+second.orEmpty()).filter{it.bottom>0 && it.top<height &&
        (identifiers.containsMatchIn(it.text) || !safeText(it.text))}
        .map{it.band(7)}.coalesce(2)
    val lines=ranges.filter{line->
        line.text.isNotBlank() && private.none{band->band.first<line.bottom && band.last>=line.top}
    }
    val letters=lines.sumOf{line->line.text.count{!it.isWhitespace()}}
    val han=lines.sumOf{line->line.text.count{it in '\u3400'..'\u9fff'}}
    val area=lines.sumOf{line->(line.bottom-line.top).toLong()*(line.right-line.left)}
    val matched=if(second==null)emptySet() else corroborated(lines,second)
    val uncertain=lines.filter{if(second!=null)it !in matched else !it.certain()}
    val fallback=ScanDecision("",listOf(0 until height),private,agreed=matched.size)
    if(letters<84 || han*3<letters || lines.size<5 ||
        lines.count{it.right-it.left<width/3}*2>lines.size || area.toDouble()/(width.toLong()*height)<.065)return fallback
    // On a dense Chinese page with weak agreement, never substitute text.
    // Pure white or black separator rows can still be removed, retaining
    // native resolution, the original line order and all visible markings.
    if(uncertain.size*3>lines.size)return fallback.copy(packBlankRows=second!=null)
    val actual=lines.filter{it !in uncertain && !confirmVisually.containsMatchIn(it.text)}
    val text=actual.sortedWith(compareBy<ScanLine>{it.top}.thenBy{it.left}).joinToString("\n"){it.text.trim()}
    if(text.isBlank())return fallback.copy(packBlankRows=second!=null)
    // Even identical results can be identically wrong. For any second-pass
    // transcription retain every nonblank row, including lines missed twice.
    if(second!=null)return fallback.copy(text=text)
    val review=uncertain.map{it.band(42)}.coalesce(40)
    if(review.sumOf{it.last-it.first+1}*2>=height)return fallback
    // Large gaps in a text page often hold a map, timetable or diagram.
    val covered=(lines.map{it.band(4)}+private).coalesce(14)
    val gaps=mutableListOf<IntRange>()
    var y=0
    for(r in covered){
        if(r.first-y>=height/5)gaps.add(y until r.first)
        y=r.last+1
    }
    if(height-y>=height/5)gaps.add(y until height)
    val critical=lines.filter{confirmVisually.containsMatchIn(it.text)}.map{it.band(12)}
    return ScanDecision(text,(review+gaps+critical).coalesce(24),private,trusted=actual)
}

/** Preserve ink outside reliable text boxes even when the recognizer missed
 * a complete line. A corroborated but uncertain page has no trusted boxes,
 * so its original lines always accompany the provisional transcript. */
internal fun visualBands(
    width:Int,height:Int,decision:ScanDecision,readRow:(Int,IntArray)->Unit
):List<IntRange>{
    if(decision.text.isBlank() && !decision.packBlankRows)return decision.visualRanges
    val pixels=IntArray(width)
    val rows=mutableListOf<IntRange>()
    for(y in 0 until height){
        readRow(y,pixels)
        val background=pixels.first()
        val plain=background==-1 || background==0xff000000.toInt()
        if(plain && pixels.all{it==background})continue
        val spans=decision.trusted.filter{y in it.top until it.bottom}
        val unseen=!plain || spans.isEmpty() || decision.visualRanges.any{y in it} ||
            pixels.indices.any{x->
                val c=pixels[x]
                c!=background && (spans.none{x in it.left until it.right} ||
                    (c shr 16 and 255)!=(c shr 8 and 255) || (c shr 8 and 255)!=(c and 255))
            }
        if(unseen)rows.add((y-8).coerceAtLeast(0)..(y+8).coerceAtMost(height-1))
    }
    return rows.coalesce(5)
}

/** A byte-identical repeat is reusable only inside one conversation, after
 * the same command and masking choice resulted in a previously checked import. */
internal fun imageProof(session:String,question:String,masked:Boolean,localOcr:Boolean,parts:List<String>):String{
    val md=MessageDigest.getInstance("SHA-256")
    for(value in listOf("v1",session,question,masked.toString(),localOcr.toString())+parts){
        val utf8=value.encodeToByteArray()
        md.update(utf8.size.toString().encodeToByteArray())
        md.update(0.toByte())
        md.update(utf8)
    }
    return md.digest().joinToString(""){"%02x".format(it)}
}

private fun Exchange.reusableImport()=category=="导入" && state=="待确认" && plan!=null &&
    task?.state==PlanningState.FINISHED && task.tripId==null

/** Do not resurrect an older result if a more recent copy was rejected. */
internal fun Conversation.priorImport(proof:String):Exchange?=turns
    .lastOrNull{it.imageProof==proof}?.takeIf{it.reusableImport()}

internal fun Conversation.reusableProofs(question:String)=turns.asReversed().asSequence()
    .filter{it.imageProof!=null}.distinctBy{it.imageProof}
    .filter{it.question==question && it.reusableImport()}.mapNotNull{it.imageProof}.toSet()
