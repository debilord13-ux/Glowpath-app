package com.musicplayer.data.log

import android.view.Choreographer
import java.util.Locale

/**
 * Монитор микро-зависаний UI («jank»).
 *
 * Считает длительность КАЖДОГО кадра через Choreographer и пишет в журнал
 * все кадры дольше ~32 мс (то есть два и более пропущенных слота 16.6 мс).
 * Именно эти просадки и ощущаются как «подвисания» при скролле, анимациях
 * и переключении экранов. Каждая запись — уровень TIME с длительностью в мс,
 * поэтому замеры видны в панели логов (фильтр «Замеры»).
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

    /** Порог «медленного» кадра: ~2 пропущенных кадра (норма 16.6 мс). */
    private const val SLOW_FRAME_MS = 32.0

    /** Минимальная пауза между отдельными записями о зависаниях (мс). */
    private const val REPORT_INTERVAL_MS = 250L

    private var running = false
    private var lastFrameNanos = 0L
    private var lastReportAt = 0L
    private var suppressedCount = 0
    private var suppressedWorstMs = 0.0

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val last = lastFrameNanos
            lastFrameNanos = frameTimeNanos
            if (last > 0L) {
                val frameMs = (frameTimeNanos - last) / 1_000_000.0
                if (frameMs > SLOW_FRAME_MS) {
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
    fun start() {
        if (running) return
        running = true
        lastFrameNanos = 0L
        lastReportAt = 0L
        suppressedCount = 0
        suppressedWorstMs = 0.0
        postSelf()
        AppLogger.i("Зависания", "Монитор микро-зависаний запущен вместе с окном логов " +
            "(порог %.0f мс на кадр, источник замера: Choreographer.doFrame — интервал между кадрами)"
            .format(Locale.US, SLOW_FRAME_MS))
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
        // миллисекунды и какой метод что делал: подписываем метод-источник замера
        // и ПОСЛЕДНЕЕ действие приложения (тег, сообщение, метод) — это даёт
        // «детализацию по методам» при разборе зависания.
        val lastAction = AppLogger.lastActivity()
        val lastText = if (lastAction.isBlank()) "" else "; последнее действие: $lastAction"
        AppLogger.timing(
            "Зависания",
            String.format(
                Locale.US,
                "Микрозависание UI: кадр %.1f мс вместо 16.6%s (источник замера: JankMonitor.doFrame → Choreographer, интервал между кадрами)%s",
                frameMs, extra, lastText
            ),
            frameMs.toLong()
        )
    }
}
