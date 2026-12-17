package com.musicplayer.ui.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.SouthEast
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musicplayer.data.log.AppLogger
import com.musicplayer.data.log.DeviceVolumeObserver
import com.musicplayer.data.log.JankMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Панель логов приложения («чёрный ящик» Glowpath) — плавающее окно внутри приложения.
 *
 * Живёт ПОВЕРХ всего UI приложения, но только внутри него: никаких системных
 * оверлеев и разрешений Android. Окно МЕНЬШЕ экрана, перетаскивается за шапку
 * и растягивается за правый нижний угол. Открывается 5 тапами по логотипу на
 * экране «О приложении» (см. AboutIdentity), закрывается крестиком.
 *
 * Возможности:
 *  • фильтр по уровню (Ошибки / Предупреждения / Замеры / Инфо / Отладка);
 *  • поиск по тексту и тегу;
 *  • «Копировать» — весь журнал в буфер обмена;
 *  • «Сохранить TXT» — файл в «Загрузки/Glowpath» (без разрешений, MediaStore);
 *  • «Очистить» — полная очистка буфера.
 */
object DebugOverlayController {

    /** Видимость панели — состояние на уровне всего приложения. */
    var visible by mutableStateOf(false)
        private set

    fun show(context: Context? = null) {
        // Порядок важен: сначала открываем гейт журналирования (AppLogger сам
        // напишет «Журналирование включено»), затем поднимаем монитор кадров —
        // его стартовая запись (с герцовкой дисплея) тоже должна попасть в журнал.
        AppLogger.setConsoleOpen(true)
        JankMonitor.start(context)
        visible = true
    }

    fun hide() {
        // Сначала глушим монитор кадров (его запись «остановлен» ещё попадёт
        // в журнал), потом закрываем гейт — без открытой менюшки логи не пишем.
        JankMonitor.stop()
        AppLogger.setConsoleOpen(false)
        visible = false
    }
}

/** Минимальные размеры окна логов. */
private val LogWindowMinWidth = 240.dp
private val LogWindowMinHeight = 200.dp

