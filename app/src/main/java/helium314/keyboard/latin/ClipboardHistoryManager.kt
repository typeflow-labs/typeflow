// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.latin

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.graphics.Outline
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import helium314.keyboard.compat.ClipboardManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.TypeFlowVectorIconDrawable
import helium314.keyboard.keyboard.buildOneUi9FrostedGlassDrawable
import helium314.keyboard.keyboard.clipboard.ClipboardPermissionActivity
import helium314.keyboard.keyboard.clipboard.ClipboardSlashSnippets
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.isValidNumber
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ExecutorUtils
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.dpToPx
import helium314.keyboard.latin.utils.isDarkColor
import helium314.keyboard.latin.utils.prefs
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Collections

class ClipboardHistoryManager(
    private val latinIME: LatinIME
) : ClipboardManager.OnPrimaryClipChangedListener {

    private lateinit var clipboardManager: ClipboardManager
    private var clipboardSuggestionView: View? = null
    private var clipboardDao: ClipboardDao? = null
    private var tempPrimaryClip = false
    private var lastSyncedTextHash: Int = 0
    private var lastObservedPrimaryText: String? = null
    private var lastObservedPrimaryClipTs: Long = -1L
    private var lastSyncedImageKey: String = ""
    @Volatile
    private var lastFreshScreenshotId: Long = -1L
    private var dismissedSlashToken: String? = null
    private val ingestedMediaStoreIds: MutableSet<Long> = Collections.synchronizedSet(HashSet())
    @Volatile
    private var mediaSyncRunning = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaStoreObserver: ContentObserver? = null
    private val mediaObserverRunnable = Runnable {
        syncRecentMediaStoreScreenshotsAsync(retryAttempt = 0)
    }

    // RAM-only storage for sensitive clips (password managers: EXTRA_IS_SENSITIVE), 60-second TTL, 0 SQLite writes
    @Volatile
    private var ephemeralSensitiveText: String? = null
    @Volatile
    private var ephemeralSensitiveExpiresAt: Long = 0L

    private fun isIncognitoActive(): Boolean {
        return latinIME.mSettings.current?.mIncognitoModeEnabled == true
    }

    fun onCreate() {
        clipboardManager = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.addPrimaryClipChangedListener(this)
        clipboardDao = ClipboardDao.getInstance(latinIME)
        registerLiveScreenshotObserver()
        if (latinIME.mSettings.current?.mClipboardHistoryEnabled == true) {
            fetchPrimaryClip()
            syncRecentMediaStoreScreenshotsAsync(retryAttempt = 0)
        }
    }

    fun onDestroy() {
        mainHandler.removeCallbacks(mediaObserverRunnable)
        unregisterLiveScreenshotObserver()
        if (this::clipboardManager.isInitialized) {
            clipboardManager.removePrimaryClipChangedListener(this)
        }
    }

    private fun registerLiveScreenshotObserver() {
        if (mediaStoreObserver != null) return
        val obs = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                if (latinIME.mSettings.current?.mClipboardHistoryEnabled != true) return
                mainHandler.removeCallbacks(mediaObserverRunnable)
                mainHandler.postDelayed(mediaObserverRunnable, 220L)
            }
        }
        runCatching {
            latinIME.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                obs
            )
            mediaStoreObserver = obs
        }.onFailure { e ->
            Log.w(TAG, "Could not register MediaStore screenshot observer", e)
        }
    }

    private fun unregisterLiveScreenshotObserver() {
        val obs = mediaStoreObserver ?: return
        mediaStoreObserver = null
        runCatching { latinIME.contentResolver.unregisterContentObserver(obs) }
    }

    override fun onPrimaryClipChanged() {
        if (latinIME.mSettings.current?.mClipboardHistoryEnabled == true) {
            fetchPrimaryClip()
            dontShowCurrentSuggestion = false
        }
    }

    private fun extractImageUri(item: ClipData.Item, desc: ClipDescription?): Uri? {
        val u = item.uri ?: return null
        if (desc?.hasMimeType("image/*") == true) return u
        val crType = runCatching { latinIME.contentResolver.getType(u) }.getOrNull()
        if (crType?.startsWith("image/", ignoreCase = true) == true) return u
        if (item.text == null) {
            val s = u.toString()
            if (s.contains("image", true) ||
                s.contains("photo", true) ||
                s.contains("screenshot", true) ||
                s.contains("/media/", true) ||
                s.endsWith(".png", true) ||
                s.endsWith(".jpg", true) ||
                s.endsWith(".jpeg", true) ||
                s.endsWith(".webp", true) ||
                s.endsWith(".gif", true)
            ) {
                return u
            }
        }
        return null
    }

    private fun extractPureText(item: ClipData.Item, desc: ClipDescription?): String? {
        item.text?.toString()?.let { if (it.isNotBlank()) return it }
        item.htmlText?.let {
            val coerced = runCatching { item.coerceToText(latinIME)?.toString() }.getOrNull()
            if (!coerced.isNullOrBlank()) return coerced
        }
        if (item.uri == null && desc?.hasMimeType("text/*") == true) {
            val coerced = runCatching { item.coerceToText(latinIME)?.toString() }.getOrNull()
            if (!coerced.isNullOrBlank()) return coerced
        }
        return null
    }

    /**
     * Sync system clipboard + recent Samsung screenshots when IME window gains focus
     * (crucial on Samsung One UI / Android 10+, where background `onPrimaryClipChanged`
     * returns `null` while the keyboard is hidden).
     */
    fun syncFromSystemClipboardOnFocus(): Boolean {
        val curSettings = latinIME.mSettings.current ?: return false
        if (!this::clipboardManager.isInitialized || !curSettings.mClipboardHistoryEnabled || tempPrimaryClip) return false

        syncRecentMediaStoreScreenshotsAsync()

        var discoveredNewPrimary = false
        try {
            val clipData = clipboardManager.primaryClip ?: return false
            if (clipData.itemCount == 0) return false
            val desc = clipData.description
            val clipTs = ClipboardManagerCompat.getRawClipTimestamp(clipData)
            val nowMs = clockMillis()
            for (idx in 0 until minOf(clipData.itemCount, 3)) {
                val item = clipData.getItemAt(idx) ?: continue
                // 1. Always check image URI FIRST — never call coerceToText() on an image URI!
                val imgUri = extractImageUri(item, desc)
                if (imgUri != null) {
                    if (maySaveFromUri(imgUri, latinIME)) {
                        val imgKey = "$imgUri@$clipTs"
                        if (imgKey != lastSyncedImageKey) {
                            val ts = if (clipTs > 0L) clipTs else nowMs
                            val saved = clipboardDao?.addClipUri(
                                ts,
                                false,
                                imgUri,
                                desc ?: ClipDescription("Image", arrayOf("image/*")),
                                latinIME
                            )
                            if (saved != null) {
                                lastSyncedImageKey = imgKey
                                dontShowCurrentSuggestion = false
                                discoveredNewPrimary = true
                            }
                        }
                    }
                    continue
                }

                // 2. Pure text item
                val rawText = extractPureText(item, desc)?.trim() ?: ""
                if (rawText.isNotEmpty()) {
                    val isSens = runCatching { ClipboardManagerCompat.getClipSensitivity(desc) }.getOrNull() == true
                    if (isSens) {
                        if (idx == 0) {
                            ephemeralSensitiveText = rawText
                            ephemeralSensitiveExpiresAt = nowMs + SENSITIVE_TTL_MILLIS
                            dontShowCurrentSuggestion = false
                            discoveredNewPrimary = true
                        }
                        continue
                    }
                    if (isIncognitoActive()) continue
                    if (idx == 0) {
                        val h = rawText.hashCode()
                        val alreadyObservedSameClip = (rawText == lastObservedPrimaryText) &&
                            (clipTs <= 0L || clipTs == lastObservedPrimaryClipTs)
                        if (alreadyObservedSameClip) {
                            // CRITICAL FIX: Do NOT re-bump unchanged primaryClip text to `System.currentTimeMillis()`
                            // on every input focus change — otherwise stale copied text jumps ahead of fresh MediaStore
                            // screenshots (`DATE_ADDED` in seconds) and suppresses the inline screenshot paste chip!
                            continue
                        }
                        lastObservedPrimaryText = rawText
                        lastObservedPrimaryClipTs = clipTs
                        if (h != lastSyncedTextHash) {
                            lastSyncedTextHash = h
                            lastFreshScreenshotId = -1L
                            dontShowCurrentSuggestion = false
                            discoveredNewPrimary = true
                        }
                    }
                    val ts = if (clipTs > 0L) clipTs else (nowMs - idx * 50L)
                    clipboardDao?.addClip(ts, false, rawText)
                } else if (!isIncognitoActive() && idx == 0 && item.uri != null && desc != null && maySaveFromUri(item.uri, latinIME)) {
                    val ts = if (clipTs > 0L) clipTs else nowMs
                    clipboardDao?.addClipUri(ts, false, item.uri, desc, latinIME)
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "syncFromSystemClipboardOnFocus warning", e)
        }
        return discoveredNewPrimary
    }

    /**
     * Samsung One UI & Android 11-16 save Power+VolDown screenshots directly to MediaStore
     * (`Pictures/Screenshots` / `DCIM/Screenshots`) with `IS_PENDING = 1` for ~250-600ms while flushing PNG bytes.
     * Waits for `IS_PENDING == 0` with automatic backoff retries and never blacklists pending IDs!
     */
    fun syncRecentMediaStoreScreenshotsAsync(retryAttempt: Int = 0, onIngestedOnUi: (() -> Unit)? = null) {
        if (isIncognitoActive() || !ClipboardPermissionActivity.hasMediaImagesPermission(latinIME)) return
        val saveUriData = latinIME.prefs().getBoolean(Settings.PREF_CLIPBOARD_USE_FILES, Defaults.PREF_CLIPBOARD_USE_FILES)
        if (!saveUriData) return
        if (mediaSyncRunning) {
            if (retryAttempt <= 5) {
                mainHandler.postDelayed({ syncRecentMediaStoreScreenshotsAsync(retryAttempt + 1, onIngestedOnUi) }, 300L)
            }
            return
        }

        mediaSyncRunning = true
        ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
            var addedAny = false
            var addedFreshForBar = false
            var sawPendingScreenshot = false
            try {
                val nowMs = System.currentTimeMillis()
                val minDateAddedSec = (nowMs / 1000L) - 900L // last 15 minutes
                val projection = buildList {
                    add(MediaStore.Images.Media._ID)
                    add(MediaStore.Images.Media.DISPLAY_NAME)
                    add(MediaStore.Images.Media.MIME_TYPE)
                    add(MediaStore.Images.Media.DATE_ADDED)
                    add(MediaStore.Images.Media.SIZE)
                    add(MediaStore.Images.Media.DATE_MODIFIED)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        add(MediaStore.Images.Media.RELATIVE_PATH)
                        add(MediaStore.MediaColumns.IS_PENDING)
                    }
                }.toTypedArray()

                val bundleSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                val cursor = if (bundleSupported) {
                    val queryArgs = android.os.Bundle().apply {
                        putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Images.Media.DATE_ADDED} >= ?")
                        putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(minDateAddedSec.toString()))
                        putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.Images.Media.DATE_ADDED} DESC")
                        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    }
                    latinIME.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, queryArgs, null)
                } else {
                    latinIME.contentResolver.query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        "${MediaStore.Images.Media.DATE_ADDED} >= ?",
                        arrayOf(minDateAddedSec.toString()),
                        "${MediaStore.Images.Media.DATE_ADDED} DESC"
                    )
                }

                cursor?.use { c ->
                    var inspected = 0
                    while (c.moveToNext() && inspected < 6) {
                        inspected++
                        val mediaId = c.getLong(0)
                        if (mediaId in ingestedMediaStoreIds) continue
                        val displayName = c.getString(1).orEmpty()
                        val mime = c.getString(2)?.takeIf { it.startsWith("image/", true) } ?: "image/png"
                        val rawDateAdded = c.getLong(3)
                        val fileSize = if (!c.isNull(4)) c.getLong(4) else 0L
                        val rawDateModified = if (c.columnCount > 5 && !c.isNull(5)) c.getLong(5) else 0L
                        val relPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && c.columnCount > 6) {
                            c.getString(6).orEmpty()
                        } else ""
                        val isPending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && c.columnCount > 7 && !c.isNull(7)) {
                            c.getInt(7) != 0
                        } else false

                        val dateAddedMs = if (rawDateAdded > 10_000_000_000L) rawDateAdded else rawDateAdded * 1000L
                        val dateModMs = if (rawDateModified > 10_000_000_000L) rawDateModified else rawDateModified * 1000L
                        val effectiveEventMs = maxOf(dateAddedMs, dateModMs).takeIf { it > 0L } ?: nowMs

                        val isPartialUserSelected = ClipboardPermissionActivity.hasPartialOnlyMediaPermission(latinIME)
                        val looksLikeScreenshot = isScreenshotOrSmartSelectMedia(displayName, relPath, isPartialUserSelected)
                        if (!looksLikeScreenshot) continue

                        if (isPending || fileSize <= 0L) {
                            // Still flushing PNG to disk — do NOT blacklist `mediaId`, schedule fast retry!
                            if (nowMs - effectiveEventMs <= 35_000L) {
                                sawPendingScreenshot = true
                            }
                            continue
                        }

                        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, mediaId)
                        val isVeryFresh = (nowMs - effectiveEventMs) in -5_000L..90_000L
                        val latestOtherTs = clipboardDao?.latestNonPinnedTimestamp() ?: 0L
                        val tsMs = when {
                            isVeryFresh -> minOf(nowMs, maxOf(effectiveEventMs, latestOtherTs + 1L, nowMs - 2_500L))
                            effectiveEventMs > 0L -> minOf(nowMs, effectiveEventMs)
                            else -> nowMs
                        }
                        val saved = clipboardDao?.addClipUri(
                            tsMs,
                            false,
                            uri,
                            ClipDescription("Скриншот", arrayOf(mime)),
                            latinIME
                        )
                        if (saved != null) {
                            ingestedMediaStoreIds.add(mediaId)
                            addedAny = true
                            if (nowMs - tsMs <= RECENT_TIME_MILLIS) {
                                lastFreshScreenshotId = saved.id
                                addedFreshForBar = true
                            }
                        } else if (nowMs - effectiveEventMs <= 15_000L) {
                            sawPendingScreenshot = true
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "MediaStore screenshot sync skipped", t)
            } finally {
                mediaSyncRunning = false
                if (addedAny) {
                    latinIME.mHandler.post {
                        if (addedFreshForBar) {
                            dontShowCurrentSuggestion = false
                            if (!latinIME.mInputLogic.isComposingWord) {
                                latinIME.setNeutralSuggestionStrip()
                            } else {
                                latinIME.mHandler.postResumeSuggestions(false)
                            }
                        }
                        onIngestedOnUi?.invoke()
                    }
                }
                if (sawPendingScreenshot && retryAttempt < 7) {
                    mainHandler.postDelayed({
                        syncRecentMediaStoreScreenshotsAsync(retryAttempt + 1, onIngestedOnUi)
                    }, 380L)
                }
            }
        }
    }

    fun syncRecentMediaStoreScreenshotsAsync(onIngestedOnUi: (() -> Unit)?) {
        syncRecentMediaStoreScreenshotsAsync(retryAttempt = 0, onIngestedOnUi = onIngestedOnUi)
    }

    private fun fetchPrimaryClip() {
        if (tempPrimaryClip) return
        val clipData = try { clipboardManager.primaryClip } catch (_: Throwable) { null } ?: return
        if (clipData.itemCount == 0) return
        val clipItem = clipData.getItemAt(0) ?: return
        val description = clipData.description
        val rawTs = ClipboardManagerCompat.getRawClipTimestamp(clipData)
        val nowMs = clockMillis()
        val timeStamp = maxOf(rawTs, nowMs)

        val isSens = runCatching { ClipboardManagerCompat.getClipSensitivity(description) }.getOrNull() == true
        if (isSens) {
            val secret = extractPureText(clipItem, description)?.takeIf { it.isNotBlank() }
            if (secret != null) {
                ephemeralSensitiveText = secret
                ephemeralSensitiveExpiresAt = nowMs + SENSITIVE_TTL_MILLIS
            }
            return
        }
        if (isIncognitoActive()) return

        val imgUri = extractImageUri(clipItem, description)
        if (imgUri != null) {
            if (maySaveFromUri(imgUri, latinIME)) {
                val imgKey = "$imgUri@$rawTs"
                val saved = clipboardDao?.addClipUri(
                    timeStamp,
                    false,
                    imgUri,
                    description ?: ClipDescription("Image", arrayOf("image/*")),
                    latinIME
                )
                if (saved != null) {
                    lastSyncedImageKey = imgKey
                }
            }
            return
        }

        val pureText = extractPureText(clipItem, description)
        if (!pureText.isNullOrBlank()) {
            val trimmed = pureText.trim()
            lastObservedPrimaryText = trimmed
            lastObservedPrimaryClipTs = rawTs
            lastSyncedTextHash = trimmed.hashCode()
            lastFreshScreenshotId = -1L
            clipboardDao?.addClip(timeStamp, false, pureText)
        } else if (clipItem.uri != null && description != null && maySaveFromUri(clipItem.uri, latinIME)) {
            lastFreshScreenshotId = -1L
            clipboardDao?.addClipUri(timeStamp, false, clipItem.uri, description, latinIME)
        }
    }

    fun getPrimaryClipIfText(): String? {
        if (tempPrimaryClip) return null
        val clipData = try { clipboardManager.primaryClip } catch (_: Throwable) { null } ?: return null
        if (clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        if (extractImageUri(clipItem, clipData.description) != null) return null
        return extractPureText(clipItem, clipData.description)?.takeIf { it.isNotEmpty() }
    }

    fun pasteWithoutChangingClips(content: InputContentInfoCompat) {
        Log.d(TAG, "trying fallback pasting with system clipboard")
        val targetPkg = latinIME.currentInputEditorInfo?.packageName
        if (!targetPkg.isNullOrBlank()) {
            runCatching {
                latinIME.grantUriPermission(
                    targetPkg,
                    content.contentUri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        val primaryClip = try { clipboardManager.primaryClip } catch (_: Throwable) { null }
        val tempClip = ClipData(content.description, ClipData.Item(content.contentUri))
        tempPrimaryClip = true
        runCatching { clipboardManager.setPrimaryClip(tempClip) }
        latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
            Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        tempPrimaryClip = false
        if (primaryClip == null)
            return
        GlobalScope.launch {
            delay(650)
            try {
                tempPrimaryClip = true
                clipboardManager.setPrimaryClip(primaryClip)
            } catch (e: Exception) {
                Log.i(TAG, "could not go back to old primary clip", e)
                val clip = clipboardDao?.getAll()?.firstOrNull { it.timeStamp == ClipboardManagerCompat.getClipTimestamp(primaryClip) }
                if (clip?.filename != null)
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription(clip.text, clip.mimeTypes?.toTypedArray()),
                        ClipData.Item(clip.getContentUri(latinIME))
                    ))
                else if (clip != null)
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription("", arrayOf("text/*")),
                        ClipData.Item(clip.text)
                    ))
            } finally {
                tempPrimaryClip = false
            }
        }
    }

    fun toggleClipPinned(id: Long) {
        clipboardDao?.togglePinned(id)
    }

    fun clearHistory() {
        clipboardDao?.clearNonPinned()
        ClipboardManagerCompat.clearPrimaryClip(clipboardManager)
        removeClipboardSuggestion()
    }

    fun canRemove(index: Int) = clipboardDao?.let { index in 0 until it.count() && !it.isPinned(index) } ?: false

    fun canRemoveById(id: Long): Boolean = clipboardDao?.get(id)?.isPinned == false

    fun removeEntry(index: Int) {
        if (canRemove(index))
            clipboardDao?.deleteClipAt(index)
    }

    fun removeEntryById(id: Long): Boolean = clipboardDao?.deleteClipById(id) == true

    fun sortHistoryEntries() {
        clipboardDao?.sort()
    }

    fun prepareClipboardHistory() {
        clipboardDao?.clearOldClips(true)
        syncFromSystemClipboardOnFocus()
    }

    fun getHistorySize() = clipboardDao?.count() ?: 0

    fun getHistoryEntry(position: Int) = clipboardDao?.getAt(position)

    fun getHistoryEntryContent(id: Long) = clipboardDao?.get(id)

    fun getFilteredEntries(filterMode: Int): List<ClipboardHistoryEntry> {
        val all = clipboardDao?.getAll() ?: emptyList()
        return when (filterMode) {
            FILTER_PINNED -> all.filter { it.isPinned }
            FILTER_IMAGES -> all.filter { it.filename != null }
            FILTER_LINKS_CODES -> all.filter { isLinkOrCodeEntry(it) }
            else -> all.toList()
        }
    }

    fun setHistoryChangeListener(listener: ClipboardDao.Listener?) {
        clipboardDao?.listener = listener
    }

    private fun isClipSensitive(inputType: Int): Boolean {
        runCatching { ClipboardManagerCompat.getClipSensitivity(clipboardManager.primaryClip?.description) }
            .getOrNull()?.let { return it }
        return InputTypeUtils.isAnyPasswordInputType(inputType)
    }

    internal fun hasActiveEphemeralSensitiveClip(): Boolean {
        val now = clockMillis()
        if (ephemeralSensitiveText != null && now >= ephemeralSensitiveExpiresAt) {
            ephemeralSensitiveText = null
        }
        return ephemeralSensitiveText != null && now < ephemeralSensitiveExpiresAt
    }

    /**
     * Builds an inline `/`-snippet expansion pill bar when the user types `/` or `/prefix`
     * at the start of a field or after whitespace and has matching pinned clipboard snippets.
     */
    fun getSlashSnippetSuggestionView(textBeforeCursor: CharSequence?, parent: ViewGroup?): View? {
        if (parent == null || !this::clipboardManager.isInitialized) return null
        val query = ClipboardSlashSnippets.extractActiveSlashQuery(textBeforeCursor)
        if (query == null) {
            dismissedSlashToken = null
            return null
        }
        val tokenKey = "/$query"
        if (dismissedSlashToken == tokenKey) return null

        val allEntries = clipboardDao?.getAll().orEmpty()
        val matches = ClipboardSlashSnippets.findMatchingSnippets(latinIME, allEntries, query)
        if (matches.isEmpty()) return null

        val curSettings = latinIME.mSettings.current ?: return null
        val colors = curSettings.mColors
        val stripBg = colors.get(ColorType.STRIP_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val textCol = colors.get(ColorType.KEY_TEXT)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val dark = isDarkColor(stripBg)
        val density = latinIME.resources.displayMetrics.density

        val scroll = HorizontalScrollView(latinIME).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val row = LinearLayout(latinIME).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            val padH = 6.dpToPx(latinIME.resources)
            setPadding(padH, 0, padH, 0)
        }

        for (match in matches) {
            val pill = TextView(latinIME).apply {
                text = match.chipPreview
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                gravity = android.view.Gravity.CENTER
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12.5f)
                KeyboardTypeface.applyToTextView(this)
                setTextColor(textCol)
                val ph = 11.dpToPx(latinIME.resources)
                setPadding(ph, 0, ph, 0)
                val isz = 13.dpToPx(latinIME.resources)
                val vec = TypeFlowVectorIconDrawable(TypeFlowVectorIconDrawable.Kind.SLASH_TAG, accent, isz).apply {
                    setBounds(0, 0, isz, isz)
                }
                compoundDrawablePadding = 5.dpToPx(latinIME.resources)
                setCompoundDrawablesRelative(vec, null, null, null)
                background = buildOneUi9FrostedGlassDrawable(
                    baseColor = keyBg,
                    accentColor = accent,
                    dark = dark,
                    cornerRadiusPx = 16f * density,
                    density = density,
                    subtleBorder = true
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    30.dpToPx(latinIME.resources)
                ).apply {
                    marginEnd = 6.dpToPx(latinIME.resources)
                }
                setOnClickListener {
                    dismissedSlashToken = null
                    AudioAndHapticFeedbackManager.getInstance()
                        .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
                    latinIME.mInputLogic.commitSlashSnippet(query, match.entry.text.orEmpty())
                    latinIME.setNeutralSuggestionStrip()
                }
            }
            row.addView(pill)
        }

        val closeBtn = ImageView(latinIME).apply {
            setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
            colors.setColor(this, ColorType.REMOVE_SUGGESTION_ICON)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            scaleX = 0.76f
            scaleY = 0.76f
            layoutParams = LinearLayout.LayoutParams(26.dpToPx(latinIME.resources), 26.dpToPx(latinIME.resources))
            setOnClickListener {
                dismissedSlashToken = tokenKey
                scroll.isGone = true
                latinIME.setNeutralSuggestionStrip()
                latinIME.mHandler.postResumeSuggestions(false)
            }
        }
        row.addView(closeBtn)
        scroll.addView(row)
        return scroll
    }

    fun getClipboardSuggestionView(editorInfo: EditorInfo?, parent: ViewGroup?): View? {
        clipboardSuggestionView = null

        val curSettings = latinIME.mSettings.current ?: return null
        if (!this::clipboardManager.isInitialized || !curSettings.mSuggestClipboardContent) return null
        if (dontShowCurrentSuggestion || parent == null) return null

        val now = clockMillis()
        val inputType = editorInfo?.inputType ?: InputType.TYPE_NULL

        // Check primaryClip first; also check latest recent image in ClipboardDao (e.g. fresh Samsung screenshot!)
        val clipData = try { clipboardManager.primaryClip } catch (_: Throwable) { null }
        val clipItem = if (clipData != null && clipData.itemCount > 0) clipData.getItemAt(0) else null
        val clipDesc = clipData?.description
        val rawClipTs = if (clipData != null) ClipboardManagerCompat.getRawClipTimestamp(clipData) else 0L
        val clipTs = if (rawClipTs > 0L) rawClipTs else now

        val primaryImgUri = if (clipItem != null) extractImageUri(clipItem, clipDesc) else null
        var recentImageEntry: ClipboardHistoryEntry? = null
        if (primaryImgUri != null && now - clipTs <= RECENT_TIME_MILLIS) {
            recentImageEntry = clipboardDao?.getAll()?.maxByOrNull { it.timeStamp }?.takeIf {
                it.isImage && now - it.timeStamp <= RECENT_TIME_MILLIS
            } ?: if (maySaveFromUri(primaryImgUri, latinIME)) {
                clipboardDao?.addClipUri(
                    clipTs,
                    false,
                    primaryImgUri,
                    clipDesc ?: ClipDescription("Image", arrayOf("image/*")),
                    latinIME
                )
            } else null
        } else {
            val allDao = clipboardDao?.getAll().orEmpty()
            val explicitFresh = if (lastFreshScreenshotId >= 0L) {
                allDao.firstOrNull { it.id == lastFreshScreenshotId && it.isImage && now - it.timeStamp <= RECENT_TIME_MILLIS }
            } else null
            val latestDaoImage = explicitFresh ?: allDao.filter { it.isImage }.maxByOrNull { it.timeStamp }
            val latestDaoAny = allDao.maxByOrNull { it.timeStamp }
            if (latestDaoImage != null &&
                (explicitFresh != null || latestDaoImage.id == latestDaoAny?.id) &&
                now - latestDaoImage.timeStamp <= RECENT_TIME_MILLIS
            ) {
                recentImageEntry = latestDaoImage
            }
        }

        val hasImage = recentImageEntry != null || (primaryImgUri != null && now - clipTs <= RECENT_TIME_MILLIS)
        val activeEphemeralSecret = ephemeralSensitiveText?.takeIf { now < ephemeralSensitiveExpiresAt }
        if (ephemeralSensitiveText != null && now >= ephemeralSensitiveExpiresAt) {
            ephemeralSensitiveText = null
        }
        val pureText = if (!hasImage) {
            activeEphemeralSecret ?: if (clipItem != null && now - clipTs <= RECENT_TIME_MILLIS) {
                extractPureText(clipItem, clipDesc)
            } else null
        } else null
        val isEphemeralSecret = !hasImage && activeEphemeralSecret != null && pureText == activeEphemeralSecret
        val hasText = !pureText.isNullOrBlank()
        if (!hasText && !hasImage) return null

        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(latinIME), parent, false)
        val textView = binding.clipboardSuggestionText
        val density = latinIME.resources.displayMetrics.density
        var textToCommit = pureText.orEmpty()

        if (hasImage) {
            if (InputTypeUtils.isNumberInputType(inputType) || InputTypeUtils.isPasswordInputType(inputType)) return null
            val imageView = binding.clipboardSuggestionImage
            val bmp = recentImageEntry?.loadThumbnailBitmap(160)
            if (bmp != null) {
                imageView.setImageBitmap(bmp)
            } else if (primaryImgUri != null) {
                try {
                    imageView.setImageURI(primaryImgUri)
                } catch (e: Exception) {
                    Log.w(TAG, "error setting clipboard image uri", e)
                    return null
                }
            } else {
                return null
            }
            val thumbPx = 24.dpToPx(latinIME.resources)
            imageView.layoutParams = imageView.layoutParams.apply {
                width = thumbPx
                height = thumbPx
            }
            imageView.setPadding(0, 0, 0, 0)
            imageView.scaleType = ImageView.ScaleType.CENTER_CROP
            val rPx = 6f * density
            imageView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, rPx)
                }
            }
            imageView.clipToOutline = true
            imageView.isVisible = true

            textView.setCompoundDrawablesRelative(null, null, null, null)
            KeyboardTypeface.applyToTextView(textView)
            textView.text = "Вставить"
            binding.root.tag = false
        } else if (hasText) {
            val singleLine = textToCommit.replace(Regex("\\s+"), " ").trim()
            if (singleLine.isEmpty()) return null

            val otpCode = extractOtpCode(singleLine)
            if (InputTypeUtils.isNumberInputType(inputType) && otpCode == null && !textToCommit.isValidNumber()) {
                return null
            }

            val colors = curSettings.mColors
            val iconSize = 16.dpToPx(latinIME.resources)
            val iconColor = colors.get(ColorType.CLIPBOARD_SUGGESTION_ICON)

            val smartDisplay: String
            val leadingDrawable: android.graphics.drawable.Drawable?
            if (isEphemeralSecret) {
                smartDisplay = "••••••••"
                leadingDrawable = TypeFlowVectorIconDrawable(
                    TypeFlowVectorIconDrawable.Kind.KEY_CODE,
                    colors.get(ColorType.CLIPBOARD_PIN),
                    iconSize
                )
            } else if (otpCode != null) {
                textToCommit = otpCode
                smartDisplay = if (isClipSensitive(inputType)) "Код " + "•".repeat(otpCode.length) else "Код $otpCode"
                leadingDrawable = TypeFlowVectorIconDrawable(
                    TypeFlowVectorIconDrawable.Kind.KEY_CODE,
                    colors.get(ColorType.CLIPBOARD_PIN),
                    iconSize
                )
            } else if (singleLine.matches(URL_CLIP_REGEX)) {
                val cleanedUrl = cleanTrackingUrl(singleLine)
                textToCommit = cleanedUrl
                smartDisplay = formatCompactUrlChip(cleanedUrl)
                leadingDrawable = TypeFlowVectorIconDrawable(
                    TypeFlowVectorIconDrawable.Kind.LINK_CHAIN,
                    iconColor,
                    iconSize
                )
            } else if (singleLine.matches(PHONE_CLIP_REGEX)) {
                smartDisplay = singleLine.take(24)
                leadingDrawable = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())?.mutate()?.also {
                    colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON)
                }
            } else if (singleLine.matches(EMAIL_CLIP_REGEX)) {
                smartDisplay = singleLine.take(32)
                leadingDrawable = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())?.mutate()?.also {
                    colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON)
                }
            } else {
                val shortened = singleLine.take(48)
                smartDisplay = if (isClipSensitive(inputType)) "•".repeat(minOf(10, shortened.length)) else shortened
                leadingDrawable = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())?.mutate()?.also {
                    colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON)
                }
            }

            if (leadingDrawable != null) {
                leadingDrawable.setBounds(0, 0, iconSize, iconSize)
                textView.setCompoundDrawablesRelative(leadingDrawable, null, null, null)
            } else {
                textView.setCompoundDrawablesRelative(null, null, null, null)
            }
            KeyboardTypeface.applyToTextView(textView)
            textView.text = smartDisplay
            binding.root.tag = false
        }

        val capturedImgEntry = recentImageEntry
        val usedOtpRawText = if (!hasImage && !isEphemeralSecret && extractOtpCode(textToCommit) != null) pureText else null
        val onClickListener = View.OnClickListener {
            dontShowCurrentSuggestion = true
            if (hasImage) {
                if (capturedImgEntry != null && capturedImgEntry.filename != null) {
                    latinIME.mKeyboardActionListener.onContent(capturedImgEntry.getContentInfo(latinIME))
                } else {
                    latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
                        Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
                }
            } else {
                if (isEphemeralSecret) {
                    ephemeralSensitiveText = null
                    ephemeralSensitiveExpiresAt = 0L
                }
                latinIME.onTextInput(textToCommit)
                // Auto-purge unpinned one-time SMS/OTP clip shortly after single-use paste
                if (usedOtpRawText != null) {
                    mainHandler.postDelayed({
                        clipboardDao?.purgeMatchingUnpinnedOtp(usedOtpRawText)
                    }, 30_000L)
                }
            }
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            binding.root.isGone = true
        }
        textView.setOnClickListener(onClickListener)
        binding.clipboardSuggestionImage.setOnClickListener(onClickListener)
        binding.root.setOnClickListener(onClickListener)

        val closeButton = binding.clipboardSuggestionClose
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        closeButton.scaleX = 0.78f
        closeButton.scaleY = 0.78f
        closeButton.setOnClickListener { removeClipboardSuggestion() }

        val colors = curSettings.mColors
        val dark = isDarkColor(colors.get(ColorType.STRIP_BACKGROUND))
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        colors.setColor(closeButton, ColorType.REMOVE_SUGGESTION_ICON)
        binding.root.background = buildOneUi9FrostedGlassDrawable(
            baseColor = colors.get(ColorType.KEY_BACKGROUND),
            accentColor = colors.get(ColorType.CLIPBOARD_PIN),
            dark = dark,
            cornerRadiusPx = 17f * density,
            density = density,
            subtleBorder = true
        )

        clipboardSuggestionView = binding.root
        return clipboardSuggestionView
    }

    private fun removeClipboardSuggestion() {
        dontShowCurrentSuggestion = true
        val csv = clipboardSuggestionView ?: return
        if (csv.parent != null && !csv.isGone) {
            latinIME.setNeutralSuggestionStrip()
            latinIME.mHandler.postResumeSuggestions(false)
        }
        csv.isGone = true
    }

    companion object {
        private const val TAG = "ClipboardHistoryManager"

        const val FILTER_ALL = 0
        const val FILTER_PINNED = 1
        const val FILTER_IMAGES = 2
        const val FILTER_LINKS_CODES = 3

        private var dontShowCurrentSuggestion: Boolean = false

        @JvmStatic
        internal var clockMillis: () -> Long = { System.currentTimeMillis() }

        const val RECENT_TIME_MILLIS = 3 * 60 * 1000L // 3 minutes (for inline clipboard chip)
        const val SENSITIVE_TTL_MILLIS = 60 * 1000L   // 60 seconds RAM-only TTL for password manager clips

        private val SCREENSHOT_OR_SMART_SELECT_TOKENS = listOf(
            "screenshot",
            "скриншот",
            "screen_shot",
            "screencapture",
            "screen_capture",
            "smartselect",
            "smart_select",
            "aiselect",
            "ai_select",
            "снимок"
        )

        @JvmStatic
        fun isScreenshotOrSmartSelectMedia(
            displayName: String?,
            relativePath: String?,
            isPartialUserSelected: Boolean = false
        ): Boolean {
            if (isPartialUserSelected) return true
            val name = displayName.orEmpty()
            val path = relativePath.orEmpty()
            if (SCREENSHOT_OR_SMART_SELECT_TOKENS.any { token ->
                    name.contains(token, ignoreCase = true) || path.contains(token, ignoreCase = true)
                }
            ) {
                return true
            }
            return path.contains("captures", ignoreCase = true)
        }

        private val TRACKING_QUERY_PARAMS = setOf(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id", "utm_referrer",
            "yclid", "ymclid", "ysclid", "fbclid", "gclid", "dclid", "msclkid", "twclid", "ttclid",
            "igshid", "igsh", "_openstat", "spm", "scm", "aff_fcid", "aff_fsk", "aff_platform",
            "aff_trace_key", "share_id", "ref_src", "ref_url", "si"
        )

        @JvmStatic
        fun cleanTrackingUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            if (!trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true)) return trimmed
            return runCatching {
                val u = Uri.parse(trimmed)
                if (u.isOpaque || u.encodedQuery.isNullOrEmpty()) return@runCatching trimmed
                val pairs = u.encodedQuery!!.split('&')
                val kept = pairs.filter { kv ->
                    val key = Uri.decode(kv.substringBefore('=')).lowercase()
                    key.isNotEmpty() && !key.startsWith("utm_") && key !in TRACKING_QUERY_PARAMS
                }
                if (kept.size == pairs.size) return@runCatching trimmed
                u.buildUpon().encodedQuery(if (kept.isEmpty()) null else kept.joinToString("&")).build().toString()
            }.getOrDefault(trimmed)
        }

        private val PURE_DIGITS_OTP_REGEX = Regex("^\\d{4,8}$")
        private val OTP_KEYWORD_REGEX = Regex(
            "(?:код|парол|подтвержд|вход|провер|авториз|однораз|code|otp|pin|passcode|verif|auth|login|2fa|sms|смс)",
            RegexOption.IGNORE_CASE
        )
        private val OTP_CANDIDATE_REGEX = Regex("(?<!\\d)(\\d{4,8})(?!\\d)")
        private val URL_CLIP_REGEX = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)
        private val PHONE_CLIP_REGEX = Regex("^\\+?\\d[\\d\\s()\\-]{8,18}\\d$")
        private val EMAIL_CLIP_REGEX = Regex("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,12}$")

        @JvmStatic
        fun isLinkOrCodeEntry(entry: ClipboardHistoryEntry): Boolean {
            if (entry.filename != null) return false
            val s = entry.text?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            if (s.isEmpty()) return false
            return extractOtpCode(s) != null ||
                s.matches(URL_CLIP_REGEX) ||
                s.contains("http://", true) ||
                s.contains("https://", true) ||
                s.matches(PHONE_CLIP_REGEX) ||
                s.matches(EMAIL_CLIP_REGEX)
        }

        @JvmStatic
        fun formatRelativeAge(timeStampMs: Long): String {
            if (timeStampMs <= 0L) return ""
            val diffSec = maxOf(0L, (System.currentTimeMillis() - timeStampMs) / 1000L)
            return when {
                diffSec < 60L -> "сейчас"
                diffSec < 3600L -> "${diffSec / 60L} мин"
                diffSec < 86400L -> "${diffSec / 3600L} ч"
                else -> "${diffSec / 86400L} д"
            }
        }

        @JvmStatic
        fun extractOtpCode(singleLine: String): String? {
            if (singleLine.matches(PURE_DIGITS_OTP_REGEX)) return singleLine
            if (singleLine.length > 260 || singleLine.matches(URL_CLIP_REGEX)) return null
            if (!OTP_KEYWORD_REGEX.containsMatchIn(singleLine)) return null
            val matches = OTP_CANDIDATE_REGEX.findAll(singleLine).map { it.groupValues[1] }.toList()
            if (matches.isEmpty()) return null
            return matches.firstOrNull { cand ->
                val asInt = cand.toIntOrNull()
                cand.length != 4 || asInt == null || asInt !in 1990..2035
            } ?: matches.first()
        }

        @JvmStatic
        fun formatCompactUrlChip(url: String): String {
            return runCatching {
                val u = Uri.parse(url)
                val host = (u.host ?: url).removePrefix("www.")
                val path = u.encodedPath?.takeIf { it.length > 1 } ?: ""
                val compact = if (path.length > 18) "$host${path.take(16)}…" else "$host$path"
                compact.take(44)
            }.getOrDefault(url.removePrefix("https://").removePrefix("http://").take(42))
        }

        private fun maySaveFromUri(uri: Uri?, context: Context): Boolean {
            val maxSizeMb = context.prefs().getInt(Settings.PREF_CLIPBOARD_FILES_SIZE_LIMIT, Defaults.PREF_CLIPBOARD_FILES_SIZE_LIMIT)
            val saveUriData = context.prefs().getBoolean(Settings.PREF_CLIPBOARD_USE_FILES, Defaults.PREF_CLIPBOARD_USE_FILES)
            if (uri == null || !saveUriData) return false
            val maxBytes = maxOf(1, maxSizeMb).toLong() * 1_000_000L
            // 1. Try OpenableColumns.SIZE if provider supports it
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) {
                        val size = c.getLong(0)
                        if (size > 0L) return size <= maxBytes
                    }
                }
            }.onFailure { e ->
                if (e is SecurityException) {
                    Log.w(TAG, "SecurityException checking clip URI size", e)
                    return false
                }
            }
            // 2. Fallback: AssetFileDescriptor length, or allow stream-bounded copy in ClipboardDao.addClipUri!
            return runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    val len = afd.length
                    len <= 0L || len <= maxBytes
                } ?: true
            }.getOrElse { e ->
                if (e is SecurityException) {
                    Log.w(TAG, "SecurityException opening clip AssetFileDescriptor", e)
                    false
                } else {
                    true
                }
            }
        }
    }
}
