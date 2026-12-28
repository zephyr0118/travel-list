package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

@Composable internal fun CloudQuestions(vm:MainViewModel,job:CloudJob,form:PlanningQuestions) {
    val cloud=vm.cloud
    val state=remember(job.key,job.version,form){cloud.answers(job,form)}
    val raw=cloud.pendingSupplement(job)
    val held=job.heldSupplement
    val enabled=cloud.canSync && !cloud.working(job.key) && job.command==null
    QuestionPanel(state,raw,enabled,held,job.command!=null) { content ->
        cloud.command(job.key,"supplement",content,replyTo=job) {
            if(raw.value==content || state.manual)raw.value=""
        }
    }
}

private fun PlanQuestion.inputLabel()=when(kind){
    "place"->"填写城市或地点"
    "date"->"填写日期或日期范围"
    "time"->"填写时间或时段"
    "budget"->"填写金额、币种和预算范围"
    "count"->"填写人数或数量"
    "many"->"也可以补充其他选项"
    else->if(options.isEmpty())"填写你的回答" else "也可以自己填写"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun QuestionPanel(state:QuestionAnswers,raw:MutableState<String>,
    enabled:Boolean,held:String="",sending:Boolean=false,send:(String)->Unit) {
    val focus=LocalFocusManager.current
    val data=state.form
    val questions=data.questions
    val n=questions.size
    val multi=n>1
    val i=state.index.coerceIn(0,n)
    val review=i==n && !state.manual
    val single=!multi && questions.first().options.isEmpty()
    val writing=state.manual || single
    fun move(next:Int){focus.clearFocus();state.index=next}
    AiFrame(Modifier.testTag("questions:panel")){
        if(multi){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(if(review)"核对回答" else if(writing)"一起回答" else "第 "+(i+1)+" 项  /  "+n,
                    Modifier.weight(1f),fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.Medium,color=muted)
                Text(if(writing)"逐项回答" else "直接填写",Modifier.testTag("questions:manual")
                    .clip(CircleShape).clickable(enabled=!sending,role=Role.Button){
                        focus.clearFocus()
                        state.manual=!state.manual
                    }.padding(horizontal=6.dp,vertical=10.dp),color=journeyBlue,fontSize=14.sp)
            }
            if(!writing){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    repeat(n){j->
                        Box(Modifier.weight(1f).height(3.dp).background(
                            when{j==i->cyanLine;state.answer(j).isNotBlank()->journeyBlue;else->hairline},CircleShape))
                    }
                }
                Gap(14)
            }
        }
        if(review || writing && multi){
            questions.forEachIndexed{index,q->
                Row(Modifier.fillMaxWidth().clip(Curve).testTag("questions:revise-$index")
                    .clickable(enabled=review && !sending,role=Role.Button){move(index)}
                    .padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(q.title,fontSize=15.sp,lineHeight=22.sp,color=if(review)muted else coal)
                        if(review)Text(state.answer(index),fontSize=16.sp,lineHeight=24.sp,color=coal,fontWeight=FontWeight.SemiBold)
                        if(writing && q.hint.isNotBlank())Caption(q.hint)
                    }
                    if(review)Icon(Icons.Outlined.Edit,"修改第 "+(index+1)+" 项",Modifier.size(17.dp),tint=muted)
                }
            }
        }else if(!review){
            val q=questions[i]
            Text(q.title,Modifier.testTag("questions:title").semantics{heading()},fontSize=18.sp,lineHeight=26.sp,
                color=coal,fontWeight=FontWeight.SemiBold)
            if(q.hint.isNotBlank() && q.hint!=q.title){Gap(6);Caption(q.hint)}
        }
        if(data.schedule.isNotEmpty() && (writing || review || i==n-1 ||
                Regex("日程|行程|路线|安排|方案|节奏").containsMatchIn(questions[i].title))){
            Gap(10)
            Column(Modifier.fillMaxWidth().clip(Curve).background(chalk).padding(12.dp).testTag("questions:days")){
                for(day in data.schedule){
                    Row(Modifier.fillMaxWidth().padding(vertical=5.dp)){
                        Text(day.day,Modifier.weight(.38f),fontWeight=FontWeight.SemiBold,color=coal,fontSize=14.sp,lineHeight=21.sp)
                        Space(8)
                        Text(day.activity,Modifier.weight(.62f),color=Ink,fontSize=14.sp,lineHeight=21.sp)
                    }
                }
            }
        }
        if(!writing && !review){
            val q=questions[i]
            if(q.options.isNotEmpty()){
                Gap(12)
                if(q.kind=="many"){Caption("可多选");Gap(4)}
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp),
                    verticalArrangement=Arrangement.spacedBy(7.dp)){
                    q.options.forEachIndexed{j,value->
                        val on=value in state.picks[i]
                        val shape=RoundedCornerShape(20.dp)
                        Row(Modifier.testTag("questions:choice-$j").clip(shape)
                            .background(if(on)journeyBlue.copy(alpha=.085f) else paper)
                            .border(if(on)1.2.dp else .8.dp,if(on)journeyBlue else C.outlineVariant,shape)
                            .toggleable(on,enabled=!sending,role=if(q.kind=="many")Role.Checkbox else Role.RadioButton){
                                focus.clearFocus();state.choose(i,value)
                            }.heightIn(min=44.dp).padding(horizontal=13.dp,vertical=8.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            if(on){Icon(Icons.Outlined.Check,null,Modifier.size(16.dp),tint=journeyBlue);Space(4)}
                            Text(value,fontSize=15.sp,lineHeight=21.sp,color=if(on)journeyBlue else coal,
                                fontWeight=if(on)FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
        }
        if(held.isNotBlank() && raw.value.isBlank()){
            Action("取回未确认的补充"){raw.value=held;state.manual=true}
        }
        if(!review) {
            Gap(10)
            key(i,writing){
                AiField(if(writing)raw.value else state.entries[i],
                    if(state.manual)"一起写下你的回答" else questions[i].inputLabel(),
                    Modifier.testTag("cloud:supplement"),lines=if(state.manual || single || questions[i].kind=="text")2 else 1,
                    enabled=!sending) { v->if(writing)raw.value=v else state.write(i,v) }
            }
        }
        val answer=when{writing->raw.value.trim();review || !multi->state.message();else->state.answer(i)}
        val valid=answer.validPlanningReply()
        val submit=writing || review || !multi
        if(answer.isNotBlank() && !valid){
            Gap(6);Caption(if(answer.length>4096)"请将回答控制在 4096 字内" else "请去掉联系方式、订单号、凭据或链接",C.error)
        }
        Gap(12)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            if(multi && !writing && i>0){
                TripCapsule("上一步",null,height=44,enabled=!sending){move(i-1)}
                Space(8)
            }
            val label=when{sending->"正在提交";single->"提交补充";submit->"提交并继续";i==n-1->"核对回答";else->"下一项"}
            TripCapsule(label,null,Modifier.weight(1f).testTag("questions:next"),black=true,height=44,
                enabled=valid && !sending && (!submit || enabled && (writing || state.complete()))){
                if(submit){focus.clearFocus();send(answer)} else move(i+1)
            }
        }
    }
}
