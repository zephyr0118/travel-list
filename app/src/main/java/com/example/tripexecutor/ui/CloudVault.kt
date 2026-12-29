package com.example.tripexecutor.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.example.tripexecutor.data.fingerprint
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.*

private val hex64=Regex("[0-9a-f]{64}")
private val userId=Regex("usr_[0-9a-f]{32}")
private val random=SecureRandom()

/** FileDescriptor.sync persists bytes. The rename or removal that commits
 * them is a directory operation and needs its own barrier on Android. */
internal fun File.syncCloudDirectory(){
    // The local JVM tests use a desktop temporary directory.
    if(android.os.Build.VERSION.SDK_INT==0)return
    check(isDirectory)
    val descriptor=Os.open(absolutePath,OsConstants.O_RDONLY,0)
    try{
        Os.fsync(descriptor)
    }catch(e:ErrnoException){
        // Some Android storage providers support file sync only.
        if(e.errno!=OsConstants.EINVAL && e.errno!=OsConstants.EOPNOTSUPP)throw e
    }finally{Os.close(descriptor)}
}

/** This structure deliberately has no generated toString or logging hooks. */
internal class CloudIdentity(val client:String,val account:String?=null,val token:String?=null) {
    init {
        require(hex64.matches(client))
        require(account==null && token==null || account!=null && userId.matches(account) &&
            token!=null && hex64.matches(token))
    }
    fun registered(reply:JsonObject):CloudIdentity {
        val registered=requireNotNull(reply.cloudString("accountId"))
        require(account==null || account==registered)
        require(reply.cloudLong("retentionDays")==7L)
        return CloudIdentity(client,registered,requireNotNull(reply.cloudString("accessToken")))
    }
}

@Serializable internal data class CloudOptions(
    val localOnly:Boolean=false,val model:String="auto",val approvedSessions:Set<String> = emptySet(),
    val revoked:Boolean=false,val revoking:Boolean=false,val approvedScopes:Map<String,String> = emptyMap(),
    val memory:String="",val alertEpoch:String="",val autoArt:Boolean=false,val fillSights:Boolean?=null,
    val priorityArt:Boolean=false,val artLimit:Int?=null
){
    override fun toString()="CloudOptions(redacted)"
}

/** Encrypt jobs with a per-account content key. Android Keystore wraps the
 * content key and installation credential together. Large screenshots never
 * cross a Keystore binder transaction and never land in a plaintext temp file.
 * Every filename is authenticated, including the owner namespace. */
