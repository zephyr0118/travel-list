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
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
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
    suspend fun importTrip(text: String): String = db.withTransaction { restoreTrip(validateTrip(text), alwaysCopy = true) }

    suspend fun exportAll(): File {
        val directory = File(context.filesDir, "backups").apply { mkdirs() }
        val output = File(directory, "trip-executor-${System.currentTimeMillis()}.zip")
        ZipOutputStream(output.outputStream().buffered()).use { zip ->
            val attachments = mutableListOf<BackupAttachment>()
            val written=mutableSetOf<String>()
            dao.getAllTrips().forEachIndexed { index, trip ->
                val payload = repository.tripBundle(trip.id).toExport(); zip.putNextEntry(ZipEntry("trips/$index-${safeName(trip.name)}.json"))
                zip.write(json.encodeToString(payload).toByteArray()); zip.closeEntry()
                trip.guide()?.assets?.values?.filter{written.add(it)}?.forEach{hash->
                    val bytes=context.guideAsset(hash).readBytes()
                    require(bytes.fingerprint()==hash)
                    zip.putNextEntry(ZipEntry("guide/$hash"));zip.write(bytes);zip.closeEntry()
                }
                trip.coverValue?.takeIf { trip.coverType.name == "PHOTO" }?.let { uri -> writeAttachment(zip, uri, "attachments/${trip.id}/cover")?.let { attachments += BackupAttachment(trip.id, kind = "tripCover", entryName = it) } }
                payload.items.forEach { item ->
                    item.photoUri?.let { uri -> writeAttachment(zip, uri, "attachments/${trip.id}/item-${item.id}")?.let { attachments += BackupAttachment(trip.id, item.id, "itemPhoto", it) } }
                    item.attachments().forEachIndexed { index, uri ->
                        writeAttachment(zip,uri,"attachments/${trip.id}/note-${item.id}-$index")?.let {
                            attachments += BackupAttachment(trip.id,item.id,"note$index",it)
                        }
                    }
                }
            }
            zip.putNextEntry(ZipEntry("collection.json")); zip.write(json.encodeToString(dao.getPlaces()).toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("drafts.json")); zip.write(json.encodeToString(dao.getAllDrafts()).toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("settings.txt")); zip.write(settings.exportNonSensitive().toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("attachments.json")); zip.write(json.encodeToString(attachments).toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("manifest.json")); zip.write("{\"schemaVersion\":1,\"apiKeysIncluded\":false}".toByteArray()); zip.closeEntry()
        }
        return output
    }
    suspend fun restoreAll(file: File, merge: Boolean): List<String> {
        if (!merge) createSafetyBackup()
        val exports = mutableListOf<TripExport>()
        val attachmentBytes = mutableMapOf<String, ByteArray>(); var attachmentRefs = emptyList<BackupAttachment>(); var collection = emptyList<PlaceEntity>(); var drafts = emptyList<ImportDraftEntity>(); var settingsText: String? = null; var manifestFound = false
        var remaining=96*1024*1024
        var count=0
        val seen=mutableSetOf<String>()
        fun bounded(input: ZipInputStream): ByteArray {
            val result=java.io.ByteArrayOutputStream()
            val buf=ByteArray(8192)
            while(true) {
                val n=input.read(buf)
                if(n<0) break
                remaining-=n
                require(remaining>=0 && result.size()+n<=25*1024*1024) { "备份过大" }
                result.write(buf,0,n)
            }
            return result.toByteArray()
        }
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                require(++count<=3000 && seen.add(entry.name) && ".." !in entry.name) { "备份目录异常" }
                if (!entry.isDirectory) when {
                    entry.name.startsWith("trips/") && entry.name.endsWith(".json") -> exports += validateTrip(bounded(zip).decodeToString())
                    entry.name == "settings.txt" -> settingsText = bounded(zip).decodeToString()
                    entry.name == "collection.json" -> collection = json.decodeFromString(bounded(zip).decodeToString())
                    entry.name == "drafts.json" -> drafts = json.decodeFromString(bounded(zip).decodeToString())
                    entry.name == "attachments.json" -> attachmentRefs = json.decodeFromString(bounded(zip).decodeToString())
                    entry.name == "manifest.json" -> { val manifest = json.parseToJsonElement(bounded(zip).decodeToString()).jsonObject; require(manifest["schemaVersion"]?.jsonPrimitive?.content == "1") { "不支持的全量备份 schema" }; require(manifest["apiKeysIncluded"]?.jsonPrimitive?.content == "false") { "拒绝恢复包含敏感 Key 的备份" }; manifestFound = true }
                    (entry.name.startsWith("guide/") || entry.name.startsWith("attachments/")) && !entry.name.contains("..") -> attachmentBytes[entry.name] = bounded(zip)
                    else -> bounded(zip)
                } else bounded(zip)
                zip.closeEntry(); entry = zip.nextEntry
            }
        }
        require(manifestFound) { "ZIP 缺少有效 manifest.json" }
        require(exports.isNotEmpty()) { "ZIP 中没有可恢复的旅行" }
        settingsText?.let { Json.decodeFromString<AppSettings>(it) }
        val trips = exports.associateBy { it.trip.id }
        require(trips.size==exports.size && collection.distinctBy { it.id }.size==collection.size && drafts.distinctBy { it.id }.size==drafts.size) { "备份包含重复记录" }
        require(attachmentRefs.distinctBy { Triple(it.tripId,it.itemId,it.kind) }.size==attachmentRefs.size && attachmentRefs.all { ref ->
            val source=trips[ref.tripId]
            source!=null && ref.entryName in attachmentBytes && when {
                ref.itemId==null -> ref.kind=="tripCover"
                ref.kind=="itemPhoto" -> source.items.any { it.id==ref.itemId }
                ref.kind.matches(Regex("note[0-4]")) -> source.items.any { it.id==ref.itemId && ref.kind.last().digitToInt() in it.attachments().indices }
                else -> false
            }
        }) { "附件缺失或对应关系无效，请重新导出" }
        val photos=exports.flatMap{it.trip.guide()?.assets?.values.orEmpty()}.distinct()
        photos.forEach{sha->
            val data=attachmentBytes.getValue("guide/$sha")
            require(data.fingerprint()==sha)
            checkPhoto(data)
        }
        photos.forEach{sha->context.storePicture(sha,attachmentBytes.getValue("guide/$sha"))}
        val restoredUris = restoreAttachments(attachmentRefs, attachmentBytes)
        val materialized = exports.map { export ->
            val id=export.trip.id
            export.copy(trip=export.trip.copy(coverValue=restoredUris[Triple(id,null,"tripCover")] ?: export.trip.coverValue),
                items=export.items.map { item ->
                    item.copy(photoUri=restoredUris[Triple(id,item.id,"itemPhoto")] ?: item.photoUri,
                        notePhotos=item.attachments().mapIndexed { index,uri ->
                            restoredUris[Triple(id,item.id,"note$index")] ?: uri
                        }.asPhotos())
                })
        }
        val result = db.withTransactionCompat {
            if (!merge) { dao.forgetAll(); dao.getAllTrips().forEach { dao.deleteTrip(it) }; dao.deleteAllPlaces(); dao.deleteAllDrafts() }
            collection.forEach { place -> val conflict = dao.getPlace(place.id) != null; dao.upsertPlace(if (merge && conflict) place.copy(id = UUID.randomUUID().toString(), name = "${place.name}（导入副本）") else place) }
            dao.upsertDrafts(drafts.map { draft -> if (merge && dao.getDraft(draft.id) != null) draft.copy(id = UUID.randomUUID().toString()) else draft })
            materialized.map { restoreTrip(it, alwaysCopy = false) }
        }
        settingsText?.let { settings.importNonSensitive(it) }
        return result
    }
    private suspend fun createSafetyBackup() = exportAll().copyTo(File(context.filesDir, "backups/pre-restore-${System.currentTimeMillis()}.zip"), overwrite = true)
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
    private fun writeAttachment(zip: ZipOutputStream, uriText: String, entryName: String): String? = runCatching {
        val bytes = context.contentResolver.openInputStream(Uri.parse(uriText))?.use { input ->
            val result=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true) {
                val n=input.read(buffer)
                if(n<0) break
                require(result.size()+n<=25*1024*1024)
                result.write(buffer,0,n)
            }
            result.toByteArray()
        } ?: return null
        require(bytes.size <= 25 * 1024 * 1024) { "单个附件超过 25MB" }; zip.putNextEntry(ZipEntry(entryName)); zip.write(bytes); zip.closeEntry(); entryName
    }.getOrNull()
    private fun restoreAttachments(refs: List<BackupAttachment>, bytes: Map<String, ByteArray>): Map<Triple<String, String?, String>, String> {
        val directory = File(context.filesDir, "attachments").apply { mkdirs() }
        return refs.mapNotNull { ref -> bytes[ref.entryName]?.let { data -> val file = File(directory, "${UUID.randomUUID()}.bin"); file.writeBytes(data); Triple(ref.tripId,ref.itemId,ref.kind) to FileProvider.getUriForFile(context, "${context.packageName}.files", file).toString() } }.toMap()
    }
}

private suspend fun <T> AppDatabase.withTransactionCompat(block: suspend () -> T): T = withTransaction { block() }
