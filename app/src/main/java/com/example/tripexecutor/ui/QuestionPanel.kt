package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*

@Composable internal fun CloudQuestions(vm:MainViewModel,job:CloudJob,form:PlanningQuestions) {
    val cloud=vm.cloud
    val state=remember(job.key,job.version,form){cloud.answers(job,form)}
    val raw=cloud.pendingSupplement(job)
    val held=job.heldSupplement
    val enabled=cloud.canSync && !cloud.working(job.key) && job.command==null
    QuestionPanel(state,raw,enabled,held,job.command!=null) { content ->
        val draft=raw.value
        cloud.command(job.key,"supplement",content,replyTo=job) {
            if(raw.value==draft)raw.value=""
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

@Composable private fun AnswerField(
    value:String,label:String,enabled:Boolean,next:(()->Unit)?,change:(String)->Unit
){
    val focus=LocalFocusManager.current
    val interaction=remember{MutableInteractionSource()}
    val editing by interaction.collectIsFocusedAsState()
    val shape=RoundedCornerShape(16.dp)
    BasicTextField(value,change,Modifier.fillMaxWidth().testTag("cloud:supplement")
        .semantics{contentDescription=label},enabled=enabled,interactionSource=interaction,
        textStyle=LocalTextStyle.current.copy(fontSize=16.sp,lineHeight=23.sp,color=coal),
        cursorBrush=SolidColor(cyanLine),maxLines=6,
        keyboardOptions=KeyboardOptions(imeAction=if(next!=null)ImeAction.Next else ImeAction.Done),
        keyboardActions=KeyboardActions(onNext={next?.invoke()},onDone={focus.clearFocus()}),
        decorationBox={inner->
            Box(Modifier.fillMaxWidth().clip(shape).background(chalk)
                .then(if(editing)Modifier.border(1.dp,cyanLine,shape) else Modifier)
                .heightIn(min=50.dp).padding(horizontal=15.dp,vertical=12.dp),
                contentAlignment=Alignment.CenterStart){
                if(value.isEmpty())Text(label,Modifier.clearAndSetSemantics{},fontSize=15.sp,
                    lineHeight=22.sp,color=muted)
                inner()
            }
        })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun QuestionChoices(q:PlanQuestion,picks:List<String>,enabled:Boolean,choose:(String)->Unit){
    val many=q.kind=="many"
    if(many){Caption("可多选，也可以补充其他内容");Gap(6)}
    // Keep every target's size unchanged when its check mark changes.
    val rows=q.options.any{it.length>8} || LocalDensity.current.fontScale>1.35f
    val shape=RoundedCornerShape(if(rows)16.dp else 23.dp)
    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp),
        verticalArrangement=Arrangement.spacedBy(7.dp)){
        q.options.forEachIndexed{j,value->
            val on=value in picks
            val action=if(many)Modifier.toggleable(on,enabled=enabled,role=Role.Checkbox){choose(value)}
                else Modifier.selectable(on,enabled=enabled,role=Role.RadioButton){choose(value)}
            Row(Modifier.testTag("questions:choice-$j").then(if(rows)Modifier.fillMaxWidth() else Modifier)
                .clip(shape).background(if(on)journeyBlue.copy(alpha=.055f) else paper)
                .border(1.dp,if(on)journeyBlue else hairline,shape).then(action)
                .heightIn(min=46.dp).padding(horizontal=12.dp,vertical=9.dp),
                verticalAlignment=Alignment.CenterVertically){
                AiCheck(on)
                Space(7)
                Text(value,fontSize=15.sp,lineHeight=22.sp,color=coal,fontWeight=FontWeight.Medium)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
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
    val anchor=remember{BringIntoViewRequester()}
    var reveal by remember(state){mutableStateOf(false)}
    // A long question can leave the next title above the visible viewport.
    // Only move after an explicit change, never on initial load or a cloud poll.
    LaunchedEffect(i,writing){
        if(reveal){reveal=false;anchor.bringIntoView()}
    }
    fun changePage(change:()->Unit){
        if(state.index!=i || (state.manual || single)!=writing)return
        focus.clearFocus()
        reveal=true
        change()
    }
    val suggestion=state.suggested(raw.value)
    var customise by androidx.compose.runtime.saveable.rememberSaveable(state){mutableStateOf(false)}
    AiFrame(Modifier.testTag("questions:panel")){
        if(!customise && !writing && !review && suggestion!=null && held.isBlank() &&
            state.summary().isBlank() && raw.value.isBlank() && questions.all{it.canDelegate()}){
            Head("按你的偏好顺路安排",17)
            Gap(5)
            Caption("未指定的玩法和口味交给 AI 选择，之后可以修改。")
            Gap(9)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                TripCapsule("自己选",null,height=44,enabled=!sending){customise=true}
                Space(10)
                TripCapsule(if(sending)"正在提交" else "按建议继续",null,
                    Modifier.weight(1f).testTag("questions:suggested"),black=true,height=44,
                    enabled=enabled && !sending){focus.clearFocus();send(suggestion)}
            }
            return@AiFrame
        }
        if(multi){
            Row(Modifier.fillMaxWidth().bringIntoViewRequester(anchor),verticalAlignment=Alignment.CenterVertically){
                Text(when{review->"核对回答";writing->"一起回答";state.revising->"修改第 "+(i+1)+" 项";else->"第 "+(i+1)+" 项  /  "+n},
                    Modifier.weight(1f).semantics{liveRegion=LiveRegionMode.Polite},fontSize=14.sp,
                    lineHeight=19.sp,fontWeight=FontWeight.Medium,color=muted)
                Text(if(writing)"逐项回答" else "直接填写",Modifier.testTag("questions:manual")
                    .clip(CircleShape).clickable(enabled=!sending,role=Role.Button){
                        changePage{state.manual=!state.manual}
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
                    .then(if(review)Modifier.clickable(enabled=!sending,role=Role.Button){
                        changePage{state.revise(index)}
                    } else Modifier)
                    .padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(q.title,fontSize=15.sp,lineHeight=22.sp,color=if(review)muted else coal)
                        if(review)Text(state.answer(index),fontSize=16.sp,lineHeight=24.sp,color=coal,fontWeight=FontWeight.SemiBold)
                        if(writing && q.hint.isNotBlank())Caption(q.hint)
                    }
                    if(review){Space(8);Icon(Icons.Outlined.Edit,"修改第 "+(index+1)+" 项",Modifier.size(17.dp),tint=muted)}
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
                QuestionChoices(q,state.picks[i],!sending){value->
                    focus.clearFocus()
                    state.choose(i,value)
                }
            }
        }
        if(held.isNotBlank() && raw.value.isBlank()){
            Action("取回未确认的补充"){raw.value=held;state.manual=true}
        }
        if(!review) {
            Gap(10)
            if(state.manual && multi && state.summary().isNotEmpty()){
                Caption("已选答案会一起提交，可切回逐项修改。")
                Text(state.summary(),fontSize=15.sp,lineHeight=22.sp,color=coal)
                Gap(8)
            }
            key(i,writing){
                AnswerField(if(writing)raw.value else state.entries[i],
                    if(state.manual && multi)"一起写下你的回答" else questions[i].inputLabel(),!sending,
                    next=if(!multi || writing)null else ({
                        if(!sending && state.answer(i).validPlanningReply())changePage{state.next()}
                    })) { v->if(writing)raw.value=v else state.write(i,v) }
            }
        }
        if(review && raw.value.isNotBlank()){
            Caption("补充说明 · 有冲突时优先使用")
            Text(raw.value.trim(),fontSize=15.sp,lineHeight=22.sp,color=coal)
        }
        val answer=when{writing || review || !multi->state.combined(raw.value);else->state.answer(i)}
        val valid=answer.validPlanningReply()
        val submit=writing || review || !multi
        if(answer.isNotBlank() && !valid){
            Gap(6);Caption(if(answer.length>4096)"请将回答控制在 4096 字内" else "请去掉联系方式、订单号、凭据或链接",C.error)
        }
        if(suggestion!=null && held.isBlank() && !review && !state.revising){
            Action("其余偏好交给 AI",enabled=enabled && !sending){
                focus.clearFocus()
                send(suggestion)
            }
        }
        Gap(12)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            if(multi && !writing && (i>0 || state.revising)){
                TripCapsule(if(state.revising)"取消" else "上一步",null,height=44,enabled=!sending){
                    changePage{state.previous()}
                }
                Space(8)
            }
            val label=when{sending->"正在提交";single->"提交补充";submit->"提交并继续";state.revising->"返回核对";i==n-1->"核对回答";else->"下一项"}
            TripCapsule(label,null,Modifier.weight(1f).testTag("questions:next"),black=true,height=44,
                enabled=valid && !sending && (!submit || enabled && (writing || state.complete()))){
                if(submit){focus.clearFocus();send(answer)} else changePage{state.next()}
            }
        }
    }
}
