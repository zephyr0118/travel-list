package com.example.tripexecutor.provider

import android.content.Context
import androidx.core.content.edit
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun Context.autoRoutesEnabled() = getSharedPreferences("layers04", 0)
    .getBoolean("routes61", false)

/** WGS84 only. Visible legs and authorised trip planning share a read-only
 * route cache. No names, user notes or itinerary identifiers are retained. */
class OpenAtlas(private val context: Context) {
    private companion object {
        const val DAY = 86_400_000L
        const val ROUTING = "routing.openstreetmap.de"
        const val SEARCH = "nominatim.openstreetmap.org"
        const val TILES = "tile.openstreetmap.org"
        val hosts = listOf(ROUTING, SEARCH, TILES).associateWith { Host() }
        val pairs = Array(32) { Mutex() }
        val lines = MutableStateFlow<Map<RoadKey, RouteResult>>(emptyMap())
        val noWalk by lazy { android.util.LruCache<RoadKey, Boolean>(256) }
        val failures by lazy { android.util.LruCache<RoadKey, Long>(256) }
    }

    private class Host {
        val lock = Mutex()
        var last = -1_150L
    }

    private val prefs = context.getSharedPreferences("atlas_cooldown", 0)
    internal val roads = lines.asStateFlow()

    /** Imported receipts use the exact same WGS84 endpoints and mode as
     * map and timeline queries. Never replace a newer local measurement. */
    internal fun acceptPublicRoad(key:RoadKey,route:RouteResult)=synchronized(lines) {
        val now=System.currentTimeMillis()
        val old=lines.value[key]
        if(route.source=="云端 OSM" && now-route.checkedAt in 0L until DAY &&
            (old==null || old.checkedAt<route.checkedAt) && route.points.size>=2)
            publish(key,route)
    }

    private fun publish(key: RoadKey, route: RouteResult): RouteResult = synchronized(lines) {
        val next = LinkedHashMap(lines.value)
        next.remove(key)
        next[key] = route
        var points = next.values.sumOf { it.points.size }
        while (next.size > 1 && (next.size > 384 || points > 90_000)) {
            points -= next.remove(next.keys.first())!!.points.size
        }
        lines.value = next
        route
    }

    private fun file(url: String): File {
        val id = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(context.cacheDir, "atlas/$id")
    }

    private fun cached(file: File, ttl: Long): ByteArray? {
        if (!file.isFile || file.length() !in 1..2_000_000 ||
            System.currentTimeMillis() - file.lastModified() !in 0 until ttl) return null
        return try { file.readBytes() } catch (_: IOException) { null }
    }

