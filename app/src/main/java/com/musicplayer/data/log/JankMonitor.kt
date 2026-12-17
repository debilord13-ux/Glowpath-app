package com.musicplayer.data.log

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Choreographer
import android.view.Display
import java.util.Locale

/**
 * Монитор микро-зависаний UI («jank»).
 *
 * Считает длительность КАЖДОГО кадра через Choreographer и пишет в журнал
 * все кадры дольше удвоенного бюджета (то есть два и более пропущенных слота).
 *
 * ГЕРЦОВКА: бюджет кадра берётся из РЕАЛЬНОЙ герцовки дисплея устройства
 * (Display.refreshRate через DisplayManager), а не захардкоженных 16.6 мс:
 * на 60 Гц бюджет 16.7 мс и в записях пишется «60 Гц», на 90 Гц — 11.1 мс
 * и «90 Гц», на 120 Гц — 8.3 мс и «120 Гц». Так журнал считает порог «как
 * герцовка на телефоне», а не «на 60 или на 120 фпс раз и навсегда».
 *
 * Подстраховка от «лживых» режимов: если дисплей заявляет >60 Гц, а кадры
 * стабильно идут почти вдвое дольше бюджета (система реально рендерит
 * медленнее заявленного), порог пересчитывается по фактическим кадрам —
 * скользящая медиана последних замеров. При 60 Гц и ниже порог не трогаем:
 * дисплеи с честными 60 Гц не подстраиваются, и в журнале всегда «60 Гц».
 *
 * Чтобы серия зависаний не заливала журнал построчно (при тяжёлом кадре
 * соседние кадры тоже вытягиваются), подряд идущие события за окно
 * 250 мс схлопываются в одну запись с худшим значением.
 *
 * Запускается ТОЛЬКО вместе с окном логов (DebugOverlayController):
 * замер каждого кадра сам стоит небольших затрат, а при закрытой панели
 * записи всё равно блокируются гейтом в AppLogger. Так что без открытой
 * менюшки монитор не работает вообще — как просил пользователь.
 *
 * Choreographer требует Looper.main — в юнит-тестах не используется,
 * все вызовы обёрнуты в try.
 */
object JankMonitor {

    /** Герцовка «по умолчанию», если дисплею не доверяем или контекста нет. */
    private const val FALLBACK_HZ = 60f

    /** Минимальная пауза между отдельными записями о зависаниях (мс). */
    private const val REPORT_INTERVAL_MS = 250L

    /** Окно скользящей медианы кадров для подстройки под фактическую герцовку. */
    private const val RATE_WINDOW = 90

    @Volatile private var running = false
    private var lastFrameNanos = 0L
    private var lastReportAt = 0L
    private var suppressedCount = 0
    private var suppressedWorstMs = 0.0

    /** Герцовка дисплея, прочитанная при старте (для диагностики в записях). */
    @Volatile private var displayHz: Float = FALLBACK_HZ

    /** Действующая герцовка мониторинга: дисплей или фактическая (если та ниже). */
    @Volatile private var refreshHz: Float = FALLBACK_HZ

    /** Бюджет одного кадра (мс) = 1000 / refreshHz. */
    @Volatile private var frameBudgetMs: Double = 1000.0 / FALLBACK_HZ

