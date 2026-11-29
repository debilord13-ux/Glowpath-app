package com.musicplayer.ui.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.musicplayer.data.log.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Панель логов приложения («чёрный ящик» Glowpath).
 *
 * Окно живёт ПОВЕРХ UI приложения, но локально внутри него — никаких
 * системных разрешений и оверлеев Android не нужно. Открывается 5 тапами
 * по логотипу на экране «О приложении» (см. AboutIdentity), закрывается
 * крестиком или тапом вне окна.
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

    fun show() {
        visible = true
    }

    fun hide() {
        visible = false
    }
}

/** Хост панели: ставится один раз в корне MainActivity, поверх всего UI. */
@Composable
fun DebugLogOverlayHost() {
    if (!DebugOverlayController.visible) return
    Dialog(
        onDismissRequest = { DebugOverlayController.hide() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DebugLogPanel()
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
private fun DebugLogPanel() {
    val allEntries by AppLogger.entries.collectAsState()
    var filter by remember { mutableStateOf(LogFilter.ALL) }
    var query by remember { mutableStateOf("") }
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

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 28.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
    ) {
        Column(Modifier.fillMaxSize()) {
            // ── Шапка ────────────────────────────────────────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.BugReport, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Логи приложения",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "записей в журнале: ${allEntries.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { DebugOverlayController.hide() }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Закрыть")
                }
            }

            // ── Фильтры по уровням ───────────────────────────────────────────
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LogFilter.entries.forEach { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = { filter = f },
                        label = { Text(f.label) },
                    )
                }
            }

            // ── Поиск ────────────────────────────────────────────────────────
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                placeholder = { Text("Поиск по тексту или тегу") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Очистить поиск")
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
                        Modifier.align(Alignment.Center).padding(24.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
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
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { copyAll() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Копировать", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    onClick = { saveTxt() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        if (busy) "Сохраняю…" else "Сохранить TXT",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = { AppLogger.clear() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Очистить", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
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
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                entry.formattedTime(),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = levelColor.copy(alpha = 0.18f),
            ) {
                Text(
                    entry.level.label,
                    Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = levelColor,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                entry.tag,
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.durationMs != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "${entry.durationMs} мс",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Text(
            entry.message,
            Modifier.padding(top = 2.dp),
            style = MaterialTheme.typography.bodySmall,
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
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = levelColor,
            )
        }
    }
}
