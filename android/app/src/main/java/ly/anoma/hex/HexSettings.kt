package ly.anoma.hex

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ly.anoma.hex.speech.DiscoveredPc
import ly.anoma.hex.speech.PairPollResult
import ly.anoma.hex.speech.PairStartResult
import ly.anoma.hex.speech.PcPairingClient
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ly.anoma.hex.bubble.BubblePreferences
import ly.anoma.hex.bubble.BubbleStatus
import ly.anoma.hex.bubble.DotScopeField
import java.util.Locale
import kotlin.math.abs
import ly.anoma.hex.diagnostics.DiagnosticsPage
import ly.anoma.hex.feedback.Feedback
import ly.anoma.hex.feedback.FeedbackForm
import ly.anoma.hex.keyboard.KeyColor
import ly.anoma.hex.keyboard.ClipboardHistory
import ly.anoma.hex.keyboard.hexClip
import ly.anoma.hex.keyboard.VoiceOnly
import ly.anoma.hex.keyboard.HoldDelay
import ly.anoma.hex.keyboard.HoldSpace
import ly.anoma.hex.keyboard.KeyboardHeight
import ly.anoma.hex.speech.*
import ly.anoma.hex.typing.AdaptiveTouchModel
import ly.anoma.hex.typing.AdaptiveTouchStore
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.updates.Updates
import ly.anoma.hex.words.ImportedWordsRows
import ly.anoma.hex.words.WordReplacementsPage
import ly.anoma.hex.words.WordsFilePage
import ly.anoma.hex.words.WordsRows
import ly.anoma.hex.words.WordsStore

private enum class Page(val title: Int) {
    Home(R.string.app_name), Dictation(R.string.settings_dictation), PcGpu(R.string.pc_gpu_title), History(R.string.history_title), Keyboard(R.string.settings_keyboard), Privacy(R.string.settings_privacy),
    Labs(R.string.settings_labs),
    Language(R.string.settings_dictation_language), Layout(R.string.settings_keyboard_layout), Height(R.string.settings_keyboard_height),
    Styles(R.string.settings_style), PostProcessing(R.string.post_processing_title),
    Policy(R.string.settings_privacy_policy), Licences(R.string.settings_licences), Licence(R.string.settings_licences),
    Feedback(R.string.feedback_send_feedback), Diagnostics(R.string.diagnostics),
    Replacements(R.string.words_replacements), WordsFile(R.string.words_file), KeyColors(R.string.key_color),
    HoldDelays(R.string.hold_delay), Holds(R.string.hold_space), Sounds(R.string.dictation_sound),
    HardwareShortcuts(R.string.hardware_shortcut);
    val parent get() = when (this) {
        Diagnostics, KeyColors, HoldDelays, Holds, Sounds, HardwareShortcuts -> Labs
        Language, Styles, PostProcessing, Replacements, WordsFile -> Dictation
        Layout, Height -> Keyboard
        Policy, Licences -> Privacy
        Licence -> Licences
        else -> Home
    }
}

/** A dictation style's name, in the app and the keyboard's menu. */
internal val Style.label get() = when (this) {
    Style.Polished -> R.string.style_polished
    Style.Casual -> R.string.style_casual
    Style.Notes -> R.string.style_notes
    Style.Verbatim -> R.string.style_verbatim
}

/** A Settings › Keyboard › Height step's name, as Gboard names its keyboard heights. */
internal val KeyboardHeight.label get() = when (this) {
    KeyboardHeight.ExtraShort -> R.string.keyboard_height_extra_short
    KeyboardHeight.Short -> R.string.keyboard_height_short
    KeyboardHeight.MidShort -> R.string.keyboard_height_mid_short
    KeyboardHeight.Normal -> R.string.keyboard_height_normal
    KeyboardHeight.MidTall -> R.string.keyboard_height_mid_tall
    KeyboardHeight.Tall -> R.string.keyboard_height_tall
    KeyboardHeight.ExtraTall -> R.string.keyboard_height_extra_tall
}

/** A Labs › Keyboard › Hold delay step's name. */
internal val HoldDelay.label get() = when (this) {
    HoldDelay.VeryShort -> R.string.hold_delay_very_short
    HoldDelay.Short -> R.string.hold_delay_short
    HoldDelay.Default -> R.string.hold_delay_default
    HoldDelay.Long -> R.string.hold_delay_long
    HoldDelay.Custom -> R.string.hold_delay_custom
}

/** A Labs › Keyboard › Hold space choice's name. */
internal val HoldSpace.label get() = when (this) {
    HoldSpace.Languages -> R.string.hold_space_languages
    HoldSpace.Cursor -> R.string.hold_space_cursor_choice
    HoldSpace.Dictation -> R.string.hold_space_dictation
}

/** A Labs › Keyboard › Hold space choice's line under its name. */
private val HoldSpace.detail get() = when (this) {
    HoldSpace.Languages -> R.string.hold_space_languages_detail
    HoldSpace.Cursor -> R.string.hold_space_cursor_detail_choice
    HoldSpace.Dictation -> R.string.hold_space_dictation_detail
}

/** Faster English dictation's download problem, on its Labs row and the Dictation page's line. */
private fun fastEnglishProblem(problem: ModelStore.Problem) = when (problem) {
    ModelStore.Problem.Connection -> R.string.fast_english_no_connection
    ModelStore.Problem.Space -> R.string.fast_english_no_space
    ModelStore.Problem.Server -> R.string.fast_english_stopped
}

/** Licence files the credits name, in the order they appear in assets/licenses. */
private fun licenceFiles(context: Context) =
    context.assets.list("licenses").orEmpty().filter { it != "credits.txt" }.sorted()