    /** Скользящее окно интервалов кадров (мс) для медианной подстройки. */
    private val intervalWindow = FloatArray(RATE_WINDOW)
    private var intervalIdx = 0
    private var intervalCount = 0
    private var framesSinceAdapt = 0

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val last = lastFrameNanos
            lastFrameNanos = frameTimeNanos
            if (last > 0L) {
                val frameMs = (frameTimeNanos - last) / 1_000_000.0
                pushInterval(frameMs.toFloat())
                adaptRefreshRate()
                if (frameMs > slowThresholdMs()) {
                    reportSlowFrame(frameMs)
                }
            }
            if (running) postSelf()
        }
    }

    private fun postSelf() {
        try {
            Choreographer.getInstance().postFrameCallback(callback)
        } catch (_: Throwable) {
            // Choreographer недоступен (нет main Looper / тестовое окружение).
            running = false
        }
    }

    /** Запуск мониторинга; повторный вызов безопасен. */
    fun start(context: Context? = null) {
        if (running) return
        running = true
        lastFrameNanos = 0L
        lastReportAt = 0L
        suppressedCount = 0
        suppressedWorstMs = 0.0
        intervalIdx = 0
        intervalCount = 0
        framesSinceAdapt = 0
        displayHz = detectDisplayRefreshRate(context)
        refreshHz = displayHz
        frameBudgetMs = 1000.0 / refreshHz
        postSelf()
        AppLogger.i(
            "Зависания",
            "Монитор микро-зависаний запущен вместе с окном логов: герцовка дисплея %.0f Гц " +
                "(бюджет кадра %.1f мс, порог %.1f мс = 2 пропущенных кадра; источник замера: " +
                "Choreographer.doFrame — интервал между кадрами). Порог считается от РЕАЛЬНОЙ " +
                "герцовки телефона: если система рендерит медленнее заявленной, он подстроится " +
                "по фактическим кадрам"
                .format(Locale.US, refreshHz, frameBudgetMs, slowThresholdMs())
        )
    }

    fun stop() {
        if (!running) return
        running = false
        try {
            Choreographer.getInstance().removeFrameCallback(callback)
        } catch (_: Throwable) {
        }
        AppLogger.i("Зависания", "Монитор микро-зависаний остановлен (окно логов закрыто)")
    }

    /** Текущая герцовка мониторинга (для записей журнала). */
    private fun refreshRateText(): String = "%.0f Гц".format(Locale.US, refreshHz)

    /** Порог «медленного» кадра: ~2 пропущенных слота от бюджета. */
    private fun slowThresholdMs(): Double = frameBudgetMs * 2.0

    private fun pushInterval(ms: Float) {
        intervalWindow[intervalIdx] = ms
        intervalIdx = (intervalIdx + 1) % RATE_WINDOW
        if (intervalCount < RATE_WINDOW) intervalCount++
    }

    /**
     * Подстройка под ФАКТИЧЕСКУЮ герцовку. Запускается раз в [RATE_WINDOW] кадров,
     * когда окно набрано. Правило: если дисплей заявляет >60 Гц, а медиана интервалов
     * стабильно >= 1.75 бюджета (кадры идут почти вдвое дольше) — система рендерит
     * медленнее заявленного (MIUI часто так), и порог считаем от факта. При 60 Гц
     * и ниже порог не трогаем — в журнале остаётся честное «60 Гц».
     */
    private fun adaptRefreshRate() {
        framesSinceAdapt++
        if (framesSinceAdapt < RATE_WINDOW) return
        framesSinceAdapt = 0
        if (intervalCount < RATE_WINDOW) return
        if (displayHz <= FALLBACK_HZ + 0.5f) return // 60 Гц и ниже — доверяем дисплею
        val median = windowMedian()
        if (median >= frameBudgetMs * 1.75) {
            refreshHz = (1000.0 / median).toFloat().coerceIn(30f, displayHz)
            frameBudgetMs = 1000.0 / refreshHz
            AppLogger.d(
                "Зависания",
                "Порог подстроен под фактическую герцовку: дисплей заявляет %.0f Гц, " +
                    "кадры стабильно идут по %.1f мс — считаю %.0f Гц (бюджет %.1f мс)"
                    .format(Locale.US, displayHz, median, refreshHz, frameBudgetMs)
            )
        }
    }

    private fun windowMedian(): Double {
        val values = intervalWindow.copyOf(intervalCount)
        values.sort()
        return values[values.size / 2].toDouble()
    }

    private fun detectDisplayRefreshRate(context: Context?): Float = try {
        val dm = context?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display: Display? = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val rate = display?.refreshRate ?: 0f
        if (rate >= 30f) rate else FALLBACK_HZ
    } catch (_: Throwable) {
        FALLBACK_HZ
    }

    private fun reportSlowFrame(frameMs: Double) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastReportAt < REPORT_INTERVAL_MS) {
            // Серия зависаний подряд: копим, чтобы не спамить журнал,
            // но худший кадр серии не теряем.
            suppressedCount++
            if (frameMs > suppressedWorstMs) suppressedWorstMs = frameMs
            return
        }
        val hiddenCount = suppressedCount
        val hiddenWorst = suppressedWorstMs
        suppressedCount = 0
        suppressedWorstMs = 0.0
        lastReportAt = now

        val extra = if (hiddenCount > 0) {
            String.format(Locale.US, " (+%d ещё, худший %.1f мс)", hiddenCount, hiddenWorst)
        } else {
            ""
        }
        // Пользователь просил в записях о зависаниях указывать, ОТКУДА взяты
        // миллисекунды и какой метод что делал: подписываем метод-источник замера,
        // бюджет кадра и герцовку, а также ПОСЛЕДНЕЕ действие приложения
        // (тег, сообщение, метод) — это даёт «детализацию по методам» при разборе.
        val lastAction = AppLogger.lastActivity()
        val lastText = if (lastAction.isBlank()) "" else "; последнее действие: $lastAction"
        AppLogger.timing(
            "Зависания",
            String.format(
                Locale.US,
                "Микрозависание UI: кадр %.1f мс вместо %.1f (%s)%s (источник замера: JankMonitor.doFrame → Choreographer, интервал между кадрами)%s",
                frameMs, frameBudgetMs, refreshRateText(), extra, lastText
            ),
            frameMs.toLong()
        )
    }
}
