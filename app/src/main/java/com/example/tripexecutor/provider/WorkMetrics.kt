package com.example.tripexecutor.provider

import kotlinx.serialization.Serializable

/** Local reuse is not a gateway HIT. Count what was actually available
 * without inventing a token saving for an unsubmitted request. */
@Serializable data class WorkMetrics(
    val publicFacts:Int=0,val repeated:Int=0,
    val weather:Int=0,val weatherReuse:Int=0,
    val ocrTiles:Int=0,val duplicateTiles:Int=0,val verifiedImports:Int=0
){
    internal operator fun plus(next:WorkMetrics)=WorkMetrics(
        publicFacts+next.publicFacts,repeated+next.repeated,
        weather+next.weather,weatherReuse+next.weatherReuse,
        ocrTiles+next.ocrTiles,duplicateTiles+next.duplicateTiles,verifiedImports+next.verifiedImports
    )
    internal fun summary():String=buildList{
        if(publicFacts>0)add("复用公开资料 $publicFacts 项")
        if(repeated>0)add("同任务复用 $repeated 项")
        if(weather>0)add("新取天气 $weather 次")
        if(weatherReuse>0)add("复用天气 $weatherReuse 项")
        if(ocrTiles>0)add("本机提取文字 $ocrTiles 段")
        if(duplicateTiles>0)add("跳过重复片段 $duplicateTiles 段")
        if(verifiedImports>0)add("复用已核对导入 $verifiedImports 次")
    }.joinToString(" · ")
}

internal fun ForecastResult.metrics()=if(cached)WorkMetrics(weatherReuse=1) else WorkMetrics(weather=1)
