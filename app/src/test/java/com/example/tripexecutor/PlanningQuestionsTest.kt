package com.example.tripexecutor.ui

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PlanningQuestionsTest {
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
