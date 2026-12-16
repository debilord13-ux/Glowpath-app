package com.musicplayer.ui.components

import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode as AnimationRepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.musicplayer.data.RepeatMode
import com.musicplayer.data.Song
import com.musicplayer.data.log.AppLogger
import com.musicplayer.ui.theme.LocalAppFontFamily
import com.musicplayer.viewmodel.MusicViewModel
import com.musicplayer.viewmodel.SleepTimerAction
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private val QueueTitleRowHeight = 48.dp
private val QueueHandleHeight = 18.dp

/** Что показывает нижняя панель плеера: список очереди или таймер сна. */
private enum class PlayerQueuePanelMode { QUEUE, SLEEP_TIMER }

// Дополнительный отступ сверху у раскрытой очереди СВЕРХ статус-бара.
// В latentjam шторка останавливается ровно под статус-баром, поэтому 0.dp.
// Хочешь больше воздуха сверху — увеличь это значение.
private val QueueExpandedTopGap = 0.dp
private val NextUpHeight = 36.dp
private val CoverBaseSize = 280.dp
private val PortraitFixedContentHeight = 506.dp

val PlayerQueuePeekHeight: Dp = QueueHandleHeight + QueueTitleRowHeight

private object QueueMotion {
    const val QUICK_MS = 120
    const val APPEAR_MS = 220
    const val REPLACE_MS = 180
    const val REDUCED_MS = 80
    val NavigationEasing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
}

data class QueueDisplay(val title: String, val artist: String, val artUri: Uri?)

class PlayerQueueSlots internal constructor(
    val nextUp: @Composable () -> Unit,
    val coverFit: Float,
)

private class QueueIdentity(val hasDuplicates: Boolean)

private fun queueHasDuplicateIds(queue: List<Song>): Boolean {
    val seen = HashSet<Long>(queue.size * 2)
    for (item in queue) {
        if (!seen.add(item.id)) return true
    }
    return false
}

private fun createQueueDisplay(
    titles: Map<Long, String>,
    artists: Map<Long, String>,
    arts: Map<Long, Uri>,
): (Song) -> QueueDisplay = { item ->
    val artist = artists[item.id] ?: item.artist
    QueueDisplay(
        title = titles[item.id] ?: item.title,
        artist = if (artist != "<unknown>" && artist.isNotBlank()) artist else "Неизвестный",
        artUri = arts[item.id] ?: item.albumArtUri,
    )
}

private fun queueSaturation(color: Color): Float {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    return hsv[1]
}

private fun queueAccent(gradient: List<Color>, fallback: Color): Color {
    val best = gradient.maxByOrNull { queueSaturation(it) } ?: return fallback
    return if (queueSaturation(best) < 0.12f) fallback else best
}

@Composable
private fun queueAccentInk(vivid: Color): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) {
        lerp(vivid, Color.White, 0.7f)
    } else {
        lerp(vivid, Color.Black, 0.7f)
    }

/**
 * Панель очереди в цвет трека: берём «тёмный» конец градиента обложки — оттенок другой,
 * не тот светлый, которым красятся кнопки плеера. Яркость выравнивается по яркости
 * подложки темы, поэтому контраст текстов и иконок внутри панели не меняется.
 */
private fun deriveQueuePanelColor(gradient: List<Color>, base: Color): Color? {
    if (gradient.isEmpty()) return null
    val source = gradient.last()
    val diff = base.luminance() - source.luminance()
    val toneMatched = if (diff > 0f) lerp(source, Color.White, diff) else lerp(source, Color.Black, -diff)
    // Мягкое смешивание: панель остаётся спокойной подложкой, а не ярким акцентом
    return lerp(base, toneMatched, 0.45f)
}

/** Перекраска панели в такт кроссфейду фона (1000 мс), как у кнопок плеера. */
@Composable
private fun rememberQueuePanelColor(gradient: List<Color>, base: Color, enabled: Boolean): Color {
    val target = if (enabled) deriveQueuePanelColor(gradient, base) ?: base else base
    return animateColorAsState(target, tween(1000), label = "queue-panel-color").value
}

