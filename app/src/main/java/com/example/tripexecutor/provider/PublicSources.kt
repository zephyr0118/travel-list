package com.example.tripexecutor.provider

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import com.example.tripexecutor.data.fingerprint
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.*
import java.net.*
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.net.ssl.HttpsURLConnection

internal const val DAY_MS = 86_400_000L
internal class SourceFailure(val issue: PlaceIssue, val until: Long = 0, val status: Int = 0) :
    IOException(issue.name)

internal fun retryTime(header: String?, now: Long, fallback: Long): Long {
    val value = header?.trim()
    val seconds = value?.toLongOrNull()?.takeIf { it >= 0 }
    val date = if (seconds == null && value != null) runCatching {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull() else null
    return when {
        seconds != null -> now + seconds.coerceAtMost((Long.MAX_VALUE-now)/1000)*1000L
        date != null -> date
        else -> now+fallback
    }.coerceAtLeast(now+5_000)
}

internal fun Throwable.placeIssue(): PlaceIssue = when (this) {
    is CancellationException -> throw this
    is SourceFailure -> issue
    is SocketTimeoutException -> PlaceIssue.TIMEOUT
    is UnknownHostException, is NoRouteToHostException, is ConnectException -> PlaceIssue.OFFLINE
    else -> PlaceIssue.UNAVAILABLE
}

/** A host may still serve license and category records during a search
 * outage. Search, geosearch and entity search share the host's search pause. */
private val searchRequests=setOf("generator=search","generator=geosearch","list=search",
    "list=geosearch","action=wbsearchentities")
internal fun sourceService(url:URI):String =
    if (url.rawQuery.orEmpty().split('&').any { it in searchRequests }) url.host+"/search" else url.host

data class PublicSourceHealth(val service:String,val issue:PlaceIssue,val retryAt:Long)

internal fun responseIssue(status:Int,image:Boolean):PlaceIssue = when {
    status==429 || status==503 -> PlaceIssue.LIMITED
    image && status in setOf(404,410) -> PlaceIssue.NO_IMAGE
    status in setOf(400,401,403,404,405,406,410,413,414,415,422,451) -> PlaceIssue.DECLINED
    else -> PlaceIssue.UNAVAILABLE
}

internal fun servicePause(issue:PlaceIssue,attempt:Int,status:Int,server:String?,now:Long):Long {
    val backoff=when {
        status in setOf(401,403,451) -> DAY_MS
        issue==PlaceIssue.SEARCH_BUSY -> 180_000L shl attempt.coerceIn(0,5)
        status==429 -> 60_000L shl attempt.coerceIn(0,7)
        status>=500 -> 15_000L shl attempt.coerceIn(0,7)
        else -> 30_000L shl attempt.coerceIn(0,5)
    }
    return maxOf(now+backoff,retryTime(server,now,backoff))
}

internal fun apiError(value:JsonObject):String? {
    val entry=value["error"] ?: (value["errors"] as? JsonArray)?.firstOrNull() ?: return null
    val code=((entry as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull
    return code?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,60}")) } ?: "other"
}

/** Public GETs only. One request at a time per host, conditional revalidation,
 * no ambient login or redirect handling. Only validated public JSON is cached.
 * Host cooldowns survive a process restart and never block another host. */
internal object PublicSources {
    private val allowed = setOf("www.wikidata.org","zh.wikipedia.org","en.wikipedia.org","ko.wikipedia.org","ja.wikipedia.org",
        "commons.wikimedia.org","upload.wikimedia.org","thumb.wikimedia.org","api.openverse.org",
        "api.open-meteo.com","www.szmuseum.com","www.nanhaimuseum.org","zh.wikivoyage.org")
    private val queues = ConcurrentHashMap<String,Mutex>()
    private val last = ConcurrentHashMap<String,Long>()
    private val connected = ConcurrentHashMap.newKeySet<String>()
    private val blocked = ConcurrentHashMap<String,PublicSourceHealth>()
    private val attempts = ConcurrentHashMap<String,AtomicInteger>()
    // Host, result and duration only. Never collect URLs, titles, coordinates,
    // request bodies or exception messages in instrumentation diagnostics.
    @Volatile internal var observe: ((String,String,Long)->Unit)? = null
    internal val requests = AtomicInteger()
    internal val hits = AtomicInteger()
    internal val joinedHits = AtomicInteger()
    private const val AGENT = "AlongAndroid/6.1 (https://github.com/zephyr0118/travel-list; public POI research)"
    private const val MAX_JSON = 2_500_000

    private data class Response(val body:ByteArray,val etag:String,val modified:String,val time:Long,val json:JsonObject?=null)

    private fun state(ctx: Context) = ctx.getSharedPreferences("public_sources61",0)
    private fun directory(ctx: Context) = File(ctx.cacheDir,"public61/metadata")

    private fun read(file: File): Response? {
        if (!file.isFile || file.length() > MAX_JSON+65_536) return null
        return runCatching {
            DataInputStream(GZIPInputStream(AtomicFile(file).openRead())).use { input ->
                val time = input.readLong()
                val etag = input.readUTF()
                val modified = input.readUTF()
                val length = input.readInt()
                require(length in 1..MAX_JSON)
                val body = ByteArray(length)
                input.readFully(body)
                require(input.read() == -1)
                Response(body,etag,modified,time)
            }
        }.getOrNull()
    }
    private fun write(file: File, row: Response) {
        file.parentFile?.mkdirs()
        val out = AtomicFile(file)
        val handle = out.startWrite()
        try {
            // Closing the gzip stream frees its native deflater. Keep the
            // underlying stream open until AtomicFile has synced the write.
            val zip = GZIPOutputStream(object:FilterOutputStream(handle) { override fun close()=flush() })
            val data = DataOutputStream(zip)
            data.writeLong(row.time)
            data.writeUTF(row.etag.take(1024))
            data.writeUTF(row.modified.take(128))
            data.writeInt(row.body.size)
            data.write(row.body)
            zip.close()
            out.finishWrite(handle)
        } catch (e: Exception) {
            out.failWrite(handle)
            throw e
        }
    }
    internal fun trim(ctx: Context, bytes: Long = 40L*1024*1024) {
        val index=PublicRecords.index(directory(ctx))
        if (bytes<=0) index.delete()
        val files = directory(ctx).listFiles()?.filter { it.name.endsWith(".gz") } ?: return
        var total = index.length()+files.sumOf { it.length() }
        if (total < bytes) return
        for (file in files.sortedBy { it.lastModified() }) {
            val len = file.length()
            if (file.delete()) total -= len
            if (total <= bytes) break
        }
    }

    private fun pause(ctx:Context?,service:String,header:String?,status:Int,issue:PlaceIssue):Nothing {
        val attempt=attempts.getOrPut(service) {
            AtomicInteger(ctx?.let { state(it).getLong("attempt:"+service,0L).coerceIn(0,7).toInt() } ?: 0)
        }.getAndIncrement()
        val retry=servicePause(issue,attempt,status,header,System.currentTimeMillis())
        blocked[service]=PublicSourceHealth(service,issue,retry)
        if (ctx!=null) state(ctx).edit().putLong(service,retry).putString("reason:"+service,issue.name)
            .putLong("attempt:"+service,(attempt+1).coerceAtMost(7).toLong()).apply()
        throw SourceFailure(issue,retry,status)
    }

    private fun active(ctx:Context?,service:String,now:Long):PublicSourceHealth? {
        val live=blocked[service]
        val stored=ctx?.let { state(it).getLong(service,0L) } ?: 0L
        if (live!=null && live.retryAt>=stored && live.retryAt>now) return live
        if (ctx==null || stored<=now) return null
        val reason=state(ctx).getString("reason:"+service,null)
        val issue=PlaceIssue.entries.firstOrNull { it.name==reason } ?:
            if (service.endsWith("/search")) PlaceIssue.SEARCH_BUSY else PlaceIssue.LIMITED
        return PublicSourceHealth(service,issue,stored)
    }
    fun health(ctx:Context):List<PublicSourceHealth> {
        val now=System.currentTimeMillis()
        return allowed.flatMap { listOfNotNull(active(ctx,it,now),active(ctx,it+"/search",now)) }
            .sortedBy { it.retryAt }
    }

    private fun healthy(ctx:Context?,service:String) {
        attempts.remove(service)
        blocked.remove(service)
        if (ctx!=null && state(ctx).getLong(service,0L)>0L) state(ctx).edit().remove(service)
            .remove("reason:"+service).remove("attempt:"+service).apply()
    }

    private fun parse(row:Response)=Json.parseToJsonElement(row.body.decodeToString()).jsonObject
    private fun uri(link: String): URI = URI(link).also {
        require(it.scheme == "https" && it.userInfo == null && it.port == -1 && it.host in allowed &&
            it.fragment == null && it.normalize() == it && it.path.split('/').none { v -> v==".." || v=="." })
    }
    private suspend fun fetch(ctx:Context?,u:URI,mime:String,limit:Int,previous:Response?,checkJson:Boolean=false):Response {
        val host=u.host
        val scope=sourceService(u)
        val checked=System.currentTimeMillis()
        active(ctx,host,checked)?.let { throw SourceFailure(it.issue,it.retryAt) }
        if (scope!=host) active(ctx,scope,checked)?.let { throw SourceFailure(it.issue,it.retryAt) }
        val wait = when(host) { "api.openverse.org" -> 3000L; "www.wikidata.org" -> 1800L; else -> 1100L }
        delay(((last[host] ?: -wait)+wait-SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        currentCoroutineContext().ensureActive()
        if (ctx!=null && !ctx.publicInfoEnabled()) throw SourceFailure(PlaceIssue.DISABLED)
        last[host] = SystemClock.elapsedRealtime()
        val connection = u.toURL().openConnection() as HttpsURLConnection
        var result = "interrupted"
        val started = SystemClock.elapsedRealtime()
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            // Android may try several addresses individually on a cold host.
            // Bound each initial connect, not the time allowed to read media.
            connection.connectTimeout = if (host in connected) 7000 else 3000
            connection.readTimeout = 12500
            connection.setRequestProperty("User-Agent",AGENT)
            connection.setRequestProperty("Accept",if (mime=="image/") "image/jpeg,image/png,image/webp" else mime)
            if (!previous?.etag.isNullOrBlank()) connection.setRequestProperty("If-None-Match",previous?.etag)
            if (!previous?.modified.isNullOrBlank()) connection.setRequestProperty("If-Modified-Since",previous?.modified)
            requests.incrementAndGet()
            val status = connection.responseCode
            result = status.toString()
            connected.add(host)
            val now = System.currentTimeMillis()
            val server=connection.getHeaderField("Retry-After")
            if (status==304 && previous!=null) {
                healthy(ctx,host)
                if (scope!=host) healthy(ctx,scope)
                return previous.copy(time=now)
            }
            if (status!=200) {
                val issue=responseIssue(status,mime=="image/")
                if (status in setOf(401,403,429,451) || status>=500 || server!=null)
                    pause(ctx,host,server,status,issue)
                throw SourceFailure(issue,status=status)
            }
            if (!connection.contentType.orEmpty().startsWith(mime,true) || connection.contentLengthLong>limit)
                throw SourceFailure(if (mime=="image/") PlaceIssue.DOWNLOAD else PlaceIssue.UNAVAILABLE)
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16_384)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (output.size()+n>limit) throw SourceFailure(PlaceIssue.UNAVAILABLE)
                    output.write(buffer,0,n)
                }
            }
            currentCoroutineContext().ensureActive()
            if (ctx!=null && !ctx.publicInfoEnabled()) throw SourceFailure(PlaceIssue.DISABLED)
            val row=Response(output.toByteArray(),connection.getHeaderField("ETag").orEmpty(),
                connection.getHeaderField("Last-Modified").orEmpty(),now)
            val parsed=if (checkJson) try { parse(row) } catch (e:IllegalArgumentException) {
                result="BAD_JSON"
                throw SourceFailure(PlaceIssue.UNAVAILABLE)
            } else null
            val code=parsed?.let(::apiError)
            if (code!=null) {
                // HTTP 200 can still carry an API refusal. One wire request
                // yields one observation and never resets its own retry count.
                result="API_"+code
                if (code=="cirrussearch-too-busy-error")
                    pause(ctx,if (server==null) host+"/search" else host,server,503,PlaceIssue.SEARCH_BUSY)
                if (code in setOf("maxlag","ratelimited","readonly") || server!=null)
                    pause(ctx,host,server,429,PlaceIssue.LIMITED)
                throw SourceFailure(PlaceIssue.UNAVAILABLE)
            }
            healthy(ctx,host)
            if (scope!=host) healthy(ctx,scope)
            return row.copy(json=parsed)
        } catch (e: IOException) {
            // One unreachable host must not stall every subsequent stop.
            // Distinguish a transport outage from a server Retry-After.
            if (e !is SourceFailure) {
                val issue=e.placeIssue()
                result=issue.name
                connected.remove(host)
                pause(ctx,host,null,0,issue)
            }
            throw e
        } finally {
            connection.disconnect()
            observe?.invoke(host,result,SystemClock.elapsedRealtime()-started)
        }
    }
    suspend fun bytes(link: String,mime: String,max: Int,ctx: Context? = null): ByteArray {
        val u = uri(link)
        return queues.getOrPut(u.host){ Mutex() }.withLock { fetch(ctx,u,mime,max,null).body }
    }
    suspend fun json(ctx: Context, link: String, generation:Long): JsonObject {
        val u = uri(link)
        val directory=directory(ctx)
        val key=link.encodeToByteArray().fingerprint()
        val fp=File(directory,key+".gz")
        val records=PublicRecords.request(u)
        val index=PublicRecords.index(directory)
        return queues.getOrPut(u.host){ Mutex() }.withLock {
            publicWrites.check(generation)
            if (!ctx.publicInfoEnabled()) throw SourceFailure(PlaceIssue.DISABLED)
            // Conditional GET can legitimately return 304. A corrupt cached
            // body or API error must never become a revalidated success.
            val now=System.currentTimeMillis()
            val cached = read(fp)?.takeIf { it.time in 1..now }?.let { prior ->
                runCatching { parse(prior) }.getOrNull()?.takeIf { apiError(it)==null }?.let { prior.copy(json=it) }
            }
            val ttl = if ("action=wbgetentities" in link) 7*DAY_MS else DAY_MS
            var superseded=false
            if (cached?.json!=null && now-cached.time<ttl) {
                // Backfill older entries only when actually read. No cache
                // directory scan or migration runs during app startup.
                if (records!=null) superseded=publicWrites.save(generation) {
                    runCatching { records.remember(index,key,cached.time,cached.json) }.getOrDefault(false)
                }
                if (!superseded) {
                    publicWrites.check(generation)
                    if (!ctx.publicInfoEnabled()) throw SourceFailure(PlaceIssue.DISABLED)
                    hits.incrementAndGet()
                    return@withLock cached.json
                }
            }
            fun lookup(origin:String):Pair<Long,JsonObject>? {
                if (origin==key && cached?.json!=null) return cached.time to cached.json
                return read(File(directory,origin+".gz"))?.let { stored ->
                    runCatching { stored.time to parse(stored) }.getOrNull()
                }
            }
            val joined=records?.assemble(index,now,ttl,::lookup)
                ?: if (superseded && cached?.json!=null)
                    records?.refreshedPage(index,now,ttl,cached.json,::lookup) else null
            if (joined!=null) {
                publicWrites.check(generation)
                if (!ctx.publicInfoEnabled()) throw SourceFailure(PlaceIssue.DISABLED)
                hits.incrementAndGet()
                joinedHits.incrementAndGet()
                return@withLock joined
            }
            // Do not let a conditional request reactivate an old license
            // when another query already replaced or removed the file.
            val row = fetch(ctx,u,"application/json",MAX_JSON,if (superseded) null else cached,checkJson=true)
            val value = row.json ?: parse(row)
            publicWrites.save(generation) {
                if (!ctx.publicInfoEnabled()) throw SourceFailure(PlaceIssue.DISABLED)
                runCatching {
                    write(fp,row)
                    records?.remember(index,key,row.time,value)
                }
                if (requests.get() % 64 == 0) runCatching { trim(ctx) }
            }
            value
        }
    }
}
