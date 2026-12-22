package ly.anoma.hex.bubble

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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

/** Floating dictation bubble overlay powered by Hex's local on-device Whisper engine.
 * Works over any app without switching away from the user's preferred keyboard. */
class BubbleAccessibilityService : AccessibilityService() {

    companion object {
        private const val BUBBLE_SIZE_DP = 46
        private const val PILL_WIDTH_DP = 176
        private const val PILL_HEIGHT_DP = 50
        private const val EDGE_PADDING_DP = 14
        private const val DRAG_THRESHOLD_DP = 8
        private const val HOLD_THRESHOLD_MS = 350L

        private const val PREFS_NAME = "bubble"
        private const val KEY_BUBBLE_X = "bubble_x"
        private const val KEY_BUBBLE_Y = "bubble_y"
        private const val DEFAULT_Y_FRACTION = 0.35f
    }

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: BubbleView
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var capture: MicCapture
    private val speech by lazy { SpeechPreferences(applicationContext) }

    private var compactSizePx = 0
    private var expandedWidthPx = 0
    private var expandedHeightPx = 0
    private var edgePaddingPx = 0
    private var dragThresholdPx = 0

    private var phase = SpeechPhase.Idle
    private var overlayAdded = false
    private var lastFocusedEditableNode: AccessibilityNodeInfo? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var holdRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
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
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_FOCUSED &&
            event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED
        ) return
        val source = event.source ?: return
        if (isEditableCandidate(source)) {
            replaceTrackedNode(source)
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
        val metrics = resources.displayMetrics
        val currentWidth = layoutParams.width
        val currentHeight = layoutParams.height
        layoutParams.x = BubbleGeometry.snapToNearestEdge(layoutParams.x, currentWidth, metrics.widthPixels, edgePaddingPx)
        layoutParams.y = BubbleGeometry.clampY(layoutParams.y, currentHeight, metrics.heightPixels, edgePaddingPx)
        safeUpdateLayout()
    }

    private fun setupBubble() {
        val density = resources.displayMetrics.density
        compactSizePx = (BUBBLE_SIZE_DP * density).toInt()
        expandedWidthPx = (PILL_WIDTH_DP * density).toInt()
        expandedHeightPx = (PILL_HEIGHT_DP * density).toInt()
        edgePaddingPx = (EDGE_PADDING_DP * density).toInt()
        dragThresholdPx = (DRAG_THRESHOLD_DP * density).toInt()

        bubbleView = BubbleView(this)
        val (savedX, savedY) = loadSavedPosition()
        val metrics = resources.displayMetrics
        val startX = BubbleGeometry.snapToNearestEdge(savedX, compactSizePx, metrics.widthPixels, edgePaddingPx)
        val startY = BubbleGeometry.clampY(savedY, compactSizePx, metrics.heightPixels, edgePaddingPx)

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
        } catch (_: Exception) {
            overlayAdded = false
        }
    }

    private fun attachTouchHandler() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false
        var holdTriggered = false

        bubbleView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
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
                            val metrics = resources.displayMetrics
                            layoutParams.x = BubbleGeometry.snapToNearestEdge(layoutParams.x, compactSizePx, metrics.widthPixels, edgePaddingPx)
                            safeUpdateLayout()
                            savePosition(layoutParams.x, layoutParams.y)
                        }
                        holdTriggered -> {
                            if (phase == SpeechPhase.Opening || phase == SpeechPhase.Listening) {
                                capture.finish()
                            }
                        }
                        else -> handleTap(event.x)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    cancelPendingHold()
                    true
                }

                else -> false
            }
        }
    }

    private fun cancelPendingHold() {
        holdRunnable?.let { mainHandler.removeCallbacks(it) }
        holdRunnable = null
    }

    private fun handleTap(touchX: Float) {
        when (phase) {
            SpeechPhase.Idle -> startDictation()
            SpeechPhase.Opening, SpeechPhase.Listening -> {
                when (bubbleView.hitTestZone(touchX)) {
                    BubbleZone.CONFIRM -> capture.finish()
                    BubbleZone.CANCEL -> capture.cancelLatest()
                    BubbleZone.WAVEFORM -> Unit
                }
            }
            SpeechPhase.Transcribing -> {
                if (bubbleView.hitTestZone(touchX) == BubbleZone.CANCEL) {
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
            capture.start(speech.options(null))
        }
    }

    private fun onSpeechUpdate(next: SpeechPhase, reason: String?) {
        val wasIdle = phase == SpeechPhase.Idle
        phase = next
        if (::bubbleView.isInitialized) {
            bubbleView.setPhase(next)
        }
        updateWindowForPhase(wasIdle, next)
        val note = speechNote(reason)
        if (!note.isNullOrBlank()) {
            Toast.makeText(this, note, Toast.LENGTH_SHORT).show()
        }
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

        if (wasIdle && next != SpeechPhase.Idle) {
            layoutParams.x = BubbleGeometry.recalculateAnchoredX(
                layoutParams.x, layoutParams.width, expandedWidthPx, metrics.widthPixels, edgePaddingPx
            )
            layoutParams.width = expandedWidthPx
            layoutParams.height = expandedHeightPx
            layoutParams.y = BubbleGeometry.clampY(layoutParams.y, expandedHeightPx, metrics.heightPixels, edgePaddingPx)
        } else if (!wasIdle && next == SpeechPhase.Idle) {
            layoutParams.x = BubbleGeometry.recalculateAnchoredX(
                layoutParams.x, layoutParams.width, compactSizePx, metrics.widthPixels, edgePaddingPx
            )
            layoutParams.width = compactSizePx
            layoutParams.height = compactSizePx
            layoutParams.y = BubbleGeometry.clampY(layoutParams.y, compactSizePx, metrics.heightPixels, edgePaddingPx)
        }
        safeUpdateLayout()
    }

    private fun deliverTranscript(text: String) {
        if (text.isBlank()) return
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(hexClip(getString(R.string.app_name), text))

        val target = resolveTargetNode()
        if (target != null) {
            val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (!pasted) {
                val setTextOk = pasteViaSetText(target, text)
                if (!setTextOk) {
                    Toast.makeText(this, getString(R.string.bubble_copied_fallback), Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            Toast.makeText(this, getString(R.string.bubble_copied_fallback), Toast.LENGTH_SHORT).show()
        }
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

    private fun loadSavedPosition(): Pair<Int, Int> {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val metrics = resources.displayMetrics
        val defaultX = metrics.widthPixels - compactSizePx - edgePaddingPx
        val defaultY = (metrics.heightPixels * DEFAULT_Y_FRACTION).toInt()
        return prefs.getInt(KEY_BUBBLE_X, defaultX) to prefs.getInt(KEY_BUBBLE_Y, defaultY)
    }

    private fun savePosition(x: Int, y: Int) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_BUBBLE_X, x)
            .putInt(KEY_BUBBLE_Y, y)
            .apply()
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
        cancelPendingHold()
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
