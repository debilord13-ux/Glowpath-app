package com.musicplayer.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musicplayer.data.log.AppLogger
import com.musicplayer.ui.theme.*
import com.musicplayer.viewmodel.MusicViewModel
import kotlin.math.roundToInt

// ─────────────────────────────────────────────────────────────────────────────
// EQ Presets — каждый пресет = список gain-значений для 10 полос (в dB, -12..+12)
// Полосы: 32Hz, 64Hz, 125Hz, 250Hz, 500Hz, 1kHz, 2kHz, 4kHz, 8kHz, 16kHz
// ─────────────────────────────────────────────────────────────────────────────

data class EqPreset(val name: String, val gains: List<Float>)

val EQ_BANDS = listOf("32Hz", "64Hz", "125Hz", "250Hz", "500Hz", "1kHz", "2kHz", "4kHz", "8kHz", "16kHz")

val EQ_PRESETS = listOf(
    EqPreset("Плоский",           listOf(0f,  0f,  0f,  0f,  0f,  0f,  0f,  0f,  0f,  0f)),
    EqPreset("Рок",               listOf(5f,  4f,  3f, -1f, -2f,  0f,  2f,  4f,  5f,  5f)),
    EqPreset("Поп",               listOf(-1f, 0f,  2f,  4f,  4f,  2f,  0f, -1f, -1f, -1f)),
    EqPreset("Джаз",              listOf(4f,  3f,  1f,  2f, -1f, -1f,  0f,  1f,  2f,  3f)),
    EqPreset("Классика",          listOf(5f,  4f,  3f,  2f,  0f,  0f, -1f, -2f, -3f, -4f)),
    EqPreset("Электроника",       listOf(7f,  6f,  4f,  0f, -3f,  0f,  3f,  5f,  6f,  7f)),
    EqPreset("Хип-хоп",          listOf(6f,  5f,  4f,  2f, -1f, -1f,  2f,  3f,  4f,  4f)),
    EqPreset("R&B",               listOf(6f,  5f,  2f, -1f, -3f,  0f,  3f,  4f,  5f,  5f)),
    EqPreset("Металл",            listOf(6f,  4f,  2f, -1f, -3f, -1f,  2f,  4f,  6f,  7f)),
    EqPreset("Акустика",          listOf(4f,  3f,  2f,  2f,  1f,  0f,  0f,  1f,  2f,  3f)),
    EqPreset("Вокал",             listOf(-1f,-2f,  0f,  3f,  4f,  5f,  4f,  2f,  1f, -1f)),
    EqPreset("Бас-буст",          listOf(8f,  7f,  5f,  3f,  0f, -1f, -2f, -2f, -1f,  0f)),
    EqPreset("Высокие частоты",   listOf(-2f,-2f, -1f,  0f,  0f,  1f,  3f,  5f,  7f,  8f)),
    EqPreset("Ночной режим",      listOf(2f,  2f,  1f,  0f, -1f, -2f, -3f, -4f, -5f, -6f)),
    EqPreset("Глубокий бас",      listOf(10f, 8f,  5f,  2f, -1f, -2f, -2f, -1f,  0f,  0f)),
    EqPreset("Танцевальный",      listOf(5f,  6f,  4f, -1f, -3f,  1f,  4f,  5f,  5f,  5f)),
    EqPreset("Студийный",         listOf(1f,  1f,  0f, -1f, -1f,  0f,  1f,  2f,  2f,  1f)),
    EqPreset("Живой концерт",     listOf(-3f,-1f,  1f,  3f,  4f,  5f,  4f,  3f,  2f, -1f)),
    EqPreset("Пользовательский",  listOf(0f,  0f,  0f,  0f,  0f,  0f,  0f,  0f,  0f,  0f)),
)

