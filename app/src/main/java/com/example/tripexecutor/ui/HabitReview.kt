package com.example.tripexecutor.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.*
import com.example.tripexecutor.data.HabitSuggestion
import com.example.tripexecutor.data.suggestHabits
import kotlinx.coroutines.*

/** Disposable local preview. Dismiss discards the result and cancels the query.
 * No background collection, account changes, upload or automatic writes. */
@Composable internal fun HabitReview(vm:MainViewModel,value:String,temporary:Boolean=false,enabled:Boolean=true,
                                       onChange:(String)->Unit){
    val scope=rememberCoroutineScope()
    var suggestions by remember{mutableStateOf<List<HabitSuggestion>?>(null)}
    var loading by remember{mutableStateOf(false)}
    var failed by remember{mutableStateOf(false)}
    val rows=suggestions
    var expanded by remember{mutableStateOf(!temporary)}
    Gap()
    if(!expanded){
        if(value.isNotBlank() && temporary)Caption("仅这次参考 · "+value)
        Action(if(temporary)"仅这次使用打卡建议" else "查看打卡建议",enabled=enabled){expanded=true}
        return
    }
    when{
        rows==null->{
            Caption(if(failed)"这次没能读取打卡，可以直接填写偏好。" else
                "只分析本机近期已完成的打卡、手选交通与停留调整。排除多人旅行和明显的临时情况，不发送原始记录。")
            Action(if(loading)"正在整理…" else "从打卡记录找偏好",Icons.Rounded.History,enabled=enabled && !loading){
                if(!loading){
                    loading=true
                    scope.launch{
                        try{
                            suggestions=withContext(Dispatchers.IO){
                                val dao=vm.db.dao()
                                val signals=dao.checkInSignals()
                                val changes=if(signals.count{it.planned!=null && !it.exception}>=3)
                                    dao.recentManualAdjustments() else emptyList()
                                signals.suggestHabits(changes)
                            }
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){failed=true}
                        finally{loading=false}
                    }
                }
            }
        }
        rows.isEmpty()->Caption("暂时没发现多天重复出现的习惯。你可以直接写下偏好。")
        else->{
            Caption(if(temporary)"选中的建议只随这次请求发送，不写入常用偏好。再点一次移除。"
                else "以下是本机建议。可修改或移除，点保存才会记住。")
            for(row in rows){
                Gap(8)
                Caption(row.evidence)
                val included=row.line in value.lines()
                val next=listOf(value.trim(),row.line).filter{it.isNotBlank()}.joinToString("\n")
                Action(row.line,if(included)Icons.Rounded.Close else Icons.Rounded.Add,
                    filled=included,enabled=enabled && (included || next.length<=800)){
                    onChange(if(included)value.lines().filter{it!=row.line}.joinToString("\n").trim() else next)
                }
                if(!included && next.length>800)Caption("请先精简上面的偏好。")
            }
        }
    }
    if(!loading)Action("收起建议",enabled=enabled){suggestions=null;expanded=false}
}
