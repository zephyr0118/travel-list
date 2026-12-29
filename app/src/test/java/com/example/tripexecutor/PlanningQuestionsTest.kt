package com.example.tripexecutor.ui

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PlanningQuestionsTest {
    @Test fun defaultOnlyWhenEveryOpenQuestionIsOptional(){
        val meal=PlanQuestion("早茶还是晚茶？","one",listOf("早茶","晚茶"))
        val a=QuestionAnswers(PlanningQuestions(listOf(PlanQuestion("从哪出发？","place"),meal)))
        assertNull(a.suggested(""))
        a.write(0,"广州")
        assertTrue(a.suggested("希望少走路")!!.contains("广州"))
        a.choose(1,"早茶")
        assertNull(a.suggested(""))
        val merged=a.combined("改成晚茶")
        assertTrue("广州" in merged && "早茶" in merged && "改成晚茶" in merged)
        assertTrue(meal.canDelegate())
        assertFalse(meal.copy(hint="是否允许上传定位").canDelegate())
        assertFalse(meal.copy(options=listOf("代订并付款")).canDelegate())
        assertFalse(meal.copy(title="餐饮偏好或过敏禁忌？").canDelegate())
    }

    @Test fun previousReceiptsKeepSelectionsWithoutAskingAboutHeadings(){
        val form=legacyQuestions("""请补充
从广州还是深圳出发？
交通如何安排？  坐地铁 / 公交转地铁
可以接受以下安排？
日期  行程
周六  登船
周日  逛渔村""")
        assertEquals(3,form.questions.size)
        assertEquals(listOf("广州","深圳"),form.questions[0].options)
        assertEquals(listOf("坐地铁","公交转地铁"),form.questions[1].options)
        assertEquals("交通如何安排？",form.questions[1].title)
        assertEquals(2,form.schedule.size)
        assertTrue(form.questions.last().hint.isBlank())
        assertEquals(listOf("5/1","5/2"),legacyQuestions("日期：5/1 还是 5/2？").questions.single().options)
        assertEquals(listOf("高铁","飞机"),legacyQuestions("出行偏好：高铁/飞机？").questions.single().options)
        assertEquals(listOf("海边","公园"),legacyQuestions("可多选：海边、公园").questions.single().options)
        assertTrue("从哪座城市出发？".isPlannerQuestion())
        assertFalse("出发前请确认售票时间。".isPlannerQuestion())
        assertFalse("请确认出发地？@@PLAN".isPlannerQuestion())
    }

    @Test fun editingFromReviewReturnsDirectlyAndCancelRestoresBothKindsOfInput(){
        val answers=QuestionAnswers(PlanningQuestions(listOf(
            PlanQuestion("想看哪些？","many",listOf("海边","老街")),
            PlanQuestion("从哪里出发？","place"),
            PlanQuestion("还有要求吗？")
        )))
        answers.choose(0,"海边")
        answers.write(0,"步道")
        answers.next()
        answers.write(1,"泉州")
        answers.next()
        answers.write(2,"尽量少换乘")
        answers.next()
        val original=answers.message()
        answers.revise(0)
        answers.choose(0,"老街")
        answers.write(0,"小吃")
        answers.previous()
        assertEquals(original,answers.message())
        assertEquals(3,answers.index)
        answers.revise(0)
        answers.choose(0,"老街")
        answers.next()
        assertEquals("海边、老街、步道",answers.answer(0))
        assertEquals(3,answers.index)
        assertFalse(answers.revising)
        answers.revise(1)
        answers.write(1,"13612345678")
        answers.next()
        assertEquals(1,answers.index)
        answers.previous()
        assertEquals("泉州",answers.answer(1))
        assertEquals("尽量少换乘",answers.answer(2))
    }

    @Test fun waitingQuestionsFromAnyDestinationHaveChoicesAndKeepTheirDayRows(){
        val old=legacyQuestions("""请补充 **出发城市和返程到达城市**，并确认下面的安排：
1. **往返交通**：从哪个城市出发？要回到哪个城市？有指定车站吗？
2. **当地交通**：乘船去岛上，岛内坐公交，可以接受吗？
3. **节奏**：可以接受以下路线？
| 日期 | 行程 |
|---|---|
| 周六 | 登船 |
| 周日 | 逛渔村 |""")
        assertEquals(5,old.questions.size)
        assertEquals("逛渔村",old.schedule.last().activity)
        assertTrue(old.questions[1].options.contains("回出发城市"))
        assertTrue(old.questions[3].options.contains("可以"))
        assertFalse(old.toString().contains("**"))
        assertTrue(legacyQuestions("大概要几人同行？").questions.first().options.contains("2 人"))
        assertEquals("time",legacyQuestions("几点到车站？").questions.single().kind)
        assertFalse("13612345678".validPlanningReply())
        assertFalse("https://example.org".validPlanningReply())
    }

    @Test fun answersStayEditableAndUseTheExistingVersionedOutbox(){
        val job=CloudJob("key","thread","周末去看海",1,remote="pln_"+"9".repeat(32),version=2,status="waiting")
        val raw=Json.parseToJsonElement("""{"clarification":{"questions":[
            {"title":"选哪些地方？","kind":"many","options":["渔村","海滩"]},
            {"title":"怎么出行？","kind":"one","options":["公交","包车"]}]}}""").jsonObject
        val form=raw.readQuestions()!!
        val state=QuestionAnswers(form)
        state.choose(0,"渔村")
        state.choose(0,"海滩")
        state.write(0,"步道")
        state.choose(1,"公交")
        state.write(1,"骑车")
        assertTrue(state.complete())
        assertEquals("渔村、海滩、步道", state.answer(0))
        assertEquals("骑车",state.answer(1))
        assertTrue(state.message().validPlanningReply())
        val waiting=job.copy(clarification=form)
        assertTrue(runCatching { waiting.withAction("resume") }.isFailure)
        val action=waiting.withAction("supplement",state.message()).command!!
        assertEquals(2L,Json.parseToJsonElement(action.body).jsonObject.cloudLong("answerTo"))
        assertFalse(job.withAction("supplement","可以").command!!.body.contains("answerTo"))
        assertEquals(null,job.copy(status="completed").questionForm())
    }
}
