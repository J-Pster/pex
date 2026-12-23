package ly.anoma.hex

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import ly.anoma.hex.bubble.BubbleStatus
import ly.anoma.hex.keyboard.speechNote
import ly.anoma.hex.speech.*
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.updates.Updates

internal data class Setup(val mic: Boolean = false, val enabled: Boolean = false, val chosen: Boolean = false,
                         val micNeedsSettings: Boolean = false, val bubble: Boolean = false) {
    val ready get() = mic && (bubble || (enabled && chosen))
    /** Setup's one button: the next step Android needs a person for, in order, so a step already done is skipped. */
    val next get() = when {
        !mic -> if (micNeedsSettings) Next.MicrophoneSettings else Next.Microphone
        bubble -> Next.Try
        !enabled -> Next.Keyboard
        !chosen -> Next.Choose
        else -> Next.Try
    }
}
internal enum class Next(val label: Int) {
    Microphone(R.string.setup_next_microphone), MicrophoneSettings(R.string.setup_next_settings),
    Keyboard(R.string.setup_next_keyboard), Choose(R.string.setup_next_choose), Try(R.string.setup_next_try)
}

class MainActivity : ComponentActivity() {
    companion object {
        /** The keyboard's Settings tool opens Hex on this page, not Home: [PAGE_KEYBOARD] names it. */
        const val EXTRA_PAGE = "ly.anoma.hex.extra.page"
        const val PAGE_KEYBOARD = "keyboard"
        /** The keyboard's "Speed test done" line opens Labs › Diagnostics. */
        const val PAGE_DIAGNOSTICS = "diagnostics"
    }
    private val prefs by lazy { getSharedPreferences("setup", MODE_PRIVATE) }
    private val imm by lazy { getSystemService(InputMethodManager::class.java) }
    private var setup by mutableStateOf(Setup())
    private var page by mutableIntStateOf(0)
    private val speech by lazy { SpeechPreferences(this) }
    private val typing by lazy { TypingPreferences(this) }
    private var phase by mutableStateOf(SpeechPhase.Idle)
    private var transcript by mutableStateOf("")
    private var notice by mutableStateOf<String?>(null)
    /** Enable was tapped: back from Android's keyboard list with Hex on, the keyboard picker opens by itself. Kept in
     * preferences, so it still does when Android ended Hex's process while its list was open. */
    private var enabling: Boolean
        get() = prefs.getBoolean("enabling", false)
        set(value) { prefs.edit().putBoolean("enabling", value).apply() }
    private lateinit var capture: MicCapture
    private val changed = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        capture = MicCapture(applicationContext, LocalSpeech(applicationContext), DictationPlace.Home,
            // Home's Dictate bar too: onStop cancels, so the screen mustn't sleep mid-dictation.
            update = { next, reason -> phase = next; notice = speechNote(reason); window.keepAwake(next) },
            meter = {}, insert = { text, _, _, _ -> transcript = text })
        // Page 1: Welcome & Mic, Page 2: Choose Input Mode (Bubble vs Keyboard), Page 3: Try it, Page 4: Home.
        // Migrate legacy saved page 3 (old Home) to 4 if setup is already complete.
        val savedPage = prefs.getInt("page", 1)
        page = if (savedPage == 3 && prefs.getBoolean("setupV2", false).not()) 4 else savedPage.coerceIn(1, 4)
        // The keyboard's Settings tool opens Hex on its Keyboard page for the launch that carried the extra.
        // The task keeps its base intent, so a Recents relaunch still carries it: a restored or history
        // launch ignores it.
        val fromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        val startPage = if (savedInstanceState == null && !fromHistory) intent.getStringExtra(EXTRA_PAGE) else null
        intent.removeExtra(EXTRA_PAGE)
        // Debug builds only: am start --ez feedback_drop_first_response true loses Send feedback's first answer, to
        // show that the retry, with the same Idempotency-Key, gets the same issue back.
        if (BuildConfig.DEBUG) ly.anoma.hex.feedback.Feedback.dropFirstResponse = intent.getBooleanExtra("feedback_drop_first_response", false)
        // Debug builds only: am start --es cpu_capacity 300,300,1024,1024 (right after a force-stop, before any dictation)
        // rates the cores as given, so an emulator, which the kernel doesn't rate, keeps dictation's threads pinned.
        if (BuildConfig.DEBUG) intent.getStringExtra("cpu_capacity")?.let { given ->
            SpeechModel.capacityOverride = given.split(',').map { it.trim().toIntOrNull() }
        }
        for (name in listOf(Settings.Secure.DEFAULT_INPUT_METHOD, Settings.Secure.ENABLED_INPUT_METHODS,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES))
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(name), false, changed)
        refresh()
        ModelStore.small.refresh(this)
        ModelStore.largeTurbo.refresh(this)
        ModelStore.parakeetV3.refresh(this)
        ModelStore.english.refresh(this)
        setContent {
            HexTheme {
                BackHandler(page == 2) { go(1) }
                BackHandler(page == 3) { go(2) }
                BackHandler(page == 1 && setup.ready) { go(4) }
                val model = ModelStore.small.state.collectAsState().value
                if (page == 4) HexSettings(setup, speech, typing, model, ::modelRowAction,
                    phase, transcript, notice, ::dictate, { capture.cancel(sound = true) }, { transcript = "" }, { go(it) },
                    { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                    startPage = startPage)
                else SetupScreen(page, setup, ::go, ::askForMic,
                    enable = { enabling = true; startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                    choose = { imm.showInputMethodPicker() },
                    openBubble = { BubbleStatus.openAccessibilitySettings(this) },
                    model = model, download = ::downloadModel, rowAction = ::modelRowAction,
                    language = remember(LocalConfiguration.current) { speech.phoneLanguage })
            }
        }
    }

    private fun dictate() {
        when (phase) {
            SpeechPhase.Idle -> if (setup.mic) {
                transcript = ""; capture.start(speech.options(null))
            } else askForMic()
            SpeechPhase.Opening, SpeechPhase.Listening -> capture.finish()
            SpeechPhase.Transcribing -> Unit
        }
    }
    /** The speech model's download, from setup's first tap: it waits for Wi-Fi on mobile data (ModelStore). */
    private fun downloadModel() = ModelStore.small.download(this)
    /** The speech model row's action: Download or Try again, or, while it waits for Wi-Fi, the download on mobile data. */
    private fun modelRowAction() {
        if (ModelStore.small.state.value == ModelStore.State.WaitingForWifi) ModelStore.small.useMobileData(this)
        else ModelStore.small.download(this)
    }
    private fun go(target: Int) {
        val next = target.coerceIn(1, 4)
        if (page == 4 && next != 4) { capture.cancel(); transcript = "" }
        page = next
        prefs.edit().putInt("page", next).putBoolean("setupV2", true).apply()
    }
    private fun refresh() {
        val id = imm.enabledInputMethodList.firstOrNull { it.packageName == packageName }?.id
        val selected = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted && prefs.getBoolean("asked", false)) prefs.edit().remove("asked").apply()
        setup = Setup(granted, id != null, id != null && id == selected,
            prefs.getBoolean("asked", false) && !granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO),
            BubbleStatus.isEnabled(this))
    }

    private fun askForMic() {
        if (setup.micNeedsSettings) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + packageName)))
        else {
            prefs.edit().putBoolean("asked", true).apply()
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    override fun onResume() {
        super.onResume(); refresh(); Updates.appOpened(this)
        // Labs › Pick the English model for this phone acts here, on a Hex screen, never from the keyboard.
        ModelChoiceStore(this).opened()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        refresh()
        // Android asks for two steps (turn Hex on, then pick it); this saves the second tap. Android only shows
        // the picker to the window it already treats as focused, which it learns just after this call.
        if (enabling && page == 2) {
            enabling = false
            if (setup.enabled && !setup.chosen) window.decorView.postDelayed({
                if (hasWindowFocus() && page == 2 && !setup.chosen) imm.showInputMethodPicker()
            }, 300)
        }
    }
    override fun onStop() { capture.cancel(); super.onStop() }
    override fun onDestroy() { capture.close(); contentResolver.unregisterContentObserver(changed); super.onDestroy() }
}

