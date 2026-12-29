// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.TypeFlowVectorIconDrawable
import helium314.keyboard.keyboard.buildOneUi9FrostedGlassDrawable
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.ClipboardHistoryEntry
import helium314.keyboard.latin.ClipboardHistoryManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.dpToPx
import helium314.keyboard.latin.utils.isDarkColor

class ClipboardAdapter(
    val clipboardLayoutParams: ClipboardLayoutParams,
    val keyEventListener: OnKeyEventListener,
    private val onRequestPreview: (ClipboardHistoryEntry) -> Unit = {},
    private val onCollectionMutated: () -> Unit = {}
) : RecyclerView.Adapter<ClipboardAdapter.ViewHolder>() {

    var clipboardHistoryManager: ClipboardHistoryManager? = null
        set(value) {
            field = value
            rebuildDisplayEntries()
        }

    var filterMode: Int = ClipboardHistoryManager.FILTER_ALL
        private set

    private val displayEntries = ArrayList<ClipboardHistoryEntry>()
    private val pendingClearedIds = HashSet<Long>()

    var pinnedIconResId = 0
    var itemBackgroundId = 0
    var itemTypeFace: Typeface? = null
    var itemTextColor = 0
    var itemTextSize = 0f

    init {
        setHasStableIds(true)
    }

    fun setFilter(mode: Int) {
        if (filterMode == mode && displayEntries.isNotEmpty()) {
            reloadAndNotify()
            return
        }
        filterMode = mode
        reloadAndNotify()
    }

    fun stageSoftClearNonPinned(): Int {
        val mgr = clipboardHistoryManager ?: return 0
        val targets = mgr.getFilteredEntries(ClipboardHistoryManager.FILTER_ALL)
            .filter { !it.isPinned && it.id !in pendingClearedIds }
        if (targets.isEmpty()) return 0
        targets.forEach { pendingClearedIds.add(it.id) }
        reloadAndNotify()
        return targets.size
    }

    fun undoSoftClear(): Boolean {
        if (pendingClearedIds.isEmpty()) return false
        pendingClearedIds.clear()
        reloadAndNotify()
        return true
    }

    fun hasPendingSoftClear(): Boolean = pendingClearedIds.isNotEmpty()

    fun commitSoftClearIfAny() {
        if (pendingClearedIds.isEmpty()) return
        val mgr = clipboardHistoryManager ?: return
        val ids = pendingClearedIds.toList()
        pendingClearedIds.clear()
        ids.forEach { mgr.removeEntryById(it) }
        reloadAndNotify()
    }

    fun visibleTotalCount(): Int {
        val mgr = clipboardHistoryManager ?: return 0
        return mgr.getFilteredEntries(ClipboardHistoryManager.FILTER_ALL).count { it.id !in pendingClearedIds }
    }

    private fun rebuildDisplayEntries() {
        displayEntries.clear()
        val mgr = clipboardHistoryManager ?: return
        displayEntries.addAll(mgr.getFilteredEntries(filterMode).filter { it.id !in pendingClearedIds })
    }

    fun reloadAndNotify() {
        rebuildDisplayEntries()
        notifyDataSetChanged()
        onCollectionMutated()
    }

    fun canRemoveId(id: Long): Boolean = clipboardHistoryManager?.canRemoveById(id) == true

    fun removeById(id: Long) {
        val mgr = clipboardHistoryManager ?: return
        pendingClearedIds.remove(id)
        val idxInDisplay = displayEntries.indexOfFirst { it.id == id }
        if (mgr.removeEntryById(id)) {
            rebuildDisplayEntries()
            if (idxInDisplay >= 0) {
                notifyItemRemoved(idxInDisplay)
            } else {
                notifyDataSetChanged()
            }
            onCollectionMutated()
        }
    }

    override fun getItemId(position: Int): Long =
        displayEntries.getOrNull(position)?.id ?: RecyclerView.NO_ID

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.clipboard_entry_key, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.setContent(displayEntries.getOrNull(position))
    }

    override fun getItemCount(): Int = displayEntries.size

    inner class ViewHolder(
        view: View
    ) : RecyclerView.ViewHolder(view), View.OnClickListener, View.OnTouchListener, View.OnLongClickListener {

        private val imageCardContainer: View = view.findViewById(R.id.clipboard_image_card_container)
        private val contentImageView: ImageView = view.findViewById(R.id.clipboard_entry_image_content)
        private val imageOverlayActions: View = view.findViewById(R.id.clipboard_image_overlay_actions)
        private val imagePinBtn: ImageButton = view.findViewById(R.id.clipboard_image_pin_btn)
        private val imageDeleteBtn: ImageButton = view.findViewById(R.id.clipboard_image_delete_btn)
        private val imageBadge: TextView = view.findViewById(R.id.clipboard_image_badge)

        private val textCardContainer: View = view.findViewById(R.id.clipboard_text_card_container)
        private val pinnedIconView: ImageView = view.findViewById(R.id.clipboard_entry_pinned_icon)
        private val badgeTextView: TextView = view.findViewById(R.id.clipboard_entry_badge_text)
        private val pinActionBtn: ImageButton = view.findViewById(R.id.clipboard_entry_pin_btn)
        private val deleteActionBtn: ImageButton = view.findViewById(R.id.clipboard_entry_delete_btn)
        private val contentTextView: TextView = view.findViewById(R.id.clipboard_entry_text_content)

        init {
            view.apply {
                setOnClickListener(this@ViewHolder)
                setOnTouchListener(this@ViewHolder)
                setOnLongClickListener(this@ViewHolder)
                isHapticFeedbackEnabled = false
            }
            pinnedIconView.setImageResource(pinnedIconResId)
            pinActionBtn.setImageResource(pinnedIconResId)
            imagePinBtn.setImageResource(pinnedIconResId)
            contentTextView.apply {
                typeface = itemTypeFace
                setTextColor(itemTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            }
            clipboardLayoutParams.setItemProperties(view)

            val togglePinListener = View.OnClickListener {
                val id = itemView.tag as? Long ?: return@OnClickListener
                AudioAndHapticFeedbackManager.getInstance()
                    .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, itemView, HapticEvent.KEY_PRESS)
                clipboardHistoryManager?.toggleClipPinned(id)
                reloadAndNotify()
            }
            val deleteListener = View.OnClickListener {
                val id = itemView.tag as? Long ?: return@OnClickListener
                AudioAndHapticFeedbackManager.getInstance()
                    .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, itemView, HapticEvent.KEY_PRESS)
                removeById(id)
            }
            pinActionBtn.setOnClickListener(togglePinListener)
            imagePinBtn.setOnClickListener(togglePinListener)
            deleteActionBtn.setOnClickListener(deleteListener)
            imageDeleteBtn.setOnClickListener(deleteListener)
        }

        fun setContent(historyEntry: ClipboardHistoryEntry?) {
            if (historyEntry == null) return
            itemView.tag = historyEntry.id

            val res = itemView.resources
            val colors = Settings.getValues().mColors
            val mainBg = colors.get(ColorType.MAIN_BACKGROUND)
            val keyBg = colors.get(ColorType.KEY_BACKGROUND)
            val accent = colors.get(ColorType.CLIPBOARD_PIN)
            val hintCol = colors.get(ColorType.KEY_HINT_TEXT)
            val textCol = colors.get(ColorType.KEY_TEXT)
            val dark = isDarkColor(mainBg)
            val density = res.displayMetrics.density
            val pinned = historyEntry.isPinned
            val age = ClipboardHistoryManager.formatRelativeAge(historyEntry.timeStamp)
            val ageSuffix = if (age.isNotEmpty()) " · $age" else ""
            val cardRadiusPx = 13f * density

            if (historyEntry.filename != null) {
                // Full-bleed edge-to-edge photo card with dynamic aspect ratio & translucent corner pills
                imageCardContainer.visibility = View.VISIBLE
                textCardContainer.visibility = View.GONE

                val kbW = ResourceUtils.getKeyboardWidth(itemView.context, Settings.getValues())
                val colW = maxOf(140.dpToPx(res), (kbW - 24.dpToPx(res)) / 2)
                val targetHeight = (colW * historyEntry.getImageAspectRatio()).toInt()
                    .coerceIn(88.dpToPx(res), 146.dpToPx(res))
                contentImageView.layoutParams = contentImageView.layoutParams.apply {
                    height = targetHeight
                }

                val bitmap = historyEntry.loadThumbnailBitmap(maxOf(380, colW))
                if (bitmap != null) {
                    contentImageView.scaleType = ImageView.ScaleType.CENTER_CROP
                    contentImageView.setImageBitmap(bitmap)
                } else {
                    historyEntry.setImageAndDescription(contentImageView, contentTextView)
                }

                imageCardContainer.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: Outline) {
                        outline.setRoundRect(0, 0, v.width, v.height, cardRadiusPx)
                    }
                }
                imageCardContainer.clipToOutline = true
                itemView.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = cardRadiusPx
                    setColor(keyBg)
                    setStroke(
                        maxOf(1, Math.round((if (pinned) 1.4f else 0.8f) * density)),
                        if (pinned) accent else Color.argb(if (dark) 30 else 20, 255, 255, 255)
                    )
                }

                imageOverlayActions.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 13f * density
                    setColor(Color.argb(156, 16, 17, 22))
                }
                imagePinBtn.setColorFilter(if (pinned) accent else Color.argb(235, 245, 246, 250))
                imageDeleteBtn.visibility = if (pinned) View.GONE else View.VISIBLE
                imageDeleteBtn.setColorFilter(Color.argb(225, 245, 246, 250))

                if (pinned) {
                    imageBadge.visibility = View.VISIBLE
                    imageBadge.text = "Закреп."
                    imageBadge.setTextColor(Color.WHITE)
                    imageBadge.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 9f * density
                        setColor(accent)
                    }
                } else {
                    imageBadge.visibility = View.GONE
                }
                return
            }

            // Clean architectural text / link / code card (zero neon borders, zero colored emojis)
            imageCardContainer.visibility = View.GONE
            textCardContainer.visibility = View.VISIBLE
            contentImageView.setImageDrawable(null)

            val rawText = historyEntry.text?.toString().orEmpty()
            val singleLine = rawText.replace(Regex("\\s+"), " ").trim()
            val otp = if (singleLine.isNotEmpty()) ClipboardHistoryManager.extractOtpCode(singleLine) else null
            val isUrl = singleLine.startsWith("http://", true) || singleLine.startsWith("https://", true)

            itemView.background = buildOneUi9FrostedGlassDrawable(
                baseColor = keyBg,
                accentColor = accent,
                dark = dark,
                cornerRadiusPx = cardRadiusPx,
                density = density,
                isActive = pinned,
                subtleBorder = true
            )

            val vecSize = 13.dpToPx(res)
            when {
                pinned -> {
                    badgeTextView.setCompoundDrawablesRelative(null, null, null, null)
                    badgeTextView.text = "Закреплено"
                    badgeTextView.setTextColor(accent)
                }
                otp != null -> {
                    val icon = TypeFlowVectorIconDrawable(TypeFlowVectorIconDrawable.Kind.KEY_CODE, accent, vecSize)
                    icon.setBounds(0, 0, vecSize, vecSize)
                    badgeTextView.setCompoundDrawablesRelative(icon, null, null, null)
                    badgeTextView.text = "Код $otp"
                    badgeTextView.setTextColor(accent)
                }
                isUrl -> {
                    val icon = TypeFlowVectorIconDrawable(TypeFlowVectorIconDrawable.Kind.LINK_CHAIN, hintCol, vecSize)
                    icon.setBounds(0, 0, vecSize, vecSize)
                    badgeTextView.setCompoundDrawablesRelative(icon, null, null, null)
                    badgeTextView.text = "Ссылка$ageSuffix"
                    badgeTextView.setTextColor(hintCol)
                }
                else -> {
                    badgeTextView.setCompoundDrawablesRelative(null, null, null, null)
                    badgeTextView.text = (age.ifEmpty { "Текст" })
                    badgeTextView.setTextColor(hintCol)
                }
            }

            pinnedIconView.visibility = if (pinned) View.VISIBLE else View.GONE
            pinnedIconView.setColorFilter(accent)
            pinActionBtn.setColorFilter(
                if (pinned) accent else Color.argb(136, Color.red(hintCol), Color.green(hintCol), Color.blue(hintCol))
            )
            deleteActionBtn.visibility = if (pinned) View.GONE else View.VISIBLE
            deleteActionBtn.setColorFilter(Color.argb(144, Color.red(hintCol), Color.green(hintCol), Color.blue(hintCol)))

            contentTextView.text = if (isUrl) {
                ClipboardHistoryManager.formatCompactUrlChip(singleLine)
            } else {
                rawText.trim().take(1000)
            }
            contentTextView.setTextColor(textCol)
            contentTextView.visibility = View.VISIBLE
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val id = view.tag as? Long ?: return false
                keyEventListener.onKeyDown(id)
            }
            return false
        }

        override fun onClick(view: View) {
            val id = view.tag as? Long ?: return
            keyEventListener.onKeyUp(id)
        }

        override fun onLongClick(view: View): Boolean {
            val id = view.tag as? Long ?: return false
            val entry = clipboardHistoryManager?.getHistoryEntryContent(id) ?: return false
            AudioAndHapticFeedbackManager.getInstance()
                .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_LONG_PRESS)
            onRequestPreview(entry)
            return true
        }
    }
}
