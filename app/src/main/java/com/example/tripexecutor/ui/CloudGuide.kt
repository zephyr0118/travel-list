package com.example.tripexecutor.ui

import com.example.tripexecutor.data.publicSourceHost

private val markedUrl=Regex("""!?\[([^\]\n]{0,300})]\((https?://[^)\s]{1,1200})\)""",RegexOption.IGNORE_CASE)
private val rawUrl=Regex("""https?://[^\s<>()（）。，！？、】\]]+""",RegexOption.IGNORE_CASE)
private val rawPayload=Regex("""^(\{|\[\s*\{|"[A-Za-z_][A-Za-z_0-9]{0,64}"\s*:|[\]},]+\s*$)""")
private val sourceMark=Regex("""\[(\d{1,4})]|[（(]((?:[a-z0-9-]{1,63}\.)+[a-z]{2,24})[)）]""",RegexOption.IGNORE_CASE)
private val headingMark=Regex("""^(#{1,6})\s+(.+)$""")
private val listMark=Regex("""^([-*+•]|\d{1,3}[.、)])\s+(.+)$""")
private val tableMark=Regex("""^:?-{2,}:?$""")
private val divider=Regex("""^(?:-{3,}|_{3,}|\*{3,})$""")
private val inlineBreak=Regex("""<br\s*/?>""",RegexOption.IGNORE_CASE)

/** Preserve useful prose before a tool fragment. A link in generated text
 * can reference an existing sanitized citation only. No WebView or remote
 * images are evaluated while laying out a document. */
internal fun String.safeCloudGuide(sources:List<CloudSource>):String {
    val index=sources.mapIndexed{i,s->s.url to i+1}.toMap()
    var fenced=false
    val output=StringBuilder()
    for(raw in take(160_000).lineSequence()){
        var line=raw.trim()
        if(line.startsWith("\u0060\u0060\u0060")){fenced=!fenced;continue}
        if(fenced || line.startsWith("@@TICKET",ignoreCase=true))continue
        val stop=listOf("@@PLAN","@@PATCH","@@ALONG","@@TICKET").map{line.indexOf(it)}.filter{it>=0}.minOrNull()
        if(stop!=null)line=line.take(stop).trimEnd()
        if(!rawPayload.containsMatchIn(line) && !forbiddenCredential.containsMatchIn(line)){
            line=markedUrl.replace(line){match->
                val label=match.groupValues[1].trim()
                val id=index[match.groupValues[2]]
                if(id==null)label else label+"["+id+"]"
            }
            line=rawUrl.replace(line){link->index[link.value]?.let{"["+it+"]"}.orEmpty()}
            val checked=line.cloudMessage(4096)
            if(checked.isNotEmpty())output.appendLine(checked)
            else if(line.isEmpty() && output.isNotEmpty() && !output.endsWith("\n\n"))output.appendLine()
        }
        if(stop!=null)break
    }
    return output.toString().trim()
}

internal data class GuideRun(val text:String,val strong:Boolean)
internal data class GuideText(val runs:List<GuideRun>,val links:List<Int>){
    val plain=runs.joinToString(""){it.text}
}
internal enum class GuideType{HEADING,PARAGRAPH,LIST,QUOTE,TABLE,LINE}
internal data class GuideBlock(val kind:GuideType,val text:GuideText?=null,
    val level:Int=0,val prefix:String="",val table:List<List<GuideText>> = emptyList()){
    val links=text?.links ?: table.flatMap{row->row.flatMap{it.links}}.distinct()
}

private fun String.tableCells():List<String>{
    if('|' !in this)return emptyList()
    val value=removePrefix("|").removeSuffix("|")
    val cells=mutableListOf<String>()
    val current=StringBuilder()
    var escaped=false
    for(ch in value){
        when{
            escaped->{current.append(ch);escaped=false}
            ch=='\\'->escaped=true
            ch=='|'->{cells.add(current.toString().trim());current.clear()}
            else->current.append(ch)
        }
    }
    cells.add(current.toString().trim())
    return cells.takeIf{it.size>=2}.orEmpty()
}

