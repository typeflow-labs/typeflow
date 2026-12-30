// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.database

import android.content.ClipDescription
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.database.getStringOrNull
import helium314.keyboard.latin.ClipboardHistoryEntry
import helium314.keyboard.latin.ClipboardHistoryManager
import helium314.keyboard.latin.common.FileUtils
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ChecksumCalculator
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import java.io.File
import kotlin.collections.joinToString

/** Class providing cached access to the clipboard table */
// currently we should not need to worry about synchronizing access (though maybe we could addClip in a coroutine, then it might be relevant)
class ClipboardDao private constructor(private val db: Database) {
    interface Listener {
        fun onClipInserted(position: Int)
        fun onClipsRemoved(position: Int, count: Int)
        fun onClipMoved(oldPosition: Int, newPosition: Int)
        fun onClipsChanged() {}
    }

    var listener: Listener? = null

    // we clean up old clips when a new clip is added, but not too frequently
    private var lastClearOldClips = 0L

    // cache is loaded at start and never dropped
    private val cache = mutableListOf<ClipboardHistoryEntry>().apply {
        db.readableDatabase.query(
            TABLE,
            arrayOf(COLUMN_ID, COLUMN_TIMESTAMP, COLUMN_PINNED, COLUMN_TEXT, COLUMN_FILE, COLUMN_MIME_TYPE),
            null,
            null,
            null,
            null,
            "$COLUMN_PINNED, $COLUMN_TIMESTAMP DESC" // was only relevant in the initial approach of using a cursor instead of a cache
        ).use {
            while (it.moveToNext()) {
                add(ClipboardHistoryEntry(
                    it.getLong(0),
                    it.getLong(1),
                    it.getInt(2) != 0,
                    it.getStringOrNull(3),
                    it.getStringOrNull(4),
                    it.getStringOrNull(5)?.split('§')?.filter { it.isNotEmpty() },
                ))
            }
        }
        sort()
    }

    fun addClip(timestamp: Long, pinned: Boolean, text: String) = synchronized(this) {
        clearOldClips()
        val existingIndex = cache.indexOfFirst { it.text == text }
        if (existingIndex >= 0 && cache[existingIndex].timeStamp == timestamp)
            return@synchronized // nothing to do
        if (existingIndex >= 0) {
            updateTimestampAt(existingIndex, timestamp)
            return@synchronized
        }
        insertNewEntry(timestamp, pinned, text, null, null, null)
    }

    fun addClipUri(
        timestamp: Long,
        pinned: Boolean,
        uri: Uri,
        description: ClipDescription,
        context: Context
    ): ClipboardHistoryEntry? = synchronized(this) {
        clearOldClips()
        val maxMb = context.prefs().getInt(Settings.PREF_CLIPBOARD_FILES_SIZE_LIMIT, Defaults.PREF_CLIPBOARD_FILES_SIZE_LIMIT)
        val maxBytes = maxOf(1, maxMb).toLong() * 1_000_000L
        val tempFile = File(context.filesDir, "temp_clip_${System.nanoTime()}")
        tempFile.delete()
        runCatching {
            FileUtils.copyContentUriToNewFileWithMaxBytes(uri, context, tempFile, maxBytes)
        }.onFailure {
            tempFile.delete()
            return@synchronized null
        }

        val sniffedMime = sniffImageMimeFromMagicBytes(tempFile)
        val resolverMime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            ?.takeIf { !it.contains('*') }
        val descMimes = description.getMimeTypes().filter { it.isNotBlank() }
        val concreteMime = sniffedMime
            ?: resolverMime
            ?: descMimes.firstOrNull { !it.contains('*') }
            ?: if (descMimes.any { it.startsWith("image/", true) }) "image/png" else descMimes.firstOrNull()

        val extFromMime = concreteMime?.let {
            when (it.lowercase()) {
                "image/jpeg", "image/jpg" -> "jpg"
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(it)
            }
        }
        val extension = if (!extFromMime.isNullOrBlank()) ".$extFromMime" else ""

        if (!clipFilesDir.exists()) clipFilesDir.mkdirs()
        val sha256 = ChecksumCalculator.checksum(tempFile)
        val file = File(clipFilesDir, sha256 + extension)

        val existingIndex = cache.indexOfFirst { it.filename == file.name || (it.filename?.substringBefore('.') == sha256) }
        if (existingIndex >= 0) {
            val existing = cache[existingIndex]
            if (timestamp > existing.timeStamp) {
                updateTimestampAt(existingIndex, timestamp)
            }
            tempFile.delete()
            return@synchronized existing
        }
        if (!tempFile.renameTo(file)) {
            runCatching {
                tempFile.copyTo(file, overwrite = true)
                tempFile.delete()
            }.onFailure {
                tempFile.delete()
                return@synchronized null
            }
        }
        val finalMimes = buildList {
            if (!concreteMime.isNullOrBlank()) add(concreteMime)
            descMimes.forEach { m -> if (m !in this && m != "*/*") add(m) }
            if (isEmpty()) add("image/png")
        }
        val cleanLabel = description.label?.toString()?.takeIf {
            !it.startsWith("content://", true) && !it.startsWith("file://", true) && it.length <= 80
        }
        insertNewEntry(timestamp, pinned, cleanLabel, file.name, finalMimes, context)
        return@synchronized cache.firstOrNull { it.filename == file.name }
    }

