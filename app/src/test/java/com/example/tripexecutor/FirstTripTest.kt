package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class FirstTripTest {
    @Test fun wishIsNotAStop() {
        val prompt="周末去泉州两天，想吃小吃，别走太多路。"
        val draft=LocalParser().arrange(prompt,false)
        assertEquals(2,draft.days.size)
        assertNull(draft.startDate)
        for(d in draft.days) {
            assertEquals("泉州",d.city)
            assertEquals(3,d.items.size)
            assertTrue(d.items.any {it.type==ItemType.FOOD})
            assertFalse(d.items.any {it.title==prompt})
        }
    }
    @Test fun preserveNotesAndVisitsAtDifferentTimes() {
        val pasted="开元寺（从西门进）→西街小吃→泉州钟楼→天后宫→中山路→承天寺→开元寺（记得带水）"
        val parsed=LocalParser().arrange(pasted,true).days.single()
        assertEquals(6,parsed.items.size)
        assertTrue(parsed.items.none { it.selected })
        val notes=parsed.items.first().notes!!
        assertTrue("西门" in notes && "带水" in notes)
        assertEquals(2,LocalParser().arrange("08:00 西街\n17:00 西街",true).days.single().items.size)
    }
    @Test fun keepEveningAndCurrentStation() {
        starterJourneys.forEach {
            val (t,d,s)=it.rows(Instant.EPOCH)
            val b=Book(t,d,s)
            val q="下雨了，下午换成室内的，晚上动车不动"
            val ops=b.local(q,null,d.last().id).changes
            val changed=b.withChanges(b.propose(ops,true,q,b.on(d.last().id).map{it.id}.toSet()))
            assertEquals(it.indoors,changed.route[6].title)
            assertEquals(b.current,changed.current)
            assertEquals(s[7],changed.route[7])
            assertEquals(1,ops.size)
        }
    }
}
