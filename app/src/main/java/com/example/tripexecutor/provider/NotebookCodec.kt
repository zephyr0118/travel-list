package com.example.tripexecutor.provider

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val PACKED_NOTE="along61.gz:"

/** SQLite cursor windows can be smaller than a thread with many completed
 * days. Keep small notes in the original JSON format, compress longer notes
 * in-app and decode both on demand. No schema change or separate backup. */
internal fun packConversation(chat:Conversation):String{
    val text=Json.encodeToString(chat)
    if(text.length<96_000)return text
    val stream=ByteArrayOutputStream()
    GZIPOutputStream(stream).use{it.write(text.encodeToByteArray())}
    return PACKED_NOTE+Base64.getEncoder().encodeToString(stream.toByteArray())
}
internal fun unpackConversation(payload:String):String {
    if(!payload.startsWith(PACKED_NOTE))return payload
    val data=Base64.getDecoder().decode(payload.removePrefix(PACKED_NOTE))
    return GZIPInputStream(data.inputStream()).bufferedReader().use{it.readText()}
}