    private fun sniffImageMimeFromMagicBytes(file: File): String? {
        return runCatching {
            val header = ByteArray(12)
            val read = file.inputStream().use { it.read(header) }
            if (read < 4) return@runCatching null
            val b0 = header[0].toInt() and 0xFF
            val b1 = header[1].toInt() and 0xFF
            val b2 = header[2].toInt() and 0xFF
            val b3 = header[3].toInt() and 0xFF
            when {
                b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 -> "image/png"
                b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF -> "image/jpeg"
                b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38 -> "image/gif"
                read >= 12 && b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
                    (header[8].toInt() and 0xFF) == 0x57 &&
                    (header[9].toInt() and 0xFF) == 0x45 &&
                    (header[10].toInt() and 0xFF) == 0x42 &&
                    (header[11].toInt() and 0xFF) == 0x50 -> "image/webp"
                else -> null
            }
        }.getOrNull()
    }

    // keep pinned and the first non-pinned, others can be deleted
    private fun deleteIfSizeExceeded(prefs: SharedPreferences) {
        val sizeLimit = prefs.getInt(Settings.PREF_CLIPBOARD_FILES_SIZE_LIMIT, Defaults.PREF_CLIPBOARD_FILES_SIZE_LIMIT) * 1000000
        var size = 0L
        var keepMin = 1
        val toRemove = mutableListOf<ClipboardHistoryEntry>()
        cache.forEach {
            if (it.filename == null) return@forEach
            val file = File(clipFilesDir, it.filename)
            size += file.length()
            if (it.isPinned)
                return@forEach
            if (size > sizeLimit) {
                if (keepMin > 0) --keepMin
                else toRemove.add(it)
            }
        }
        delete(toRemove)
    }

    /** only public for restoring backups */
    fun insertNewEntry(timestamp: Long, pinned: Boolean, text: String?, filename: String?, mimeTypes: List<String>?, context: Context?) {
        val cv = ContentValues(5)
        cv.put(COLUMN_TIMESTAMP, timestamp)
        cv.put(COLUMN_PINNED, pinned)
        cv.put(COLUMN_TEXT, text)
        cv.put(COLUMN_FILE, filename)
        // § should be a safe separator, not allowed in mime types: https://datatracker.ietf.org/doc/html/rfc6838#section-4.2
        cv.put(COLUMN_MIME_TYPE, mimeTypes?.joinToString("§"))
        val rowId = db.writableDatabase.insert(TABLE, null, cv)

        val entry = ClipboardHistoryEntry(rowId, timestamp, pinned, text, filename, mimeTypes)
        if (filename != null && context != null)
            deleteIfSizeExceeded(context.prefs())
        cache.add(entry)
        cache.sort()
        listener?.onClipInserted(cache.indexOf(entry))
    }

    private fun updateTimestampAt(index: Int, timestamp: Long) {
        val entry = cache[index]
        entry.timeStamp = timestamp
        cache.sort()
        listener?.onClipMoved(index, cache.indexOf(entry))
        val cv = ContentValues(1)
        cv.put(COLUMN_TIMESTAMP, timestamp)
        db.writableDatabase.update(TABLE, cv, "$COLUMN_ID = ${entry.id}", null)
    }

    fun isPinned(index: Int) = cache[index].isPinned

    fun getAt(index: Int) = cache[index]

    fun get(id: Long) = cache.firstOrNull { it.id == id }

    fun getAll(): List<ClipboardHistoryEntry> = cache

    fun latestNonPinnedTimestamp(): Long = synchronized(this) {
        cache.filter { !it.isPinned }.maxOfOrNull { it.timeStamp } ?: 0L
    }

