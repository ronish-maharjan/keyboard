package com.ronish.voicekeyboard

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/**
 * Accessibility service that shows a full-screen drag-select overlay and reads
 * the text under the selected rectangle aloud via the pi-speech /speak endpoint.
 */
class ReadScreenService : AccessibilityService() {

    private var overlayView: SelectionOverlayView? = null
    private var tts: TtsPlayer? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (tts == null) {
            tts = TtsPlayer(this).also { player ->
                player.listener = object : TtsPlayer.Listener {
                    override fun onSpeakingChanged(speaking: Boolean) {
                        // No persistent UI; errors are surfaced below.
                    }

                    override fun onError(message: String) {
                        Toast.makeText(this@ReadScreenService, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not used; window content is queried on demand.
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        removeOverlay()
        tts?.destroy()
        tts = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun toggleOrStartSelection() {
        val player = tts
        if (player != null && player.isBusy()) {
            player.stop()
            Toast.makeText(this, "Stopped reading", Toast.LENGTH_SHORT).show()
            return
        }
        showOverlay()
    }

    private fun showOverlay() {
        if (overlayView != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        val view = SelectionOverlayView(
            context = this,
            onSend = { screenRect -> onSendSelection(screenRect) },
            onCancel = { removeOverlay() }
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        try {
            wm.addView(view, params)
            overlayView = view
        } catch (e: Exception) {
            Toast.makeText(this, "Could not show selection overlay: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        try {
            getSystemService(WindowManager::class.java)?.removeView(view)
        } catch (_: Exception) {
        }
    }

    private fun onSendSelection(screenRect: Rect) {
        val text = extractText(screenRect)
        if (text.isBlank()) {
            Toast.makeText(this, "No text found in selected area", Toast.LENGTH_SHORT).show()
            // Keep the overlay and selection so the user can tap Edit or drag again.
            overlayView?.let { view ->
                view.showNoTextHint()
            }
            return
        }
        removeOverlay()
        Toast.makeText(this, "Reading…", Toast.LENGTH_SHORT).show()
        tts?.speak(text)
    }

    private fun extractText(selection: Rect): String {
        val chunks = mutableListOf<TextChunk>()
        val roots = mutableListOf<AccessibilityNodeInfo>()

        val active = rootInActiveWindow
        if (active != null) roots.add(active)
        try {
            for (window in windows) {
                val root = window.root ?: continue
                if (root.packageName?.toString() == packageName) continue
                if (roots.none { it.windowId == root.windowId }) roots.add(root)
            }
        } catch (_: Exception) {
        }

        for (root in roots) {
            if (root.packageName?.toString() == packageName) continue
            collectText(root, selection, chunks, 0)
        }

        if (chunks.isEmpty()) return ""
        chunks.sortWith(compareBy<TextChunk>({ it.bounds.top / LINE_BUCKET_PX }, { it.bounds.left }))
        return chunks.joinToString(" ") { it.text }
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun collectText(
        node: AccessibilityNodeInfo?,
        selection: Rect,
        out: MutableList<TextChunk>,
        depth: Int
    ) {
        if (node == null || depth > MAX_TREE_DEPTH) return
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val hasArea = bounds.width() > 0 && bounds.height() > 0
        if (hasArea && !Rect.intersects(bounds, selection)) return

        if (node.isVisibleToUser && hasArea &&
            node.packageName?.toString() != packageName &&
            Rect.intersects(bounds, selection)
        ) {
            val rawText = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val text = rawText.ifEmpty { desc }
            if (text.isNotEmpty()) {
                val duplicate = out.any { existing ->
                    existing.text == text && (
                        existing.bounds == bounds ||
                            existing.bounds.contains(bounds) ||
                            bounds.contains(existing.bounds)
                        )
                }
                if (!duplicate) out.add(TextChunk(text, Rect(bounds)))
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectText(child, selection, out, depth + 1)
        }
    }

    private data class TextChunk(val text: String, val bounds: Rect)

    private class SelectionOverlayView(
        context: Context,
        private val onSend: (Rect) -> Unit,
        private val onCancel: () -> Unit
    ) : View(context) {

        private val density = resources.displayMetrics.density
        private val scaledDensity = resources.displayMetrics.scaledDensity

        private val dimPaint = Paint().apply {
            color = Color.argb(150, 0, 0, 0)
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint().apply {
            color = Color.argb(48, 10, 132, 255)
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint().apply {
            color = Color.parseColor("#0A84FF")
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            isAntiAlias = true
        }
        private val buttonPaint = Paint().apply {
            color = Color.parseColor("#2C2C2E")
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        private val buttonStrokePaint = Paint().apply {
            color = Color.parseColor("#3A3A3C")
            style = Paint.Style.STROKE
            strokeWidth = 0.5f * density
            isAntiAlias = true
        }
        private val hintBgPaint = Paint().apply {
            color = Color.argb(210, 28, 28, 30)
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        private val hintTextPaint = Paint().apply {
            color = Color.parseColor("#E5E5EA")
            textSize = 14f * scaledDensity
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
        }
        private val statusTextPaint = Paint().apply {
            color = Color.parseColor("#FF9F0A")
            textSize = 14f * scaledDensity
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
        }

        private val sendIcon: Drawable? = context.getDrawable(R.drawable.ic_send)?.mutate()
        private val editIcon: Drawable? = context.getDrawable(R.drawable.ic_edit)?.mutate()
        private val closeIcon: Drawable? = context.getDrawable(R.drawable.ic_close)?.mutate()

        private val selectionRect = RectF()
        private val closeBounds = RectF()
        private val sendBounds = RectF()
        private val editBounds = RectF()

        private var startX = 0f
        private var startY = 0f
        private var dragging = false
        private var hasSelection = false
        private var buttonsVisible = false
        private var noTextWarning = false

        private val buttonRadius = 24f * density
        private val closeRadius = 20f * density
        private val buttonGap = 12f * density
        private val edgeMargin = 12f * density
        private val minSelection = 24f * density

        init {
            sendIcon?.setTint(Color.WHITE)
            editIcon?.setTint(Color.WHITE)
            closeIcon?.setTint(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
        }

        fun showNoTextHint() {
            noTextWarning = true
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (buttonsVisible) computeButtonBounds()
            updateCloseBounds()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x
            val y = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (buttonsVisible) {
                        if (closeBounds.contains(x, y)) {
                            onCancel()
                            return true
                        }
                        if (sendBounds.contains(x, y)) {
                            onSend(toScreenRect(selectionRect))
                            return true
                        }
                        if (editBounds.contains(x, y)) {
                            buttonsVisible = false
                            hasSelection = false
                            dragging = false
                            noTextWarning = false
                            selectionRect.setEmpty()
                            invalidate()
                            return true
                        }
                    }
                    buttonsVisible = false
                    hasSelection = false
                    noTextWarning = false
                    selectionRect.setEmpty()
                    dragging = true
                    startX = x
                    startY = y
                    invalidate()
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (dragging) {
                        selectionRect.set(
                            minOf(startX, x),
                            minOf(startY, y),
                            maxOf(startX, x),
                            maxOf(startY, y)
                        )
                        invalidate()
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        if (selectionRect.width() >= minSelection && selectionRect.height() >= minSelection) {
                            hasSelection = true
                            buttonsVisible = true
                            computeButtonBounds()
                        } else {
                            selectionRect.setEmpty()
                            hasSelection = false
                            buttonsVisible = false
                        }
                        invalidate()
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun updateCloseBounds() {
            val cx = width - edgeMargin - closeRadius
            val cy = edgeMargin + closeRadius
            closeBounds.set(cx - closeRadius, cy - closeRadius, cx + closeRadius, cy + closeRadius)
        }

        private fun computeButtonBounds() {
            updateCloseBounds()
            val diameter = buttonRadius * 2f
            val rowWidth = diameter * 2f + buttonGap
            val margin = 16f * density
            val centerX = ((selectionRect.centerX() - rowWidth / 2f)
                .coerceIn(margin, (width - margin - rowWidth).coerceAtLeast(margin)))
            var top = selectionRect.bottom + 12f * density
            if (top + diameter > height - margin) {
                top = selectionRect.top - 12f * density - diameter
            }
            top = top.coerceIn(margin, (height - margin - diameter).coerceAtLeast(margin))
            val left = centerX

            sendBounds.set(left, top, left + diameter, top + diameter)
            val editLeft = left + diameter + buttonGap
            editBounds.set(editLeft, top, editLeft + diameter, top + diameter)
        }

        private fun toScreenRect(r: RectF): Rect {
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            return Rect(
                (r.left + loc[0]).toInt(),
                (r.top + loc[1]).toInt(),
                (r.right + loc[0]).toInt(),
                (r.bottom + loc[1]).toInt()
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()

            if (hasSelection || dragging) {
                val r = selectionRect
                // Dim everything outside the selection rectangle.
                canvas.drawRect(0f, 0f, w, r.top.coerceIn(0f, h), dimPaint)
                canvas.drawRect(0f, r.bottom.coerceIn(0f, h), w, h, dimPaint)
                canvas.drawRect(0f, r.top.coerceIn(0f, h), r.left.coerceIn(0f, w), r.bottom.coerceIn(0f, h), dimPaint)
                canvas.drawRect(r.right.coerceIn(0f, w), r.top.coerceIn(0f, h), w, r.bottom.coerceIn(0f, h), dimPaint)

                canvas.drawRect(r, fillPaint)
                canvas.drawRect(r, borderPaint)
            }

            if (buttonsVisible) {
                drawCircleButton(canvas, sendBounds.centerX(), sendBounds.centerY(), buttonRadius, sendIcon)
                drawCircleButton(canvas, editBounds.centerX(), editBounds.centerY(), buttonRadius, editIcon)
                drawCircleButton(canvas, closeBounds.centerX(), closeBounds.centerY(), closeRadius, closeIcon)
                if (noTextWarning) {
                    drawStatus(canvas, "No text found — drag again")
                }
            } else if (!dragging) {
                drawHint(canvas, "Drag to select text to read")
            }
        }

        private fun drawCircleButton(canvas: Canvas, cx: Float, cy: Float, radius: Float, icon: Drawable?) {
            canvas.drawCircle(cx, cy, radius, buttonPaint)
            canvas.drawCircle(cx, cy, radius, buttonStrokePaint)
            if (icon != null) {
                val size = (radius * 1.05f).toInt()
                val left = (cx - size / 2f).toInt()
                val top = (cy - size / 2f).toInt()
                icon.setBounds(left, top, left + size, top + size)
                icon.draw(canvas)
            }
        }

        private fun drawHint(canvas: Canvas, text: String) {
            val paint = hintTextPaint
            val textWidth = paint.measureText(text)
            val padX = 16f * density
            val padY = 10f * density
            val boxWidth = textWidth + padX * 2
            val boxHeight = paint.textSize + padY * 2
            val left = (width - boxWidth) / 2f
            val top = edgeMargin + 8f * density
            val rect = RectF(left, top, left + boxWidth, top + boxHeight)
            canvas.drawRoundRect(rect, boxHeight / 2f, boxHeight / 2f, hintBgPaint)
            val baseline = top + padY - paint.ascent()
            canvas.drawText(text, width / 2f, baseline, paint)
        }

        private fun drawStatus(canvas: Canvas, text: String) {
            val paint = statusTextPaint
            val textWidth = paint.measureText(text)
            val padX = 16f * density
            val padY = 10f * density
            val boxWidth = textWidth + padX * 2
            val boxHeight = paint.textSize + padY * 2
            val left = (width - boxWidth) / 2f
            val top = edgeMargin + 8f * density
            val rect = RectF(left, top, left + boxWidth, top + boxHeight)
            canvas.drawRoundRect(rect, boxHeight / 2f, boxHeight / 2f, hintBgPaint)
            val baseline = top + padY - paint.ascent()
            canvas.drawText(text, width / 2f, baseline, paint)
        }
    }

    companion object {
        private const val MAX_TREE_DEPTH = 80
        private const val LINE_BUCKET_PX = 8

        @Volatile
        var instance: ReadScreenService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val component = ComponentName(context, ReadScreenService::class.java)
            val expected = listOf(
                component.flattenToString(),
                component.flattenToShortString()
            )
            val enabled = try {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            } catch (_: Exception) {
                null
            } ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            while (splitter.hasNext()) {
                val item = splitter.next()
                if (expected.any { it.equals(item, ignoreCase = true) }) return true
            }
            return false
        }

        fun openAccessibilitySettings(context: Context) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
                Toast.makeText(
                    context,
                    "Open Settings → Accessibility → Voice Keyboard",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
