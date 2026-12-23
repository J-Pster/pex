package ly.anoma.hex

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import ly.anoma.hex.speech.DictationLanguage

internal val HexLedGreen = Color(0xFF2E9E5B)
internal val HexLedAmber = Color(0xFFD99B26)
internal val HexLedRed = Color(0xFFD94B4B)

internal enum class BadgeTone { Neutral, Active, Success, Warning, Error }

@Composable
internal fun SectionHeader(title: String, trailing: String? = null, mod: Modifier = Modifier) {
    Row(
        mod.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicText(
            title.uppercase(Locale.ROOT),
            style = TextStyle(
                fontFamily = inter,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                letterSpacing = 0.8.sp,
                color = colorResource(R.color.quiet)
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (trailing != null) {
            BasicText(
                trailing,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    color = colorResource(R.color.quiet)
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun StatusBadge(text: String, tone: BadgeTone = BadgeTone.Neutral, mod: Modifier = Modifier) {
    val bg = when (tone) {
        BadgeTone.Neutral -> colorResource(R.color.page)
        BadgeTone.Active -> colorResource(R.color.ink)
        BadgeTone.Success -> HexLedGreen.copy(alpha = 0.16f)
        BadgeTone.Warning -> HexLedAmber.copy(alpha = 0.18f)
        BadgeTone.Error -> HexLedRed.copy(alpha = 0.16f)
    }
    val fg = when (tone) {
        BadgeTone.Neutral -> colorResource(R.color.quiet)
        BadgeTone.Active -> colorResource(R.color.page)
        BadgeTone.Success -> HexLedGreen
        BadgeTone.Warning -> HexLedAmber
        BadgeTone.Error -> HexLedRed
    }
    val border = when (tone) {
        BadgeTone.Neutral -> colorResource(R.color.rule).copy(alpha = 0.7f)
        else -> Color.Transparent
    }
    Box(
        mod.clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text,
            style = TextStyle(
                fontFamily = inter,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                color = fg
            ),
            maxLines = 1
        )
    }
}

@Composable
internal fun PillButton(
    text: String,
    primary: Boolean = true,
    enabled: Boolean = true,
    mod: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg = if (primary) colorResource(R.color.ink) else colorResource(R.color.page)
    val fg = if (primary) colorResource(R.color.page) else colorResource(R.color.ink)
    val borderColor = if (primary) Color.Transparent else colorResource(R.color.rule)
    Box(
        mod.heightIn(min = 38.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text,
            style = TextStyle(
                fontFamily = inter,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                color = fg
            ),
            maxLines = 1
        )
    }
}

@Composable
internal fun ChoiceRow(
    title: String,
    note: String? = null,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Label(title, weight = if (selected) FontWeight.SemiBold else FontWeight.Medium, lines = 2)
            if (note != null) Label(note, size = 13, muted = true, lines = 3)
        }
        if (selected) {
            Box(
                Modifier.size(22.dp)
                    .clip(CircleShape)
                    .background(colorResource(R.color.ink)),
                contentAlignment = Alignment.Center
            ) {
                BasicText(
                    "✓",
                    modifier = Modifier.clearAndSetSemantics {},
                    style = TextStyle(
                        fontFamily = inter,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = colorResource(R.color.page)
                    )
                )
            }
        } else {
            Box(
                Modifier.size(22.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, colorResource(R.color.rule), CircleShape)
            )
        }
    }
}

@Composable
internal fun ModelCardRow(
    name: String,
    meta: String,
    detail: String,
    recommended: Boolean,
    active: Boolean,
    loadingPercent: Int? = null,
    actionLabel: String? = null,
    actionPrimary: Boolean = true,
    onAction: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Label(name, size = 15, weight = FontWeight.SemiBold, lines = 2, mod = Modifier.weight(1f))
            if (recommended) StatusBadge("Best", BadgeTone.Neutral)
            if (active) StatusBadge("Active", BadgeTone.Success)
        }
        BasicText(
            meta,
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = colorResource(R.color.quiet)
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Label(detail, size = 13, muted = true, lines = 3)
        if (loadingPercent != null) {
            val fraction = (loadingPercent.coerceIn(0, 100)) / 100f
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    Modifier.weight(1f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(colorResource(R.color.page))
                ) {
                    Box(
                        Modifier.fillMaxWidth(fraction.coerceAtLeast(0.03f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(colorResource(R.color.ink))
                    )
                }
                BasicText(
                    "$loadingPercent%",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colorResource(R.color.ink)
                    )
                )
            }
        }
        if ((actionLabel != null && onAction != null) || onDelete != null) {
            Row(
                Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (actionLabel != null && onAction != null) {
                    PillButton(actionLabel, primary = actionPrimary, onClick = onAction)
                }
                if (onDelete != null) {
                    PillButton("Delete", primary = false, onClick = onDelete)
                }
            }
        }
        if (footer != null) {
            Spacer(Modifier.height(2.dp))
            footer()
        }
    }
}

@Composable
internal fun ModelAutoLanguageStrip(summary: String) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colorResource(R.color.page))
            .border(1.dp, colorResource(R.color.rule).copy(alpha = 0.7f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Label("Language", size = 13, weight = FontWeight.Medium, muted = true)
        BasicText(
            summary,
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = colorResource(R.color.ink)
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun InlineLanguagePicker(
    selected: DictationLanguage?,
    autoLabel: String = "Auto-detect",
    onSelect: (DictationLanguage?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val currentText = selected?.label ?: autoLabel
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colorResource(R.color.page))
            .border(1.dp, colorResource(R.color.rule).copy(alpha = 0.75f), RoundedCornerShape(10.dp))
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button) { expanded = !expanded }
                .heightIn(min = 44.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Label("Language", size = 13, weight = FontWeight.Medium, muted = true)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(currentText, size = 13, weight = FontWeight.SemiBold)
                Label(if (expanded) "▴" else "▾", size = 13, muted = true)
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) + fadeIn(),
            exit = shrinkVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) + fadeOut()
        ) {
            val allOptions: List<Pair<DictationLanguage?, String>> =
                listOf(null to autoLabel) + DictationLanguage.entries.map { it to it.label }
            Column(
                Modifier.fillMaxWidth()
                    .selectableGroup()
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(colorResource(R.color.rule).copy(alpha = 0.6f)))
                allOptions.chunked(3).forEach { rowItems ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowItems.forEach { (lang, label) ->
                            val isChosen = lang == selected
                            Box(
                                Modifier.weight(1f)
                                    .heightIn(min = 36.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isChosen) colorResource(R.color.ink) else colorResource(R.color.sheet))
                                    .border(
                                        1.dp,
                                        if (isChosen) Color.Transparent else colorResource(R.color.rule).copy(alpha = 0.65f),
                                        RoundedCornerShape(8.dp)
                                    )
                                    .selectable(selected = isChosen, role = Role.RadioButton) {
                                        onSelect(lang)
                                        expanded = false
                                    }
                                    .padding(horizontal = 6.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Label(
                                    label,
                                    size = 12,
                                    weight = if (isChosen) FontWeight.SemiBold else FontWeight.Medium,
                                    inverted = isChosen
                                )
                            }
                        }
                        repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HexFormField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    secret: Boolean = false
) {
    val ink = colorResource(R.color.ink)
    val quiet = colorResource(R.color.quiet)
    var revealed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(label, size = 13, weight = FontWeight.SemiBold)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (secret && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colorResource(R.color.page))
                .border(1.dp, colorResource(R.color.rule), RoundedCornerShape(10.dp))
                .padding(start = 12.dp, end = if (secret) 6.dp else 12.dp, top = 10.dp, bottom = 10.dp),
            textStyle = TextStyle(color = ink, fontFamily = FontFamily.Monospace, fontSize = 14.5.sp),
            cursorBrush = SolidColor(ink),
            decorationBox = { field ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) {
                            BasicText(
                                placeholder,
                                style = TextStyle(
                                    color = quiet.copy(alpha = 0.55f),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 14.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        field()
                    }
                    if (secret) {
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button) { revealed = !revealed },
                            contentAlignment = Alignment.Center
                        ) {
                            EyeIcon(revealed = revealed, tint = quiet)
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun EyeIcon(revealed: Boolean, tint: Color) {
    Canvas(Modifier.size(18.dp)) {
        val stroke = Stroke(width = 1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        val cy = h * 0.5f
        val eye = Path().apply {
            moveTo(w * 0.08f, cy)
            quadraticTo(w * 0.5f, h * 0.06f, w * 0.92f, cy)
            quadraticTo(w * 0.5f, h * 0.94f, w * 0.08f, cy)
            close()
        }
        drawPath(eye, color = tint, style = stroke)
        drawCircle(color = tint, radius = w * 0.14f, center = Offset(w * 0.5f, cy), style = stroke)
        if (revealed) {
            drawLine(
                color = tint,
                start = Offset(w * 0.16f, h * 0.84f),
                end = Offset(w * 0.84f, h * 0.16f),
                strokeWidth = 1.75.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
internal fun HexMultilineField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    minHeightDp: Int = 88,
    maxLines: Int = 6,
    mod: Modifier = Modifier
) {
    val ink = colorResource(R.color.ink)
    val quiet = colorResource(R.color.quiet)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        maxLines = maxLines,
        modifier = mod.fillMaxWidth()
            .heightIn(min = minHeightDp.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colorResource(R.color.page))
            .border(1.dp, colorResource(R.color.rule), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp),
        textStyle = TextStyle(color = ink, fontFamily = inter, fontSize = 15.sp, lineHeight = 20.sp),
        cursorBrush = SolidColor(ink),
        decorationBox = { field ->
            Box(contentAlignment = Alignment.TopStart) {
                if (value.isEmpty()) {
                    BasicText(
                        placeholder,
                        style = TextStyle(
                            color = quiet.copy(alpha = 0.55f),
                            fontFamily = inter,
                            fontSize = 15.sp,
                            lineHeight = 20.sp
                        )
                    )
                }
                field()
            }
        }
    )
}

@Composable
internal fun <T> SegmentedToggle(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .selectableGroup()
            .clip(RoundedCornerShape(12.dp))
            .background(colorResource(R.color.page))
            .border(1.dp, colorResource(R.color.rule).copy(alpha = 0.65f), RoundedCornerShape(12.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            Box(
                Modifier.weight(1f)
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (isSelected) colorResource(R.color.ink) else Color.Transparent)
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(value) })
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Label(
                    label,
                    size = 12,
                    weight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    inverted = isSelected,
                    muted = !isSelected
                )
            }
        }
    }
}

@Composable
internal fun Label(
    text: String,
    size: Int = 16,
    weight: FontWeight = FontWeight.Normal,
    muted: Boolean = false,
    inverted: Boolean = false,
    lines: Int = 1,
    mod: Modifier = Modifier
) {
    BasicText(
        text,
        mod,
        style = TextStyle(
            fontFamily = inter,
            fontWeight = weight,
            fontSize = size.sp,
            lineHeight = (size + 5).sp,
            color = colorResource(if (inverted) R.color.page else if (muted) R.color.quiet else R.color.ink)
        ),
        maxLines = lines,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun Action(text: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) { Label(text, weight = FontWeight.Medium, size = 15) }
}

@Composable
internal fun Card(mod: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        mod.fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colorResource(R.color.sheet))
            .border(1.dp, colorResource(R.color.rule).copy(alpha = 0.65f), RoundedCornerShape(18.dp)),
        content = content
    )
}

@Composable
internal fun Rule() {
    Spacer(
        Modifier.fillMaxWidth()
            .padding(start = 16.dp)
            .height(1.dp)
            .background(colorResource(R.color.rule).copy(alpha = 0.75f))
    )
}

@Composable
private fun RowScope.RowTitle(title: String, note: String?, noteLines: Int = 2, titleLines: Int = 1) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Label(title, weight = FontWeight.Medium, lines = titleLines)
        if (note != null) Label(note, size = 13, muted = true, lines = noteLines)
    }
}

@Composable
internal fun IconEntry(
    iconRes: Int,
    title: String,
    note: String? = null,
    value: String = "›",
    badgeText: String? = null,
    badgeTone: BadgeTone = BadgeTone.Neutral,
    action: () -> Unit
) {
    val needsChevron = value.isNotEmpty() && !value.endsWith("›") && !value.endsWith("↗") && !value.endsWith("✓")
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = action)
            .heightIn(min = 58.dp)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colorResource(R.color.page))
                .border(1.dp, colorResource(R.color.rule).copy(alpha = 0.7f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painterResource(iconRes),
                null,
                Modifier.size(18.dp),
                colorFilter = ColorFilter.tint(colorResource(R.color.ink))
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Label(title, weight = FontWeight.SemiBold, size = 15, lines = 1)
            if (note != null) Label(note, size = 12, muted = true, lines = 2)
        }
        if (badgeText != null) {
            StatusBadge(badgeText, badgeTone)
        }
        if (value.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (value != "›" || badgeText == null) {
                    Label(value, muted = true, size = if (value == "›") 22 else 13)
                }
                if (needsChevron) Label("›", muted = true, size = 20)
            }
        }
        if (badgeText != null && value == "›") {
            Label("›", muted = true, size = 22)
        }
    }
}

