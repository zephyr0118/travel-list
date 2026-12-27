package com.example.tripexecutor.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.History
import androidx.compose.runtime.*
import com.example.tripexecutor.data.HabitSuggestion
import com.example.tripexecutor.data.suggestHabits
import kotlinx.coroutines.*

/** Disposable local preview. Dismiss discards the result and cancels the query.
 * No background collection, account changes, upload or automatic writes. */
@Composable internal fun HabitReview(vm:MainViewModel,value:String,onChange:(String)->Unit){
    val scope=rememberCoroutineScope()
    var suggestions by remember{mutableStateOf<List<HabitSuggestion>?>(null)}
    var loading by remember{mutableStateOf(false)}
    var failed by remember{mutableStateOf(false)}
    val rows=suggestions
    Gap()
    when{
        rows==null->{
            Caption(if(failed)"这次没能读取打卡，可以直接填写偏好。" else
                "只在点选后，分析本机近期已完成的打卡和手选交通。原始记录不会发送。")
            Action(if(loading)"正在整理…" else "从打卡记录找偏好",Icons.Rounded.History,enabled=!loading){
                if(!loading){
                    loading=true
                    scope.launch{
                        try{
                            suggestions=withContext(Dispatchers.IO){vm.db.dao().checkInSignals().suggestHabits()}
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){failed=true}
                        finally{loading=false}
                    }
                }
            }
        }
        rows.isEmpty()->Caption("暂时没发现多天重复出现的习惯。你可以直接写下偏好。")
        else->{
            Caption("以下是本机建议。添加后可修改，点保存才会记住。")
            for(row in rows){
                Gap(8)
                Caption(row.evidence)
                val included=row.line in value
                val next=listOf(value.trim(),row.line).filter{it.isNotBlank()}.joinToString("\n")
                Action(if(included)"已添加 · "+row.line else row.line,if(included)null else Icons.Rounded.Add,
                    enabled=!included && next.length<=800){onChange(next)}
                if(!included && next.length>800)Caption("请先精简上面的偏好。")
            }
        }
    }
}
