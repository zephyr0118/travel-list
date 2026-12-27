package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

internal fun ItemEntity.isDepartureOnly()=type==ItemType.BUFFER &&
    (purchased==true || subtype in setOf("rail","flight","ferry") && gate!=null) &&
    fixedLevel==FixedLevel.HARD && startLocalTime!=null

internal fun ItemEntity.needsPin()=isDepartureOnly() ||
    type !in setOf(ItemType.NOTE,ItemType.FREE_TIME,ItemType.BUFFER) &&
    (type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) || boarding!=null || dropoff!=null || title.endsWith("站") || latitude!=null)

internal fun Book.delayChanges(current:ItemEntity,minutes:Int):List<Delta>{
    require(minutes in 1..180 && current==this.current)
    var carry=minutes
    val ops=mutableListOf<Op>()
    val rows=on(current.dayId).dropWhile{it.id!=current.id}.filter{it.status!=ItemStatus.SKIPPED}
    rows.forEachIndexed{i,row->
        if(carry<=0)return@forEachIndexed
        if(i!=0){
            val gap=gapTo(rows[i-1],row) ?: error("时间未定，请告诉 AI 重新安排")
            val approach=plannedApproach(row) ?: error(row.title+" 路程未核实，无法安全顺延")
            carry=(carry-gap+approach+(row.gate ?: 0)+(row.extraMinutes ?: 0)).coerceAtLeast(0).toInt()
            if(carry==0)return@forEachIndexed
        }
        if(i==0 && row.status==ItemStatus.ACTIVE)return@forEachIndexed
        require(!row.protected() && row.actualCostMinor==null && row.fixedLevel==FixedLevel.FLEXIBLE && row.type!=ItemType.TRANSIT){
            row.title+" 前还差 "+carry+" 分钟，已保留原计划"
        }
        val start=row.startLocalTime ?: error("缺少开始时间")
        require(row.durationMinutes!=null && row.editedSteps==null){"请让 AI 重新核算站内步骤"}
        start.plusMinutesSafe(carry+row.durationMinutes)
        ops.add(Op("stop",row.id,mapOf("startLocalTime" to start.plusMinutesSafe(carry))))
    }
    require(ops.isNotEmpty()){"无需顺延后续安排"}
    return propose(ops,true).also{changes->
        val issue=(withChanges(changes).issues()-issues().toSet()).firstOrNull()
        require(issue==null){issue.orEmpty()}
    }
}
