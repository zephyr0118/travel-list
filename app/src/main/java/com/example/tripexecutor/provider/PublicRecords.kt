package com.example.tripexecutor.provider

import com.example.tripexecutor.domain.str
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.security.MessageDigest

/** A bounded, rebuildable directory into existing metadata. No requests, file
 * titles, place names or response bodies are persisted in this directory.
 * A collision is a cache miss. Never combine partial evidence for candidates
 * that could have the same name in different locations. */
internal class PublicRecords private constructor(
    private val namespace:String, private val files:Boolean, private val wanted:List<String>
) {
    private fun key(name:String):ByteArray = MessageDigest.getInstance("SHA-256")
        .digest((namespace+"\n"+name).encodeToByteArray())

    // Four contiguous records per bucket. A full digest must match. One
    // bounded read suffices even when several subjects share the same prefix.
    private class Bucket(private val db:RandomAccessFile) {
        private val bytes=ByteBuffer.allocate(ROW*4)
        private val data=bytes.array()
        private var base=0L
        private var offset=0
        var time=0L
            private set

        fun select(k:ByteArray):Boolean {
            base=(((k[0].toInt() and 7) shl 8) or (k[1].toInt() and 255)).toLong()*data.size
            val size=((db.length()-base).coerceIn(0L,data.size.toLong()).toInt()/ROW)*ROW
            if (size>0) {
                db.seek(base)
                db.readFully(data,0,size)
            }
            time=Long.MAX_VALUE
            offset=0
            for (i in data.indices step ROW) {
                val stamp=if (i<size) bytes.getLong(i+32) else 0L
                if (stamp>0 && k.indices.all { k[it]==data[i+it] }) {
                    offset=i
                    time=stamp
                    return true
                }
                if (stamp<time) {
                    offset=i
                    time=stamp
                }
            }
            return false
        }

        fun update(k:ByteArray,stamp:Long,address:ByteArray) {
            k.copyInto(data,offset)
            bytes.putLong(offset+32,stamp)
            address.copyInto(data,offset+40)
            db.seek(base+offset)
            db.write(data,offset,ROW)
        }

        fun origin():String=buildString(64) {
            for (i in offset+40 until offset+ROW) {
                val b=data[i].toInt()
                append(hex[(b ushr 4) and 15])
                append(hex[b and 15])
            }
        }
    }

    private fun rows(value:JsonObject):Map<String,Pair<String,JsonObject>> {
        val table=if (files) (value["query"] as? JsonObject)?.get("pages") else value["entities"]
        val entries=mutableMapOf<String,Pair<String,JsonObject>>()
        for ((id,element) in (table as? JsonObject).orEmpty()) {
            val row=element as? JsonObject ?: continue
            val name=if (files) {
                val title=row.str("title") ?: continue
                if (!title.startsWith("File:") || title.length !in 6..260) continue
                title.replace('_',' ')
            } else {
                if (id !in wanted || row.str("id")!=id && "missing" !in row && "redirects" !in row) continue
                id
            }
            entries[name]=id to row
        }
        return entries
    }

    /** Writers run under the public cache writer lock. A newer missing or
     * restricted response takes precedence over an earlier active file. */
    fun remember(file:File,source:String,time:Long,value:JsonObject):Boolean {
        if (time<=0 || !digest.matches(source) || apiError(value)!=null) return false
        val records=rows(value)
        if (records.isEmpty()) return false
        var superseded=false
        val address=ByteArray(32) { i -> source.substring(i*2,i*2+2).toInt(16).toByte() }
        RandomAccessFile(file,"rw").use { db ->
            val bucket=Bucket(db)
            for (name in records.keys) {
                val k=key(name)
                val found=bucket.select(k)
                if (found && bucket.time>time) superseded=true
                if (bucket.time>time || found && bucket.time==time) continue
                bucket.update(k,time,address)
            }
        }
        return superseded
    }

    /** A cached category can contain an older version of a direct lookup.
     * Keep its actual pagination data and file identities, replacing only
     * the evidence for those same pages. Never invent a search result. */
    fun refreshedPage(file:File,now:Long,ttl:Long,page:JsonObject,read:(String)->Pair<Long,JsonObject>?):JsonObject? {
        if (!files || wanted.isNotEmpty()) return null
        val query=page["query"] as? JsonObject ?: return null
        val original=query["pages"] as? JsonObject ?: return null
        val selected=rows(page)
        if (selected.isEmpty() || selected.size!=original.size || selected.size>50) return null
        val batch=PublicRecords(namespace,true,selected.keys.toList())
        val fresh=batch.assemble(file,now,ttl,read) ?: return null
        val pages=(fresh["query"] as? JsonObject)?.get("pages") as? JsonObject ?: return null
        if (pages.keys!=original.keys) return null
        return JsonObject(page+("query" to JsonObject(query+("pages" to pages))))
    }

    /** Only reuse exact, complete entity sets or file sets. The consumer
     * still checks license, subject, geometry and freshness for each file. */
    fun assemble(
        file:File,now:Long,ttl:Long,read:(String)->Pair<Long,JsonObject>?
    ):JsonObject? {
        if (wanted.isEmpty() || !file.isFile) return null
        return try {
            val origins=mutableMapOf<String,Pair<Long,Map<String,Pair<String,JsonObject>>>>()
            val result=linkedMapOf<String,JsonObject>()
            RandomAccessFile(file,"r").use { db ->
                val bucket=Bucket(db)
                for (name in wanted) {
                    if (!bucket.select(key(name))) return null
                    val time=bucket.time
                    if (time !in 1..now || now-time>=ttl) return null
                    val source=bucket.origin()
                    val cached=origins.getOrPut(source) {
                        val (stamp,data)=read(source) ?: return null
                        if (apiError(data)!=null) return null
                        stamp to rows(data).filterKeys { it in wanted }
                    }
                    if (cached.first!=time) return null
                    val (id,row)=cached.second[name] ?: return null
                    if ("missing" in row || "invalid" in row || "redirects" in row) return null
                    if (files && ("imageinfo" !in row || row.str("pageid")!=id)) return null
                    if (result.put(id,row)!=null) return null
                }
            }
            if (files) JsonObject(mapOf("query" to JsonObject(mapOf("pages" to JsonObject(result)))))
            else JsonObject(mapOf("entities" to JsonObject(result)))
        } catch (_:IOException) {
            null
        } catch (_:IllegalArgumentException) {
            null
        }
    }

    companion object {
        // Digest + capture time + response key. At most 8192 * 72 bytes.
        private const val ROW=72
        private const val hex="0123456789abcdef"
        private val digest=Regex("[0-9a-f]{64}")
        private val entity=Regex("[QM][1-9][0-9]{0,13}")
        private const val commons="commons.wikimedia.org"

        internal fun index(directory:File)=File(directory,"rows61.bin")

        internal fun request(url:URI):PublicRecords? {
            val host=url.host
            if (host!=commons && host!="www.wikidata.org" || url.path!="/w/api.php" || url.scheme!="https" ||
                url.userInfo!=null || url.port!=-1 || url.fragment!=null) return null
            val query=url.rawQuery ?: return null
            val fields=query.split('&')
            val selectors=fields.filter { it.startsWith("generator=") || it.startsWith("titles=") || it.startsWith("ids=") }
            val selector=selectors.singleOrNull() ?: return null
            val profile=fields.takeWhile { it!=selector }.joinToString("&")
            val photos=host==commons && profile=="format=json&maxlag=5&action=query&"+METADATA
            val ids="action=wbgetentities" in fields && selector.startsWith("ids=") &&
                fields.any { it.startsWith("props=") }
            if (!photos && !ids) return null
            val wanted=when {
                selector.startsWith("generator=") && photos -> emptyList()
                fields.last()!=selector || photos!=selector.startsWith("titles=") -> return null
                else -> {
                    val decoded=runCatching { URLDecoder.decode(selector.substringAfter('='),"UTF-8") }.getOrNull() ?: return null
                    val names=decoded.split('|')
                    if (names.size !in 1..50 || names.any { it.isEmpty() || it.any(Char::isISOControl) }) return null
                    if (photos) {
                        if (names.any { !it.startsWith("File:") || it.length>260 }) return null
                        names.map { it.replace('_',' ') }.distinct()
                    } else {
                        if (names.any { !it.matches(entity) }) return null
                        names.distinct()
                    }
                }
            }
            return PublicRecords(host+"\n"+profile,photos,wanted)
        }
    }
}
