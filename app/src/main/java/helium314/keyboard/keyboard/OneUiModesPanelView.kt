// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.dpToPx
import helium314.keyboard.latin.utils.isDarkColor
import helium314.keyboard.latin.utils.prefs

/**
 * Calm, architectural tonal squircle/pill surface without neon or rainbow borders.
 */
fun buildOneUi9FrostedGlassDrawable(
    baseColor: Int,
    accentColor: Int,
    dark: Boolean,
    cornerRadiusPx: Float,
    density: Float,
    isActive: Boolean = false,
    subtleBorder: Boolean = false
): GradientDrawable {
    val topColor: Int
    val bottomColor: Int
    val strokeColor: Int
    val strokeWidth = maxOf(1, Math.round((if (isActive) 1.0f else 0.75f) * density))

    if (isActive) {
        topColor = Color.argb(
            if (dark) 64 else 36,
            Color.red(accentColor),
            Color.green(accentColor),
            Color.blue(accentColor)
        )
        bottomColor = Color.argb(
            if (dark) 44 else 24,
            Color.red(accentColor),
            Color.green(accentColor),
            Color.blue(accentColor)
        )
        strokeColor = Color.argb(120, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
    } else if (dark) {
        topColor = Color.argb(
            242,
            minOf(255, Color.red(baseColor) + 6),
            minOf(255, Color.green(baseColor) + 6),
            minOf(255, Color.blue(baseColor) + 8)
        )
        bottomColor = Color.argb(
            236,
            Color.red(baseColor),
            Color.green(baseColor),
            Color.blue(baseColor)
        )
        strokeColor = Color.argb(if (subtleBorder) 18 else 14, 255, 255, 255)
    } else {
        topColor = Color.argb(255, 255, 255, 255)
        bottomColor = Color.argb(248, 247, 248, 251)
        strokeColor = Color.argb(if (subtleBorder) 16 else 12, 16, 24, 40)
    }

    return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(topColor, bottomColor)).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = cornerRadiusPx
        setStroke(strokeWidth, strokeColor)
    }
}

/**
 * Clean monochrome circular toolbar button background (zero iridescent/neon rings).
 */
