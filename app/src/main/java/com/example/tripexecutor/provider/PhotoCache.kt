package com.example.tripexecutor.provider

import android.content.Context
import android.graphics.BitmapFactory
import androidx.core.content.FileProvider
import com.example.tripexecutor.data.fingerprint
import com.example.tripexecutor.data.guideAsset
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

private val shaPattern = Regex("[0-9a-f]{64}")
private fun Context.mediaDir() = File(filesDir,"attachments/public61")
private fun OpenPhoto.local(ctx: Context): File {
    require(image.matches(shaPattern))
    return if (legacy) ctx.guideAsset(image) else File(ctx.mediaDir(),image)
}
fun OpenPhoto.uri(ctx: Context): String = FileProvider.getUriForFile(ctx,ctx.packageName+".files",local(ctx)).toString()

internal fun OpenPhoto.storedSize(ctx:Context)=if(!legacy && available(ctx,true))local(ctx).length() else 0L

internal fun OpenPhoto.available(ctx: Context,verify:Boolean=false): Boolean {
    if (!image.matches(shaPattern) || !cropAllowed || !redistribution || commonsFile(page)==null) return false
    if (PhotoReview.load(ctx)?.excludes(entity,sourceHash,image)!=false) return false
    val file = local(ctx)
    if (!file.isFile || (if (bytes>0) file.length()!=bytes.toLong() else file.length()<=0)) return false
    return legacy || PhotoCache.intact(file,image,verify)
}

/** Downloads, OCR and public lookups can take several minutes. A user clearing
 * the media cache invalidates outstanding writes without waiting for the network.
 * Only short file and preference transactions run under the writer lock. */
internal class ClearedPublicCache : CancellationException("Public media cache cleared")
internal class CacheWrites {
    private val lock=Mutex()
    @Volatile private var epoch=0L
    fun generation()=epoch
    fun check(expected:Long) {
        if (expected!=epoch) throw ClearedPublicCache()
    }
    suspend fun <T> save(expected:Long,operation:()->T):T=lock.withLock {
        currentCoroutineContext().ensureActive()
        check(expected)
        operation()
    }
    suspend fun <T> clear(operation:()->T):T=lock.withLock {
        currentCoroutineContext().ensureActive()
        epoch++
        operation()
    }
}
internal val publicWrites=CacheWrites()

/** Keep public media in a separate directory. Clearing it can never delete a guide
 * attachment or a private picture, even if two images have the same SHA-256. */
