package com.example.tripexecutor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.domain.Book
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable internal fun PlanHistory(vm:MainViewModel,b:Book) {
    val stamps by remember(b.trip.id){vm.db.dao().planVersions(b.trip.id)}.collectAsState(emptyList())
    val latest=stamps.maxOfOrNull{it.seq}
    val clock=remember{DateTimeFormatter.ofPattern("M月d日 HH:mm").withZone(ZoneId.systemDefault())}
    LazyColumn(Modifier.fillMaxSize().testTag("plan:history"),contentPadding=PaddingValues(20.dp)) {
        item {
            Head("回到之前的安排",22)
            Gap(7)
            Caption("点开先看差异。只恢复后续安排，打卡、照片和实付都会保留。")
            Gap(15)
            if(stamps.isEmpty())Caption("开始跟走或第一次调整行程后，计划会保存在这里。")
        }
        items(stamps,key={it.seq}){entry->
            val time=clock.format(Instant.ofEpochMilli(entry.createdAt))
            val action={vm.previewVersion(b,entry.seq);Unit}
            if(entry.departure) {
                AiFrame(open=action) {
                    Head(entry.label,17)
                    Gap(6)
                    Caption("$time · 一直保留在本机")
                }
                Gap(16)
                AiSection("最近的调整")
            }else Menu(entry.label,if(entry.seq==latest)"$time · 最新" else time,Icons.Rounded.History,action)
        }
        if(stamps.isNotEmpty())item{
            Gap(20)
            Caption("本机保留出发时计划和最近 25 版。恢复后仍可撤销，不会操作外部订单。")
        }
    }
}