/** Хост панели: ставится в корне MainActivity, поверх всего UI приложения. */
@Composable
fun DebugLogOverlayHost() {
    if (!DebugOverlayController.visible) return
    val logContext = LocalContext.current
    DisposableEffect(Unit) {
        AppLogger.ui(
            "Окно логов",
            "плавающее окно журнала: перетаскивание, изменение размера, фильтры, поиск, " +
                "список записей, кнопки «Копировать/Сохранить TXT/Очистить»",
            "DebugLogOverlayHost"
        )
        DeviceVolumeObserver.start(logContext.applicationContext ?: logContext)
        // Снимок разрешений при открытии журнала: пользователь видит, что уже выдано,
        // а дальнейшие изменения попадают в записи AppLogger.permission.
        fun granted(permission: String): Boolean =
            logContext.checkSelfPermission(permission) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        AppLogger.event(
            "Разрешения",
            "Снимок разрешений при открытии журнала: POST_NOTIFICATIONS=" +
                "${if (granted("android.permission.POST_NOTIFICATIONS")) "выдано" else "нет"}; " +
                "READ_MEDIA_AUDIO=${if (granted("android.permission.READ_MEDIA_AUDIO")) "выдано" else "нет"}; " +
                "READ_EXTERNAL_STORAGE=${if (granted("android.permission.READ_EXTERNAL_STORAGE")) "выдано" else "нет"} " +
                "(метод: DebugLogOverlayHost)"
        )
        onDispose { DeviceVolumeObserver.stop() }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        // Габариты экрана читаем через State: жест перетаскивания живёт дольше
        // кадра, а замыкание в pointerInput держит лямбды с ПЕРВОЙ композиции —
        // поворот/смена размеров не должна оставлять им протухшие пределы.
        val currentMaxX by rememberUpdatedState(maxWidth)
        val currentMaxY by rememberUpdatedState(maxHeight)

        // Размеры и позиция окна в dp/px; «0» / «-1» = ещё не задано → значения по умолчанию.
        var widthDp by rememberSaveable { mutableFloatStateOf(0f) }
        var heightDp by rememberSaveable { mutableFloatStateOf(0f) }
        var offsetX by rememberSaveable { mutableIntStateOf(-1) }
        var offsetY by rememberSaveable { mutableIntStateOf(-1) }

        // Все функции ниже читают СОСТОЯНИЕ (widthDp/offsetX/...), а не локальные
        // значения композиции: колбэки жестов вызваны между кадрами, и чтение
        // состояния даёт им актуальные координаты. Раньше замыкание на «x» из
        // первой композиции пружиной возвращало окно назад при каждом движении.
        fun resolveWidth(): Dp =
            (if (widthDp > 0f) widthDp.dp else (currentMaxX * 0.86f).coerceIn(LogWindowMinWidth, 380.dp))
                .coerceIn(LogWindowMinWidth, currentMaxX)

        fun resolveHeight(): Dp =
            (if (heightDp > 0f) heightDp.dp else (currentMaxY * 0.55f).coerceIn(LogWindowMinHeight, 440.dp))
                .coerceIn(LogWindowMinHeight, currentMaxY)

        fun clampX(x: Int, w: Dp): Int {
            val limit = with(density) { (currentMaxX - w).toPx() }.roundToInt().coerceAtLeast(0)
            return x.coerceIn(0, limit)
        }

        fun clampY(y: Int, h: Dp): Int {
            val limit = with(density) { (currentMaxY - h).toPx() }.roundToInt().coerceAtLeast(0)
            return y.coerceIn(0, limit)
        }

        fun defaultX(w: Dp): Int =
            clampX(with(density) { ((currentMaxX - w) / 2).toPx() }.roundToInt(), w)

        fun defaultY(h: Dp): Int =
            clampY(with(density) { (currentMaxY * 0.12f).toPx() }.roundToInt(), h)

        val width = resolveWidth()
        val height = resolveHeight()
        val x = if (offsetX < 0) defaultX(width) else clampX(offsetX, width)
        val y = if (offsetY < 0) defaultY(height) else clampY(offsetY, height)

        Surface(
            modifier = Modifier
                .offset { IntOffset(x, y) }
                .size(width, height),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            shadowElevation = 12.dp,
        ) {
            DebugLogPanel(
                onDrag = { dx, dy ->
                    val w = resolveWidth()
                    val h = resolveHeight()
                    val fromX = if (offsetX >= 0) offsetX else defaultX(w)
                    val fromY = if (offsetY >= 0) offsetY else defaultY(h)
                    offsetX = clampX(fromX + dx.roundToInt(), w)
                    offsetY = clampY(fromY + dy.roundToInt(), h)
                },
                onResize = { dx, dy ->
                    val w = resolveWidth()
                    val h = resolveHeight()
                    val fromX = if (offsetX >= 0) offsetX else defaultX(w)
                    val fromY = if (offsetY >= 0) offsetY else defaultY(h)
                    val newWidth = (w + with(density) { dx.toDp() })
                        .coerceIn(LogWindowMinWidth, currentMaxX)
                    val newHeight = (h + with(density) { dy.toDp() })
                        .coerceIn(LogWindowMinHeight, currentMaxY)
                    widthDp = newWidth.value
                    heightDp = newHeight.value
                    offsetX = clampX(fromX, newWidth)
                    offsetY = clampY(fromY, newHeight)
                },
            )
        }
    }
}

/** Фильтр списка по уровню записи. */
private enum class LogFilter(val label: String, val match: (AppLogger.Level) -> Boolean) {
    ALL("Все", { true }),
    ERRORS("Ошибки", { it == AppLogger.Level.ERROR || it == AppLogger.Level.CRASH }),
    WARN("Предупр.", { it == AppLogger.Level.WARN }),
    TIMING("Замеры", { it == AppLogger.Level.TIMING }),
    INFO("Инфо", { it == AppLogger.Level.INFO }),
    DEBUG("Отладка", { it == AppLogger.Level.DEBUG }),
}