    fun replaceImageBitmapById(id: Long, bitmap: Bitmap): Boolean = synchronized(this) {
        val idx = cache.indexOfFirst { it.id == id }
        if (idx < 0) return@synchronized false
        val old = cache[idx]
        val oldFn = old.filename ?: return@synchronized false
        if (!clipFilesDir.exists()) clipFilesDir.mkdirs()
        val tempFile = File(clipFilesDir, "edit_swap_${System.nanoTime()}.png")
        val wrote = runCatching {
            tempFile.outputStream().buffered().use { os ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, os)
            }
            tempFile.isFile && tempFile.length() > 0L
        }.getOrDefault(false)
        if (!wrote) {
            tempFile.delete()
            return@synchronized false
        }
        val sha256 = ChecksumCalculator.checksum(tempFile)
        val newName = "$sha256.png"
        val destFile = File(clipFilesDir, newName)
        if (!tempFile.renameTo(destFile)) {
            runCatching {
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }.onFailure {
                tempFile.delete()
                return@synchronized false
            }
        }
        if (oldFn != newName && cache.none { it.id != id && it.filename == oldFn }) {
            File(clipFilesDir, oldFn).delete()
        }
        ClipboardHistoryEntry.invalidateCacheForFile(oldFn)
        ClipboardHistoryEntry.invalidateCacheForFile(newName)
        val newMimes = listOf("image/png")
        val updated = ClipboardHistoryEntry(old.id, old.timeStamp, old.isPinned, old.text, newName, newMimes)
        cache[idx] = updated
        val cv = ContentValues(2).apply {
            put(COLUMN_FILE, newName)
            put(COLUMN_MIME_TYPE, "image/png")
        }
        db.writableDatabase.update(TABLE, cv, "$COLUMN_ID = ${old.id}", null)
        listener?.onClipsChanged()
        true
    }

    fun count() = cache.size

    fun sort() = cache.sort()

    fun togglePinned(id: Long) = synchronized(this) {
        val entry = cache.firstOrNull { it.id == id } ?: return@synchronized
        entry.isPinned = !entry.isPinned
        entry.timeStamp = System.currentTimeMillis()
        val oldPos = cache.indexOf(entry)
        cache.sort()
        val newPos = cache.indexOf(entry)
        val cv = ContentValues(2)
        cv.put(COLUMN_PINNED, entry.isPinned)
        cv.put(COLUMN_TIMESTAMP, entry.timeStamp)
        db.writableDatabase.update(TABLE, cv, "$COLUMN_ID = ${entry.id}", null)
        if (listener != null) {
            if (oldPos >= 0 && newPos >= 0 && oldPos != newPos) {
                listener?.onClipMoved(oldPos, newPos)
            }
            listener?.onClipsChanged()
        }
    }

    // RecyclerView swipe initiates this, so we don't call listener directly here when swiping by raw index
    fun deleteClipAt(index: Int) {
        if (index in cache.indices) {
            delete(listOf(cache[index]))
        }
    }

    fun deleteClipById(id: Long): Boolean = synchronized(this) {
        val entry = cache.firstOrNull { it.id == id } ?: return@synchronized false
        if (entry.isPinned) return@synchronized false
        delete(listOf(entry))
        listener?.onClipsChanged()
        return@synchronized true
    }

    private fun delete(entries: List<ClipboardHistoryEntry>) = synchronized(this) {
        if (entries.isEmpty()) return@synchronized
        cache.removeAll(entries)
        db.writableDatabase.delete(TABLE, "$COLUMN_ID IN (${entries.joinToString(",") { it.id.toString() }})", null)
        entries.forEach { if (it.filename != null) File(clipFilesDir, it.filename).delete() }
    }

    fun purgeMatchingUnpinnedOtp(rawText: String) = synchronized(this) {
        val trimmed = rawText.trim()
        val toRemove = cache.filter { !it.isPinned && it.filename == null && it.text?.trim() == trimmed }
        if (toRemove.isNotEmpty()) {
            delete(toRemove)
            listener?.onClipsChanged()
        }
    }

    fun replaceTextById(id: Long, newText: String): Boolean = synchronized(this) {
        val idx = cache.indexOfFirst { it.id == id }
        if (idx < 0 || cache[idx].filename != null) return@synchronized false
        val old = cache[idx]
        val updated = ClipboardHistoryEntry(old.id, old.timeStamp, old.isPinned, newText, null, null)
        cache[idx] = updated
        val cv = ContentValues(1).apply { put(COLUMN_TEXT, newText) }
        db.writableDatabase.update(TABLE, cv, "$COLUMN_ID = ${old.id}", null)
        listener?.onClipsChanged()
        true
    }

    fun clearOldClips(now: Boolean = false) {
        if (listener != null)
            return // never clear when clipboard is visible
        if (!now && lastClearOldClips > SystemClock.elapsedRealtime() - 5 * 1000)
            return

        lastClearOldClips = SystemClock.elapsedRealtime()
        val nowMs = System.currentTimeMillis()

        // Always auto-expire unpinned one-time SMS/OTP codes older than 3 minutes so dead codes don't pile up
        val otpMinTime = nowMs - 3 * 60 * 1000L
        val expiredOtps = cache.filter { entry ->
            !entry.isPinned && entry.filename == null && entry.timeStamp < otpMinTime &&
                !entry.text.isNullOrBlank() &&
                ClipboardHistoryManager.extractOtpCode(entry.text.replace(Regex("\\s+"), " ").trim()) != null
        }
        if (expiredOtps.isNotEmpty()) {
            delete(expiredOtps)
        }

        val retentionTime = Settings.getValues()?.mClipboardHistoryRetentionTime ?: 121L
        if (retentionTime > 120) return
        val minTime = nowMs - retentionTime * 60 * 1000L
        val toRemove = cache.filter { it.timeStamp < minTime && !it.isPinned }
        delete(toRemove)
    }

    fun clearNonPinned() {
        val unpinned = cache.filter { !it.isPinned }
        if (unpinned.isEmpty())
            return // nothing to remove
        delete(unpinned)
        listener?.onClipsChanged()
    }

    fun clear() {
        val prevCount = count()
        if (prevCount == 0) return
        cache.clear()
        db.writableDatabase.delete(TABLE, null, null)
        listener?.onClipsChanged()
    }

    fun cleanupFiles(prefs: SharedPreferences) {
        if (!prefs.getBoolean(Settings.PREF_CLIPBOARD_USE_FILES, Defaults.PREF_CLIPBOARD_USE_FILES)) {
            delete(cache.filter { it.filename != null && !it.isPinned })
            return
        }

        val files = clipFilesDir.listFiles()?.toMutableList() ?: return
        val fnames = files.mapTo(HashSet()) { it.name }
        val entries = cache.filter { it.filename != null }
        val enames = entries.mapTo(HashSet()) { it.filename }

        val nowCleanup = System.currentTimeMillis()
        val filesToRemove = files.filter { f ->
            if (f.name.startsWith("edited_tmp_")) {
                f.lastModified() < nowCleanup - 15 * 60 * 1000L
            } else {
                f.name !in enames
            }
        }
        val entriesToRemove = entries.filter { it.filename!! !in fnames }
        if (filesToRemove.isEmpty() && entriesToRemove.isEmpty()) {
            deleteIfSizeExceeded(prefs)
            return
        }

        Log.w(TAG, "deleting ${filesToRemove.size} files and ${entriesToRemove.size} clipboard entries")
        filesToRemove.forEach { it.delete() }
        delete(entriesToRemove)

        deleteIfSizeExceeded(prefs)
    }

    companion object {
        private const val TAG = "ClipboardDao"

        private const val TABLE = "CLIPBOARD"
        // it's possible timestamp is not unique, so we use a separate ID
        // ID is generated and returned on insert, see https://sqlite.org/rowidtable.html
        private const val COLUMN_ID = "ID"
        private const val COLUMN_TIMESTAMP = "TIMESTAMP"
        private const val COLUMN_PINNED = "PINNED"
        private const val COLUMN_TEXT = "TEXT" // we could enforce unique text, but that's only necessary if we can drop the cache (later)
        private const val COLUMN_FILE = "FILE" // path relative to files dir
        private const val COLUMN_MIME_TYPE = "MIME_TYPE" // for files, actually a list of mime types according to clipboard description
        const val CREATE_TABLE = """
            CREATE TABLE $TABLE (
                $COLUMN_ID INTEGER PRIMARY KEY,
                $COLUMN_TIMESTAMP INTEGER NOT NULL,
                $COLUMN_PINNED TINYINT NOT NULL,
                $COLUMN_TEXT TEXT
            )
        """

        const val ADD_FILE_COLUMN = "ALTER TABLE $TABLE ADD COLUMN $COLUMN_FILE TEXT"
        const val ADD_MIME_TYPE_COLUMN = "ALTER TABLE $TABLE ADD COLUMN $COLUMN_MIME_TYPE TEXT"

        private var instance: ClipboardDao? = null
        lateinit var clipFilesDir: File
            private set

        /** Returns the instance or creates a new one. Returns null if instance can't be created (e.g. no access to db due to device being locked) */
        fun getInstance(context: Context): ClipboardDao? {
            if (instance == null)
                try {
                    instance = ClipboardDao(Database.getInstance(context))
                    clipFilesDir = File(context.filesDir, "clipboard")
                    clipFilesDir.mkdirs()
                    instance?.cleanupFiles(context.prefs())
                } catch (e: Throwable) {
                    Log.e(TAG, "can't create ClipboardDao", e)
                }
            return instance
        }

        private fun ClipDescription.getMimeTypes(): List<String> {
            val types = mutableListOf<String>()
            for (i in 0..<mimeTypeCount) {
                types.add(getMimeType(i))
            }
            if (types.isEmpty())
                types.add("*/*")
            return types
        }
    }
}

class ClipboardContentProvider : FileProvider()