// ─────────────────────────────────────────────────────────────────────────────
// Equalizer Screen (полноэкранный; открытие — из карточки песни)
// ─────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerScreen(
    viewModel: MusicViewModel,
    compact: Boolean,
    onBack: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current

    val savedGains by viewModel.eqGains.collectAsState()
    val savedEnabled by viewModel.eqEnabled.collectAsState()
    val savedPresetName by viewModel.eqPresetName.collectAsState()
    val audioOutput by viewModel.audioOutput.collectAsState()
    val spatialAudio by viewModel.spatialAudio.collectAsState()
    val savedPreampGain by viewModel.preampGain.collectAsState()
    val savedAudioBalance by viewModel.audioBalance.collectAsState()

    var enabled by remember(savedEnabled) { mutableStateOf(savedEnabled) }
    var gains by remember(savedGains) { mutableStateOf(savedGains.toMutableList()) }
    var selectedPreset by remember(savedPresetName) {
        mutableStateOf(EQ_PRESETS.find { it.name == savedPresetName } ?: EQ_PRESETS[0])
    }
    var preampGain by remember(savedPreampGain) { mutableFloatStateOf(savedPreampGain) }
    var audioBalance by remember(savedAudioBalance) { mutableFloatStateOf(savedAudioBalance) }

    fun applyPreset(preset: EqPreset) {
        selectedPreset = preset
        gains = preset.gains.toMutableList()
        viewModel.updateEqGains(preset.gains)
        viewModel.setEqPresetName(preset.name)
    }

    // Общие колбэки для обычного и компактного режимов — чтобы поведение
    // (обновление gains, пресета, журнал) было идентичным в обоих интерфейсах.
    val onGainChange: (Int, Float) -> Unit = { idx, v ->
        gains = gains.toMutableList().also { it[idx] = v }
        viewModel.updateEqGains(gains)
        if (selectedPreset != EQ_PRESETS.last()) {
            selectedPreset = EQ_PRESETS.last()
            viewModel.setEqPresetName(EQ_PRESETS.last().name)
        }
    }
    val onPreampChange: (Float) -> Unit = { v ->
        preampGain = v
        viewModel.setPreAmpGain(v)
    }
    val onBalanceChange: (Float) -> Unit = { v ->
        audioBalance = v
        viewModel.setAudioBalance(v)
    }
    val onOutputSelect: (String) -> Unit = { key ->
        // Лог пишет сам MusicViewModel.setAudioOutput — здесь не дублируем.
        viewModel.setAudioOutput(key)
    }
    val onSpatialToggle: (Boolean) -> Unit = { value ->
        viewModel.setSpatialAudio(value)
    }
    val onReset: () -> Unit = {
        applyPreset(EQ_PRESETS[0])
        viewModel.setEqEnabled(true)
        enabled = true
        preampGain = 0f
        viewModel.setPreAmpGain(0f)
        audioBalance = 0f
        viewModel.setAudioBalance(0f)
        AppLogger.event("Эквалайзер", "Сброс к плоскому профилю (0 dB, preamp 0, баланс по центру)")
    }
    val onSave: () -> Unit = {
        AppLogger.action("Эквалайзер", "Сохранение профиля эквалайзера") {
            viewModel.updateEqGains(gains)
            viewModel.setEqPresetName(selectedPreset.name)
            viewModel.setEqEnabled(enabled)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bgDeep)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, "Назад", tint = c.textPrimary)
            }
            Text(
                "Эквалайзер",
                color = c.textPrimary,
                fontFamily = font,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                modifier = Modifier.weight(1f).padding(start = 8.dp)
            )
            Text(
                if (enabled) "ВКЛ" else "ВЫКЛ",
                color = if (enabled) c.accent else c.textDisabled,
                fontFamily = font,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                modifier = Modifier.padding(end = 4.dp)
            )
            Switch(
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    viewModel.setEqEnabled(it)
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = c.bgDeep, checkedTrackColor = c.accent,
                    uncheckedThumbColor = c.textDisabled, uncheckedTrackColor = c.bgCard
                )
            )
            Spacer(Modifier.width(8.dp))
        }

        if (compact) {
            // Компактный экспериментальный режим: весь функционал, БЕЗ прокрутки.
            // Полосы частот растягиваются на всё свободное место (взвешенный блок),
            // поэтому пустот посреди экрана нет ни на телефоне, ни на планшете.
            EqualizerUnifiedBody(
                gains = gains,
                enabled = enabled,
                bandsFillHeight = true,
                bandSliderHeight = 0.dp,
                onGainChange = onGainChange,
                preampGain = preampGain,
                audioBalance = audioBalance,
                onPreampChange = onPreampChange,
                onBalanceChange = onBalanceChange,
                audioOutput = audioOutput,
                spatialAudio = spatialAudio,
                onOutputSelect = onOutputSelect,
                onSpatialToggle = onSpatialToggle,
                selectedPresetName = selectedPreset.name,
                onApplyPreset = { preset -> applyPreset(preset) },
                onReset = onReset,
                onSave = onSave,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val bandHeight = (maxHeight * 0.34f).coerceIn(200.dp, 320.dp)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                EqualizerUnifiedBody(
                    gains = gains,
                    enabled = enabled,
                    bandsFillHeight = false,
                    bandSliderHeight = bandHeight,
                    onGainChange = onGainChange,
                    preampGain = preampGain,
                    audioBalance = audioBalance,
                    onPreampChange = onPreampChange,
                    onBalanceChange = onBalanceChange,
                    audioOutput = audioOutput,
                    spatialAudio = spatialAudio,
                    onOutputSelect = onOutputSelect,
                    onSpatialToggle = onSpatialToggle,
                    selectedPresetName = selectedPreset.name,
                    onApplyPreset = { preset -> applyPreset(preset) },
                    onReset = onReset,
                    onSave = onSave,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(24.dp))
            }
        }
        } // else — обычный прокручиваемый режим
    }
}

