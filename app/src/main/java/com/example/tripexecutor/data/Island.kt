package com.example.tripexecutor.data

import androidx.room.withTransaction
import java.time.*
import java.util.UUID

internal fun islandPreview(count:Int=3):Triple<TripEntity,List<DayEntity>,List<ItemEntity>> {
    val days=mutableListOf<DayEntity>()
    val items=mutableListOf<ItemEntity>()
    fun id()=UUID.randomUUID().toString()
    val trip=id()
    val now=Instant.now().toString()
    val start=LocalDate.now(ZoneId.of("Asia/Shanghai"))
    val city=listOf("白沙湾","东港","老城")
    val names=listOf("海堤看日出","早市 · 鱼汤粉","旧码头渡船","灯塔下的栈道","小巷咖啡","岛北接驳车","前台集合","椰林骑行","骑楼南街 · 阿禾海鲜小馆","避雨 · 手作展","白沙湾国际客运枢纽东广场 3 号入口","滨海老街","行李寄存","码头换乘","小吃街","海边散步","宵夜","海风旅店")
    val times=listOf("06:00","06:45","07:45","08:30","09:15","10:15","11:00","11:50","12:45","13:35","15:00","15:55","16:30","17:30","18:25","19:15","20:00","21:00")
    val plan=(TripEntity(trip,if(count==3) "沿海到东港" else "环线 $count 天",TripStatus.DRAFT,start.toString(),start.plusDays(count-1L).toString(),"Asia/Shanghai",cities=city.joinToString(" → "),createdAt=now,updatedAt=now,people=3,pace="特种兵",theme="虚构演练",preferences="长辈同行 · 少折返"))
    repeat(count) { n ->
        val d=id()
        days.add(DayEntity(d,trip,n+1,start.plusDays(n.toLong()).toString(),listOf("追日出","渡海去东港","骑楼与早餐")[n%3],city[n%3],sortOrder=(n+1)*1000))
        items.addAll(names.mapIndexed { i,label ->
            val ticket=i in listOf(2,10) || n==1 && i==13
            val type=when {
                ticket -> ItemType.TRANSIT
                i==17 -> ItemType.HOTEL
                i in listOf(1,4,8,14,16) -> ItemType.FOOD
                else -> ItemType.ACTIVITY
            }
            val title=when {
                i==6 && n==1 -> "酒店前台集合"
                i==6 -> "大厅集合"
                i==17 && n==2 -> "老城公馆"
                i==8 && n!=1 -> if(n==0) "渔市午餐" else "古巷茶楼"
                i==10 && n!=1 -> if(n==0) "西港快船" else "老城返程车"
                else -> label
            }
            ItemEntity(id(),trip,d,PoolState.SCHEDULED,type,title,city=city[n%3],startLocalTime=if(n==2 && i==7) "11:20" else if(n==2 && i==8) "12:50" else times[i], durationMinutes=if(i==9) 30 else if(n==2 && i==6) 15 else 35,
                priority=if(i in listOf(3,7,9,15)) Priority.OPTIONAL else Priority.PREFER,
                fixedLevel=if(ticket || i==17) FixedLevel.HARD else FixedLevel.FLEXIBLE,
                purchased=if(ticket) n!=2 else null,service=if(ticket) "示例 ${n+1}0$i" else null,
                gate=if(ticket) 15 else null,approach=if(ticket) if(i==10) 35 else 5 else null,
                boarding=if(ticket) if(i==10) "客运东广场 3 号门" else "码头北口" else null,
                dropoff=if(ticket) "南口换乘" else null,nights=if(i==17) 1 else null,
                section=when(i){0->"清晨 · 海岸";6->"午间 · 街巷";10->"下午 · 转车";14->"入夜 · 慢走";else->null},
                latitude=19.2+i*.005, longitude=110.4+0.04*kotlin.math.sin(i*.68),datum="示意",
                notes=if(i==10) "走东侧连廊，别折返正门。先取行李，再进站。" else "虚构地点与时刻，仅供演练",
                expectedCostMinor=if(ticket) 4200 else null,actualCostMinor=if(ticket && n!=2) 3900 else null,
                sortOrder=(i+1)*1000,createdAt=now,updatedAt=now)
        })
    }
    return Triple(plan,days,items)
}
suspend fun AppDatabase.island(count:Int=3):String = saveSample(islandPreview(count))
internal suspend fun AppDatabase.saveSample(sample:Triple<TripEntity,List<DayEntity>,List<ItemEntity>>) = withTransaction {
    val (trip,days,items)=sample
    require(dao().getTrip(trip.id)==null)
    dao().upsertTrip(trip)
    dao().upsertDays(days)
    dao().upsertItems(items)
    trip.id
}