internal object PhotoCache {
    private data class Integrity(val size:Long,val modified:Long,val sha256:String)
    private val fingerprints=LinkedHashMap<String,Integrity>(16,.75f,true)
    // Hash at most once per file generation on background lookup. Never read
    // image bytes synchronously just because Compose or the map recomposed.
    internal fun intact(file:File,expected:String,verify:Boolean):Boolean {
        val size=file.length()
        if (size !in 1..MAX_BYTES.toLong()) return false
        val changed=file.lastModified()
        val key=file.absolutePath
        val known=synchronized(fingerprints) { fingerprints[key] }
        if (known!=null && known.size==size && known.modified==changed) return known.sha256==expected
        if (!verify) return true
        val actual=try { file.readBytes().fingerprint() } catch (_: java.io.IOException) { return false }
        if (file.length()!=size || file.lastModified()!=changed) return false
        synchronized(fingerprints) {
            fingerprints[key]=Integrity(size,changed,actual)
            while (fingerprints.size>768) fingerprints.remove(fingerprints.keys.first())
        }
        return expected==actual
    }
    private const val MAX_CACHE = 160L*1024*1024
    internal const val MAX_BYTES = 3_500_000
    private var additions=0
    internal suspend fun accept(ctx:Context,photo:OpenPhoto,bytes:ByteArray,generation:Long):OpenPhoto {
        require(bytes.size in 1..MAX_BYTES && bytes.fingerprint()==photo.image &&
            photo.cropAllowed && photo.redistribution && commonsFile(photo.page)!=null)
        require(PhotoReview.load(ctx)?.excludes(photo.entity,photo.sourceHash,photo.image)==false)
        val sample=visual(bytes)
        val checked=photo.copy(bytes=bytes.size,visualHash=sample.edges,toneHash=sample.tone,
            displayScore=photo.confidence+sample.light,lightAdjustment=sample.light)
        val task=currentCoroutineContext()
        publicWrites.save(generation){
            check(ctx.publicInfoEnabled())
            val target=checked.local(ctx)
            if(target.exists() && intact(target,checked.image,true))return@save
            val folder=ctx.mediaDir()
            check(folder.isDirectory || folder.mkdirs())
            val temp=File.createTempFile("cloud-thumb",".part",folder)
            try{
                temp.outputStream().use{it.write(bytes);it.fd.sync()}
                task.ensureActive()
                check(temp.renameTo(target))
                synchronized(fingerprints){fingerprints.remove(target.absolutePath)}
                if(++additions%12==0)trim(ctx,MAX_CACHE)
            }finally{temp.delete()}
        }
        return checked
    }
    internal fun visual(data: ByteArray): VisualSample {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data,0,data.size,options)
        if (options.outWidth !in 240..6400 || options.outHeight !in 180..6400 ||
            options.outWidth.toLong()*options.outHeight > 12_500_000 ||
            options.outMimeType !in setOf("image/jpeg","image/png","image/webp")) throw SourceFailure(PlaceIssue.DECODE)
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth,options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 256)
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        val bmp = BitmapFactory.decodeByteArray(data,0,data.size,options) ?: throw SourceFailure(PlaceIssue.DECODE)
        return try {
            val pixels=IntArray(bmp.width*bmp.height)
            bmp.getPixels(pixels,0,bmp.width,0,0,bmp.width,bmp.height)
            samplePhoto(pixels,bmp.width,bmp.height) ?: throw SourceFailure(PlaceIssue.DECODE)
        } finally { bmp.recycle() }
    }

    suspend fun add(ctx: Context,claim: ImageClaim,entity: String,vote: ImageVote,
                    existing: List<OpenPhoto>,generation:Long,cover:PublicCover?=null): OpenPhoto? {
        publicWrites.check(generation)
        if (vote.error!=null || claim.terms==null || cover?.samePicture(claim)==true || existing.any {
                it.sourceId==claim.id || it.file.fileKey()==claim.file.fileKey() ||
                    it.sourceHash.isNotBlank() && it.sourceHash==claim.sha1
            }) return null
        val checked=PublicPhotoText.previous(ctx,claim)
        if (checked==TextDecision.EXCLUDE) throw SourceFailure(PlaceIssue.WRONG_SUBJECT)
        val data = try { PublicSources.bytes(claim.preview,"image/",MAX_BYTES,ctx) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is SourceFailure && e.until>0 || e.placeIssue() in setOf(PlaceIssue.LIMITED,PlaceIssue.DISABLED,
                        PlaceIssue.TIMEOUT,PlaceIssue.OFFLINE,PlaceIssue.DECLINED,PlaceIssue.NO_IMAGE)) throw e
                throw SourceFailure(PlaceIssue.DOWNLOAD)
            }
        currentCoroutineContext().ensureActive()
        publicWrites.check(generation)
        val hash=data.fingerprint()
        // Distinct Commons records may yield byte-identical thumbnails.
        if (hash==cover?.sha256) return null
        if (PhotoReview.load(ctx)?.excludes(entity,claim.sha1,hash)!=false) throw SourceFailure(PlaceIssue.WRONG_SUBJECT)
        val visual = try { visual(data) } catch (_: Exception) { throw SourceFailure(PlaceIssue.DECODE) }
        val text=checked ?: if (visual.checkText) PublicPhotoText.assess(ctx,claim,data,visual.mutedPanel,generation) else TextDecision.KEEP
        if (text==TextDecision.EXCLUDE) throw SourceFailure(PlaceIssue.WRONG_SUBJECT)
        val adjustment=visual.light+text.adjustment
        val photo = OpenPhoto(hash,entity,claim.file,claim.page,claim.terms.by,
            claim.terms.label,claim.terms.terms,claim.width,claim.height,System.currentTimeMillis(),
            claim.original,claim.id,claim.sha1,visual.edges,vote.score.coerceAtMost(100),data.size,
            cropAllowed=true,redistribution=true,proof=vote.reason,preview=claim.preview,
            shotYear=claim.year,attribution=claim.terms.attribution,displayScore=vote.score+adjustment,
            toneHash=visual.tone,lightAdjustment=adjustment)
        if (existing.any { it.samePicture(photo) }) return null
        val task=currentCoroutineContext()
        publicWrites.save(generation) {
            if (!ctx.publicInfoEnabled()) throw SourceFailure(PlaceIssue.DISABLED)
            val target = photo.local(ctx)
            try {
                if (target.isFile && target.length()==data.size.toLong() && target.readBytes().fingerprint()==photo.image)
                    return@save
                val folder = ctx.mediaDir()
                folder.mkdirs()
                val temp = File.createTempFile("thumb",".part",folder)
                try {
                    temp.outputStream().use { it.write(data); it.fd.sync() }
                    task.ensureActive()
                    if (!temp.renameTo(target)) throw SourceFailure(PlaceIssue.STORAGE)
                    synchronized(fingerprints) {
                        fingerprints.remove(target.absolutePath)
                    }
                } finally { temp.delete() }
                if (++additions % 12 == 0) trim(ctx,MAX_CACHE)
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { throw SourceFailure(PlaceIssue.STORAGE) }
        }
        return photo
    }

    private fun trim(ctx: Context,budget: Long): Long {
        val files = ctx.mediaDir().listFiles()?.filter { it.isFile && (it.name.matches(shaPattern) || it.name.endsWith(".part")) }
            ?: return 0L
        val total = files.sumOf { it.length() }
        var removed = 0L
        if (total <= budget) return 0L
        val retained=if(budget>0)OfflinePins.protectedImages(ctx) else emptySet()
        for (file in files.sortedBy { it.lastModified() }) {
            if(file.name in retained)continue
            val length = file.length()
            if (file.delete()) removed+=length
            if (total-removed<=budget) break
        }
        return removed
    }
    /** Called only while publicWrites.clear() owns the writer. */
    fun clear(ctx: Context): Long {
        OfflinePins.clear(ctx)
        PublicPhotoText.clear(ctx)
        synchronized(fingerprints) { fingerprints.clear() }
        return trim(ctx,0L)
    }
}
