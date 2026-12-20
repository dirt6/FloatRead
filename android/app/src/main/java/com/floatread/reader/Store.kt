package com.floatread.reader

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

data class DocFile(
    val id: String,
    val name: String,
    val ext: String,
    val size: Long,
    val addedAt: Long,
    val lastOpenedAt: Long,
    val progress: String?,
    val notes: String?,
    val annotations: String?,
    val sha256: String?,
) {
    val storedName: String get() = if (ext.isBlank()) id else "$id.$ext"
    val hasNotes: Boolean get() = !notes.isNullOrBlank() || !annotations.isNullOrBlank()
}

data class ProgressInfo(val fraction: Float?, val label: String?)

private class LibraryDb(context: Context) : SQLiteOpenHelper(context, "floatread.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE files (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                ext TEXT NOT NULL DEFAULT '',
                size INTEGER NOT NULL DEFAULT 0,
                added_at INTEGER NOT NULL,
                last_opened_at INTEGER NOT NULL DEFAULT 0,
                progress TEXT,
                notes TEXT,
                annotations TEXT,
                sha256 TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_files_sha ON files(sha256)")
        db.execSQL("CREATE INDEX idx_files_opened ON files(last_opened_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE files ADD COLUMN annotations TEXT")
        }
    }

    private fun Cursor.toDoc(): DocFile {
        val progressIndex = getColumnIndex("progress")
        val notesIndex = getColumnIndex("notes")
        val annotationsIndex = getColumnIndex("annotations")
        val shaIndex = getColumnIndex("sha256")
        return DocFile(
            id = getString(getColumnIndexOrThrow("id")),
            name = getString(getColumnIndexOrThrow("name")),
            ext = getString(getColumnIndexOrThrow("ext")),
            size = getLong(getColumnIndexOrThrow("size")),
            addedAt = getLong(getColumnIndexOrThrow("added_at")),
            lastOpenedAt = getLong(getColumnIndexOrThrow("last_opened_at")),
            progress = if (progressIndex >= 0 && !isNull(progressIndex)) getString(progressIndex) else null,
            notes = if (notesIndex >= 0 && !isNull(notesIndex)) getString(notesIndex) else null,
            annotations = if (annotationsIndex >= 0 && !isNull(annotationsIndex)) getString(annotationsIndex) else null,
            sha256 = if (shaIndex >= 0 && !isNull(shaIndex)) getString(shaIndex) else null,
        )
    }

    fun list(): List<DocFile> {
        val result = ArrayList<DocFile>()
        readableDatabase.query(
            "files", null, null, null, null, null,
            "CASE WHEN last_opened_at > 0 THEN last_opened_at ELSE added_at END DESC, added_at DESC"
        ).use { c ->
            while (c.moveToNext()) result.add(c.toDoc())
        }
        return result
    }

    fun get(id: String): DocFile? {
        readableDatabase.query("files", null, "id = ?", arrayOf(id), null, null, null).use { c ->
            if (c.moveToFirst()) return c.toDoc()
        }
        return null
    }

    fun findBySha(sha: String): DocFile? {
        readableDatabase.query("files", null, "sha256 = ?", arrayOf(sha), null, null, null).use { c ->
            if (c.moveToFirst()) return c.toDoc()
        }
        return null
    }

    fun insert(file: DocFile) {
        val values = ContentValues().apply {
            put("id", file.id)
            put("name", file.name)
            put("ext", file.ext)
            put("size", file.size)
            put("added_at", file.addedAt)
            put("last_opened_at", file.lastOpenedAt)
            put("progress", file.progress)
            put("notes", file.notes)
            put("annotations", file.annotations)
            put("sha256", file.sha256)
        }
        writableDatabase.insertWithOnConflict("files", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun updateProgress(id: String, progress: String) {
        val values = ContentValues().apply { put("progress", progress) }
        writableDatabase.update("files", values, "id = ?", arrayOf(id))
    }

    fun updateNotes(id: String, notes: String) {
        val values = ContentValues().apply { put("notes", notes) }
        writableDatabase.update("files", values, "id = ?", arrayOf(id))
    }

    fun updateAnnotations(id: String, annotations: String) {
        val values = ContentValues().apply { put("annotations", annotations) }
        writableDatabase.update("files", values, "id = ?", arrayOf(id))
    }

    fun updateMeta(id: String, progress: String?, notes: String?) {
        val values = ContentValues().apply {
            if (progress != null) put("progress", progress)
            if (notes != null) put("notes", notes)
        }
        writableDatabase.update("files", values, "id = ?", arrayOf(id))
    }

    fun markOpened(id: String, time: Long) {
        val values = ContentValues().apply { put("last_opened_at", time) }
        writableDatabase.update("files", values, "id = ?", arrayOf(id))
    }

    fun delete(id: String) {
        writableDatabase.delete("files", "id = ?", arrayOf(id))
    }
}

object Store {
    const val KEY_LAST_ID = "last_id"
    const val KEY_DEVICE_NAME = "device_name"
    const val KEY_DEFAULT_FLOAT = "default_float"
    const val KEY_DEVICE_ID = "device_id"

    lateinit var app: Context
        private set
    lateinit var libraryDir: File
        private set
    private lateinit var db: LibraryDb
    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private val _files = MutableStateFlow<List<DocFile>>(emptyList())
    val files: StateFlow<List<DocFile>> = _files.asStateFlow()

    private val _lastId = MutableStateFlow<String?>(null)
    val lastId: StateFlow<String?> = _lastId.asStateFlow()

    private val _deviceName = MutableStateFlow("")
    val deviceName: StateFlow<String> = _deviceName.asStateFlow()

    private val _defaultFloat = MutableStateFlow(true)
    val defaultFloat: StateFlow<Boolean> = _defaultFloat.asStateFlow()

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        libraryDir = File(app.filesDir, "library").apply { mkdirs() }
        db = LibraryDb(app)
        prefs = app.getSharedPreferences("floatread", Context.MODE_PRIVATE)
        _lastId.value = prefs.getString(KEY_LAST_ID, null)
        _deviceName.value = prefs.getString(KEY_DEVICE_NAME, null) ?: defaultDeviceName()
        _defaultFloat.value = prefs.getBoolean(KEY_DEFAULT_FLOAT, true)
        refresh()
    }

    fun defaultDeviceName(): String {
        val manufacturer = Build.MANUFACTURER ?: ""
        val model = Build.MODEL ?: ""
        val name = when {
            model.startsWith(manufacturer, ignoreCase = true) -> model
            manufacturer.isBlank() -> model
            else -> "$manufacturer $model"
        }.trim()
        return name.ifBlank { "我的手机" }
    }

    fun refresh() {
        scope.launch {
            val list = withContext(io) { db.list() }
            _files.value = list
        }
    }

    fun deviceId(): String {
        var id = prefs.getString(KEY_DEVICE_ID, null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString().replace("-", "").take(16)
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
        }
        return id
    }

    fun setDeviceName(name: String) {
        val trimmed = name.trim().ifBlank { defaultDeviceName() }
        prefs.edit().putString(KEY_DEVICE_NAME, trimmed).apply()
        _deviceName.value = trimmed
    }

    fun setDefaultFloat(value: Boolean) {
        prefs.edit().putBoolean(KEY_DEFAULT_FLOAT, value).apply()
        _defaultFloat.value = value
    }

    fun lastIdValue(): String? = _lastId.value

    fun setLastId(id: String?) {
        if (id == null) prefs.edit().remove(KEY_LAST_ID).apply() else prefs.edit().putString(KEY_LAST_ID, id).apply()
        _lastId.value = id
    }

    fun fileSync(id: String): DocFile? = db.get(id)

    fun fileFor(id: String): File = File(libraryDir, fileSync(id)?.storedName ?: id)

    fun allFilesSync(): List<DocFile> = db.list()

    fun parseProgress(json: String?): ProgressInfo {
        if (json.isNullOrBlank()) return ProgressInfo(null, null)
        return try {
            val jo = JSONObject(json)
            when (jo.optString("kind")) {
                "pdf" -> {
                    val page = jo.optInt("page", 0)
                    val pages = jo.optInt("pages", 0)
                    val fraction = if (pages > 0) (page.toFloat() / pages).coerceIn(0f, 1f) else null
                    val label = when {
                        pages > 0 -> "第 $page / $pages 页"
                        page > 0 -> "第 $page 页"
                        else -> null
                    }
                    ProgressInfo(fraction, label)
                }
                else -> {
                    val ratio = jo.optDouble("ratio", 0.0).toFloat().coerceIn(0f, 1f)
                    val label = if (ratio >= 0.995f) "已读完" else "已读 ${(ratio * 100).roundToInt()}%"
                    ProgressInfo(ratio, label)
                }
            }
        } catch (err: Exception) {
            ProgressInfo(null, null)
        }
    }

    fun saveProgress(id: String, json: String) {
        val normalized = try {
            val jo = JSONObject(json)
            jo.put("updatedAt", System.currentTimeMillis())
            jo.toString()
        } catch (err: Exception) {
            return
        }
        scope.launch { withContext(io) { db.updateProgress(id, normalized) } }
    }

    fun saveNotes(id: String, notes: String) {
        scope.launch { withContext(io) { db.updateNotes(id, notes) } }
    }

    fun saveAnnotations(id: String, annotations: String) {
        scope.launch { withContext(io) { db.updateAnnotations(id, annotations) } }
    }

    fun saveAnnotationsBlocking(id: String, annotations: String) {
        runBlocking { withContext(io) { db.updateAnnotations(id, annotations) } }
    }

    fun markOpened(id: String) {
        val now = System.currentTimeMillis()
        prefs.edit().putString(KEY_LAST_ID, id).apply()
        _lastId.value = id
        scope.launch {
            withContext(io) { db.markOpened(id, now) }
            refresh()
        }
    }

    fun delete(id: String) {
        val file = fileSync(id)
        scope.launch {
            withContext(io) {
                db.delete(id)
                if (file != null) {
                    try { File(libraryDir, file.storedName).delete() } catch (_: Exception) {}
                }
            }
            if (_lastId.value == id) setLastId(null)
            refresh()
        }
    }

    fun updateMeta(id: String, progress: String?, notes: String?) {
        scope.launch { withContext(io) { db.updateMeta(id, progress, notes) } }
    }

    suspend fun importUri(uri: Uri, preferredName: String? = null): DocFile? = withContext(io) {
        val resolver = app.contentResolver
        val name = preferredName?.takeIf { it.isNotBlank() } ?: displayName(uri) ?: uri.lastPathSegment ?: "未命名"
        val mime = try { resolver.getType(uri) } catch (_: Exception) { null }
        val input = try {
            resolver.openInputStream(uri)
        } catch (err: Exception) {
            null
        } ?: throw IllegalStateException("无法读取文件")
        input.use { importStream(it, name, mime) }
    }

    private fun displayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        var name: String? = null
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val index = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0 && !c.isNull(index)) name = c.getString(index)
                }
            }
        } catch (_: Exception) {
        }
        return name
    }

    private fun extensionFromMime(mime: String?): String {
        if (mime.isNullOrBlank()) return ""
        return when {
            mime == "application/pdf" -> "pdf"
            mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            mime == "application/msword" -> "doc"
            mime == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            mime == "application/vnd.ms-excel" -> "xls"
            mime == "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            mime == "application/vnd.ms-powerpoint" -> "ppt"
            mime == "application/epub+zip" -> "epub"
            mime == "text/plain" -> "txt"
            mime == "text/markdown" -> "md"
            mime == "text/csv" -> "csv"
            mime.startsWith("image/") -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "png"
            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: ""
        }
    }

    private fun sanitizeName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.map { if (it.code < 32) ' ' else it }.joinToString("").trim()
        return cleaned.ifBlank { "未命名" }.take(180)
    }

    fun importStream(input: InputStream, originalName: String, mime: String? = null): DocFile {
        val safeName = sanitizeName(originalName)
        val temp = File(libraryDir, "tmp_" + UUID.randomUUID())
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            input.use { ins ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = ins.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        size += read
                    }
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            var ext = safeName.substringAfterLast('.', "").lowercase().takeIf { it.length in 1..8 } ?: ""
            if (ext.isBlank()) ext = extensionFromMime(mime)
            val existing = db.findBySha(sha)
            if (existing != null) {
                temp.delete()
                return existing
            }
            val id = UUID.randomUUID().toString()
            val storedName = if (ext.isBlank()) id else "$id.$ext"
            val target = File(libraryDir, storedName)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            val now = System.currentTimeMillis()
            val doc = DocFile(
                id = id,
                name = safeName,
                ext = ext,
                size = size,
                addedAt = now,
                lastOpenedAt = 0,
                progress = null,
                notes = null,
                annotations = null,
                sha256 = sha,
            )
            db.insert(doc)
            return doc
        } catch (err: Exception) {
            temp.delete()
            throw err
        }
    }

    fun importStreamBlocking(input: InputStream, name: String, mime: String? = null): DocFile =
        runBlocking { withContext(io) { importStream(input, name, mime) } }

    fun mergeReceivedBlocking(
        id: String,
        incomingProgress: String?,
        incomingNotes: String?,
        incomingAnnotations: String? = null,
    ): DocFile? =
        runBlocking {
            withContext(io) {
                val current = db.get(id) ?: return@withContext null
                val newProgress = incomingProgress?.takeIf { it.isNotBlank() }
                if (newProgress != null) {
                    val currentTime = progressTimestamp(current.progress)
                    val incomingTime = progressTimestamp(newProgress)
                    if (current.progress.isNullOrBlank() || incomingTime >= currentTime) {
                        db.updateProgress(id, newProgress)
                    }
                }
                val newNotes = incomingNotes?.takeIf { it.isNotBlank() }
                if (newNotes != null && current.notes.isNullOrBlank()) {
                    db.updateNotes(id, newNotes)
                }
                val newAnnotations = incomingAnnotations?.takeIf { it.isNotBlank() }
                if (newAnnotations != null) {
                    val merged = mergeAnnotations(current.annotations, newAnnotations)
                    if (!merged.isNullOrBlank() && merged != current.annotations) {
                        db.updateAnnotations(id, merged)
                    }
                }
                db.get(id)
            }
        }

    private fun parseAnnotations(value: String?): List<JSONObject> {
        if (value.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(value)
            (0 until array.length()).mapNotNull { index -> array.optJSONObject(index) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun mergeAnnotations(current: String?, incoming: String): String? {
        val merged = LinkedHashMap<String, JSONObject>()
        parseAnnotations(current).forEach { item ->
            val id = item.optString("id")
            if (id.isNotBlank()) merged[id] = item
        }
        var changed = false
        parseAnnotations(incoming).forEach { item ->
            val id = item.optString("id")
            if (id.isBlank()) return@forEach
            val existing = merged[id]
            if (existing == null || item.optLong("updatedAt", 0L) > existing.optLong("updatedAt", 0L)) {
                merged[id] = item
                changed = true
            }
        }
        if (!changed) return current
        val array = JSONArray()
        merged.values.sortedBy { it.optLong("createdAt", 0L) }.forEach { array.put(it) }
        return array.toString()
    }

    private fun progressTimestamp(json: String?): Long {
        if (json.isNullOrBlank()) return 0L
        return try {
            val jo = JSONObject(json)
            val ts = jo.optLong("updatedAt", 0L)
            if (ts > 0) ts else jo.optLong("ts", 0L)
        } catch (_: Exception) {
            0L
        }
    }

    fun importStreamAsync(input: InputStream, name: String, mime: String? = null, onDone: (DocFile?) -> Unit = {}) {
        scope.launch {
            val result = try {
                withContext(io) { importStream(input, name, mime) }
            } catch (err: Exception) {
                null
            }
            refresh()
            onDone(result)
        }
    }

    fun onMain(block: () -> Unit) {
        scope.launch { block() }
    }

    fun after(block: suspend CoroutineScope.() -> Unit) {
        scope.launch(block = block)
    }

    fun isDark(): Boolean =
        (app.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
}
