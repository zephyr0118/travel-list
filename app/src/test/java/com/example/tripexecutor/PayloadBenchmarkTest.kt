package com.example.tripexecutor

import com.example.tripexecutor.provider.*
import java.time.ZonedDateTime
import org.junit.Test

class PayloadBenchmarkTest {
    @Test fun publicPrompts() {
        val chat=Conversation()
        val now=ZonedDateTime.parse("2026-12-26T09:00:00+08:00")
        for(q in listOf("一个人从深圳出发，福建五天，福州进厦门出，经过泉州，喜欢古建和小吃，不自驾，最后一天20点前到厦门北站","大同、浑源、应县三天不自驾","七天六城，最后一天18点锁定返程")){
            fun bytes(hour:Long)=conversationBody(ASTRA,chat,q,null,null,null,now=now.plusHours(hour)).toString().toByteArray()
            val a=bytes(0)
            val b=bytes(1)
            println("Public payload bytes=${a.size}, common=${a.indices.firstOrNull{a[it]!=b[it]} ?: a.size}")
        }
    }
}