class OneUiCirclePillDrawable(
    private val normalFill: Int,
    private val pressedFill: Int,
    private val activeFill: Int,
    private val diameterPx: Float,
    private val highlightWhenActivated: Boolean = false
) : Drawable() {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private var currentMode = 0 // 0=normal, 1=pressed, 2=active

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val pressed = state.contains(android.R.attr.state_pressed)
        val activated = highlightWhenActivated && state.contains(android.R.attr.state_activated)
        val next = when {
            activated -> 2
            pressed -> 1
            else -> 0
        }
        if (currentMode != next) {
            currentMode = next
            invalidateSelf()
            return true
        }
        return false
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val r = minOf(diameterPx * 0.5f, minOf(b.width(), b.height()) * 0.46f)
        fillPaint.color = when (currentMode) {
            2 -> activeFill
            1 -> pressedFill
            else -> normalFill
        }
        canvas.drawCircle(cx, cy, r, fillPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Crisp horizontal three-dots (`···`) icon drawable. */
class OneUiThreeDotsDrawable(
    color: Int,
    private val sizePx: Int
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    fun setTintColor(c: Int) {
        paint.color = c
        invalidateSelf()
    }

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val r = sizePx * 0.078f
        val gap = sizePx * 0.235f
        canvas.drawCircle(cx - gap, cy, r, paint)
        canvas.drawCircle(cx, cy, r, paint)
        canvas.drawCircle(cx + gap, cy, r, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Monochrome 1.75dp-stroke geometric vector icons for toolbar, clipboard, and inline chips
 * (replaces all AI sparkles and colored 3D Unicode emojis).
 */
class TypeFlowVectorIconDrawable(
    val kind: Kind,
    color: Int,
    private val sizePx: Int
) : Drawable() {

    enum class Kind {
        TUNING_SLIDERS,
        DICTIONARY_BOOK,
        KEY_CODE,
        LINK_CHAIN,
        PHOTO_FRAME,
        EXPAND_PREVIEW,
        CROP_TRIM,
        MOSAIC_REDACT,
        STACK_LAYERS,
        SLASH_TAG,
        BANK_CARD
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = maxOf(1.6f, sizePx * 0.082f)
        this.color = color
    }
    private val path = Path()
    private val rect = RectF()

    fun setTintColor(c: Int) {
        strokePaint.color = c
        invalidateSelf()
    }

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val s = minOf(b.width(), b.height()).takeIf { it > 0 }?.let { minOf(it.toFloat(), sizePx.toFloat()) } ?: sizePx.toFloat()
        val half = s * 0.34f
        path.reset()

        when (kind) {
            Kind.TUNING_SLIDERS -> {
                val yTop = cy - s * 0.17f
                val yBot = cy + s * 0.17f
                val xL = cx - half
                val xR = cx + half
                val k1 = cx - s * 0.09f
                val k2 = cx + s * 0.11f
                val r = s * 0.088f
                canvas.drawLine(xL, yTop, k1 - r, yTop, strokePaint)
                canvas.drawLine(k1 + r, yTop, xR, yTop, strokePaint)
                canvas.drawCircle(k1, yTop, r, strokePaint)
                canvas.drawLine(xL, yBot, k2 - r, yBot, strokePaint)
                canvas.drawLine(k2 + r, yBot, xR, yBot, strokePaint)
                canvas.drawCircle(k2, yBot, r, strokePaint)
            }
            Kind.DICTIONARY_BOOK -> {
                val w = s * 0.32f
                val h = s * 0.27f
                rect.set(cx - w, cy - h, cx + w, cy + h)
                val cr = s * 0.07f
                canvas.drawRoundRect(rect, cr, cr, strokePaint)
                canvas.drawLine(cx - w * 0.36f, cy - h, cx - w * 0.36f, cy + h, strokePaint)
                canvas.drawLine(cx - w * 0.02f, cy - h * 0.28f, cx + w * 0.56f, cy - h * 0.28f, strokePaint)
                canvas.drawLine(cx - w * 0.02f, cy + h * 0.22f, cx + w * 0.38f, cy + h * 0.22f, strokePaint)
            }
            Kind.KEY_CODE -> {
                val r = s * 0.145f
                val kx = cx - s * 0.16f
                canvas.drawCircle(kx, cy, r, strokePaint)
                val xStart = kx + r
                val xEnd = cx + s * 0.31f
                canvas.drawLine(xStart, cy, xEnd, cy, strokePaint)
                canvas.drawLine(xEnd - s * 0.02f, cy, xEnd - s * 0.02f, cy + s * 0.12f, strokePaint)
                canvas.drawLine(xEnd - s * 0.13f, cy, xEnd - s * 0.13f, cy + s * 0.09f, strokePaint)
            }
            Kind.LINK_CHAIN -> {
                val r = s * 0.135f
                val off = s * 0.11f
                rect.set(cx - off - r * 1.45f, cy - r, cx + off * 0.25f, cy + r)
                canvas.drawRoundRect(rect, r, r, strokePaint)
                rect.set(cx - off * 0.25f, cy - r, cx + off + r * 1.45f, cy + r)
                canvas.drawRoundRect(rect, r, r, strokePaint)
            }
            Kind.PHOTO_FRAME -> {
                val w = s * 0.32f
                val h = s * 0.26f
                rect.set(cx - w, cy - h, cx + w, cy + h)
                canvas.drawRoundRect(rect, s * 0.075f, s * 0.075f, strokePaint)
                canvas.drawCircle(cx - w * 0.38f, cy - h * 0.28f, s * 0.045f, strokePaint)
                path.moveTo(cx - w * 0.78f, cy + h * 0.75f)
                path.lineTo(cx - w * 0.12f, cy + h * 0.05f)
                path.lineTo(cx + w * 0.28f, cy + h * 0.45f)
                path.lineTo(cx + w * 0.56f, cy + h * 0.16f)
                path.lineTo(cx + w * 0.85f, cy + h * 0.75f)
                canvas.drawPath(path, strokePaint)
            }
            Kind.EXPAND_PREVIEW -> {
                val a = s * 0.27f
                val arm = s * 0.13f
                path.moveTo(cx + a - arm, cy - a)
                path.lineTo(cx + a, cy - a)
                path.lineTo(cx + a, cy - a + arm)
                path.moveTo(cx + a, cy - a)
                path.lineTo(cx + s * 0.05f, cy - s * 0.05f)
                path.moveTo(cx - a + arm, cy + a)
                path.lineTo(cx - a, cy + a)
                path.lineTo(cx - a, cy + a - arm)
                path.moveTo(cx - a, cy + a)
                path.lineTo(cx - s * 0.05f, cy + s * 0.05f)
                canvas.drawPath(path, strokePaint)
            }
            Kind.CROP_TRIM -> {
                val a = s * 0.28f
                canvas.drawLine(cx - a, cy - a * 0.55f, cx + a * 0.55f, cy - a * 0.55f, strokePaint)
                canvas.drawLine(cx + a * 0.55f, cy - a * 0.55f, cx + a * 0.55f, cy + a, strokePaint)
                canvas.drawLine(cx - a * 0.55f, cy - a, cx - a * 0.55f, cy + a * 0.55f, strokePaint)
                canvas.drawLine(cx - a * 0.55f, cy + a * 0.55f, cx + a, cy + a * 0.55f, strokePaint)
            }
            Kind.MOSAIC_REDACT -> {
                val a = s * 0.27f
                rect.set(cx - a, cy - a, cx + a, cy + a)
                canvas.drawRoundRect(rect, s * 0.06f, s * 0.06f, strokePaint)
                canvas.drawLine(cx, cy - a, cx, cy + a, strokePaint)
                canvas.drawLine(cx - a, cy, cx + a, cy, strokePaint)
            }
            Kind.STACK_LAYERS -> {
                val w = s * 0.29f
                val h = s * 0.14f
                path.moveTo(cx, cy - h * 1.45f)
                path.lineTo(cx + w, cy - h * 0.35f)
                path.lineTo(cx, cy + h * 0.75f)
                path.lineTo(cx - w, cy - h * 0.35f)
                path.close()
                path.moveTo(cx - w, cy + h * 0.55f)
                path.lineTo(cx, cy + h * 1.65f)
                path.lineTo(cx + w, cy + h * 0.55f)
                canvas.drawPath(path, strokePaint)
            }
            Kind.SLASH_TAG -> {
                val w = s * 0.31f
                val h = s * 0.25f
                rect.set(cx - w, cy - h, cx + w, cy + h)
                canvas.drawRoundRect(rect, s * 0.08f, s * 0.08f, strokePaint)
                canvas.drawLine(cx + s * 0.08f, cy - h * 0.56f, cx - s * 0.08f, cy + h * 0.56f, strokePaint)
            }
            Kind.BANK_CARD -> {
                val w = s * 0.33f
                val h = s * 0.23f
                rect.set(cx - w, cy - h, cx + w, cy + h)
                canvas.drawRoundRect(rect, s * 0.065f, s * 0.065f, strokePaint)
                canvas.drawLine(cx - w, cy - h * 0.18f, cx + w, cy - h * 0.18f, strokePaint)
                canvas.drawLine(cx - w * 0.55f, cy + h * 0.38f, cx - w * 0.05f, cy + h * 0.38f, strokePaint)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Clean `···` Tools Overflow Panel:
 * Borderless 4x2 grid of 48dp squircle icon badges + crisp non-truncating captions
 * with proper navigation-bar inset synchronization.
 */
class OneUiModesPanelView(context: Context) : LinearLayout(context) {

    private data class ModeTileSpec(
        val title: String,
        val subtitle: String? = null,
        val iconKey: ToolbarKey? = null,
        val iconRes: Int = 0,
        val vectorKind: TypeFlowVectorIconDrawable.Kind? = null,
        val isActive: () -> Boolean = { false },
        val onTap: (LatinIME) -> Unit
    )

    private var navBottomInsetPx: Int = 0

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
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
        return maxOf(navBottomInsetPx, kbPad)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sv = Settings.getValues()
        val navPad = resolveBottomNavInset()
        val width = ResourceUtils.getKeyboardWidth(context, sv) + paddingLeft + paddingRight
        val height = ResourceUtils.getSecondaryKeyboardHeight(resources, sv) + paddingTop + maxOf(paddingBottom, navPad)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
    }

    private fun cycleThemeLive() {
        val p = context.prefs()
        val cur = p.getString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK)
        when (cur) {
            KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK -> {
                p.edit {
                    putString(Settings.PREF_THEME_COLORS, KeyboardTheme.THEME_DYNAMIC)
                    putString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_DYNAMIC)
                }
            }
            KeyboardTheme.THEME_DYNAMIC -> {
                p.edit {
                    putString(Settings.PREF_THEME_COLORS, KeyboardTheme.THEME_NEURAL_FROST)
                    putString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_NEURAL_OBSIDIAN)
                }
            }
            else -> {
                p.edit {
                    putString(Settings.PREF_THEME_COLORS, KeyboardTheme.THEME_SAMSUNG_ONEUI_LIGHT)
                    putString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK)
                }
            }
        }
        KeyboardSwitcher.getInstance().hideOneUiModesPanel(restoreKeyboard = true)
        KeyboardSwitcher.getInstance().setThemeNeedsReload()
    }

    private fun currentThemeSubtitle(): String {
        return when (context.prefs().getString(Settings.PREF_THEME_COLORS_NIGHT, KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK)) {
            KeyboardTheme.THEME_SAMSUNG_ONEUI_DARK -> "Графит"
            KeyboardTheme.THEME_DYNAMIC -> "Системная"
            KeyboardTheme.THEME_NEURAL_OBSIDIAN -> "Обсидиан"
            else -> "Своя"
        }
    }

    fun bindAndRefresh(latinIME: LatinIME) {
        removeAllViews()
        val sv = Settings.getValues()
        val colors = sv.mColors
        val mainBg = colors.get(ColorType.MAIN_BACKGROUND)
        val keyBg = colors.get(ColorType.KEY_BACKGROUND)
        val textCol = colors.get(ColorType.KEY_TEXT)
        val hintCol = colors.get(ColorType.KEY_HINT_TEXT)
        val accent = colors.get(ColorType.CLIPBOARD_PIN)
        val dark = isDarkColor(mainBg)
        val density = resources.displayMetrics.density

        setBackgroundColor(mainBg)
        val outerH = 10.dpToPx(resources)
        val outerTop = 10.dpToPx(resources)
        val outerBottom = 10.dpToPx(resources) + resolveBottomNavInset()
        setPadding(outerH, outerTop, outerH, outerBottom)

        val tiles = listOf(
            ModeTileSpec(
                title = "Буфер",
                iconKey = ToolbarKey.CLIPBOARD,
                onTap = { ime ->
                    KeyboardSwitcher.getInstance().hideOneUiModesPanel(restoreKeyboard = false)
                    ime.mKeyboardActionListener.onCodeInput(KeyCode.CLIPBOARD, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                }
            ),
            ModeTileSpec(
                title = "Эмодзи",
                iconKey = ToolbarKey.EMOJI,
                onTap = { ime ->
                    KeyboardSwitcher.getInstance().hideOneUiModesPanel(restoreKeyboard = false)
                    ime.mKeyboardActionListener.onCodeInput(KeyCode.EMOJI, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                }
            ),
            ModeTileSpec(
                title = "Курсор",
                iconKey = ToolbarKey.DPAD,
                onTap = { ime ->
                    KeyboardSwitcher.getInstance().hideOneUiModesPanel(restoreKeyboard = true)
                    ime.mKeyboardActionListener.onCodeInput(KeyCode.DPAD, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                }
            ),
            ModeTileSpec(
                title = "Цифры",
                iconKey = ToolbarKey.NUMPAD,
                onTap = { ime ->
                    KeyboardSwitcher.getInstance().hideOneUiModesPanel(restoreKeyboard = true)
                    ime.mKeyboardActionListener.onCodeInput(KeyCode.NUMPAD, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                }
            ),
            ModeTileSpec(
                title = "Одна рука",
                iconKey = ToolbarKey.ONE_HANDED,
                isActive = { Settings.getValues().mOneHandedModeEnabled },
                onTap = { ime ->
                    KeyboardSwitcher.getInstance().hideOneUiModesPanel(restoreKeyboard = true)
                    ime.mKeyboardActionListener.onCodeInput(KeyCode.TOGGLE_ONE_HANDED_MODE, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                }
            ),
            ModeTileSpec(
                title = "Инкогнито",
                iconKey = ToolbarKey.INCOGNITO,
                isActive = { Settings.getValues().mIncognitoModeEnabled },
                onTap = { ime ->
                    ime.mKeyboardActionListener.onCodeInput(KeyCode.TOGGLE_INCOGNITO_MODE, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                    bindAndRefresh(ime)
                }
            ),
            ModeTileSpec(
                title = "Тема",
                subtitle = currentThemeSubtitle(),
                iconRes = R.drawable.ic_settings_appearance,
                onTap = { _ -> cycleThemeLive() }
            ),
            ModeTileSpec(
                title = "Словарь",
                vectorKind = TypeFlowVectorIconDrawable.Kind.DICTIONARY_BOOK,
                onTap = { ime ->
                    KeyboardSwitcher.getInstance().hideOneUiModesPanel(restoreKeyboard = true)
                    ime.launchNeuralSettings()
                }
            )
        )

        for (rowIdx in 0..1) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            }
            for (colIdx in 0..3) {
                val spec = tiles[rowIdx * 4 + colIdx]
                val active = spec.isActive()
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    val padH = 3.dpToPx(resources)
                    setPadding(padH, 2.dpToPx(resources), padH, 2.dpToPx(resources))
                    layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                    setOnClickListener {
                        AudioAndHapticFeedbackManager.getInstance()
                            .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this@OneUiModesPanelView, HapticEvent.KEY_PRESS)
                        spec.onTap(latinIME)
                    }
                }

                val badgeSize = 48.dpToPx(resources)
                val iconBadge = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    val iconPad = 12.dpToPx(resources)
                    setPadding(iconPad, iconPad, iconPad, iconPad)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 15f * density
                        setColor(
                            when {
                                active -> accent
                                dark -> Color.argb(242, Color.red(keyBg), Color.green(keyBg), Color.blue(keyBg))
                                else -> Color.argb(255, 255, 255, 255)
                            }
                        )
                    }
                    when {
                        spec.vectorKind != null -> {
                            val iconCol = if (active) Color.WHITE else colors.get(ColorType.KEY_ICON)
                            setImageDrawable(TypeFlowVectorIconDrawable(spec.vectorKind, iconCol, 22.dpToPx(resources)))
                        }
                        spec.iconKey != null -> {
                            setImageDrawable(KeyboardIconsSet.instance.getNewDrawable(spec.iconKey.name, context))
                            if (active) setColorFilter(Color.WHITE) else colors.setColor(this, ColorType.KEY_ICON)
                        }
                        spec.iconRes != 0 -> {
                            setImageResource(spec.iconRes)
                            colors.setColor(this, ColorType.KEY_ICON)
                        }
                    }
                    layoutParams = LayoutParams(badgeSize, badgeSize)
                }

                val caption = TextView(context).apply {
                    text = spec.title
                    gravity = Gravity.CENTER
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
                    setTypeface(if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
                    setTextColor(if (active) accent else textCol)
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = 6.dpToPx(resources)
                    }
                }

                cell.addView(iconBadge)
                cell.addView(caption)

                if (!spec.subtitle.isNullOrBlank()) {
                    val sub = TextView(context).apply {
                        text = spec.subtitle
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f)
                        setTextColor(hintCol)
                        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    }
                    cell.addView(sub)
                }

                row.addView(cell)
            }
            addView(row)
        }
    }
}
