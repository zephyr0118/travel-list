package com.example.tripexecutor.platform

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.tripexecutor.data.*
import androidx.room.withTransaction
import com.example.tripexecutor.data.AppDao
import com.example.tripexecutor.data.AppDatabase
import com.example.tripexecutor.data.ChecklistEntity
import com.example.tripexecutor.data.DayEntity
import com.example.tripexecutor.data.ExchangeRateEntity
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.importedSources
import com.example.tripexecutor.data.hasValidDirectionRecord
import com.example.tripexecutor.data.ImportDraftEntity
import com.example.tripexecutor.data.PlaceEntity
import com.example.tripexecutor.data.RouteCacheEntity
import com.example.tripexecutor.data.TransitDetailEntity
import com.example.tripexecutor.data.TripBundle
import com.example.tripexecutor.data.TripEntity
import com.example.tripexecutor.data.TripPlaceSnapshotEntity
import com.example.tripexecutor.data.TravelRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject

@Serializable
data class TripExport(
    val schemaVersion: Int = 1,
    val exportedAt: String,
    val trip: TripEntity,
    val days: List<DayEntity>,
    val items: List<ItemEntity>,
    val checklist: List<ChecklistEntity>,
    val snapshots: List<TripPlaceSnapshotEntity>,
    val transit: List<TransitDetailEntity>,
    val rates: List<ExchangeRateEntity>,
    val routes: List<RouteCacheEntity> = emptyList(),
)

@Serializable
private data class BackupAttachment(val tripId: String, val itemId: String? = null, val kind: String, val entryName: String)