internal class CloudVault private constructor(
    private val dir:File,private val master:SecretKey,private val key:SecretKey,
    initial:CloudIdentity?
) {
    @Volatile var identity:CloudIdentity?=initial
        private set
    val hasSegmentAuthorization get()=identity?.token!=null
    private val filename=Regex("[A-Za-z0-9_-]{1,140}")
    private var retained:Set<String>?=null
    private fun file(name:String)=File(dir,name).also{require(filename.matches(name))}

    @Synchronized fun persistIdentity(next:CloudIdentity?) {
        if(next!=null)check(retained==null && !options().revoked)
        if(next!=null && identity!=null)require(next.client==identity?.client)
        val record=buildJsonObject{
            put("key",java.util.Base64.getEncoder().encodeToString(key.encoded))
            next?.let{put("client",it.client);put("account",it.account);put("token",it.token)}
        }
        val bytes=record.toString().encodeToByteArray()
        seal(file("identity"),bytes,master)
        // Independent IV and filename-bound authentication. No plaintext
        // backup and no credential leaves this installation or account.
        seal(file("identity-recovery"),bytes,master)
        identity=next
    }
    @Synchronized fun ensureIdentity():CloudIdentity {
        val policy=options()
        check(!policy.revoked && !policy.revoking)
        return identity ?: CloudIdentity(ByteArray(32).apply(random::nextBytes).fingerprint())
            .also{persistIdentity(it)}
    }

    private fun bytes(name:String)=open(file(name),key)
    @Synchronized private fun save(name:String,value:ByteArray){
        // An IO write already dispatched when the user pressed revoke may
        // arrive after cleanup. Never let it resurrect the old task.
        if(name!="options")retained?.let{ids->check(ids.any{name.startsWith(it+"-")})}
        seal(file(name),value,key)
    }
    private fun remove(name:String){
        val f=file(name)
        if(f.isFile){check(f.delete());dir.syncCloudDirectory()}
    }
    private fun exists(name:String)=file(name).isFile

    @Synchronized fun departures():List<DepartureGrant> = if(exists("departure-90"))
        cloudCodec.decodeFromString(bytes("departure-90").decodeToString()) else emptyList()
    @Synchronized fun departures(grants:List<DepartureGrant>) {
        val prefs=options()
        check(!prefs.revoking && !prefs.revoked && hasSegmentAuthorization)
        if(grants.isEmpty())remove("departure-90")
        else save("departure-90",cloudCodec.encodeToString(grants).encodeToByteArray())
    }

    fun options():CloudOptions=if(exists("options"))cloudCodec.decodeFromString(bytes("options").decodeToString()) else CloudOptions()
    @Synchronized fun options(value:CloudOptions){
        save("options",cloudCodec.encodeToString(value).encodeToByteArray())
        if(!value.revoked)retained=null
    }

    fun list(onInvalid:()->Unit={}):List<CloudJob> = dir.listFiles().orEmpty().asSequence()
        .filter{it.isFile && it.name.endsWith("-job")}.mapNotNull{file->
            runCatching {
                val job=cloudCodec.decodeFromString<CloudJob>(bytes(file.name).decodeToString())
                require(file.name==job.key+"-job" && clientId.matches(job.key))
                job
            }.getOrElse{onInvalid();null}
        }.sortedByDescending{it.created}.toList()

    fun save(job:CloudJob)=save(job.key+"-job",cloudCodec.encodeToString(job).encodeToByteArray())

    /** A job file is the transaction commit marker. Never send a request
     * before both the entire request and its idempotency key are durable. */
    fun stage(submission:CloudSubmission) {
        val job=submission.job
        check(!exists(job.key+"-job") && submission.body.fingerprint()==job.bodyDigest)
        submission.base?.let{save(job.key+"-base",it.toString().encodeToByteArray())}
        save(job.key+"-request",submission.body)
        save(job)
    }
    fun request(job:CloudJob):ByteArray {
        check(job.remote==null)
        val body=bytes(job.key+"-request")
        check(body.fingerprint()==job.bodyDigest && body.size<=UPLOAD_LIMIT)
        return body
    }
    fun acknowledge(job:CloudJob) {
        check(job.remote!=null)
        save(job)
        // An interruption here can leave an encrypted file, never a second
        // submission. It will be discarded during the next local reconciliation.
        remove(job.key+"-request")
    }
    fun base(job:CloudJob):JsonObject?=if(exists(job.key+"-base"))
        Json.parseToJsonElement(bytes(job.key+"-base").decodeToString()).jsonObject else null
    fun stageResult(job:CloudJob,packet:JsonObject) {
        require(job.resultVersion!=null)
        save(job.resultKey+"-result",packet.toString().encodeToByteArray())
        save(job)
    }
    fun readResult(job:CloudJob)=Json.parseToJsonElement(bytes(job.resultKey+"-result").decodeToString()).jsonObject
    /** The remote GET must still match the committed local receipt. Repair
     * only that file. An unread marker, edit or newer result is never reset. */
    fun repairResult(job:CloudJob,packet:JsonObject) {
        val current=cloudCodec.decodeFromString<CloudJob>(bytes(job.key+"-job").decodeToString())
        require(current.resultVersion!=null && current.resultKey==job.resultKey &&
            current.brief?.digest==packet.cloudString("digest") && current.remote==job.remote)
        save(job.resultKey+"-result",packet.toString().encodeToByteArray())
    }
    // Comparisons have a separate encrypted file. The result digest, receipt
    // and user's editable draft remain byte-for-byte intact.
    @Synchronized fun segments(job:CloudJob):List<JsonObject>{
        val name=job.resultKey+"-segments"
        if(job.legacy || !exists(name))return emptyList()
        return runCatching {
            Json.parseToJsonElement(bytes(name).decodeToString()).jsonArray.take(48).filterIsInstance<JsonObject>()
        }.getOrDefault(emptyList())
    }

    fun album(job:CloudJob):JsonObject? {
        if(job.albumSaved==0L || !job.acceptsAlbum)return null
        return runCatching {
            Json.parseToJsonElement(bytes(job.resultKey+"-album").decodeToString()).jsonObject
                .also{it.validateAlbum(job,job.albumSaved)}
        }.getOrNull()
    }

    private fun imageFile(job:CloudJob,hash:String):String {
        require(hash.matches(Regex("[0-9a-f]{64}")))
        return job.resultKey+"-art-"+hash
    }
    fun imageBytes(job:CloudJob,hash:String):ByteArray?=runCatching {
        bytes(imageFile(job,hash)).takeIf{it.size<=550_000 && it.fingerprint()==hash}
    }.getOrNull()
    @Synchronized fun keepImage(job:CloudJob,hash:String,packet:JsonObject){
        val current=cloudCodec.decodeFromString<CloudJob>(bytes(job.key+"-job").decodeToString())
        require(current.sameReceipt(job) && current.acceptsAlbum && current.allowArt && !current.sensitive &&
            current.remote==job.remote && current.albumSerial<=job.albumSerial && hasSegmentAuthorization)
        val settings=options()
        require(!settings.localOnly && !settings.revoked && !settings.revoking)
        require(packet.cloudString("id")==job.remote && packet.cloudLong("version")==job.version.toLong() &&
            packet.cloudString("digest")==job.brief?.digest && packet.cloudString("sha256")==hash)
        save(imageFile(job,hash),requireNotNull(packet.artBytes()))
    }
    @Synchronized fun keepAlbum(job:CloudJob,packet:JsonObject) {
        val current=cloudCodec.decodeFromString<CloudJob>(bytes(job.key+"-job").decodeToString())
        require(current.sameReceipt(job) && current.acceptsAlbum && current.remote==job.remote &&
            current.brief?.digest==job.brief?.digest && current.albumSerial<=job.albumSaved)
        val settings=options()
        require(hasSegmentAuthorization && !settings.localOnly && !settings.revoked && !settings.revoking)
        packet.validateAlbum(job,job.albumSaved)
        save(job.resultKey+"-album",packet.toString().encodeToByteArray())
        save(job)
    }

    @Synchronized fun requireSegment(job:CloudJob):CloudJob {
        val current=cloudCodec.decodeFromString<CloudJob>(bytes(job.key+"-job").decodeToString())
        require(current.sameReceipt(job) && current.permitsSegment() && current.remote==job.remote &&
            current.brief?.digest==job.brief?.digest && current.resourceTrip==job.resourceTrip)
        val settings=options()
        require(hasSegmentAuthorization && !settings.localOnly && !settings.revoked && !settings.revoking)
        return current
    }

    fun claimStoredCheck(job:CloudJob,key:String):Boolean=synchronized(CloudVault::class.java){
        val current=requireSegment(job)
        require(current.mayFillStored(System.currentTimeMillis()) && key.matches(Regex("[0-9a-f]{64}")))
        val name=current.resultKey+"-checks"
        val items=if(exists(name))bytes(name).decodeToString().lines() else emptyList()
        if(key in items || items.size>=512)return@synchronized false
        save(name,(items+key).joinToString("\n").encodeToByteArray())
        true
    }

    @Synchronized fun keepNewerSegment(job:CloudJob,packet:JsonObject){
        val newRoute=packet["route"] as? JsonObject ?: return
        val mode=newRoute.cloudString("mode")
        if(segments(job).any{old->
            val route=old["route"] as? JsonObject ?: return@any false
            route.cloudString("legId")==newRoute.cloudString("legId") &&
                route.cloudString("mode")==mode && route.cloudString("basedOn")==newRoute.cloudString("basedOn") &&
                (mode in setOf("walk","bike") || route.cloudString("departureAt")==newRoute.cloudString("departureAt")) &&
                route.stamp()>=newRoute.stamp()
        })return
        keepSegment(job,packet)
    }

    @Synchronized fun keepSegment(job:CloudJob,packet:JsonObject):List<JsonObject>{
        val current=requireSegment(job)
        require(current.remote==packet.cloudString("id") && current.brief?.digest==packet.cloudString("digest") &&
            current.resultVersion?.toLong()==packet.cloudLong("version"))
        val saved=segmentPackets(segments(current),packet)
        require(saved.firstOrNull()==packet)
        save(current.resultKey+"-segments",JsonArray(saved).toString().encodeToByteArray())
        return saved
    }

    /** Safe to repeat after process death between the revocation marker,
     * credential removal and deletion of the last encrypted request. */
    @Synchronized fun completeRevocation() {
        require(options().revoked)
        val jobs=list()
        val keep=jobs.filter{it.legacy}.mapTo(hashSetOf()){it.key}
        retained=keep
        remove("departure-90")
        if(identity!=null)persistIdentity(null)
        jobs.filterNot{it.legacy}.forEach(::discard)
        // A kill before writing a job marker leaves an encrypted payload
        // without a row. Only remove v7 UUID files owned by this vault.
        val abandoned=Regex("""([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|[0-9a-f]{32})-(?:base|request|v\d+(?:-[0-9a-f]{16})?-(?:result|edits|segments|checks|album|art-[0-9a-f]{64}))""")
        dir.listFiles().orEmpty().filter{it.isFile}.forEach{f->
            val id=abandoned.matchEntire(f.name)?.groupValues?.get(1) ?: return@forEach
            if(id !in keep && !exists(id+"-job"))remove(f.name)
        }
    }
    fun edited(job:CloudJob):String?=if(job.editedVersion!=null && job.editedVersion==job.resultVersion &&
        exists(job.resultKey+"-edits"))bytes(job.resultKey+"-edits").decodeToString() else null
    fun keepEdits(job:CloudJob,plan:String) {
        require(job.editedVersion==job.resultVersion && job.resultVersion!=null)
        save(job.resultKey+"-edits",plan.encodeToByteArray())
        save(job)
    }
    /** A partial result may change while the user edits it. Save that exact
     * revision under a deterministic local id before advancing the live job.
     * A kill between commits reuses the copy instead of duplicating it. */
    fun forkEdited(prior:CloudJob,editedText:String?=null):CloudJob {
        require(!prior.userCopy && prior.resultVersion!=null && prior.brief!=null)
        val privateKey=("edited/"+prior.resultKey).encodeToByteArray().fingerprint().take(32)
        val saved=if(exists(privateKey+"-job"))
            cloudCodec.decodeFromString<CloudJob>(bytes(privateKey+"-job").decodeToString()) else null
        if(saved!=null && editedText==null)return saved
        val plan=requireNotNull(editedText ?: edited(prior))
        val copy=prior.copy(key=privateKey,created=prior.created-1,trip=null,baseVersion=null,target=null,
            focusDay=null,dayOnly=false,appendTo=prior.pendingAppend,intent="plan",remote=null,
            localOnly=true,userCopy=true,status="completed",version=prior.resultVersion,
            resultStatus="completed",hasResult=true,editedVersion=prior.resultVersion,
            progress="云端已返回新版本，你在本机的修改保留在这里。",events=emptyList(),cursor=0,
            command=null,requiresAction=false,unread=true,failure="",error="",inFlight=false,
            adopted=null,adoptedVersion=null,adoptedStamp="",revisionId=null,decision="",partialStamp="")
        save(copy.resultKey+"-edits",plan.encodeToByteArray())
        stageResult(copy,readResult(prior))
        return copy
    }
    @Synchronized fun discard(job:CloudJob) {
        require(clientId.matches(job.key))
        dir.listFiles().orEmpty().filter{it.name.startsWith(job.key+"-") && it.name!=job.key+"-job"}
            .forEach{remove(it.name)}
        remove(job.key+"-job")
    }
    fun tidy(jobs:List<CloudJob>) {
        val byKey=jobs.associateBy{it.key}
        val referenced=jobs.filter{it.resultVersion!=null}.mapTo(hashSetOf()){it.resultKey}
        dir.listFiles().orEmpty().filter{it.isFile}.forEach{f->
            val name=f.name
            val abandoned=System.currentTimeMillis()-f.lastModified()>3_600_000L
            if(name.startsWith(".pending-")){
                if(abandoned)f.delete()
                return@forEach
            }
            if(name.endsWith("-base") && abandoned && byKey[name.removeSuffix("-base")]==null)
                remove(name)
            if(abandoned && name.endsWith("-result") && name.removeSuffix("-result") !in referenced){
                // Only obsolete, unedited snapshots. A damaged marker or
                // interrupted fork must never erase an uncommitted user edit.
                if(!exists(name.removeSuffix("-result")+"-edits"))remove(name)
            }
            if(abandoned && name.endsWith("-album") && name.removeSuffix("-album") !in referenced)
                remove(name)
            if(abandoned && "-art-" in name && name.substringBefore("-art-") !in referenced)remove(name)
            if(abandoned && name.endsWith("-segments") && name.removeSuffix("-segments") !in referenced)
                remove(name)
            if(abandoned && name.endsWith("-checks") && name.removeSuffix("-checks") !in referenced)
                remove(name)
            if(name.endsWith("-request")){
                val job=byKey[name.removeSuffix("-request")]
                if(job==null && abandoned || job!=null && (job.accepted || job.localOnly))remove(name)
            }
        }
    }

    companion object {
        private const val alias="along-travel-envelope-v1"

        // Attach the old cache to the installation's original account once.
        // Changing providers later cannot expose the previous account's plans.
        internal fun migrate(ctx:Context,owner:String,vault:CloudVault):Boolean {
            val old=ctx.getSharedPreferences("cloud-plans-v1",0)
            if(old.all.isEmpty())return false
            val bind=old.getString("v2-owner",null)
            if(bind!=null && bind!=owner)return false
            check(old.edit().putString("v2-owner",owner).commit())
            if(!vault.copyLegacy(old.all,owner,System.currentTimeMillis()))return false
            check(old.edit().clear().commit())
            return true
        }

        internal fun owner(authorization:String):String=("along-travel-v1:"+authorization).encodeToByteArray().fingerprint()
        /** A notification worker must never register, mint a new identity,
         * repair files, or create a vault after logout. */
        @Synchronized internal fun existing(ctx:Context,owner:String):CloudVault?{
            require(hex64.matches(owner))
            val dir=File(ctx.noBackupFilesDir,"travel-cloud/"+owner)
            if(!dir.isDirectory)return null
            val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
            val master=store.getKey(alias,null) as? SecretKey ?: return null
            return at(dir,master,readOnly=true)
        }
        @Synchronized internal fun create(ctx:Context,owner:String):CloudVault {
            require(hex64.matches(owner))
            val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
            val master=(store.getKey(alias,null) as? SecretKey)
                ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run{
                    init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                    generateKey()
                }
            return at(File(ctx.noBackupFilesDir,"travel-cloud/$owner"),master)
        }

        @Synchronized internal fun at(dir:File,master:SecretKey,readOnly:Boolean=false):CloudVault {
            if(!dir.isDirectory){
                check(!readOnly)
                check(dir.mkdirs() || dir.isDirectory)
                dir.parentFile?.syncCloudDirectory()
                if(dir.parentFile?.name=="travel-cloud")dir.parentFile?.parentFile?.syncCloudDirectory()
            }
            val file=File(dir,"identity")
            val spare=File(dir,"identity-recovery")
            if(!file.exists() && !spare.exists()) {
                check(!readOnly)
                check(dir.listFiles().orEmpty().none{it.name.endsWith("-job") || it.name=="options"})
                val key=SecretKeySpec(ByteArray(32).apply(random::nextBytes),"AES")
                return CloudVault(dir,master,key,null).also{it.persistIdentity(null)}
            }
            // A previously installed build may have just the primary.
            // Both copies must belong to this same owner and master key.
            val original=runCatching{open(file,master)}.getOrNull()
            val recovery=runCatching{open(spare,master)}.getOrNull()
            val payload=requireNotNull(original ?: recovery)
            val data=Json.parseToJsonElement(payload.decodeToString()).jsonObject
            val key=SecretKeySpec(java.util.Base64.getDecoder().decode(requireNotNull(data.cloudString("key"))),"AES")
            require(key.encoded.size==32)
            val identity=data.cloudString("client")?.let{
                CloudIdentity(it,data.cloudString("account"),data.cloudString("token"))
            }
            if(!readOnly){
                if(original==null)seal(file,payload,master)
                if(recovery==null || !payload.contentEquals(recovery))seal(spare,payload,master)
            }
            return CloudVault(dir,master,key,identity)
        }

        private fun cipher(file:File,key:SecretKey,iv:ByteArray?=null)=Cipher.getInstance("AES/GCM/NoPadding").apply{
            if(iv==null)init(Cipher.ENCRYPT_MODE,key) else init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,iv))
            updateAAD(("v1/"+file.parentFile!!.name+"/"+file.name).encodeToByteArray())
        }
        private fun seal(file:File,bytes:ByteArray,key:SecretKey) {
            require(bytes.size<=UPLOAD_LIMIT)
            val cipher=cipher(file,key)
            require(cipher.iv.size==12)
            val tmp=File(file.parentFile,".pending-"+UUID.randomUUID())
            try {
                FileOutputStream(tmp).use{out->
                    out.write(cipher.iv)
                    out.write(cipher.doFinal(bytes))
                    out.fd.sync()
                }
                Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                requireNotNull(file.parentFile).syncCloudDirectory()
            } finally {if(tmp.exists())tmp.delete()}
        }
        private fun open(file:File,key:SecretKey):ByteArray {
            require(file.length() in 28L..(UPLOAD_LIMIT+28L))
            val data=file.readBytes()
            return cipher(file,key,data.copyOfRange(0,12)).doFinal(data,12,data.size-12)
        }
    }
}
