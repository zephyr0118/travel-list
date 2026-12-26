package com.example.tripexecutor

import com.example.tripexecutor.platform.SafeLog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveDataTest {
    @Test fun `sensitive values and sensitive field names never enter safe log line`() {
        val line = SafeLog.safeLine("provider.failure", mapOf("apiKey" to "sk-secret", "rawText" to "full guide", "latitude" to 31.2, "statusCode" to 429))!!
        assertTrue(line.contains("statusCode"))
        listOf("apiKey", "sk-secret", "rawText", "full guide", "latitude", "31.2", "429").forEach { assertFalse(line.contains(it)) }
    }
}
