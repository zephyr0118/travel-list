package com.example.tripexecutor.data

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

// Offline snapshots of the original three Astra drafts. No simulated progress or purchases.
internal data class StarterStop(val time:String, val title:String, val type:ItemType, val notes:String)
internal data class StarterJourney(
    val name:String, val cities:List<String>, val titles:List<String>,
    val indoors:String, val stops:List<StarterStop>
)
internal val starterJourneys by lazy { listOf(
    StarterJourney("海南特种兵两日游",listOf("海口、万宁","万宁"),listOf("骑楼早茶与钟楼","石梅湾与神州半岛"),"椰雕体验馆",listOf(
        StarterStop("07:00","水巷口",ItemType.FOOD,"品尝海南辣汤饭，步行前往骑楼老街"),
        StarterStop("10:00","海口骑楼老街",ItemType.SIGHTSEEING,"漫步南洋骑楼建筑群，随后自由午餐"),
        StarterStop("13:00","海口钟楼",ItemType.SIGHTSEEING,"随后经海口东站乘动车赴万宁，班次待核实"),
        StarterStop("19:00","海南石梅湾艾美度假酒店",ItemType.HOTEL,"拟打车抵达，办理入住并过夜，尚未预订"),
        StarterStop("07:00","石梅湾沙滩",ItemType.SIGHTSEEING,"清晨看海拍照，随后返回酒店早餐退房"),
        StarterStop("10:00","石梅湾凤凰九里书屋",ItemType.SIGHTSEEING,"临海阅读拍照，午餐后打车前往神州半岛"),
        StarterStop("13:00","神州半岛滨海步道",ItemType.ACTIVITY,"户外沿海散步，注意防晒，预留进站时间"),
        StarterStop("19:00","万宁站",ItemType.TRANSIT,"拟乘动车返海口东，未购票，班次及车程待核实"),
    )),
    StarterJourney("福建特种兵两日游",listOf("泉州","厦门"),listOf("西街小吃与开元寺","沙坡尾看海"),"闽南木偶剧场",listOf(
        StarterStop("07:00","泉州西街",ItemType.SIGHTSEEING,"早到避开人流，步行衔接待核实"),
        StarterStop("10:00","西街传统小吃",ItemType.FOOD,"店铺营业时间和排队情况待核实"),
        StarterStop("13:00","开元寺",ItemType.SIGHTSEEING,"由西街步行前往，开放安排待核实"),
        StarterStop("19:00","泉州西街附近酒店",ItemType.HOTEL,"仅作住宿草案，房态和价格待核实"),
        StarterStop("07:00","泉州至厦门",ItemType.TRANSPORT,"动车班次未购票，车程和站点待核实"),
        StarterStop("10:00","沙坡尾艺术西区",ItemType.SIGHTSEEING,"抵达后步行游览，开放情况待核实"),
        StarterStop("13:00","沙坡尾海边步道",ItemType.ACTIVITY,"安排户外散步，天气和步行路线待核实"),
        StarterStop("19:00","厦门北站",ItemType.TRANSIT,"返程动车未购票，班次和检票时间待核实"),
    )),
    StarterJourney("太原特种兵两日游",listOf("太原","太原"),listOf("晋祠与古县城","刀削面与城郊散步"),"晋商博物馆",listOf(
        StarterStop("07:00","晋祠",ItemType.SIGHTSEEING,"虚构安排；开放时间待核实"),
        StarterStop("10:00","晋祠周边刀削面",ItemType.FOOD,"虚构餐饮点；预留市内交通"),
        StarterStop("13:00","太原古县城",ItemType.SIGHTSEEING,"虚构安排；预留前往交通"),
        StarterStop("19:00","太原市区酒店",ItemType.HOTEL,"住宿草案；未预订，位置待定"),
        StarterStop("07:00","古县城周边刀削面",ItemType.FOOD,"虚构餐饮点；预留市内交通"),
        StarterStop("10:00","晋祠周边游览",ItemType.SIGHTSEEING,"虚构安排；预留前往交通"),
        StarterStop("13:00","户外散步",ItemType.ACTIVITY,"虚构安排；地点可按天气调整"),
        StarterStop("19:00","太原站返程动车",ItemType.TRANSIT,"未购票；班次与接驳待核实"),
    )),
 ) }

internal fun StarterJourney.rows(now:Instant):Triple<TripEntity,List<DayEntity>,List<ItemEntity>> {
    fun id()=UUID.randomUUID().toString()
    val start=LocalDate.of(2027,1,9)
    val stamp=now.toString()
    val trip=TripEntity(id(),name,TripStatus.DRAFT,start.toString(),start.plusDays(1).toString(),
        "Asia/Shanghai",cities=cities.flatMap { it.split("、") }.distinct().joinToString(" → "),
        pace="特种兵",theme="虚构演练",preferences="Astra 示例 · 出发前核实开放时间与车次",
        createdAt=stamp,updatedAt=stamp)
    val days=titles.mapIndexed { i,label ->
        DayEntity(id(),trip.id,i+1,start.plusDays(i.toLong()).toString(),label,cities[i],sortOrder=(i+1)*1000)
    }
    val items=stops.mapIndexed { i,s ->
        val train=s.type==ItemType.TRANSIT
        val city=cities[i/4].split("、")
        ItemEntity(id(),trip.id,days[i/4].id,PoolState.SCHEDULED,s.type,s.title,
            city=if(i==3) city.last() else city.first(),startLocalTime=s.time,durationMinutes=50,
            fixedLevel=if(train) FixedLevel.HARD else FixedLevel.FLEXIBLE,
            purchased=if(train) false else null,service=if(train) "返程动车 · 示例" else null,
            approach=if(train) 35 else null,gate=if(train) 15 else null,
            nights=if(s.type==ItemType.HOTEL) 1 else null,
            notes=s.notes+if(train) "。示例接驳 35 分钟、提前 15 分钟进站，实际请核实。" else "",
            sourceType="Astra 示例",sourceText=s.notes,sortOrder=(i+1)*1000,createdAt=stamp,updatedAt=stamp)
    }
    return Triple(trip,days,items)
}

