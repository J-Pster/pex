package ly.anoma.hex.bubble

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import ly.anoma.hex.MainActivity
import ly.anoma.hex.R
import ly.anoma.hex.keyboard.hexClip
import ly.anoma.hex.keyboard.speechNote
import ly.anoma.hex.speech.DictationPlace
import ly.anoma.hex.speech.LocalSpeech
import ly.anoma.hex.speech.MicCapture
import ly.anoma.hex.speech.SpeechModel
import ly.anoma.hex.speech.SpeechPhase
import ly.anoma.hex.speech.SpeechPreferences
import kotlin.math.abs

/** Floating dictation bubble overlay powered by Hex's speech engine (Desktop Tailscale GPU
 * or local Whisper), incorporating OpenWisp-inspired polish: live scale/opacity customization,
 * idle auto-shrink to an edge handle, text-field-only visibility, smooth animated edge snap,
 * haptics, and live elapsed timer. */
class BubbleAccessibilityService : AccessibilityService() {

    companion object {
        private const val BASE_BUBBLE_DP = 50
        private const val SHRUNK_WIDTH_DP = 22
        private const val SHRUNK_HEIGHT_DP = 46
        private const val PILL_WIDTH_DP = 240
        private const val PILL_HEIGHT_DP = 76
        private const val TRANSCRIBING_WIDTH_DP = 204
        private const val TRANSCRIBING_HEIGHT_DP = 46
        private const val EDGE_PADDING_DP = 12
        private const val DRAG_THRESHOLD_DP = 8
        private const val HOLD_THRESHOLD_MS = 350L
        private const val IDLE_SHRINK_DELAY_MS = 6_000L
        private const val SNAP_ANIM_MS = 220L
        private const val DEFAULT_Y_FRACTION = 0.35f
    }

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: BubbleView
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var capture: MicCapture
    private val speech by lazy { SpeechPreferences(applicationContext) }
    private val bubblePrefs by lazy { BubblePreferences(applicationContext) }

    private var compactSizePx = 0
    private var shrunkWidthPx = 0
    private var shrunkHeightPx = 0
    private var expandedWidthPx = 0
    private var expandedHeightPx = 0
    private var transcribingWidthPx = 0
    private var transcribingHeightPx = 0
    private var edgePaddingPx = 0
    private var dragThresholdPx = 0

