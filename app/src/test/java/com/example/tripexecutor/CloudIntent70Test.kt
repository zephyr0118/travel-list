package com.example.tripexecutor.ui

import com.example.tripexecutor.provider.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Public, invented utterances only. No key or live model is needed to
 * determine whether a message may leave under an earlier planning grant. */
class CloudIntent70Test {
    private val questions=listOf(
        "仅咨询，截图里的这家店要不要预约","只问一下，想比较第二天怎么安排","这次只是想问问，厦门换乘要多久","我就想了解这份资料",
        "不需要你帮我排行程，多少钱","别给我新建行程，我只想知道怎么去","先别改行程，只说能否赶上","不做攻略，只总结这几篇的差异",
        "仅分析这两篇笔记","只回答攻略里的机位在哪儿","今天这样安排会不会太赶","换乘要多久",
        "动车怎么改签","几点换乘","提前几分钟到合适","明天带长辈有什么要注意",
        "帮我看看行程这样合理吗","这个安排合理吗","车票能改签吗","哪里换钱",
        "火车票改签规定","换乘方式","明年国庆调休安排","门票多少钱",
        "怎么去","路上要多久","开元寺营业时间","有没雨",
        "哪个门","几点走比较好","我该提前多久","值不值得去",
        "下雨怎么办","苏州两天预算大概多少","今天适合外出吗","泉州住宿价格怎么样",
        "广州出发三天一般要花多少钱","需不需要提前预约","这家推荐吗","谢谢",
        "你好","辛苦了","估计还有多久","这趟能赶上吗",
        "哪些景点免费","门票在哪里预约？","到这里有没有地铁","应该从东门还是西门进？",
        "周末有没有雨","怎么把车票改签到明天","能否赶上最后一班车","地铁是几点停运",
        "三月自由行推荐吗","已购动车怎么改签")
    private val plans=listOf(
        "三天去成都怎么玩？","帮我安排苏州周末，门票住宿多少钱也告诉我","深圳春节海南七天","去三亚想拍照看日落",
        "泉州周末","日本两天一夜","只想去海边，安排三天","厦门",
        "我要一次冲绳自由行","帮我规划一趟，车票怎么买也讲讲","苏州怎么游？","成都四天自由行，尽量少换酒店",
        "给我做一份北京三日攻略","规划成都两天","下周泉州和厦门，重点拍照")
    private val revise=listOf(
        "第三天轻松点，酒店和返程别动","想换个馆","换成另外一个景点","多排两个小众景点",
        "少走路","太赶了请松一点","午饭往后推半小时","中午歇一会",
        "第二天睡到自然醒","明早晚出门","把返程提前","把第二天下午换成这里",
        "请将返程提前一小时","第二天提前一小时出发","泉州寺庙再加一个","去掉黄则和",
        "删除第三天第一个景点","优化第二天行程","第二天的火车改到下午","改成打车",
        "晚了二十分钟","前两站顺序调换","酒店和高铁都别动，晚一点出发")
    private val preview=listOf(
        "只看方案，调整第二天","如果下雨，换成室内项目","假设第三天轻松点，酒店和返程别动","能不能把第二天改成海边",
        "行程换成这里会怎样","第二天换成这里可以吗","先别改，调整第二天给一版方案","可不可以把午餐挪到后面",
        "只预览，把第二天改成室内")
    private val supplement=listOf(
        "再加个要求","补充一下，早上不要排太早","别吃辣","带两个孩子",
        "少走路","不坐红眼航班","想拍日出","房费控制在一千以内",
        "预算只剩八百","晚点出发","第一天轻松些","不要在中午赶路",
        "不吃海鲜","有老人不能爬山","多留一小时","带长辈",
        "我的预算是3000")
    private val merge=listOf(
        "从几篇笔记提取路线","把资料整理成可编辑行程","合并2份资料","按截图安排",
        "识别攻略","整理成一份日程","整合这几篇公开笔记","从笔记提取拍照机位",
        "把几个景点串起来")
    private val status=listOf(
        "好了吗","进度到哪了","计划做完了吗","任务状态",
        "规划完成了吗","停止","暂停一下","恢复",
        "继续","取消","查看进度","还要多久")
    private val newer=listOf(
        "另外规划一次旅行","重新做一份天津两天","新旅行去重庆","新行程去泉州",
        "从头规划","再做一份行程","另外一趟旅行")

