package com.example.tripexecutor

import com.example.tripexecutor.data.TripEntity
import com.example.tripexecutor.data.TripStatus
import com.example.tripexecutor.platform.TripExport
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSchemaTest {
    @Test fun `versioned trip export contains no api key field`() {
        val trip = TripEntity("id", "测试", TripStatus.DRAFT, createdAt = "now", updatedAt = "now")
        val text = Json { encodeDefaults = true }.encodeToString(TripExport(exportedAt = "now", trip = trip, days = emptyList(), items = emptyList(), checklist = emptyList(), snapshots = emptyList(), transit = emptyList(), rates = emptyList(), routes = emptyList()))
        assertTrue(text.contains("schemaVersion"))
        assertFalse(text.contains("apiKey", ignoreCase = true))
    }
}
