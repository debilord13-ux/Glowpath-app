package com.musicplayer.data.log

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Центральный журнал приложения — «чёрный ящик» Glowpath.
 *
 * Зачем: на устройстве пользователя нет ADB, поэтому обычный Logcat недоступен.
 * Всё, что происходит в приложении (определение музыки, переходы, предзагрузка
 * кэша, плейлисты, ошибки плеера, сбои), пишется сюда в кольцевой буфер и может
 * быть скопировано или выгружено в TXT из панели логов (5 тапов по логотипу
 * на экране «О приложении»).
 *
 * Каждая запись:
 *  • время + уровень (DEBUG / INFO / TIME / WARN / ERROR / CRASH);
 *  • тег — короткая категория («Переход», «Кэш», «Медиатека», «Плейлисты», …);
 *  • сообщение; для замеров — длительность в мс; для ошибок — трассировка.
 *
 * Потокобезопасность: буфер под synchronized, подписка UI — через StateFlow.
 */
object AppLogger {

    /** Тег самого журнала (в Logcat и в собственных служебных записях). */
    private const val SELF_TAG = "Журнал"

    /** Ёмкость кольцевого буфера. */
    private const val MAX_ENTRIES = 3000

    /** Ключи SharedPreferences для сохранения текста последнего сбоя. */
    private const val CRASH_PREFS = "glowpath_crash_log"
    private const val CRASH_KEY_TEXT = "last_crash_text"
    private const val CRASH_KEY_TIME = "last_crash_time"

    /**
     * ГЕЙТ ЖУРНАЛИРОВАНИЯ: записи собираются ТОЛЬКО когда окно логов открыто.
     *
     * Пользователь просил именно так: логирование каждого действия — вдруг
     * оно само создаёт зависания, поэтому без открытой панели логов не пишем
     * вообще ничего (ни буфера, ни Logcat). Исключение — уровень CRASH: краш
     * обязан попадать в prefs для показа при следующем запуске, он редкий
     * и на производительность не влияет.
     */
    @Volatile
    private var consoleOpen = false

    /** Включает/выключает сбор записей (вызывается панелью логов). */
    fun setConsoleOpen(open: Boolean) {
        if (consoleOpen == open) return
        if (open) {
            consoleOpen = true
            log(
                Level.INFO, SELF_TAG,
                "Журналирование включено: окно логов открыто (до этого записи не собирались)"
            )
        } else {
            consoleOpen = false
        }
    }

    /** Открыто ли окно логов (влияет на дорогие детали вроде стека источника). */
    fun isConsoleOpen(): Boolean = consoleOpen

    enum class Level(val priority: Int, val label: String) {
        DEBUG(Log.DEBUG, "DEBUG"),
        INFO(Log.INFO, "INFO"),
        TIMING(Log.INFO, "TIME"),
        WARN(Log.WARN, "WARN"),
        ERROR(Log.ERROR, "ERROR"),
        CRASH(Log.ASSERT, "CRASH"),
    }

