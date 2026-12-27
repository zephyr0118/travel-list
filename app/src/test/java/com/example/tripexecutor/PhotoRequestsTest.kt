package com.example.tripexecutor

import com.example.tripexecutor.ui.PhotoRequests
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PhotoRequestsTest {
    @Test fun draftChangesCancelAbandonedLookupsButKeepVisibleStations()=runBlocking {
        val active=mutableSetOf<String>()
        val requests=PhotoRequests(this,{true}) { id,_->
            check(active.add(id))
            try {awaitCancellation()} finally {active.remove(id)}
        }
        requests.plan(setOf("A","B","C"))
        repeat(3){yield()}
        assertEquals(setOf("A","B"),active)
        requests.show(listOf("A" to null))
        requests.plan(setOf("C","D"))
        repeat(3){yield()}
        assertEquals(setOf("A","C"),active)
        requests.plan(emptySet())
        repeat(3){yield()}
        assertEquals(setOf("A"),active)
        requests.clear()
        repeat(3){yield()}
        assertTrue(active.isEmpty())
    }

    @Test fun retryDelayFreesSlotAndRepeatedViewsRespectBackoff()=runBlocking {
        val order=mutableListOf<String>()
        val requests=PhotoRequests(this,{true}) { id,_->
            order+=id
            if(id=="A" && order.count{it=="A"}==1)System.currentTimeMillis()+100 else null
        }
        requests.show(listOf("A" to null,"B" to null,"C" to null))
        repeat(3){yield()}
        requests.show(listOf("A" to null))
        withTimeout(4000){while(order.size<4)delay(5)}
        assertEquals(listOf("A","B","C","A"),order)
        requests.clear()
    }

    @Test fun revokedPermissionClearsActiveAndDelayedWork()=runBlocking {
        var allowed=true
        var started=0
        val requests=PhotoRequests(this,{allowed}) { _,_->
            started++
            System.currentTimeMillis()+2000
        }
        requests.plan(setOf("A","B","C","D"))
        withTimeout(4000){while(started<2)yield()}
        allowed=false
        requests.show(emptyList())
        yield()
        assertEquals(2,started)
        requests.plan(setOf("E"))
        yield()
        assertEquals(2,started)
    }
}