@Composable
internal fun Entry(
    title: String,
    note: String? = null,
    value: String = "›",
    action: (() -> Unit)? = null,
    titleLines: Int = 1,
    noteLines: Int = 2
) {
    val click = if (action != null) Modifier.clickable(role = Role.Button, onClick = action) else Modifier
    val needsChevron = action != null && value.isNotEmpty() &&
        !value.endsWith("›") && !value.endsWith("↗") && !value.endsWith("✓")
    Row(
        Modifier.fillMaxWidth()
            .then(click)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RowTitle(title, note, noteLines, titleLines)
        if (value.isNotEmpty() && (action != null || value != "›")) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(value, muted = true, size = if (value == "›") 22 else 14)
                if (needsChevron) Label("›", muted = true, size = 20)
            }
        }
    }
}

@Composable
internal fun Toggle(
    title: String,
    note: String?,
    on: Boolean,
    enabled: Boolean = true,
    noteLines: Int = 2,
    change: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = change)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RowTitle(title, note, noteLines)
        Box(
            Modifier.size(40.dp, 24.dp)
                .clip(RoundedCornerShape(50))
                .background(colorResource(if (on) R.color.ink else R.color.page))
                .border(1.dp, if (on) Color.Transparent else colorResource(R.color.rule), RoundedCornerShape(50))
                .padding(3.dp),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
        ) {
            Spacer(
                Modifier.size(18.dp)
                    .background(
                        if (on) colorResource(R.color.page) else colorResource(R.color.quiet),
                        RoundedCornerShape(50)
                    )
            )
        }
    }
}