@Composable
private fun rememberQueueReduceMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun readPreference(): Boolean =
        runCatching {
            Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    val reduced = remember(resolver) { mutableStateOf(readPreference()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced.value = readPreference()
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced.value
}

private fun queueFadeThrough(reduceMotion: Boolean): ContentTransform {
    // Плавное изменение ВЫСОТЫ панели при переключении «Очередь ↔ Таймер»:
    // без SizeTransform высота шторки менялась скачком. С ним панель плавно
    // «туды-сюды» меняет размер под новое содержимое.
    val sizeTransform = if (reduceMotion) {
        null
    } else {
        SizeTransform { _, _ ->
            tween(
                durationMillis = QueueMotion.APPEAR_MS + 60,
                easing = QueueMotion.NavigationEasing,
            )
        }
    }
    if (reduceMotion) {
        return ContentTransform(
            targetContentEnter = fadeIn(tween(QueueMotion.REDUCED_MS)),
            initialContentExit = fadeOut(tween(QueueMotion.REDUCED_MS)),
            sizeTransform = null,
        )
    }
    return ContentTransform(
        targetContentEnter = fadeIn(
            tween(
                durationMillis = QueueMotion.APPEAR_MS - QueueMotion.QUICK_MS / 2,
                delayMillis = QueueMotion.QUICK_MS / 2,
                easing = LinearEasing,
            ),
        ),
        initialContentExit = fadeOut(tween(QueueMotion.REDUCED_MS, easing = LinearEasing)),
        sizeTransform = sizeTransform,
    )
}

private fun queueIconTransform(reduceMotion: Boolean): ContentTransform {
    if (reduceMotion) {
        return ContentTransform(
            targetContentEnter = fadeIn(tween(QueueMotion.REDUCED_MS)),
            initialContentExit = fadeOut(tween(QueueMotion.REDUCED_MS)),
            sizeTransform = null,
        )
    }
    return ContentTransform(
        targetContentEnter = fadeIn(tween(QueueMotion.QUICK_MS, easing = LinearEasing)) +
            scaleIn(tween(QueueMotion.QUICK_MS, easing = QueueMotion.NavigationEasing), initialScale = 0.92f),
        initialContentExit = fadeOut(tween(QueueMotion.REDUCED_MS, easing = LinearEasing)) +
            scaleOut(tween(QueueMotion.REDUCED_MS), targetScale = 0.92f),
        sizeTransform = null,
    )
}

private fun Modifier.queueInactiveForMotion(inactive: Boolean): Modifier = if (!inactive) {
    this
} else {
    clearAndSetSemantics { }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        }
}

private fun Modifier.fadingListTop(
    height: Dp = 10.dp,
    enabled: () -> Boolean,
): Modifier = drawWithCache {
    val fadeHeight = height.toPx().coerceIn(0f, size.height)
    val stripBounds = Rect(0f, 0f, size.width, fadeHeight)
    val layerPaint = Paint()
    val mask = Brush.verticalGradient(
        colors = listOf(Color.Transparent, Color.Black),
        startY = 0f,
        endY = fadeHeight.coerceAtLeast(1f),
    )
    onDrawWithContent {
        if (!enabled() || fadeHeight <= 0f) {
            drawContent()
        } else {
            clipRect(top = fadeHeight) { this@onDrawWithContent.drawContent() }
            clipRect(bottom = fadeHeight) {
                val canvas = drawContext.canvas
                canvas.saveLayer(stripBounds, layerPaint)
                try {
                    this@onDrawWithContent.drawContent()
                    drawRect(
                        brush = mask,
                        size = Size(size.width, fadeHeight),
                        blendMode = BlendMode.DstIn,
                    )
                } finally {
                    canvas.restore()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerQueueHost(
    viewModel: MusicViewModel,
    song: Song,
    isPlaying: Boolean,
    gradientColors: List<Color>,
    onQueueTopChanged: (Float) -> Unit = {},
    onQueueExpandedChanged: (Boolean) -> Unit = {},
    /** Тап по области ВНЕ шторки закрывает её (только ландшафт/планшет). */
    tapOutsideToDismiss: Boolean = false,
    content: @Composable (PlayerQueueSlots) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberBottomSheetScaffoldState()
    val queueIsExpanded = sheetState.bottomSheetState.currentValue == SheetValue.Expanded ||
        sheetState.bottomSheetState.targetValue == SheetValue.Expanded
    SideEffect {
        onQueueExpandedChanged(queueIsExpanded)
    }
    val haptics = LocalHapticFeedback.current
    val songs by viewModel.songs.collectAsState()
    val bridgeUris by viewModel.bridgeQueueUris.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val revision by viewModel.queueRevision.collectAsState()
    val customArts by viewModel.customArtMap.collectAsState()
    val customTitles by viewModel.customTitleMap.collectAsState()
    val customArtists by viewModel.customArtistMap.collectAsState()
    val shuffleEnabled = settings.shuffleEnabled
    val repeatMode = settings.repeatMode
    val sortOrder = settings.sortOrder
    val showHidden = settings.showHiddenTracks
    var showSaveDialog by remember { mutableStateOf(false) }

    val queue = remember(song.id, songs, bridgeUris, shuffleEnabled, sortOrder, showHidden, revision) {
        viewModel.playerQueue()
    }
    val display = remember(customTitles, customArtists, customArts) {
        createQueueDisplay(customTitles, customArtists, customArts)
    }
    val nextUpSong: Song? = remember(queue, song, repeatMode) {
        when {
            repeatMode == RepeatMode.ONE -> song
            queue.songs.isEmpty() || queue.currentIndex < 0 -> null
            queue.currentIndex < queue.songs.lastIndex -> queue.songs[queue.currentIndex + 1]
            repeatMode == RepeatMode.ALL && queue.songs.size > 1 -> queue.songs.first()
            else -> null
        }
    }
    val primary = colors.primary
    val accentTarget = remember(gradientColors, primary) { queueAccent(gradientColors, primary) }
    val vivid by animateColorAsState(
        targetValue = accentTarget,
        animationSpec = tween(500),
        label = "queue-accent",
    )
    val ink = queueAccentInk(vivid)
    val panelColor = rememberQueuePanelColor(gradientColors, colors.surfaceContainerHigh, settings.coloredQueuePanel)
    var panelMode by remember { mutableStateOf(PlayerQueuePanelMode.QUEUE) }

    BackHandler(enabled = sheetState.bottomSheetState.currentValue == SheetValue.Expanded) {
        scope.launch { sheetState.bottomSheetState.partialExpand() }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val topInset = WindowInsets.safeDrawing.only(WindowInsetsSides.Top)
            .asPaddingValues().calculateTopPadding()
        val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val coverFit = (
            (maxHeight - topInset - bottomInset - PlayerQueuePeekHeight - PortraitFixedContentHeight) /
                CoverBaseSize
            ).coerceIn(0.5f, 1f)
        // Область шторки = весь экран минус статус-бар сверху и навигация снизу.
        // Потолок высоты считаем сами, а не полагаемся на inset-модификаторы:
        // раскрытая очередь физически не может залезть под статус-бар.
        val sheetAreaHeight = maxHeight - topInset - bottomInset
        val sheetContentMaxHeight = (sheetAreaHeight - QueueHandleHeight - QueueExpandedTopGap)
            .coerceAtLeast(QueueTitleRowHeight + 1.dp)
        val slots = PlayerQueueSlots(
            nextUp = {
                PlayerNextUpRow(
                    next = nextUpSong,
                    display = display,
                    onOpenQueue = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch { sheetState.bottomSheetState.expand() }
                    },
                )
            },
            coverFit = coverFit,
        )

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsBottomHeight(WindowInsets.navigationBars)
                .background(panelColor),
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(top = topInset, bottom = bottomInset)
                .clipToBounds(),
        ) {
        BottomSheetScaffold(
            modifier = Modifier.fillMaxSize(),
            scaffoldState = sheetState,
            sheetPeekHeight = PlayerQueuePeekHeight,
            sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            sheetContainerColor = panelColor,
            sheetShadowElevation = 0.dp,
            containerColor = Color.Transparent,
            sheetDragHandle = {
                Box(Modifier.onGloballyPositioned { onQueueTopChanged(it.boundsInRoot().top) }) {
                    PlayerQueueDragHandle()
                }
            },
            sheetContent = {
                Box(modifier = Modifier.heightIn(max = sheetContentMaxHeight)) {
                    PlayerQueueSheetContent(
                        queue = queue.songs,
                        currentIndex = queue.currentIndex,
                        isPlaying = isPlaying,
                        vivid = vivid,
                        ink = ink,
                        panelColor = panelColor,
                        display = display,
                        panelMode = panelMode,
                        onPanelModeChange = { panelMode = it },
                        sleepTimerPanel = { SleepTimerPanel(viewModel, isPlaying, vivid) },
                        // Тап по шапке — ПЕРЕКЛЮЧАТЕЛЬ: раскрытую шторку сворачивает,
                        // свёрнутую — раскрывает. Тап по уже активной вкладке
                        // «Очередь»/«Таймер» делает то же самое.
                        onExpand = {
                            scope.launch {
                                val sheet = sheetState.bottomSheetState
                                if (sheet.targetValue == SheetValue.Expanded ||
                                    sheet.currentValue == SheetValue.Expanded
                                ) {
                                    sheet.partialExpand()
                                } else {
                                    sheet.expand()
                                }
                            }
                        },
                        onTogglePlayback = { viewModel.togglePlayPause() },
                        onPlayAt = { index -> viewModel.playQueueItem(index) },
                        onRemoveAt = { index -> viewModel.removeQueueItem(index) },
                        onMove = { from, to -> viewModel.moveQueueItem(from, to) },
                        onPlayNextAt = { index -> viewModel.moveQueueItemNext(index) },
                        onSaveQueue = { showSaveDialog = true },
                    )
                }
            },
        ) { sheetPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = sheetPadding.calculateBottomPadding()),
            ) {
                content(slots)
                // Ландшафт/планшет: тап по «пустым» краям вокруг раскрытой очереди
                // закрывает её. Оверлей стоит ПОВЕРХ контента, но ПОД шторкой —
                // на саму шторку и её элементы он не влияет.
                if (tapOutsideToDismiss && queueIsExpanded) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .pointerInput(Unit) {
                                detectTapGestures {
                                    scope.launch { sheetState.bottomSheetState.partialExpand() }
                                }
                            },
                    )
                }
            }
        }
        }
    }

    if (showSaveDialog) {
        var playlistName by remember { mutableStateOf("Очередь") }
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Сохранить очередь") },
            text = {
                OutlinedTextField(
                    value = playlistName,
                    onValueChange = { playlistName = it },
                    singleLine = true,
                    label = { Text("Название плейлиста") },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = playlistName.isNotBlank(),
                    onClick = {
                        // Сохраняем текущий и будущие треки: прослушанная история
                        // в очереди показывается, но в плейлист попадать не должна.
                        val created = viewModel.createUserAlbum(
                            playlistName,
                            queue.songs.drop(queue.currentIndex.coerceAtLeast(0)).map { it.id }
                        )
                        showSaveDialog = false
                        Toast.makeText(
                            context,
                            if (created != null) "Плейлист создан" else "Не удалось создать плейлист",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                ) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) { Text("Отмена") }
            },
        )
    }
}

