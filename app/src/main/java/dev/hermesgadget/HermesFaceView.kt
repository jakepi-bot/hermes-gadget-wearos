package dev.hermesgadget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Official Hermes Gadget face: pixel-art mascot, 5x7 pixel text, status dot and
 * full-surface hold-to-talk gestures. Draws in the 466x466 reference space and
 * scales to the display.
 */
class HermesFaceView(context: Context) : View(context) {
    enum class Mode { READY, LISTENING, THINKING, SPEAKING, REPLY, PROMPT, PAIRING }

    interface Listener {
        fun onTalkStart()
        fun onTalkEnd()
        fun onTalkCancel()
        fun onTap()
        fun onStopTurn()
        fun onPromptAnswer(yes: Boolean)
        /** Swipe down on the READY face opens the gateway setup screen. */
        fun onOpenSettings() {}
    }

    var listener: Listener? = null
    var online: Boolean = true
    var offlineText: String = ""
    var notice: String? = null
    var detail: String = ""
    var promptTitle: String = "Allow this command?"
    var promptBody: String = ""
    var pairHeadline: String = "Pairing"
    var pairLine: String = "Connecting to Hermes"
    var pairCommand: String = ""
    var pairWaiting: String = "waiting for approval"

    var mode: Mode = Mode.READY
        set(value) {
            if (field == value) { invalidate(); return }
            field = value
            if (value != Mode.REPLY) replyScrollLine = 0f
            invalidate()
        }

    var replyBody: String = ""
        set(value) {
            if (field == value) return
            field = value
            replyScrollLine = 0f
            invalidate()
        }

