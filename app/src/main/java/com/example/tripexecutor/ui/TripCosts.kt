package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*

/** Every payment belongs to a specific stop. Never change the currency or mark a ticket purchased here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun CostActions(vm:MainViewModel,b:Book) {
    val t=b.trip
    var action by rememberSaveable(t.id){mutableStateOf("")}
    var stop by rememberSaveable(t.id){mutableStateOf<String?>(null)}
    var query by rememberSaveable(t.id){mutableStateOf("")}
    fun dismiss(){action="";stop=null;query=""}
    Gap(10)
    Strip {
        if(b.items.isNotEmpty()){
            Action("记实付",Icons.Rounded.Add,filled=true){action="payment"}
        }
        Action(if(t.budgetMinor==null)"设预算" else "改预算",Icons.Rounded.AccountBalanceWallet,
            filled=b.items.isEmpty()){action="budget"}
    }
    if(action.isEmpty())return
    val budget=action=="budget"
    val selected=b.stop(stop)
    ModalBottomSheet(onDismissRequest={dismiss()},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
        containerColor=C.surface) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal=20.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Head(if(budget)"旅行预算" else if(stop==null)"这笔钱花在哪一站？" else "记录实付",21)}
                IconButton(onClick={dismiss()}){Icon(Icons.Rounded.Close,"关闭记账")}
            }
            if(!budget && stop==null){
                val rows=remember(b,query){
                    val text=query.trim()
                    (b.route + b.on(null)).distinctBy{it.id}.filter{
                        text.isEmpty() || listOfNotNull(it.title,it.city,it.service,it.payer).any{v->v.contains(text,true)}
                    }
                }
                Field(query,"找站点或车次"){query=it}
                Gap()
                if(rows.isEmpty()) Caption("没有找到，换个关键词试试")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max=425.dp).testTag("cost-stops"),
                    contentPadding=PaddingValues(bottom=20.dp)) {
                    items(rows,key={it.id}) { item->
                        val d=b.day(item.dayId)
                        val unit=item.currency ?: t.baseCurrency
                        val day=d?.let{"第 ${it.dayIndex} 天"} ?: "待安排"
                        Row(Modifier.fillMaxWidth().clickable(role=Role.Button){stop=item.id}
                            .heightIn(min=68.dp).padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)){
                                Caption(listOfNotNull(day,item.startLocalTime,item.city).joinToString("  ·  "),Blue)
                                Head(item.title,16)
                                item.actualCostMinor?.let{Caption("已记实付  ${moneyAmount(it,unit)} $unit")}
                                    ?: item.expectedCostMinor?.let{Caption("预计  ${moneyAmount(it,unit)} $unit")}
                            }
                            Icon(Icons.Rounded.ChevronRight,null,tint=Sub)
                        }
                        Line()
                    }
                }
                Gap()
                return@Column
            }
            if(!budget && selected==null){
                Caption("这站刚刚有变化，请重新选择。")
                Action("重选站点"){stop=null}
                return@Column
            }
            val unit=if(budget)t.baseCurrency else selected?.currency ?: t.baseCurrency
            val old=if(budget)t.budgetMinor else selected?.actualCostMinor
            val source=rememberSaveable(action,stop){old?.toString().orEmpty()}
            val originalUnit=rememberSaveable(action,stop){unit}
            val changed=source!=old?.toString().orEmpty() || originalUnit!=unit
            var input by rememberSaveable(action,stop){mutableStateOf(old?.let{moneyAmount(it,unit)}.orEmpty())}
            val minor=moneyMinor(input.trim(),unit)?.takeIf{it in 0L..1_000_000_000_000L}
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if(budget) Caption(t.name) else selected?.let{row->
                    Menu(row.title,listOfNotNull(b.day(row.dayId)?.let{dayLabel(it)},row.startLocalTime,
                        "重选站点").joinToString("  ·  "),Icons.Rounded.Place){stop=null}
                }
                Gap()
                Field(input,if(budget)"预算金额（$unit）" else "本站实付合计（$unit）",numeric=true){input=it}
                Gap(8)
                when{
                    changed->Caption("原金额或币种有变，请关闭后重开核对。",C.error)
                    input.isNotBlank() && minor==null->Caption("请核对金额与 $unit 的小数位。",C.error)
                    old!=null->Caption("当前 ${moneyAmount(old,unit)} $unit，确认后替换这笔金额。")
                    budget->Caption("预算按本次旅行的记账币种计算。")
                    else->Caption("同一站记录实付总额，票务状态保持不变。")
                }
                Gap(14)
                Action(if(old!=null)"确认替换" else "保存金额",Icons.Rounded.Check,true,
                    !vm.saving && !changed && minor!=null && old!=minor) {
                    val edit=if(budget)Op("trip",t.id,mapOf("budgetMinor" to minor.toString()))
                        else Op("stop",requireNotNull(stop),mapOf("actualCostMinor" to minor.toString()))
                    vm.change(b,listOf(edit)){
                        dismiss()
                    }
                }
                Gap(24)
            }
        }
    }
}
