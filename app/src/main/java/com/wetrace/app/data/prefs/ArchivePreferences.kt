package com.wetrace.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.wetrace.app.data.model.ArchiveInfo
import com.wetrace.app.data.model.ExportFileRef
import com.wetrace.app.data.model.ExportFormat
import com.wetrace.app.data.model.ExportRecord
import com.wetrace.app.data.remote.MediaServerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val Context.weTraceDataStore: DataStore<Preferences> by preferencesDataStore(name = "wetrace_prefs")

class ArchivePreferences(private val context: Context) {
    private val archiveKey = stringPreferencesKey("archive_info_json")
    private val exportsKey = stringPreferencesKey("export_history_json")
    private val mediaServerKey = stringPreferencesKey("media_server_json")
    private val backgroundUploadKey = booleanPreferencesKey("background_upload")

    private val safeData: Flow<Preferences> = context.weTraceDataStore.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val archiveInfo: Flow<ArchiveInfo?> = safeData.map { prefs ->
        prefs[archiveKey]?.let { runCatching { archiveFromJson(it) }.getOrNull() }
    }

    val exportHistory: Flow<List<ExportRecord>> = safeData.map { prefs ->
        prefs[exportsKey]?.let { runCatching { historyFromJson(it) }.getOrNull() }.orEmpty()
    }

    val mediaServerConfig: Flow<MediaServerConfig> = safeData.map { prefs ->
        prefs[mediaServerKey]?.let { runCatching { mediaServerFromJson(it) }.getOrNull() }
            ?: MediaServerConfig.DEFAULT
    }

    /** 是否启用“后台上传”：导出时由前台服务执行，离开应用不中断，完成后发送通知。 */
    val backgroundUpload: Flow<Boolean> = safeData.map { prefs -> prefs[backgroundUploadKey] ?: false }

    suspend fun saveBackgroundUpload(enabled: Boolean) {
        context.weTraceDataStore.edit { prefs -> prefs[backgroundUploadKey] = enabled }
    }

    suspend fun saveMediaServerConfig(config: MediaServerConfig) {
        val normalized = config.normalized()
        context.weTraceDataStore.edit { prefs ->
            prefs[mediaServerKey] = JSONObject().apply {
                put("baseUrl", normalized.baseUrl)
                put("token", normalized.token)
                put("enabled", normalized.enabled)
            }.toString()
        }
    }

    suspend fun saveArchive(info: ArchiveInfo) {
        context.weTraceDataStore.edit { prefs ->
            prefs[archiveKey] = archiveToJson(info).toString()
        }
    }

    suspend fun clearArchive() {
        context.weTraceDataStore.edit { prefs -> prefs.remove(archiveKey) }
    }

    suspend fun addExport(record: ExportRecord) {
        context.weTraceDataStore.edit { prefs ->
            val current = prefs[exportsKey]?.let { runCatching { historyFromJson(it) }.getOrNull() }.orEmpty()
            val updated = (listOf(record) + current.filterNot { it.id == record.id }).take(30)
            prefs[exportsKey] = historyToJson(updated).toString()
        }
    }

    suspend fun removeExport(id: String) {
        context.weTraceDataStore.edit { prefs ->
            val current = prefs[exportsKey]?.let { runCatching { historyFromJson(it) }.getOrNull() }.orEmpty()
            prefs[exportsKey] = historyToJson(current.filterNot { it.id == id }).toString()
        }
    }

    /** 批量移除导出记录（可多选清除）。 */
    suspend fun removeExports(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val targets = ids.toSet()
        context.weTraceDataStore.edit { prefs ->
            val current = prefs[exportsKey]?.let { runCatching { historyFromJson(it) }.getOrNull() }.orEmpty()
            prefs[exportsKey] = historyToJson(current.filterNot { it.id in targets }).toString()
        }
    }

