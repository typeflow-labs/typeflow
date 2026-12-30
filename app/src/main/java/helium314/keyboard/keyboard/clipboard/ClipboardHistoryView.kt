// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardActionListener
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.keyboard.OneUiCirclePillDrawable
import helium314.keyboard.keyboard.PointerTracker
import helium314.keyboard.keyboard.TypeFlowVectorIconDrawable
import helium314.keyboard.keyboard.buildOneUi9FrostedGlassDrawable
import helium314.keyboard.keyboard.internal.KeyDrawParams
import helium314.keyboard.keyboard.internal.KeyVisualAttributes
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.ClipboardHistoryEntry
import helium314.keyboard.latin.ClipboardHistoryManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.createToolbarKey
import helium314.keyboard.latin.utils.dpToPx
import helium314.keyboard.latin.utils.getEnabledClipboardToolbarKeys
import helium314.keyboard.latin.utils.isDarkColor
import helium314.keyboard.latin.utils.onClickToolbarKey
import helium314.keyboard.latin.utils.onLongClickToolbarKey
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.setToolbarButtonsActivatedStateOnPrefChange

@SuppressLint("CustomViewStyleable")
class ClipboardHistoryView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet?,
    defStyle: Int = R.attr.clipboardHistoryViewStyle
) : LinearLayout(context, attrs, defStyle), View.OnClickListener,
    ClipboardDao.Listener, OnKeyEventListener,
    View.OnLongClickListener, SharedPreferences.OnSharedPreferenceChangeListener {

    private val clipboardLayoutParams = ClipboardLayoutParams(context)
    private val pinIconId: Int
    private val keyBackgroundId: Int

    private lateinit var contentFrame: FrameLayout
    private lateinit var clipboardRecyclerView: ClipboardHistoryRecyclerView
    private lateinit var placeholderView: TextView
    private lateinit var filterBar: LinearLayout
    private lateinit var undoBar: LinearLayout
    private lateinit var undoLabel: TextView
    private lateinit var undoAction: TextView
    private lateinit var stackBar: LinearLayout
    private lateinit var stackLabel: TextView
    private lateinit var stackSpaceBtn: TextView
    private lateinit var stackPasteBtn: TextView
    private lateinit var previewOverlay: LinearLayout
    private lateinit var previewImage: ClipboardAnnotateImageView
    private lateinit var previewRedactHint: TextView
    private lateinit var previewTextScroll: ScrollView
    private lateinit var previewText: TextView
    private lateinit var previewAtomsScroll: HorizontalScrollView
    private lateinit var previewAtomsBar: LinearLayout
    private lateinit var previewActions: LinearLayout

    private val toolbarKeys = mutableListOf<ImageButton>()
    private lateinit var clipboardAdapter: ClipboardAdapter
    private var headerCountView: TextView? = null
    private var headerStackPill: TextView? = null
    private var headerClearPill: TextView? = null
    private var navBottomInsetPx: Int = 0
    private var activePreviewClipId: Long = -1L

    private val commitUndoRunnable = Runnable {
        hideUndoBar(commitDeletion = true)
    }

    lateinit var keyboardActionListener: KeyboardActionListener
    private lateinit var clipboardHistoryManager: ClipboardHistoryManager

    init {
        val clipboardViewAttr = context.obtainStyledAttributes(
            attrs, R.styleable.ClipboardHistoryView, defStyle, R.style.ClipboardHistoryView
        )
        pinIconId = clipboardViewAttr.getResourceId(R.styleable.ClipboardHistoryView_iconPinnedClip, 0)
        clipboardViewAttr.recycle()
        @SuppressLint("UseKtx")
        val keyboardViewAttr = context.obtainStyledAttributes(attrs, R.styleable.KeyboardView, defStyle, R.style.KeyboardView)
        keyBackgroundId = keyboardViewAttr.getResourceId(R.styleable.KeyboardView_keyBackground, 0)
        keyboardViewAttr.recycle()

        // Manage bottom navigation-bar inset explicitly so late ViewStub inflation never leaves 0px bottom padding
        // and child MainKeyboardView never double-applies system insets.
        fitsSystemWindows = false
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val sysBottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            if (sysBottom != navBottomInsetPx) {
                navBottomInsetPx = sysBottom
                requestLayout()
            }
            insets
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ViewCompat.requestApplyInsets(this)
    }

    private fun resolveBottomNavInset(): Int {
        val kbPad = KeyboardSwitcher.getInstance().mainKeyboardView?.paddingBottom ?: 0
        val rootInsets = ViewCompat.getRootWindowInsets(this)
            ?.getInsets(WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
        return maxOf(navBottomInsetPx, kbPad, rootInsets)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val navPad = resolveBottomNavInset()
        if (paddingBottom != navPad) {
            setPadding(paddingLeft, paddingTop, paddingRight, navPad)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val res = context.resources
        val width = ResourceUtils.getKeyboardWidth(context, Settings.getValues()) + paddingLeft + paddingRight
        val height = ResourceUtils.getSecondaryKeyboardHeight(res, Settings.getValues()) + paddingTop + navPad
        setMeasuredDimension(width, height)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && this::clipboardHistoryManager.isInitialized && this::clipboardAdapter.isInitialized) {
            rebuildFilterBar()
            clipboardHistoryManager.syncRecentMediaStoreScreenshotsAsync {
                clipboardAdapter.reloadAndNotify()
                refreshHeaderCount()
            }
        }
    }

    private fun refreshHeaderCount() {
        if (!this::clipboardHistoryManager.isInitialized || !this::clipboardAdapter.isInitialized) return
        val total = clipboardAdapter.visibleTotalCount()
        headerCountView?.text = "$total"
        headerClearPill?.alpha = if (total > 0) 1f else 0.45f
        if (this::placeholderView.isInitialized) {
            val colors = Settings.getValues().mColors
            placeholderView.text = buildEmptyText(
                colors.get(ColorType.KEY_TEXT),
                colors.get(ColorType.KEY_HINT_TEXT),
                clipboardAdapter.filterMode
            )
            clipboardRecyclerView.checkAdapterContentChange()
        }
    }

    private fun showUndoClearBar(clearedCount: Int) {
        if (!this::undoBar.isInitialized || clearedCount <= 0) return
        removeCallbacks(commitUndoRunnable)
        val colors = Settings.getValues().mColors
        val mainBg = colors.get(ColorType.MAIN_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val textCol = colors.get(ColorType.KEY_TEXT)
        val dark = isDarkColor(mainBg)
        val density = resources.displayMetrics.density

        undoBar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * density
            setColor(
                if (dark) Color.argb(248, minOf(255, Color.red(keyBg) + 16), minOf(255, Color.green(keyBg) + 16), minOf(255, Color.blue(keyBg) + 20))
                else Color.argb(252, 28, 30, 38)
            )
            setStroke(maxOf(1, Math.round(0.8f * density)), Color.argb(32, 255, 255, 255))
        }
        undoLabel.text = "Очищено записей: $clearedCount"
        undoLabel.setTextColor(if (dark) textCol else Color.WHITE)
        undoAction.setTextColor(if (dark) accent else Color.parseColor("#7EB0FF"))
        undoBar.visibility = View.VISIBLE
        postDelayed(commitUndoRunnable, 5000L)
    }

    private fun hideUndoBar(commitDeletion: Boolean) {
        removeCallbacks(commitUndoRunnable)
        if (this::undoBar.isInitialized) {
            undoBar.visibility = View.GONE
        }
        if (this::clipboardAdapter.isInitialized) {
            if (commitDeletion) {
                clipboardAdapter.commitSoftClearIfAny()
            } else {
                clipboardAdapter.undoSoftClear()
            }
            refreshHeaderCount()
        }
    }

    fun openPreviewOverlay(entry: ClipboardHistoryEntry) {
        if (!this::previewOverlay.isInitialized) return
        activePreviewClipId = entry.id
        val colors = Settings.getValues().mColors
        val mainBg = colors.get(ColorType.MAIN_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val textCol = colors.get(ColorType.KEY_TEXT)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val dark = isDarkColor(mainBg)
        val density = resources.displayMetrics.density

        previewOverlay.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(mainBg)
        }

        if (entry.filename != null) {
            previewTextScroll.visibility = View.GONE
            previewImage.visibility = View.VISIBLE
            val bmp = entry.loadThumbnailBitmap(1080)
            previewImage.onEditStateChanged = {
                previewRedactHint.visibility = if (previewImage.redactModeEnabled) View.VISIBLE else View.GONE
                val current = clipboardHistoryManager.getHistoryEntryContent(entry.id) ?: entry
                rebuildPreviewSecondaryStrip(current)
                rebuildPreviewActions(current)
            }
            previewImage.bindBitmap(bmp)
            val rPx = 12f * density
            previewImage.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, rPx)
                }
            }
            previewImage.clipToOutline = true
        } else {
            previewImage.visibility = View.GONE
            previewRedactHint.visibility = View.GONE
            previewImage.bindBitmap(null)
            previewTextScroll.visibility = View.VISIBLE
            previewTextScroll.background = buildOneUi9FrostedGlassDrawable(
                baseColor = keyBg,
                accentColor = accent,
                dark = dark,
                cornerRadiusPx = 12f * density,
                density = density,
                subtleBorder = true
            )
            previewText.text = entry.text.orEmpty().trim()
            previewText.setTextColor(textCol)
        }

        rebuildPreviewSecondaryStrip(entry)
        rebuildPreviewActions(entry)
        previewOverlay.visibility = View.VISIBLE
    }

    private fun rebuildPreviewSecondaryStrip(entry: ClipboardHistoryEntry) {
        if (!this::previewAtomsBar.isInitialized || !this::previewAtomsScroll.isInitialized) return
        previewAtomsBar.removeAllViews()
        val colors = Settings.getValues().mColors
        val mainBg = colors.get(ColorType.MAIN_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val textCol = colors.get(ColorType.KEY_TEXT)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val dark = isDarkColor(mainBg)
        val density = resources.displayMetrics.density

        fun makeToolChip(
            label: String,
            active: Boolean = false,
            iconKind: TypeFlowVectorIconDrawable.Kind? = null,
            onTap: () -> Unit
        ): TextView {
            return TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                isSingleLine = true
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
                setTypeface(if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
                val fg = if (active) Color.WHITE else textCol
                setTextColor(fg)
                val ph = 10.dpToPx(resources)
                setPadding(ph, 0, ph, 0)
                if (iconKind != null) {
                    val isz = 13.dpToPx(resources)
                    val vec = TypeFlowVectorIconDrawable(iconKind, fg, isz).apply { setBounds(0, 0, isz, isz) }
                    compoundDrawablePadding = 5.dpToPx(resources)
                    setCompoundDrawablesRelative(vec, null, null, null)
                }
                background = if (active) {
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 13f * density
                        setColor(accent)
                    }
                } else {
                    buildOneUi9FrostedGlassDrawable(
                        baseColor = keyBg,
                        accentColor = accent,
                        dark = dark,
                        cornerRadiusPx = 13f * density,
                        density = density,
                        subtleBorder = true
                    )
                }
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
                    marginEnd = 6.dpToPx(resources)
                }
                setOnClickListener {
                    AudioAndHapticFeedbackManager.getInstance()
                        .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
                    onTap()
                }
            }
        }

        if (entry.filename != null) {
            if (previewImage.canSmartTrim()) {
                val trimLabel = if (previewImage.isSmartTrimmed) "Оригинал" else "Без полос"
                previewAtomsBar.addView(
                    makeToolChip(trimLabel, active = previewImage.isSmartTrimmed, iconKind = TypeFlowVectorIconDrawable.Kind.CROP_TRIM) {
                        previewImage.toggleSmartTrim()
                    }
                )
            }
            val redactActive = previewImage.redactModeEnabled
            previewAtomsBar.addView(
                makeToolChip(if (redactActive) "Скрытие: вкл" else "Скрыть данные", active = redactActive, iconKind = TypeFlowVectorIconDrawable.Kind.MOSAIC_REDACT) {
                    previewImage.redactModeEnabled = !previewImage.redactModeEnabled
                    previewRedactHint.visibility = if (previewImage.redactModeEnabled) View.VISIBLE else View.GONE
                    rebuildPreviewSecondaryStrip(entry)
                }
            )
            if (previewImage.canUndoRedact()) {
                previewAtomsBar.addView(makeToolChip("↶ Шаг") {
                    previewImage.undoLastEdit()
                })
            }
            if (previewImage.hasAnyEdits()) {
                previewAtomsBar.addView(makeToolChip("Сохранить в буфер") {
                    val edited = previewImage.getEditedBitmapOrNull() ?: return@makeToolChip
                    if (ClipboardDao.getInstance(context)?.replaceImageBitmapById(entry.id, edited) == true) {
                        clipboardAdapter.reloadAndNotify()
                        val refreshed = clipboardHistoryManager.getHistoryEntryContent(entry.id)
                        if (refreshed != null) {
                            previewImage.bindBitmap(edited)
                            rebuildPreviewSecondaryStrip(refreshed)
                            rebuildPreviewActions(refreshed)
                        }
                    }
                })
            }
            previewAtomsScroll.visibility = if (previewAtomsBar.childCount > 0) View.VISIBLE else View.GONE
            return
        }

        // Text / Link / Requisites tools & extracted atoms
        val rawText = entry.text.orEmpty()
        val rawTrimmed = rawText.trim()

        if (entry.isPinned && rawTrimmed.isNotEmpty()) {
            val curTrig = ClipboardSlashSnippets.getTriggerForPinnedEntry(context, entry)
            val trigLabel = if (curTrig != null) "/$curTrig" else "Ярлык: выкл"
            previewAtomsBar.addView(
                makeToolChip(trigLabel, active = curTrig != null, iconKind = TypeFlowVectorIconDrawable.Kind.SLASH_TAG) {
                    ClipboardSlashSnippets.cycleTriggerForPinnedEntry(context, entry)
                    clipboardAdapter.reloadAndNotify()
                    val refreshed = clipboardHistoryManager.getHistoryEntryContent(entry.id) ?: entry
                    rebuildPreviewSecondaryStrip(refreshed)
                }
            )
        }

        if (ClipboardTextAtomizer.hasBrokenPdfLineBreaks(rawText)) {
            previewAtomsBar.addView(makeToolChip("Склеить строки") {
                val reflowed = ClipboardTextAtomizer.reflowBrokenPdfLines(rawText)
                if (reflowed.isNotBlank() && reflowed != rawTrimmed) {
                    if (ClipboardDao.getInstance(context)?.replaceTextById(entry.id, reflowed) == true) {
                        previewText.text = reflowed
                        clipboardAdapter.reloadAndNotify()
                        val refreshed = clipboardHistoryManager.getHistoryEntryContent(entry.id)
                        if (refreshed != null) {
                            rebuildPreviewSecondaryStrip(refreshed)
                            rebuildPreviewActions(refreshed)
                        }
                    }
                }
            })
        }

        val cleanedLink = if (rawTrimmed.startsWith("http://", true) || rawTrimmed.startsWith("https://", true)) {
            ClipboardHistoryManager.cleanTrackingUrl(rawTrimmed)
        } else rawTrimmed
        if (cleanedLink.isNotEmpty() && cleanedLink != rawTrimmed) {
            previewAtomsBar.addView(makeToolChip("Очистить ссылку", iconKind = TypeFlowVectorIconDrawable.Kind.LINK_CHAIN) {
                if (ClipboardDao.getInstance(context)?.replaceTextById(entry.id, cleanedLink) == true) {
                    previewText.text = cleanedLink
                    clipboardAdapter.reloadAndNotify()
                    val refreshed = clipboardHistoryManager.getHistoryEntryContent(entry.id)
                    if (refreshed != null) {
                        rebuildPreviewSecondaryStrip(refreshed)
                        rebuildPreviewActions(refreshed)
                    }
                }
            })
        }

        val atoms = ClipboardTextAtomizer.extractAtoms(rawText)
        for (atom in atoms) {
            val iconKind = when (atom.kind) {
                ClipboardTextAtomizer.AtomKind.BANK_CARD -> TypeFlowVectorIconDrawable.Kind.BANK_CARD
                ClipboardTextAtomizer.AtomKind.CLEAN_URL -> TypeFlowVectorIconDrawable.Kind.LINK_CHAIN
                ClipboardTextAtomizer.AtomKind.OTP_CODE -> TypeFlowVectorIconDrawable.Kind.KEY_CODE
                else -> null
            }
            previewAtomsBar.addView(makeToolChip(atom.chipLabel, iconKind = iconKind) {
                closePreviewOverlay()
                commitPlainTextAndOptionallyReturn(atom.textToCommit)
            })
        }

        previewAtomsScroll.visibility = if (previewAtomsBar.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun rebuildPreviewActions(entry: ClipboardHistoryEntry) {
        previewActions.removeAllViews()
        val colors = Settings.getValues().mColors
        val mainBg = colors.get(ColorType.MAIN_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val textCol = colors.get(ColorType.KEY_TEXT)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val dark = isDarkColor(mainBg)
        val density = resources.displayMetrics.density

        fun makeActionPill(label: String, primary: Boolean, weight: Float = 1f, onTap: () -> Unit): TextView {
            return TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                isSingleLine = true
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
                setTypeface(if (primary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
                setTextColor(if (primary) Color.WHITE else textCol)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * density
                    if (primary) {
                        setColor(accent)
                    } else {
                        setColor(if (dark) Color.argb(230, Color.red(keyBg), Color.green(keyBg), Color.blue(keyBg)) else Color.argb(22, 0, 0, 0))
                    }
                }
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                    marginEnd = 6.dpToPx(resources)
                }
                setOnClickListener {
                    AudioAndHapticFeedbackManager.getInstance()
                        .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
                    onTap()
                }
            }
        }

        previewActions.addView(makeActionPill("← Назад", primary = false, weight = 0.85f) {
            closePreviewOverlay()
        })
        previewActions.addView(makeActionPill(if (entry.isPinned) "Открепить" else "Закрепить", primary = false, weight = 1.0f) {
            clipboardHistoryManager.toggleClipPinned(entry.id)
            clipboardAdapter.reloadAndNotify()
            val refreshed = clipboardHistoryManager.getHistoryEntryContent(entry.id)
            if (refreshed != null) {
                rebuildPreviewSecondaryStrip(refreshed)
                rebuildPreviewActions(refreshed)
            } else {
                closePreviewOverlay()
            }
        })
        if (!entry.isPinned) {
            previewActions.addView(makeActionPill("Удалить", primary = false, weight = 0.9f) {
                clipboardAdapter.removeById(entry.id)
                closePreviewOverlay()
            })
        }
        val pasteBtn = makeActionPill("Вставить", primary = true, weight = 1.1f) {
            val editedBmp = if (entry.filename != null) previewImage.getEditedBitmapOrNull() else null
            val id = entry.id
            closePreviewOverlay()
            if (editedBmp != null) {
                val editedInfo = ClipboardHistoryEntry.buildEditedBitmapContentInfo(context, editedBmp)
                if (editedInfo != null) {
                    keyboardActionListener.onContent(editedInfo)
                    keyboardActionListener.onReleaseKey(KeyCode.NOT_SPECIFIED, false)
                    if (Settings.getValues().mAlphaAfterClipHistoryEntry) {
                        keyboardActionListener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                    }
                    return@makeActionPill
                }
            }
            onKeyUp(id)
        }
        (pasteBtn.layoutParams as LayoutParams).marginEnd = 0
        previewActions.addView(pasteBtn)
    }

    fun closePreviewOverlay() {
        activePreviewClipId = -1L
        if (this::previewOverlay.isInitialized) {
            previewOverlay.visibility = View.GONE
            previewRedactHint.visibility = View.GONE
            previewAtomsScroll.visibility = View.GONE
            previewImage.bindBitmap(null)
        }
    }

    private fun commitPlainTextAndOptionallyReturn(text: String) {
        if (text.isEmpty()) return
        keyboardActionListener.onTextInput(text)
        keyboardActionListener.onReleaseKey(KeyCode.NOT_SPECIFIED, false)
        if (Settings.getValues().mAlphaAfterClipHistoryEntry) {
            keyboardActionListener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
        }
    }

    private fun refreshStackBarUi() {
        if (!this::stackBar.isInitialized || !this::clipboardAdapter.isInitialized) return
        val colors = Settings.getValues().mColors
        val mainBg = colors.get(ColorType.MAIN_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val textCol = colors.get(ColorType.KEY_TEXT)
        val hintCol = colors.get(ColorType.KEY_HINT_TEXT)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val dark = isDarkColor(mainBg)
        val density = resources.displayMetrics.density

        val active = clipboardAdapter.stackSelectMode
        headerStackPill?.let { pill ->
            pill.text = if (active) "Готово" else "Выбрать"
            pill.setTextColor(if (active) Color.WHITE else if (dark) textCol else hintCol)
            pill.background = if (active) {
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * density
                    setColor(accent)
                }
            } else {
                buildOneUi9FrostedGlassDrawable(
                    baseColor = keyBg,
                    accentColor = accent,
                    dark = dark,
                    cornerRadiusPx = 14f * density,
                    density = density,
                    subtleBorder = true
                )
            }
        }

        val cnt = clipboardAdapter.selectedStackCount()
        if (!active) {
            stackBar.visibility = View.GONE
            return
        }
        stackBar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * density
            setColor(
                if (dark) Color.argb(248, minOf(255, Color.red(keyBg) + 16), minOf(255, Color.green(keyBg) + 16), minOf(255, Color.blue(keyBg) + 20))
                else Color.argb(252, 28, 30, 38)
            )
            setStroke(maxOf(1, Math.round(0.8f * density)), Color.argb(34, 255, 255, 255))
        }
        stackLabel.setTextColor(if (dark) textCol else Color.WHITE)
        if (cnt == 0) {
            stackLabel.text = "Отметьте карточки 1 → 2 → 3"
            stackSpaceBtn.visibility = View.GONE
            stackPasteBtn.visibility = View.GONE
        } else {
            stackLabel.text = "Выбрано: $cnt"
            stackSpaceBtn.visibility = View.VISIBLE
            stackSpaceBtn.setTextColor(if (dark) textCol else Color.WHITE)
            stackSpaceBtn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 11f * density
                setColor(Color.argb(36, 255, 255, 255))
            }
            stackPasteBtn.visibility = View.VISIBLE
            stackPasteBtn.text = "Вставить ($cnt)"
            stackPasteBtn.setTextColor(Color.WHITE)
            stackPasteBtn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 11f * density
                setColor(accent)
            }
        }
        stackBar.visibility = View.VISIBLE
    }

    private fun rebuildFilterBar() {
        if (!this::filterBar.isInitialized || !this::clipboardAdapter.isInitialized) return
        filterBar.removeAllViews()
        val colors = Settings.getValues().mColors
        val mainBg = colors.get(ColorType.MAIN_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val textCol = colors.get(ColorType.KEY_TEXT)
        val hintCol = colors.get(ColorType.KEY_HINT_TEXT)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val dark = isDarkColor(mainBg)
        val density = resources.displayMetrics.density

        val specs = listOf(
            ClipboardHistoryManager.FILTER_ALL to "Все",
            ClipboardHistoryManager.FILTER_PINNED to "Закреп.",
            ClipboardHistoryManager.FILTER_IMAGES to "Фото",
            ClipboardHistoryManager.FILTER_LINKS_CODES to "Ссылки и коды"
        )
        specs.forEach { (mode, label) ->
            val selected = clipboardAdapter.filterMode == mode
            val chip = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                isSingleLine = true
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
                setTypeface(if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
                setTextColor(if (selected) Color.WHITE else if (dark) textCol else hintCol)
                val ph = 12.dpToPx(resources)
                setPadding(ph, 0, ph, 0)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 13f * density
                    if (selected) {
                        setColor(accent)
                    } else {
                        setColor(if (dark) Color.argb(195, Color.red(keyBg), Color.green(keyBg), Color.blue(keyBg)) else Color.argb(20, 0, 0, 0))
                    }
                }
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, 26.dpToPx(resources)).apply {
                    marginEnd = 6.dpToPx(resources)
                }
                setOnClickListener {
                    AudioAndHapticFeedbackManager.getInstance()
                        .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
                    closePreviewOverlay()
                    clipboardAdapter.setFilter(mode)
                    rebuildFilterBar()
                    refreshHeaderCount()
                }
            }
            filterBar.addView(chip)
        }

        if (!ClipboardPermissionActivity.hasFullMediaImagesPermission(context)) {
            val isPartial = ClipboardPermissionActivity.hasPartialOnlyMediaPermission(context)
            val iconSize = 13.dpToPx(resources)
            val camVec = TypeFlowVectorIconDrawable(TypeFlowVectorIconDrawable.Kind.PHOTO_FRAME, accent, iconSize).apply {
                setBounds(0, 0, iconSize, iconSize)
            }
            val screenshotPermChip = TextView(context).apply {
                text = if (isPartial) "Авто-скриншоты" else "Скриншоты"
                compoundDrawablePadding = 5.dpToPx(resources)
                setCompoundDrawablesRelative(camVec, null, null, null)
                gravity = Gravity.CENTER
                isSingleLine = true
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(accent)
                val ph = 10.dpToPx(resources)
                setPadding(ph, 0, ph, 0)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 13f * density
                    setColor(Color.argb(if (dark) 38 else 22, Color.red(accent), Color.green(accent), Color.blue(accent)))
                    setStroke(maxOf(1, Math.round(0.8f * density)), Color.argb(110, Color.red(accent), Color.green(accent), Color.blue(accent)))
                }
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, 26.dpToPx(resources)).apply {
                    marginEnd = 6.dpToPx(resources)
                }
                setOnClickListener {
                    AudioAndHapticFeedbackManager.getInstance()
                        .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
                    ClipboardPermissionActivity.launch(context)
                }
            }
            filterBar.addView(screenshotPermChip)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initialize() {
        if (this::clipboardAdapter.isInitialized) return
        val colors = Settings.getValues().mColors
        val stripBg = colors.get(ColorType.STRIP_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val textCol = colors.get(ColorType.KEY_TEXT)
        val hintCol = colors.get(ColorType.KEY_HINT_TEXT)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val dark = isDarkColor(stripBg)
        val density = resources.displayMetrics.density

        clipboardAdapter = ClipboardAdapter(
            clipboardLayoutParams = clipboardLayoutParams,
            keyEventListener = this,
            onRequestPreview = { entry -> openPreviewOverlay(entry) },
            onCollectionMutated = { refreshHeaderCount() },
            onStackSelectionChanged = { refreshStackBarUi() }
        ).apply {
            itemBackgroundId = keyBackgroundId
            pinnedIconResId = pinIconId
        }
        contentFrame = findViewById(R.id.clipboard_content_frame)
        filterBar = findViewById(R.id.clipboard_filter_bar)
        placeholderView = findViewById(R.id.clipboard_empty_view)
        undoBar = findViewById(R.id.clipboard_undo_bar)
        undoLabel = findViewById(R.id.clipboard_undo_label)
        undoAction = findViewById(R.id.clipboard_undo_action)
        stackBar = findViewById(R.id.clipboard_stack_bar)
        stackLabel = findViewById(R.id.clipboard_stack_label)
        stackSpaceBtn = findViewById(R.id.clipboard_stack_space_btn)
        stackPasteBtn = findViewById(R.id.clipboard_stack_paste_btn)
        previewOverlay = findViewById(R.id.clipboard_preview_overlay)
        previewImage = findViewById(R.id.clipboard_preview_image)
        previewRedactHint = findViewById(R.id.clipboard_preview_redact_hint)
        previewTextScroll = findViewById(R.id.clipboard_preview_text_scroll)
        previewText = findViewById(R.id.clipboard_preview_text)
        previewAtomsScroll = findViewById(R.id.clipboard_preview_atoms_scroll)
        previewAtomsBar = findViewById(R.id.clipboard_preview_atoms_bar)
        previewActions = findViewById(R.id.clipboard_preview_actions)

        fun commitSelectedStack(delimiter: String) {
            val picked = clipboardAdapter.getSelectedStackEntries()
            if (picked.isEmpty()) return
            val joined = picked.joinToString(delimiter) { it.text.orEmpty().trim() }
            clipboardAdapter.setStackSelectionMode(false)
            refreshStackBarUi()
            commitPlainTextAndOptionallyReturn(joined)
        }
        stackSpaceBtn.setOnClickListener {
            AudioAndHapticFeedbackManager.getInstance()
                .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
            commitSelectedStack(" ")
        }
        stackPasteBtn.setOnClickListener {
            AudioAndHapticFeedbackManager.getInstance()
                .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
            commitSelectedStack("\n")
        }

        undoAction.setOnClickListener {
            AudioAndHapticFeedbackManager.getInstance()
                .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
            hideUndoBar(commitDeletion = false)
        }

        // Prevent child MainKeyboardView from applying duplicate system window insets
        findViewById<MainKeyboardView>(R.id.bottom_row_keyboard).fitsSystemWindows = false

        clipboardRecyclerView = findViewById<ClipboardHistoryRecyclerView>(R.id.clipboard_list).apply {
            val colCount = resources.getInteger(R.integer.config_clipboard_keyboard_col_count)
            layoutManager = StaggeredGridLayoutManager(colCount, StaggeredGridLayoutManager.VERTICAL)
            @Suppress("deprecation")
            persistentDrawingCache = PERSISTENT_NO_CACHE
            clipboardLayoutParams.setListProperties(this)
            placeholderView = this@ClipboardHistoryView.placeholderView
        }

        val clipboardStrip = KeyboardSwitcher.getInstance().clipboardStrip!!
        clipboardStrip.removeAllViews()

        // 1. Clean circular Back button `←`
        val backPill = TextView(context).apply {
            text = "←"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(textCol)
            background = OneUiCirclePillDrawable(
                normalFill = if (dark) Color.argb(210, Color.red(keyBg), Color.green(keyBg), Color.blue(keyBg)) else Color.argb(20, 0, 0, 0),
                pressedFill = if (dark) Color.argb(72, 255, 255, 255) else Color.argb(44, 0, 0, 0),
                activeFill = accent,
                diameterPx = 31.dpToPx(resources).toFloat()
            )
            layoutParams = LayoutParams(36.dpToPx(resources), LayoutParams.MATCH_PARENT)
            setOnClickListener {
                AudioAndHapticFeedbackManager.getInstance()
                    .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
                if (previewOverlay.visibility == View.VISIBLE) {
                    closePreviewOverlay()
                } else {
                    keyboardActionListener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                }
            }
        }
        clipboardStrip.addView(backPill)

        // 2. Title "Буфер" + Count badge
        val titleView = TextView(context).apply {
            text = "Буфер"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(textCol)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8.dpToPx(resources), 0, 6.dpToPx(resources), 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
        }
        clipboardStrip.addView(titleView)

        val countBadge = TextView(context).apply {
            text = "0"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(accent)
            gravity = Gravity.CENTER
            val ph = 8.dpToPx(resources)
            val pv = 2.dpToPx(resources)
            setPadding(ph, pv, ph, pv)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 11f * density
                setColor(Color.argb(if (dark) 40 else 22, Color.red(accent), Color.green(accent), Color.blue(accent)))
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        headerCountView = countBadge
        clipboardStrip.addView(countBadge)

        // 3. Expanding middle spacer
        clipboardStrip.addView(View(context).apply {
            layoutParams = LayoutParams(0, 1, 1f)
        })

        // 4. Compact Paste & Undo actions
        toolbarKeys.clear()
        getEnabledClipboardToolbarKeys(context.prefs())
            .filter { it == ToolbarKey.PASTE || it == ToolbarKey.UNDO }
            .forEach { tk ->
                val key = createToolbarKey(context, tk)
                key.scaleType = ImageView.ScaleType.CENTER_INSIDE
                key.background = OneUiCirclePillDrawable(
                    normalFill = if (dark) Color.argb(210, Color.red(keyBg), Color.green(keyBg), Color.blue(keyBg)) else Color.argb(20, 0, 0, 0),
                    pressedFill = if (dark) Color.argb(72, 255, 255, 255) else Color.argb(44, 0, 0, 0),
                    activeFill = accent,
                    diameterPx = 30.dpToPx(resources).toFloat()
                )
                colors.setColor(key, ColorType.KEY_ICON)
                key.setOnClickListener(this@ClipboardHistoryView)
                key.setOnLongClickListener(this@ClipboardHistoryView)
                clipboardStrip.addView(key)
                toolbarKeys.add(key)
            }

        // 5a. "Выбрать" multi-paste stack (`1 -> 2 -> 3`) capsule pill
        val stackPill = TextView(context).apply {
            text = "Выбрать"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (dark) textCol else hintCol)
            val ph = 11.dpToPx(resources)
            setPadding(ph, 0, ph, 0)
            background = buildOneUi9FrostedGlassDrawable(
                baseColor = keyBg,
                accentColor = accent,
                dark = dark,
                cornerRadiusPx = 14f * density,
                density = density,
                subtleBorder = true
            )
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, 28.dpToPx(resources)).apply {
                marginStart = 4.dpToPx(resources)
            }
            setOnClickListener {
                AudioAndHapticFeedbackManager.getInstance()
                    .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
                if (this@ClipboardHistoryView::clipboardAdapter.isInitialized) {
                    closePreviewOverlay()
                    hideUndoBar(commitDeletion = true)
                    clipboardAdapter.setStackSelectionMode(!clipboardAdapter.stackSelectMode)
                    refreshStackBarUi()
                }
            }
        }
        headerStackPill = stackPill
        clipboardStrip.addView(stackPill)

        // 5b. "Очистить" capsule pill with 5-second non-destructive Undo
        val clearPill = TextView(context).apply {
            text = "Очистить"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (dark) textCol else hintCol)
            val ph = 12.dpToPx(resources)
            setPadding(ph, 0, ph, 0)
            background = buildOneUi9FrostedGlassDrawable(
                baseColor = keyBg,
                accentColor = accent,
                dark = dark,
                cornerRadiusPx = 14f * density,
                density = density,
                subtleBorder = true
            )
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, 28.dpToPx(resources)).apply {
                marginStart = 4.dpToPx(resources)
            }
            setOnClickListener {
                AudioAndHapticFeedbackManager.getInstance()
                    .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@ClipboardHistoryView, HapticEvent.KEY_PRESS)
                if (this@ClipboardHistoryView::clipboardAdapter.isInitialized) {
                    closePreviewOverlay()
                    val staged = clipboardAdapter.stageSoftClearNonPinned()
                    if (staged > 0) {
                        showUndoClearBar(staged)
                    }
                    refreshHeaderCount()
                }
            }
        }
        headerClearPill = clearPill
        clipboardStrip.addView(clearPill)
    }

    private fun setupClipKey(params: KeyDrawParams) {
        clipboardAdapter.apply {
            itemBackgroundId = keyBackgroundId
            itemTypeFace = params.mTypeface
            itemTextColor = params.mTextColor
            itemTextSize = params.mLabelSize.toFloat()
        }
    }

    private fun setupToolbarKeys() {
        val w = 34.dpToPx(resources)
        toolbarKeys.forEach { it.layoutParams = LayoutParams(w, LayoutParams.MATCH_PARENT) }
    }

    private fun setupBottomRowKeyboard(editorInfo: EditorInfo, listener: KeyboardActionListener) {
        val keyboardView = findViewById<MainKeyboardView>(R.id.bottom_row_keyboard)
        keyboardView.fitsSystemWindows = false
        keyboardView.setPadding(0, 0, 0, 0)
        keyboardView.setKeyboardActionListener(listener)
        PointerTracker.switchTo(keyboardView)
        val kls = KeyboardLayoutSet.Builder.buildEmojiClipBottomRow(context, editorInfo)
        val keyboard = kls.getKeyboard(KeyboardElement.CLIPBOARD_BOTTOM_ROW)
        keyboardView.setKeyboard(keyboard)
    }

    fun setHardwareAcceleratedDrawingEnabled(enabled: Boolean) {
        if (!enabled) return
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    private fun buildEmptyText(primaryColor: Int, secondaryColor: Int, filterMode: Int): CharSequence {
        val (title, subtitle) = when (filterMode) {
            ClipboardHistoryManager.FILTER_PINNED ->
                "Нет закреплённых записей\n" to "Нажмите на булавку карточки, чтобы сохранить запись насовсем"
            ClipboardHistoryManager.FILTER_IMAGES ->
                "Нет сохранённых фото\n" to if (ClipboardPermissionActivity.hasMediaImagesPermission(context)) {
                    "Скопируйте изображение в любом приложении или сделайте скриншот"
                } else {
                    "Скопируйте картинку или включите доступ «Скриншоты» выше"
                }
            ClipboardHistoryManager.FILTER_LINKS_CODES ->
                "Нет ссылок и кодов\n" to "Скопированные ссылки, телефоны и коды подтверждения появятся здесь"
            else ->
                "Буфер обмена пуст\n" to "Скопированный текст, изображения, ссылки и коды появятся здесь"
        }
        val full = title + subtitle
        return SpannableString(full).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(AbsoluteSizeSpan(14, true), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(primaryColor), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(AbsoluteSizeSpan(12, true), title.length, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(secondaryColor), title.length, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    fun startClipboardHistory(
        historyManager: ClipboardHistoryManager,
        keyVisualAttr: KeyVisualAttributes?,
        editorInfo: EditorInfo,
        keyboardActionListener: KeyboardActionListener
    ) {
        clipboardHistoryManager = historyManager
        initialize()
        closePreviewOverlay()
        ViewCompat.requestApplyInsets(this)
        setupToolbarKeys()
        historyManager.prepareClipboardHistory()
        historyManager.setHistoryChangeListener(this)
        clipboardAdapter.clipboardHistoryManager = historyManager

        val params = KeyDrawParams()
        params.updateParams(clipboardLayoutParams.bottomRowKeyboardHeight, keyVisualAttr)
        val settings = Settings.getInstance()
        val colors = settings.current.mColors
        KeyboardTypeface.customTypeface()?.let { params.mTypeface = it }
        setupClipKey(params)
        setupBottomRowKeyboard(editorInfo, keyboardActionListener)
        setBackgroundColor(colors.get(ColorType.MAIN_BACKGROUND))

        rebuildFilterBar()
        placeholderView.apply {
            KeyboardTypeface.applyToTextView(this)
            text = buildEmptyText(colors.get(ColorType.KEY_TEXT), colors.get(ColorType.KEY_HINT_TEXT), clipboardAdapter.filterMode)
        }
        val freshParams = ClipboardLayoutParams(context)
        contentFrame.layoutParams = contentFrame.layoutParams.apply {
            height = freshParams.contentHeight
        }
        clipboardRecyclerView.apply {
            adapter = clipboardAdapter
            val keyboardWidth = ResourceUtils.getKeyboardWidth(context, settings.current)
            layoutParams.width = keyboardWidth
            freshParams.setListProperties(this)

            val sidePad = 6.dpToPx(resources)
            setPadding(sidePad, 2.dpToPx(resources), sidePad, 6.dpToPx(resources))
        }
        clipboardAdapter.setStackSelectionMode(false)
        refreshStackBarUi()
        clipboardAdapter.reloadAndNotify()
        refreshHeaderCount()
        historyManager.syncRecentMediaStoreScreenshotsAsync {
            clipboardAdapter.reloadAndNotify()
            refreshHeaderCount()
        }
        toolbarKeys.forEach { it.isEnabled = false; it.isEnabled = true }
    }

    fun stopClipboardHistory() {
        if (!this::clipboardAdapter.isInitialized) return
        closePreviewOverlay()
        clipboardAdapter.setStackSelectionMode(false)
        refreshStackBarUi()
        hideUndoBar(commitDeletion = true)
        clipboardRecyclerView.adapter = null
        clipboardHistoryManager.setHistoryChangeListener(null)
        clipboardAdapter.clipboardHistoryManager = null
    }

    override fun onClick(view: View) {
        if (view.tag is ToolbarKey) {
            onClickToolbarKey(view) {
                keyboardActionListener.onCodeInput(it, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
            }
        }
    }

    override fun onLongClick(view: View): Boolean {
        if (view.tag is ToolbarKey) {
            onLongClickToolbarKey(view) { code, isRepeat ->
                keyboardActionListener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, isRepeat)
            }
            return true
        }
        return false
    }

    override fun onKeyDown(clipId: Long) {
        keyboardActionListener.onPressKey(KeyCode.NOT_SPECIFIED, 0, 1, HapticEvent.KEY_PRESS)
    }

    override fun onKeyUp(clipId: Long) {
        val clipContent = clipboardHistoryManager.getHistoryEntryContent(clipId) ?: return
        if (clipContent.filename != null) {
            keyboardActionListener.onContent(clipContent.getContentInfo(context))
        } else {
            val raw = clipContent.text.orEmpty()
            val single = raw.replace(Regex("\\s+"), " ").trim()
            val otp = ClipboardHistoryManager.extractOtpCode(single)
            keyboardActionListener.onTextInput(otp ?: raw)
        }
        keyboardActionListener.onReleaseKey(KeyCode.NOT_SPECIFIED, false)
        if (Settings.getValues().mAlphaAfterClipHistoryEntry)
            keyboardActionListener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
    }

    override fun onClipInserted(position: Int) {
        clipboardAdapter.reloadAndNotify()
        if (clipboardAdapter.itemCount > 0) {
            clipboardRecyclerView.smoothScrollToPosition(0)
        }
        refreshHeaderCount()
    }

    override fun onClipsRemoved(position: Int, count: Int) {
        clipboardAdapter.setStackSelectionMode(false)
        refreshStackBarUi()
        clipboardAdapter.reloadAndNotify()
        refreshHeaderCount()
    }

    override fun onClipMoved(oldPosition: Int, newPosition: Int) {
        clipboardAdapter.setStackSelectionMode(false)
        refreshStackBarUi()
        clipboardAdapter.reloadAndNotify()
        refreshHeaderCount()
    }

    override fun onClipsChanged() {
        clipboardAdapter.setStackSelectionMode(false)
        refreshStackBarUi()
        clipboardAdapter.reloadAndNotify()
        refreshHeaderCount()
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
        setToolbarButtonsActivatedStateOnPrefChange(KeyboardSwitcher.getInstance().clipboardStrip!!, key)
        if (::clipboardHistoryManager.isInitialized && key == Settings.PREF_CLIPBOARD_HISTORY_PINNED_FIRST) {
            Settings.getInstance().onSharedPreferenceChanged(prefs, key)
            clipboardHistoryManager.sortHistoryEntries()
            clipboardAdapter.reloadAndNotify()
        }
    }
}
