package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DraftRevisionTest {
    private val task=PlanningTask("task2",null,"",400L,parentAt=300L)
    private val original=StructuredItinerary(days=(1..3).map{d->
        ParsedDay(d,city="柳州",items=listOf(ParsedItem("滨水步道$d",startTime="10:00",durationMinutes=45)))
    })
    private val prompt="安排三天\n补充要求（优先） 缩短为两天，保留第一天"
    private val turn=Exchange(prompt,null,400L,task=task,plan=original)
    private val change="""{"summary":"只保留头两天的步道，从第二天的终点返程","throughDay":2,"requestQuote":"缩短为两天"}"""
    private fun args(s:String=change)=Json.parseToJsonElement(s).jsonObject

    @Test fun onlyExplicitFinalCanShortenAndOriginalCanAlwaysBeRecovered()=runBlocking{
        val trial=DraftAssembly(turn)
        val raw=trial.final(args())
        val marker=requireNotNull(trial.pendingCut)
        assertEquals(DraftCut(300L,3,2,"缩短为两天"),marker)
        assertEquals(original,trial.current)
        val preview=requireNotNull(turn.copy(plan=null).interpret(raw,null).plan)
        assertEquals(2,preview.preserveRows(original,task,marker).days.size)
        // A bare summary retry does not silently inherit a discarded cut.
        val again=trial.final(args("""{"summary":"按原稿"}"""))
        assertNull(trial.pendingCut)
        assertEquals(3,turn.copy(plan=null).interpret(again,null).plan!!.days.size)
        assertThrows(DraftConflict::class.java){preview.preserveRows(original,task)}
        assertThrows(DraftConflict::class.java){preview.preserveRows(original,task,marker.copy(sourceAt=10L))}

        val result=PlanningEngine(turn,null,TaskScope(),
            send={_,_,_->Answer("",Meter(),listOf(Invocation("p","propose",change)))},
            lookup={error("收缩草案不应额外研究")}).run(
            conversationBody(ASTRA,Conversation(),prompt,null,null,null,resume=turn))
        assertEquals(marker,result.first.cut)
        assertEquals(2,result.first.interpret(result.second,null).plan!!.days.size)
        val old=turn.copy(at=300L,task=task.copy(id="task1",parentAt=null))
        val pair=Conversation(turns=listOf(old,result.first.interpret(result.second,null)))
            .row(null).decode().turns
        assertEquals(3,pair.first().plan!!.days.size)
        assertEquals(2,pair.last().plan!!.days.size)
        assertEquals(pair.first().at,pair.last().cut?.sourceAt)
    }

    @Test fun earlierRequestPrivateInputSavedTripAndMalformedCountsAreRejected(){
        val invalid=listOf(change.replace("缩短为两天","安排三天"),change.replace("缩短为两天","两天"),
            change.replace(":2",":0"),change.replace(":2",":3"),change.replace(":2",":2.1"),
            change.replace(":2",":\"2\""),"""{"summary":"试试","throughDay":2}""")
        invalid.forEach{raw->assertThrows(DraftConflict::class.java){turn.cutFor(args(raw),3)}}
        listOf(task.copy(protectedInput=true),task.copy(tripId="saved"),task.copy(hasImages=true),
            task.copy(parentAt=null)).forEach{t->
            assertThrows(DraftConflict::class.java){turn.copy(task=t).cutFor(args(),3)}
        }
        assertThrows(DraftConflict::class.java){turn.copy(category="导入").cutFor(args(),3)}
        assertThrows(IllegalArgumentException::class.java){DraftAssembly(turn).publish(args())}
    }

    @Test fun editedRowsKeepPrivateContentOnAReorderAndCannotBeDroppedOrRetimed(){
        val final=original.days.last()
        val row=final.items.single().copy(title="手动选定的河湾",notes="本机备注不可上传")
        val changed=original.copy(days=original.days.dropLast(1)+final.copy(items=listOf(row)))
        val revised=turn.withUserChanges(changed)
        val updated=Conversation(turns=listOf(revised)).row(null).decode().turns.single()
        assertTrue(updated.task!!.privateNotes && updated.task.editedRows.size==1)
        assertTrue("手动选定的河湾" in updated.editedNames())
        val packet=conversationBody(ASTRA,Conversation(),prompt,null,null,null,resume=updated).toString()
        assertTrue("本机备注不可上传" !in packet && "须保留" in packet)
        assertTrue(changed.withoutUserLabels(updated.task).days.last().items.isEmpty())
        val earlier=ParsedItem("另一站",startTime="08:00",durationMinutes=40)
        val replacement=changed.copy(days=changed.days.dropLast(1)+final.copy(items=listOf(earlier,row.copy(notes=null))))
        val restored=replacement.preserveRows(changed,updated.task)
        assertEquals(row,restored.days.last().items.last())
        assertThrows(DraftConflict::class.java){original.preserveRows(changed,updated.task)}
        assertThrows(DraftConflict::class.java){
            changed.copy(days=changed.days.dropLast(1)+final.copy(items=listOf(row.copy(startTime="13:00"))))
                .preserveRows(changed,updated.task)
        }
        val cut=changed.copy(days=changed.days.dropLast(1))
        assertThrows(DraftConflict::class.java){cut.preserveRows(changed,updated.task,turn.cutFor(args(),3))}
    }

    @Test fun shorteningCannotLoseADepartureALockedStopOrAnExistingBooking(){
        val stop=original.days.last().items.single()
        listOf(stop.copy(locked=true),stop.copy(service="D602"),stop.copy(notes="已付款，请按时到达")).forEach{row->
            val base=original.copy(days=original.days.dropLast(1)+original.days.last().copy(items=listOf(row)))
            val shortened=original.copy(days=original.days.dropLast(1))
            assertThrows(DraftConflict::class.java){shortened.preserveRows(base,task,turn.cutFor(args(),3))}
        }
    }
}
