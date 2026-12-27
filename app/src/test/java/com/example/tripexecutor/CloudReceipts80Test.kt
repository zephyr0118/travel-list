package com.example.tripexecutor

import com.example.tripexecutor.ui.*
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assert.*

/** Optional replay of synthetic, completed results supplied by the acceptance lab.
 * No Android account, connectivity, or external provider is required. */
class CloudReceipts80Test {
    @Test fun verifySelectedSamples() {
        val root = System.getenv("ALONG_SYNTHETIC_RECEIPTS")?.let(::File) ?: return
        val cases = root.listFiles().orEmpty().filter { it.name.matches(Regex("[a-zA-Z0-9-]+[.]json")) }
        assertTrue(cases.isNotEmpty())
        val errors=mutableListOf<String>()
        for (file in cases) {
            val task=file.nameWithoutExtension
            runCatching {
                require(file.length() in 1..8_388_608)
                val raw=cloudCodec.parseToJsonElement(file.readText()).jsonObject
                val plan=raw.getValue("plan").jsonObject
                val job=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"测试",
                    System.currentTimeMillis(),version=raw.cloudLong("version")!!.toInt(),
                    status="completed",localOnly=true,hasResult=true)
                val result=job.decodeResult(raw)
                val rows=plan.cloudRows()
                checkNotNull(result.draft){"draft"}
                val accepted=result.bundle(job).stations.values.mapNotNull{it.route}
                val expected=rows.mapNotNull{it["route"] as? JsonObject}
                    .filter{it.cloudString("status")=="routed" && it.containsKey("legId")}
                expected.forEach{r->
                    val hit=accepted.singleOrNull{it.proof?.id==r.cloudString("legId")}
                    if(hit==null || hit.line.distanceMeters.toLong()!=r.cloudLong("distanceM") ||
                        hit.line.durationMinutes.toLong()!=r.cloudLong("durationMinutes")){
                        errors.add("$task "+r.cloudString("legId")+" "+r.cloudString("mode"))
                    }
                }
            }.onFailure{errors.add("$task "+it.javaClass.simpleName+" "+it.stackTrace.firstOrNull()?.lineNumber)}
        }
        assertTrue(errors.joinToString(),errors.isEmpty())
    }
}