private fun GuideText.chunked(max:Int):List<GuideText>{
    if(plain.length<=max)return listOf(this)
    val result=mutableListOf<GuideText>()
    val pending=mutableListOf<GuideRun>()
    var length=0
    for(run in runs){
        var rest=run.text
        while(rest.isNotEmpty()){
            var size=minOf(max-length,rest.length)
            if(size<rest.length && rest[size-1].isHighSurrogate())size--
            if(size>0)pending.add(run.copy(text=rest.take(size)))
            rest=rest.drop(size)
            length+=size
            if(rest.isNotEmpty() || length==max){
                result.add(GuideText(pending.toList(),emptyList()))
                pending.clear()
                length=0
            }
        }
    }
    if(pending.isNotEmpty())result.add(GuideText(pending.toList(),links))
    else if(result.isNotEmpty())result[result.lastIndex]=result.last().copy(links=links)
    return result
}

internal fun String.cloudGuide(sources:List<CloudSource>):List<GuideBlock>{
    val lines=lines().map{it.trim()}
    val byHost=sources.indices.groupBy{publicSourceHost(sources[it].url)?.removePrefix("www.")}
    fun rich(text:String):GuideText{
        val refs=linkedSetOf<Int>()
        val plain=sourceMark.replace(text){mark->
            val number=mark.groupValues[1].toIntOrNull()?.minus(1)
            val host=mark.groupValues[2].lowercase().removePrefix("www.")
            when{
                number!=null && number in sources.indices->{refs.add(number);""}
                host.isNotEmpty() && host in byHost->{refs.addAll(byHost[host].orEmpty());""}
                else->mark.value
            }
        }.trim()
        val parts=inlineBreak.replace(plain,"\n").replace("\u0060","").replace("__","**").split("**")
        val runs=parts.mapIndexedNotNull{i,s->s.takeIf{it.isNotEmpty()}?.let{GuideRun(it,i%2==1)}}
        return GuideText(runs,refs.toList())
    }
    val blocks=mutableListOf<GuideBlock>()
    var i=0
    while(i<lines.size){
        val line=lines[i++]
        if(line.isEmpty())continue
        val columns=line.tableCells()
        if(columns.isNotEmpty() && i<lines.size){
            val under=lines[i].tableCells()
            if(under.size==columns.size && under.all(tableMark::matches)){
                i++
                val table=mutableListOf(columns.map(::rich))
                while(i<lines.size){
                    val cells=lines[i].tableCells()
                    if(cells.isEmpty())break
                    i++
                    val aligned=if(cells.size<=columns.size)cells+List(columns.size-cells.size){""}
                        else cells.take(columns.size-1)+cells.drop(columns.size-1).joinToString(" · ")
                    table.add(aligned.map(::rich))
                }
                blocks.add(GuideBlock(GuideType.TABLE,table=table))
                continue
            }
        }
        val heading=headingMark.matchEntire(line)
        val bullet=listMark.matchEntire(line)
        when{
            divider.matches(line)->blocks.add(GuideBlock(GuideType.LINE))
            heading!=null->blocks.add(GuideBlock(GuideType.HEADING,rich(heading.groupValues[2]),heading.groupValues[1].length))
            bullet!=null->{
                val prefix=bullet.groupValues[1].let{if(it.length==1)"•" else it}
                blocks.add(GuideBlock(GuideType.LIST,rich(bullet.groupValues[2]),prefix=prefix))
            }
            line.startsWith('>')->blocks.add(GuideBlock(GuideType.QUOTE,rich(line.trimStart('>',' '))))
            else->rich(line).chunked(1200).forEach{blocks.add(GuideBlock(GuideType.PARAGRAPH,it))}
        }
    }
    return blocks
}