@Composable
private fun PlayerNextUpRow(
    next: Song?,
    display: (Song) -> QueueDisplay,
    onOpenQueue: () -> Unit,
) {
    val reduceMotion = rememberQueueReduceMotion()
    val colors = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current
    AnimatedContent(
        targetState = next,
        contentKey = { it?.id },
        transitionSpec = { queueFadeThrough(reduceMotion) },
        modifier = Modifier.fillMaxWidth(),
        label = "next-up",
    ) { shown ->
        if (shown == null) {
            Spacer(modifier = Modifier.height(NextUpHeight))
        } else {
            val info = display(shown)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = NextUpHeight)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onOpenQueue)
                    .queueInactiveForMotion(shown.id != next?.id)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                QueueArtwork(uri = info.artUri, title = info.title, size = 28.dp, corner = 6.dp)
                Text(
                    text = "Дальше: ${info.title} — ${info.artist}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = font,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun QueueArtwork(uri: Uri?, title: String, size: Dp, corner: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(corner)),
    ) {
        OptimizedAlbumArt(uri = uri, title = title, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun PlayerQueueDragHandle() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(QueueHandleHeight)
            .padding(top = 8.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = 32.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)),
        )
    }
}

@Composable
private fun PlayerQueueRow(
    display: QueueDisplay,
    durationMs: Long,
    isCurrent: Boolean,
    isPlayed: Boolean,
    isPlaying: Boolean,
    ink: Color,
    onClick: () -> Unit,
    onPlayNext: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    modifier: Modifier = Modifier,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current
    val reduceMotion = rememberQueueReduceMotion()
    val artworkAlpha by animateFloatAsState(
        targetValue = if (isPlayed) 0.6f else 1f,
        animationSpec = tween(if (reduceMotion) QueueMotion.REDUCED_MS else QueueMotion.APPEAR_MS),
        label = "queue-artwork-alpha",
    )
    var menuOpen by remember { mutableStateOf(false) }
    val moveUpLabel = "Переместить «${display.title}» выше"
    val moveDownLabel = "Переместить «${display.title}» ниже"
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .semantics {
                customActions = buildList {
                    if (canMoveUp) add(CustomAccessibilityAction(moveUpLabel) { onMoveUp(); true })
                    if (canMoveDown) add(CustomAccessibilityAction(moveDownLabel) { onMoveDown(); true })
                }
            }
            .padding(start = 20.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(modifier = Modifier.graphicsLayer { alpha = artworkAlpha }) {
            QueueArtwork(uri = display.artUri, title = display.title, size = 44.dp, corner = 12.dp)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = display.title,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = font,
                fontWeight = FontWeight.Normal,
                color = if (isCurrent) ink else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = display.artist,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = font,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isCurrent) PlayerQueuePlayingBars(isPlaying = isPlaying, tint = ink)
        if (durationMs > 0L) {
            Text(
                text = formatQueueDuration(durationMs),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = font,
                color = colors.onSurfaceVariant,
            )
        }
        if (onPlayNext != null || onRemove != null) {
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Действия с треком",
                        tint = colors.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (onPlayNext != null) {
                        DropdownMenuItem(
                            text = { Text("Слушать следующим") },
                            onClick = {
                                menuOpen = false
                                onPlayNext()
                            },
                        )
                    }
                    if (onRemove != null) {
                        DropdownMenuItem(
                            text = { Text("Убрать из очереди") },
                            onClick = {
                                menuOpen = false
                                onRemove()
                            },
                        )
                    }
                }
            }
        } else {
            Spacer(modifier = Modifier.size(48.dp))
        }
    }
}

