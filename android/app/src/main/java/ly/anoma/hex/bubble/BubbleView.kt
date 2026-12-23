package ly.anoma.hex.bubble

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Choreographer
import android.view.View
import ly.anoma.hex.speech.SpeechPhase
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Dynamic-Island-inspired 3-piece floating dictation bar for Hex:
 * - Idle: matte obsidian squircle with crisp Hex mark (or slim edge handle when shrunk)
 * - Listening: floating meta chip [0:04 · GPU] above detached [ (✕)  [ 9-band waveform ]  (✓) ]
 * - Transcribing: compact pill [ |||||  Transcribing…  (✕) ] with traveling sine-wave bars */
internal class BubbleView(context: Context) : View(context) {

    companion object {
        private const val BAR_COUNT = 9
        private const val INK_DARK = 0xF214171B.toInt()
        private const val INK_ELEVATED = 0xF21E2228.toInt()
        private const val BORDER_RING = 0x33FFFFFF
        private const val FG_PRIMARY = 0xFFF5F6F7.toInt()
        private const val FG_MUTED = 0xB3AEB3BC.toInt()
        private const val CONFIRM_FILL = 0xFFF5F6F7.toInt()
        private const val CONFIRM_ICON = 0xFF14171B.toInt()
        private const val CANCEL_ICON = 0xFFE57373.toInt()
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private var phase = SpeechPhase.Idle
    private var shrunk = false
    private var anchoredRight = true
    private var elapsedSeconds = 0
    private var engineTag = "Local"
    private var targetAudioLevel = 0f
    private var wavePhase = 0f
    private val bars = FloatArray(BAR_COUNT) { 0.16f }
    private var animationRunning = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            tickWaveform()
            invalidate()
            if (phase != SpeechPhase.Idle) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                animationRunning = false
            }
        }
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK_DARK }
    private val elevatedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK_ELEVATED }
    private val confirmFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CONFIRM_FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = BORDER_RING
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = FG_PRIMARY
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FG_PRIMARY }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(2.0f)
    }
    private val metaTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = FG_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
        textSize = dp(11f)
    }
    private val statusTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = FG_PRIMARY
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = dp(12.5f)
    }

    private val rect = RectF()
    private val barRect = RectF()
    private val hexPath = Path()
    private val checkPath = Path()

    fun setPhase(newPhase: SpeechPhase) {
        if (phase == newPhase) return
        phase = newPhase
        if (newPhase != SpeechPhase.Idle) {
            shrunk = false
            startAnimationLoopIfNeeded()
        } else {
            stopAnimationLoop()
            targetAudioLevel = 0f
            elapsedSeconds = 0
            bars.fill(0.16f)
        }
        invalidate()
    }

    fun setEngineTag(tag: String) {
        if (engineTag == tag) return
        engineTag = tag
        if (phase != SpeechPhase.Idle) invalidate()
    }

    fun setShrunk(isShrunk: Boolean, isRightEdge: Boolean) {
        if (shrunk == isShrunk && anchoredRight == isRightEdge) return
        shrunk = isShrunk
        anchoredRight = isRightEdge
        invalidate()
    }

    fun setElapsedSeconds(sec: Int) {
        if (elapsedSeconds == sec) return
        elapsedSeconds = sec
        if (phase == SpeechPhase.Listening) invalidate()
    }

    fun setAudioLevel(level: Float) {
        targetAudioLevel = level.coerceIn(0f, 1f)
        if (phase == SpeechPhase.Listening) startAnimationLoopIfNeeded()
    }

    /** Hit-tests the detached 3-piece bar (or compact transcribing pill). */
    fun hitTestZone(x: Float): BubbleZone {
        if (width <= 0) return BubbleZone.WAVEFORM
        if (phase == SpeechPhase.Transcribing) {
            // Rightmost circular cancel button inside the compact transcribing pill
            return if (x >= width - dp(44f)) BubbleZone.CANCEL else BubbleZone.WAVEFORM
        }
        val btnZone = dp(52f)
        return when {
            x <= btnZone -> BubbleZone.CANCEL
            x >= width - btnZone -> BubbleZone.CONFIRM
            else -> BubbleZone.WAVEFORM
        }
    }

    private fun tickWaveform() {
        when (phase) {
            SpeechPhase.Listening -> {
                val clamped = (sqrt(targetAudioLevel) * 2.1f).coerceIn(0.08f, 1f)
                wavePhase += 0.30f
                val mid = (BAR_COUNT - 1) / 2f
                for (i in 0 until BAR_COUNT) {
                    val envelope = 1f - (abs(i - mid) / (mid + 0.9f)) * 0.55f
                    val ripple = (sin(wavePhase + i * 0.78f) * 0.5f + 0.5f)
                    val target = (0.14f + clamped * (0.38f + 0.62f * ripple) * envelope).coerceIn(0.14f, 0.95f)
                    bars[i] = bars[i] * 0.52f + target * 0.48f
                }
            }
            SpeechPhase.Opening, SpeechPhase.Transcribing -> {
                wavePhase += 0.22f
                for (i in 0 until BAR_COUNT) {
                    val w = (sin(wavePhase - i * 0.52f) * 0.5f + 0.5f)
                    bars[i] = 0.16f + 0.58f * w * w
                }
            }
            SpeechPhase.Idle -> Unit
        }
    }

    private fun startAnimationLoopIfNeeded() {
        if (!animationRunning && phase != SpeechPhase.Idle) {
            animationRunning = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun stopAnimationLoop() {
        if (animationRunning) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            animationRunning = false
        }
    }

    override fun onDetachedFromWindow() {
        stopAnimationLoop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        when (phase) {
            SpeechPhase.Idle -> if (shrunk) drawShrunkHandle(canvas) else drawIdle(canvas)
            SpeechPhase.Opening, SpeechPhase.Listening -> drawDetachedRecordingBar(canvas)
            SpeechPhase.Transcribing -> drawTranscribingPill(canvas)
        }
    }

    private fun drawShrunkHandle(canvas: Canvas) {
        val inset = borderPaint.strokeWidth / 2f
        rect.set(inset, inset, width - inset, height - inset)
        val r = width / 2f
        canvas.drawRoundRect(rect, r, r, fillPaint)
        canvas.drawRoundRect(rect, r, r, borderPaint)

        // Subtle 3-bar micro-mark (crisp, unobtrusive)
        val cx = width / 2f
        val cy = height / 2f
        val bw = dp(2f)
        val gap = dp(2.2f)
        val hs = floatArrayOf(height * 0.22f, height * 0.38f, height * 0.22f)
        for (i in 0 until 3) {
            val left = cx + (i - 1) * (bw + gap) - bw / 2f
            barRect.set(left, cy - hs[i] / 2f, left + bw, cy + hs[i] / 2f)
            canvas.drawRoundRect(barRect, bw / 2f, bw / 2f, barPaint)
        }
    }

    private fun drawIdle(canvas: Canvas) {
        val inset = borderPaint.strokeWidth / 2f
        rect.set(inset, inset, width - inset, height - inset)
        val radius = width * 0.30f
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        val cx = width / 2f
        val cy = height / 2f
        val r = width * 0.27f
        hexPath.reset()
        for (i in 0 until 6) {
            val angle = (PI / 3.0 * i - PI / 2.0)
            val px = cx + (r * cos(angle)).toFloat()
            val py = cy + (r * sin(angle)).toFloat()
            if (i == 0) hexPath.moveTo(px, py) else hexPath.lineTo(px, py)
        }
        hexPath.close()
        markPaint.strokeWidth = width * 0.08f
        canvas.drawPath(hexPath, markPaint)
    }

    /**
     * Detached 3-piece Dynamic-Island layout:
     *          [ 0:04 · GPU ]
     *    ( ✕ )   [ ||||||||| ]   ( ✓ )
     */
    private fun drawDetachedRecordingBar(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = borderPaint.strokeWidth

        // 1. Floating top meta chip ([0:04 · GPU] or [Listening · GPU])
        val timeLabel = if (elapsedSeconds >= 1) {
            String.format(Locale.US, "%d:%02d", elapsedSeconds / 60, elapsedSeconds % 60)
        } else {
            "0:00"
        }
        val metaLabel = "$timeLabel · $engineTag"
        val chipTextW = metaTextPaint.measureText(metaLabel)
        val chipW = chipTextW + dp(18f)
        val chipH = dp(22f)
        val chipLeft = (w - chipW) / 2f
        rect.set(chipLeft, inset, chipLeft + chipW, inset + chipH)
        canvas.drawRoundRect(rect, chipH / 2f, chipH / 2f, elevatedFillPaint)
        canvas.drawRoundRect(rect, chipH / 2f, chipH / 2f, borderPaint)
        val chipBaseline = rect.centerY() - (metaTextPaint.descent() + metaTextPaint.ascent()) / 2f
        canvas.drawText(metaLabel, rect.centerX(), chipBaseline, metaTextPaint)

        // 2. Main 3-piece row below the meta chip
        val rowTop = chipH + dp(7f)
        val rowH = (h - rowTop - inset).coerceAtLeast(dp(42f))
        val btnSize = min(rowH, dp(44f))
        val btnR = btnSize / 2f
        val rowCenterY = rowTop + rowH / 2f
        val gap = dp(8f)

        // Left detached Cancel circle (dark matte with soft coral ✕)
        val cancelCx = inset + btnR
        canvas.drawCircle(cancelCx, rowCenterY, btnR - inset / 2f, elevatedFillPaint)
        canvas.drawCircle(cancelCx, rowCenterY, btnR - inset / 2f, borderPaint)
        iconPaint.color = CANCEL_ICON
        iconPaint.strokeWidth = dp(2.0f)
        val crossS = btnR * 0.34f
        canvas.drawLine(cancelCx - crossS, rowCenterY - crossS, cancelCx + crossS, rowCenterY + crossS, iconPaint)
        canvas.drawLine(cancelCx + crossS, rowCenterY - crossS, cancelCx - crossS, rowCenterY + crossS, iconPaint)

        // Right detached Confirm circle (crisp inverted white circle with dark ✓)
        val confirmCx = w - inset - btnR
        canvas.drawCircle(confirmCx, rowCenterY, btnR - inset / 2f, confirmFillPaint)
        iconPaint.color = CONFIRM_ICON
        iconPaint.strokeWidth = dp(2.2f)
        val cs = btnR * 0.34f
        checkPath.reset()
        checkPath.moveTo(confirmCx - cs * 1.05f, rowCenterY + cs * 0.05f)
        checkPath.lineTo(confirmCx - cs * 0.22f, rowCenterY + cs * 0.88f)
        checkPath.lineTo(confirmCx + cs * 1.15f, rowCenterY - cs * 0.78f)
        canvas.drawPath(checkPath, iconPaint)

        // Center 9-band Dynamic-Island waveform capsule
        val pillLeft = cancelCx + btnR + gap
        val pillRight = confirmCx - btnR - gap
        val pillTop = rowCenterY - btnR
        val pillBottom = rowCenterY + btnR
        rect.set(pillLeft, pillTop, pillRight, pillBottom)
        canvas.drawRoundRect(rect, btnR, btnR, fillPaint)
        canvas.drawRoundRect(rect, btnR, btnR, borderPaint)

        drawWaveformBars(canvas, pillLeft + dp(14f), pillRight - dp(14f), rowCenterY, btnSize * 0.56f)
    }

    /**
     * Compact single-row Transcribing pill:
     *   [ |||||  Transcribing…  (✕) ]
     */
    private fun drawTranscribingPill(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = borderPaint.strokeWidth
        rect.set(inset, inset, w - inset, h - inset)
        val r = rect.height() / 2f
        canvas.drawRoundRect(rect, r, r, fillPaint)
        canvas.drawRoundRect(rect, r, r, borderPaint)

        val cy = h / 2f
        // Mini 5-bar traveling wave on the left
        drawWaveformBars(canvas, dp(14f), dp(54f), cy, h * 0.44f, count = 5)

        // Crisp status text
        val textBaseline = cy - (statusTextPaint.descent() + statusTextPaint.ascent()) / 2f
        canvas.drawText("Transcribing…", dp(64f), textBaseline, statusTextPaint)

        // Compact circular Cancel button on the right
        val btnR = dp(13f)
        val btnCx = w - dp(10f) - btnR
        canvas.drawCircle(btnCx, cy, btnR, elevatedFillPaint)
        canvas.drawCircle(btnCx, cy, btnR, borderPaint)
        iconPaint.color = FG_MUTED
        iconPaint.strokeWidth = dp(1.7f)
        val s = btnR * 0.36f
        canvas.drawLine(btnCx - s, cy - s, btnCx + s, cy + s, iconPaint)
        canvas.drawLine(btnCx + s, cy - s, btnCx - s, cy + s, iconPaint)
    }

    private fun drawWaveformBars(canvas: Canvas, leftX: Float, rightX: Float, cy: Float, maxH: Float, count: Int = BAR_COUNT) {
        val availW = (rightX - leftX).coerceAtLeast(dp(16f))
        val bw = (availW / (count * 2.0f)).coerceIn(dp(2.2f), dp(3.4f))
        val gap = if (count > 1) (availW - bw * count) / (count - 1) else 0f
        for (i in 0 until count) {
            val bh = (maxH * bars[i]).coerceAtLeast(bw)
            val x = leftX + i * (bw + gap)
            barRect.set(x, cy - bh / 2f, x + bw, cy + bh / 2f)
            canvas.drawRoundRect(barRect, bw / 2f, bw / 2f, barPaint)
        }
    }
}
