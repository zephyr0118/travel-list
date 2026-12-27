package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.provider.*

/** Both versions remain complete, independent notebook rows. Switching only
 * changes the preview. Saving uses the version the user can currently see. */
@Composable internal fun DraftVersionNotice(s:Studio,day:Int,enabled:Boolean){
    val at=s.activeProposal ?: return
    val shorter=s.thread.turns.lastOrNull{t->
        t.cut!=null && (t.at==at || t.cut.sourceAt==at) && t.plan!=null &&
            t.state !in setOf("已采纳","已拒绝","已撤销")
    } ?: return
    val change=shorter.cut ?: return
    val original=s.thread.turns.singleOrNull{it.at==change.sourceAt && it.plan!=null &&
        it.state !in setOf("已采纳","已拒绝","已撤销")} ?: return
    val before=original.plan ?: return
    val after=shorter.plan ?: return
    if(before.days.size!=change.before || after.days.size!=change.after)return
    val showingNew=shorter.at==at
    val target=if(showingNew)original else shorter
    val old="原稿 ${change.before} 天"
    val new="调整稿 ${change.after} 天"
    var open by remember(at){mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().clickable(enabled=enabled){open=true}.heightIn(min=46.dp)
        .padding(horizontal=18.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Rounded.CompareArrows,null,Modifier.size(19.dp),tint=Blue)
        Space()
        Text(if(showingNew)"$old → ${change.after} 天" else "正在查看$old",
            Modifier.weight(1f),fontSize=14.sp,color=Blue,maxLines=2,overflow=TextOverflow.Ellipsis)
        Caption("对照草案",Blue)
        Icon(Icons.Rounded.ChevronRight,null,Modifier.size(18.dp),tint=Blue)
    }
    if(open)AlertDialog(onDismissRequest={open=false},title={Head(if(showingNew)new else old)},
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            Caption("来自本次要求",Blue)
            Text(change.request,lineHeight=23.sp)
            Gap()
            if(shorter.answer.isNotBlank()){
                Text(plainAnswer(shorter.answer),lineHeight=23.sp)
                Gap()
            }
            Caption("原稿从第 ${change.after+1} 天起的安排",Blue)
            for(d in before.days.drop(change.after)){
                Gap(4)
                Text("第 ${d.dayIndex} 天  "+d.items.filterNot{it.alternative}.joinToString(" → "){it.title},
                    fontSize=14.sp,lineHeight=22.sp)
            }
            Gap()
            Caption("两个版本都保留在本机会话中。切换只影响预览，点「保存行程」才采用当前版本。")
        }},
        confirmButton={Action((if(s.busy)"暂停并切换到" else "切换到")+(if(showingNew)old else new),
            filled=true,enabled=enabled && !s.committing){
            open=false
            if(s.busy)s.pause()
            s.preview(target,day.coerceAtMost((target.plan?.days?.lastIndex ?: 0))+1)
        }},dismissButton={Action("继续查看"){open=false}})
}