    private var phase = SpeechPhase.Idle
    private var isShrunk = false
    private var editableFocused = false
    private var overlayAdded = false
    private var listeningStartUptimeMs = 0L
    private var lastFocusedEditableNode: AccessibilityNodeInfo? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var holdRunnable: Runnable? = null
    private var shrinkRunnable: Runnable? = null
    private var timerRunnable: Runnable? = null
    private var snapAnimator: ValueAnimator? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "bubble_x" || key == "bubble_y") return@OnSharedPreferenceChangeListener
        mainHandler.post { applyPreferencesLive() }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        getSharedPreferences(BubblePreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(prefsListener)
        capture = MicCapture(
            context = applicationContext,
            recognizer = LocalSpeech(applicationContext),
            place = DictationPlace.Bubble,
            update = ::onSpeechUpdate,
            meter = { level -> if (::bubbleView.isInitialized) bubbleView.setAudioLevel(level) },
            insert = { text, _, _, _ -> deliverTranscript(text) }
        )
        setupBubble()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val source = event.source
                if (source != null && isEditableCandidate(source)) {
                    replaceTrackedNode(source)
                    editableFocused = true
                } else if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
                    editableFocused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                        ?.let(::isEditableCandidate) == true
                }
                updateVisibility()
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                editableFocused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?.let(::isEditableCandidate) == true
                updateVisibility()
            }
        }
    }

    override fun onInterrupt() {
        if (::capture.isInitialized) capture.cancel()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) SpeechModel.releaseSoon()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!overlayAdded) return
        snapAnimator?.cancel()
        recomputeDimensions()
        if (phase == SpeechPhase.Idle) {
            applyIdleGeometry()
            return
        }
        val metrics = resources.displayMetrics
        layoutParams.width = expandedWidthPx
        layoutParams.height = expandedHeightPx
        layoutParams.x = BubbleGeometry.snapToNearestEdge(layoutParams.x, layoutParams.width, metrics.widthPixels, edgePaddingPx)
        layoutParams.y = BubbleGeometry.clampY(layoutParams.y, layoutParams.height, metrics.heightPixels, edgePaddingPx)
        safeUpdateLayout()
    }

    private fun recomputeDimensions() {
        val density = resources.displayMetrics.density
        val scale = bubblePrefs.scale
        compactSizePx = (BASE_BUBBLE_DP * density * scale).toInt().coerceAtLeast((34 * density).toInt())
        shrunkWidthPx = (SHRUNK_WIDTH_DP * density * scale).toInt().coerceAtLeast((18 * density).toInt())
        shrunkHeightPx = (SHRUNK_HEIGHT_DP * density * scale).toInt().coerceAtLeast((36 * density).toInt())
        expandedWidthPx = (PILL_WIDTH_DP * density).toInt()
        expandedHeightPx = (PILL_HEIGHT_DP * density).toInt()
        transcribingWidthPx = (TRANSCRIBING_WIDTH_DP * density).toInt()
        transcribingHeightPx = (TRANSCRIBING_HEIGHT_DP * density).toInt()
        edgePaddingPx = (EDGE_PADDING_DP * density).toInt()
        dragThresholdPx = (DRAG_THRESHOLD_DP * density).toInt()
    }

    private fun setupBubble() {
        recomputeDimensions()
        bubbleView = BubbleView(this)
        val metrics = resources.displayMetrics
        val defaultX = metrics.widthPixels - compactSizePx - edgePaddingPx
        val defaultY = (metrics.heightPixels * DEFAULT_Y_FRACTION).toInt()
        val startX = BubbleGeometry.snapToNearestEdge(
            bubblePrefs.savedX.takeIf { it >= 0 } ?: defaultX,
            compactSizePx,
            metrics.widthPixels,
            edgePaddingPx
        )
        val startY = BubbleGeometry.clampY(
            bubblePrefs.savedY.takeIf { it >= 0 } ?: defaultY,
            compactSizePx,
            metrics.heightPixels,
            edgePaddingPx
        )

        layoutParams = WindowManager.LayoutParams(
            compactSizePx,
            compactSizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        attachTouchHandler()
        try {
            windowManager.addView(bubbleView, layoutParams)
            overlayAdded = true
            applyPreferencesLive()
            scheduleIdleShrink()
        } catch (_: Exception) {
            overlayAdded = false
        }
    }

    private fun applyPreferencesLive() {
        if (!overlayAdded || !::bubbleView.isInitialized) return
        recomputeDimensions()
        if (phase == SpeechPhase.Idle) {
            if (!bubblePrefs.autoShrink && isShrunk) {
                isShrunk = false
            }
            applyIdleGeometry()
            if (bubblePrefs.autoShrink && !isShrunk) scheduleIdleShrink() else cancelIdleShrink()
        } else {
            bubbleView.alpha = 1f
        }
        updateVisibility()
    }

    private fun updateVisibility() {
        if (!overlayAdded || !::bubbleView.isInitialized) return
        val wasVisible = bubbleView.visibility == View.VISIBLE
        val visible = when {
            bubblePrefs.paused && phase == SpeechPhase.Idle -> false
            phase != SpeechPhase.Idle -> true
            !bubblePrefs.showOnlyInTextFields -> true
            else -> editableFocused
        }
        bubbleView.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) {
            cancelIdleShrink()
        } else if (!wasVisible && phase == SpeechPhase.Idle) {
            isShrunk = false
            applyIdleGeometry()
            scheduleIdleShrink()
        }
    }

    private fun applyIdleGeometry() {
        if (!overlayAdded) return
        snapAnimator?.cancel()
        val metrics = resources.displayMetrics
        val anchoredRight = (layoutParams.x + layoutParams.width / 2) >= metrics.widthPixels / 2
        val targetW = if (isShrunk) shrunkWidthPx else compactSizePx
        val targetH = if (isShrunk) shrunkHeightPx else compactSizePx
        val targetPad = if (isShrunk) 0 else edgePaddingPx
        layoutParams.width = targetW
        layoutParams.height = targetH
        layoutParams.x = if (anchoredRight) (metrics.widthPixels - targetW - targetPad).coerceAtLeast(0) else targetPad
        layoutParams.y = BubbleGeometry.clampY(layoutParams.y, targetH, metrics.heightPixels, edgePaddingPx)
        bubbleView.setShrunk(isShrunk, anchoredRight)
        bubbleView.alpha = if (isShrunk) (bubblePrefs.opacity * 0.72f).coerceIn(0.32f, 0.90f) else bubblePrefs.opacity
        safeUpdateLayout()
    }

    private fun wakeFromShrink() {
        cancelIdleShrink()
        if (isShrunk) {
            isShrunk = false
            if (phase == SpeechPhase.Idle) applyIdleGeometry()
        }
    }

    private fun scheduleIdleShrink() {
        cancelIdleShrink()
        if (!bubblePrefs.autoShrink || phase != SpeechPhase.Idle || !::bubbleView.isInitialized || bubbleView.visibility != View.VISIBLE) return
        val r = Runnable {
            if (phase == SpeechPhase.Idle && bubblePrefs.autoShrink && overlayAdded && bubbleView.visibility == View.VISIBLE) {
                isShrunk = true
                applyIdleGeometry()
            }
        }
        shrinkRunnable = r
        mainHandler.postDelayed(r, IDLE_SHRINK_DELAY_MS)
    }

    private fun cancelIdleShrink() {
        shrinkRunnable?.let { mainHandler.removeCallbacks(it) }
        shrinkRunnable = null
    }

    private fun attachTouchHandler() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false
        var holdTriggered = false
        var wokeOnDown = false

        bubbleView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    wokeOnDown = isShrunk
                    wakeFromShrink()
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    holdTriggered = false

                    if (phase == SpeechPhase.Idle) {
                        val runnable = Runnable {
                            if (!isDragging && phase == SpeechPhase.Idle) {
                                holdTriggered = true
                                haptic(strong = true)
                                startDictation()
                            }
                        }
                        holdRunnable = runnable
                        mainHandler.postDelayed(runnable, HOLD_THRESHOLD_MS)
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (!isDragging && (abs(dx) > dragThresholdPx || abs(dy) > dragThresholdPx)) {
                        isDragging = true
                        cancelPendingHold()
                    }
                    if (isDragging && phase == SpeechPhase.Idle) {
                        val metrics = resources.displayMetrics
                        layoutParams.x = (initialX + dx.toInt()).coerceIn(0, (metrics.widthPixels - compactSizePx).coerceAtLeast(0))
                        layoutParams.y = BubbleGeometry.clampY(initialY + dy.toInt(), compactSizePx, metrics.heightPixels, edgePaddingPx)
                        safeUpdateLayout()
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    cancelPendingHold()
                    when {
                        isDragging && phase == SpeechPhase.Idle -> {
                            animateSnapToNearestEdge()
                        }
                        holdTriggered -> {
                            if (phase == SpeechPhase.Opening || phase == SpeechPhase.Listening) {
                                haptic(strong = false)
                                capture.finish()
                            }
                        }
                        wokeOnDown && phase == SpeechPhase.Idle -> {
                            // First tap on a shrunk edge handle wakes it cleanly; a second tap starts dictation.
                            scheduleIdleShrink()
                        }
                        else -> handleTap(event.x)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    cancelPendingHold()
                    if (phase == SpeechPhase.Idle) scheduleIdleShrink()
                    true
                }

                else -> false
            }
        }
    }

    private fun animateSnapToNearestEdge() {
        val metrics = resources.displayMetrics
        val targetX = BubbleGeometry.snapToNearestEdge(layoutParams.x, compactSizePx, metrics.widthPixels, edgePaddingPx)
        val startX = layoutParams.x
        bubblePrefs.savedX = targetX
        bubblePrefs.savedY = layoutParams.y
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = SNAP_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                layoutParams.x = anim.animatedValue as Int
                safeUpdateLayout()
            }
            start()
        }
        scheduleIdleShrink()
    }

    private fun cancelPendingHold() {
        holdRunnable?.let { mainHandler.removeCallbacks(it) }
        holdRunnable = null
    }

    private fun handleTap(touchX: Float) {
        when (phase) {
            SpeechPhase.Idle -> {
                haptic(strong = false)
                startDictation()
            }
            SpeechPhase.Opening, SpeechPhase.Listening -> {
                when (bubbleView.hitTestZone(touchX)) {
                    BubbleZone.CONFIRM, BubbleZone.WAVEFORM -> {
                        haptic(strong = false)
                        capture.finish()
                    }
                    BubbleZone.CANCEL -> {
                        haptic(strong = false)
                        capture.cancelLatest()
                    }
                }
            }
            SpeechPhase.Transcribing -> {
                if (bubbleView.hitTestZone(touchX) == BubbleZone.CANCEL) {
                    haptic(strong = false)
                    capture.cancelLatest()
                }
            }
        }
    }

    private fun startDictation() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, getString(R.string.bubble_needs_microphone), Toast.LENGTH_SHORT).show()
            val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            return
        }
        if (capture.canStart) {
            val opts = speech.options(null)
            if (::bubbleView.isInitialized) {
                val tag = if (opts.remoteBridgeEnabled && opts.remoteBridgeUrl.isNotBlank()) "GPU" else "Local"
                bubbleView.setEngineTag(tag)
            }
            capture.start(opts)
        }
    }

    private fun onSpeechUpdate(next: SpeechPhase, reason: String?) {
        val wasIdle = phase == SpeechPhase.Idle
        phase = next
        if (::bubbleView.isInitialized) {
            bubbleView.setPhase(next)
        }
        if (next == SpeechPhase.Listening) {
            startElapsedTimer()
        } else {
            stopElapsedTimer()
        }
        updateWindowForPhase(wasIdle, next)
        updateVisibility()
        if (next == SpeechPhase.Idle) scheduleIdleShrink() else cancelIdleShrink()
        val note = speechNote(reason)
        if (!note.isNullOrBlank()) {
            Toast.makeText(this, note, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startElapsedTimer() {
        stopElapsedTimer()
        listeningStartUptimeMs = SystemClock.uptimeMillis()
        val r = object : Runnable {
            override fun run() {
                if (phase != SpeechPhase.Listening) return
                val sec = ((SystemClock.uptimeMillis() - listeningStartUptimeMs) / 1000L).toInt()
                if (::bubbleView.isInitialized) bubbleView.setElapsedSeconds(sec)
                mainHandler.postDelayed(this, 250L)
            }
        }
        timerRunnable = r
        mainHandler.postDelayed(r, 250L)
    }

    private fun stopElapsedTimer() {
        timerRunnable?.let { mainHandler.removeCallbacks(it) }
        timerRunnable = null
    }

    private fun updateWindowForPhase(wasIdle: Boolean, next: SpeechPhase) {
        if (!overlayAdded) return
        val metrics = resources.displayMetrics
        val shouldKeepScreenOn = next != SpeechPhase.Idle
        if (shouldKeepScreenOn) {
            layoutParams.flags = layoutParams.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            layoutParams.flags = layoutParams.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }

        if (next == SpeechPhase.Opening || next == SpeechPhase.Listening) {
            isShrunk = false
            bubbleView.alpha = 1f
            layoutParams.x = ((metrics.widthPixels - expandedWidthPx) / 2).coerceAtLeast(edgePaddingPx)
            layoutParams.width = expandedWidthPx
            layoutParams.height = expandedHeightPx
            layoutParams.y = BubbleGeometry.clampY(layoutParams.y, expandedHeightPx, metrics.heightPixels, edgePaddingPx)
            safeUpdateLayout()
        } else if (next == SpeechPhase.Transcribing) {
            isShrunk = false
            bubbleView.alpha = 1f
            layoutParams.x = ((metrics.widthPixels - transcribingWidthPx) / 2).coerceAtLeast(edgePaddingPx)
            layoutParams.width = transcribingWidthPx
            layoutParams.height = transcribingHeightPx
            layoutParams.y = BubbleGeometry.clampY(layoutParams.y, transcribingHeightPx, metrics.heightPixels, edgePaddingPx)
            safeUpdateLayout()
        } else if (!wasIdle && next == SpeechPhase.Idle) {
            val savedX = bubblePrefs.savedX
            if (savedX >= 0) layoutParams.x = savedX
            applyIdleGeometry()
        } else {
            safeUpdateLayout()
        }
    }

    private fun deliverTranscript(text: String) {
        if (text.isBlank()) return
        var copied = if (bubblePrefs.autoCopy) copyToClipboard(text) else false

        if (!bubblePrefs.autoPaste) {
            if (copied) {
                Toast.makeText(this, getString(R.string.bubble_copied_fallback), Toast.LENGTH_SHORT).show()
            }
            return
        }

        val target = resolveTargetNode()
        val inserted = if (target != null) {
            if (copied) {
                target.performAction(AccessibilityNodeInfo.ACTION_PASTE) || pasteViaSetText(target, text)
            } else {
                pasteViaSetText(target, text)
            }
        } else {
            false
        }
        if (!inserted) {
            if (!copied) {
                copied = copyToClipboard(text)
            }
            if (copied) {
                Toast.makeText(this, getString(R.string.bubble_copied_fallback), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copyToClipboard(text: String): Boolean {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(hexClip(getString(R.string.app_name), text))
        return true
    }

    private fun pasteViaSetText(node: AccessibilityNodeInfo, insertedText: String): Boolean {
        val currentText = if (node.isShowingHintText) "" else node.text?.toString() ?: ""
        val newText = BubbleGeometry.insertTextAtSelection(
            currentText, node.textSelectionStart, node.textSelectionEnd, insertedText
        )
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun isEditableCandidate(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || node.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_SET_TEXT || it.id == AccessibilityNodeInfo.ACTION_PASTE
        }

    private fun resolveTargetNode(): AccessibilityNodeInfo? {
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && isEditableCandidate(focused)) {
            return focused
        }

        val tracked = lastFocusedEditableNode
        if (tracked != null) {
            if (tracked.refresh() && isEditableCandidate(tracked)) {
                return tracked
            }
            replaceTrackedNode(null)
        }

        return findEditableNode(rootInActiveWindow)
    }

    private fun findEditableNode(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var fallback: AccessibilityNodeInfo? = null
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (isEditableCandidate(node)) {
                if (node.isFocused) return node
                if (fallback == null) fallback = node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return fallback
    }

    @Suppress("DEPRECATION")
    private fun replaceTrackedNode(next: AccessibilityNodeInfo?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            lastFocusedEditableNode?.recycle()
        }
        lastFocusedEditableNode = next
    }

    private fun haptic(strong: Boolean) {
        if (!bubblePrefs.haptics) return
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        } ?: return
        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(if (strong) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK)
        } else {
            VibrationEffect.createOneShot(if (strong) 20L else 10L, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        runCatching { vibrator.vibrate(effect) }
    }

    private fun safeUpdateLayout() {
        if (!overlayAdded) return
        try {
            windowManager.updateViewLayout(bubbleView, layoutParams)
        } catch (_: Exception) {
            // Window may be detaching during service shutdown.
        }
    }

    override fun onDestroy() {
        getSharedPreferences(BubblePreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(prefsListener)
        cancelPendingHold()
        cancelIdleShrink()
        stopElapsedTimer()
        snapAnimator?.cancel()
        if (::capture.isInitialized) {
            capture.cancel()
            capture.close()
        }
        if (overlayAdded && ::windowManager.isInitialized && ::bubbleView.isInitialized) {
            try {
                windowManager.removeView(bubbleView)
            } catch (_: Exception) {}
            overlayAdded = false
        }
        replaceTrackedNode(null)
        super.onDestroy()
    }
}
