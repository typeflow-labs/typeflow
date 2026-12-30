// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.latin

import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.os.Build
import android.util.LruCache
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.InputContentInfoCompat
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import java.io.File

class ClipboardHistoryEntry(
    val id: Long,
    var timeStamp: Long,
    var isPinned: Boolean,
    val text: String?,
    val filename: String?,
    val mimeTypes: List<String>?
) : Comparable<ClipboardHistoryEntry> {

    val isImage: Boolean
        get() = filename != null && (mimeTypes == null || mimeTypes.isEmpty() || mimeTypes.any { it.startsWith("image/", ignoreCase = true) })

    // for display order
    override fun compareTo(other: ClipboardHistoryEntry): Int {
        val result = other.isPinned.compareTo(isPinned)
        if (result == 0) return other.timeStamp.compareTo(timeStamp)
        if (Settings.getValues()?.mClipboardHistoryPinnedFirst == false) return -result
        return result
    }

    fun getContentInfo(context: Context): InputContentInfoCompat {
        val effectiveMimes = (mimeTypes?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() } ?: listOf("image/png")).toTypedArray()
        return InputContentInfoCompat(
            getContentUri(context)!!,
            ClipDescription(text ?: "Image", effectiveMimes),
            null
        )
    }

    fun getContentUri(context: Context) = filename?.let {
        FileProvider.getUriForFile(
            context,
            context.getString(R.string.clipboard_provider_authority),
            File(ClipboardDao.clipFilesDir, it)
        )
    }

    fun getImageAspectRatio(): Float {
        val fn = filename ?: return 0.72f
        aspectCache[fn]?.let { return it }
        return try {
            val file = File(ClipboardDao.clipFilesDir, fn)
            if (!file.isFile || file.length() <= 0L) return 0.72f
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return 0.72f
            val ratio = (opts.outHeight.toFloat() / opts.outWidth.toFloat()).coerceIn(0.54f, 1.05f)
            aspectCache[fn] = ratio
            ratio
        } catch (_: Exception) {
            0.72f
        }
    }

    fun loadThumbnailBitmap(targetPx: Int = 420): Bitmap? {
        val fn = filename ?: return null
        val cacheKey = "$fn@$targetPx"
        thumbnailCache.get(cacheKey)?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        return try {
            val file = File(ClipboardDao.clipFilesDir, fn)
            if (!file.isFile || file.length() <= 0L) return null
            val path = file.absolutePath
            val boundsOpt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, boundsOpt)
            if (boundsOpt.outWidth <= 0 || boundsOpt.outHeight <= 0) return null

            var sample = 1
            while ((boundsOpt.outWidth / (sample * 2)) >= targetPx && (boundsOpt.outHeight / (sample * 2)) >= targetPx) {
                sample *= 2
            }
            val decodeOpt = BitmapFactory.Options().apply {
                inSampleSize = maxOf(1, sample)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(path, decodeOpt)?.also { bmp ->
                thumbnailCache.put(cacheKey, bmp)
            }
        } catch (e: Exception) {
            Log.w("ClipboardHistoryEntry", "could not decode thumbnail for clip $id", e)
            null
        }
    }

    @SuppressLint("SetTextI18n")
    fun setImageAndDescription(imageView: ImageView, textView: TextView) {
        if (filename == null) return
        val targetW = maxOf(360, imageView.resources.displayMetrics.widthPixels / 2)
        val bitmap = loadThumbnailBitmap(targetW)
        if (bitmap != null) {
            val radiusPx = 11f * imageView.resources.displayMetrics.density
            imageView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            imageView.clipToOutline = true
            imageView.scaleType = ImageView.ScaleType.CENTER_CROP
            imageView.setImageBitmap(bitmap)
            textView.text = null
            return
        }
        val mimes = mimeTypes ?: listOf("application/octet-stream")
        val description = if (text.isNullOrBlank()) ""
            else "\n" + textView.context.getString(R.string.item_description, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val info = imageView.context.contentResolver.getTypeInfo(mimes[0])
            info.icon.setTint(Settings.getValues().mColors.get(ColorType.EMOJI_CATEGORY))
            imageView.clipToOutline = false
            imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageView.setImageIcon(info.icon)
            textView.text = textView.context.getString(R.string.item_type, info.label.toString()) + description
            return
        }
        imageView.clipToOutline = false
        imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
        imageView.setImageResource(R.drawable.ic_dictionary)
        Settings.getValues().mColors.setColor(imageView, ColorType.EMOJI_CATEGORY)
        textView.text = textView.context.getString(R.string.item_type, mimes.first()) + description
    }

    companion object {
        private val thumbnailCache = LruCache<String, Bitmap>(32)
        private val aspectCache = java.util.concurrent.ConcurrentHashMap<String, Float>()

        @JvmStatic
        fun invalidateCacheForFile(filename: String?) {
            if (filename.isNullOrEmpty()) return
            aspectCache.remove(filename)
            val snapshot = thumbnailCache.snapshot().keys.filter { it.startsWith("$filename@") }
            snapshot.forEach { thumbnailCache.remove(it) }
        }

        @JvmStatic
        fun buildEditedBitmapContentInfo(context: Context, bitmap: Bitmap): InputContentInfoCompat? {
            return runCatching {
                if (!ClipboardDao.clipFilesDir.exists()) ClipboardDao.clipFilesDir.mkdirs()
                // Clean up stale temporary edited files older than 15 minutes
                val cutoff = System.currentTimeMillis() - 15 * 60 * 1000L
                ClipboardDao.clipFilesDir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("edited_tmp_") && f.lastModified() < cutoff) {
                        f.delete()
                    }
                }
                val outFile = File(ClipboardDao.clipFilesDir, "edited_tmp_${System.currentTimeMillis()}.png")
                outFile.outputStream().buffered().use { os ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, os)
                }
                val uri = FileProvider.getUriForFile(
                    context,
                    context.getString(R.string.clipboard_provider_authority),
                    outFile
                )
                InputContentInfoCompat(
                    uri,
                    ClipDescription("Скриншот", arrayOf("image/png")),
                    null
                )
            }.getOrNull()
        }
    }
}
