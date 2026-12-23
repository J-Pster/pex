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
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Floating dictation bubble, slim edge-shrunk handle, and expanded recording pill
 * matching Hex's monochrome visual language with OpenWisp-inspired polish. */
internal class BubbleView(context: Context) : View(context) {

    companion object {
        private val BAR_WEIGHTS = floatArrayOf(0.42f, 0.72f, 1.0f, 1.0f, 0.72f, 0.42f)
        private const val LEVEL_SMOOTHING = 0.32f
        private const val INK_DARK = 0xFF191C20.toInt()
        private const val INK_TRANSCRIBING = 0xFF282D34.toInt()
        private const val BORDER_LIGHT = 0x44FFFFFF
        private const val FG_LIGHT = 0xFFF5F6F7.toInt()
        private const val FG_MUTED = 0xB3F5F6F7.toInt()
        private const val CANCEL_RED = 0xFFD94B4B.toInt()
        private const val CONFIRM_GREEN = 0xFF2E9E5B.toInt()
    }

    private var phase = SpeechPhase.Idle
    private var shrunk = false
    private var anchoredRight = true
    private var elapsedSeconds = 0
    private var targetAudioLevel = 0f
    private var displayedAudioLevel = 0f
    private var pulsePhase = 0f
    private var animationRunning = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            displayedAudioLevel += (targetAudioLevel - displayedAudioLevel) * LEVEL_SMOOTHING
            pulsePhase = (pulsePhase + 0.12f) % (2f * PI.toFloat())
            invalidate()
            if (phase != SpeechPhase.Idle) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                animationRunning = false
            }
        }
    }

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK_DARK }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = BORDER_LIGHT
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * resources.displayMetrics.density
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = FG_LIGHT
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FG_LIGHT }
    private val cancelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CANCEL_RED }
    private val confirmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CONFIRM_GREEN }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val timerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = FG_MUTED
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
    }
    private val bounds = RectF()
    private val hexPath = Path()
    private val checkPath = Path()

    fun setPhase(newPhase: SpeechPhase) {
        if (phase == newPhase) return
        phase = newPhase
        backgroundPaint.color = if (newPhase == SpeechPhase.Transcribing) INK_TRANSCRIBING else INK_DARK
        if (newPhase != SpeechPhase.Idle) {
            shrunk = false
            startAnimationLoopIfNeeded()
        } else {
            stopAnimationLoop()
            targetAudioLevel = 0f
            displayedAudioLevel = 0f
            elapsedSeconds = 0
        }
        invalidate()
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

    fun hitTestZone(x: Float): BubbleZone = BubbleGeometry.hitTestZone(x, width)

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
        val inset = borderPaint.strokeWidth / 2f
        bounds.set(inset, inset, width - inset, height - inset)
        when (phase) {
            SpeechPhase.Idle -> if (shrunk) drawShrunkHandle(canvas) else drawIdle(canvas)
            SpeechPhase.Opening -> drawPill(canvas, listening = false, transcribing = false)
            SpeechPhase.Listening -> drawPill(canvas, listening = true, transcribing = false)
            SpeechPhase.Transcribing -> drawPill(canvas, listening = false, transcribing = true)
        }
    }

    private fun drawShrunkHandle(canvas: Canvas) {
        val r = width / 2f
        canvas.drawRoundRect(bounds, r, r, backgroundPaint)
        canvas.drawRoundRect(bounds, r, r, borderPaint)

        // Subtle vertical grip bar inside the docked edge handle
        val barW = (width * 0.16f).coerceAtLeast(2.5f)
        val barH = height * 0.36f
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawRoundRect(
            RectF(cx - barW / 2f, cy - barH / 2f, cx + barW / 2f, cy + barH / 2f),
            barW / 2f,
            barW / 2f,
            barPaint
        )
    }

    private fun drawIdle(canvas: Canvas) {
        val radius = width * 0.30f
        canvas.drawRoundRect(bounds, radius, radius, backgroundPaint)
        canvas.drawRoundRect(bounds, radius, radius, borderPaint)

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

    private fun drawPill(canvas: Canvas, listening: Boolean, transcribing: Boolean) {
        val radius = height / 2f
        canvas.drawRoundRect(bounds, radius, radius, backgroundPaint)
        canvas.drawRoundRect(bounds, radius, radius, borderPaint)

        drawCancelButton(canvas)
        drawWaveform(canvas, listening, transcribing)
        if (!transcribing) drawConfirmButton(canvas) else drawSpinnerDots(canvas)
    }

    private fun drawCancelButton(canvas: Canvas) {
        val cx = width / 6f
        val cy = height / 2f
        val radius = height * 0.31f
        canvas.drawCircle(cx, cy, radius, cancelPaint)
        iconPaint.strokeWidth = radius * 0.20f
        val offset = radius * 0.42f
        canvas.drawLine(cx - offset, cy - offset, cx + offset, cy + offset, iconPaint)
        canvas.drawLine(cx - offset, cy + offset, cx + offset, cy - offset, iconPaint)
    }

    private fun drawConfirmButton(canvas: Canvas) {
        val cx = width * 5f / 6f
        val cy = height / 2f
        val radius = height * 0.31f
        canvas.drawCircle(cx, cy, radius, confirmPaint)
        iconPaint.strokeWidth = radius * 0.20f
        checkPath.reset()
        checkPath.moveTo(cx - radius * 0.46f, cy)
        checkPath.lineTo(cx - radius * 0.10f, cy + radius * 0.36f)
        checkPath.lineTo(cx + radius * 0.48f, cy - radius * 0.34f)
        canvas.drawPath(checkPath, iconPaint)
    }

    private fun drawSpinnerDots(canvas: Canvas) {
        val cx = width * 5f / 6f
        val cy = height / 2f
        val dotR = height * 0.065f
        val spread = height * 0.18f
        for (i in -1..1) {
            val alpha = ((sin(pulsePhase + i * 1.1f) * 0.4f + 0.6f) * 255).toInt().coerceIn(80, 255)
            barPaint.alpha = alpha
            canvas.drawCircle(cx + i * spread, cy, dotR, barPaint)
        }
        barPaint.alpha = 255
    }

    private fun drawWaveform(canvas: Canvas, listening: Boolean, transcribing: Boolean) {
        val zoneLeft = width / 3f
        val zoneWidth = width / 3f
        val showTimer = listening && elapsedSeconds >= 1
        val waveCenterY = if (showTimer) height * 0.38f else height / 2f
        val maxBarHeight = if (showTimer) height * 0.44f else height * 0.64f
        val minBarHeight = height * 0.14f

        val gap = zoneWidth / (BAR_WEIGHTS.size * 2f)
        val barWidth = gap
        val level = if (listening) (sqrt(displayedAudioLevel) * 2.4f).coerceIn(0.18f, 1f) else 0.35f

        for (i in BAR_WEIGHTS.indices) {
            val dynamicScale = when {
                listening -> level * BAR_WEIGHTS[i]
                transcribing -> (0.28f + 0.25f * ((sin(pulsePhase + i * 0.7f) + 1f) / 2f)) * BAR_WEIGHTS[i]
                else -> (0.20f + 0.18f * ((sin(pulsePhase + i * 0.6f) + 1f) / 2f)) * BAR_WEIGHTS[i]
            }
            val barHeight = max(minBarHeight, maxBarHeight * dynamicScale)
            val x = zoneLeft + gap + i * (barWidth + gap)
            canvas.drawRoundRect(
                RectF(x, waveCenterY - barHeight / 2f, x + barWidth, waveCenterY + barHeight / 2f),
                barWidth / 2f,
                barWidth / 2f,
                barPaint
            )
        }

        if (showTimer) {
            timerPaint.textSize = height * 0.20f
            val label = String.format(Locale.US, "%d:%02d", elapsedSeconds / 60, elapsedSeconds % 60)
            canvas.drawText(label, width / 2f, height * 0.84f, timerPaint)
        }
    }
}
