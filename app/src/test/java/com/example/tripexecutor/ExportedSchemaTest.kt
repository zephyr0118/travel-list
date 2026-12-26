package com.example.tripexecutor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExportedSchemaTest {
    @Test fun `Room v1 schema is exported for migration verification`() {
        val file = File("schemas/com.example.tripexecutor.data.AppDatabase/1.json")
        assertTrue("Room schema must be committed", file.isFile)
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals("1", root["database"]!!.jsonObject["version"]!!.jsonPrimitive.content)
        val schemaText = file.readText()
        listOf("trips", "days", "items", "places", "checklists", "import_drafts").forEach { assertTrue(schemaText.contains("\"tableName\": \"$it\"")) }
    }
}
