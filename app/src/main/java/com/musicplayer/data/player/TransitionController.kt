package com.musicplayer.data.player

import com.musicplayer.data.Song
import com.musicplayer.data.TransitionMode
import com.musicplayer.data.TransitionSettings
import com.musicplayer.data.log.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Планирует кроссфейд: ждёт точку (duration - fadeMs) и запускает DualPlayerEngine.
 *
 * Автопереход — это НАЛОЖЕНИЕ двух плееров (кроссфейд) с длительностью ИЗ НАСТРОЕК
 * пользователя: главная фишка приложения. Следующий плеер готовится заранее
 * (prepareAsync), поэтому анимация работает без лагов.
 *
 * Длительность из настроек применяется как есть. Если до конца трека меньше,
 * чем выбранный фейд — фейд ужимается, а не отменяется. Раньше короткие
 * треки / перемотка к концу полностью глушили переход, из‑за чего слайдер
 * «длительность» выглядел мёртвым.
 */
class TransitionController(private val engine: DualPlayerEngine) {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var schedulerJob: Job? = null

    fun scheduleTransition(
        currentSong: Song,
        nextSong: Song?,
        getPositionMs: () -> Long,
        getDurationMs: () -> Long,
        settings: TransitionSettings,
        onTransitionComplete: () -> Unit,
        onSwapReady: ((Song) -> Unit)? = null
    ) {
        cancelScheduler()

        if (settings.mode == TransitionMode.NONE || nextSong == null) {
            if (!engine.isTransitionRunning()) engine.cancelNext()
            return
        }

        if (!engine.isTransitionRunning()) {
            engine.cancelNext()
        }

        AppLogger.event(
            "Переход",
            "Запланирован автопереход: ${currentSong.displayTitle()} → ${nextSong.displayTitle()} (фейд ${settings.durationMs} мс)"
        )

        schedulerJob = scope.launch {
            var duration = getDurationMs()
            var waitCycles = 0
            while ((duration <= 0L) && isActive && waitCycles < 60) {
                delay(200)
                duration = getDurationMs()
                waitCycles++
            }
            if (!isActive || duration <= 0L) return@launch

            val requestedFade = settings.durationMs.toLong().coerceAtLeast(0L)
            // Оставляем 80 мс запаса до onCompletion исходящего трека.
            val maxFade = (duration - 80L).coerceAtLeast(0L)
            val fadeDur = requestedFade.coerceAtMost(maxFade)
            val appliedSettings = if (fadeDur.toInt() == settings.durationMs) {
                settings
            } else {
                settings.copy(durationMs = fadeDur.toInt())
            }

            val transitionPoint = (duration - fadeDur).coerceAtLeast(0L)
            // Готовим следующий плеер заранее и с запасом: чем раньше — тем выше
            // шанс, что файловый кэш уже докопирован и prepareAsync мгновенен.
            val prebufferLead = 10_000L.coerceAtLeast(fadeDur + 2_000L)
            val prebufferPoint = (transitionPoint - prebufferLead).coerceAtLeast(0L)

            var prebuffered = false

            while (isActive) {
                val pos = getPositionMs().coerceAtLeast(0L)

                if (!prebuffered && pos >= prebufferPoint && !engine.isTransitionRunning()) {
                    // Гард isTransitionRunning: предбуферизация вызывает prepareNext,
                    // который делает releaseQuiet(playerB) — а во время идущего
                    // кроссфейда playerB — это исходящий плеер. Его release посреди
                    // активного микса портит эффект-чейн (Xiaomi/Redmi).
                    AppLogger.d("Переход", "Предбуферизация следующего трека запущена")
                    engine.prepareNext(nextSong.uri)
                    prebuffered = true
                }

                if (pos >= transitionPoint) {
                    if (!engine.isTransitionRunning()) {
                        if (prebuffered) {
                            val ready = engine.waitUntilNextPrepared(4_000L)
                            if (!ready) {
                                AppLogger.w("Переход", "Следующий трек не подготовился вовремя — переход отменён")
                                engine.cancelNext()
                                return@launch
                            }
                        } else {
                            engine.prepareNext(nextSong.uri)
                            val ready = engine.waitUntilNextPrepared(4_000L)
                            if (!ready) {
                                AppLogger.w("Переход", "Следующий трек не подготовился вовремя — переход отменён")
                                engine.cancelNext()
                                return@launch
                            }
                        }
                        if (!isActive) return@launch
                        // Фейд ужинается под ФАКТИЧЕСКИЙ остаток трека: позиция
                        // обновляется рывками, и срабатывание могло случиться позже
                        // точки перехода. Полный фейд тогда вышел бы за конец трека:
                        // исходящий закончился бы посреди фейда, и на секунду
                        // повисла тишина. Ужимаем — но не отменяем.
                        val remainingMs = (duration - pos).coerceAtMost(fadeDur)
                        if (remainingMs <= 0L) {
                            // До конца трека нет времени даже на укороченный фейд —
                            // отдаём смену onCompletion: кэш следующего трека прогрет,
                            // там разрыв минимальный.
                            AppLogger.d("Переход", "На фейд не осталось времени — смена через onCompletion")
                            engine.cancelNext()
                            return@launch
                        }
                        val transitionSettings = if (remainingMs < fadeDur) {
                            appliedSettings.copy(durationMs = remainingMs.toInt())
                        } else {
                            appliedSettings
                        }
                        AppLogger.d("Переход", "Точка перехода достигнута (остаток трека ${remainingMs} мс)")
                        engine.performTransition(transitionSettings, onTransitionComplete) {
                            onSwapReady?.invoke(nextSong)
                        }
                    }
                    break
                }

                val remaining = transitionPoint - pos
                delay(
                    when {
                        remaining > 5_000L -> 400L
                        remaining > 1_000L -> 80L
                        else -> 16L
                    }
                )
            }
        }
    }

    fun cancelPendingTransition() {
        cancelScheduler()
        engine.cancelNext()
    }

    /**
     * Отменяет только ЗАПЛАНИРОВАННЫЙ (ещё не начавшийся) переход.
     *
     * ИДУЩИЙ кроссфейд сознательно НЕ трогаем — его убой означает мгновенный
     * release() исходящего плеера посреди активного микса (порча эффект-чейна
     * на Xiaomi/Redmi: «испорченный» звук в новом треке) плюс потеря
     * подготовленного эквалайзера. Перемотка даёт идущему кроссфейду корректно
     * завершиться: он сам освободит исходящий плеер с передышкой, подменит
     * эквалайзер в тихой точке и пересоберёт расписание от новой позиции.
     */
    fun cancelScheduledTransitionOnly() {
        cancelScheduler()
        if (!engine.isTransitionRunning()) {
            engine.cancelNext()
        } else {
            AppLogger.d(
                "Переход",
                "Перемотка при идущем кроссфейде — кроссфейд не прерываем, ждём его штатного завершения"
            )
        }
    }

    private fun cancelScheduler() {
        schedulerJob?.cancel()
        schedulerJob = null
    }

    fun release() {
        cancelPendingTransition()
        scope.cancel()
    }
}