    private fun save(file: File, bytes: ByteArray) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File.createTempFile("geo", ".tmp", file.parentFile)
            try {
                tmp.writeBytes(bytes)
                tmp.renameTo(file)
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        } catch (_: IOException) {
            // A full cache must not discard an otherwise usable response.
        }
    }

    private suspend fun download(url: String, automatic: Boolean = false): ByteArray {
        val endpoint = URL(url)
        require(endpoint.protocol == "https" && endpoint.host in hosts)
        val host = hosts.getValue(endpoint.host)
        return host.lock.withLock {
            val now = System.currentTimeMillis()
            if (prefs.getLong(endpoint.host, 0L) > now) throw IOException("地图服务暂时限流")
            delay((host.last + 1_150 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            val job = currentCoroutineContext()
            job.ensureActive()
            if (automatic && !context.autoRoutesEnabled()) throw IOException("自动路网查询已关闭")
            host.last = SystemClock.elapsedRealtime()
            val c = endpoint.openConnection() as HttpsURLConnection
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { runCatching { c.disconnect() } }
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 6_500
                    c.readTimeout = 10_000
                    c.setRequestProperty("User-Agent", "AlongAndroid/6.1 (https://github.com/zephyr0118/travel-list)")
                    c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.5")
                    val status = c.responseCode
                    if (status == 429 || status == 403 || status in 500..599) {
                        val seconds = c.getHeaderField("Retry-After")?.toLongOrNull()
                        val base = System.currentTimeMillis()
                        val end = seconds?.let { base + it.coerceIn(1L, 604800L) * 1000 } ?:
                            c.getHeaderFieldDate("Retry-After", 0L).takeIf { it > base } ?:
                            (base + if (status < 500) 3_600_000 else 90_000)
                        prefs.edit { putLong(endpoint.host, end) }
                    }
                    if (status != 200) throw IOException("地图服务 HTTP $status")
                    val type = c.contentType.orEmpty().substringBefore(';').lowercase()
                    if (endpoint.host == TILES && type != "image/png" ||
                        endpoint.host != TILES && type !in setOf("application/json", "application/geo+json"))
                        throw IOException("地图服务返回格式异常")
                    val out = java.io.ByteArrayOutputStream()
                    c.inputStream.use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            job.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (out.size() + n > 2_000_000) throw IOException("地图数据过大")
                            out.write(buffer, 0, n)
                        }
                    }
                    continuation.resumeWith(Result.success(out.toByteArray()))
                } catch (e: Exception) {
                    continuation.resumeWith(Result.failure(e))
                } finally {
                    c.disconnect()
                }
            }
        }
    }

    suspend fun find(query: String): List<PlaceResult> = withContext(Dispatchers.IO) {
        require(query.isNotBlank())
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://$SEARCH/search?q=$q&format=jsonv2&limit=5"
        val cache = file(url)
        cached(cache, DAY)?.let { bytes ->
            try { return@withContext osmPlaces(bytes) }
            catch (_: IllegalArgumentException) { cache.delete() }
        }
        val bytes = download(url)
        osmPlaces(bytes).also { save(cache, bytes) }
    }

    private suspend fun osrm(key: RoadKey, cacheOnly: Boolean, automatic: Boolean): RouteResult {
        val now = System.currentTimeMillis()
        lines.value[key]?.takeIf { it.source == "OSRM" && now - it.checkedAt in 0 until DAY }
            ?.let { return it.copy(cached = true) }
        val url = key.url()
        val cache = file(url)
        cached(cache, DAY)?.let { data ->
            try { return publish(key, parseOsrm(data, key, true, cache.lastModified())) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { cache.delete() }
        }
        if (cacheOnly) throw java.io.FileNotFoundException()
        if (automatic && (failures.get(key) ?: 0) > now) throw IOException("这段暂未查到路线")
        try {
            val data = download(url, automatic)
            val route = parseOsrm(data, key, false, System.currentTimeMillis())
            save(cache, data)
            failures.remove(key)
            return publish(key, route)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (!automatic || context.autoRoutesEnabled())
                failures.put(key, System.currentTimeMillis() + if (e is IOException) 90_000 else 3_600_000)
            throw e
        }
    }

    /** Explicit user action; cacheOnly=true never opens a connection. */
    suspend fun routes(a: GeoPoint, b: GeoPoint, mode: String, cacheOnly: Boolean = false): RouteResult =
        withContext(Dispatchers.IO) {
            val key = RoadKey(a, b, mode)
            pairs[key.hashCode().mod(pairs.size)].withLock { osrm(key, cacheOnly, false) }
        }

    /** Used by the current map, visible rows and planning tools. Local-only
     * queries never open a network connection. No itinerary edits here. */
    internal suspend fun suggest(key: RoadKey, publicPair: Boolean, allowRemote: Boolean): RouteResult? =
        withContext(Dispatchers.IO) {
            pairs[key.hashCode().mod(pairs.size)].withLock {
                lines.value[key]?.takeIf {
                    it.source !in setOf("OSRM","云端 OSM") || System.currentTimeMillis() - it.checkedAt in 0 until DAY
                }?.let { return@withLock it }
                try { return@withLock osrm(key, true, false) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* no usable cached route */ }
                if (key.mode == "步行" && noWalk.get(key) == null) {
                    val local = WalkAtlas.around(context, key.from, key.to)?.route(key.from, key.to)
                    if (local != null) {
                        return@withLock publish(key, RouteResult(local.points, local.minutes, local.metres, true,
                            "离线 OSM", startOffset = local.startOffset, endOffset = local.endOffset,
                            stairs = local.stairs, slopes = local.slopes))
                    }
                    noWalk.put(key, true)
                }
                if (!publicPair || !allowRemote || !context.autoRoutesEnabled() ||
                    (failures.get(key) ?: 0L) > System.currentTimeMillis()) return@withLock null
                try { osrm(key, false, true) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
        }

    suspend fun tile(z: Int, x: Int, y: Int): Bitmap? = withContext(Dispatchers.IO) {
        if (z !in 0..19 || x !in 0 until (1 shl z) || y !in 0 until (1 shl z)) return@withContext null
        try {
            val url = "https://$TILES/$z/$x/$y.png"
            val cache = file(url)
            val bytes = cached(cache, 10 * DAY) ?: download(url).also { save(cache, it) }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
}