class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: TravelRepository,
    private val db: AppDatabase,
    private val dao: AppDao,
    private val settings: SettingsStore,
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = false; encodeDefaults = true }
    suspend fun exportTrip(tripId: String): File {
        val b = repository.tripBundle(tripId); val payload = b.toExport()
        val directory = File(context.cacheDir, "exports").apply { mkdirs() }
        return File(directory, "trip-${safeName(b.trip.name)}-${System.currentTimeMillis()}.json").also { it.writeText(json.encodeToString(payload)) }
    }
    fun validateTrip(text: String): TripExport {
        val value = json.decodeFromString<TripExport>(text)
        require(value.schemaVersion == 1) { if (value.schemaVersion > 1) "备份来自更新版本 App，无法安全导入" else "不支持旧 schema ${value.schemaVersion}" }
        require(value.days.all { it.tripId == value.trip.id } && value.items.all { it.tripId == value.trip.id }) { "备份关联关系无效" }
        require(value.days.distinctBy { it.id }.size==value.days.size && value.items.distinctBy { it.id }.size==value.items.size)
        require(value.items.all { s -> s.dayId==null || value.days.any { it.id==s.dayId } })
        value.items.forEach { row ->
            row.notePhotos?.let(::decodePhotos)
            require(row.travelWindow==null || row.suggestedBoarding()!=null){"备份中的乘车建议与车票信息不符"}
            require(row.hasValidDirectionRecord()){"备份中的接驳说明格式无效"}
            require(runCatching{row.importedSources()}.isSuccess){"备份中的参考资料格式或链接无效"}
        }
        require(value.items.all { it.photoUri==null || it.photoUri.startsWith("content://") })
        require(value.trip.coverType.name!="PHOTO" || value.trip.coverValue?.startsWith("content://")==true)
        return value
    }
    /** JSON has references only. The same URI on a different phone can be
     * an unrelated local file. Reuse only the original owner's selections.
     * Validate before filtering and never resolve arbitrary imported URIs. */
    suspend fun importTrip(text:String,onMissing:(Int)->Unit={}):String{
        val value=validateTrip(text)
        var missing=0
        val result=db.withTransaction{
            val original=dao.getTrip(value.trip.id)?.takeIf{it.createdAt==value.trip.createdAt}
            val local=if(original!=null)dao.getTripItems(original.id).associateBy{it.id} else emptyMap()
            val trip=if(value.trip.coverType==CoverType.PHOTO &&
                (original==null || original.coverType!=CoverType.PHOTO || original.coverValue!=value.trip.coverValue)){
                missing++
                value.trip.copy(coverType=CoverType.AUTO,coverValue=null)
            }else value.trip
            val items=value.items.map{row->
                val owner=local[row.id]?.takeIf{
                    it.createdAt==row.createdAt && it.type==row.type && it.title==row.title &&
                        it.city==row.city && it.address==row.address &&
                        it.latitude==row.latitude && it.longitude==row.longitude
                }
                val main=row.photoUri?.takeIf{it==owner?.photoUri}
                val notes=row.attachments()
                val known=owner?.attachments().orEmpty()
                val kept=notes.filter{it in known}
                if(row.photoUri!=null && main==null)missing++
                missing+=notes.size-kept.size
                row.copy(photoUri=main,notePhotos=kept.asPhotos())
            }
            restoreTrip(value.copy(trip=trip,items=items),alwaysCopy=true)
        }
        if(missing>0)onMissing(missing)
        return result
    }

    suspend fun exportAll(onMissing:(Int)->Unit={}):File{
        var missing=0
        val result=archive(false){missing=it}
        if(missing>0)onMissing(missing)
        return result
    }

    private suspend fun archive(strict:Boolean,count:(Int)->Unit={}):File{
        val directory=File(context.filesDir,"backups")
        try{
            return checkedBackup(directory,strict,verify={file->
                if(strict)readArchive(file,allowMissing=false,staged=null)
                else backupDirectory(file)
            }){zip->
                val attachments=mutableListOf<BackupAttachment>()
                val written=mutableSetOf<String>()
                dao.getAllTrips().forEachIndexed{index,trip->
                    val payload=repository.tripBundle(trip.id).toExport()
                    zip.entry("trips/"+index+"-"+safeName(trip.name)+".json",json.encodeToString(payload).toByteArray())
                    trip.guide()?.assets?.values?.filter{written.add(it)}?.forEach{hash->
                        val guide=context.guideAsset(hash)
                        require(guide.length() in 1L..BACKUP_FILE_LIMIT.toLong()){"攻略附件缺失或过大"}
                        val bytes=guide.readBytes()
                        require(bytes.fingerprint()==hash){"攻略原图有误，请检查原资料"}
                        zip.entry("guide/"+hash,bytes)
                    }
                    fun attach(uri:String,itemId:String?,kind:String,leaf:String){
                        val path="attachments/"+trip.id+"/"+leaf
                        if(zip.photo(path){context.contentResolver.openInputStream(Uri.parse(uri))}){
                            attachments+=BackupAttachment(trip.id,itemId,kind,path)
                        }
                    }
                    if(trip.coverType==CoverType.PHOTO)trip.coverValue?.let{attach(it,null,"tripCover","cover")}
                    payload.items.forEach{item->
                        item.photoUri?.let{attach(it,item.id,"itemPhoto","item-"+item.id)}
                        item.attachments().forEachIndexed{i,uri->attach(uri,item.id,"note"+i,"note-"+item.id+"-"+i)}
                    }
                }
                zip.entry("collection.json",json.encodeToString(dao.getPlaces()).toByteArray())
                zip.entry("drafts.json",json.encodeToString(dao.getAllDrafts()).toByteArray())
                zip.entry("settings.txt",settings.exportNonSensitive().toByteArray())
                zip.entry("attachments.json",json.encodeToString(attachments).toByteArray())
                zip.entry("manifest.json","{\"schemaVersion\":1,\"apiKeysIncluded\":false}".toByteArray())
                count(zip.skipped)
            }
        }catch(e:java.io.IOException){
            throw IllegalStateException("备份写入或校验失败，请检查存储空间和附件后重试",e)
        }
    }

    private data class Prepared(
        val trips:List<TripExport>,val places:List<PlaceEntity>,val drafts:List<ImportDraftEntity>,
        val settings:String?,val missing:Int
    )

    /** Passing no staging area is a strict, read-only rehearsal of our safety
     * copy. Run the same decoder, photo checks and association checks. */
    private fun readArchive(file:File,allowMissing:Boolean,staged:MutableList<File>?):Prepared =
        ZipFile(file).use{parseArchive(BackupReader(it),allowMissing,staged)}

    private fun parseArchive(reader:BackupReader,allowMissing:Boolean,staged:MutableList<File>?):Prepared{
        val exports=mutableListOf<TripExport>()
        var attachmentRefs=emptyList<BackupAttachment>()
        var collection=emptyList<PlaceEntity>()
        var drafts=emptyList<ImportDraftEntity>()
        var settingsText:String?=null
        var manifestFound=false
        val seen=reader.names
        for(name in seen){
            fun text()=reader.bytes(name).decodeToString()
            when{
                name.startsWith("trips/") && name.endsWith(".json")->exports+=validateTrip(text())
                name=="settings.txt"->settingsText=text()
                name=="collection.json"->collection=json.decodeFromString(text())
                name=="drafts.json"->drafts=json.decodeFromString(text())
                name=="attachments.json"->attachmentRefs=json.decodeFromString(text())
                name=="manifest.json"->{
                    val manifest=json.parseToJsonElement(text()).jsonObject
                    require(manifest["schemaVersion"]?.jsonPrimitive?.content=="1"){"不支持的全量备份 schema"}
                    require(manifest["apiKeysIncluded"]?.jsonPrimitive?.content=="false"){"拒绝恢复包含敏感 Key 的备份"}
                    manifestFound=true
                }
            }
        }
        if(!allowMissing)require(seen.containsAll(listOf("settings.txt","collection.json","drafts.json","attachments.json"))){
            "备份目录不完整，可使用合并保留现有内容"
        }
        require(manifestFound) { "ZIP 缺少有效 manifest.json" }
        require(exports.isNotEmpty()) { "ZIP 中没有可恢复的旅行" }
        settingsText?.let { Json.decodeFromString<AppSettings>(it) }
        val trips = exports.associateBy { it.trip.id }
        require(trips.size==exports.size && collection.distinctBy { it.id }.size==collection.size && drafts.distinctBy { it.id }.size==drafts.size) { "备份包含重复记录" }
        // 8.5 and 9.0 both name each photo by its owner and role. A valid
        // manifest key alone cannot detect two entries that were swapped.
        val expected=buildMap<Triple<String,String?,String>,String>{
            for(value in exports){
                val owner=value.trip.id
                val root="attachments/"+owner+"/"
                if(value.trip.coverType==CoverType.PHOTO)put(Triple(owner,null,"tripCover"),root+"cover")
                for(item in value.items){
                    if(item.photoUri!=null)put(Triple(owner,item.id,"itemPhoto"),root+"item-"+item.id)
                    item.attachments().indices.forEach{i->
                        put(Triple(owner,item.id,"note"+i),root+"note-"+item.id+"-"+i)
                    }
                }
            }
        }
        require(attachmentRefs.distinctBy{Triple(it.tripId,it.itemId,it.kind)}.size==attachmentRefs.size &&
            attachmentRefs.distinctBy{it.entryName}.size==attachmentRefs.size &&
            attachmentRefs.all{it.entryName.startsWith("attachments/") &&
                Triple(it.tripId,it.itemId,it.kind) in expected}){"附件对应关系无效，请重新导出"}
        val available=attachmentRefs.filter{
            it.entryName==expected[Triple(it.tripId,it.itemId,it.kind)] && reader.size(it.entryName)>0
        }
        val missing=expected.size-available.size
        require(allowMissing || missing==0){"部分照片缺失或归属不符，请选合并保留现有资料"}
        val photos=exports.flatMap{it.trip.guide()?.assets?.values.orEmpty()}.distinct()
        if(staged!=null){
            val space=context.filesDir.usableSpace
            val needed=available.sumOf{reader.size(it.entryName)}
            require(space<=0L || needed<=space){"存储空间不足，原记录未改动"}
        }
        for(sha in photos){
            val data=reader.bytes("guide/"+sha)
            require(data.fingerprint()==sha)
            checkPhoto(data)
            if(staged!=null)context.storePicture(sha,data)
        }
        if(staged==null){
            available.forEach{reader.copy(it.entryName)}
            return Prepared(exports,collection,drafts,settingsText,missing)
        }
        val restoredUris=restoreAttachments(available,reader,staged)
        val materialized=exports.map{export->
            val id=export.trip.id
            val cover=restoredUris[Triple(id,null,"tripCover")]
            val trip=if(export.trip.coverType==CoverType.PHOTO)export.trip.copy(
                coverType=if(cover==null)CoverType.AUTO else CoverType.PHOTO,coverValue=cover
            )else export.trip
            // A missing reference in an old archive must not attach a different
            // photo which happens to have the same content URI on this phone.
            export.copy(trip=trip,items=export.items.map{item->
                item.copy(photoUri=restoredUris[Triple(id,item.id,"itemPhoto")],
                    notePhotos=item.attachments().indices.mapNotNull{i->
                        restoredUris[Triple(id,item.id,"note"+i)]
                    }.asPhotos())
            })
        }
        return Prepared(materialized,collection,drafts,settingsText,missing)
    }

    /** Only files made by a previous overwrite. No arbitrary path or share action. */
    internal fun latestSafetyBackup():File?{
        val dir=File(context.filesDir,"backups")
        val pattern=Regex("pre-restore-[0-9]{12,15}[.]zip")
        return dir.listFiles()?.filter{it.name.matches(pattern) && it.isFile && it.length()>0 &&
            it.canonicalFile.parentFile==dir.canonicalFile && it.canonicalFile.name==it.name}
            ?.maxByOrNull{it.name.removePrefix("pre-restore-").removeSuffix(".zip").toLong()}
    }

    internal suspend fun mergeSafetyBackup(file:File,onMissing:(Int)->Unit={}):List<String>{
        require(file==latestSafetyBackup()){"安全副本已更新，请重新打开备份与恢复"}
        // Never replace current trips or settings when retrieving an earlier snapshot.
        return restore(file,true,false,onMissing)
    }

    suspend fun restoreAll(file:File,merge:Boolean,onMissing:(Int)->Unit={}):List<String> =
        restore(file,merge,true,onMissing)

    private suspend fun restore(file:File,merge:Boolean,applySettings:Boolean,onMissing:(Int)->Unit):List<String>{
        val staged=mutableListOf<File>()
        var committed=false
        try{
            // Validate each payload before replacing any record. Binary images
            // are streamed to owned files, never retained as an archive-sized map.
            val incoming=readArchive(file,allowMissing=merge,staged=staged)
            val caller=currentCoroutineContext()[Job]
            val result=withContext(NonCancellable){
                var previous:String?=null
                try{
                    db.withTransactionCompat{
                        caller?.ensureActive()
                        if(!merge){
                            // Keep the users' previous snapshot stable until
                            // the replacement commits. Never clear first.
                            if(dao.getAllTrips().isNotEmpty()){
                                try{archive(strict=true)}
                                catch(e:Exception){
                                    if(e is CancellationException)throw e
                                    throw IllegalStateException("无法验证安全副本，未替换原记录。请检查照片权限和空间，或改用合并",e)
                                }
                            }else check(dao.getPlaces().isEmpty() && dao.getAllDrafts().isEmpty()){
                                "尚有单独保存的地点或草稿，请选合并保留原记录"
                            }
                            caller?.ensureActive()
                            dao.forgetAll()
                            dao.getAllTrips().forEach{dao.deleteTrip(it)}
                            dao.deleteAllPlaces()
                            dao.deleteAllDrafts()
                        }
                        incoming.places.forEach{place->
                            val conflict=merge && dao.getPlace(place.id)!=null
                            dao.upsertPlace(if(conflict)place.copy(id=UUID.randomUUID().toString(),
                                name=place.name+"（导入副本）") else place)
                        }
                        dao.upsertDrafts(incoming.drafts.map{draft->
                            if(merge && dao.getDraft(draft.id)!=null)draft.copy(id=UUID.randomUUID().toString()) else draft
                        })
                        val ids=incoming.trips.map{restoreTrip(it,alwaysCopy=false)}
                        // A full disk while saving DataStore must roll Room
                        // back, not leave a half-success with obsolete alarms.
                        if(applySettings)incoming.settings?.let{text->
                            val before=settings.exportNonSensitive()
                            if(text!=before){
                                settings.importNonSensitive(text)
                                previous=before
                            }
                        }
                        ids
                    }.also{committed=true}
                }catch(e:Exception){
                    previous?.let{old->
                        try{settings.importNonSensitive(old)}catch(rollback:Exception){e.addSuppressed(rollback)}
                    }
                    throw e
                }
            }
            if(incoming.missing>0)onMissing(incoming.missing)
            return result
        }catch(e:java.io.IOException){
            throw IllegalStateException("无法完整读取或保存备份，请核对文件和存储空间",e)
        }finally{
            if(!committed)staged.forEach{it.delete()}
        }
    }
    private suspend fun restoreTrip(value: TripExport, alwaysCopy: Boolean): String {
        val conflict = dao.getTrip(value.trip.id) != null; val newTripId = if (alwaysCopy || conflict || value.days.any { dao.getDay(it.id)!=null } || value.items.any { dao.getItem(it.id)!=null }) UUID.randomUUID().toString() else value.trip.id
        val dayIds = value.days.associate { it.id to if (newTripId == value.trip.id) it.id else UUID.randomUUID().toString() }
        val itemIds = value.items.associate { it.id to if (newTripId == value.trip.id) it.id else UUID.randomUUID().toString() }
        val timestamp = Instant.now().toString()
        dao.upsertTrip(value.trip.copy(id = newTripId, name = if (conflict) "${value.trip.name}（导入副本）" else value.trip.name, createdAt = timestamp, updatedAt = timestamp))
        dao.upsertDays(value.days.map { it.copy(id = dayIds.getValue(it.id), tripId = newTripId) })
        dao.upsertItems(value.items.map { it.copy(id = itemIds.getValue(it.id), tripId = newTripId,
            dayId = it.dayId?.let(dayIds::get), travelEvidence = it.importedSources()) })
        dao.upsertChecklists(value.checklist.map { it.copy(id = UUID.randomUUID().toString(), tripId = newTripId, itemId = it.itemId?.let(itemIds::get)) })
        dao.upsertSnapshots(value.snapshots.map { it.copy(id = UUID.randomUUID().toString(), tripId = newTripId) })
        value.transit.forEach { t -> itemIds[t.itemId]?.let { dao.upsertTransit(t.copy(id = UUID.randomUUID().toString(), itemId = it)) } }
        value.rates.forEach { dao.upsertRate(it.copy(tripId = newTripId)) }
        value.routes.forEach { route -> dayIds[route.dayId]?.let { dao.upsertRoute(route.copy(id = UUID.randomUUID().toString(), dayId = it, requestHash = "${route.requestHash}-$newTripId")) } }
        return newTripId
    }
    private fun TripBundle.toExport() = TripExport(exportedAt = Instant.now().toString(), trip = trip, days = days, items = items, checklist = checklist, snapshots = snapshots, transit = transit, rates = rates, routes = routes)
    private fun safeName(value: String) = value.replace(Regex("[^a-zA-Z0-9\\u4e00-\\u9fa5_-]"), "-").take(40)
    private fun restoreAttachments(refs:List<BackupAttachment>,reader:BackupReader,staged:MutableList<File>):
        Map<Triple<String,String?,String>,String>{
        if(refs.isEmpty())return emptyMap()
        val directory=File(context.filesDir,"attachments")
        check(directory.isDirectory || directory.mkdirs()){"无法保存附件，请检查存储空间"}
        return refs.associate{ref->
            val file=File.createTempFile("restored-",".bin",directory)
            staged+=file
            file.outputStream().use{out->reader.copy(ref.entryName,out);out.fd.sync()}
            val uri=FileProvider.getUriForFile(context,context.packageName+".files",file)
            Triple(ref.tripId,ref.itemId,ref.kind) to uri.toString()
        }
    }
}

private suspend fun <T> AppDatabase.withTransactionCompat(block: suspend () -> T): T = withTransaction { block() }
