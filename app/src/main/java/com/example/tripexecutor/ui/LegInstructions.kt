package com.example.tripexecutor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.domain.ApproachEvidence
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.domain.approachEvidence
import com.example.tripexecutor.domain.shortMinutes
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable internal fun rememberReceiptExpired(until:Long):Boolean = key(until){
    val expired by produceState(System.currentTimeMillis()>=until){
        val wait=until-System.currentTimeMillis()
        if(wait>0)delay(wait)
        value=true
    }
    expired
}

/** A visible ticket or guide must retire the estimate even if the user
 * never leaves this screen. No lookup or database write is triggered. */
@Composable internal fun Book.currentApproach(from:ItemEntity?,to:ItemEntity):ApproachEvidence? {
    val evidence=approachEvidence(from,to) ?: return null
    val until=evidence.proof?.validUntil
    return if(until!=null && rememberReceiptExpired(until))null else evidence
}

@Composable internal fun TaxiCaption(estimate:TaxiReference,zone:String?) {
    val fare=estimate.note ?: return
    val expired=rememberReceiptExpired(estimate.validUntil)
    if(expired){
        Caption("上次的出租车报价已过期，请重新核对。")
        return
    }
    if(System.currentTimeMillis()<estimate.checkedAt)return
    val stamp=Instant.ofEpochMilli(estimate.checkedAt).atZone(zone?.let{ZoneId.of(it)} ?: ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MM.dd HH:mm"))
    Caption("出租车预估  "+fare+"，费用以实际计价为准。",Ink)
    Caption("报价来源  "+estimate.source+" · "+stamp+if(zone!=null)" 当地时间查询" else " 查询")
}

/** The selected public transport row uses the same inset separator
 * and walk / board sequence as the station-to-station mode picker. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun TransitChoice(
    modifier:Modifier, leg:CloudApproach, compact:Boolean, querying:Boolean, room:Long?
) {
    val proof=leg.proof ?: return
    val expired=rememberReceiptExpired(proof.validUntil)
    val total=shortMinutes(leg.line.durationMinutes.toLong())
    val distance=legDistanceText(leg.line.distanceMeters).replace(" ","")
    val fare=proof.fareText?.takeIf{leg.line.checkedAt<=System.currentTimeMillis()}
    val path=proof.parts
    val summary=remember(path){
        if(path.size<=5)path else path.take(2)+listOf(null)+path.takeLast(2)
    }
    Column(modifier.padding(horizontal=if(compact)12.dp else 20.dp)){
        Row(Modifier.fillMaxWidth().heightIn(min=60.dp),verticalAlignment=Alignment.CenterVertically){
            Icon(legIcon("公交"),null,Modifier.size(21.dp),coal)
            Space(10)
            Text("公共交通",Modifier.weight(1f),color=coal,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
            Space(4)
            if(querying || expired)Text(if(querying)"查询中" else "已过期",color=Sub,fontSize=12.sp)
        }
        val rule=muted.copy(alpha=.38f)
        Canvas(Modifier.fillMaxWidth().height(1.dp)){
            drawLine(rule,Offset.Zero,Offset(size.width,0f),1.dp.toPx(),
                pathEffect=PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),3.dp.toPx())))
        }
        Column(Modifier.fillMaxWidth().testTag("leg:transit-summary").padding(top=13.dp,bottom=18.dp)){
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp),
                verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(total,color=coal,style=numberStyle,fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.Bold)
                if(fare!=null && !expired)Text(fare.replace(" ",""),color=coal,style=numberStyle,
                    fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.Bold)
                Text(distance+" · "+proof.transferText,color=Sub,fontSize=12.sp,lineHeight=22.sp)
            }
            Gap(7)
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp),
                verticalArrangement=Arrangement.spacedBy(5.dp)){
                summary.forEachIndexed{index,part->
                    Row(verticalAlignment=Alignment.CenterVertically){
                        if(index>0){
                            Text("›",color=muted,fontSize=13.sp,lineHeight=18.sp)
                            Space(4)
                        }
                        if(part==null)Text("…",color=Sub,fontSize=13.sp) else{
                            val walk=part.mode=="walk"
                            Icon(legIcon(if(walk)"步行" else "公交"),null,Modifier.size(15.dp),Sub)
                            Space(3)
                            Text(if(walk)"步行" else part.vehicleName,Modifier.widthIn(max=160.dp),color=Sub,
                                fontSize=12.sp,lineHeight=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if(expired && fare!=null)Caption("历史票价参考  "+fare+"，已过期")
            if(room!=null && room<=0L)Caption(if(room<0L)"还差 "+shortMinutes(-room) else "没有余量",C.error)
        }
    }
}

/** Travel times are provider totals. Individual rides and walks are for
 * following the route and must never be added back to the total. */
@Composable internal fun LegInstructions(leg:CloudApproach) {
    val proof=leg.proof ?: return
    val expired=rememberReceiptExpired(proof.validUntil)
    val zone=ZoneId.of(proof.zone)
    val checked=Instant.ofEpochMilli(leg.line.checkedAt).atZone(zone)
        .format(DateTimeFormatter.ofPattern("MM.dd HH:mm"))
    val clock=DateTimeFormatter.ofPattern("HH:mm")
    val transit=proof.parts.isNotEmpty()
    Column(Modifier.fillMaxWidth().testTag("leg:proof")){
        proof.meetingNote?.let{Caption(it,journeyBlue)}
        if(proof.night)Caption("夜间班次待核对，先确认首末班再出发。",C.error)
        val limit=proof.latest.takeIf{leg.frontage.isEmpty() && !expired}
        if(proof.deadline && limit!=null){
            Gap(4)
            val day=when{
                proof.departure==null || proof.departure.toLocalDate()==limit.toLocalDate()->""
                else->limit.format(DateTimeFormatter.ofPattern("MM.dd "))
            }
            Head("原计划最晚出发  "+day+limit.format(clock),16,journeyBlue)
            val buffer=listOfNotNull(
                proof.reserve.takeIf{it>0}?.let{"到站另留 $it 分钟"},
                proof.safety.takeIf{it>0}?.let{"路上另留 $it 分钟"}
            )
            if(buffer.isNotEmpty())Caption(buffer.joinToString(" · "))
            if(proof.safety==0)Caption("按路网倒推的极限时间，请提前出发。")
        }
        if(transit){
            Gap(7)
            Head(listOfNotNull(proof.transferText,
                proof.walking?.let{"共步行 "+legDistanceText(it)}).joinToString("  ·  "),16)
            proof.fareText?.takeIf{leg.line.checkedAt<=System.currentTimeMillis()}?.let{
                Caption(if(expired)"历史票价参考  "+it+"，已过期，请重新核对。" else "全程票价参考  "+it+"，以实际乘车计价为准。")
            }
            for((index,part) in proof.parts.withIndex()){
                val walk=part.mode=="walk"
                Row(Modifier.fillMaxWidth().padding(vertical=7.dp).testTag("leg:step-"+index),
                    verticalAlignment=Alignment.Top){
                    Icon(legIcon(if(walk)"步行" else "公交"),null,
                        Modifier.padding(top=2.dp).size(17.dp),tint=if(walk)Sub else journeyBlue)
                    Space(10)
                    val duration=part.seconds?.let{"约 "+((it+59)/60)+" 分钟"}
                    Column(Modifier.weight(1f)){
                        if(walk){
                            val next=proof.parts.getOrNull(index+1)?.on
                            Caption(listOfNotNull("步行 "+legDistanceText(requireNotNull(part.metres)),duration).joinToString(" · "),Ink)
                            if(next!=null || index==proof.parts.lastIndex)Caption("到 "+(next ?: proof.destinationLabel))
                        }else{
                            Text(listOfNotNull(part.vehicleName,part.direction?.let{"往 $it"}).joinToString("  ·  "),
                                fontSize=15.sp,lineHeight=22.sp,fontWeight=FontWeight.SemiBold,color=Ink)
                            Caption("上车 "+(part.on ?: "站点待核")+"  →  下车 "+(part.off ?: "站点待核"),Ink)
                            val ride=listOfNotNull(part.stops?.let{"$it 站"},duration,part.metres?.let{legDistanceText(it)})
                            if(ride.isNotEmpty())Caption(ride.joinToString(" · "))
                            val gates=listOfNotNull(part.entrance?.let{"进站 $it"},part.exit?.let{"出站 $it"})
                            if(gates.isNotEmpty())Caption(gates.joinToString(" · "))
                            val service=listOfNotNull(part.first?.let{"首班 $it"},part.last?.let{"末班 $it"})
                            if(service.isNotEmpty())Caption("上车站参考  "+service.joinToString(" · "))
                        }
                    }
                }
                if(index<proof.parts.lastIndex)Line()
            }
            Caption(if(proof.dated)"已按计划出发时间筛选，含接驳步行。当天请核实班次和站口。"
                else "总耗时含接驳步行。换乘按查询时的方案，出发当天请确认班次和站口。")
        }else if(leg.key.mode=="公交"){
            Caption("地图只提供了公共交通总耗时，线路、上下车站和候车时间请在出发前核对。")
        }else if(leg.key.mode=="打车"){
            Caption(if(proof.carTime)"按驾车路网估算车上时间，不含等车。" else "出租车参考车程，不含叫车、等候和走到上车点的时间。")
            proof.taxi?.let{TaxiCaption(it,proof.zone)}
        }else {
            Caption(if(leg.key.mode=="驾车")"按查询时路况估算，停车另计。" else "按路网估算，停留和排队另计。")
        }
        leg.limit?.let{Caption(it,journeyBlue)}
        if(leg.advice!=null && leg.frontage.isEmpty() && !expired)Caption(leg.advice,journeyBlue)
        if(proof.partial)Caption("部分路段无完整轨迹，地图仅显示已核对的部分。")
        Gap(3)
        Caption(leg.line.source+" · "+checked+" 当地时间查询"+if(expired)" · 已过期，出发前请复核" else "")
    }
}
