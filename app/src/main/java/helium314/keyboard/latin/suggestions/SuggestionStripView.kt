/*
 * Copyright (C) 2011 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */
package helium314.keyboard.latin.suggestions

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.View.OnLongClickListener
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.OneUiCirclePillDrawable
import helium314.keyboard.keyboard.OneUiThreeDotsDrawable
import helium314.keyboard.keyboard.TypeFlowVectorIconDrawable
import helium314.keyboard.keyboard.buildOneUi9FrostedGlassDrawable
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.neural.NeuralImeBridge
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Colors
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.settings.DebugSettings
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.ToolbarMode
import helium314.keyboard.latin.utils.addPinnedKey
import helium314.keyboard.latin.utils.createToolbarKey
import helium314.keyboard.latin.utils.dpToPx
import helium314.keyboard.latin.utils.getEnabledToolbarKeys
import helium314.keyboard.latin.utils.getPinnedToolbarKeys
import helium314.keyboard.latin.utils.isDarkColor
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.removeFirst
import helium314.keyboard.latin.utils.removePinnedKey
import helium314.keyboard.latin.utils.setToolbarButtonsActivatedStateOnPrefChange
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
import androidx.core.view.isGone
import helium314.keyboard.latin.utils.onClickToolbarKey
import helium314.keyboard.latin.utils.onLongClickToolbarKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@SuppressLint("InflateParams")
class SuggestionStripView(context: Context, attrs: AttributeSet?, defStyle: Int) :
    RelativeLayout(context, attrs, defStyle), View.OnClickListener, OnLongClickListener, OnSharedPreferenceChangeListener {

    /** Construct a [SuggestionStripView] for showing suggestions to be picked by the user. */
    constructor(context: Context, attrs: AttributeSet?) : this(context, attrs, R.attr.suggestionStripViewStyle)

    interface Listener {
        fun pickSuggestionManually(word: SuggestedWordInfo?)
        fun onCodeInput(primaryCode: Int, x: Int, y: Int, isKeyRepeat: Boolean)
        fun removeSuggestion(word: String?)
        fun removeExternalSuggestions()
        fun onSwipeDownOnToolbar()
        fun getRevertableAutoCorrectWord(): String? = null
        fun onOneTapRevertAutoCorrection(): Boolean = false
    }

    private val moreSuggestionsContainer: View
    private val wordViews = ArrayList<TextView>()
    private val debugInfoViews = ArrayList<TextView>()
    private val dividerViews = ArrayList<View>()
    private var suggestedWords: SuggestedWords = SuggestedWords.emptyInstance
    private var startIndexOfMoreSuggestions = 0
    private var isExternalSuggestionVisible = false // Required to disable the more suggestions if other suggestions are visible

    init {
        val inflater = LayoutInflater.from(context)
        inflater.inflate(R.layout.suggestions_strip, this)
        moreSuggestionsContainer = inflater.inflate(R.layout.more_suggestions, null)

        val colors = Settings.getValues().mColors
        colors.setBackground(this, ColorType.STRIP_BACKGROUND)
        repeat(SuggestedWords.MAX_SUGGESTIONS) {
            val word = TextView(context, null, R.attr.suggestionWordStyle)
            word.contentDescription = resources.getString(R.string.spoken_empty_suggestion)
            word.setOnClickListener(this)
            word.setOnLongClickListener(this)
            colors.setBackground(word, ColorType.STRIP_BACKGROUND)
            wordViews.add(word)
            val divider = inflater.inflate(R.layout.suggestion_divider, null)
            dividerViews.add(divider)
            val info = TextView(context, null, R.attr.suggestionWordStyle)
            info.setTextColor(colors.get(ColorType.KEY_TEXT))
            info.setTextSize(TypedValue.COMPLEX_UNIT_DIP, DEBUG_INFO_TEXT_SIZE_IN_DIP)
            debugInfoViews.add(info)
        }

        DEBUG_SUGGESTIONS = context.prefs().getBoolean(DebugSettings.PREF_SHOW_SUGGESTION_INFOS, Defaults.PREF_SHOW_SUGGESTION_INFOS)
    }

    // toolbar views, drawables and setup
    private val toolbar: ViewGroup = findViewById(R.id.toolbar)
    private val toolbarContainer: View = findViewById(R.id.toolbar_container)
    private val pinnedKeys: ViewGroup = findViewById(R.id.pinned_keys)
    private val suggestionsStrip: ViewGroup = findViewById(R.id.suggestions_strip)
    private val toolbarExpandKey = findViewById<ImageButton>(R.id.suggestions_strip_toolbar_key)
    private val incognitoIcon = KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.INCOGNITO.name, context)
    private val threeDotsIcon = OneUiThreeDotsDrawable(Settings.getValues().mColors.get(ColorType.TOOL_BAR_KEY), 22.dpToPx(resources))
    private val defaultToolbarBackground: Drawable? = toolbarExpandKey.background
    private val enabledToolKeyBackground = GradientDrawable()
    private var direction = 1 // 1 if LTR, -1 if RTL
    private var isModesPanelOpen = false

    private val toolbarKeyLayoutParams = LinearLayout.LayoutParams(
        resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_edge_key_width),
        LinearLayout.LayoutParams.MATCH_PARENT
    )

    private val learningBadgeView: TextView = TextView(context).apply {
        isClickable = false
        isFocusable = false
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(Color.parseColor("#ECEEF4"))
        val padH = 11.dpToPx(resources)
        val padV = 4.dpToPx(resources)
        setPadding(padH, padV, padH, padV)
        val density = resources.displayMetrics.density
        background = buildOneUi9FrostedGlassDrawable(
            baseColor = Color.parseColor("#2A2C33"),
            accentColor = Color.parseColor("#4A82F0"),
            dark = true,
            cornerRadiusPx = 14f * density,
            density = density,
            subtleBorder = true
        )
        elevation = 4f * density
        visibility = GONE
    }
    private val hideLearningBadgeRunnable = Runnable {
        learningBadgeView.animate().alpha(0f).setDuration(200L).withEndAction {
            learningBadgeView.visibility = GONE
        }.start()
    }

    init {
        val colors = Settings.getValues().mColors

        // Clean circular `•••` expand button on the right (matching 31dp circle on a 6-slot grid)
        val pillDiameter = 31.dpToPx(resources).toFloat()
        toolbarExpandKey.layoutParams.height = LinearLayout.LayoutParams.MATCH_PARENT
        toolbarExpandKey.layoutParams.width = 56.dpToPx(resources)
        toolbarExpandKey.background = buildSamsungCirclePill(colors, pillDiameter, highlightWhenActivated = true)
        threeDotsIcon.setTintColor(colors.get(ColorType.TOOL_BAR_KEY))
        toolbarExpandKey.setImageDrawable(threeDotsIcon)

        // background indicator for pinned keys
        val color = colors.get(ColorType.TOOL_BAR_KEY_ENABLED_BACKGROUND) or -0x1000000
        enabledToolKeyBackground.colors = intArrayOf(color, Color.TRANSPARENT)
        enabledToolKeyBackground.gradientType = GradientDrawable.RADIAL_GRADIENT
        enabledToolKeyBackground.gradientRadius = resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height) / 2.1f

        val mToolbarMode = if (isGone) ToolbarMode.HIDDEN else Settings.getValues().mToolbarMode
        if (mToolbarMode == ToolbarMode.TOOLBAR_KEYS) {
            setToolbarVisibility(true)
        }

        // Clean monochrome tuning-sliders shortcut button at slot 0 of the 6-slot idle toolbar
        val tuningButton = ImageButton(context, null, R.attr.suggestionWordStyle).apply {
            tag = TAG_NEURAL_AI_BUTTON
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Настройки ввода и словарь"
            setImageDrawable(
                TypeFlowVectorIconDrawable(
                    TypeFlowVectorIconDrawable.Kind.TUNING_SLIDERS,
                    colors.get(ColorType.KEY_ICON),
                    19.dpToPx(resources)
                )
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            background = buildSamsungCirclePill(colors, pillDiameter, highlightWhenActivated = false)
            setOnClickListener {
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@SuggestionStripView, HapticEvent.KEY_PRESS)
                KeyboardSwitcher.getInstance().launchNeuralImeSettings()
            }
        }
        pinnedKeys.addView(tuningButton)

        // toolbar keys setup
        for (key in getEnabledToolbarKeys(context.prefs())) {
            val button = createToolbarKey(context, key)
            button.layoutParams = LinearLayout.LayoutParams(toolbarKeyLayoutParams)
            setupKey(button, colors, isPinnedCircle = false)
            toolbar.addView(button)
        }
        for (pinnedKey in getPinnedToolbarKeys(context.prefs()).take(4)) {
            val button = createToolbarKey(context, pinnedKey)
            button.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setupKey(button, colors, isPinnedCircle = true)
            pinnedKeys.addView(button)
            val pinnedKeyInToolbar = toolbar.findViewWithTag<View>(pinnedKey)
            if (pinnedKeyInToolbar != null && Settings.getValues().mQuickPinToolbarKeys)
                pinnedKeyInToolbar.background = enabledToolKeyBackground
        }
        toolbarContainer.doOnNextLayout {
            // set min with of the toolbar so the weight of the toolbar keys actually does something
            // todo: results in requestLayout() improperly called by android.widget.LinearLayout during layout: running second layout pass
            toolbar.minimumWidth = toolbarContainer.width
        }

        val badgeLp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            addRule(CENTER_VERTICAL)
            addRule(ALIGN_PARENT_END)
            marginEnd = 8.dpToPx(resources)
        }
        addView(learningBadgeView, badgeLp)

        updateKeys()
    }

    private lateinit var listener: Listener
    private val layoutHelper = SuggestionStripLayoutHelper(context, attrs, defStyle, wordViews, dividerViews, debugInfoViews)
    private val moreSuggestionsView = moreSuggestionsContainer.findViewById<MoreSuggestionsView>(R.id.more_suggestions_view).apply {
        val slidingListener = object : SimpleOnGestureListener() {
            override fun onScroll(down: MotionEvent?, me: MotionEvent, deltaX: Float, deltaY: Float): Boolean {
                if (down == null) return false
                val dy = me.y - down.y
                val dx = me.x - down.x

                if (Settings.getValues().mToolbarSwipeDownToHide && dy > 50.dpToPx(resources) && abs(dy) > abs(dx)) {
                    listener.onSwipeDownOnToolbar()
                    return true
                }

                return if (!isExternalSuggestionVisible && toolbarContainer.visibility != VISIBLE && deltaY > 0 && dy < (-10).dpToPx(resources)) showMoreSuggestions()
                else false
            }
        }
        gestureDetector = GestureDetector(context, slidingListener)
    }

    // public stuff

    val isShowingMoreSuggestionPanel get() = moreSuggestionsView.isShowingInParent

    /** A connection back to the input method. */
    fun setListener(newListener: Listener, inputView: View) {
        listener = newListener
        moreSuggestionsView.listener = newListener
        moreSuggestionsView.mainKeyboardView = inputView.findViewById(R.id.keyboard_view)
    }

    fun setRtl(isRtlLanguage: Boolean) {
        val newLayoutDirection: Int
        if (!Settings.getValues().mVarToolbarDirection)
            newLayoutDirection = LAYOUT_DIRECTION_LOCALE
        else {
            newLayoutDirection = if (isRtlLanguage) LAYOUT_DIRECTION_RTL else LAYOUT_DIRECTION_LTR
            direction = if (isRtlLanguage) -1 else 1
            toolbarExpandKey.scaleX = (if (toolbarContainer.visibility != VISIBLE) 1f else -1f) * direction
        }
        layoutDirection = newLayoutDirection
        suggestionsStrip.layoutDirection = newLayoutDirection
    }

    private fun hasActiveWordCandidates(): Boolean {
        val sw: SuggestedWords? = suggestedWords
        return sw != null && !sw.isEmpty() && sw !is PunctuationSuggestions && sw.wordCountToShow > 0
    }

    private fun buildSamsungCirclePill(
        colors: Colors,
        diameterPx: Float,
        highlightWhenActivated: Boolean
    ): Drawable {
        val stripBg = colors.get(ColorType.STRIP_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val dark = isDarkColor(stripBg)
        val normalFill = if (dark) {
            Color.argb(195, Color.red(keyBg), Color.green(keyBg), Color.blue(keyBg))
        } else {
            Color.argb(235, 255, 255, 255)
        }
        val pressedFill = if (dark) {
            Color.argb(72, 255, 255, 255)
        } else {
            Color.argb(34, 20, 30, 60)
        }
        return OneUiCirclePillDrawable(
            normalFill = normalFill,
            pressedFill = pressedFill,
            activeFill = accent,
            diameterPx = diameterPx,
            highlightWhenActivated = highlightWhenActivated
        )
    }

    private fun hasActiveStripContent(): Boolean {
        val sw: SuggestedWords? = suggestedWords
        val hasWords = sw != null && !sw.isEmpty() && sw.wordCountToShow > 0
        val hasPunct = sw is PunctuationSuggestions && !sw.isEmpty()
        val hasRevert = this::listener.isInitialized && !listener.getRevertableAutoCorrectWord().isNullOrBlank()
        return hasWords || hasPunct || isExternalSuggestionVisible || hasRevert || isModesPanelOpen
    }

    /**
     * Strict mutual exclusion between [suggestionsStrip] and [pinnedKeys] so `suggestionsStrip`
     * NEVER takes 50% empty width alongside `pinnedKeys` when idle!
     */
    private fun syncStripModeVisibility() {
        when {
            toolbarContainer.visibility == VISIBLE -> {
                pinnedKeys.visibility = GONE
                suggestionsStrip.visibility = GONE
            }
            hasActiveStripContent() -> {
                pinnedKeys.visibility = GONE
                suggestionsStrip.visibility = VISIBLE
            }
            else -> {
                suggestionsStrip.visibility = GONE
                pinnedKeys.visibility = VISIBLE
            }
        }
        if (DEBUG_SUGGESTIONS) {
            for (view in debugInfoViews) {
                view.visibility = suggestionsStrip.visibility
            }
        }
    }

    fun setModesPanelOpenState(open: Boolean) {
        isModesPanelOpen = open
        toolbarExpandKey.isActivated = open
        val colors = Settings.getValues().mColors
        threeDotsIcon.setTintColor(
            if (open) Color.WHITE else colors.get(ColorType.TOOL_BAR_KEY)
        )
        if (open) {
            clear()
            toolbarContainer.isVisible = false
            val backBtn = TextView(context).apply {
                text = "←"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(colors.get(ColorType.KEY_TEXT))
                background = buildSamsungCirclePill(colors, 32.dpToPx(resources).toFloat(), highlightWhenActivated = false)
                layoutParams = LinearLayout.LayoutParams(42.dpToPx(resources), LinearLayout.LayoutParams.MATCH_PARENT)
                setOnClickListener {
                    AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@SuggestionStripView, HapticEvent.KEY_PRESS)
                    KeyboardSwitcher.getInstance().hideOneUiModesPanel(restoreKeyboard = true)
                }
            }
            val titleView = TextView(context).apply {
                text = "Инструменты"
                gravity = Gravity.CENTER_VERTICAL
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(colors.get(ColorType.KEY_TEXT))
                setPadding(10.dpToPx(resources), 0, 10.dpToPx(resources), 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            }
            suggestionsStrip.addView(backBtn)
            suggestionsStrip.addView(titleView)
            syncStripModeVisibility()
        } else {
            setSuggestions(suggestedWords, direction != 1)
        }
    }

    fun setToolbarVisibility(toolbarVisible: Boolean) {
        toolbarContainer.isVisible = toolbarVisible
        syncStripModeVisibility()
    }

    private fun showLearningMicroBadge(message: String) {
        if (message.isBlank()) return
        removeCallbacks(hideLearningBadgeRunnable)
        learningBadgeView.animate().cancel()
        learningBadgeView.text = message
        learningBadgeView.alpha = 0f
        learningBadgeView.visibility = VISIBLE
        learningBadgeView.bringToFront()
        learningBadgeView.animate().alpha(1f).setDuration(140L).start()
        postDelayed(hideLearningBadgeRunnable, 1500L)
    }

    private fun pollAndShowLearningEvent() {
        val ev = NeuralImeBridge.consumeLearningEvent()
        if (ev.isNotEmpty()) {
            showLearningMicroBadge(ev)
        }
    }

    private fun buildInlinePillView(
        label: String,
        accentTint: Boolean,
        clickable: Boolean = true,
        weight: Float = 0f
    ): TextView {
        val colors = Settings.getValues().mColors
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val textCol = if (accentTint) accent else colors.get(ColorType.SUGGESTED_WORD)
        val density = resources.displayMetrics.density
        return TextView(context).apply {
            text = label
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            isClickable = clickable
            isFocusable = clickable
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            setTypeface(if (accentTint) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
            setTextColor(textCol)
            val padH = 11.dpToPx(resources)
            setPadding(padH, 0, padH, 0)
            val dark = isDarkColor(colors.get(ColorType.STRIP_BACKGROUND))
            background = buildOneUi9FrostedGlassDrawable(
                baseColor = keyBg,
                accentColor = accent,
                dark = dark,
                cornerRadiusPx = 15f * density,
                density = density,
                isActive = accentTint,
                subtleBorder = true
            )
            layoutParams = LinearLayout.LayoutParams(
                if (weight > 0f) 0 else LayoutParams.WRAP_CONTENT,
                LayoutParams.MATCH_PARENT,
                weight
            ).apply {
                val hm = (3f * density).toInt()
                val vm = (5f * density).toInt()
                setMargins(hm, vm, hm, vm)
            }
        }
    }

    fun setSuggestions(suggestions: SuggestedWords, isRtlLanguage: Boolean) {
        if (isModesPanelOpen) return
        clear()
        setRtl(isRtlLanguage)
        suggestedWords = suggestions
        isExternalSuggestionVisible = false
        val revertOrig = if (this::listener.isInitialized) listener.getRevertableAutoCorrectWord() else null
        val hasRevertChip = !revertOrig.isNullOrBlank()
        val showWordLayout = hasActiveWordCandidates() || (suggestions is PunctuationSuggestions && !suggestions.isEmpty())
        if (showWordLayout) {
            startIndexOfMoreSuggestions = layoutHelper.layoutAndReturnStartIndexOfMoreSuggestions(
                context, suggestedWords, suggestionsStrip, this
            )
        }
        if (hasRevertChip && revertOrig != null) {
            if (suggestionsStrip.childCount >= 3) {
                suggestionsStrip.removeViewAt(suggestionsStrip.childCount - 1)
                // Also remove trailing orphan divider if the new last child is a divider view
                if (suggestionsStrip.childCount > 0 && suggestionsStrip.getChildAt(suggestionsStrip.childCount - 1) !is TextView) {
                    suggestionsStrip.removeViewAt(suggestionsStrip.childCount - 1)
                }
            }
            val revertPill = buildInlinePillView(
                label = "↶ ${revertOrig.take(15)}",
                accentTint = false,
                clickable = true,
                weight = 0f
            )
            revertPill.setOnClickListener {
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this, HapticEvent.KEY_PRESS)
                if (listener.onOneTapRevertAutoCorrection()) {
                    pollAndShowLearningEvent()
                }
            }
            suggestionsStrip.addView(revertPill, 0)
        }
        updateKeys()
        pollAndShowLearningEvent()
    }

    fun setExternalSuggestionView(view: View?, addCloseButton: Boolean) {
        clear()
        isModesPanelOpen = false
        isExternalSuggestionVisible = view != null

        if (view != null) {
            if (addCloseButton) {
                val wrapper = LinearLayout(context)
                suggestionsStrip.doOnNextLayout {
                    wrapper.layoutParams = LinearLayout.LayoutParams(suggestionsStrip.width - 30.dpToPx(resources), LayoutParams.MATCH_PARENT)
                }
                wrapper.addView(view)
                suggestionsStrip.addView(wrapper)

                val closeButton = createToolbarKey(context, ToolbarKey.CLOSE_HISTORY)
                closeButton.layoutParams = toolbarKeyLayoutParams
                setupKey(closeButton, Settings.getValues().mColors)
                closeButton.setOnClickListener {
                    listener.removeExternalSuggestions()
                }
                suggestionsStrip.addView(closeButton)
            } else {
                // Balance the right 56dp `···` button so single inline paste chips sit on the true screen center
                suggestionsStrip.setPaddingRelative(48.dpToPx(resources), 0, 2.dpToPx(resources), 0)
                suggestionsStrip.addView(view)
            }
        }

        if (Settings.getValues().mAutoHideToolbar) setToolbarVisibility(false)
        else syncStripModeVisibility()
    }

    fun setMoreSuggestionsHeight(remainingHeight: Int) {
        layoutHelper.setMoreSuggestionsHeight(remainingHeight)
    }

    fun dismissMoreSuggestionsPanel() {
        moreSuggestionsView.dismissPopupKeysPanel()
    }

    // overrides: necessarily public, but not used from outside

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        setToolbarButtonsActivatedStateOnPrefChange(pinnedKeys, key)
        setToolbarButtonsActivatedStateOnPrefChange(toolbar, key)
        if (key == Settings.PREF_ALWAYS_INCOGNITO_MODE)
            GlobalScope.launch { delay(10); withContext(Dispatchers.Main) { updateKeys() } }
    }

    override fun onVisibilityChanged(view: View, visibility: Int) {
        super.onVisibilityChanged(view, visibility)
        // Workaround for inline suggestions when strip hides, WITHOUT forcing empty suggestionsStrip
        // to eat 50% of the bar width next to pinnedKeys when visible!
        if (view === this) {
            if (visibility == VISIBLE) {
                syncStripModeVisibility()
            } else {
                suggestionsStrip.visibility = visibility
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        dismissMoreSuggestionsPanel()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Called by the framework when the size is known. Show the important notice if applicable.
        // This may be overridden by showing suggestions later, if applicable.
    }

    override fun dispatchPopulateAccessibilityEvent(event: AccessibilityEvent): Boolean {
        // Don't populate accessibility event with suggested words and voice key.
        return true
    }

    override fun onInterceptTouchEvent(motionEvent: MotionEvent): Boolean {
        // Detecting sliding up finger to show MoreSuggestionsView.
        return moreSuggestionsView.shouldInterceptTouchEvent(motionEvent)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(motionEvent: MotionEvent): Boolean {
        moreSuggestionsView.touchEvent(motionEvent)
        return true
    }

    override fun onClick(view: View) {
        val tag = view.tag
        if (tag is ToolbarKey) {
            onClickToolbarKey(view) { listener.onCodeInput(it, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, false) }
            return
        }
        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this, HapticEvent.KEY_PRESS)
        if (view === toolbarExpandKey) {
            if (Settings.getValues().mToolbarMode == ToolbarMode.TOOLBAR_KEYS) {
                setToolbarVisibility(toolbarContainer.visibility != VISIBLE)
            } else {
                KeyboardSwitcher.getInstance().toggleOneUiModesPanel()
            }
            return
        }

        // tag for word views is set in SuggestionStripLayoutHelper (setupWordViewsTextAndColor, layoutPunctuationSuggestions)
        if (tag is Int) {
            if (tag >= suggestedWords.size) {
                return
            }
            val wordInfo = suggestedWords.getInfo(tag)
            listener.pickSuggestionManually(wordInfo)
        }
    }

    override fun onLongClick(view: View): Boolean {
        if (view.tag is ToolbarKey) {
            onLongClickToolbarKey(view)
            return true
        }
        AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(this, HapticEvent.KEY_LONG_PRESS)
        return if (view is TextView && wordViews.contains(view)) {
            onLongClickSuggestion(view)
        } else {
            showMoreSuggestions()
        }
    }

    // actually private stuff

    private fun onLongClickToolbarKey(view: View) {
        val tag = view.tag as? ToolbarKey ?: return
        if (!Settings.getValues().mQuickPinToolbarKeys || view.parent === pinnedKeys) {
            onLongClickToolbarKey(view) { code, isRepeat -> listener.onCodeInput(code, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, isRepeat) }
        } else if (view.parent === toolbar) {
            AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(this, HapticEvent.KEY_LONG_PRESS)
            val pinnedKeyView = pinnedKeys.findViewWithTag<View>(tag)
            if (pinnedKeyView == null) {
                addKeyToPinnedKeys(tag)
                toolbar.findViewWithTag<View>(tag).background = enabledToolKeyBackground
                addPinnedKey(context.prefs(), tag)
            } else {
                removePinnedKey(context.prefs(), tag)
                toolbar.findViewWithTag<View>(tag).background = defaultToolbarBackground?.constantState?.newDrawable(resources)
                pinnedKeys.removeView(pinnedKeyView)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility") // no need for View#performClick, we only return false mostly anyway
    private fun onLongClickSuggestion(wordView: TextView): Boolean {
        val index = wordView.tag as? Int
        val rawWord = if (index != null && index in 0 until suggestedWords.size) {
            suggestedWords.getWord(index)
        } else {
            wordView.text.toString().removeSuffix(" ⇥").trim()
        }
        if (rawWord.isNotBlank() && NeuralImeBridge.isEnabled(context)) {
            showInlineWordMemoryActions(rawWord)
            return true
        }
        var showIcon = true
        if (index != null && index < suggestedWords.size) {
            val type = suggestedWords.getInfo(index).sourceDict
            if (type == Dictionary.DICTIONARY_USER_TYPED || type == Dictionary.DICTIONARY_HARDCODED)
                showIcon = false
        }
        if (showIcon) {
            val icon = KeyboardIconsSet.instance.getNewDrawable(KeyboardIconsSet.NAME_BIN, context)!!
            Settings.getValues().mColors.setColor(icon, ColorType.REMOVE_SUGGESTION_ICON)
            val w = icon.intrinsicWidth
            val h = icon.intrinsicHeight
            wordView.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
            wordView.ellipsize = TextUtils.TruncateAt.END
            val downOk = AtomicBoolean(false)
            wordView.setOnTouchListener { _, motionEvent ->
                if (motionEvent.action == MotionEvent.ACTION_UP && downOk.get()) {
                    val x = motionEvent.x
                    val y = motionEvent.y
                    if (0 < x && x < w && 0 < y && y < h) {
                        removeSuggestion(wordView)
                        wordView.cancelLongPress()
                        wordView.isPressed = false
                        return@setOnTouchListener true
                    }
                } else if (motionEvent.action == MotionEvent.ACTION_DOWN) {
                    val x = motionEvent.x
                    val y = motionEvent.y
                    if (0 < x && x < w && 0 < y && y < h) {
                        downOk.set(true)
                    }
                }
                false
            }
        }
        if (DebugFlags.DEBUG_ENABLED && (isShowingMoreSuggestionPanel || !showMoreSuggestions())) {
            showSourceDict(wordView)
            return true
        }
        return showMoreSuggestions()
    }

    private fun showMoreSuggestions(): Boolean {
        if (suggestedWords.size <= startIndexOfMoreSuggestions) {
            return false
        }
        if (!moreSuggestionsView.show(
                suggestedWords, startIndexOfMoreSuggestions, moreSuggestionsContainer, layoutHelper, this
        ))
            return false
        for (i in 0..<startIndexOfMoreSuggestions) {
            wordViews[i].isPressed = false
        }
        return true
    }

    private fun showSourceDict(wordView: TextView) {
        val word = wordView.text.toString()
        val index = wordView.tag as? Int ?: return
        val suggestedWords = suggestedWords
        if (index >= suggestedWords.size) return
        val info = suggestedWords.getInfo(index)
        if (info.word != word) return

        if (isShowingMoreSuggestionPanel) {
            moreSuggestionsView.dismissPopupKeysPanel()
        }
        var text = info.sourceDict.mDictType + ":" + info.sourceDict.mLocale
        if (index == 1 && suggestedWords.typedWordInfo != null && suggestedWords.typedWordInfo.sourceDict.mDictType != Dictionary.TYPE_USER_TYPED) {
            val dict = suggestedWords.typedWordInfo.sourceDict
            text += "\n${suggestedWords.typedWordInfo.word}: ${dict.mDictType}:${dict.mLocale}"
        }
        KeyboardSwitcher.getInstance().showToast(text, true)
    }

    private fun showInlineWordMemoryActions(rawWord: String) {
        val snapshot = suggestedWords
        clear()
        isExternalSuggestionVisible = true
        pinnedKeys.isVisible = false

        val titleView = buildInlinePillView("«${rawWord.take(14)}»", accentTint = false, clickable = false)
        val shieldBtn = buildInlinePillView("Не исправлять", accentTint = true, clickable = true, weight = 1.1f).apply {
            setOnClickListener {
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@SuggestionStripView, HapticEvent.KEY_PRESS)
                NeuralImeBridge.addUserWord(rawWord, true)
                setSuggestions(snapshot, direction != 1)
                pollAndShowLearningEvent()
            }
        }
        val forgetBtn = buildInlinePillView("Удалить", accentTint = false, clickable = true, weight = 0.85f).apply {
            setOnClickListener {
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@SuggestionStripView, HapticEvent.KEY_PRESS)
                NeuralImeBridge.removeUserWord(rawWord)
                removeWordByString(rawWord, snapshot)
                pollAndShowLearningEvent()
            }
        }
        val closeBtn = buildInlinePillView("✕", accentTint = false, clickable = true).apply {
            setOnClickListener {
                setSuggestions(snapshot, direction != 1)
            }
        }
        suggestionsStrip.addView(titleView)
        suggestionsStrip.addView(shieldBtn)
        suggestionsStrip.addView(forgetBtn)
        suggestionsStrip.addView(closeBtn)
        syncStripModeVisibility()
    }

    private fun removeWordByString(word: String, baseSuggestions: SuggestedWords = suggestedWords) {
        listener.removeSuggestion(word)
        moreSuggestionsView.dismissPopupKeysPanel()
        val newSuggestedWords = SuggestedWords(
            ArrayList(baseSuggestions.filter { it.word != word }),
            baseSuggestions.rawSuggestions?.let { ArrayList(it.filter { info -> info.word != word }) },
            baseSuggestions.typedWordInfo,
            baseSuggestions.typedWordValid,
            baseSuggestions.willAutoCorrect,
            baseSuggestions.isObsoleteSuggestions,
            baseSuggestions.inputStyle,
            baseSuggestions.sequenceNumber
        )
        setSuggestions(newSuggestedWords, direction != 1)
        suggestionsStrip.isVisible = true
        if (this.suggestedWords.isEmpty() && Settings.getValues().mAutoShowToolbar) {
            setToolbarVisibility(true)
        }
    }

    private fun removeSuggestion(wordView: TextView) {
        val idx = wordView.tag as? Int
        val word = if (idx != null && idx in 0 until suggestedWords.size) {
            suggestedWords.getWord(idx)
        } else {
            wordView.text.toString().removeSuffix(" ⇥").trim()
        }
        removeWordByString(word, suggestedWords)
    }

    private fun clear() {
        suggestionsStrip.setPaddingRelative(2.dpToPx(resources), 0, 2.dpToPx(resources), 0)
        suggestionsStrip.removeAllViews()
        if (DEBUG_SUGGESTIONS) removeAllDebugInfoViews()
        dismissMoreSuggestionsPanel()
        for (word in wordViews) {
            word.setOnTouchListener(null)
        }
    }

    private fun removeAllDebugInfoViews() {
        for (debugInfoView in debugInfoViews) {
            val parent = debugInfoView.parent
            if (parent is ViewGroup) {
                parent.removeView(debugInfoView)
            }
        }
    }

    fun updateVoiceKey() {
        val show = Settings.getValues().mShowsVoiceInputKey
        toolbar.findViewWithTag<View>(ToolbarKey.VOICE)?.isVisible = show
        pinnedKeys.findViewWithTag<View>(ToolbarKey.VOICE)?.isVisible = show
    }

    private fun updateKeys() {
        updateVoiceKey()
        val settingsValues = Settings.getValues()

        val toolbarIsExpandable = settingsValues.mToolbarMode == ToolbarMode.EXPANDABLE
        NeuralImeBridge.syncIncognitoMode(settingsValues.mIncognitoModeEnabled)
        toolbarExpandKey.isActivated = isModesPanelOpen
        threeDotsIcon.setTintColor(
            if (isModesPanelOpen) Color.WHITE else settingsValues.mColors.get(ColorType.TOOL_BAR_KEY)
        )
        toolbarExpandKey.setImageDrawable(threeDotsIcon)
        toolbarExpandKey.isVisible = toolbarIsExpandable

        toolbarExpandKey.setOnClickListener(if (!toolbarIsExpandable) null else this)
        syncStripModeVisibility()
    }

    private fun addKeyToPinnedKeys(pinnedKey: ToolbarKey) {
        val original = toolbar.findViewWithTag<ImageButton>(pinnedKey) ?: return
        val copy = ImageButton(context, null, R.attr.suggestionWordStyle)
        copy.tag = pinnedKey
        copy.scaleType = original.scaleType
        copy.scaleX = original.scaleX
        copy.scaleY = original.scaleY
        copy.contentDescription = original.contentDescription
        copy.setImageDrawable(original.drawable)
        copy.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        copy.isActivated = original.isActivated
        setupKey(copy, Settings.getValues().mColors, isPinnedCircle = true)
        pinnedKeys.addView(copy)
    }

    private fun setupKey(view: ImageButton, colors: Colors, isPinnedCircle: Boolean = false) {
        view.setOnClickListener(this)
        view.setOnLongClickListener(this)
        val tagKey = view.tag as? ToolbarKey
        val isToggleMode = tagKey == ToolbarKey.INCOGNITO || tagKey == ToolbarKey.ONE_HANDED || tagKey == ToolbarKey.SPLIT
        if (isPinnedCircle) {
            view.scaleType = android.widget.ImageView.ScaleType.CENTER
            view.setPadding(0, 0, 0, 0)
            view.background = buildSamsungCirclePill(colors, 31.dpToPx(resources).toFloat(), highlightWhenActivated = isToggleMode)
            colors.setColor(view, ColorType.KEY_ICON)
        } else {
            (view.layoutParams as LinearLayout.LayoutParams).weight = 1f
            colors.setColor(view, ColorType.TOOL_BAR_KEY)
            colors.setBackground(view, ColorType.STRIP_BACKGROUND)
        }
    }

    companion object {
        @JvmField
        var DEBUG_SUGGESTIONS = false
        private const val DEBUG_INFO_TEXT_SIZE_IN_DIP = 6.5f
        private const val TAG_NEURAL_AI_BUTTON = "neural_ai_shortcut"
        private val TAG = SuggestionStripView::class.java.simpleName
    }
}
