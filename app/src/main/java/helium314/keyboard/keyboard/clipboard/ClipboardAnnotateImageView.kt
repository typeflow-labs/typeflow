// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.ImageView
import kotlin.math.min

/**
 * Interactive screenshot preview & finger-redaction view for Clipboard 3.0.
 * Renders `fitCenter` cleanly and, when `redactModeEnabled` is true, lets the user drag a finger
 * to pixelate sensitive regions (card numbers, balances, phone numbers) with multi-step Undo.
 */
class ClipboardAnnotateImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ImageView(context, attrs, defStyleAttr) {

    private var originalBitmap: Bitmap? = null
    private var currentBitmap: Bitmap? = null
    private val undoStack = ArrayDeque<Bitmap>()

    var isSmartTrimmed: Boolean = false
        private set

    var redactModeEnabled: Boolean = false
        set(value) {
            field = value
            activeViewPts.clear()
            activeBmpPts.clear()
            invalidate()
        }

    var onEditStateChanged: (() -> Unit)? = null

    private val activeViewPts = ArrayList<PointF>()
    private val activeBmpPts = ArrayList<PointF>()
    private val drawRect = RectF()
    private val liveStrokePath = Path()

    private val strokeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(120, 74, 130, 240)
    }

    private val strokeOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(190, 255, 255, 255)
    }

    fun bindBitmap(bmp: Bitmap?) {
        originalBitmap = bmp
        currentBitmap = bmp
        undoStack.clear()
        isSmartTrimmed = false
        redactModeEnabled = false
        activeViewPts.clear()
        activeBmpPts.clear()
        setImageBitmap(bmp)
        onEditStateChanged?.invoke()
    }

    fun canSmartTrim(): Boolean {
        val base = currentBitmap ?: originalBitmap ?: return false
        return isSmartTrimmed || ClipboardImageEditor.isLikelyTrimmableScreenshot(base)
    }

    fun toggleSmartTrim(): Boolean {
        val orig = originalBitmap ?: return false
        if (isSmartTrimmed) {
            // Revert to untrimmed original
            isSmartTrimmed = false
            undoStack.clear()
            currentBitmap = orig
            setImageBitmap(orig)
            onEditStateChanged?.invoke()
            return true
        }
        val source = currentBitmap ?: orig
        val trimmed = ClipboardImageEditor.applySmartTrim(source) ?: return false
        pushUndoSnapshot(source)
        isSmartTrimmed = true
        currentBitmap = trimmed
        setImageBitmap(trimmed)
        onEditStateChanged?.invoke()
        return true
    }

    fun canUndoRedact(): Boolean = undoStack.isNotEmpty()

    fun undoLastEdit(): Boolean {
        if (undoStack.isEmpty()) return false
        val prev = undoStack.removeLast()
        currentBitmap = prev
        if (prev === originalBitmap) {
            isSmartTrimmed = false
        }
        setImageBitmap(prev)
        onEditStateChanged?.invoke()
        return true
    }

    fun hasAnyEdits(): Boolean {
        val orig = originalBitmap
        val cur = currentBitmap
        return orig != null && cur != null && cur !== orig
    }

    fun getEditedBitmapOrNull(): Bitmap? {
        return if (hasAnyEdits()) currentBitmap else null
    }

    private fun pushUndoSnapshot(bmp: Bitmap) {
        if (undoStack.size >= 8) {
            undoStack.removeFirst()
        }
        undoStack.addLast(bmp)
    }

    private fun computeDisplayedImageBounds(bmp: Bitmap, out: RectF): Float {
        val vw = (width - paddingLeft - paddingRight).toFloat()
        val vh = (height - paddingTop - paddingBottom).toFloat()
        if (vw <= 1f || vh <= 1f || bmp.width <= 0 || bmp.height <= 0) {
            out.setEmpty()
            return 1f
        }
        val scale = min(vw / bmp.width.toFloat(), vh / bmp.height.toFloat())
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = paddingLeft + (vw - dw) * 0.5f
        val top = paddingTop + (vh - dh) * 0.5f
        out.set(left, top, left + dw, top + dh)
        return scale
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bmp = currentBitmap
        if (!redactModeEnabled || bmp == null) {
            return super.onTouchEvent(event)
        }
        val scale = computeDisplayedImageBounds(bmp, drawRect)
        if (drawRect.isEmpty || scale <= 1e-5f) return false

        val vx = event.x
        val vy = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!drawRect.contains(vx, vy)) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                activeViewPts.clear()
                activeBmpPts.clear()
                addTouchSample(vx, vy, scale)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val cx = vx.coerceIn(drawRect.left, drawRect.right)
                val cy = vy.coerceIn(drawRect.top, drawRect.bottom)
                addTouchSample(cx, cy, scale)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (activeBmpPts.isNotEmpty()) {
                    val brushBmp = (15f * resources.displayMetrics.density / scale)
                        .coerceIn(16f, min(bmp.width, bmp.height) * 0.10f)
                    val redacted = ClipboardImageEditor.applyPrivacyMosaicStroke(bmp, activeBmpPts, brushBmp)
                    pushUndoSnapshot(bmp)
                    currentBitmap = redacted
                    setImageBitmap(redacted)
                    onEditStateChanged?.invoke()
                }
                activeViewPts.clear()
                activeBmpPts.clear()
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                activeViewPts.clear()
                activeBmpPts.clear()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun addTouchSample(vx: Float, vy: Float, scale: Float) {
        val bx = (vx - drawRect.left) / scale
        val by = (vy - drawRect.top) / scale
        if (activeViewPts.isNotEmpty()) {
            val last = activeViewPts.last()
            val dx = vx - last.x
            val dy = vy - last.y
            if (dx * dx + dy * dy < 9f) return
        }
        activeViewPts.add(PointF(vx, vy))
        activeBmpPts.add(PointF(bx, by))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!redactModeEnabled || activeViewPts.isEmpty()) return

        val brushViewW = 28f * resources.displayMetrics.density
        strokeFillPaint.strokeWidth = brushViewW
        strokeOutlinePaint.strokeWidth = brushViewW + 2.5f * resources.displayMetrics.density

        if (activeViewPts.size == 1) {
            val p = activeViewPts[0]
            canvas.drawCircle(p.x, p.y, brushViewW * 0.5f, strokeFillPaint)
            return
        }
        liveStrokePath.reset()
        liveStrokePath.moveTo(activeViewPts[0].x, activeViewPts[0].y)
        for (i in 1 until activeViewPts.size) {
            liveStrokePath.lineTo(activeViewPts[i].x, activeViewPts[i].y)
        }
        canvas.drawPath(liveStrokePath, strokeOutlinePaint)
        canvas.drawPath(liveStrokePath, strokeFillPaint)
    }
}