@Composable
private fun DebugLogPanel(
    onDrag: (Float, Float) -> Unit,
    onResize: (Float, Float) -> Unit,
) {
    val allEntries by AppLogger.entries.collectAsState()
    var filter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val visibleEntries = remember(allEntries, filter, query) {
        val q = query.trim()
        allEntries.filter { entry ->
            filter.match(entry.level) &&
                (
                    q.isEmpty() ||
                        entry.message.contains(q, ignoreCase = true) ||
                        entry.tag.contains(q, ignoreCase = true)
                    )
        }
    }

    // Автоскролл к свежим записям: журнал хронологический, новые снизу.
    // Если пользователь вручную прокрутил вверх — не дёргаем его.
    var autoFollow by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            last >= info.totalItemsCount - 2
        }.collect { autoFollow = it }
    }
    LaunchedEffect(visibleEntries.size, autoFollow) {
        if (autoFollow && visibleEntries.isNotEmpty()) {
            listState.scrollToItem(visibleEntries.size - 1)
        }
    }

    fun copyAll() {
        runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Glowpath logs", AppLogger.buildExportText(context)))
        }.onSuccess {
            Toast.makeText(context, "Логи скопированы в буфер обмена", Toast.LENGTH_SHORT).show()
        }.onFailure {
            AppLogger.e("Журнал", "Не удалось скопировать логи", it)
            Toast.makeText(context, "Не удалось скопировать", Toast.LENGTH_SHORT).show()
        }
    }

    fun saveTxt() {
        if (busy) return
        busy = true
        scope.launch {
            val path = withContext(Dispatchers.IO) { AppLogger.saveLogsToFile(context) }
            busy = false
            Toast.makeText(
                context,
                if (path != null) "Файл логов сохранён: $path" else "Не удалось сохранить файл логов",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // ── Шапка (за неё окно перетаскивается) ───────────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            onDrag(dragAmount.x, dragAmount.y)
                        }
                    }
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.DragHandle,
                    contentDescription = "Перетащить окно",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "Логи",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${allEntries.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = { DebugOverlayController.hide() },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Закрыть", modifier = Modifier.size(20.dp))
                }
            }

            // ── Фильтры по уровням ───────────────────────────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LogFilter.entries.forEach { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = { filter = f },
                        label = { Text(f.label, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }

            // ── Поиск ────────────────────────────────────────────────────────
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                placeholder = { Text("Поиск по тексту или тегу", style = MaterialTheme.typography.bodySmall) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = "Очистить поиск", modifier = Modifier.size(16.dp))
                        }
                    }
                },
            )

            Spacer(Modifier.height(4.dp))

            // ── Список записей ───────────────────────────────────────────────
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (visibleEntries.isEmpty()) {
                    Text(
                        "Записей нет. Переключи фильтр на «Все» или подожди, пока приложение запишет что-то новое.",
                        Modifier.align(Alignment.Center).padding(16.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        items(visibleEntries, key = { it.id }) { entry ->
                            LogRow(entry)
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            )
                        }
                    }
                }
            }

            // ── Кнопки ───────────────────────────────────────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = { copyAll() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    Text("Копировать", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                }
                Button(
                    onClick = { saveTxt() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    Text(
                        if (busy) "Сохраняю…" else "Сохранить TXT",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                TextButton(
                    onClick = { AppLogger.clear() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    Text("Очистить", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // ── Угол изменения размера (правый нижний) ────────────────────────────
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(28.dp)
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onResize(dragAmount.x, dragAmount.y)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.SouthEast,
                contentDescription = "Изменить размер окна",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun LogRow(entry: AppLogger.LogEntry) {
    val levelColor = when (entry.level) {
        AppLogger.Level.ERROR -> Color(0xFFE57373)
        AppLogger.Level.CRASH -> Color(0xFFFF8A80)
        AppLogger.Level.WARN -> Color(0xFFFFB74D)
        AppLogger.Level.TIMING -> Color(0xFF64B5F6)
        AppLogger.Level.INFO -> Color(0xFF81C784)
        AppLogger.Level.DEBUG -> Color(0xFF9E9E9E)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                entry.formattedTime(),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = levelColor.copy(alpha = 0.18f),
            ) {
                Text(
                    entry.level.label,
                    Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = levelColor,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                entry.tag,
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.durationMs != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    "${entry.durationMs} мс",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (entry.origin.isNotBlank()) {
            Text(
                "метод: ${entry.origin}",
                Modifier.padding(top = 1.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            entry.message,
            Modifier.padding(top = 1.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            fontFamily = FontFamily.Monospace,
            color = if (entry.level == AppLogger.Level.ERROR || entry.level == AppLogger.Level.CRASH) {
                levelColor
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        entry.throwable?.let { t ->
            Text(
                AppLogger.throwableText(t),
                Modifier.padding(top = 1.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                fontFamily = FontFamily.Monospace,
                color = levelColor,
            )
        }
    }
}