/**
 * Единая раскладка эквалайзера — используется и на полноэкранном экране, и в
 * шторке из карточки песни, и в компактном, и в обычном режимах.
 *
 * Порядок блоков (как в привычном интерфейсе): полосы частот → пресеты →
 * вывод звука + 3D → предусиление/баланс → сброс/сохранение → профиль.
 * Полосы — главный элемент: в компактном режиме (bandsFillHeight) они
 * растягиваются на ВСЁ свободное место через weight, поэтому пустот
 * посреди экрана нет ни на телефоне, ни на планшете.
 */
@Composable
private fun EqualizerUnifiedBody(
    gains: List<Float>,
    enabled: Boolean,
    bandsFillHeight: Boolean,
    bandSliderHeight: Dp,
    onGainChange: (Int, Float) -> Unit,
    preampGain: Float,
    audioBalance: Float,
    onPreampChange: (Float) -> Unit,
    onBalanceChange: (Float) -> Unit,
    audioOutput: String,
    spatialAudio: Boolean,
    onOutputSelect: (String) -> Unit,
    onSpatialToggle: (Boolean) -> Unit,
    selectedPresetName: String,
    onApplyPreset: (EqPreset) -> Unit,
    onReset: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // ── Полосы частот — главный элемент ─────────────────────────────────
        if (bandsFillHeight) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // «Накладные расходы» полосы: значение dB сверху, подпись
                    // частоты снизу, паддинги карточки.
                    val trackHeight = (maxHeight - 66.dp).coerceAtLeast(150.dp)
                    EqBandSliders(
                        gains = gains,
                        enabled = enabled,
                        sliderHeight = trackHeight,
                        onGainChange = onGainChange,
                    )
                }
            }
        } else {
            EqBandSliders(
                gains = gains,
                enabled = enabled,
                sliderHeight = bandSliderHeight,
                onGainChange = onGainChange,
            )
        }

        // ── Пресеты: горизонтальная лента ──────────────────────────────────
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(EQ_PRESETS) { preset ->
                val sel = preset.name == selectedPresetName
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (sel) c.accent else c.bgCard)
                        .clickable { onApplyPreset(preset) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        preset.name,
                        color = if (sel) c.bgDeep else c.textSecondary,
                        fontFamily = font,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
            }
        }

        // ── Вывод звука + 3D: одна строка чипов ────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Режим вывода: только СТЕРЕО — варианты «Динамик»/«Трубка» убраны
            // по просьбе пользователя (они и так не меняли реальный аудиотракт).
            val outputs = listOf(
                Triple("STEREO", Icons.Rounded.Headphones, "Стерео"),
            )
            outputs.forEach { (key, icon, label) ->
                val sel = audioOutput == key
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (sel) c.accent else c.bgCard)
                        .clickable { onOutputSelect(key) }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Icon(icon, null, tint = if (sel) c.bgDeep else c.textSecondary, modifier = Modifier.size(18.dp))
                        Text(label, color = if (sel) c.bgDeep else c.textSecondary, fontFamily = font, fontSize = 10.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
            // 3D-переключатель — чип той же высоты, что и вывод звука
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (spatialAudio) c.accentVar.copy(alpha = 0.9f) else c.bgCard)
                    .clickable { onSpatialToggle(!spatialAudio) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.SurroundSound, null, tint = if (spatialAudio) c.bgDeep else c.textSecondary, modifier = Modifier.size(18.dp))
                    Text(
                        if (spatialAudio) "3D вкл" else "3D выкл",
                        color = if (spatialAudio) c.bgDeep else c.textSecondary,
                        fontFamily = font,
                        fontSize = 10.sp,
                        fontWeight = if (spatialAudio) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }

        // ── Предусиление и баланс ──────────────────────────────────────────
        EqPreAmpAndBalanceSection(
            preampGain = preampGain,
            audioBalance = audioBalance,
            enabled = enabled,
            onPreampChange = onPreampChange,
            onBalanceChange = onBalanceChange,
        )

        // ── Сбросить / Сохранить ────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onReset,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = c.textSecondary),
                border = BorderStroke(1.dp, c.divider),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Сбросить", fontFamily = font, fontSize = 13.sp)
            }
            Button(
                onClick = onSave,
                colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.bgDeep),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Save, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Сохранить", fontFamily = font, fontSize = 13.sp)
            }
        }

        Text(
            "Текущий профиль: $selectedPresetName",
            color = c.textDisabled, fontFamily = font, fontSize = 11.sp
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// EQ Spectrum Visualizer
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun EqSpectrumVisualizer(gains: List<Float>, enabled: Boolean) {
    val c = MaterialTheme.colorScheme
    val alpha = if (enabled) 1f else 0.35f

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(110.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.bgCard)
            .padding(12.dp)
    ) {
        val w = size.width
        val h = size.height
        val midY = h / 2f
        val gainScale = h / 28f

        if (gains.isEmpty()) return@Canvas

        drawLine(
            color = c.divider.copy(alpha = 0.5f * alpha),
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1f
        )
        listOf(-6f, 6f).forEach { db ->
            val y = midY - db * gainScale
            drawLine(
                color = c.divider.copy(alpha = 0.25f * alpha),
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = 0.5f
            )
        }

        val path = Path()
        val n = gains.size
        gains.forEachIndexed { i, gain ->
            val x = w * i / (n - 1f)
            val y = (midY - gain * gainScale).coerceIn(0f, h)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        val fillPath = Path().apply {
            addPath(path)
            lineTo(w, midY); lineTo(0f, midY); close()
        }
        drawPath(
            fillPath,
            brush = Brush.verticalGradient(
                listOf(c.accent.copy(alpha = 0.35f * alpha), c.accent.copy(alpha = 0.0f)),
                startY = 0f, endY = h
            )
        )
        drawPath(path, color = c.accent.copy(alpha = alpha), style = androidx.compose.ui.graphics.drawscope.Stroke(
            width = 2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round
        ))
        gains.forEachIndexed { i, gain ->
            val x = w * i / (n - 1f)
            val y = (midY - gain * gainScale).coerceIn(0f, h)
            drawCircle(c.accent.copy(alpha = alpha), 4f, Offset(x, y))
            drawCircle(c.bgCard, 2f, Offset(x, y))
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// EQ Band Sliders
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun EqBandSliders(
    gains: List<Float>,
    enabled: Boolean,
    onGainChange: (Int, Float) -> Unit,
    sliderHeight: Dp = 130.dp
) {
    val c = MaterialTheme.colorScheme

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.bgCard)
            .padding(horizontal = 12.dp, vertical = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            EQ_BANDS.forEachIndexed { i, label ->
                val gain = gains.getOrElse(i) { 0f }
                SingleBandSlider(
                    label = label,
                    gain = gain,
                    enabled = enabled,
                    sliderHeight = sliderHeight,
                    onGainChange = { onGainChange(i, it) }
                )
            }
        }
    }
}

@Composable
private fun SingleBandSlider(
    label: String,
    gain: Float,
    enabled: Boolean,
    onGainChange: (Float) -> Unit,
    sliderHeight: Dp = 130.dp
) {
    val c = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current
    val alpha = if (enabled) 1f else 0.4f
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current

    val animGain by animateFloatAsState(
        targetValue = gain,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
        label = "animGain"
    )

    var accumulatedDrag by remember { mutableFloatStateOf(0f) }
    var lastHapticGain by remember { mutableFloatStateOf(gain) }
    // Свежий gain внутри долгоживущего pointerInput: ключ ЖЕСТА — только enabled.
    // Раньше ключ включал gain, и на каждом шаге драга pointerInput перезапускался,
    // на мгновение переставая потреблять события — вертикальный скролл экрана
    // перехватывал жест, и меню «уезжало» при движении рычажка.
    val latestGain by rememberUpdatedState(gain)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(30.dp)
    ) {
        Text(
            text = if (gain >= 0) "+${gain.roundToInt()}" else "${gain.roundToInt()}",
            color = if (gain == 0f) c.textDisabled.copy(alpha = alpha) else c.accent.copy(alpha = alpha),
            fontFamily = font, fontSize = 10.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(4.dp))

        val density = androidx.compose.ui.platform.LocalDensity.current
        val sliderHeightPx = with(density) { sliderHeight.toPx() }

        Box(
            modifier = Modifier
                .width(26.dp)
                .height(sliderHeight)
                .clip(RoundedCornerShape(13.dp))
                .background(c.bgElevated)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        accumulatedDrag = 0f
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) { change.consume(); break }
                            val dy = change.position.y - change.previousPosition.y
                            accumulatedDrag += dy
                            change.consume()
                            val dbPerPixel = 24f / sliderHeightPx
                            val rawNew = latestGain - accumulatedDrag * dbPerPixel
                            val snapped = rawNew.coerceIn(-12f, 12f).let { (it * 2f).roundToInt() / 2f }
                            if (snapped != latestGain) {
                                if (kotlin.math.abs(snapped - lastHapticGain) >= 1f) {
                                    haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                    lastHapticGain = snapped
                                }
                                onGainChange(snapped)
                                accumulatedDrag = 0f
                            }
                        }
                    }
                }
                .drawBehind {
                    val w = size.width
                    val h = size.height
                    val centerY = h / 2f
                    val fillFrac = (animGain / 24f)
                    val fillTop  = (centerY - fillFrac * h).coerceIn(0f, h)
                    val fillBot  = centerY
                    val top = minOf(fillTop, fillBot)
                    val bot = maxOf(fillTop, fillBot)
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = if (animGain >= 0f)
                                listOf(c.accent.copy(alpha = 0.9f * alpha), c.accent.copy(alpha = 0.5f * alpha))
                            else
                                listOf(c.accentMuted.copy(alpha = 0.5f * alpha), c.accentMuted.copy(alpha = 0.9f * alpha)),
                            startY = top, endY = bot
                        ),
                        topLeft = Offset(0f, top),
                        size = androidx.compose.ui.geometry.Size(w, (bot - top).coerceAtLeast(0f))
                    )
                    drawLine(color = c.divider.copy(alpha = alpha), start = Offset(0f, centerY), end = Offset(w, centerY), strokeWidth = 1.5f)
                    val thumbY = (centerY - (animGain / 12f) * (h / 2f)).coerceIn(8f, h - 8f)
                    drawCircle(c.accent.copy(alpha = alpha), 13f, Offset(w / 2f, thumbY))
                    drawCircle(c.bgDeep, 6f, Offset(w / 2f, thumbY))
                }
        ) {}

        Spacer(Modifier.height(6.dp))
        Text(
            label, color = c.textDisabled.copy(alpha = alpha),
            fontFamily = font, fontSize = 9.sp, textAlign = TextAlign.Center, lineHeight = 11.sp
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Info Knob Card
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun EqKnobCard(
    label: String,
    value: Float,
    modifier: Modifier = Modifier,
    color: Color,
    enabled: Boolean
) {
    val c = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current
    val alpha = if (enabled) 1f else 0.4f
    val norm = ((value + 12f) / 24f).coerceIn(0f, 1f)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(c.bgCard)
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Canvas(modifier = Modifier.size(52.dp)) {
            val strokeW = 6f
            val r = size.minDimension / 2f - strokeW
            drawArc(color = c.bgElevated, startAngle = 135f, sweepAngle = 270f, useCenter = false,
                style = androidx.compose.ui.graphics.drawscope.Stroke(strokeW, cap = StrokeCap.Round),
                topLeft = Offset(strokeW, strokeW), size = androidx.compose.ui.geometry.Size(r * 2f, r * 2f))
            drawArc(color = color.copy(alpha = alpha), startAngle = 135f, sweepAngle = 270f * norm, useCenter = false,
                style = androidx.compose.ui.graphics.drawscope.Stroke(strokeW, cap = StrokeCap.Round),
                topLeft = Offset(strokeW, strokeW), size = androidx.compose.ui.geometry.Size(r * 2f, r * 2f))
        }
        Text("${if (value >= 0f) "+" else ""}${value.roundToInt()} dB", color = color.copy(alpha = alpha), fontFamily = font, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Text(label, color = c.textDisabled.copy(alpha = alpha), fontFamily = font, fontSize = 10.sp)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Equalizer Bottom Sheet Content (from TrackSettingsOverlay)

@Composable
fun EqualizerSheetContent(
    viewModel: MusicViewModel,
    compact: Boolean,
    onDismiss: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current

    val savedGains by viewModel.eqGains.collectAsState()
    val savedEnabled by viewModel.eqEnabled.collectAsState()
    val savedPresetName by viewModel.eqPresetName.collectAsState()
    val audioOutput by viewModel.audioOutput.collectAsState()
    val spatialAudio by viewModel.spatialAudio.collectAsState()
    val savedPreampGain by viewModel.preampGain.collectAsState()
    val savedAudioBalance by viewModel.audioBalance.collectAsState()

    var enabled by remember(savedEnabled) { mutableStateOf(savedEnabled) }
    var gains by remember(savedGains) { mutableStateOf(savedGains.toMutableList()) }
    var selectedPreset by remember(savedPresetName) {
        mutableStateOf(EQ_PRESETS.find { it.name == savedPresetName } ?: EQ_PRESETS[0])
    }
    var preampGain by remember(savedPreampGain) { mutableFloatStateOf(savedPreampGain) }
    var audioBalance by remember(savedAudioBalance) { mutableFloatStateOf(savedAudioBalance) }

    fun applyPreset(preset: EqPreset) {
        selectedPreset = preset
        gains = preset.gains.toMutableList()
        viewModel.updateEqGains(preset.gains)
        viewModel.setEqPresetName(preset.name)
    }

    val onGainChange: (Int, Float) -> Unit = { idx, v ->
        gains = gains.toMutableList().also { it[idx] = v }
        viewModel.updateEqGains(gains)
        if (selectedPreset != EQ_PRESETS.last()) {
            selectedPreset = EQ_PRESETS.last()
            viewModel.setEqPresetName(EQ_PRESETS.last().name)
        }
    }

    // Шторка из карточки песни использует ту же раскладку, что и полноэкранный
    // эквалайзер: экспериментальный переключатель «Компактный эквалайзер»
    // действует и здесь. Раньше из карточки всегда открывался старый
    // прокручиваемый вариант, даже когда настройка включена.
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
    ) {
        val sheetMaxHeight = maxHeight
        Column(
            modifier = if (compact) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 20.dp)
            },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // ── Шапка: название, пресет и выключатель ──────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Эквалайзер", color = c.textPrimary, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    Text(selectedPreset.name, color = c.textSecondary, fontFamily = font, fontSize = 12.sp)
                }
                Text(if (enabled) "ВКЛ" else "ВЫКЛ", color = if (enabled) c.accent else c.textDisabled, fontFamily = font, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Spacer(Modifier.width(6.dp))
                Switch(enabled, {
                    enabled = it
                    viewModel.setEqEnabled(it)
                }, colors = SwitchDefaults.colors(checkedThumbColor = c.bgDeep, checkedTrackColor = c.accent, uncheckedThumbColor = c.textDisabled, uncheckedTrackColor = c.bgCard))
            }

            EqualizerUnifiedBody(
                gains = gains,
                enabled = enabled,
                bandsFillHeight = compact,
                bandSliderHeight = (sheetMaxHeight * 0.30f).coerceIn(170.dp, 260.dp),
                onGainChange = onGainChange,
                preampGain = preampGain,
                audioBalance = audioBalance,
                onPreampChange = { v ->
                    preampGain = v
                    viewModel.setPreAmpGain(v)
                },
                onBalanceChange = { v ->
                    audioBalance = v
                    viewModel.setAudioBalance(v)
                },
                audioOutput = audioOutput,
                spatialAudio = spatialAudio,
                onOutputSelect = { key ->
                    // Лог пишет сам MusicViewModel.setAudioOutput — здесь не дублируем.
                    viewModel.setAudioOutput(key)
                },
                onSpatialToggle = { viewModel.setSpatialAudio(it) },
                selectedPresetName = selectedPreset.name,
                onApplyPreset = { applyPreset(it) },
                onReset = {
                    applyPreset(EQ_PRESETS[0])
                    enabled = true
                    preampGain = 0f
                    audioBalance = 0f
                    viewModel.setEqEnabled(true)
                    viewModel.setPreAmpGain(0f)
                    viewModel.setAudioBalance(0f)
                    AppLogger.event("Эквалайзер", "Сброс к плоскому профилю (0 dB, preamp 0, баланс по центру)")
                },
                onSave = {
                    viewModel.updateEqGains(gains)
                    viewModel.setEqPresetName(selectedPreset.name)
                    viewModel.setEqEnabled(enabled)
                    onDismiss()
                },
                modifier = if (compact) {
                    Modifier.fillMaxSize().padding(horizontal = 16.dp)
                } else {
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                },
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Pre-Amp & Balance Section
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun EqPreAmpAndBalanceSection(
    preampGain: Float,
    audioBalance: Float,
    enabled: Boolean,
    onPreampChange: (Float) -> Unit,
    onBalanceChange: (Float) -> Unit
) {
    val c = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current
    val alpha = if (enabled) 1f else 0.4f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.bgCard)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // ── Pre-Amp: заголовок, значение и сброс в одну строку ───────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Предусиление (Pre-Amp)",
                color = c.textPrimary.copy(alpha = alpha),
                fontFamily = font,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f)
            )
            val preampLabel = when {
                preampGain > 0f -> "+${preampGain.roundToInt()} dB"
                preampGain < 0f -> "${preampGain.roundToInt()} dB"
                else -> "0 dB"
            }
            Text(
                preampLabel,
                color = c.accent.copy(alpha = alpha),
                fontFamily = font,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
            if (preampGain != 0f) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(c.bgElevated)
                        .clickable(enabled = enabled) { onPreampChange(0f) }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        "Центр",
                        color = c.textSecondary.copy(alpha = alpha),
                        fontFamily = font,
                        fontSize = 10.sp
                    )
                }
            }
        }

        val preampFillColor = when {
            preampGain > 0f -> c.accent
            preampGain < 0f -> c.accentMuted
            else -> c.textDisabled
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "-12",
                color = c.textDisabled.copy(alpha = alpha),
                fontFamily = font,
                fontSize = 10.sp
            )
            androidx.compose.material3.Slider(
                value = preampGain,
                onValueChange = { if (enabled) onPreampChange(it) },
                valueRange = -12f..12f,
                steps = 47,
                modifier = Modifier.weight(1f),
                colors = androidx.compose.material3.SliderDefaults.colors(
                    thumbColor = preampFillColor.copy(alpha = alpha),
                    activeTrackColor = preampFillColor.copy(alpha = alpha),
                    inactiveTrackColor = c.bgElevated.copy(alpha = alpha),
                    activeTickColor = androidx.compose.ui.graphics.Color.Transparent,
                    inactiveTickColor = androidx.compose.ui.graphics.Color.Transparent
                ),
                enabled = enabled
            )
            Text(
                "+12",
                color = c.textDisabled.copy(alpha = alpha),
                fontFamily = font,
                fontSize = 10.sp
            )
        }

        androidx.compose.material3.Divider(color = c.divider.copy(alpha = 0.5f))

        // ── Баланс: заголовок, значение и сброс в одну строку ────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Баланс Л/П",
                color = c.textPrimary.copy(alpha = alpha),
                fontFamily = font,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f)
            )
            val balanceLabel = when {
                audioBalance < -0.05f -> "Левый ${(audioBalance * -100).roundToInt()}%"
                audioBalance > 0.05f  -> "Правый ${(audioBalance * 100).roundToInt()}%"
                else -> "Центр"
            }
            Text(
                balanceLabel,
                color = balanceFillColor(audioBalance, c).copy(alpha = alpha),
                fontFamily = font,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
            if (kotlin.math.abs(audioBalance) > 0.05f) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(c.bgElevated)
                        .clickable(enabled = enabled) { onBalanceChange(0f) }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        "Центр",
                        color = c.textSecondary.copy(alpha = alpha),
                        fontFamily = font,
                        fontSize = 10.sp
                    )
                }
            }
        }

        val balanceFillColor = when {
            audioBalance < -0.05f -> c.accentVar
            audioBalance > 0.05f  -> c.accentMuted
            else -> c.textDisabled
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "Л",
                color = if (audioBalance < -0.05f) c.accent.copy(alpha = alpha) else c.textDisabled.copy(alpha = alpha),
                fontFamily = font,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
            androidx.compose.material3.Slider(
                value = audioBalance,
                onValueChange = { if (enabled) onBalanceChange(it) },
                valueRange = -1f..1f,
                modifier = Modifier.weight(1f),
                colors = androidx.compose.material3.SliderDefaults.colors(
                    thumbColor = balanceFillColor.copy(alpha = alpha),
                    activeTrackColor = balanceFillColor.copy(alpha = alpha),
                    inactiveTrackColor = c.bgElevated.copy(alpha = alpha),
                    activeTickColor = androidx.compose.ui.graphics.Color.Transparent,
                    inactiveTickColor = androidx.compose.ui.graphics.Color.Transparent
                ),
                enabled = enabled
            )
            Text(
                "П",
                color = if (audioBalance > 0.05f) c.accent.copy(alpha = alpha) else c.textDisabled.copy(alpha = alpha),
                fontFamily = font,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun balanceFillColor(balance: Float, c: ColorScheme): androidx.compose.ui.graphics.Color = when {
    balance < -0.05f -> c.accentVar
    balance > 0.05f  -> c.accentMuted
    else -> c.textDisabled
}