@Composable
internal fun HexTheme(content: @Composable () -> Unit) {
    val ink = colorResource(R.color.ink)
    val page = colorResource(R.color.page)
    val scheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
    MaterialTheme(typography = hexTypography, colorScheme = scheme.copy(primary = ink, onPrimary = page, surface = page,
        background = page, onSurface = ink, onBackground = ink, onSurfaceVariant = colorResource(R.color.quiet),
        surfaceVariant = colorResource(R.color.sheet), outline = colorResource(R.color.rule)), content = content)
}

@Composable
private fun SetupScreen(page: Int, setup: Setup, go: (Int) -> Unit, ask: () -> Unit, enable: () -> Unit, choose: () -> Unit,
                        openBubble: () -> Unit, model: ModelStore.State, download: () -> Unit, rowAction: () -> Unit,
                        language: PhoneLanguage) {
    val colors = MaterialTheme.colorScheme
    var text by remember(page) { mutableStateOf("") }
    // Interactive preview selection on Step 2 (0 = Bubble, 1 = Keyboard)
    var selectedMode by remember(page) { mutableIntStateOf(if (setup.chosen && !setup.bubble) 1 else 0) }
    var previewTick by remember(page) { mutableIntStateOf(0) }
    val keyboard = LocalSoftwareKeyboardController.current
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().fillMaxHeight().padding(horizontal = 24.dp)) {
                Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (page > 1) IconButton(onClick = { go(page - 1) }) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), Modifier.size(22.dp))
                    } else {
                        Icon(painterResource(R.drawable.hex_mark), null, Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    when (page) {
                        1 -> {
                            Spacer(Modifier.height(16.dp))
                            OnDevice()
                            Spacer(Modifier.height(14.dp))
                            Heading(stringResource(R.string.setup_welcome_title))
                            Spacer(Modifier.height(24.dp))
                            Column(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(16.dp))
                                .padding(horizontal = 16.dp)) {
                                SetupRow(stringResource(R.string.setup_microphone), stringResource(
                                    if (setup.micNeedsSettings) R.string.setup_microphone_blocked else R.string.setup_microphone_note), setup.mic)
                                HorizontalDivider(color = colors.outline)
                                ModelRow(model, rowAction)
                                HorizontalDivider(color = colors.outline)
                                SetupRow(stringResource(R.string.setup_language), languageNote(language), false)
                            }
                            Spacer(Modifier.height(16.dp))
                        }
                        2 -> {
                            Spacer(Modifier.height(8.dp))
                            Heading(stringResource(R.string.setup_mode_title))
                            Detail(stringResource(R.string.setup_mode_detail))
                            Spacer(Modifier.height(20.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                InteractiveModePreviewCard(
                                    title = stringResource(R.string.setup_mode_bubble_title),
                                    subtitle = stringResource(R.string.setup_mode_bubble_badge),
                                    active = setup.bubble,
                                    selected = selectedMode == 0,
                                    isBubble = true,
                                    pulseTick = if (selectedMode == 0) previewTick else 0,
                                    modifier = Modifier.weight(1f),
                                    onSelect = { selectedMode = 0; previewTick++ }
                                )
                                InteractiveModePreviewCard(
                                    title = stringResource(R.string.setup_mode_keyboard_title),
                                    subtitle = stringResource(R.string.setup_mode_keyboard_badge),
                                    active = setup.chosen,
                                    selected = selectedMode == 1,
                                    isBubble = false,
                                    pulseTick = if (selectedMode == 1) previewTick else 0,
                                    modifier = Modifier.weight(1f),
                                    onSelect = { selectedMode = 1; previewTick++ }
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            // Short 1-line caption for whichever preview is selected
                            Text(
                                stringResource(if (selectedMode == 0) R.string.setup_mode_bubble_desc else R.string.setup_mode_keyboard_desc),
                                color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(Modifier.height(16.dp))
                        }
                        else -> Practice(text, { text = it }, setup, choose, model)
                    }
                }
                when (page) {
                    1 -> {
                        Button(onClick = {
                            download()
                            if (!setup.mic) ask() else go(2)
                        }, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                            val label = when {
                                !setup.mic && setup.micNeedsSettings -> R.string.setup_next_settings
                                !setup.mic -> R.string.setup_next_microphone
                                else -> R.string.setup_next
                            }
                            Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    2 -> {
                        val selectedReady = if (selectedMode == 0) setup.bubble else setup.chosen
                        val primaryActionLabel = when {
                            selectedReady -> R.string.setup_continue
                            selectedMode == 0 -> R.string.setup_mode_bubble_action
                            setup.enabled -> R.string.setup_mode_keyboard_choose
                            else -> R.string.setup_mode_keyboard_enable
                        }
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                download()
                                when {
                                    selectedReady -> go(3)
                                    selectedMode == 0 -> openBubble()
                                    !setup.enabled -> enable()
                                    else -> choose()
                                }
                            }, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                                Text(stringResource(primaryActionLabel), style = MaterialTheme.typography.titleMedium)
                            }
                            if (!setup.bubble && !setup.chosen) {
                                TextButton(onClick = { go(4) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                                    Text(stringResource(R.string.setup_skip))
                                }
                            }
                        }
                    }
                    else -> {
                        if (text.isBlank()) {
                            TextButton(onClick = { keyboard?.hide(); go(4) }, modifier = Modifier.align(Alignment.End)) {
                                Text(stringResource(R.string.setup_skip))
                            }
                        } else {
                            Button(onClick = { keyboard?.hide(); go(4) }, shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().height(52.dp)) {
                                Text(stringResource(R.string.setup_done), style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun InteractiveModePreviewCard(
    title: String,
    subtitle: String,
    active: Boolean,
    selected: Boolean,
    isBubble: Boolean,
    pulseTick: Int,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val ink = colors.onSurface
    val surface = colors.surface
    val muted = colors.onSurfaceVariant
    val outline = colors.outline

    // Brief interactive animation when the user taps this preview card
    var demoPlaying by remember(pulseTick) { mutableStateOf(pulseTick > 0) }
    LaunchedEffect(pulseTick) {
        if (pulseTick > 0) {
            demoPlaying = true
            delay(1300)
            demoPlaying = false
        }
    }

    val pillWidth by animateDpAsState(
        targetValue = if (selected && demoPlaying) 64.dp else 28.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "previewPillWidth"
    )
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surfaceVariant)
            .border(if (selected) 2.dp else 1.dp, if (selected) ink else outline, RoundedCornerShape(18.dp))
            .clickable(onClick = onSelect)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Miniature interactive phone mockup (V2: authentic staggered QWERTY + wide spacebar)
        Box(
            Modifier.fillMaxWidth()
                .height(178.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(surface)
                .border(1.dp, outline.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val chatPadX = 10.dp.toPx()

                // Chat area (top ~50%)
                val msgMuted = muted.copy(alpha = 0.16f)
                val msgActive = if (selected) ink.copy(alpha = if (demoPlaying) 0.90f else 0.78f) else muted.copy(alpha = 0.24f)
                drawRoundRect(msgMuted, Offset(chatPadX, 12.dp.toPx()), Size(w * 0.56f, 11.dp.toPx()), CornerRadius(6.dp.toPx(), 6.dp.toPx()))
                drawRoundRect(msgActive, Offset(w - chatPadX - w * 0.62f, 29.dp.toPx()), Size(w * 0.62f, 13.dp.toPx()), CornerRadius(6.dp.toPx(), 6.dp.toPx()))
                // Input composer bar above keyboard
                val kbTop = h * 0.51f
                drawRoundRect(muted.copy(alpha = 0.11f), Offset(chatPadX, kbTop - 22.dp.toPx()), Size(w - chatPadX * 2f, 15.dp.toPx()), CornerRadius(8.dp.toPx(), 8.dp.toPx()))

                // Keyboard deck background
                val kbBg = muted.copy(alpha = 0.14f)
                drawRect(kbBg, Offset(0f, kbTop), Size(w, h - kbTop))

                val padX = 5.dp.toPx()
                val gapX = 2.5.dp.toPx()
                val gapY = 3.5.dp.toPx()
                val keySurface = surface
                val modSurface = muted.copy(alpha = 0.30f)
                val keyCorner = CornerRadius(3.dp.toPx(), 3.dp.toPx())

                // Top suggestion / toolbar strip
                val stripTop = kbTop + 4.dp.toPx()
                val stripH = 12.dp.toPx()
                if (!isBubble) {
                    val hkW = 18.dp.toPx()
                    val hkLeft = w - padX - hkW
                    val hkColor = if (selected) Color(0xFF2E9E5B) else ink
                    drawRoundRect(
                        color = hkColor,
                        topLeft = Offset(hkLeft, stripTop),
                        size = Size(hkW, stripH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    // Subtle white center dot/mark inside Hex key so it reads distinctly from Enter
                    drawCircle(
                        color = Color.White,
                        radius = 2.4.dp.toPx(),
                        center = Offset(hkLeft + hkW / 2f, stripTop + stripH / 2f)
                    )
                }

                // 4 authentic staggered QWERTY rows
                val rowsTop = stripTop + stripH + 4.dp.toPx()
                val availH = (h - rowsTop - 6.dp.toPx()).coerceAtLeast(36f)
                val rowH = (availH - gapY * 3f) / 4f
                val innerW = w - padX * 2f

                // Row 1: 10 keys (QWERTYUIOP)
                val k10W = (innerW - gapX * 9f) / 10f
                for (c in 0 until 10) {
                    drawRoundRect(keySurface, Offset(padX + c * (k10W + gapX), rowsTop), Size(k10W, rowH), keyCorner)
                }

                // Row 2: 9 staggered keys (ASDFGHJKL)
                val r2Y = rowsTop + rowH + gapY
                val r2Indent = k10W * 0.5f
                val r2InnerW = innerW - r2Indent * 2f
                val k9W = (r2InnerW - gapX * 8f) / 9f
                for (c in 0 until 9) {
                    drawRoundRect(keySurface, Offset(padX + r2Indent + c * (k9W + gapX), r2Y), Size(k9W, rowH), keyCorner)
                }

                // Row 3: Shift + 7 keys + Backspace
                val r3Y = r2Y + rowH + gapY
                val modW = k10W * 1.45f
                drawRoundRect(modSurface, Offset(padX, r3Y), Size(modW, rowH), keyCorner)
                drawRoundRect(modSurface, Offset(w - padX - modW, r3Y), Size(modW, rowH), keyCorner)
                val r3MidLeft = padX + modW + gapX * 1.4f
                val r3MidW = (w - padX - modW - gapX * 1.4f) - r3MidLeft
                val k7W = (r3MidW - gapX * 6f) / 7f
                for (c in 0 until 7) {
                    drawRoundRect(keySurface, Offset(r3MidLeft + c * (k7W + gapX), r3Y), Size(k7W, rowH), keyCorner)
                }

                // Row 4: ?123 + wide Spacebar + dark Enter
                val r4Y = r3Y + rowH + gapY
                val numW = k10W * 1.8f
                val enterW = k10W * 1.9f
                val spaceLeft = padX + numW + gapX * 1.5f
                val spaceW = (w - padX - enterW - gapX * 1.5f) - spaceLeft
                drawRoundRect(modSurface, Offset(padX, r4Y), Size(numW, rowH), keyCorner)
                drawRoundRect(keySurface, Offset(spaceLeft, r4Y), Size(spaceW, rowH), keyCorner)
                drawRoundRect(ink, Offset(w - padX - enterW, r4Y), Size(enterW, rowH), keyCorner)
            }

            // Floating Bubble live overlay in the Bubble preview card
            if (isBubble) {
                Box(
                    Modifier.align(Alignment.CenterEnd)
                        .padding(end = 8.dp, bottom = 30.dp)
                        .width(pillWidth)
                        .height(26.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (selected) Color(0xFF2E9E5B) else ink),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected && demoPlaying) {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.5.dp), verticalAlignment = Alignment.CenterVertically) {
                            listOf(6.dp, 12.dp, 9.dp, 13.dp, 7.dp).forEach { bh ->
                                Box(Modifier.width(2.5.dp).height(bh).clip(CircleShape).background(Color.White))
                            }
                        }
                    } else {
                        Icon(painterResource(R.drawable.hex_mark), null, Modifier.size(13.dp), tint = Color.White)
                    }
                }
            }

            // Active checkmark badge if already enabled on this device
            if (active) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF2E9E5B)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(painterResource(R.drawable.ic_check), null, Modifier.size(11.dp), tint = Color.White)
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1)
            Text(
                if (active) stringResource(R.string.setup_mode_bubble_active) else subtitle,
                fontSize = 12.sp,
                color = if (active) Color(0xFF2E9E5B) else muted,
                maxLines = 1
            )
        }
    }
}

/** The try page: a field with Hex's keyboard up. A first dictation is confirmed, and when the smaller built-in model
 * wrote it (the download still running), that is said too, so its result isn't taken for Hex's own. */
@Composable
private fun Practice(text: String, change: (String) -> Unit, setup: Setup, choose: () -> Unit, model: ModelStore.State) {
    val keyboard = LocalSoftwareKeyboardController.current
    Spacer(Modifier.height(16.dp))
    Heading(stringResource(R.string.setup_try_title))
    Detail(stringResource(if (setup.bubble && !setup.chosen) R.string.setup_try_bubble_detail else R.string.setup_try_detail))
    Spacer(Modifier.height(20.dp))
    val focus = remember { FocusRequester() }
    OutlinedTextField(value = text, onValueChange = change,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        placeholder = { Text(stringResource(R.string.setup_try_hint)) }, minLines = 2, maxLines = 4,
        shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.None))
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused) {
        if (windowFocused) { focus.requestFocus(); keyboard?.show() }
    }
    if (!setup.chosen && !setup.bubble) TextButton(onClick = choose) { Text(stringResource(R.string.setup_choose_hex)) }
    // The keyboard and this page share Hex's process: a dictation the keyboard put in since the page opened.
    val before = remember { lastDictation.value }
    val last by lastDictation.collectAsState()
    // Null until a dictation went in; then whether the smaller built-in model wrote it. The model is loaded for the
    // decode itself, so the download's state as the text goes in is the model that wrote it.
    var builtIn by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(last) {
        val dictation = last
        if (dictation != null && dictation !== before && dictation.place == DictationPlace.Keyboard && dictation.insertedMs != null)
            builtIn = model != ModelStore.State.Ready
    }
    val note = when {
        builtIn == true -> when (model) {
            is ModelStore.State.Loading -> stringResource(R.string.setup_try_built_in_loading, model.percent)
            ModelStore.State.Ready -> stringResource(R.string.setup_try_built_in_ready)
            else -> stringResource(R.string.setup_try_built_in)
        }
        builtIn == false -> null
        model is ModelStore.State.Loading -> stringResource(R.string.setup_try_model_loading, model.percent)
        model is ModelStore.State.Retry || model == ModelStore.State.WaitingForWifi -> modelStatus(model)
        else -> null
    }
    if (builtIn != null) {
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.setup_try_done), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
    }
    if (note != null) Detail(note)
}

@Composable private fun Heading(text: String) = Text(text, fontSize = 34.sp, lineHeight = 39.sp,
    letterSpacing = (-1).sp, fontWeight = FontWeight.SemiBold)

@Composable private fun Detail(text: String) {
    Spacer(Modifier.height(10.dp))
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun SetupRow(title: String, note: String, ready: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (ready) Text(stringResource(R.string.setup_ready), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 12.dp))
    }
}

/** "100% on device", as the welcome page had it. */
@Composable private fun OnDevice() {
    Row(Modifier.height(28.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50))
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(13.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.setup_on_device), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** The language row's line: what Automatic dictates in and why, or the language chosen in Settings. */
@Composable private fun languageNote(language: PhoneLanguage): String {
    val spoken = language.spoken.label
    val others = language.others.map { it.label }
    return when {
        // Listening, Automatic chooses among these as you speak, as Settings and the Hex menu list them.
        language.listensAmong.isNotEmpty() -> language.listensAmong.joinToString(stringResource(R.string.language_list_separator)) { it.label }
        !language.automatic -> spoken
        language.unsupported != null -> stringResource(R.string.setup_language_unsupported, spoken, language.unsupported)
        others.size >= 2 -> stringResource(R.string.setup_language_first, spoken, stringResource(R.string.setup_language_or, others[0], others[1]))
        others.size == 1 -> stringResource(R.string.setup_language_first, spoken, others[0])
        else -> stringResource(R.string.setup_language_phone, spoken)
    }
}

/** The speech model's state in a few words, the same in setup and in Dictation. */
@Composable internal fun modelStatus(state: ModelStore.State) = when (state) {
    ModelStore.State.Ready -> stringResource(R.string.model_ready)
    ModelStore.State.Available -> stringResource(R.string.model_available)
    is ModelStore.State.Retry -> stringResource(when (state.problem) {
        ModelStore.Problem.Connection -> R.string.model_no_connection
        ModelStore.Problem.Space -> R.string.model_no_space
        ModelStore.Problem.Server -> R.string.model_stopped
    })
    is ModelStore.State.Loading -> stringResource(R.string.model_loading, state.percent)
    ModelStore.State.WaitingForWifi -> stringResource(R.string.model_waiting_wifi)
}
internal fun modelAction(state: ModelStore.State) = when (state) {
    ModelStore.State.Available -> R.string.model_download
    is ModelStore.State.Retry -> R.string.model_try_again
    ModelStore.State.WaitingForWifi -> R.string.model_use_mobile_data
    else -> null
}

@Composable private fun ModelRow(state: ModelStore.State, download: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 54.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.model_title), fontWeight = FontWeight.Medium)
                Text(if (state == ModelStore.State.Available) stringResource(R.string.setup_model_size) else modelStatus(state),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            // Setup's first tap starts the download; the row keeps Try again and, waiting for Wi-Fi, Use mobile data.
            if (state != ModelStore.State.Available) modelAction(state)?.let { TextButton(onClick = download) { Text(stringResource(it)) } }
        }
        if (state is ModelStore.State.Loading) LinearProgressIndicator(progress = { state.percent / 100f },
            modifier = Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.outline)
    }
}
