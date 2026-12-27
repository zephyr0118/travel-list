package com.example.tripexecutor.provider

import android.content.Context
import android.graphics.BitmapFactory
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Numeric layout evidence only. Do not persist, log or send recognized text. */
internal data class TextCoverage(
    val lines:Int,val characters:Int,val percent:Int,val largest:Int,val mutedPanel:Boolean=false
) {
    val decision:TextDecision get()=when {
        percent>=30 && characters>=6 || percent>=13 && lines>=5 && characters>=26 ||
            largest>=15 && characters>=4 || mutedPanel && percent>=4 && lines>=2 && characters>=10 -> TextDecision.EXCLUDE
        percent>=8 && characters>=4 || percent>=5 && characters>=10 -> TextDecision.LOWER
        else -> TextDecision.KEEP
    }
}

internal enum class TextDecision(val adjustment:Int) { KEEP(0),LOWER(-18),EXCLUDE(-100) }

/** These bytes are already verified public Commons thumbnails. Private uploads,
 * guide attachments, notes and itinerary data never enter this path. */
internal object PublicPhotoText {
    private val lock=Mutex()
    // Model startup is far slower than inference on an emulator. Serialize
    // local work and reuse the model briefly, without retaining any bitmaps.
    private class Engine {
        val reader=TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private var engine:Engine?=null
    private val lifecycle=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var release:Job?=null
    private fun releaseWhenIdle() {
        release?.cancel()
        release=lifecycle.launch {
            delay(45_000)
            lock.withLock {
                runCatching { engine?.reader?.close() }
                engine=null
                release=null
            }
        }
    }
    private val contentId=Regex("[a-zA-Z0-9]{24,64}")
    private fun store(ctx:Context)=ctx.getSharedPreferences("public_photo_layout61",0)
    private fun key(claim:ImageClaim)=claim.sha1.takeIf(contentId::matches)?.let { "2|"+claim.id+"|"+it }

    fun previous(ctx:Context,claim:ImageClaim):TextDecision? {
        val id=key(claim) ?: return null
        val code=store(ctx).getString(id,null) ?: return null
        return TextDecision.entries.firstOrNull { it.name==code }
    }

    suspend fun assess(ctx:Context,claim:ImageClaim,bytes:ByteArray,mutedPanel:Boolean,generation:Long):TextDecision {
        previous(ctx,claim)?.let { return it }
        val vote=inspect(bytes,mutedPanel)?.decision ?: return TextDecision.KEEP
        if (!ctx.publicInfoEnabled()) throw SourceFailure(PlaceIssue.DISABLED)
        key(claim)?.let { id ->
            publicWrites.save(generation) {
                val prefs=store(ctx)
                // Metadata only. A bounded cache also covers rejected downloads.
                if (prefs.all.size>=4096) prefs.edit().clear().apply()
                prefs.edit().putString(id,vote.name).apply()
            }
        }
        return vote
    }

    fun clear(ctx:Context) { store(ctx).edit().clear().apply() }

    suspend fun inspect(bytes:ByteArray,mutedPanel:Boolean=false):TextCoverage?=withContext(Dispatchers.IO) {
        lock.withLock {
            currentCoroutineContext().ensureActive()
            val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            if (options.outWidth !in 240..6400 || options.outHeight !in 180..6400 ||
                options.outWidth.toLong()*options.outHeight>12_500_000) return@withLock null
            options.inJustDecodeBounds=false
            options.inSampleSize=1
            while (maxOf(options.outWidth,options.outHeight)/options.inSampleSize>720) options.inSampleSize*=2
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options) ?: return@withLock null
            try {
                val reader=(engine ?: Engine().also { engine=it }).reader
                try {
                    val result=Tasks.await(reader.process(InputImage.fromBitmap(bitmap,0)))
                    currentCoroutineContext().ensureActive()
                    val area=bitmap.width*bitmap.height
                    var count=0
                    var chars=0
                    var total=0
                    var largest=0
                    for (block in result.textBlocks) for (line in block.lines) {
                        val box=line.boundingBox ?: continue
                        val glyphs=line.text.count(Char::isLetterOrDigit)
                        if (glyphs<2) continue
                        val width=box.right.coerceIn(0,bitmap.width)-box.left.coerceIn(0,bitmap.width)
                        val height=box.bottom.coerceIn(0,bitmap.height)-box.top.coerceIn(0,bitmap.height)
                        if (width<=0 || height<=0) continue
                        val footprint=width*height
                        count++
                        chars+=glyphs
                        total=minOf(area,total+footprint)
                        largest=maxOf(largest,footprint)
                    }
                    TextCoverage(count,chars,100*total/area,100*largest/area,mutedPanel)
                } finally { releaseWhenIdle() }
            } catch (e:CancellationException) {
                throw e
            } catch (_:Exception) {
                // No remote fallback and no negative cache on recognition failure.
                null
            } finally { bitmap.recycle() }
        }
    }
}