    data class LogEntry(
        val id: Long,
        val time: Long,
        val level: Level,
        val tag: String,
        val message: String,
        val durationMs: Long? = null,
        val throwable: Throwable? = null,
        /** Метод-источник записи (Class.method(File.kt:строка)) — виден в панели
         *  и в экспорте, чтобы было понятно, какой код «за что отвечал».
         *  Заполняется только при открытом окне логов (гейт). */
        val origin: String = "",
    ) {
        /** «23:11:04.512» — для строк в панели логов. */
        fun formattedTime(): String =
            SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(time))
    }

    private val buffer = ArrayDeque<LogEntry>()
    private val idGen = AtomicLong(0L)

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())

    /** Снимок журнала для UI (хронологический, новые записи в конце). */
    val entries: StateFlow<List<LogEntry>> = _entries

    // ── Дебаунс эмиссии снимков в UI (анти-микрозависания) ───────────────────────
    // Раньше КАЖДАЯ строка журнала пересобирала список (до 3000 записей) и
    // переизлучала StateFlow — при всплесках (кроссфейд + опрос громкости +
    // эквалайзер) панель логов рекомпозировалась десятки раз в секунду и сама
    // порождала кадры по 100–300 мс. Теперь буфер пополняется КАЖДОЙ записью
    // (источник истиности не тронут, экспорт читает буфер целиком), а снимок в
    // UI излучается не чаще раза в 120 мс — пачками. Ни одна запись не теряется.
    private val emitHandler: android.os.Handler? by lazy {
        try {
            if (android.os.Looper.getMainLooper() != null) {
                android.os.Handler(android.os.Looper.getMainLooper())
            } else null
        } catch (_: Throwable) {
            // Нет main-looper (юнит-тесты) — эмиссия без дебаунса.
            null
        }
    }
    @Volatile private var emissionScheduled = false
    private val emitRunnable = Runnable {
        emissionScheduled = false
        _entries.value = synchronized(buffer) { buffer.toList() }
    }

    private fun requestEntriesEmission() {
        val handler = emitHandler
        if (handler == null) {
            // Тестовое окружение: излучаем сразу.
            _entries.value = synchronized(buffer) { buffer.toList() }
            return
        }
        if (emissionScheduled) return
        emissionScheduled = true
        try {
            handler.postDelayed(emitRunnable, EMIT_DEBOUNCE_MS)
        } catch (_: Throwable) {
            emissionScheduled = false
            _entries.value = synchronized(buffer) { buffer.toList() }
        }
    }

    // ── Основные методы ───────────────────────────────────────────────────────

    /** Универсальная запись в журнал (и в Logcat — для adb bugreport).
     *
     *  Гейт: пока окно логов закрыто, метод сразу выходит — ни строки в буфер,
     *  ни Logcat. Так ведение детального журнала не создаёт никаких затрат,
     *  пока пользователь его не открыл. */
    fun log(
        level: Level,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        durationMs: Long? = null,
    ) {
        if (!consoleOpen && level != Level.CRASH) return
        // Метод-источник: какой код вызвал запись. Стек ходим ТОЛЬКО при
        // открытом окне логов — без панели гейт выше уже вышел, стоимость нулевая.
        val origin = if (consoleOpen) captureOrigin() else ""
        val entry = LogEntry(
            id = idGen.incrementAndGet(),
            time = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message,
            durationMs = durationMs,
            throwable = throwable,
            origin = origin,
        )
        append(entry)
        try {
            val full = if (throwable != null) "$message\n${throwableText(throwable)}" else message
            Log.println(level.priority, tag.ifBlank { SELF_TAG }.take(24), full)
        } catch (_: Exception) {
            // Logcat недоступен (юнит-тесты) — журнал всё равно ведётся.
        }
    }

    fun d(tag: String, message: String) = log(Level.DEBUG, tag, message)
    fun i(tag: String, message: String) = log(Level.INFO, tag, message)

    /** Событие пользователя/приложения («создан плейлист», «запущен кроссфейд»). */
    fun event(tag: String, message: String) = log(Level.INFO, tag, message)

    /** Создание интерфейсного элемента/экрана: пишем, ЧТО и каким методом
     *  собрано (пользователь просил видеть в логах интерфейс и тексты, которые
     *  вшиты в код). Гейт общий — без открытого окна логов запись не создаётся. */
    fun ui(screen: String, details: String, method: String = "") {
        val m = if (method.isNotBlank()) method else if (consoleOpen) captureOrigin() else ""
        log(
            Level.INFO, "Интерфейс",
            "Создан интерфейс «$screen»: $details" + if (m.isNotBlank()) " (метод: $m)" else ""
        )
    }

    /** Изменение разрешения Android: «что запросили/получили» и каким методом. */
    fun permission(permission: String, granted: Boolean, details: String = "") {
        event(
            "Разрешения",
            "Разрешение $permission: ${if (granted) "выдано" else "отклонено"}" +
                if (details.isNotBlank()) " — $details" else ""
        )
    }
    fun w(tag: String, message: String, throwable: Throwable? = null) = log(Level.WARN, tag, message, throwable)
    fun e(tag: String, message: String, throwable: Throwable? = null) = log(Level.ERROR, tag, message, throwable)

    /** Запись-замер: сколько длилась операция (мс показывается в панели). */
    fun timing(tag: String, message: String, durationMs: Long) =
        log(Level.TIMING, tag, message, durationMs = durationMs)

    /** Текст трассировки (обрезается до 40 строк — стеки бывают гигантские). */
    fun throwableText(t: Throwable): String {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        t.printStackTrace(pw)
        val lines = sw.toString().split('\n')
        return if (lines.size <= 40) {
            sw.toString()
        } else {
            lines.take(40).joinToString("\n") + "\n… (трассировка обрезана)"
        }
    }

    private fun append(entry: LogEntry) {
        synchronized(buffer) {
            buffer.addLast(entry)
            while (buffer.size > MAX_ENTRIES) buffer.removeFirst()
        }
        // Последнее действие приложения — контекст для записей о зависаниях
        // (JankMonitor приписывает его к медленному кадру). Сами записи о
        // зависаниях и служебные записи журнала контекстом не становятся — иначе
        // «последнее действие» всегда было бы предыдущим зависанием.
        if (entry.tag != "Зависания" && entry.tag != SELF_TAG) {
            lastActivityText = "${entry.tag}: ${entry.message}"
            lastActivityOrigin = entry.origin
        }
        // UI-снимок — пачкой (не чаще раза в EMIT_DEBOUNCE_MS): сами записи
        // ВСЕГДА попадают в буфер, Debounce затрагивает только рекомпозицию панели.
        requestEntriesEmission()
    }

    /** Последняя запись журнала — «что делало приложение» в момент зависания. */
    @Volatile
    private var lastActivityText: String = ""

    @Volatile
    private var lastActivityOrigin: String = ""

    fun lastActivity(): String =
        if (lastActivityOrigin.isBlank()) lastActivityText
        else "$lastActivityText [метод: $lastActivityOrigin]"

    // ── Замеры длительности ───────────────────────────────────────────────────

    /**
     * Таймер операции. Создание начинает отсчёт, [Timer.finish] пишет в журнал
     * уровень TIME с длительностью. Незавершённые таймеры безвредны.
     *
     * В запись подставляется ИСТОЧНИК замера — метод, из которого таймер
     * создали («от какого метода взяты миллисекунды»). Стек ходим только при
     * открытом окне логов: когда окно закрыто, гейт и так всё глушит, а
     * дешёвый таймер остаётся без затрат.
     */
    class Timer internal constructor(private val name: String) {
        internal val startedAt = android.os.SystemClock.elapsedRealtime()
        internal var finished = false
        /** Метод-источник (Class.method) — заполняется только при открытом окне. */
        internal val origin: String = if (consoleOpen) captureOrigin() else ""

        fun finish(tag: String, detail: String? = null) {
            if (finished) return
            finished = true
            val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
            val base = if (detail.isNullOrBlank()) name else "$name — $detail"
            // Пользователь просил: в замерах видно, откуда взяты миллисекунды.
            val message = if (origin.isBlank()) base else "$base (источник замера: $origin)"
            log(Level.TIMING, tag, message, durationMs = elapsed)
        }

        fun cancel() {
            finished = true
        }
    }

    /** Метод, вызвавший запись: первый кадр стека вне класса журнала
     *  (AppLogger и его вложенный Timer). Формат Class.method(File.kt:строка)
     *  — «где и как» в чистом виде. */
    private fun captureOrigin(): String = runCatching {
        Throwable().stackTrace
            .firstOrNull { !it.className.startsWith("com.musicplayer.data.log.AppLogger") }
            ?.let { "${it.className.substringAfterLast('.')}.${it.methodName}(${it.fileName}:${it.lineNumber})" }
            ?: "неизвестный метод"
    }.getOrDefault("")

    fun beginTimer(name: String): Timer = Timer(name)

    /** Замер синхронного блока: measure("Тег", "Название операции") { ... }. */
    inline fun <T> measure(tag: String, name: String, block: () -> T): T {
        val timer = beginTimer(name)
        try {
            return block()
        } finally {
            timer.finish(tag)
        }
    }

    /**
     * Действие приложения/пользователя с замером: пишет уровень INFO и всегда
     * прикладывает длительность в мс — «сколько приложение делало то, что делало».
     * В отличие от [measure] не раскладывает запись в отдельный уровень TIME, а
     * остаётся в общем потоке событий. Как и в таймерах, в запись вшивается
     * метод-источник замера (виден при открытом окне логов).
     *
     * НЕ inline: обращается к приватным членам гейта (consoleOpen/captureOrigin),
     * а публичная inline-функция не имеет права трогать непубличное.
     */
    fun <T> action(tag: String, name: String, block: () -> T): T {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        try {
            return block()
        } finally {
            val origin = if (consoleOpen) captureOrigin() else ""
            val message = if (origin.isBlank()) name else "$name (источник: $origin)"
            log(Level.INFO, tag, message, durationMs = android.os.SystemClock.elapsedRealtime() - startedAt)
        }
    }

    private val throttleLast = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Как [event], но не чаще одного раза в [intervalMs] на ключ — для непрерывных
     * ползунков (громкость, эквалайзер), которые иначе заваливают журнал.
     */
    fun eventThrottled(key: String, intervalMs: Long = 250L, tag: String, message: () -> String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val last = throttleLast.get(key) ?: 0L
        if (now - last < intervalMs) return
        throttleLast.put(key, now)
        log(Level.INFO, tag, message())
    }

    /** Событие с уровнем DEBUG, throttled — для очень частых технических сообщений. */
    fun debugThrottled(key: String, intervalMs: Long = 1000L, tag: String, message: () -> String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val last = throttleLast.get("debug:$key") ?: 0L
        if (now - last < intervalMs) return
        throttleLast.put("debug:$key", now)
        log(Level.DEBUG, tag, message())
    }

    // ── Сбои (краши) ──────────────────────────────────────────────────────────

    /**
     * Хук необработанных исключений: сбой попадает в журнал, его текст
     * сохраняется в prefs и показывается при следующем запуске — пользователь
     * видит, ПОЧЕМУ приложение умерло в прошлый раз, даже без ADB.
     */
    fun installCrashHandler(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                log(Level.CRASH, "Сбой", "Необработанное исключение в потоке «${thread.name}»", throwable)
                context.getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(CRASH_KEY_TEXT, throwableText(throwable))
                    .putLong(CRASH_KEY_TIME, System.currentTimeMillis())
                    .apply()
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Возвращает запись о сбое прошлого запуска в текущий журнал. */
    fun restoreLastCrash(context: Context) {
        try {
            val prefs = context.getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
            val text = prefs.getString(CRASH_KEY_TEXT, null) ?: return
            val at = prefs.getLong(CRASH_KEY_TIME, 0L)
            val whenText = if (at > 0L) {
                SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US).format(Date(at))
            } else {
                "время неизвестно"
            }
            log(Level.CRASH, "Сбой", "Прошлый запуск завершился ошибкой ($whenText):\n$text")
            prefs.edit().remove(CRASH_KEY_TEXT).remove(CRASH_KEY_TIME).apply()
        } catch (_: Exception) {
        }
    }

    // ── Экспорт ───────────────────────────────────────────────────────────────

    /** Полный текст журнала (для копирования и сохранения в файл). */
    fun buildExportText(context: Context): String {
        val snapshot = synchronized(buffer) { buffer.toList() }
        var versionName = "?"
        var versionCode: Long = -1L
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            versionName = info.versionName ?: "?"
            versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }
        } catch (_: Exception) {
        }

        val sb = StringBuilder()
        sb.appendLine("Glowpath — журнал приложения")
        sb.appendLine("Версия: $versionName (код $versionCode)")
        sb.appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL}")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("Выгружено: ${SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US).format(Date())}")
        sb.appendLine("Записей: ${snapshot.size}")
        sb.appendLine("────────────────────────────")
        for (entry in snapshot) {
            sb.appendLine(formatEntry(entry))
        }
        return sb.toString()
    }

    private fun formatEntry(entry: LogEntry): String = buildString {
        append('[')
        append(SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(entry.time)))
        append("] ")
        append(entry.level.label)
        append('/')
        append(entry.tag)
        append(": ")
        append(entry.message)
        if (entry.durationMs != null) {
            append(" (").append(entry.durationMs).append(" мс)")
        }
        if (entry.origin.isNotBlank()) {
            append(" [метод: ").append(entry.origin).append(']')
        }
        if (entry.throwable != null) {
            append('\n')
            append(throwableText(entry.throwable))
        }
    }

    /**
     * Сохраняет журнал в TXT и возвращает человекочитаемый путь (null при неудаче).
     * API 29+ — через MediaStore в «Загрузки/Glowpath» (без разрешений),
     * ниже — во внешний каталог приложения.
     */
    fun saveLogsToFile(context: Context): String? {
        return try {
            val text = buildExportText(context)
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val fileName = "Glowpath-logs-$stamp.txt"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Glowpath")
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                val output = resolver.openOutputStream(uri) ?: return null
                output.use { stream ->
                    stream.write(text.toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
                "Загрузки/Glowpath/$fileName"
            } else {
                val dir = File(context.getExternalFilesDir(null), "logs")
                if (!dir.isDirectory) dir.mkdirs()
                val file = File(dir, fileName)
                file.writeText(text, Charsets.UTF_8)
                file.absolutePath
            }
        } catch (t: Throwable) {
            Log.e(SELF_TAG, "Не удалось сохранить журнал", t)
            e(SELF_TAG, "Не удалось сохранить файл логов", t)
            null
        }
    }

    // ── Управление буфером ────────────────────────────────────────────────────

    /** Полная очистка журнала (кнопка в панели логов). */
    fun clear() {
        synchronized(buffer) { buffer.clear() }
        // Немедленная эмиссия пустого списка: ожидающий дебаунс-тик допишет
        // пустой буфер тем же результатом, так что снимок остаётся согласованным.
        emissionScheduled = false
        _entries.value = emptyList()
        i(SELF_TAG, "Журнал очищен пользователем")
    }

    private companion object {
        /** Минимальная пауза между снимками журнала для UI (мс). */
        const val EMIT_DEBOUNCE_MS = 120L
    }
}