    private fun archiveToJson(info: ArchiveInfo): JSONObject = JSONObject().apply {
        put("sourcePath", info.sourcePath)
        put("sourceLabel", info.sourceLabel)
        put("importedAt", info.importedAt)
        put("messageCount", info.messageCount)
        put("conversationCount", info.conversationCount)
        put("firstMessageAt", info.firstMessageAt ?: JSONObject.NULL)
        put("lastMessageAt", info.lastMessageAt ?: JSONObject.NULL)
        put("snapshotBytes", info.snapshotBytes)
        put("archiveBytes", info.archiveBytes)
        put("uin", info.uin ?: JSONObject.NULL)
        put("keySource", info.keySource)
        put("snapshotSha256", info.snapshotSha256)
        put("isDemo", info.isDemo)
        put("accountDir", info.accountDir)
    }

    private fun archiveFromJson(text: String): ArchiveInfo {
        val json = JSONObject(text)
        return ArchiveInfo(
            sourcePath = json.optString("sourcePath"),
            sourceLabel = json.optString("sourceLabel"),
            importedAt = json.optLong("importedAt"),
            messageCount = json.optInt("messageCount"),
            conversationCount = json.optInt("conversationCount"),
            firstMessageAt = json.optLongOrNull("firstMessageAt"),
            lastMessageAt = json.optLongOrNull("lastMessageAt"),
            snapshotBytes = json.optLong("snapshotBytes"),
            archiveBytes = json.optLong("archiveBytes"),
            uin = json.optStringOrNull("uin"),
            keySource = json.optString("keySource"),
            snapshotSha256 = json.optString("snapshotSha256"),
            isDemo = json.optBoolean("isDemo"),
            accountDir = json.optString("accountDir"),
        )
    }

    private fun historyToJson(records: List<ExportRecord>): JSONArray = JSONArray().apply {
        records.forEach { record ->
            put(JSONObject().apply {
                put("id", record.id)
                put("fileName", record.fileName)
                put("format", record.format.name)
                put("uri", record.uri)
                put("createdAt", record.createdAt)
                put("sizeBytes", record.sizeBytes)
                put("messageCount", record.messageCount)
                put("conversationCount", record.conversationCount)
                put("scopeLabel", record.scopeLabel)
                put("remoteSummary", record.remoteSummary)
                put("pageCount", record.pageCount)
                put("extraFiles", JSONArray().apply {
                    record.extraFiles.forEach { ref ->
                        put(JSONObject().apply {
                            put("fileName", ref.fileName)
                            put("uri", ref.uri)
                        })
                    }
                })
            })
        }
    }

    private fun historyFromJson(text: String): List<ExportRecord> {
        val array = JSONArray(text)
        val result = ArrayList<ExportRecord>(array.length())
        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            val format = runCatching { ExportFormat.valueOf(json.optString("format")) }.getOrDefault(ExportFormat.HTML)
            result += ExportRecord(
                id = json.optString("id"),
                fileName = json.optString("fileName"),
                format = format,
                uri = json.optString("uri"),
                createdAt = json.optLong("createdAt"),
                sizeBytes = json.optLong("sizeBytes"),
                messageCount = json.optInt("messageCount"),
                conversationCount = json.optInt("conversationCount"),
                scopeLabel = json.optString("scopeLabel"),
                remoteSummary = json.optString("remoteSummary"),
                pageCount = json.optInt("pageCount", 1).coerceAtLeast(1),
                extraFiles = json.optJSONArray("extraFiles")?.let { array ->
                    buildList {
                        for (i in 0 until array.length()) {
                            val item = array.optJSONObject(i) ?: continue
                            val fileName = item.optString("fileName")
                            val uri = item.optString("uri")
                            if (fileName.isNotEmpty() && uri.isNotEmpty()) {
                                add(ExportFileRef(fileName = fileName, uri = uri))
                            }
                        }
                    }
                }.orEmpty(),
            )
        }
        return result
    }

    private fun mediaServerFromJson(text: String): MediaServerConfig {
        val json = JSONObject(text)
        return MediaServerConfig(
            baseUrl = json.optString("baseUrl"),
            token = json.optString("token"),
            enabled = json.optBoolean("enabled"),
        )
    }

    private fun JSONObject.optLongOrNull(key: String): Long? =
        if (!has(key) || isNull(key)) null else optLong(key)

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
}