@Composable
internal fun HexSettings(setup: Setup, speech: SpeechPreferences, typing: TypingPreferences,
                         model: ModelStore.State, download: () -> Unit, phase: SpeechPhase, transcript: String,
                         notice: String?, dictate: () -> Unit, cancel: () -> Unit, clear: () -> Unit, setupPage: (Int) -> Unit,
                         systemSettings: () -> Unit, startPage: String? = null) {
    var page by rememberSaveable {
        mutableStateOf(when (startPage) {
            MainActivity.PAGE_KEYBOARD -> Page.Keyboard
            MainActivity.PAGE_DIAGNOSTICS -> if (BuildConfig.DIAGNOSTICS) Page.Diagnostics else Page.Home
            else -> Page.Home
        })
    }
    var licence by rememberSaveable { mutableStateOf("") }
    var languageParent by rememberSaveable { mutableStateOf(Page.Dictation) }
    var pcGpuParent by rememberSaveable { mutableStateOf(Page.Home) }
    var practice by remember { mutableStateOf("") }
    val context = LocalContext.current
    // The activity and the IME write the same preferences.
    // Observe them even while trying the keyboard inside this page.
    val bubblePrefs = remember(context) { BubblePreferences(context) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val stores = listOf("speech", "typing", BubblePreferences.PREFS_NAME, AdaptiveTouchStore.FILE, ModelChoiceStore.FILE)
            .map { context.getSharedPreferences(it, Context.MODE_PRIVATE) }
        val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        stores.forEach { it.registerOnSharedPreferenceChangeListener(changed) }
        onDispose { stores.forEach { it.unregisterOnSharedPreferenceChangeListener(changed) } }
    }
    val bubbleScale = remember(revision) { bubblePrefs.scale }
    val bubbleOpacity = remember(revision) { bubblePrefs.opacity }
    val bubbleAutoShrink = remember(revision) { bubblePrefs.autoShrink }
    val bubbleOnlyFields = remember(revision) { bubblePrefs.showOnlyInTextFields }
    val bubbleAutoPaste = remember(revision) { bubblePrefs.autoPaste }
    val bubbleAutoCopy = remember(revision) { bubblePrefs.autoCopy }
    val bubbleHaptics = remember(revision) { bubblePrefs.haptics }
    val bubblePaused = remember(revision) { bubblePrefs.paused }
    var bubbleCustomizeExpanded by rememberSaveable { mutableStateOf(false) }
    var formattingExpanded by rememberSaveable { mutableStateOf(false) }
    val automatic = remember(revision, LocalConfiguration.current) { speech.spoken }
    // What Automatic dictates in: one language, or with Labs › Automatic listens for the language those it chooses among.
    val automaticChoices = remember(revision, LocalConfiguration.current) { speech.automaticCandidates }
    val listenForLanguage = remember(revision) { speech.listenForLanguage }
    val selectedLanguage = remember(revision) { speech.language }
    val listening = selectedLanguage == null && automaticChoices.size > 1
    val languageList = automaticChoices.joinToString(stringResource(R.string.language_list_separator)) { it.label }
    val selectedLayout = remember(revision) { typing.pinnedLayout }
    val height = remember(revision) { typing.height }
    // Labs › Keyboard › Custom height: its percent stands in for Height's step while it is on.
    val customHeight = remember(revision) { if (typing.customHeight) typing.customHeightPercent else null }
    val style = remember(revision) { speech.style }
    val translate = remember(revision) { speech.translation }
    val translatable = remember(revision, LocalConfiguration.current) { speech.translatable }
    val clean = remember(revision) { speech.clean }
    // Cleanup repairs English, Spanish, German, Norwegian and Indonesian. Automatic can choose among several:
    // one without rules is enough that a switch reading On would promise a cleanup nothing runs.
    val cleanAvailable = remember(revision, LocalConfiguration.current) {
        (if (selectedLanguage != null) listOf(selectedLanguage) else automaticChoices).all { SpokenCleanup.supports(it.code) }
    }
    val lowercase = remember(revision) { speech.lowercase }
    val endWithPeriod = remember(revision) { speech.endWithPeriod }
    val formatLists = remember(revision) { speech.formatLists }
    val spokenPunctuation = remember(revision) { speech.spokenPunctuation }
    val customVocabulary = remember(revision) { speech.customVocabulary }
    // An import or its Undo changes the terms under the editor, so it reloads them.
    val words = remember(context) { WordsStore(context) }
    val imports = remember(revision) { words.imports }
    var vocabularyDraft by remember(imports) { mutableStateOf(speech.vocabularyTerms.joinToString("\n")) }
    val signature = remember(revision) { speech.signature }
    val signatureSameLine = remember(revision) { speech.signatureSameLine }
    val fastEnglish = remember(revision) { speech.fastEnglish }
    val pickModel = remember(revision) { speech.pickModel }
    // Labs › Pick the English model for this phone chose faster English dictation, and nobody turned it off since.
    val chosenForPhone = remember(revision) { pickModel && !speech.fastEnglishOffByHand && ModelChoiceStore(context).state.decided }
    val learnFixes = remember(revision) { speech.learnFixes }
    val fixStore = remember(context) { DictationFixStore(context) }
    val learnedFixes = remember(revision, learnFixes) { if (learnFixes) fixStore.learned() else emptyList() }
    val disabledFixes = remember(revision, learnFixes) { if (learnFixes) fixStore.disabled() else emptySet() }
    // The lab off stops learning and applying, not the records already on the phone: Delete stays reachable.
    val storedFixes = remember(revision) { fixStore.hasRecords() }
    var forgetting by remember { mutableStateOf(false) }
    val english = ModelStore.english.state.collectAsState().value
    val largeTurbo = ModelStore.largeTurbo.state.collectAsState().value
    val parakeetV3 = ModelStore.parakeetV3.state.collectAsState().value
    val deviceProfile = remember(context) { DeviceAdvisor.inspect(context) }
    val localModel = remember(revision) { speech.localModel }
    val remoteBridgeEnabled = remember(revision) { speech.remoteBridgeEnabled }
    var bridgeUrlDraft by remember { mutableStateOf(speech.remoteBridgeUrl) }
    var bridgeTokenDraft by remember { mutableStateOf(speech.remoteBridgeToken) }
    val remoteFallback = remember(revision) { speech.remoteFallback }
    var elevenLabsKeyDraft by remember { mutableStateOf(speech.elevenLabsApiKey) }
    var pcGpuHealth by remember { mutableStateOf<BridgeHealth?>(null) }
    var pcGpuChecking by remember { mutableStateOf(false) }
    var pcGpuUrlError by remember { mutableStateOf(false) }
    var pcGpuConnecting by remember { mutableStateOf(false) }
    var pcGpuDraftTesting by remember { mutableStateOf(false) }
    var pcGpuDraftResult by remember { mutableStateOf<BridgeHealth?>(null) }
    var bridgeServerExpanded by remember { mutableStateOf(false) }
    var pairDiscovering by remember { mutableStateOf(false) }
    var discoveredPcs by remember { mutableStateOf<List<DiscoveredPc>>(emptyList()) }
    var pairWaiting by remember { mutableStateOf<PairStartResult.Waiting?>(null) }
    var pairMessage by remember { mutableStateOf<String?>(null) }
    var historyFilter by remember { mutableStateOf(HistoryFilter.All) }
    var phoneHistory by remember { mutableStateOf<List<DictationHistoryItem>>(emptyList()) }
    var pcHistory by remember { mutableStateOf<List<DictationHistoryItem>>(emptyList()) }
    var historyLoadingPc by remember { mutableStateOf(false) }
    var historyPcError by remember { mutableStateOf<String?>(null) }
    var copiedHistoryId by remember { mutableStateOf<String?>(null) }
    var postProcConfig by remember { mutableStateOf(PostProcessingStore.load(context)) }
    var postFillersDraft by remember { mutableStateOf(postProcConfig.fillerWords.joinToString(", ")) }
    var postSyncing by remember { mutableStateOf(false) }
    var postSyncMessage by remember { mutableStateOf<String?>(null) }
    var newRuleName by remember { mutableStateOf("") }
    var newRulePattern by remember { mutableStateOf("") }
    var newRuleReplacement by remember { mutableStateOf("") }
    var previewInput by remember { mutableStateOf("tipo, vamos ver o bid traço 1.278 , né .") }

    fun updatePostProc(next: PostProcessingConfig) {
        postProcConfig = next
        PostProcessingStore.save(context, next)
    }

    fun syncPostProcessingFromPc() {
        val url = speech.remoteBridgeUrl.trim()
        val token = speech.remoteBridgeToken.trim()
        if (url.isBlank() || token.isBlank() || postSyncing) return
        postSyncing = true
        postSyncMessage = null
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val res = RemoteSpeechClient.fetchDesktopPostProcessing(url, token)
            handler.post {
                postSyncing = false
                when (res) {
                    is DesktopPostProcessingResult.Ok -> {
                        if (res.vocabulary.isNotEmpty()) {
                            val mergedVocab = (speech.vocabularyTerms + res.vocabulary).distinct()
                            speech.vocabularyTerms = mergedVocab
                            vocabularyDraft = mergedVocab.joinToString("\n")
                            speech.customVocabulary = true
                        }
                        if (res.replacements.isNotEmpty()) {
                            val existingByHeard = speech.wordReplacements.associateBy { it.heard.lowercase() }.toMutableMap()
                            for (r in res.replacements) {
                                existingByHeard[r.heard.lowercase()] = WordReplacement(r.heard, r.write)
                            }
                            speech.wordReplacements = existingByHeard.values.toList()
                        }
                        words.edited()
                        postSyncMessage = context.getString(R.string.post_sync_done, res.vocabulary.size, res.replacements.size)
                    }
                    is DesktopPostProcessingResult.Failed -> {
                        postSyncMessage = res.reason
                    }
                }
            }
        }.start()
    }

    fun refreshUnifiedHistory() {
        phoneHistory = DictationHistoryStore.list(context)
        val url = speech.remoteBridgeUrl.trim()
        val token = speech.remoteBridgeToken.trim()
        if (url.isBlank() || token.isBlank()) {
            pcHistory = emptyList()
            historyPcError = null
            historyLoadingPc = false
            return
        }
        if (historyLoadingPc) return
        historyLoadingPc = true
        historyPcError = null
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val res = RemoteSpeechClient.fetchDesktopHistory(url, token)
            handler.post {
                historyLoadingPc = false
                when (res) {
                    is DesktopHistoryResult.Ok -> {
                        pcHistory = res.items
                        historyPcError = null
                    }
                    is DesktopHistoryResult.Failed -> {
                        historyPcError = res.reason
                    }
                }
            }
        }.start()
    }

    LaunchedEffect(page, speech.remoteBridgeUrl, speech.remoteBridgeToken) {
        if (page == Page.History) {
            copiedHistoryId = null
            refreshUnifiedHistory()
        }
    }

    fun probePcGpu(url: String = speech.remoteBridgeUrl, token: String = speech.remoteBridgeToken) {
        if (url.isBlank()) {
            pcGpuHealth = null
            pcGpuChecking = false
            return
        }
        if (pcGpuChecking) return
        pcGpuChecking = true
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val res = RemoteSpeechClient.checkBridgeHealth(url, token)
            handler.post {
                pcGpuHealth = res
                pcGpuChecking = false
            }
        }.start()
    }

    fun testDraftOnly(url: String, token: String) {
        val cleanUrl = url.trim()
        val cleanToken = token.trim()
        if (cleanUrl.isBlank()) {
            pcGpuDraftResult = BridgeHealth.Failed(context.getString(R.string.pc_gpu_needs_url))
            return
        }
        if (pcGpuDraftTesting || pcGpuConnecting) return
        pcGpuDraftTesting = true
        pcGpuDraftResult = null
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val res = RemoteSpeechClient.checkBridgeHealth(cleanUrl, cleanToken)
            handler.post {
                pcGpuDraftResult = res
                pcGpuDraftTesting = false
            }
        }.start()
    }

    fun connectWithDraft(url: String, token: String) {
        val cleanUrl = url.trim()
        val cleanToken = token.trim()
        if (cleanUrl.isBlank()) {
            pcGpuDraftResult = BridgeHealth.Failed(context.getString(R.string.pc_gpu_needs_url))
            return
        }
        if (pcGpuConnecting || pcGpuDraftTesting) return
        pcGpuConnecting = true
        pcGpuDraftResult = null
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val res = RemoteSpeechClient.checkBridgeHealth(cleanUrl, cleanToken)
            handler.post {
                pcGpuConnecting = false
                if (res is BridgeHealth.Ok) {
                    bridgeUrlDraft = cleanUrl
                    bridgeTokenDraft = cleanToken
                    speech.remoteBridgeUrl = cleanUrl
                    speech.remoteBridgeToken = cleanToken
                    speech.remoteBridgeEnabled = true
                    pcGpuHealth = res
                    pcGpuUrlError = false
                    pcGpuDraftResult = null
                    bridgeServerExpanded = false
                    pairWaiting = null
                    discoveredPcs = emptyList()
                    pairMessage = null
                } else {
                    pcGpuDraftResult = res
                }
            }
        }.start()
    }

    fun disconnectPcGpu() {
        speech.remoteBridgeEnabled = false
        speech.remoteBridgeUrl = ""
        speech.remoteBridgeToken = ""
        bridgeUrlDraft = ""
        bridgeTokenDraft = ""
        pcGpuHealth = null
        pcGpuDraftResult = null
        pcGpuUrlError = false
        bridgeServerExpanded = false
        pairWaiting = null
        discoveredPcs = emptyList()
        pairMessage = null
    }

    fun applyPairedCredentials(url: String, token: String, host: String?) {
        bridgeUrlDraft = url
        bridgeTokenDraft = token
        speech.remoteBridgeUrl = url
        speech.remoteBridgeToken = token
        speech.remoteBridgeEnabled = true
        pcGpuUrlError = false
        pairWaiting = null
        discoveredPcs = emptyList()
        pairMessage = context.getString(R.string.quick_pair_approved, host?.ifBlank { url } ?: url)
        probePcGpu(url, token)
    }

    fun startPairWithPc(pc: DiscoveredPc) {
        pairDiscovering = true
        pairMessage = null
        val deviceName = listOf(Build.MANUFACTURER, Build.MODEL)
            .filter { !it.isNullOrBlank() }
            .distinct()
            .joinToString(" ")
            .ifBlank { "Android phone" }
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val res = PcPairingClient.requestPairing(pc.lanUrl, deviceName)
            handler.post {
                pairDiscovering = false
                when (res) {
                    is PairStartResult.Waiting -> {
                        pairWaiting = res
                        discoveredPcs = emptyList()
                    }
                    is PairStartResult.Failed -> {
                        pairMessage = res.reason
                    }
                }
            }
        }.start()
    }

    fun startFindMyPc() {
        if (pairDiscovering) return
        pairDiscovering = true
        pairWaiting = null
        pairMessage = null
        discoveredPcs = emptyList()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val pcs = PcPairingClient.discoverPcs()
            handler.post {
                when (pcs.size) {
                    0 -> {
                        pairDiscovering = false
                        pairMessage = context.getString(R.string.quick_pair_no_pc)
                    }
                    1 -> startPairWithPc(pcs.first())
                    else -> {
                        pairDiscovering = false
                        discoveredPcs = pcs
                    }
                }
            }
        }.start()
    }

    fun startQrScan() {
        pairMessage = null
        pairWaiting = null
        discoveredPcs = emptyList()
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        GmsBarcodeScanning.getClient(context, options)
            .startScan()
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue.orEmpty()
                val parsed = PcPairingClient.parsePairQrUri(raw)
                if (parsed != null) {
                    applyPairedCredentials(parsed.url, parsed.token, parsed.host)
                } else {
                    pairMessage = context.getString(R.string.quick_pair_qr_invalid)
                }
            }
            .addOnFailureListener { e ->
                pairMessage = e.localizedMessage ?: "QR scanner unavailable"
            }
    }

    LaunchedEffect(pairWaiting, page) {
        val active = pairWaiting ?: return@LaunchedEffect
        if (page != Page.PcGpu) return@LaunchedEffect
        while (true) {
            delay(1_000)
            val poll = withContext(Dispatchers.IO) {
                PcPairingClient.pollPairingStatus(active.targetUrl, active.requestId)
            }
            when (poll) {
                PairPollResult.Pending -> Unit
                is PairPollResult.Approved -> {
                    val resolvedUrl = withContext(Dispatchers.IO) {
                        PcPairingClient.resolveApprovedBridgeUrl(
                            preferredUrl = poll.url,
                            fallbackUrl = active.targetUrl,
                            token = poll.token,
                        )
                    }
                    applyPairedCredentials(resolvedUrl, poll.token, poll.host)
                    break
                }
                PairPollResult.Denied -> {
                    pairWaiting = null
                    pairMessage = context.getString(R.string.quick_pair_denied)
                    break
                }
                PairPollResult.Expired -> {
                    pairWaiting = null
                    pairMessage = context.getString(R.string.quick_pair_expired)
                    break
                }
                is PairPollResult.Failed -> {
                    pairWaiting = null
                    pairMessage = poll.reason
                    break
                }
            }
        }
    }

    LaunchedEffect(page, speech.remoteBridgeUrl, speech.remoteBridgeToken) {
        if (page == Page.Home || page == Page.PcGpu) {
            if (speech.remoteBridgeUrl.isNotBlank()) probePcGpu() else pcGpuHealth = null
        }
    }
    var signatureDraft by remember { mutableStateOf(speech.signatureText) }
    val emojiSuggestions = remember(revision) { typing.emojiSuggestions }
    val emojiSearch = remember(revision) { typing.emojiSearch }
    val emojiFavourites = remember(revision) { typing.emojiFavourites }
    val keyboardTools = remember(revision) { typing.keyboardTools }
    val toolsBetweenWords = remember(revision) { typing.toolsBetweenWords }
    val clipboardHistory = remember(revision) { typing.clipboardHistory }
    val offerCopied = remember(revision) { typing.offerCopied }
    val clipboardKeys = remember(revision) { typing.clipboardKeys }
    val smartQuotes = remember(revision) { typing.smartQuotes }
    val swipeDeleteLetters = remember(revision) { typing.swipeDeleteLetters }
    val holdSpace = remember(revision) { typing.holdSpace }
    val marksTakeFixSpace = remember(revision) { typing.marksTakeFixSpace }
    val marksKeepSpace = remember(revision) { typing.marksKeepSpace }
    val holdClick = remember(revision) { typing.holdClick }
    val slideTicks = remember(revision) { typing.slideTicks }
    val closingQuoteTakesSpace = remember(revision) { typing.closingQuoteTakesSpace }
    val swiftKeyLayout = remember(revision) { typing.swiftKeyLayout }
    val compactGerman = remember(revision) { typing.compactGerman }
    val hungarianQwerty = remember(revision) { typing.hungarianQwerty }
    val arabicLayout = remember(revision) { typing.arabicLayout }
    val koreanLayout = remember(revision) { typing.koreanLayout }
    val learnWords = remember(revision) { typing.learnWords }
    val adaptiveTouch = remember(revision) { typing.adaptiveTouch }
    val fastTaps = remember(revision) { typing.fastTaps }
    val letterSpaces = remember(revision) { typing.letterSpaces }
    val shiftedWords = remember(revision) { typing.shiftedWords }
    // Labs › Keyboard › Adaptive touch: how far it has learned (labelled taps on one key plane, and whether any reads your
    // own centres), and whether the phone keeps averages, which Reset touch learning removes even with the lab off.
    val touchStatus = remember(revision, adaptiveTouch) {
        if (adaptiveTouch) AdaptiveTouchStore.get(context).let { it.taps to it.anyActive } else null
    }
    val touchStored = remember(revision) { AdaptiveTouchStore.stored(context) }
    var resettingTouch by remember { mutableStateOf(false) }
    val passwordManager = remember(revision) { typing.passwordManagerSuggestions }
    val voiceOnly = remember(revision) { typing.voiceOnly }
    val voiceBarFromMenu = remember(revision) { typing.voiceBarFromMenu }
    val voiceBarFirst = remember(revision) { typing.voiceBarFirst }
    val hexKeyLeft = remember(revision) { typing.hexKeyLeft }
    val volumeInMenu = remember(revision) { typing.volumeInMenu }
    val recentLanguagesFirst = remember(revision) { typing.recentLanguagesFirst }
    // Labs › Dictate from Quick Settings is the tile service's enabled state, not a preference.
    var quickDictation by remember { mutableStateOf(QuickDictation.enabled(context)) }
    // Labs › Keyboard › Answer apps' speech requests is the speech activity's enabled state, not a preference.
    var speechRequests by remember { mutableStateOf(SpeechRequests.enabled(context)) }
    // Labs › Dictation › Speech recognizer for apps is the recognition service's enabled state, not a preference.
    var speechRecognizer by remember { mutableStateOf(SpeechRecognizerLab.enabled(context)) }
    val dictationSounds = remember(revision) { speech.dictationSounds }
    val soundSet = remember(revision) { speech.soundSet }
    val keyColors = remember(revision) { typing.keyColors }
    val keyColor = remember(revision) { typing.keyColor }
    val holdDelay = remember(revision) { typing.holdDelay }
    val testOnHome = remember(revision) { typing.testKeyboardOnHome }
    // A hidden field or leaving Labs shows the saved line again, never an unsaved draft.
    LaunchedEffect(page, signature) { if (page != Page.Labs || !signature) signatureDraft = speech.signatureText }
    LaunchedEffect(page, learnFixes) { if (page != Page.Labs || !learnFixes) forgetting = false }
    LaunchedEffect(page) { if (page != Page.Labs) resettingTouch = false }
    val autoCapitalize = remember(revision) { typing.autoCapitalize }
    val autocorrect = remember(revision) { typing.autocorrect }
    val swearWords = remember(revision) { typing.suggestSwearWords }
    val spatial = remember(revision) { typing.spatial }
    val swipe = remember(revision) { typing.swipe }
    val popups = remember(revision) { typing.popups }
    val haptics = remember(revision) { typing.haptics }
    val letterSymbols = remember(revision) { typing.letterSymbols }
    val numberRow = remember(revision) { typing.numberRow }
    val localCurrency = remember(revision) { typing.localCurrency }
    var copied by remember(transcript) { mutableStateOf(false) }
    fun open(next: Page) {
        // A send in progress keeps the form; leaving it otherwise drops what was written.
        if (page == Page.Feedback && next != Page.Feedback) { if (Feedback.sending) return; Feedback.close() }
        if (phase != SpeechPhase.Idle) cancel(); page = next
    }
    val parentPage = when (page) {
        Page.Language -> languageParent
        Page.PcGpu -> pcGpuParent
        else -> page.parent
    }
    BackHandler(page != Page.Home) { open(parentPage) }
    // Home's dictation result, painted over in the form's picture of Hex: a transcript never leaves the phone.
    var transcriptCard by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var transcriptCut by remember { mutableStateOf(false) }
    // With Labs › Keyboard › Test keyboard on Home, what was typed there is painted over too.
    var practiceCard by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var practiceCut by remember { mutableStateOf(false) }
    var capturing by remember { mutableStateOf(false) }
    val cardRadius = with(LocalDensity.current) { 14.dp.toPx() }
    fun sendFeedback() {
        val activity = context as? Activity ?: return
        if (capturing) return
        capturing = true
        // Square when scrolled part out of view, so the cut edge's corners are covered too.
        val hide = listOfNotNull(
            transcriptCard?.takeIf { transcript.isNotEmpty() }?.let { it to transcriptCut },
            practiceCard?.takeIf { testOnHome && practice.isNotEmpty() }?.let { it to practiceCut },
        ).map { (r, cut) -> android.graphics.RectF(r.left, r.top, r.right, r.bottom) to if (cut) 0f else cardRadius }
        Feedback.captureWindow(activity, hide) { picture ->
            capturing = false
            Feedback.start("Home", picture)
            open(Page.Feedback)
        }
    }

    Box(Modifier.fillMaxSize().background(colorResource(R.color.page)).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter) {
        key(page) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (page == Page.Home) {
                    val parakeetLive = !remoteBridgeEnabled && localModel == LocalWhisperModel.ParakeetV3 && parakeetV3 == ModelStore.State.Ready
                    val langBadge = when {
                        parakeetLive || selectedLanguage == null -> "AUTO"
                        else -> selectedLanguage.code.uppercase(Locale.ROOT)
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Image(painterResource(R.drawable.hex_mark), null, Modifier.size(26.dp),
                                colorFilter = ColorFilter.tint(colorResource(R.color.ink)))
                            Label(stringResource(R.string.app_name), size = 26, weight = FontWeight.SemiBold,
                                mod = Modifier.semantics { heading() })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Style quick-cycle chip
                            Row(
                                Modifier.heightIn(min = 36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colorResource(R.color.sheet))
                                    .clickable(role = Role.Button) {
                                        val nextIdx = (Style.entries.indexOf(style) + 1) % Style.entries.size
                                        speech.style = Style.entries[nextIdx]
                                    }
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Label(stringResource(style.label), size = 12, weight = FontWeight.Medium)
                            }
                            // Language chip
                            Row(
                                Modifier.heightIn(min = 36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colorResource(R.color.ink))
                                    .clickable(role = Role.Button) { open(Page.Dictation) }
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Label(langBadge, size = 12, weight = FontWeight.SemiBold, inverted = true)
                            }
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            Modifier.size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colorResource(R.color.sheet))
                                .border(1.dp, colorResource(R.color.rule).copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) { open(parentPage) },
                            contentAlignment = Alignment.Center
                        ) {
                            Image(painterResource(R.drawable.ic_back), stringResource(R.string.back), Modifier.size(20.dp),
                                colorFilter = ColorFilter.tint(colorResource(R.color.ink)))
                        }
                        Label(when {
                            page == Page.Licence -> licence
                            page == Page.Feedback && Feedback.phase is Feedback.Phase.Sent -> stringResource(R.string.feedback_thanks_title)
                            else -> stringResource(page.title)
                        }, size = 24, weight = FontWeight.SemiBold,
                            lines = 2, mod = Modifier.weight(1f).semantics { heading() })
                    }
                }
                when (page) {
                    Page.Home -> {
                        val bubbleLive = setup.bubble && !bubblePaused
                        val bubbleDot = when {
                            bubbleLive -> Color(0xFF2E9E5B)
                            setup.bubble && bubblePaused -> Color(0xFFD99B26)
                            else -> colorResource(R.color.quiet)
                        }
                        val bubbleStateLabel = stringResource(when {
                            bubbleLive -> R.string.home_status_active
                            setup.bubble && bubblePaused -> R.string.home_status_paused
                            else -> R.string.home_status_off
                        })
                        val bubbleHint = stringResource(when {
                            !setup.mic -> R.string.setup_next_microphone
                            !setup.bubble -> R.string.home_tile_bubble_tap_enable
                            bubblePaused -> R.string.home_tile_bubble_tap_resume
                            else -> R.string.home_tile_bubble_tap_pause
                        })

                        val activeLocalName = when {
                            localModel == LocalWhisperModel.ParakeetV3 && parakeetV3 == ModelStore.State.Ready -> "Parakeet v3"
                            localModel == LocalWhisperModel.LargeV3Turbo && largeTurbo == ModelStore.State.Ready -> "Large-v3-Turbo"
                            model == ModelStore.State.Ready -> "Whisper Small"
                            else -> "Built-in Tiny"
                        }

                        // V3 Hardware Keycaps + Built-in Local / PC GPU Rocker
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            // Left Hardware Keycap: BUBBLE Master Switch
                            Box(
                                Modifier.weight(1f)
                                    .height(166.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(colorResource(if (bubbleLive) R.color.quiet else R.color.rule).copy(alpha = 0.45f))
                                    .padding(bottom = 3.dp)
                            ) {
                                Column(
                                    Modifier.fillMaxSize()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(colorResource(if (bubbleLive) R.color.ink else R.color.sheet))
                                        .border(1.dp, colorResource(R.color.rule).copy(alpha = if (bubbleLive) 0.25f else 0.7f), RoundedCornerShape(18.dp))
                                        .clickable(role = Role.Button) {
                                            when {
                                                !setup.mic -> setupPage(1)
                                                !setup.bubble -> BubbleStatus.openAccessibilitySettings(context)
                                                else -> bubblePrefs.paused = !bubblePaused
                                            }
                                        }
                                        .padding(15.dp),
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Label("BUBBLE", size = 11, weight = FontWeight.SemiBold,
                                            inverted = bubbleLive, muted = !bubbleLive)
                                        Box(Modifier.size(10.dp).clip(CircleShape).background(bubbleDot))
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Label(bubbleStateLabel, size = 20, weight = FontWeight.SemiBold, inverted = bubbleLive)
                                        Label(bubbleHint, size = 12,
                                            inverted = bubbleLive, muted = !bubbleLive)
                                    }
                                }
                            }

                            // Right Hardware Keycap: Engine with Built-in Local | PC GPU Rocker
                            val pcGpuConnected = pcGpuHealth is BridgeHealth.Ok
                            Box(
                                Modifier.weight(1f)
                                    .height(166.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(colorResource(R.color.rule).copy(alpha = 0.45f))
                                    .padding(bottom = 3.dp)
                            ) {
                                Column(
                                    Modifier.fillMaxSize()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(colorResource(R.color.sheet))
                                        .border(1.dp, colorResource(R.color.rule).copy(alpha = 0.7f), RoundedCornerShape(18.dp))
                                        .padding(13.dp),
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    // Built-in 2-way rocker: Local | PC GPU
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(colorResource(R.color.page))
                                            .padding(2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        listOf(false to "Local", true to stringResource(R.string.home_engine_gpu)).forEach { (isGpu, label) ->
                                            val activeSeg = remoteBridgeEnabled == isGpu
                                            Box(
                                                Modifier.weight(1f)
                                                    .height(28.dp)
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(if (activeSeg) colorResource(R.color.ink) else Color.Transparent)
                                                    .clickable(role = Role.Button) {
                                                        speech.remoteBridgeEnabled = isGpu
                                                        if (isGpu && speech.remoteBridgeUrl.isNotBlank()) probePcGpu()
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Label(label, size = 11, weight = FontWeight.SemiBold,
                                                    inverted = activeSeg, muted = !activeSeg)
                                            }
                                        }
                                    }

                                    if (!remoteBridgeEnabled) {
                                        Column(
                                            Modifier.fillMaxWidth().clickable(role = Role.Button) { open(Page.Dictation) },
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Label(stringResource(R.string.home_engine_local), size = 19, weight = FontWeight.SemiBold)
                                            Label("$activeLocalName ›", size = 12, muted = true)
                                        }
                                    } else {
                                        val ledColor = when {
                                            pcGpuConnected -> Color(0xFF2E9E5B)
                                            pcGpuChecking -> Color(0xFFD99B26)
                                            else -> Color(0xFFD99B26)
                                        }
                                        val gpuSub = when {
                                            pcGpuConnected -> (pcGpuHealth as? BridgeHealth.Ok)?.detail ?: "Connected"
                                            pcGpuChecking -> stringResource(R.string.pc_gpu_status_checking)
                                            speech.remoteBridgeUrl.isBlank() -> "Off · Not set"
                                            else -> "Off · Offline"
                                        }
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                                Box(Modifier.size(9.dp).clip(CircleShape).background(ledColor))
                                                Label(stringResource(R.string.home_engine_gpu), size = 19, weight = FontWeight.SemiBold)
                                            }
                                            Label(gpuSub, size = 11.5.toInt(), muted = true)
                                            if (!pcGpuConnected) {
                                                Box(
                                                    Modifier.padding(top = 2.dp)
                                                        .clip(RoundedCornerShape(7.dp))
                                                        .background(colorResource(R.color.ink))
                                                        .clickable(role = Role.Button) { pcGpuParent = Page.Home; open(Page.PcGpu) }
                                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                                ) {
                                                    Label("Connect ›", size = 11, weight = FontWeight.SemiBold, inverted = true)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Tactile Live Dictation Strip
                        Card(Modifier.onGloballyPositioned {
                            transcriptCard = it.boundsInWindow()
                            transcriptCut = transcriptCard!!.height < it.size.height - 1 || transcriptCard!!.width < it.size.width - 1
                        }) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    val isRecording = phase == SpeechPhase.Opening || phase == SpeechPhase.Listening
                                    Box(
                                        Modifier.size(44.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (isRecording) Color(0xFFD94B4B) else colorResource(R.color.ink))
                                            .clickable(phase != SpeechPhase.Transcribing, role = Role.Button) { dictate() },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        BasicText(
                                            if (isRecording) "■" else "●",
                                            style = TextStyle(
                                                fontSize = 14.sp,
                                                color = if (isRecording) Color.White else colorResource(R.color.page)
                                            )
                                        )
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Label(
                                            stringResource(when (phase) {
                                                SpeechPhase.Idle -> R.string.home_playground_idle
                                                SpeechPhase.Transcribing -> R.string.home_playground_transcribing
                                                else -> R.string.home_playground_listening
                                            }),
                                            size = 14, weight = FontWeight.Medium, lines = 2
                                        )
                                        if (notice != null) Label(notice, size = 12, muted = true, lines = 2)
                                    }
                                    if (phase != SpeechPhase.Idle) {
                                        Box(
                                            Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(8.dp))
                                                .clickable(role = Role.Button) { cancel() }
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Label(stringResource(R.string.home_cancel), size = 13, muted = true)
                                        }
                                    }
                                }
                                if (phase != SpeechPhase.Idle) {
                                    DotScopeStrip(processing = phase == SpeechPhase.Transcribing)
                                }
                                if (transcript.isNotEmpty()) {
                                    Rule()
                                    SelectionContainer {
                                        Label(transcript, size = 15, lines = Int.MAX_VALUE)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Action(stringResource(if (copied) R.string.home_copied else R.string.home_copy)) {
                                            context.getSystemService(ClipboardManager::class.java)
                                                ?.setPrimaryClip(hexClip(context.getString(R.string.app_name), transcript))
                                            copied = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                                        }
                                        Action(stringResource(R.string.home_clear), clear)
                                    }
                                }
                            }
                        }

                        if (testOnHome) PracticeCard(practice, Modifier.onGloballyPositioned {
                            practiceCard = it.boundsInWindow()
                            practiceCut = practiceCard!!.height < it.size.height - 1 || practiceCard!!.width < it.size.width - 1
                        }) { practice = it }
                        Updates.HomeCard()

                        // Bubble Studio: Interactive Collapsible Customization with Live Scaled Preview
                        Card {
                            val sizeOptions = listOf(0.70f to "0.7×", 0.85f to "0.85×", 1.00f to "1.0×", 1.15f to "1.15×")
                            val nearestOption = sizeOptions.minBy { abs(it.first - bubbleScale) }
                            val opacityPct = "${(bubbleOpacity * 100).toInt()}%"
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(role = Role.Button) { bubbleCustomizeExpanded = !bubbleCustomizeExpanded }
                                    .heightIn(min = 56.dp)
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Box(
                                        Modifier.size(36.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colorResource(R.color.page))
                                            .border(1.dp, colorResource(R.color.rule).copy(alpha = 0.7f), RoundedCornerShape(10.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Image(
                                            painterResource(R.drawable.hex_mark),
                                            null,
                                            Modifier.size(18.dp),
                                            colorFilter = ColorFilter.tint(colorResource(R.color.ink))
                                        )
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Label(stringResource(R.string.bubble_custom_section), size = 15, weight = FontWeight.SemiBold)
                                        Label(stringResource(R.string.home_nav_bubble_studio_note), size = 12, muted = true)
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BasicText(
                                        "${nearestOption.second} · $opacityPct",
                                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = colorResource(R.color.quiet))
                                    )
                                    Label(if (bubbleCustomizeExpanded) "−" else "+", size = 18, muted = true)
                                }
                            }
                            AnimatedVisibility(
                                visible = bubbleCustomizeExpanded,
                                enter = expandVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) + fadeIn(),
                                exit = shrinkVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) + fadeOut()
                            ) {
                                Column {
                                    Rule()
                                    // Live interactive miniature stage showing exact bubble size & opacity in real time
                                    val livePreviewDp by animateDpAsState(
                                        targetValue = (50f * bubbleScale).dp,
                                        animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow),
                                        label = "studioBubbleSize"
                                    )
                                    Box(
                                        Modifier.fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 12.dp)
                                            .height(76.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(colorResource(R.color.page)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            Modifier.size(livePreviewDp)
                                                .alpha(bubbleOpacity)
                                                .clip(RoundedCornerShape(livePreviewDp * 0.30f))
                                                .background(colorResource(R.color.ink)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Image(
                                                painterResource(R.drawable.hex_mark),
                                                null,
                                                Modifier.size(livePreviewDp * 0.50f),
                                                colorFilter = ColorFilter.tint(colorResource(R.color.page))
                                            )
                                        }
                                    }
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Label(stringResource(R.string.bubble_custom_size), size = 13, muted = true)
                                        SegmentedToggle(
                                            options = sizeOptions,
                                            selected = nearestOption.first,
                                            onSelect = { bubblePrefs.scale = it }
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Label(stringResource(R.string.bubble_custom_opacity), size = 13, muted = true)
                                            BasicText(
                                                opacityPct,
                                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = colorResource(R.color.ink))
                                            )
                                        }
                                        Slider(
                                            value = bubbleOpacity,
                                            onValueChange = { bubblePrefs.opacity = it },
                                            valueRange = BubblePreferences.MIN_OPACITY..BubblePreferences.MAX_OPACITY,
                                            colors = SliderDefaults.colors(
                                                thumbColor = colorResource(R.color.ink),
                                                activeTrackColor = colorResource(R.color.ink),
                                                inactiveTrackColor = colorResource(R.color.rule)
                                            )
                                        )
                                    }
                                    Rule()
                                    Toggle(stringResource(R.string.bubble_custom_auto_shrink),
                                        stringResource(R.string.bubble_custom_auto_shrink_detail),
                                        bubbleAutoShrink) { bubblePrefs.autoShrink = it }
                                    Rule()
                                    Toggle(stringResource(R.string.bubble_custom_only_fields),
                                        stringResource(R.string.bubble_custom_only_fields_detail),
                                        bubbleOnlyFields) { bubblePrefs.showOnlyInTextFields = it }
                                    Rule()
                                    Toggle(stringResource(R.string.bubble_custom_auto_paste), null, bubbleAutoPaste) { bubblePrefs.autoPaste = it }
                                    Rule()
                                    Toggle(stringResource(R.string.bubble_custom_auto_copy), null, bubbleAutoCopy) { bubblePrefs.autoCopy = it }
                                    Rule()
                                    Toggle(stringResource(R.string.bubble_custom_haptics), null, bubbleHaptics) { bubblePrefs.haptics = it }
                                }
                            }
                        }

                        // Dedicated Voice & Models Card (Engine on top of PC GPU, clearly separated)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_home_voice_models))
                            Card {
                                IconEntry(
                                    iconRes = R.drawable.ic_cpu,
                                    title = stringResource(R.string.home_nav_models_server),
                                    note = stringResource(R.string.home_nav_engine_note),
                                    value = activeLocalName,
                                    action = { open(Page.Dictation) }
                                )
                                Rule()
                                val pcBadge = when (pcGpuHealth) {
                                    is BridgeHealth.Ok -> if (remoteBridgeEnabled) ("On" to BadgeTone.Success) else ("Ready" to BadgeTone.Neutral)
                                    is BridgeHealth.Failed -> ("Offline" to BadgeTone.Error)
                                    null -> null
                                }
                                IconEntry(
                                    iconRes = R.drawable.ic_desktop,
                                    title = stringResource(R.string.pc_gpu_title),
                                    note = stringResource(R.string.home_nav_pc_gpu_note),
                                    value = if (pcBadge == null) "Set up" else "›",
                                    badgeText = pcBadge?.first,
                                    badgeTone = pcBadge?.second ?: BadgeTone.Neutral,
                                    action = { pcGpuParent = Page.Home; open(Page.PcGpu) }
                                )
                            }
                        }

                        // Separated App & Keyboard Settings Card
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_home_app_keyboard))
                            Card {
                                IconEntry(
                                    iconRes = R.drawable.ic_history,
                                    title = stringResource(R.string.history_title),
                                    note = stringResource(R.string.home_nav_history_note),
                                    value = "›",
                                    action = { open(Page.History) }
                                )
                                Rule()
                                IconEntry(
                                    iconRes = R.drawable.ic_keyboard,
                                    title = stringResource(R.string.settings_keyboard),
                                    note = stringResource(R.string.home_nav_keyboard_note),
                                    action = { open(Page.Keyboard) }
                                )
                                Rule()
                                IconEntry(
                                    iconRes = R.drawable.ic_lock_outline,
                                    title = stringResource(R.string.settings_privacy),
                                    note = stringResource(R.string.home_nav_privacy_note),
                                    action = { open(Page.Privacy) }
                                )
                                Rule()
                                IconEntry(
                                    iconRes = R.drawable.ic_flask,
                                    title = stringResource(R.string.settings_labs),
                                    note = stringResource(R.string.home_nav_labs_note),
                                    action = { open(Page.Labs) }
                                )
                            }
                        }

                        // System & Setup Card
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_home_system))
                            Card {
                                Entry(stringResource(R.string.home_keyboard_settings), value = "↗", action = systemSettings)
                                Rule(); Entry(stringResource(R.string.home_run_setup), action = { setupPage(1) })
                                if (Feedback.available) { Rule(); Entry(stringResource(R.string.feedback_send_feedback), action = ::sendFeedback) }
                            }
                        }
                        Updates.SettingsCard()
                    }
                    Page.Dictation -> {
                        // 1. Hardware Advisor
                        val tierLabel = stringResource(when (deviceProfile.tier) {
                            DeviceTier.Flagship -> R.string.advisor_tier_flagship
                            DeviceTier.Standard -> R.string.advisor_tier_standard
                            DeviceTier.Compact -> R.string.advisor_tier_compact
                        })
                        val simdTags = listOfNotNull(
                            if (deviceProfile.hasI8mm) "i8mm" else null,
                            if (deviceProfile.hasDotProd) "DotProd" else null
                        ).joinToString(" · ")
                        val specsLine = buildString {
                            append(deviceProfile.ramGbLabel)
                            append(" · ${deviceProfile.totalCores} cores (${deviceProfile.bigCores} perf)")
                            if (simdTags.isNotEmpty()) append(" · $simdTags")
                        }
                        val recName = when (deviceProfile.recommendedModel) {
                            LocalWhisperModel.ParakeetV3 -> "NVIDIA Parakeet TDT 0.6B v3"
                            LocalWhisperModel.LargeV3Turbo -> "Whisper Large-v3-Turbo"
                            LocalWhisperModel.Small -> "Whisper Small"
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_hardware_advisor))
                            Card {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Label(stringResource(R.string.advisor_recommended_line, recName), size = 14, weight = FontWeight.SemiBold, lines = 2, mod = Modifier.weight(1f))
                                        Spacer(Modifier.width(8.dp))
                                        StatusBadge(tierLabel, BadgeTone.Neutral)
                                    }
                                    BasicText(
                                        specsLine,
                                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = colorResource(R.color.quiet))
                                    )
                                }
                            }
                        }

                        // 2. On-Device Models (with dynamic per-model inline language detection / selector)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_on_device_models))
                            Card {
                                val parakeetSelected = localModel == LocalWhisperModel.ParakeetV3 && parakeetV3 == ModelStore.State.Ready
                                val parakeetDetail = when (parakeetV3) {
                                    ModelStore.State.Ready -> stringResource(
                                        if (parakeetSelected) R.string.model_parakeet_v3_ready_selected else R.string.model_parakeet_v3_ready_unselected
                                    )
                                    ModelStore.State.Available -> stringResource(R.string.model_parakeet_v3_available)
                                    ModelStore.State.WaitingForWifi -> stringResource(R.string.model_parakeet_v3_waiting_wifi)
                                    is ModelStore.State.Loading -> stringResource(R.string.model_parakeet_v3_loading, parakeetV3.percent)
                                    is ModelStore.State.Retry -> stringResource(when (parakeetV3.problem) {
                                        ModelStore.Problem.Connection -> R.string.model_parakeet_v3_no_connection
                                        ModelStore.Problem.Space -> R.string.model_parakeet_v3_no_space
                                        ModelStore.Problem.Server -> R.string.model_parakeet_v3_stopped
                                    })
                                }
                                val parakeetAction = modelAction(parakeetV3)
                                ModelCardRow(
                                    name = "NVIDIA Parakeet TDT 0.6B v3",
                                    meta = "740 MB · Q8_0 · Ultra-fast",
                                    detail = parakeetDetail,
                                    recommended = deviceProfile.recommendedModel == LocalWhisperModel.ParakeetV3,
                                    active = parakeetSelected,
                                    loadingPercent = (parakeetV3 as? ModelStore.State.Loading)?.percent,
                                    actionLabel = when {
                                        parakeetAction != null -> stringResource(parakeetAction)
                                        parakeetV3 == ModelStore.State.Ready && !parakeetSelected -> stringResource(R.string.model_use)
                                        else -> null
                                    },
                                    actionPrimary = parakeetV3 != ModelStore.State.WaitingForWifi,
                                    onAction = when {
                                        parakeetV3 == ModelStore.State.WaitingForWifi -> ({ ModelStore.parakeetV3.useMobileData(context) })
                                        parakeetAction != null -> ({ ModelStore.parakeetV3.download(context) })
                                        parakeetV3 == ModelStore.State.Ready && !parakeetSelected -> ({ speech.localModel = LocalWhisperModel.ParakeetV3 })
                                        else -> null
                                    },
                                    onDelete = if (parakeetV3 == ModelStore.State.Ready) ({
                                        if (speech.localModel == LocalWhisperModel.ParakeetV3) speech.localModel = LocalWhisperModel.Small
                                        ModelStore.parakeetV3.delete(context)
                                    }) else null,
                                    footer = if (parakeetSelected) ({
                                        ModelAutoLanguageStrip("Auto-detect · 25 EU languages")
                                    }) else null
                                )

                                Rule()

                                val smallAction = modelAction(model)
                                val smallSelected = model == ModelStore.State.Ready &&
                                    (localModel == LocalWhisperModel.Small ||
                                        (localModel == LocalWhisperModel.LargeV3Turbo && largeTurbo != ModelStore.State.Ready) ||
                                        (localModel == LocalWhisperModel.ParakeetV3 && parakeetV3 != ModelStore.State.Ready))
                                ModelCardRow(
                                    name = "Whisper Small",
                                    meta = "190 MB · Multilingual · Compact",
                                    detail = modelStatus(model),
                                    recommended = deviceProfile.recommendedModel == LocalWhisperModel.Small,
                                    active = smallSelected,
                                    loadingPercent = (model as? ModelStore.State.Loading)?.percent,
                                    actionLabel = when {
                                        smallAction != null -> stringResource(smallAction)
                                        model == ModelStore.State.Ready && !smallSelected -> stringResource(R.string.model_use)
                                        else -> null
                                    },
                                    onAction = when {
                                        smallAction != null -> download
                                        model == ModelStore.State.Ready && !smallSelected -> ({ speech.localModel = LocalWhisperModel.Small })
                                        else -> null
                                    },
                                    footer = if (smallSelected) ({
                                        InlineLanguagePicker(
                                            selected = selectedLanguage,
                                            onSelect = { speech.language = it }
                                        )
                                    }) else null
                                )

                                Rule()

                                val turboSelected = localModel == LocalWhisperModel.LargeV3Turbo && largeTurbo == ModelStore.State.Ready
                                val turboDetail = when (largeTurbo) {
                                    ModelStore.State.Ready -> stringResource(
                                        if (turboSelected) R.string.model_turbo_ready_selected else R.string.model_turbo_ready_unselected
                                    )
                                    ModelStore.State.Available -> stringResource(R.string.model_turbo_available)
                                    ModelStore.State.WaitingForWifi -> stringResource(R.string.model_turbo_waiting_wifi)
                                    is ModelStore.State.Loading -> stringResource(R.string.model_turbo_loading, largeTurbo.percent)
                                    is ModelStore.State.Retry -> stringResource(when (largeTurbo.problem) {
                                        ModelStore.Problem.Connection -> R.string.model_turbo_no_connection
                                        ModelStore.Problem.Space -> R.string.model_turbo_no_space
                                        ModelStore.Problem.Server -> R.string.model_turbo_stopped
                                    })
                                }
                                val turboAction = modelAction(largeTurbo)
                                ModelCardRow(
                                    name = "Whisper Large-v3-Turbo",
                                    meta = "574 MB · Multilingual · Q5_0",
                                    detail = turboDetail,
                                    recommended = deviceProfile.recommendedModel == LocalWhisperModel.LargeV3Turbo,
                                    active = turboSelected,
                                    loadingPercent = (largeTurbo as? ModelStore.State.Loading)?.percent,
                                    actionLabel = when {
                                        turboAction != null -> stringResource(turboAction)
                                        largeTurbo == ModelStore.State.Ready && !turboSelected -> stringResource(R.string.model_use)
                                        else -> null
                                    },
                                    actionPrimary = largeTurbo != ModelStore.State.WaitingForWifi,
                                    onAction = when {
                                        largeTurbo == ModelStore.State.WaitingForWifi -> ({ ModelStore.largeTurbo.useMobileData(context) })
                                        turboAction != null -> ({ ModelStore.largeTurbo.download(context) })
                                        largeTurbo == ModelStore.State.Ready && !turboSelected -> ({ speech.localModel = LocalWhisperModel.LargeV3Turbo })
                                        else -> null
                                    },
                                    onDelete = if (largeTurbo == ModelStore.State.Ready) ({
                                        if (speech.localModel == LocalWhisperModel.LargeV3Turbo) speech.localModel = LocalWhisperModel.Small
                                        ModelStore.largeTurbo.delete(context)
                                    }) else null,
                                    footer = if (turboSelected) ({
                                        InlineLanguagePicker(
                                            selected = selectedLanguage,
                                            onSelect = { speech.language = it }
                                        )
                                    }) else null
                                )

                                val size = ModelStore.english.megabytes
                                val line = if (!fastEnglish || listening) null else if (chosenForPhone) when (english) {
                                    ModelStore.State.Ready -> stringResource(R.string.fast_english_chosen)
                                    ModelStore.State.WaitingForWifi -> stringResource(R.string.fast_english_chosen_waiting, size)
                                    is ModelStore.State.Loading -> stringResource(R.string.fast_english_chosen_loading, size, english.percent)
                                    is ModelStore.State.Retry -> stringResource(R.string.fast_english_chosen_problem, stringResource(fastEnglishProblem(english.problem)))
                                    ModelStore.State.Available -> null
                                } else if (english == ModelStore.State.Ready) stringResource(R.string.fast_english_in_use) else null
                                if (line != null) { Rule(); Entry(line, action = { open(Page.Labs) }, titleLines = 3) }
                            }
                        }

                        // 3. Remote PC GPU
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_remote_gpu))
                            Card {
                                val pcStatusNote = when (val h = pcGpuHealth) {
                                    is BridgeHealth.Ok -> stringResource(R.string.pc_gpu_status_connected, h.detail)
                                    is BridgeHealth.Failed -> stringResource(R.string.pc_gpu_status_offline, h.reason)
                                    null -> stringResource(R.string.pc_gpu_subtitle)
                                }
                                val ledColor = when {
                                    pcGpuHealth is BridgeHealth.Ok -> HexLedGreen
                                    pcGpuHealth is BridgeHealth.Failed -> HexLedRed
                                    else -> colorResource(R.color.quiet)
                                }
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable(role = Role.Button) { pcGpuParent = Page.Dictation; open(Page.PcGpu) }
                                        .heightIn(min = 56.dp)
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Box(Modifier.size(10.dp).clip(CircleShape).background(ledColor))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Label(stringResource(R.string.pc_gpu_title), weight = FontWeight.Medium)
                                        Label(pcStatusNote, size = 13, muted = true, lines = 2)
                                    }
                                    if (remoteBridgeEnabled && pcGpuHealth is BridgeHealth.Ok) {
                                        StatusBadge("On", BadgeTone.Success)
                                    }
                                    Label("›", muted = true, size = 22)
                                }
                            }
                        }

                        // 4. Style & Cleanup
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_style_cleanup))
                            Card {
                                Entry(
                                    stringResource(R.string.post_processing_title),
                                    stringResource(R.string.post_processing_note),
                                    value = if (postProcConfig.enabled) "${postProcConfig.regexRules.count { it.enabled }} rules" else "Off",
                                    action = { open(Page.PostProcessing) }
                                )
                                Rule()
                                Entry(
                                    stringResource(R.string.settings_style),
                                    value = stringResource(style.label),
                                    action = { open(Page.Styles) }
                                )
                                Rule()
                                Toggle(stringResource(R.string.settings_translate), stringResource(when {
                                    !translatable -> R.string.settings_translate_needs_spanish
                                    listening -> R.string.settings_translate_heard
                                    else -> R.string.settings_translate_detail
                                }), translate, noteLines = 3) { speech.translation = it }
                                Rule()
                                Toggle(stringResource(R.string.settings_clean),
                                    stringResource(if (cleanAvailable) R.string.settings_clean_detail else R.string.settings_clean_unavailable),
                                    clean && cleanAvailable, enabled = cleanAvailable) { speech.clean = it }
                            }
                        }

                        // 5. Formatting & Vocabulary
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_formatting_vocab))
                            Card {
                                val fmtCount = listOf(lowercase, formatLists, spokenPunctuation, endWithPeriod).count { it }
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable(role = Role.Button) { formattingExpanded = !formattingExpanded }
                                        .heightIn(min = 52.dp)
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Label(stringResource(R.string.engine_formatting_title), weight = FontWeight.Medium)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        BasicText(
                                            stringResource(R.string.engine_formatting_count, fmtCount),
                                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = colorResource(R.color.quiet))
                                        )
                                        Label(if (formattingExpanded) "−" else "+", size = 18, muted = true)
                                    }
                                }
                                AnimatedVisibility(
                                    visible = formattingExpanded,
                                    enter = expandVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) + fadeIn(),
                                    exit = shrinkVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) + fadeOut()
                                ) {
                                    Column {
                                        Rule(); Toggle(stringResource(R.string.dictation_lowercase), stringResource(R.string.dictation_lowercase_detail),
                                            lowercase) { speech.lowercase = it }
                                        Rule(); Toggle(stringResource(R.string.dictation_format_lists), stringResource(R.string.dictation_format_lists_detail),
                                            formatLists) { speech.formatLists = it }
                                        Rule(); Toggle(stringResource(R.string.dictation_spoken_punctuation), stringResource(R.string.dictation_spoken_punctuation_detail),
                                            spokenPunctuation) { speech.spokenPunctuation = it }
                                        Rule(); Toggle(stringResource(R.string.dictation_end_with_period), stringResource(R.string.dictation_end_with_period_detail),
                                            endWithPeriod) { speech.endWithPeriod = it }
                                    }
                                }
                                Rule()
                                Toggle(stringResource(R.string.dictation_vocabulary), stringResource(R.string.dictation_vocabulary_detail),
                                    customVocabulary) { speech.customVocabulary = it }
                                if (customVocabulary) {
                                    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                                        HexMultilineField(
                                            value = vocabularyDraft,
                                            placeholder = stringResource(R.string.dictation_vocabulary_hint),
                                            onValueChange = {
                                                vocabularyDraft = it; speech.vocabularyTerms = it.split('\n'); words.edited()
                                            }
                                        )
                                    }
                                }
                                WordsRows(speech, words, revision, customVocabulary, { open(Page.Replacements) }, { open(Page.WordsFile) })
                            }
                        }
                    }
                    Page.PcGpu -> {
                        val savedUrl = remember(revision) { speech.remoteBridgeUrl.trim() }
                        val savedToken = remember(revision) { speech.remoteBridgeToken.trim() }
                        val isPaired = savedUrl.isNotBlank() && savedToken.isNotBlank()
                        val displayHost = savedUrl.removePrefix("http://").removePrefix("https://")
                        val statusDot = when {
                            pcGpuHealth is BridgeHealth.Ok -> HexLedGreen
                            pcGpuChecking -> HexLedAmber
                            pcGpuHealth is BridgeHealth.Failed -> HexLedRed
                            else -> colorResource(R.color.quiet)
                        }
                        val statusLabel = when {
                            pcGpuChecking -> stringResource(R.string.pc_gpu_status_checking)
                            pcGpuHealth is BridgeHealth.Ok -> stringResource(R.string.pc_gpu_status_connected, (pcGpuHealth as BridgeHealth.Ok).detail)
                            pcGpuHealth is BridgeHealth.Failed -> stringResource(R.string.pc_gpu_status_offline, (pcGpuHealth as BridgeHealth.Failed).reason)
                            else -> stringResource(R.string.pc_gpu_status_not_configured)
                        }

                        if (isPaired) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SectionHeader(stringResource(R.string.section_connection))
                                Card {
                                    Row(
                                        Modifier.fillMaxWidth().padding(16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Box(Modifier.size(10.dp).clip(CircleShape).background(statusDot))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Label(statusLabel, weight = FontWeight.SemiBold, lines = 2)
                                            BasicText(
                                                displayHost,
                                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, color = colorResource(R.color.quiet)),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Rule()
                                    Toggle(
                                        stringResource(R.string.pc_gpu_enable),
                                        null,
                                        remoteBridgeEnabled,
                                        noteLines = 2
                                    ) { on ->
                                        speech.remoteBridgeEnabled = on
                                        if (on) probePcGpu(savedUrl, savedToken)
                                    }
                                    if (remoteBridgeEnabled) {
                                        Rule()
                                        Box(Modifier.fillMaxWidth().padding(14.dp)) {
                                            InlineLanguagePicker(
                                                selected = selectedLanguage,
                                                onSelect = { speech.language = it }
                                            )
                                        }
                                    }
                                    Rule()
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        PillButton(
                                            text = stringResource(if (pcGpuChecking) R.string.bridge_testing else R.string.bridge_test),
                                            primary = false,
                                            enabled = !pcGpuChecking,
                                            mod = Modifier.weight(1f)
                                        ) { probePcGpu(savedUrl, savedToken) }
                                        PillButton(
                                            text = stringResource(R.string.pc_gpu_disconnect),
                                            primary = false,
                                            mod = Modifier.weight(1f)
                                        ) { disconnectPcGpu() }
                                    }
                                }
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SectionHeader(stringResource(R.string.section_quick_pair))
                                Card {
                                    Column(
                                        Modifier.fillMaxWidth().padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            PillButton(
                                                text = stringResource(if (pairDiscovering) R.string.quick_pair_searching else R.string.quick_pair_find_pc),
                                                primary = true,
                                                enabled = !pairDiscovering && pairWaiting == null,
                                                mod = Modifier.weight(1f)
                                            ) { startFindMyPc() }
                                            PillButton(
                                                text = stringResource(R.string.quick_pair_scan_qr),
                                                primary = false,
                                                enabled = !pairDiscovering,
                                                mod = Modifier.weight(1f)
                                            ) { startQrScan() }
                                        }
                                        val waiting = pairWaiting
                                        if (waiting != null) {
                                            Column(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(colorResource(R.color.page))
                                                    .border(1.dp, colorResource(R.color.rule), RoundedCornerShape(12.dp))
                                                    .padding(14.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Label(stringResource(R.string.quick_pair_waiting, waiting.host), weight = FontWeight.SemiBold)
                                                Label(waiting.code, size = 26, weight = FontWeight.Bold)
                                                Label(stringResource(R.string.quick_pair_code_note), size = 12, muted = true, lines = 2)
                                                Box(Modifier.padding(top = 4.dp)) {
                                                    PillButton(
                                                        text = stringResource(R.string.quick_pair_cancel),
                                                        primary = false
                                                    ) { pairWaiting = null }
                                                }
                                            }
                                        } else if (discoveredPcs.isNotEmpty()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                discoveredPcs.forEach { pc ->
                                                    Row(
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .clip(RoundedCornerShape(12.dp))
                                                            .background(colorResource(R.color.page))
                                                            .border(1.dp, colorResource(R.color.rule), RoundedCornerShape(12.dp))
                                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                    ) {
                                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                            Label(pc.host, weight = FontWeight.SemiBold)
                                                            Label(pc.preferredUrl, size = 12, muted = true)
                                                        }
                                                        PillButton(
                                                            text = stringResource(R.string.quick_pair_connect),
                                                            primary = true,
                                                            enabled = !pairDiscovering
                                                        ) { startPairWithPc(pc) }
                                                    }
                                                }
                                            }
                                        }
                                        val statusMessage = pairMessage ?: if (waiting == null && discoveredPcs.isEmpty()) {
                                            stringResource(R.string.quick_pair_hint)
                                        } else {
                                            null
                                        }
                                        if (statusMessage != null) {
                                            Label(
                                                statusMessage,
                                                size = 13,
                                                muted = true,
                                                lines = 3
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_bridge_server))
                            Card {
                                if (isPaired) {
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .clickable(role = Role.Button) {
                                                bridgeServerExpanded = !bridgeServerExpanded
                                                if (bridgeServerExpanded) {
                                                    bridgeUrlDraft = savedUrl
                                                    bridgeTokenDraft = savedToken
                                                    pcGpuDraftResult = null
                                                }
                                            }
                                            .heightIn(min = 52.dp)
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Label(stringResource(R.string.section_bridge_server), weight = FontWeight.Medium)
                                            BasicText(
                                                displayHost,
                                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = colorResource(R.color.quiet)),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Label(
                                            stringResource(if (bridgeServerExpanded) R.string.pc_gpu_hide_server else R.string.pc_gpu_edit_server),
                                            size = 13,
                                            weight = FontWeight.SemiBold,
                                            muted = true
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visible = !isPaired || bridgeServerExpanded,
                                    enter = expandVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) + fadeIn(),
                                    exit = shrinkVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) + fadeOut()
                                ) {
                                    Column {
                                        if (isPaired) Rule()
                                        Column(
                                            Modifier.fillMaxWidth().padding(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(14.dp)
                                        ) {
                                            HexFormField(
                                                label = stringResource(R.string.bridge_url_label),
                                                value = bridgeUrlDraft,
                                                placeholder = stringResource(R.string.bridge_url_hint),
                                                onValueChange = { bridgeUrlDraft = it; pcGpuDraftResult = null; pcGpuUrlError = false }
                                            )
                                            HexFormField(
                                                label = stringResource(R.string.bridge_token_label),
                                                value = bridgeTokenDraft,
                                                placeholder = stringResource(R.string.bridge_token_hint),
                                                onValueChange = { bridgeTokenDraft = it; pcGpuDraftResult = null },
                                                secret = true
                                            )
                                            val draftRes = pcGpuDraftResult
                                            if (draftRes != null) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Box(
                                                        Modifier.size(8.dp).clip(CircleShape)
                                                            .background(if (draftRes is BridgeHealth.Ok) HexLedGreen else HexLedRed)
                                                    )
                                                    Label(
                                                        text = when (draftRes) {
                                                            is BridgeHealth.Ok -> stringResource(R.string.pc_gpu_test_ok, draftRes.detail)
                                                            is BridgeHealth.Failed -> stringResource(R.string.pc_gpu_test_failed, draftRes.reason)
                                                        },
                                                        size = 12,
                                                        muted = true,
                                                        lines = 2
                                                    )
                                                }
                                            }
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                PillButton(
                                                    text = stringResource(if (pcGpuDraftTesting) R.string.bridge_testing else R.string.pc_gpu_test_only),
                                                    primary = false,
                                                    enabled = !pcGpuDraftTesting && !pcGpuConnecting,
                                                    mod = Modifier.weight(1f)
                                                ) { testDraftOnly(bridgeUrlDraft, bridgeTokenDraft) }
                                                PillButton(
                                                    text = stringResource(
                                                        when {
                                                            pcGpuConnecting -> R.string.pc_gpu_connecting
                                                            isPaired -> R.string.pc_gpu_save_connect
                                                            else -> R.string.pc_gpu_connect
                                                        }
                                                    ),
                                                    primary = true,
                                                    enabled = !pcGpuConnecting && !pcGpuDraftTesting,
                                                    mod = Modifier.weight(1f)
                                                ) { connectWithDraft(bridgeUrlDraft, bridgeTokenDraft) }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_offline_backup))
                            Card {
                                ChoiceRow(
                                    title = stringResource(R.string.bridge_fallback_local),
                                    note = stringResource(R.string.bridge_fallback_local_detail),
                                    selected = remoteFallback == RemoteFallback.Local,
                                    onClick = { speech.remoteFallback = RemoteFallback.Local }
                                )
                                Rule()
                                ChoiceRow(
                                    title = stringResource(R.string.bridge_fallback_elevenlabs),
                                    note = stringResource(R.string.bridge_fallback_elevenlabs_detail),
                                    selected = remoteFallback == RemoteFallback.ElevenLabs,
                                    onClick = { speech.remoteFallback = RemoteFallback.ElevenLabs }
                                )
                                if (remoteFallback == RemoteFallback.ElevenLabs) {
                                    Rule()
                                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                        HexFormField(
                                            label = stringResource(R.string.bridge_elevenlabs_key_label),
                                            value = elevenLabsKeyDraft,
                                            placeholder = stringResource(R.string.bridge_elevenlabs_key_hint),
                                            onValueChange = { elevenLabsKeyDraft = it; speech.elevenLabsApiKey = it },
                                            secret = true
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Page.PostProcessing -> {
                        val hasPairedPc = speech.remoteBridgeUrl.isNotBlank() && speech.remoteBridgeToken.isNotBlank()
                        if (hasPairedPc) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SectionHeader(stringResource(R.string.section_post_sync))
                                Card {
                                    Column(
                                        Modifier.fillMaxWidth().padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Label(
                                            postSyncMessage ?: stringResource(R.string.post_sync_hint),
                                            size = 13,
                                            muted = true,
                                            lines = 3
                                        )
                                        PillButton(
                                            text = stringResource(if (postSyncing) R.string.post_sync_running else R.string.post_sync_button),
                                            primary = true,
                                            enabled = !postSyncing,
                                            mod = Modifier.fillMaxWidth()
                                        ) { syncPostProcessingFromPc() }
                                    }
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_post_cleanup))
                            Card {
                                Toggle(
                                    stringResource(R.string.post_enable),
                                    stringResource(R.string.post_enable_detail),
                                    postProcConfig.enabled,
                                    noteLines = 2
                                ) { on -> updatePostProc(postProcConfig.copy(enabled = on)) }
                                if (postProcConfig.enabled) {
                                    Rule()
                                    Toggle(
                                        stringResource(R.string.post_clean_spacing),
                                        stringResource(R.string.post_clean_spacing_detail),
                                        postProcConfig.cleanSpacing,
                                        noteLines = 2
                                    ) { on -> updatePostProc(postProcConfig.copy(cleanSpacing = on)) }
                                    Rule()
                                    Toggle(
                                        stringResource(R.string.post_remove_fillers),
                                        stringResource(R.string.post_remove_fillers_detail),
                                        postProcConfig.removeFillers,
                                        noteLines = 2
                                    ) { on -> updatePostProc(postProcConfig.copy(removeFillers = on)) }
                                    if (postProcConfig.removeFillers) {
                                        Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                                            HexFormField(
                                                label = stringResource(R.string.post_fillers_label),
                                                value = postFillersDraft,
                                                placeholder = stringResource(R.string.post_fillers_hint),
                                                onValueChange = { raw ->
                                                    postFillersDraft = raw
                                                    val parsed = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                                                    updatePostProc(postProcConfig.copy(fillerWords = parsed))
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_post_rules))
                            Card {
                                postProcConfig.regexRules.forEachIndexed { idx, rule ->
                                    if (idx > 0) Rule()
                                    Toggle(
                                        rule.name,
                                        "${rule.pattern}  →  ${rule.replacement}",
                                        rule.enabled,
                                        noteLines = 2
                                    ) { on ->
                                        val updated = postProcConfig.regexRules.map {
                                            if (it.id == rule.id) it.copy(enabled = on) else it
                                        }
                                        updatePostProc(postProcConfig.copy(regexRules = updated))
                                    }
                                    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                                        PillButton(
                                            text = stringResource(R.string.post_rule_remove),
                                            primary = false
                                        ) {
                                            updatePostProc(
                                                postProcConfig.copy(
                                                    regexRules = postProcConfig.regexRules.filterNot { it.id == rule.id }
                                                )
                                            )
                                        }
                                    }
                                }
                                if (postProcConfig.regexRules.isNotEmpty()) Rule()
                                Column(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    HexFormField(
                                        label = stringResource(R.string.post_rule_name_label),
                                        value = newRuleName,
                                        placeholder = stringResource(R.string.post_rule_name_hint),
                                        onValueChange = { newRuleName = it }
                                    )
                                    HexFormField(
                                        label = stringResource(R.string.post_rule_pattern_label),
                                        value = newRulePattern,
                                        placeholder = stringResource(R.string.post_rule_pattern_hint),
                                        onValueChange = { newRulePattern = it }
                                    )
                                    HexFormField(
                                        label = stringResource(R.string.post_rule_replacement_label),
                                        value = newRuleReplacement,
                                        placeholder = stringResource(R.string.post_rule_replacement_hint),
                                        onValueChange = { newRuleReplacement = it }
                                    )
                                    PillButton(
                                        text = stringResource(R.string.post_rule_add),
                                        primary = true,
                                        enabled = newRulePattern.isNotBlank(),
                                        mod = Modifier.fillMaxWidth()
                                    ) {
                                        val created = PostProcessingStore.newRule(newRuleName, newRulePattern, newRuleReplacement)
                                        updatePostProc(postProcConfig.copy(regexRules = postProcConfig.regexRules + created))
                                        newRuleName = ""
                                        newRulePattern = ""
                                        newRuleReplacement = ""
                                    }
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_post_preview))
                            Card {
                                Column(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    HexFormField(
                                        label = stringResource(R.string.post_preview_input_label),
                                        value = previewInput,
                                        placeholder = "tipo, bid 1278  .",
                                        onValueChange = { previewInput = it }
                                    )
                                    val previewOut = remember(previewInput, postProcConfig) {
                                        PostProcessor.apply(previewInput, postProcConfig)
                                    }
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colorResource(R.color.page))
                                            .border(1.dp, colorResource(R.color.rule), RoundedCornerShape(10.dp))
                                            .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Label(stringResource(R.string.post_preview_output_label), size = 11, muted = true)
                                        Label(previewOut, size = 14, weight = FontWeight.Medium, lines = 4)
                                    }
                                }
                            }
                        }
                    }
                    Page.History -> {
                        val hasPairedPc = speech.remoteBridgeUrl.isNotBlank() && speech.remoteBridgeToken.isNotBlank()
                        val filteredItems = remember(phoneHistory, pcHistory, historyFilter) {
                            DictationHistoryStore.mergeAndFilter(phoneHistory, pcHistory, historyFilter)
                        }
                        val filterOptions = listOf(
                            HistoryFilter.All to stringResource(R.string.history_filter_all),
                            HistoryFilter.Phone to stringResource(R.string.history_filter_phone),
                            HistoryFilter.Pc to stringResource(R.string.history_filter_pc),
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SegmentedToggle(
                                options = filterOptions,
                                selected = historyFilter,
                                onSelect = { historyFilter = it }
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                PillButton(
                                    text = stringResource(if (historyLoadingPc) R.string.history_refreshing else R.string.history_refresh),
                                    primary = false,
                                    enabled = !historyLoadingPc,
                                    mod = Modifier.weight(1f)
                                ) { refreshUnifiedHistory() }
                                if (phoneHistory.isNotEmpty() && historyFilter != HistoryFilter.Pc) {
                                    PillButton(
                                        text = stringResource(R.string.history_clear_phone),
                                        primary = false,
                                        mod = Modifier.weight(1f)
                                    ) {
                                        DictationHistoryStore.clear(context)
                                        phoneHistory = emptyList()
                                    }
                                }
                            }
                        }

                        if (!hasPairedPc && historyFilter != HistoryFilter.Phone) {
                            Card {
                                Row(
                                    Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Label(
                                        stringResource(R.string.history_pc_not_paired),
                                        size = 13,
                                        muted = true,
                                        lines = 2,
                                        mod = Modifier.weight(1f)
                                    )
                                    PillButton(
                                        text = stringResource(R.string.pc_gpu_connect),
                                        primary = true
                                    ) { pcGpuParent = Page.History; open(Page.PcGpu) }
                                }
                            }
                        } else if (historyPcError != null && historyFilter != HistoryFilter.Phone) {
                            Card {
                                Row(
                                    Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(Modifier.size(8.dp).clip(CircleShape).background(HexLedAmber))
                                    Label(
                                        stringResource(R.string.history_pc_offline, historyPcError!!),
                                        size = 12,
                                        muted = true,
                                        lines = 2
                                    )
                                }
                            }
                        }

                        if (filteredItems.isEmpty()) {
                            Card {
                                Box(Modifier.fillMaxWidth().padding(20.dp)) {
                                    val emptyText = when (historyFilter) {
                                        HistoryFilter.All -> stringResource(R.string.history_empty_all)
                                        HistoryFilter.Phone -> stringResource(R.string.history_empty_phone)
                                        HistoryFilter.Pc -> stringResource(R.string.history_empty_pc)
                                    }
                                    Label(emptyText, size = 14, muted = true, lines = 3)
                                }
                            }
                        } else {
                            Card {
                                filteredItems.forEachIndexed { idx, item ->
                                    if (idx > 0) Rule()
                                    val badgeText = when (item.source) {
                                        HistorySource.PhoneLocal -> stringResource(R.string.history_source_phone)
                                        HistorySource.PhonePcGpu -> stringResource(R.string.history_source_phone_gpu)
                                        HistorySource.PhoneCloud -> stringResource(R.string.history_source_phone_cloud)
                                        HistorySource.DesktopPc -> stringResource(R.string.history_source_pc)
                                    }
                                    val isCopied = copiedHistoryId == item.id
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) {
                                                val cm = context.getSystemService(ClipboardManager::class.java)
                                                cm?.setPrimaryClip(hexClip("Hex dictation", item.text))
                                                copiedHistoryId = item.id
                                            }
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Box(
                                                    Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(
                                                            if (item.source == HistorySource.DesktopPc)
                                                                colorResource(R.color.ink).copy(alpha = 0.10f)
                                                            else
                                                                colorResource(R.color.page)
                                                        )
                                                        .border(1.dp, colorResource(R.color.rule), RoundedCornerShape(6.dp))
                                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                                ) {
                                                    BasicText(
                                                        badgeText,
                                                        style = TextStyle(
                                                            fontFamily = FontFamily.Monospace,
                                                            fontSize = 10.5.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = colorResource(R.color.ink)
                                                        )
                                                    )
                                                }
                                                if (!item.detail.isNullOrBlank()) {
                                                    BasicText(
                                                        item.detail,
                                                        style = TextStyle(
                                                            fontSize = 11.5.sp,
                                                            color = colorResource(R.color.quiet)
                                                        ),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            BasicText(
                                                if (isCopied) stringResource(R.string.history_copied) else formatRelativeTime(item.timestampMs),
                                                style = TextStyle(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.sp,
                                                    fontWeight = if (isCopied) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = if (isCopied) HexLedGreen else colorResource(R.color.quiet)
                                                )
                                            )
                                        }
                                        Label(item.text, size = 14, lines = 5)
                                    }
                                }
                            }
                        }
                    }
                    Page.Keyboard -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_layout_size))
                            Card {
                                Entry(stringResource(R.string.settings_keyboard_layout),
                                    if (selectedLayout == null) stringResource(R.string.settings_layout_follows, automatic.label) else null,
                                    selectedLayout?.label ?: stringResource(R.string.settings_automatic), { open(Page.Layout) })
                                Rule()
                                Entry(stringResource(R.string.settings_keyboard_height),
                                    value = if (customHeight != null) stringResource(R.string.custom_height_percent, customHeight) else stringResource(height.label),
                                    action = { open(Page.Height) })
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_typing))
                            Card {
                                Toggle(stringResource(R.string.settings_auto_capitalisation), stringResource(R.string.settings_auto_capitalisation_detail),
                                    autoCapitalize) { typing.autoCapitalize = it }
                                Rule(); Toggle(stringResource(R.string.settings_autocorrect), stringResource(R.string.settings_autocorrect_detail), autocorrect) { typing.autocorrect = it }
                                if (autocorrect) { Rule(); Toggle(stringResource(R.string.settings_spatial), stringResource(R.string.settings_spatial_detail), spatial) { typing.spatial = it } }
                                Rule(); Toggle(stringResource(R.string.settings_swipe), stringResource(R.string.settings_swipe_detail), swipe) { typing.swipe = it }
                                Rule(); Toggle(stringResource(R.string.settings_swear_words), stringResource(R.string.settings_swear_words_detail), swearWords) { typing.suggestSwearWords = it }
                                Rule(); Entry(stringResource(R.string.settings_personal_dictionary), stringResource(R.string.settings_personal_dictionary_detail), "↗",
                                    { try { context.startActivity(Intent(Settings.ACTION_USER_DICTIONARY_SETTINGS)) } catch (_: android.content.ActivityNotFoundException) {} })
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_feedback))
                            Card {
                                Toggle(stringResource(R.string.settings_popups), stringResource(R.string.settings_popups_detail), popups) { typing.popups = it }
                                Rule(); Toggle(stringResource(R.string.settings_haptics), stringResource(R.string.settings_haptics_detail), haptics) { typing.haptics = it }
                            }
                        }
                        // With Labs › Keyboard › Test keyboard on Home, the field is on Home instead.
                        if (!testOnHome) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SectionHeader(stringResource(R.string.section_test_keyboard))
                                PracticeCard(practice) { practice = it }
                            }
                        }
                    }
                    Page.Privacy -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_privacy_guarantee))
                            Card {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Box(
                                            Modifier.size(32.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(colorResource(R.color.page))
                                                .border(1.dp, colorResource(R.color.rule), RoundedCornerShape(10.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Image(painterResource(R.drawable.ic_lock_outline), null, Modifier.size(18.dp),
                                                colorFilter = ColorFilter.tint(colorResource(R.color.ink)))
                                        }
                                        Label(stringResource(R.string.settings_privacy_line), weight = FontWeight.SemiBold, lines = Int.MAX_VALUE, mod = Modifier.weight(1f))
                                    }
                                    Label(stringResource(R.string.settings_privacy_detail), muted = true, size = 14, lines = Int.MAX_VALUE)
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_privacy_labs))
                            Label(stringResource(R.string.settings_privacy_labs), muted = true, size = 13, lines = Int.MAX_VALUE,
                                mod = Modifier.padding(horizontal = 6.dp))
                            Card {
                                listOf(R.string.learn_fixes to R.string.settings_privacy_lab_fixes,
                                    R.string.adaptive_touch to R.string.settings_privacy_lab_touch,
                                    R.string.fast_taps to R.string.settings_privacy_lab_fast_taps,
                                    R.string.pick_model to R.string.settings_privacy_lab_model,
                                    R.string.clipboard_history to R.string.settings_privacy_lab_clipboard,
                                    R.string.imported_words to R.string.settings_privacy_lab_words,
                                    R.string.learn_words to R.string.settings_privacy_lab_learned).forEachIndexed { i, (name, keeps) ->
                                    if (i != 0) Rule()
                                    Entry(stringResource(name), stringResource(keeps), titleLines = Int.MAX_VALUE, noteLines = Int.MAX_VALUE)
                                }
                            }
                            Column(Modifier.padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Label(stringResource(R.string.settings_privacy_speech_requests), muted = true, size = 13, lines = Int.MAX_VALUE)
                                Label(stringResource(R.string.settings_privacy_speech_recognizer), muted = true, size = 13, lines = Int.MAX_VALUE)
                                Label(stringResource(R.string.settings_privacy_feedback), muted = true, size = 13, lines = Int.MAX_VALUE)
                                stringResource(R.string.settings_privacy_updates).takeIf { it.isNotEmpty() }?.let {
                                    Label(it, muted = true, size = 13, lines = Int.MAX_VALUE)
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(stringResource(R.string.section_privacy_legal))
                            Card {
                                Entry(stringResource(R.string.settings_privacy_policy), action = { open(Page.Policy) })
                                Rule(); Entry(stringResource(R.string.settings_licences), action = { open(Page.Licences) })
                            }
                        }
                    }
                    Page.Feedback -> FeedbackForm(done = { open(Page.Home) })
                    Page.Diagnostics -> if (BuildConfig.DIAGNOSTICS) DiagnosticsPage()
                    Page.Replacements -> WordReplacementsPage(speech, words, revision)
                    Page.WordsFile -> WordsFilePage(speech, words, revision)
                    Page.Labs -> {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionHeader(stringResource(R.string.labs_dictation))
                            Card {
                                val size = ModelStore.english.megabytes
                                                // Its line says what the download is and what stays as it was, and is never cut off, however
                                // large the font.
                                Toggle(stringResource(R.string.fast_english), stringResource(R.string.fast_english_detail, size),
                                    fastEnglish, noteLines = Int.MAX_VALUE) {
                                    speech.fastEnglish = it
                                    // Off is the person's choice: Labs › Pick the English model for this phone never turns it
                                    // on again.
                                    speech.fastEnglishOffByHand = ModelChoice.offByHandWhenFasterEnglishTurned(it, speech.fastEnglishOffByHand)
                                    // Off stops a download under way and drops its partial file; a finished one stays
                                    // until Delete download.
                                    if (!it && english != ModelStore.State.Ready) ModelStore.english.delete(context)
                                }
                                if (fastEnglish) {
                                    Rule()
                                    // The download starts on this tap, with its size on the row, or by itself when Labs › Pick the
                                    // English model for this phone chose it. Like the first model's, it waits for Wi-Fi on a
                                    // network that charges for data, unless the person taps Use mobile data.
                                    when (english) {
                                        ModelStore.State.Available -> Entry(stringResource(R.string.fast_english_download, size), value = "",
                                            action = { ModelStore.english.download(context) })
                                        ModelStore.State.WaitingForWifi -> Entry(stringResource(R.string.fast_english_waiting_wifi, size),
                                            value = stringResource(R.string.model_use_mobile_data), action = { ModelStore.english.useMobileData(context) }, titleLines = 2)
                                        is ModelStore.State.Loading -> Entry(stringResource(R.string.fast_english_loading, size, english.percent))
                                        is ModelStore.State.Retry -> Entry(stringResource(fastEnglishProblem(english.problem)),
                                            value = stringResource(R.string.model_try_again), action = { ModelStore.english.download(context) })
                                        ModelStore.State.Ready -> Entry(stringResource(R.string.fast_english_ready, size),
                                            value = stringResource(R.string.fast_english_delete),
                                            action = {
                                                ModelStore.english.delete(context); speech.fastEnglish = false
                                                speech.fastEnglishOffByHand = ModelChoice.offByHandWhenFasterEnglishTurned(false, speech.fastEnglishOffByHand)
                                            })
                                    }
                                }
                                Rule()
                                // Labs › Pick the English model for this phone: off, nothing is measured or kept, and turning it
                                // off deletes its numbers. A setting or download it already made stays, as an ordinary one.
                                // On is a new request: an earlier by-hand off of faster English dictation no longer holds it.
                                Toggle(stringResource(R.string.pick_model), stringResource(R.string.pick_model_detail, size),
                                    pickModel, noteLines = Int.MAX_VALUE) {
                                    speech.fastEnglishOffByHand = ModelChoice.offByHandWhenLabTurned(it, speech.fastEnglishOffByHand)
                                    speech.pickModel = it
                                    if (!it) ModelChoiceStore(context).clear()
                                }
                                Rule()
                                // Labs › Automatic listens for the language: off, Automatic dictates in one language, as before.
                                Toggle(stringResource(R.string.listen_for_language), stringResource(R.string.listen_for_language_detail),
                                    listenForLanguage, noteLines = Int.MAX_VALUE) { speech.listenForLanguage = it }
                                Rule()
                                // Labs › Learn from my fixes: off, the keyboard tracks nothing, applies nothing and
                                // offers no hints; on, the learned word pairs are listed with a switch each.
                                Toggle(stringResource(R.string.learn_fixes), stringResource(R.string.learn_fixes_detail),
                                    learnFixes, noteLines = Int.MAX_VALUE) {
                                    speech.learnFixes = it
                                    if (!it) forgetting = false
                                }
                                if (learnFixes) {
                                    if (learnedFixes.isEmpty()) {
                                        Rule()
                                        Label(stringResource(R.string.learn_fixes_empty), muted = true, size = 13,
                                            lines = Int.MAX_VALUE, mod = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                                    } else {
                                        learnedFixes.forEach { fix ->
                                            Rule()
                                            Toggle(fix.heard + " → " + fix.meant,
                                                stringResource(R.string.learn_fixes_count, fix.count),
                                                fix.id !in disabledFixes) { on -> fixStore.disable(fix.id, !on) }
                                        }
                                    }
                                }
                                if (learnFixes || storedFixes) {
                                    Rule()
                                    if (forgetting) {
                                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                            .padding(start = 16.dp, end = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically) {
                                            Label(stringResource(R.string.learn_fixes_delete_confirm), size = 14,
                                                lines = 2, mod = Modifier.weight(1f))
                                            Action(stringResource(R.string.learn_fixes_cancel)) { forgetting = false }
                                            Action(stringResource(R.string.learn_fixes_delete_action)) {
                                                fixStore.clear(); AdaptiveTouchStore.clear(context); typing.forgetFastTapsGain()
                                                forgetting = false
                                            }
                                        }
                                    } else {
                                        Entry(stringResource(R.string.learn_fixes_delete), action = { forgetting = true })
                                    }
                                }
                                Rule()
                                Toggle(stringResource(R.string.quick_dictation), stringResource(R.string.quick_dictation_detail),
                                    quickDictation, noteLines = Int.MAX_VALUE) {
                                    QuickDictation.setEnabled(context, it); quickDictation = it
                                }
                                Rule()
                                Toggle(stringResource(R.string.speech_recognizer), stringResource(R.string.speech_recognizer_detail),
                                    speechRecognizer, noteLines = Int.MAX_VALUE) {
                                    SpeechRecognizerLab.setEnabled(context, it); speechRecognizer = it
                                }
                                Rule()
                                // Labs › Dictation sounds: off, dictation is silent and no sound is loaded.
                                DictationSoundRows(dictationSounds, soundSet, { speech.dictationSounds = it }) { open(Page.Sounds) }
                            }
                            SectionHeader(stringResource(R.string.labs_output))
                            Card {
                                Toggle(stringResource(R.string.signature), stringResource(R.string.signature_detail),
                                    signature) { speech.signature = it }
                                if (signature) {
                                    Rule()
                                    val problem = Signature.textProblem(signatureDraft)
                                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        HexFormField(
                                            label = stringResource(R.string.signature),
                                            value = signatureDraft,
                                            placeholder = Signature.DEFAULT_TEXT,
                                            onValueChange = {
                                                signatureDraft = it
                                                if (Signature.textProblem(it) == null) speech.signatureText = it.trim()
                                            }
                                        )
                                        if (problem != null) Label(stringResource(when (problem) {
                                            Signature.Problem.Line -> R.string.signature_one_line
                                            Signature.Problem.Length -> R.string.signature_too_long
                                        }), size = 13, muted = true)
                                    }
                                    Rule()
                                    Toggle(stringResource(R.string.signature_same_line), null,
                                        signatureSameLine) { speech.signatureSameLine = it }
                                }
                            }
                            SectionHeader(stringResource(R.string.labs_keyboard))
                            Card {
                                HardwareKeyboardRows(typing, revision) { open(Page.HardwareShortcuts) }
                                Rule()
                                Toggle(stringResource(R.string.letter_symbols), stringResource(R.string.letter_symbols_detail),
                                    letterSymbols) { typing.letterSymbols = it }
                                Rule()
                                Toggle(stringResource(R.string.number_row), stringResource(R.string.number_row_detail),
                                    numberRow) { typing.numberRow = it }
                                Rule()
                                Toggle(stringResource(R.string.local_currency), stringResource(R.string.local_currency_detail),
                                    localCurrency) { typing.localCurrency = it }
                                Rule()
                                Toggle(stringResource(R.string.emoji_suggestions), stringResource(R.string.emoji_suggestions_detail),
                                    emojiSuggestions) { typing.emojiSuggestions = it }
                                Rule()
                                // Labs › Keyboard › Emoji search: off, the emoji panel has no search bar.
                                Toggle(stringResource(R.string.emoji_search), stringResource(R.string.emoji_search_detail),
                                    emojiSearch) { typing.emojiSearch = it }
                                Rule()
                                // Labs › Keyboard › Emoji favourites: off, the panel is the picker's alone and no pins are read.
                                Toggle(stringResource(R.string.emoji_favourites), stringResource(R.string.emoji_favourites_detail),
                                    emojiFavourites, noteLines = Int.MAX_VALUE) { typing.emojiFavourites = it }
                                Rule()
                                Toggle(stringResource(R.string.keyboard_tools), stringResource(R.string.keyboard_tools_detail),
                                    keyboardTools) { typing.keyboardTools = it }
                                Rule()
                                // Labs › Keyboard › Keyboard tools between words: needs Keyboard tools; off, the strip is as before.
                                Toggle(stringResource(R.string.tools_between_words), stringResource(R.string.tools_between_words_detail),
                                    toolsBetweenWords, noteLines = Int.MAX_VALUE) { typing.toolsBetweenWords = it }
                                Rule()
                                Toggle(stringResource(R.string.smart_quotes), stringResource(R.string.smart_quotes_detail),
                                    smartQuotes) { typing.smartQuotes = it }
                                Rule()
                                Toggle(stringResource(R.string.swipe_delete_letters), stringResource(R.string.swipe_delete_letters_detail),
                                    swipeDeleteLetters) { typing.swipeDeleteLetters = it }
                                Rule()
                                DeleteWordsRows(typing, revision)
                                Rule()
                                // Labs › Keyboard › Hold delay: Default is today's timing, so it is the lab off.
                                Entry(stringResource(R.string.hold_delay), stringResource(R.string.hold_delay_detail),
                                    value = if (holdDelay == HoldDelay.Custom) stringResource(R.string.hold_delay_millis, typing.holdKeysMillis)
                                        else stringResource(holdDelay.label), action = { open(Page.HoldDelays) })
                                Rule()
                                // Labs › Keyboard › Hold space: Change language is what a hold has always done, so it is the lab off.
                                Entry(stringResource(R.string.hold_space), stringResource(R.string.hold_space_detail),
                                    value = stringResource(holdSpace.label), action = { open(Page.Holds) })
                                Rule()
                                ImportedWordsRows(typing, revision)
                                Rule()
                                Toggle(stringResource(R.string.marks_take_fix_space), stringResource(R.string.marks_take_fix_space_detail),
                                    marksTakeFixSpace) { typing.marksTakeFixSpace = it }
                                Rule()
                                Toggle(stringResource(R.string.marks_keep_space), stringResource(R.string.marks_keep_space_detail),
                                    marksKeepSpace) { typing.marksKeepSpace = it }
                                Rule()
                                Toggle(stringResource(R.string.hold_click), stringResource(R.string.hold_click_detail),
                                    holdClick) { typing.holdClick = it }
                                Rule()
                                Toggle(stringResource(R.string.slide_ticks), stringResource(R.string.slide_ticks_detail),
                                    slideTicks) { typing.slideTicks = it }
                                Rule()
                                Toggle(stringResource(R.string.closing_quote_takes_space), stringResource(R.string.closing_quote_takes_space_detail),
                                    closingQuoteTakesSpace) { typing.closingQuoteTakesSpace = it }
                                Rule()
                                Toggle(stringResource(R.string.swiftkey_layout), stringResource(R.string.swiftkey_layout_detail),
                                    swiftKeyLayout) { typing.swiftKeyLayout = it }
                                Rule()
                                Toggle(stringResource(R.string.compact_german), stringResource(R.string.compact_german_detail),
                                    compactGerman) { typing.compactGerman = it }
                                Rule()
                                Toggle(stringResource(R.string.hungarian_qwerty), stringResource(R.string.hungarian_qwerty_detail),
                                    hungarianQwerty) { typing.hungarianQwerty = it }
                                // Labs › Keyboard › Arabic layout: off, العربية is not listed in Keyboard › Keyboard layout,
                                // and a layout chosen before is kept until the lab is on again.
                                Toggle(stringResource(R.string.arabic_layout), stringResource(R.string.arabic_layout_detail),
                                    arabicLayout, noteLines = Int.MAX_VALUE) { typing.arabicLayout = it }
                                Rule()
                                // Labs › Keyboard › Korean layout (#4252): off, 한국어 is not listed in Keyboard › Keyboard
                                // layout, and a layout chosen before is kept until the lab is on again.
                                Toggle(stringResource(R.string.korean_layout), stringResource(R.string.korean_layout_detail),
                                    koreanLayout, noteLines = Int.MAX_VALUE) { typing.koreanLayout = it }
                                Rule()
                                Toggle(stringResource(R.string.learn_words), stringResource(R.string.learn_words_detail),
                                    learnWords) { typing.learnWords = it }
                                Rule()
                                // Labs › Keyboard › Looser fast taps: off, every tap is read with the same spread, nothing is tuned,
                                // and what it tuned is forgotten.
                                Toggle(stringResource(R.string.fast_taps), stringResource(R.string.fast_taps_detail),
                                    fastTaps, noteLines = Int.MAX_VALUE) { typing.fastTaps = it; if (!it) typing.forgetFastTapsGain() }
                                Rule()
                                Toggle(stringResource(R.string.letter_spaces), stringResource(R.string.letter_spaces_detail),
                                    letterSpaces) { typing.letterSpaces = it }
                                Rule()
                                Toggle(stringResource(R.string.shifted_words), stringResource(R.string.shifted_words_detail),
                                    shiftedWords) { typing.shiftedWords = it }
                                Rule()
                                // Labs › Keyboard › Adaptive touch: off, the keys read the drawn centres and learn nothing;
                                // what was learned stays on the phone until Reset touch learning or Delete what Hex learned.
                                Toggle(stringResource(R.string.adaptive_touch), stringResource(R.string.adaptive_touch_detail),
                                    adaptiveTouch, noteLines = Int.MAX_VALUE) { typing.adaptiveTouch = it }
                                touchStatus?.let { (taps, active) ->
                                    Label(if (active) stringResource(R.string.adaptive_touch_active) else stringResource(
                                        R.string.adaptive_touch_learning, minOf(taps, AdaptiveTouchModel.ACTIVE_TAPS), AdaptiveTouchModel.ACTIVE_TAPS),
                                        muted = true, size = 13, mod = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
                                }
                                if (adaptiveTouch || touchStored) {
                                    Rule()
                                    if (resettingTouch) {
                                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically) {
                                            Label(stringResource(R.string.adaptive_touch_reset_confirm), size = 14, lines = 2,
                                                mod = Modifier.weight(1f))
                                            Action(stringResource(R.string.learn_fixes_cancel)) { resettingTouch = false }
                                            Action(stringResource(R.string.adaptive_touch_reset_action)) {
                                                AdaptiveTouchStore.clear(context); resettingTouch = false
                                            }
                                        }
                                    } else {
                                        Entry(stringResource(R.string.adaptive_touch_reset), action = { resettingTouch = true })
                                    }
                                }
                                Rule()
                                // Labs › Keyboard › Clipboard history: off deletes every kept text at once, as its line says.
                                Toggle(stringResource(R.string.clipboard_history), stringResource(R.string.clipboard_history_detail),
                                    clipboardHistory, noteLines = Int.MAX_VALUE) {
                                    typing.clipboardHistory = it
                                    if (it) ClipboardHistory.begin(context) else ClipboardHistory.deleteAll(context)
                                }
                                Rule()
                                // Labs › Keyboard › Offer what I just copied: reads only what Clipboard history keeps.
                                Toggle(stringResource(R.string.offer_copied), stringResource(R.string.offer_copied_detail),
                                    offerCopied, noteLines = Int.MAX_VALUE) { typing.offerCopied = it }
                                Rule()
                                // Labs › Keyboard › Clipboard keys: off, the strip is as before; it never turns Clipboard history on.
                                Toggle(stringResource(R.string.clipboard_keys), stringResource(R.string.clipboard_keys_detail),
                                    clipboardKeys, noteLines = Int.MAX_VALUE) { typing.clipboardKeys = it }
                                Rule()
                                Toggle(stringResource(R.string.password_manager_suggestions),
                                    stringResource(R.string.password_manager_suggestions_detail),
                                    passwordManager) { typing.passwordManagerSuggestions = it }
                                Rule()
                                Toggle(stringResource(R.string.voice_only_mode), stringResource(R.string.voice_only_detail),
                                    voiceOnly, noteLines = Int.MAX_VALUE) {
                                    typing.voiceOnly = it; VoiceOnly.setEnabledFromSettings(context, it)
                                }
                                Rule()
                                Toggle(stringResource(R.string.speech_requests), stringResource(R.string.speech_requests_detail),
                                    speechRequests, noteLines = Int.MAX_VALUE) {
                                    SpeechRequests.setEnabled(context, it); speechRequests = it
                                }
                                Rule()
                                // Labs › Keyboard › Voice bar from the Hex menu: off, the Hex menu has no Voice only.
                                Toggle(stringResource(R.string.voice_bar_from_menu), stringResource(R.string.voice_bar_from_menu_detail),
                                    voiceBarFromMenu) { typing.voiceBarFromMenu = it }
                                Rule()
                                // Labs › Keyboard › Open as the voice bar: needs Voice bar from the Hex menu; off, the keys show as before.
                                Toggle(stringResource(R.string.voice_bar_first), stringResource(R.string.voice_bar_first_detail),
                                    voiceBarFirst, noteLines = Int.MAX_VALUE) { typing.voiceBarFirst = it }
                                Rule()
                                // Labs › Keyboard › Hex key on the left: off, the Hex key stays at the strip's right end.
                                Toggle(stringResource(R.string.hex_key_left), stringResource(R.string.hex_key_left_detail),
                                    hexKeyLeft) { typing.hexKeyLeft = it }
                                Rule()
                                // Labs › Keyboard › Volume in the Hex menu: off, the Hex menu has no Volume row.
                                Toggle(stringResource(R.string.volume_in_menu), stringResource(R.string.volume_in_menu_detail),
                                    volumeInMenu) { typing.volumeInMenu = it }
                                Rule()
                                // Labs › Keyboard › Recent languages first: off, the Language page keeps its fixed order.
                                Toggle(stringResource(R.string.recent_languages_first),
                                    stringResource(R.string.recent_languages_first_detail),
                                    recentLanguagesFirst) { typing.recentLanguagesFirst = it }
                                Rule()
                                // Labs › Keyboard › Key click volume: off, the keys click at the phone's own level.
                                KeyClickRows(typing, revision)
                                Rule()
                                // Labs › Keyboard › Keypress vibration strength: off, typing taps are the phone's usual tap.
                                KeyVibrationRows(typing, revision)
                                Rule()
                                // Labs › Keyboard › Custom height: off, the keys are Settings › Keyboard › Height's step.
                                CustomHeightRows(typing, revision)
                                Rule()
                                // Labs › Keyboard › Key colors: iPhone Hex's key themes, the keys only. Off, the keys are
                                // Automatic's whatever Color says; the choice is kept for the next time it is on.
                                Toggle(stringResource(R.string.key_colors), null, keyColors) { typing.keyColors = it }
                                if (keyColors) {
                                    Rule()
                                    Entry(stringResource(R.string.key_color), value = stringResource(keyColor.label),
                                        action = { open(Page.KeyColors) })
                                }
                                Rule()
                                Toggle(stringResource(R.string.test_keyboard_on_home), stringResource(R.string.test_keyboard_on_home_detail),
                                    testOnHome) { typing.testKeyboardOnHome = it }
                            }
                            // Hex Preview and debug builds only.
                            if (BuildConfig.DIAGNOSTICS) {
                                SectionHeader(stringResource(R.string.labs_troubleshooting))
                                Card {
                                    Entry(stringResource(R.string.diagnostics), stringResource(R.string.diagnostics_detail),
                                        action = { open(Page.Diagnostics) })
                                }
                            }
                        }
                    }
                    // Gboard's list of heights, Normal in the middle; the keyboard changes the next time it opens. With Labs ›
                    // Keyboard › Custom height on, a step moves its slider there, and the step at its percent is ticked.
                    Page.Height -> Card {
                        KeyboardHeight.entries.forEachIndexed { i, it ->
                            if (i != 0) Rule()
                            val ticked = if (customHeight != null) it.percent == customHeight else it == height
                            ChoiceRow(
                                title = stringResource(it.label),
                                selected = ticked,
                                onClick = {
                                    typing.height = it
                                    if (customHeight != null) typing.customHeightPercent = it.percent
                                    open(Page.Keyboard)
                                }
                            )
                        }
                    }
                    Page.KeyColors -> Card {
                        KeyColor.entries.forEachIndexed { i, it ->
                            if (i != 0) Rule()
                            ChoiceRow(
                                title = stringResource(it.label),
                                selected = it == keyColor,
                                onClick = { typing.keyColor = it; open(Page.Labs) }
                            )
                        }
                    }
                    Page.HoldDelays -> HoldDelayPage(typing, revision, holdDelay) { open(Page.Labs) }
                    Page.Holds -> Card {
                        HoldSpace.entries.forEachIndexed { i, it ->
                            if (i != 0) Rule()
                            ChoiceRow(
                                title = stringResource(it.label),
                                note = stringResource(it.detail),
                                selected = it == holdSpace,
                                onClick = { typing.holdSpace = it; open(Page.Labs) }
                            )
                        }
                    }
                    Page.Sounds -> SoundSetPage(soundSet) { speech.soundSet = it }
                    Page.HardwareShortcuts -> HardwareShortcutPage(typing, revision) { open(Page.Labs) }
                    Page.Styles -> Card {
                        Style.entries.forEachIndexed { i, it ->
                            if (i != 0) Rule()
                            ChoiceRow(
                                title = stringResource(it.label),
                                selected = it == style,
                                onClick = { speech.style = it; open(Page.Dictation) }
                            )
                        }
                    }
                    Page.Language, Page.Layout -> Card {
                        val layout = page == Page.Layout
                        val choices: List<Triple<String?, Boolean, () -> Unit>> =
                            if (layout) (listOf(null) + Spoken.available(arabicLayout, koreanLayout)).map { Triple(it?.label, it == selectedLayout, { typing.layout = it }) }
                            else (listOf(null) + DictationLanguage.entries).map { Triple(it?.label, it == selectedLanguage, { speech.language = it }) }
                        choices.forEachIndexed { i, (label, chosen, pick) ->
                            if (i != 0) Rule()
                            ChoiceRow(
                                title = label ?: stringResource(R.string.settings_automatic),
                                note = if (label != null) null else if (layout) stringResource(R.string.settings_layout_automatic_detail)
                                    else if (automaticChoices.size > 1) languageList
                                    else languageList + " · " + stringResource(R.string.dictation_language_automatic_detail),
                                selected = chosen,
                                onClick = { pick(); open(parentPage) }
                            )
                        }
                    }
                    Page.Policy, Page.Licences, Page.Licence -> {
                        val asset = when (page) { Page.Policy -> "privacy-policy.txt"; Page.Licences -> "licenses/credits.txt"; else -> "licenses/$licence" }
                        val text = remember(asset) { context.assets.open(asset).bufferedReader().use { it.readText() } }
                        SelectionContainer { Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { Document(text) } }
                        // The credits name these files; each opens here.
                        if (page == Page.Licences) Card {
                            licenceFiles(context).forEachIndexed { i, file ->
                                if (i != 0) Rule()
                                Entry(file, action = { licence = file; open(Page.Licence) })
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Plain text as paragraphs: hard-wrapped lines joined so they wrap to the screen, and a short first line
 * with no closing punctuation (the policy's section names) set as a heading. */
@Composable private fun Document(text: String) {
    for (block in text.trim().split(Regex("\\n\\s*\\n"))) {
        val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) continue
        val titled = lines.size > 1 && lines[0].length <= 40 && lines[0].last() !in ".,:;!?)"
        if (titled) Column { Label(lines[0], size = 15, weight = FontWeight.SemiBold); Label(reflow(lines.drop(1)), size = 14, lines = Int.MAX_VALUE) }
        else Label(reflow(lines), size = 14, lines = Int.MAX_VALUE)
    }
}
/** Joins a line to the next unless it ends a sentence or a list entry, or ends with an address. */
private fun reflow(lines: List<String>) = buildString {
    for ((i, line) in lines.withIndex()) {
        append(line)
        if (i == lines.lastIndex) break
        val ends = line.last() in ".:;!?)" || line.substringAfterLast(' ').startsWith("http")
        append(if (ends) "\n" else " ")
    }
}

/** Compact Compose Dot Scope indicator inside Home's Live Dictation Strip, matching Hex Desktop's Dot Scope. */
@Composable
private fun DotScopeStrip(processing: Boolean) {
    val scope = remember { DotScopeField(columns = 35, rows = 7) }
    var frameTick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(processing) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 1f / 60f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = now
                val syntheticLevel = if (processing) 0f else {
                    val t = (now / 1_000_000_000.0).toFloat()
                    (0.32f + 0.35f * kotlin.math.sin(t * 5.2f) * kotlin.math.sin(t * 2.1f)).coerceIn(0.12f, 0.78f)
                }
                scope.step(
                    dt,
                    syntheticLevel,
                    if (processing) DotScopeField.Mode.Processing else DotScopeField.Mode.Recording
                )
                frameTick = now
            }
        }
    }
    val ink = colorResource(R.color.ink)
    val restDot = colorResource(R.color.quiet).copy(alpha = 0.25f)
    Canvas(
        Modifier.fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colorResource(R.color.page))
            .border(1.dp, colorResource(R.color.rule).copy(alpha = 0.7f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        // Observe frameTick to trigger redraw every vsync
        @Suppress("UNUSED_EXPRESSION")
        frameTick
        val cols = scope.columns
        val rows = scope.rows
        val pitchX = if (cols > 1) size.width / (cols - 1) else size.width
        val pitchY = if (rows > 1) size.height / (rows - 1) else size.height
        val baseR = kotlin.math.min(pitchX, pitchY) * 0.28f
        for (r in 0 until rows) {
            val y = r * pitchY
            for (c in 0 until cols) {
                val x = c * pitchX
                val idx = r * cols + c
                val b = scope.brightness[idx]
                val fresh = scope.freshness[idx]
                drawCircle(restDot, radius = baseR * 0.85f, center = androidx.compose.ui.geometry.Offset(x, y))
                if (b > 0.04f) {
                    if (b > 0.22f) {
                        drawCircle(
                            ink.copy(alpha = (b * 0.32f).coerceIn(0f, 0.36f)),
                            radius = baseR * (1.75f + 0.55f * fresh),
                            center = androidx.compose.ui.geometry.Offset(x, y)
                        )
                    }
                    drawCircle(
                        ink.copy(alpha = (0.18f + b * 0.82f).coerceIn(0f, 1f)),
                        radius = baseR * (0.95f + 0.42f * fresh),
                        center = androidx.compose.ui.geometry.Offset(x, y)
                    )
                }
            }
        }
    }
}

/** The Test keyboard… field: Keyboard's practice field, or Home's with Labs › Keyboard › Test keyboard on Home. */
@Composable
private fun PracticeCard(practice: String, mod: Modifier = Modifier, change: (String) -> Unit) {
    Card(mod) {
        Box(Modifier.fillMaxWidth().padding(14.dp)) {
            HexMultilineField(
                value = practice,
                placeholder = stringResource(R.string.settings_test_keyboard),
                onValueChange = change,
                minHeightDp = 72,
                maxLines = 4
            )
        }
    }
}

private fun formatRelativeTime(timestampMs: Long): String {
    if (timestampMs <= 0L) return ""
    val diffMs = (System.currentTimeMillis() - timestampMs).coerceAtLeast(0L)
    val mins = diffMs / 60_000L
    val hours = mins / 60L
    val days = hours / 24L
    return when {
        mins < 1L -> "now"
        mins < 60L -> "${mins}m"
        hours < 24L -> "${hours}h"
        days < 7L -> "${days}d"
        else -> java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date(timestampMs))
    }
}
