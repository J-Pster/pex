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
        private const val INK_DARK = 0xF214171B.toInt()
        private const val INK_ELEVATED = 0xF21E2228.toInt()
        private const val BORDER_RING = 0x33FFFFFF
        private const val FG_PRIMARY = 0xFFF5F6F7.toInt()
        private const val FG_MUTED = 0xB3AEB3BC.toInt()
        private const val DOT_GRID_REST = 0x29FFFFFF
        private const val DOT_GLOW_COLOR = 0x4DF5F6F7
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
    private val recordingScope = DotScopeField(columns = 27, rows = 7)
    private val processingScope = DotScopeField(columns = 13, rows = 5)
    private var lastFrameNanos = 0L
    private var animationRunning = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val dt = if (lastFrameNanos == 0L) 1f / 60f else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            lastFrameNanos = frameTimeNanos
            tickDotScope(dt)
            invalidate()
            if (phase != SpeechPhase.Idle) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                animationRunning = false
                lastFrameNanos = 0L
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
    private val dotRestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DOT_GRID_REST }
    private val dotGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DOT_GLOW_COLOR }
    private val dotCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FG_PRIMARY }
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
            lastFrameNanos = 0L
            startAnimationLoopIfNeeded()
        } else {
            stopAnimationLoop()
            targetAudioLevel = 0f
            elapsedSeconds = 0
            recordingScope.reset()
            processingScope.reset()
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

    private fun tickDotScope(dtSeconds: Float) {
        when (phase) {
            SpeechPhase.Listening -> recordingScope.step(dtSeconds, targetAudioLevel, DotScopeField.Mode.Recording)
            SpeechPhase.Opening -> recordingScope.step(dtSeconds, 0.12f, DotScopeField.Mode.Processing)
            SpeechPhase.Transcribing -> processingScope.step(dtSeconds, 0f, DotScopeField.Mode.Processing)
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

        // Center Dot Scope matrix capsule (ported from Hex Desktop's Dot Scope)
        val pillLeft = cancelCx + btnR + gap
        val pillRight = confirmCx - btnR - gap
        val pillTop = rowCenterY - btnR
        val pillBottom = rowCenterY + btnR
        rect.set(pillLeft, pillTop, pillRight, pillBottom)
        canvas.drawRoundRect(rect, btnR, btnR, fillPaint)
        canvas.drawRoundRect(rect, btnR, btnR, borderPaint)

        drawDotScope(canvas, recordingScope, pillLeft + dp(12f), pillRight - dp(12f), rowCenterY, btnSize * 0.62f)
    }

    /**
     * Compact single-row Transcribing pill with Hex Desktop's Flow shimmer Dot Scope:
     *   [ ••••••  Transcribing…  (✕) ]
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
        // Compact Dot Scope with left-to-right Flow shimmer on the left
        drawDotScope(canvas, processingScope, dp(13f), dp(58f), cy, h * 0.50f)

        // Crisp status text
        val textBaseline = cy - (statusTextPaint.descent() + statusTextPaint.ascent()) / 2f
        canvas.drawText("Transcribing…", dp(66f), textBaseline, statusTextPaint)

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

    private fun drawDotScope(
        canvas: Canvas,
        scope: DotScopeField,
        leftX: Float,
        rightX: Float,
        cy: Float,
        boxH: Float
    ) {
        val availW = (rightX - leftX).coerceAtLeast(dp(20f))
        val cols = scope.columns
        val rows = scope.rows
        val pitchX = if (cols > 1) availW / (cols - 1) else availW
        val pitchY = if (rows > 1) boxH / (rows - 1) else boxH
        val baseRadius = (min(pitchX, pitchY) * 0.30f).coerceIn(dp(0.95f), dp(1.65f))
        val topY = cy - boxH / 2f

        for (r in 0 until rows) {
            val y = topY + r * pitchY
            for (c in 0 until cols) {
                val x = leftX + c * pitchX
                val idx = r * cols + c
                val b = scope.brightness[idx]
                val fresh = scope.freshness[idx]

                // Resting dim grid dot
                canvas.drawCircle(x, y, baseRadius * 0.85f, dotRestPaint)

                if (b > 0.04f) {
                    // Phosphor halo for active trace dots
                    if (b > 0.22f) {
                        dotGlowPaint.alpha = (b * 95f).toInt().coerceIn(0, 110)
                        canvas.drawCircle(x, y, baseRadius * (1.75f + 0.55f * fresh), dotGlowPaint)
                    }
                    // Crisp luminous dot core
                    dotCorePaint.alpha = (40 + b * 215f).toInt().coerceIn(0, 255)
                    canvas.drawCircle(x, y, baseRadius * (0.95f + 0.42f * fresh), dotCorePaint)
                }
            }
        }
    }
}