private fun formatQueueDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

@Composable
private fun PlayerQueuePlayingBars(isPlaying: Boolean, tint: Color) {
    val reduceMotion = rememberQueueReduceMotion()
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.height(18.dp),
    ) {
        if (!isPlaying || reduceMotion) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .fillMaxHeight(0.45f)
                        .clip(RoundedCornerShape(2.dp))
                        .background(tint),
                )
            }
        } else {
            val transition = rememberInfiniteTransition(label = "playing-bars")
            listOf(620, 430, 780).forEachIndexed { index, period ->
                val fraction by transition.animateFloat(
                    initialValue = 0.35f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(period, easing = FastOutSlowInEasing),
                        repeatMode = AnimationRepeatMode.Reverse,
                        initialStartOffset = StartOffset(index * 130),
                    ),
                    label = "bar$index",
                )
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            scaleY = fraction
                        }
                        .clip(RoundedCornerShape(2.dp))
                        .background(tint),
                )
            }
        }
    }
}

@Composable
private fun PlayerQueueSheetContent(
    queue: List<Song>,
    currentIndex: Int,
    isPlaying: Boolean,
    vivid: Color,
    ink: Color,
    panelColor: Color,
    display: (Song) -> QueueDisplay,
    panelMode: PlayerQueuePanelMode,
    onPanelModeChange: (PlayerQueuePanelMode) -> Unit,
    sleepTimerPanel: @Composable () -> Unit,
    onExpand: () -> Unit,
    onTogglePlayback: () -> Unit,
    onPlayAt: (Int) -> Unit,
    onRemoveAt: (Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    onPlayNextAt: (Int) -> Unit,
    onSaveQueue: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // Состояние скролла ЖИВЁТ ВЫШЕ переключателя «Очередь/Таймер»: AnimatedContent
    // уничтожал LazyColumn при уходе на таймер, и позиция списка сбрасывалась.
    // rememberLazyListState внутри использует rememberSaveable + LazyListState.Saver,
    // поэтому позиция переживает пересоздание композиции.
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0),
    )
    val scope = rememberCoroutineScope()
    // Кнопка «вверх» видна, когда список прокручен хоть чуть-чуть вниз от начала.
    val showScrollTop by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    val haptics = LocalHapticFeedback.current
    val reduceMotion = rememberQueueReduceMotion()
    val identity = remember(queue) { QueueIdentity(queueHasDuplicateIds(queue)) }
    var previouslyHadDuplicates by remember { mutableStateOf(identity.hasDuplicates) }
    val ambiguousIdentity = identity.hasDuplicates || previouslyHadDuplicates
    SideEffect { previouslyHadDuplicates = identity.hasDuplicates }
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffsetY by remember { mutableStateOf(0f) }
    var dragTargetIndex by remember { mutableStateOf<Int?>(null) }
    val canRemove = queue.size > 1

    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(QueueTitleRowHeight)
                .clickable(role = Role.Button, onClickLabel = "Очередь", onClick = onExpand),
        ) {
            IconButton(
                onClick = onTogglePlayback,
                enabled = queue.isNotEmpty(),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp)
                    .size(48.dp),
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Пауза" else "Играть",
                    tint = colors.onSurface,
                )
            }
            QueuePanelModeSwitcher(
                current = panelMode,
                vivid = vivid,
                onSelect = onPanelModeChange,
                onActiveTabClick = onExpand,
                modifier = Modifier.align(Alignment.Center),
            )
            AnimatedContent(
                targetState = queue.isNotEmpty() && panelMode == PlayerQueuePanelMode.QUEUE,
                transitionSpec = { queueIconTransform(reduceMotion) },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 8.dp),
                label = "save-queue",
            ) { canSave ->
                Box(modifier = Modifier.size(QueueTitleRowHeight), contentAlignment = Alignment.Center) {
                    if (canSave) {
                        IconButton(onClick = onSaveQueue, modifier = Modifier.size(QueueTitleRowHeight)) {
                            Icon(
                                imageVector = Icons.Rounded.LibraryAdd,
                                contentDescription = "Добавить в плейлист",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
        AnimatedContent(
            targetState = panelMode,
            transitionSpec = { queueFadeThrough(reduceMotion) },
            label = "queue-panel",
        ) { mode ->
            if (mode == PlayerQueuePanelMode.SLEEP_TIMER) {
                // Панель таймера занимает ТУ ЖЕ высоту, что раскрытая очередь:
                // fillMaxSize внутри AnimatedContent растягивает её на весь
                // доступный остаток шторки, как список треков при полном открытии.
                Box(Modifier.fillMaxSize()) { sleepTimerPanel() }
            } else {
                // Обёртка Box — чтобы кнопка «К началу» лежала ПОВЕРХ списка очереди.
                Box(Modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.fadingListTop { listState.canScrollBackward },
            state = listState,
        ) {
            itemsIndexed(
                queue,
                key = { index, item ->
                    if (!identity.hasDuplicates) item.id else {
                        // Один и тот же трек может легально встретиться дважды (в истории
                        // и в будущих). Ключ «id#повтор» стабильнее голого индекса: при
                        // сдвиге списка состояния строк не перепутываются, и свайп-фон
                        // удаления не «прилипает» к чужим строкам.
                        val occurrence = queue.subList(0, index).count { it.id == item.id }
                        "${item.id}#$occurrence"
                    }
                },
            ) { index, item ->
                key(identity) {
                    Box(
                        modifier = Modifier
                            .animateItem(
                                fadeInSpec = if (ambiguousIdentity) null else tween(
                                    if (reduceMotion) QueueMotion.REDUCED_MS else QueueMotion.APPEAR_MS,
                                ),
                                placementSpec = if (reduceMotion || ambiguousIdentity) {
                                    null
                                } else {
                                    tween(QueueMotion.APPEAR_MS)
                                },
                                fadeOutSpec = if (ambiguousIdentity) null else tween(
                                    if (reduceMotion) QueueMotion.REDUCED_MS else QueueMotion.REPLACE_MS,
                                ),
                            )
                            .then(
                                if (draggingIndex == index) {
                                    Modifier
                                        .zIndex(1f)
                                        .graphicsLayer { translationY = dragOffsetY }
                                } else {
                                    Modifier
                                },
                            )
                            .pointerInput(index, queue.size) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        draggingIndex = index
                                        dragTargetIndex = index
                                        dragOffsetY = 0f
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        dragOffsetY += dragAmount.y
                                        val rowHeight = listState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.index == index }
                                            ?.size
                                            ?.takeIf { it > 0 }
                                        if (rowHeight != null) {
                                            val shift = (dragOffsetY / rowHeight).roundToInt()
                                            dragTargetIndex = (index + shift).coerceIn(0, queue.lastIndex)
                                        }
                                    },
                                    onDragEnd = {
                                        val from = draggingIndex
                                        val to = dragTargetIndex
                                        draggingIndex = null
                                        dragTargetIndex = null
                                        dragOffsetY = 0f
                                        if (from != null && to != null && from != to) {
                                            onMove(from, to)
                                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                        }
                                    },
                                    onDragCancel = {
                                        draggingIndex = null
                                        dragTargetIndex = null
                                        dragOffsetY = 0f
                                    },
                                )
                            },
                    ) {
                        DirectionalSwipeDeleteRow(
                            enabled = canRemove,
                            confirmColor = colors.errorContainer,
                            confirmIconTint = colors.onErrorContainer,
                            onConfirm = { onRemoveAt(index) },
                        ) {
                            PlayerQueueRow(
                                display = display(item),
                                durationMs = item.duration,
                                isCurrent = index == currentIndex,
                                isPlayed = currentIndex >= 0 && index < currentIndex,
                                isPlaying = isPlaying,
                                ink = ink,
                                onClick = { onPlayAt(index) },
                                onPlayNext = if (index != currentIndex) {
                                    { onPlayNextAt(index) }
                                } else {
                                    null
                                },
                                onRemove = if (canRemove) {
                                    { onRemoveAt(index) }
                                } else {
                                    null
                                },
                                canMoveUp = index > 0,
                                canMoveDown = index < queue.lastIndex,
                                onMoveUp = {
                                    onMove(index, index - 1)
                                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                },
                                onMoveDown = {
                                    onMove(index, index + 1)
                                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                },
                                modifier = Modifier
                                    .background(panelColor)
                                    .padding(horizontal = 8.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(
                                        if (index == currentIndex) {
                                            vivid.copy(alpha = 0.12f).compositeOver(panelColor)
                                        } else {
                                            panelColor
                                        },
                                    ),
                            )
                        }
                    }
                }
            }
        }
                    // Кнопка «К началу»: плавно появляется, когда список прокручен вниз,
                    // и плавно же скроллит к первому треку — без резких прыжков.
                    // Явный receiver: внутри AnimatedContent K2 запрещает вызов
                    // ColumnScope.AnimatedVisibility через неявный receiver.
                    this@Column.AnimatedVisibility(
                        visible = showScrollTop,
                        modifier = Modifier.align(Alignment.TopCenter),
                        enter = fadeIn(tween(160)) + scaleIn(
                            initialScale = 0.85f,
                            animationSpec = tween(160, easing = QueueMotion.NavigationEasing),
                        ),
                        exit = fadeOut(tween(120)) + scaleOut(
                            targetScale = 0.85f,
                            animationSpec = tween(120),
                        ),
                    ) {
                        Surface(
                            onClick = {
                                scope.launch {
                                    // Кнопка ведёт к ИГРАЮЩЕМУ треку, а не к началу списка:
                                    // в длинной очереди с историей «начало» почти бесполезно.
                                    if (currentIndex >= 0) listState.animateScrollToItem(currentIndex)
                                    else listState.animateScrollToItem(0)
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = vivid.copy(alpha = 0.16f).compositeOver(panelColor),
                            contentColor = ink,
                            shadowElevation = 4.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CenterFocusStrong,
                                    contentDescription = "Пролистать к играющему треку",
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "К играющей",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = LocalAppFontFamily.current,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ── Параметры направленного свайпа-удаления ──────────────────────────────────
/** Жест считается горизонтальным, только если |dx| хотя бы в 1.3 раза больше |dy|. */
private const val SWIPE_DIRECTION_BIAS = 1.3f
/** Доля ширины строки, после которой свайп подтверждает удаление. */
private const val SWIPE_COMMIT_FRACTION = 0.42f
/** Минимальная доля ширины, при которой быстрый флинг всё равно удаляет. */
private const val SWIPE_FLING_MIN_FRACTION = 0.16f
/** Скорость флинга (dp/с), после которой короткий свайп считается удалением. */
private const val SWIPE_FLING_DP_PER_S = 1100
/** Возврат строки на место (мс). */
private const val SWIPE_SETTLE_MS = 200

/**
 * Свайп-удаление с защитой от ложных срабатываний (замена SwipeToDismissBox).
 *
 * Жест признаётся горизонтальным ТОЛЬКО если по горизонтали ушло заметно больше,
 * чем по вертикали (см. [SWIPE_DIRECTION_BIAS]). Обычная вертикальная прокрутка
 * списка — даже с лёгким дрейфом пальца вбок — свайп не запускает: раньше достаточно
 * было чуть повести пальцем по диагонали, и строка улетала в удаление вместо прокрутки.
 * Пока жест не признан горизонтальным, обработчик НЕ потребляет события — скролл
 * списка работает как обычно; после признания — события потребляются, и список
 * на время свайпа замирает.
 */
@Composable
private fun DirectionalSwipeDeleteRow(
    enabled: Boolean,
    confirmColor: Color,
    confirmIconTint: Color,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var offsetX by remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    // Свежая ссылка на onConfirm внутри долгоживущего pointerInput(Unit):
    // очередь может сдвинуться (история растёт), и старый индекс удалил бы чужую строку.
    val currentOnConfirm by rememberUpdatedState(onConfirm)

    Box(modifier = Modifier.fillMaxWidth()) {
        // Красный фон с иконкой — проявляется под строкой по мере свайпа.
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(confirmColor),
            contentAlignment = if (offsetX >= 0f) Alignment.CenterStart else Alignment.CenterEnd,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = confirmIconTint,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.roundToInt(), 0) }
                .then(
                    if (enabled) {
                        Modifier.pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                settleJob?.cancel()
                                val slop = viewConfiguration.touchSlop
                                var totalX = 0f
                                var totalY = 0f
                                var swiping = false
                                var dragX = 0f
                                val tracker = VelocityTracker()
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    // Жест забрал кто-то другой (скролл списка, переупорядочивание) —
                                    // свайп отменяем, ничего не потребляем.
                                    if (change.isConsumed) break
                                    if (!swiping) {
                                        totalX += change.positionChange().x
                                        totalY += change.positionChange().y
                                        if (abs(totalX) >= slop && abs(totalX) > abs(totalY) * SWIPE_DIRECTION_BIAS) {
                                            // Ведущий вектор — горизонталь: начинаем свайп.
                                            swiping = true
                                        } else if (abs(totalY) >= slop) {
                                            // Ведущий вектор — вертикаль: это прокрутка списка.
                                            break
                                        } else {
                                            continue
                                        }
                                    }
                                    tracker.addPosition(change.uptimeMillis, change.position)
                                    dragX += change.positionChange().x
                                    offsetX = dragX
                                    change.consume()
                                }
                                if (!swiping) return@awaitEachGesture
                                val widthPx = size.width.toFloat().coerceAtLeast(1f)
                                val velocityX = try {
                                    tracker.calculateVelocity().x
                                } catch (_: Exception) { 0f }
                                val fastFling = abs(velocityX) > with(density) { SWIPE_FLING_DP_PER_S.dp.toPx() } &&
                                    sign(velocityX) == sign(dragX)
                                val shouldRemove = abs(dragX) > widthPx * SWIPE_COMMIT_FRACTION ||
                                    (fastFling && abs(dragX) > widthPx * SWIPE_FLING_MIN_FRACTION)
                                if (shouldRemove) {
                                    // Дожимаем строку за край и удаляем: строка уйдёт из
                                    // композиции, анимация удаления сработает как обычно.
                                    offsetX = (if (dragX > 0f) widthPx else -widthPx) * 1.2f
                                    currentOnConfirm()
                                } else {
                                    // Недостаточно — плавно возвращаем на место.
                                    settleJob = scope.launch {
                                        val anim = Animatable(offsetX)
                                        anim.animateTo(
                                            0f,
                                            tween(SWIPE_SETTLE_MS, easing = FastOutSlowInEasing)
                                        ) { offsetX = value }
                                    }
                                }
                            }
                        }
                    } else {
                        Modifier
                    }
                ),
        ) {
            content()
        }
    }
}

/** Компактный переключатель «Очередь / Таймер сна» в шапке нижней панели. */
@Composable
private fun QueuePanelModeSwitcher(
    current: PlayerQueuePanelMode,
    vivid: Color,
    onSelect: (PlayerQueuePanelMode) -> Unit,
    onActiveTabClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        QueuePanelModeTab(
            label = "Очередь",
            icon = Icons.Rounded.QueueMusic,
            selected = current == PlayerQueuePanelMode.QUEUE,
            vivid = vivid,
            unselectedBg = colors.onSurface.copy(alpha = 0.06f),
            onClick = {
                if (current == PlayerQueuePanelMode.QUEUE) onActiveTabClick()
                else onSelect(PlayerQueuePanelMode.QUEUE)
            },
        )
        QueuePanelModeTab(
            label = "Таймер",
            icon = Icons.Rounded.Bedtime,
            selected = current == PlayerQueuePanelMode.SLEEP_TIMER,
            vivid = vivid,
            unselectedBg = colors.onSurface.copy(alpha = 0.06f),
            onClick = {
                if (current == PlayerQueuePanelMode.SLEEP_TIMER) onActiveTabClick()
                else onSelect(PlayerQueuePanelMode.SLEEP_TIMER)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueuePanelModeTab(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    vivid: Color,
    unselectedBg: Color,
    onClick: () -> Unit,
) {
    val ink = queueAccentInk(vivid)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) vivid else unselectedBg,
        contentColor = if (selected) ink else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, fontFamily = LocalAppFontFamily.current)
        }
    }
}

/** «0:30:00» — общий формат длительности таймера (часы:минуты:секунды). */
internal fun formatSleepTimerDuration(totalSeconds: Int): String {
    val safeSeconds = totalSeconds.coerceAtLeast(0)
    val hours = safeSeconds / 3600
    val minutes = (safeSeconds % 3600) / 60
    val seconds = safeSeconds % 60
    return "%d:%02d:%02d".format(hours, minutes, seconds)
}

/**
 * Панель таймера сна внутри нижней панели плеера.
 *
 * Как в таймерах приложений часов: три вертикальные секции ЧЧ:ММ:СС, которые
 * листаются вверх-вниз со снапом, и кнопка «Старт» под ними. Кнопка запускает
 * музыку (если она была выключена) и включает таймер; если таймер уже идёт —
 * отменяет его. Высота панели совпадает с высотой раскрытой очереди.
 */
@Composable
private fun SleepTimerPanel(
    viewModel: MusicViewModel,
    isPlaying: Boolean,
    vivid: Color,
) {
    val state by viewModel.sleepTimerState.collectAsState()
    val colors = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current
    val ink = queueAccentInk(vivid)

    var selectedHours by rememberSaveable { mutableIntStateOf(0) }
    var selectedMinutes by rememberSaveable { mutableIntStateOf(30) }
    var selectedSeconds by rememberSaveable { mutableIntStateOf(0) }
    val selectedTotal = selectedHours * 3600 + selectedMinutes * 60 + selectedSeconds

    // Пока таймер идёт: колесики показывают оставшееся время (тикают вниз),
    // крутить их руками нельзя. После отмены — снова ручной выбор.
    if (state.isRunning) {
        LaunchedEffect(state.remainingSeconds) {
            val s = state.remainingSeconds.coerceAtLeast(0)
            selectedHours = s / 3600
            selectedMinutes = (s % 3600) / 60
            selectedSeconds = s % 60
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ── Статус / заголовок ───────────────────────────────────────────────
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = if (state.isRunning) "Таймер идёт" else "Таймер сна",
                style = MaterialTheme.typography.titleMedium,
                fontFamily = font,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            Text(
                text = if (state.isRunning) {
                    buildString {
                        append("Осталось ${formatSleepTimerDuration(state.remainingSeconds)}")
                        append(" · затем пауза и плавное затухание")
                    }
                } else {
                    "Музыка затихнет и встанет на паузу через:"
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = font,
                color = colors.onSurfaceVariant,
            )
        }

        // ── Колесики ЧЧ:ММ:СС ────────────────────────────────────────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            val itemHeight = 56.dp
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SleepTimerWheelColumn(
                    label = "Часы",
                    values = remember { (0..23).toList() },
                    selectedValue = selectedHours,
                    enabled = !state.isRunning,
                    itemHeight = itemHeight,
                    onSelectedValueChange = { selectedHours = it },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = ":",
                    color = colors.onSurface.copy(alpha = 0.6f),
                    fontFamily = font,
                    fontWeight = FontWeight.Bold,
                    fontSize = 30.sp,
                )
                SleepTimerWheelColumn(
                    label = "Минуты",
                    values = remember { (0..59).toList() },
                    selectedValue = selectedMinutes,
                    enabled = !state.isRunning,
                    itemHeight = itemHeight,
                    onSelectedValueChange = { selectedMinutes = it },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = ":",
                    color = colors.onSurface.copy(alpha = 0.6f),
                    fontFamily = font,
                    fontWeight = FontWeight.Bold,
                    fontSize = 30.sp,
                )
                SleepTimerWheelColumn(
                    label = "Секунды",
                    values = remember { (0..59).toList() },
                    selectedValue = selectedSeconds,
                    enabled = !state.isRunning,
                    itemHeight = itemHeight,
                    onSelectedValueChange = { selectedSeconds = it },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // ── Кнопка Старт / Отменить ──────────────────────────────────────────
        Surface(
            onClick = {
                if (state.isRunning) {
                    viewModel.cancelSleepTimer()
                } else {
                    AppLogger.event(
                        "Сон-таймер",
                        "Старт из панели: выбрано ${formatSleepTimerDuration(selectedTotal)}" +
                            (if (!isPlaying) ", музыка была выключена — запускаю" else "")
                    )
                    // Запускаем музыку, если она была выключена, и включаем таймер.
                    if (!isPlaying) viewModel.togglePlayPause()
                    viewModel.startSleepTimer(
                        hours = selectedHours,
                        minutes = selectedMinutes,
                        seconds = selectedSeconds,
                        fadeOut = true,
                        stopAfterTrack = false,
                        action = SleepTimerAction.PAUSE,
                    )
                }
            },
            enabled = state.isRunning || selectedTotal > 0,
            shape = RoundedCornerShape(16.dp),
            color = if (state.isRunning) {
                colors.onSurface.copy(alpha = 0.08f)
            } else {
                vivid
            },
            contentColor = if (state.isRunning) colors.onSurface else ink,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Text(
                    text = if (state.isRunning) {
                        "Отменить таймер"
                    } else {
                        if (!isPlaying) "Старт — включить музыку и таймер" else "Старт"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = font,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/** Колонка колесика с подписью («Часы», «Минуты», «Секунды») и подсветкой центра. */
@Composable
private fun SleepTimerWheelColumn(
    label: String,
    values: List<Int>,
    selectedValue: Int,
    enabled: Boolean,
    itemHeight: Dp,
    onSelectedValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            color = colors.onSurfaceVariant.copy(alpha = 0.6f),
            fontFamily = font,
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.sp,
        )
        Box(modifier = Modifier.fillMaxWidth().height(itemHeight * 5)) {
            // Полоска-подсветка выбранного значения в центре колесика.
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .height(itemHeight)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.onSurface.copy(alpha = 0.07f)),
            )
            SleepTimerWheelPicker(
                values = values,
                selectedValue = selectedValue,
                enabled = enabled,
                itemHeight = itemHeight,
                onSelectedValueChange = onSelectedValueChange,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Вертикальное колесико цифр со снапом, как в таймерах приложений часов.
 *
 * Отличие от классических реализаций: размер цифры ПОСТОЯННЫЙ (не меняется
 * скачком при каждом изменении центрального значения), а ощущение анимации
 * даёт непрерывные масштаб и прозрачность, плавно зависящие от ДРОБНОГО
 * расстояния пункта до центра во время прокрутки.
 */
@Composable
private fun SleepTimerWheelPicker(
    values: List<Int>,
    selectedValue: Int,
    enabled: Boolean,
    itemHeight: Dp,
    onSelectedValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val font = LocalAppFontFamily.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val itemHeightPx = remember(itemHeight, density) { with(density) { itemHeight.roundToPx() } }
    val initialIndex = values.indexOf(selectedValue).takeIf { it >= 0 } ?: 0
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val flingBehavior = rememberSnapFlingBehavior(lazyListState = listState)
    val latestOnSelectedValueChange by rememberUpdatedState(onSelectedValueChange)
    val latestSelectedValue by rememberUpdatedState(selectedValue)
    var lastFeedbackIndex by remember(values) { mutableIntStateOf(-1) }

    // Центральное значение по мере прокрутки: колбэк наружу + тактильный отклик.
    LaunchedEffect(listState, values, enabled) {
        snapshotFlow { listState.firstVisibleItemScrollOffset to listState.firstVisibleItemIndex }
            .collectLatest { (offset, index) ->
                val current = (if (offset > itemHeightPx / 2) index + 1 else index)
                    .coerceIn(0, values.lastIndex)
                val currentValue = values[current]
                if (currentValue != latestSelectedValue) {
                    latestOnSelectedValueChange(currentValue)
                }
                if (current != lastFeedbackIndex) {
                    if (lastFeedbackIndex != -1 && enabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    lastFeedbackIndex = current
                }
            }
    }

    // Внешнее изменение значения (например, тикающий отсчёт) — плавный доскролл.
    LaunchedEffect(selectedValue, values) {
        val targetIndex = values.indexOf(selectedValue).takeIf { it >= 0 } ?: 0
        if (
            !listState.isScrollInProgress &&
            (listState.firstVisibleItemIndex != targetIndex || listState.firstVisibleItemScrollOffset != 0)
        ) {
            listState.animateScrollToItem(targetIndex)
        }
    }

    // Дробное (0..1) расстояние каждого видимого пункта до центра колесика:
    // пересчитывается непрерывно во время прокрутки — отсюда плавная анимация.
    val centerFraction by remember(listState, itemHeightPx) {
        derivedStateOf {
            val info = listState.layoutInfo
            val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
            val half = itemHeightPx.toFloat().coerceAtLeast(1f)
            info.visibleItemsInfo.associate { item ->
                val itemCenter = item.offset + item.size / 2f
                item.index to (abs(itemCenter - center) / half).coerceIn(0f, 1f)
            }
        }
    }

    LazyColumn(
        state = listState,
        flingBehavior = flingBehavior,
        userScrollEnabled = enabled,
        modifier = modifier,
        contentPadding = PaddingValues(vertical = itemHeight * 2),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(values, key = { _, value -> value }) { index, value ->
            val fraction = centerFraction[index] ?: 1f
            val scale = 1f - 0.30f * fraction
            val alpha = (1f - 0.62f * fraction) * if (enabled) 1f else 0.5f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(itemHeight),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = value.toString().padStart(2, '0'),
                    color = colors.onSurface,
                    fontFamily = font,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 40.sp,
                    modifier = Modifier.graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha
                    },
                )
            }
        }
    }
}