    private val bgColor = Color.parseColor("#080C10")
    private val white = Color.parseColor("#EFEFF7")
    private val muted = Color.parseColor("#8492A5")
    private val green = Color.parseColor("#39D78C")
    private val greenDark = Color.parseColor("#185D39")
    private val blue = Color.parseColor("#5AAAF7")
    private val blueDark = Color.parseColor("#31618C")
    private val orange = Color.parseColor("#F7B239")
    private val orangeDark = Color.parseColor("#6B5118")
    private val dividerColor = Color.parseColor("#313C4A")
    private val promptGreen = Color.parseColor("#185D39")
    private val promptRed = Color.parseColor("#7B2C29")

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isAntiAlias = false
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        isAntiAlias = false
    }
    private val bmpPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }
    private val mascot: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.mascot_192)

    private val handler = Handler(Looper.getMainLooper())
    private val density = resources.displayMetrics.density
    private val holdDelayMs = 140L
    private val touchSlop = 16f * density
    private val swipeCancel = 44f * density
    private val linePixels = 18f

    private var tracking = false
    private var downX = 0f
    private var downY = 0f
    private var holdStarted = false
    private var scrolling = false
    private var moved = false
    private var cancelled = false
    private var promptSwiped = false
    private var dragStartScroll = 0f
    private var replyScrollLine = 0f
    private var replyMaxScroll = 0

    private val holdRunnable = Runnable {
        if (tracking && !scrolling && !cancelled && mode != Mode.PROMPT && mode != Mode.PAIRING) {
            holdStarted = true
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            listener?.onTalkStart()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize((466 * density).roundToInt(), widthMeasureSpec),
            resolveSize((466 * density).roundToInt(), heightMeasureSpec)
        )
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    private fun norm(s: String): String = s
        .replace('\u2019', '\'')
        .replace('\u2018', '\'')
        .replace('\u201C', '"')
        .replace('\u201D', '"')
        .replace('\u2014', '-')
        .replace('\u2013', '-')
        .replace('\u2026', '.')
        .replace("\t", " ")

    private fun fit(s: String, maxChars: Int): String {
        val t = norm(s).replace("\n", " ")
        return if (t.length <= maxChars) t else t.take(maxChars - 2) + ".."
    }

    private fun drawPixelCentered(canvas: Canvas, text: String, top: Int, scale: Int, color: Int) {
        val t = norm(text)
        val tw = PixelFont.lineWidth(t, scale)
        fill.color = color
        PixelFont.draw(canvas, t, ((466 - tw) / 2f).roundToInt() - 1, top, scale, fill)
    }

    private fun drawPixelLeft(canvas: Canvas, text: String, left: Int, top: Int, scale: Int, color: Int) {
        fill.color = color
        PixelFont.draw(canvas, norm(text), left, top, scale, fill)
    }

    private fun drawPortrait(canvas: Canvas, x: Int, y: Int, size: Int) {
        canvas.drawBitmap(mascot, null, Rect(x, y, x + size, y + size), bmpPaint)
    }

    private fun drawDot(canvas: Canvas) {
        fill.color = if (online) green else muted
        // Official 9x9 pixel-circle status indicator (49 on-pixels).
        val widths = intArrayOf(1, 5, 7, 7, 9, 7, 7, 5, 1)
        for (i in widths.indices) {
            val ww = widths[i]
            val left = 232 - ww / 2
            val top = 75 + i
            canvas.drawRect(left.toFloat(), top.toFloat(), (left + ww).toFloat(), (top + 1).toFloat(), fill)
        }
    }

    private fun drawFooter(canvas: Canvas, defaultText: String) {
        val n = notice
        when {
            !n.isNullOrBlank() -> drawPixelCentered(canvas, fit(n, 31), 377, 2, orange)
            !online && mode != Mode.PAIRING ->
                drawPixelCentered(canvas, fit(offlineText.ifBlank { "Reconnecting..." }, 31), 377, 2, muted)
            else -> drawPixelCentered(canvas, fit(defaultText, 31), 377, 2, muted)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width / 466f, height / 466f)
        val ox = (width - 466f * s) / 2f
        val oy = (height - 466f * s) / 2f
        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(s, s)

        // Black square + device circle, exactly like the official 466x466 capture.
        fill.color = Color.BLACK
        canvas.drawRect(0f, 0f, 466f, 466f, fill)
        fill.color = bgColor
        canvas.drawCircle(233f, 233f, 233f, fill)

        when (mode) {
            Mode.READY -> drawReady(canvas)
            Mode.LISTENING -> drawListening(canvas)
            Mode.THINKING -> drawThinking(canvas)
            Mode.SPEAKING -> drawSpeaking(canvas)
            Mode.REPLY -> drawReply(canvas)
            Mode.PROMPT -> drawPrompt(canvas)
            Mode.PAIRING -> drawPairing(canvas)
        }
        canvas.restore()
    }

    private fun drawReady(canvas: Canvas) {
        drawDot(canvas)
        drawPortrait(canvas, 136, 115, 192)
        drawPixelCentered(canvas, "Hi, I'm Hermes", 311, 2, white)
        drawPixelCentered(canvas, "Ask me anything", 329, 2, muted)
        drawPixelCentered(canvas, "Tap to type", 353, 2, muted)
        drawFooter(canvas, "Hold the screen to talk")
    }

    private fun drawListening(canvas: Canvas) {
        drawDot(canvas)
        drawPortrait(canvas, 136, 115, 192)
        // Green headset ear-cup accent on the right side of the hair.
        stroke.color = greenDark
        stroke.strokeWidth = 4f
        canvas.drawOval(RectF(263f, 150f, 283f, 194f), stroke)
        drawPixelCentered(canvas, "Listening", 311, 2, green)
        drawPixelCentered(canvas, "Lift your finger to send", 329, 2, muted)
        drawFooter(canvas, "Swipe down to discard")
    }

    private fun drawThinking(canvas: Canvas) {
        drawDot(canvas)
        drawPortrait(canvas, 136, 115, 192)
        fill.color = blueDark
        canvas.drawCircle(310f, 118f, 5f, fill)
        canvas.drawCircle(329f, 127f, 5f, fill)
        fill.color = blue
        canvas.drawCircle(293f, 136f, 6.5f, fill)
        drawPixelCentered(canvas, "Thinking", 311, 2, blue)
        drawPixelCentered(canvas, fit(detail.ifBlank { "Working on it" }, 29), 329, 2, muted)
        drawFooter(canvas, "Swipe down to stop")
    }

    private fun drawSpeaking(canvas: Canvas) {
        drawDot(canvas)
        // Nested sound arcs to the left of the face (behind the hair).
        stroke.color = orangeDark
        stroke.strokeWidth = 5f
        canvas.drawArc(RectF(139f, 196f, 219f, 276f), 105f, 150f, false, stroke)
        stroke.color = orange
        canvas.drawArc(RectF(151f, 208f, 207f, 264f), 110f, 140f, false, stroke)
        canvas.drawArc(RectF(162f, 219f, 196f, 253f), 110f, 140f, false, stroke)
        drawPortrait(canvas, 136, 115, 192)
        drawPixelCentered(canvas, "Speaking", 311, 2, orange)
        drawFooter(canvas, "Hold to reply")
    }

    private fun drawReply(canvas: Canvas) {
        drawDot(canvas)
        fill.color = orange
        canvas.drawCircle(89f, 107f, 8.5f, fill)
        drawPixelLeft(canvas, "Hermes", 111, 97, 3, white)
        fill.color = dividerColor
        canvas.drawRect(76f, 124f, 389f, 125f, fill)

        val lines = PixelFont.wrap(norm(replyBody), 26)
        val visibleRows = 13
        replyMaxScroll = (lines.size - visibleRows).coerceAtLeast(0)
        val start = replyScrollLine.roundToInt().coerceIn(0, replyMaxScroll)
        replyScrollLine = start.toFloat()
        for (row in 0 until visibleRows) {
            val idx = start + row
            if (idx >= lines.size) break
            val text = lines[idx]
            if (text.isNotEmpty()) drawPixelLeft(canvas, text, 76, 133 + row * 18, 2, white)
        }

        // Subtle scroll cue only when the reply overflows.
        if (replyMaxScroll > 0) {
            val trackTop = 133f
            val trackH = 230f
            fill.color = dividerColor
            canvas.drawRect(458f, trackTop, 461f, trackTop + trackH, fill)
            fill.color = muted
            val thumbH = trackH * visibleRows / lines.size
            val thumbTop = trackTop + (trackH - thumbH) * start / replyMaxScroll
            canvas.drawRect(458f, thumbTop, 461f, thumbTop + thumbH, fill)
        }
        drawFooter(canvas, "Hold to reply")
    }

    private fun drawPrompt(canvas: Canvas) {
        drawDot(canvas)
        drawPortrait(canvas, 161, 115, 144)
        drawPixelCentered(canvas, fit(promptTitle.ifBlank { "Allow this command?" }, 31), 263, 2, orange)
        val bodyLines = PixelFont.wrap(norm(promptBody), 29)
        if (bodyLines.isNotEmpty()) drawPixelCentered(canvas, fit(bodyLines[0], 31), 281, 2, muted)
        if (bodyLines.size > 1) {
            val second = if (bodyLines.size > 2) fit(bodyLines[1] + "..", 31) else fit(bodyLines[1], 31)
            drawPixelCentered(canvas, second, 299, 2, muted)
        }
        val btn = RectF()
        fill.color = promptGreen
        btn.set(76f, 323f, 228f, 349f)
        canvas.drawRoundRect(btn, 5f, 5f, fill)
        fill.color = promptRed
        btn.set(236f, 323f, 388f, 349f)
        canvas.drawRoundRect(btn, 5f, 5f, fill)
        drawPixelCenteredAt(canvas, "Tap: Yes", 152, 329, 2, white)
        drawPixelCenteredAt(canvas, "Swipe: No", 312, 329, 2, white)
        val n = notice
        if (!n.isNullOrBlank()) drawPixelCentered(canvas, fit(n, 31), 377, 2, orange)
        else drawPixelCentered(canvas, "Hermes is waiting for you", 377, 2, muted)
    }

    private fun drawPixelCenteredAt(canvas: Canvas, text: String, cx: Int, top: Int, scale: Int, color: Int) {
        val t = norm(text)
        val tw = PixelFont.lineWidth(t, scale)
        fill.color = color
        PixelFont.draw(canvas, t, cx - tw / 2, top, scale, fill)
    }

    private fun drawPairing(canvas: Canvas) {
        drawDot(canvas)
        drawPortrait(canvas, 136, 97, 192)
        drawPixelCentered(canvas, fit(pairHeadline, 32), 293, 2, orange)
        if (pairCommand.isNotBlank()) {
            drawPixelCentered(canvas, "On the Hermes host, run:", 311, 2, muted)
            val cmdLines = PixelFont.wrap(norm(pairCommand), 28)
            if (cmdLines.isNotEmpty()) drawPixelCentered(canvas, fit(cmdLines[0], 33), 329, 2, muted)
            if (cmdLines.size > 1) drawPixelCentered(canvas, fit(cmdLines[1], 33), 347, 2, muted)
        } else if (pairLine.isNotBlank()) {
            val msg = PixelFont.wrap(norm(pairLine), 28)
            if (msg.isNotEmpty()) drawPixelCentered(canvas, fit(msg[0], 31), 311, 2, muted)
            if (msg.size > 1) drawPixelCentered(canvas, fit(msg[1], 31), 329, 2, muted)
            if (msg.size > 2) drawPixelCentered(canvas, fit(msg[2], 31), 347, 2, muted)
        }
        val n = notice
        if (!n.isNullOrBlank()) drawPixelCentered(canvas, fit(n, 31), 377, 2, orange)
        else drawPixelCentered(canvas, fit(pairWaiting, 31), 377, 2, muted)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val s = min(width / 466f, height / 466f)
        val ox = (width - 466f * s) / 2f
        val oy = (height - 466f * s) / 2f
        val x = (event.x - ox) / s
        val y = (event.y - oy) / s

        if (mode == Mode.PAIRING) return true

        if (mode == Mode.PROMPT) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = x; downY = y; promptSwiped = false; tracking = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(x - downX, y - downY) > 26f * density) promptSwiped = true
                }
                MotionEvent.ACTION_UP -> {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    val swipe = promptSwiped
                    promptSwiped = false; tracking = false
                    listener?.onPromptAnswer(!swipe)
                }
                MotionEvent.ACTION_CANCEL -> {
                    promptSwiped = false; tracking = false
                }
            }
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x; downY = y
                tracking = true
                holdStarted = false
                scrolling = false
                moved = false
                cancelled = false
                dragStartScroll = replyScrollLine
                handler.removeCallbacks(holdRunnable)
                handler.postDelayed(holdRunnable, holdDelayMs)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return true
                val dx = x - downX
                val dy = y - downY
                val dist = hypot(dx, dy)
                if (!holdStarted && !cancelled) {
                    if (mode == Mode.REPLY && dist > touchSlop) {
                        handler.removeCallbacks(holdRunnable)
                        scrolling = true
                        replyScrollLine = (dragStartScroll - dy / linePixels)
                            .coerceIn(0f, replyMaxScroll.toFloat())
                        invalidate()
                    } else if (mode == Mode.THINKING && dy > 30f * density && abs(dy) > abs(dx)) {
                        handler.removeCallbacks(holdRunnable)
                        cancelled = true
                        listener?.onStopTurn()
                    } else if (dist > touchSlop) {
                        handler.removeCallbacks(holdRunnable)
                        moved = true
                    }
                } else if (holdStarted) {
                    if (dy > swipeCancel) {
                        handler.removeCallbacks(holdRunnable)
                        holdStarted = false
                        cancelled = true
                        listener?.onTalkCancel()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(holdRunnable)
                if (holdStarted) {
                    holdStarted = false
                    if (event.actionMasked == MotionEvent.ACTION_UP) listener?.onTalkEnd()
                    else listener?.onTalkCancel()
                } else if (event.actionMasked == MotionEvent.ACTION_UP && mode == Mode.READY && moved && !scrolling && !cancelled) {
                    val dy = y - downY
                    val dx = x - downX
                    if (dy > 30f * density && abs(dy) > abs(dx)) listener?.onOpenSettings()
                    else listener?.onTap()
                } else if (event.actionMasked == MotionEvent.ACTION_UP && !scrolling && !moved && !cancelled) {
                    listener?.onTap()
                }
                tracking = false
                scrolling = false
                moved = false
                cancelled = false
            }
        }
        return true
    }
}
