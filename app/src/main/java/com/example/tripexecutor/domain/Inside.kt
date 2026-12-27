package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.LocalTime

/** Local pacing suggestions. Never infer an entrance, opening hour or booked service. */
fun ItemEntity.pacing(day:DayEntity?=null,defaultZoneId:String?=null):List<Beat>{
 val base=clockStart(day,defaultZoneId) ?: return emptyList()
 val n=durationMinutes?.takeIf{it in 6..1440} ?: return emptyList()
 val station=dropoff ?: title
 val actions=when{
  type==ItemType.TRANSIT->listOf("按票面核对车次、车厢和下车站","收好随身证件，确认抵达后的接驳方式","整理物品，注意 $station 的到站广播")
  type==ItemType.HOTEL->listOf("前台核实房型、寄存和退房时间","放好行李，检查证件与随身物品","记下行李领取位置和次日出发入口")
  type==ItemType.TRANSPORT->listOf("核实方向和乘车处","查看到站信息，确认换乘地点","核对下车点，准备下一段步行")
  type==ItemType.FOOD->listOf("到店确认排队时长和最后点单时间","先点招牌菜，按下一站时间控制用餐","结账、取物，确认离店方向")
  type==ItemType.NOTE || type==ItemType.FREE_TIME || type==ItemType.BUFFER->return emptyList()
  Regex("博物|展馆|美术馆").containsMatchIn(title)->listOf("在服务台取导览图，确认寄存和返程方向","从基本陈列选一件代表展品，读年代和用途","挑同主题的另一件展品作比较，时间紧就略过专题展","取包，沿现场出口指示离馆")
  Regex("街|古镇|步行区").containsMatchIn(title)->listOf("在街口记下回程标志，确认步行方向","沿主街看立面与店铺，留意门楣和地方材料","选一条相邻支巷短走，半程后折返","回到约定路口，确认下一段上车点")
  else->listOf("在 $title 入口查看开放区域和返程标志","优先走主游线，按现场导览确认核心看点","沿出口指示返回，核对下一站方向")
 }
 val leave=(n/6).coerceIn(2,12)
 return actions.mapIndexed{i,action->
  val offset=if(i==actions.lastIndex)n-leave else i*(n-leave)/actions.lastIndex
  val time=base.clockAfter(offset.toLong()) ?: return emptyList()
  Beat("pace.$i",time.toString(),action,"本机节奏建议")
 }
}
fun ItemEntity.elapsedStep(time:String,day:DayEntity?=null,defaultZoneId:String?=null):Int?{
 val base=clockStart(day,defaultZoneId) ?:return null
 val t=runCatching{LocalTime.parse(time)}.getOrNull() ?:return null
 return base.elapsedTo(t)?.toInt()
}