    @Test fun plainQuestionsNeverBecomeTripsEditsOrRunningInstructions() {
        for(q in questions){
            assertNull(q,cloudIntent(q,"对话",false,false,false,fromNewTrip=true))
            assertNull(q,cloudIntent(q,"对话",true,false,false))
            assertNull(q,cloudIntent(q,"导入",false,false,true))
            assertNull(q,cloudIntent(q,"对话",false,true,true))
            assertFalse(q,q.maySupplement())
        }
        for(q in status){
            assertTrue(q,q.progressMessage())
            assertFalse(q,q.maySupplement())
            assertNull(q,cloudIntent(q,"对话",true,false,false))
        }
    }
    @Test fun colloquialAmendmentsStillWorkIncludingPreviewAndRestart(){
        plans.forEach{assertEquals(it,"plan",cloudIntent(it,"对话",false,false,false))}
        revise.forEach{q->
            assertEquals(q,"revise",cloudIntent(q,"对话",true,false,false))
            assertEquals(q,"revise",cloudIntent(q,"对话",false,true,false))
        }
        preview.forEach{
            assertEquals(it,"preview",cloudIntent(it,"对话",true,false,false))
            assertFalse(it,it.maySupplement())
        }
        supplement.forEach{assertTrue(it,it.maySupplement())}
        merge.forEach{q->
            assertEquals(q,"plan",cloudIntent(q,"导入",false,false,true))
            assertFalse(q,q.progressMessage())
        }
        newer.forEach{q->
            assertEquals(q,"plan",cloudIntent(q,"对话",true,false,false))
            assertFalse(q,q.maySupplement())
        }
    }
    @Test fun neverReuseAnOrdinaryGrantForPersonalDetails(){
        val job=testJob().copy(remote=testPlanId,status="running")
        val request=CloudPrompt("session","plan","厦门两天","厦门两天",null,null,null,null,
            null,null,null,emptyList(),emptyList(),false,false,"",false)
        val scope=false to false
        val approved=CloudOptions().allow(request,scope)
        assertTrue(approved.permits(request,scope))
        for(q in listOf("再加一条，电话 130 0000 0000","把订单号 TEST7Q 调到明天",
            "再加个要求，联系我 example@example.invalid","晚点出发，我家地址是测试路5号",
            "换到 PNR=SIM123","再加一个人，身份证 000000000000000000")){
            assertTrue(q,q.personalTravelData())
            assertFalse(q,q.maySupplement())
            assertFalse(q,approved.permits(request.copy(question=q),scope))
            assertFalse(q,approved.permits(request.copy(preferences=q),scope))
            assertTrue(q,runCatching{job.withAction("supplement",q)}.isFailure)
        }
        for(q in listOf("再加一条 Cookie: TEST","不要删除 API_KEY=example","补充 https://example.invalid")){
            assertFalse(q,q.maySupplement())
            assertTrue(q,runCatching{job.withAction("supplement",q)}.isFailure)
        }
        assertTrue("订单已经确认，别动返程".maySupplement())
        assertTrue("第二天晚点出发，09:30 到".maySupplement())
        assertEquals("材料 https://xhslink.com/a/item", "材料 https://xhslink.com/a/item?xsec_token=TEST1#tracking".savedComposerInput())
        assertEquals("", "请保留 Cookie: SAMPLE".savedComposerInput())
        assertEquals("上一段\n下一段", "上一段\n下一段".savedComposerInput())
    }

    @Test fun privateQuestionUsesAStatelessNoToolBodyAndCannotInstallAnItinerary(){
        val body=materialBody(ASTRA,"只问，哪家值得去",listOf("甲建议早上去","乙推荐周三"),
            listOf("VEVTVA=="),"雨天改去室内","medium")
        assertFalse(body.containsKey("tools"))
        assertEquals(2,body.getValue("messages").jsonArray.size)
        assertTrue(body.toString().contains("甲建议早上去"))
        assertTrue(body.toString().contains("雨天改去室内"))
        assertTrue(body.toString().contains("data:image/jpeg;base64,VEVTVA=="))
        assertTrue(runCatching{materialBody(ASTRA,"只咨询",listOf("Cookie: TEST"),
            emptyList(),"","medium")}.isFailure)
        val task=PlanningTask("id",null,"",1,protectedInput=true,materialNotes=2)
        val answer=Exchange("只问哪家值得去",null,task=task,applyRequested=true)
            .answerOnly("甲建议早上去。\n@@PLAN "+testPlan())
        assertFalse(answer.applyRequested)
        assertNull(answer.plan)
        assertTrue(answer.patch.isEmpty())
        assertFalse(answer.answer.contains("@@"))
        assertTrue(answer.answer.contains("甲建议"))
        val follow=conversationBody(ASTRA,Conversation(turns=listOf(answer)),"今天门票多少钱",null,null,null,readOnly=true)
        assertFalse(follow.toString().contains("甲建议"))
        val tools=follow.getValue("tools").jsonArray.map{it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content}
        assertTrue("research" in tools)
        assertFalse("publish_partial" in tools || "propose" in tools)
    }
}
