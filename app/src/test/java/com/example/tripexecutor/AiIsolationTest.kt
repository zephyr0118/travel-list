package com.example.tripexecutor

import com.example.tripexecutor.data.ParsedDay
import com.example.tripexecutor.data.StructuredItinerary
import com.example.tripexecutor.provider.AiImportBoundary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiIsolationTest {
    @Test fun `AC10 AI output only crosses pure preview staging boundary`() {
        val value = StructuredItinerary(tripName = "仅预览", days = listOf(ParsedDay(1, items = emptyList())))
        assertEquals(value, AiImportBoundary().stage(value))
    }

    @Test fun `invalid AI schema is rejected before persistence boundary`() {
        val error = runCatching { AiImportBoundary().stage(StructuredItinerary(schemaVersion = 2, days = emptyList())) }.exceptionOrNull()
        assertTrue(error?.message?.contains("schemaVersion") == true)
    }
}
