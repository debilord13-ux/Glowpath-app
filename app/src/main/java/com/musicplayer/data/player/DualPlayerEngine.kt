package com.musicplayer.data.player

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import com.musicplayer.data.TransitionSettings
import com.musicplayer.data.log.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/** Защитный порог: не проверяем ранний конец исходящего трека в первые же кадры фейда. */
private const val EARLY_END_GUARD_MS = 400L
/** Насколько сжимается остаток фейда, если исходящий трек закончился раньше времени. */
private const val EARLY_END_COMPRESS_MS = 350L
/** Пауза перед release() исходящего плеера после кроссфейда — см. комментарий в performOverlapTransition.
 *
 *  Почему 500 мс, а не «как можно меньше»: на Xiaomi/Redmi release() MediaPlayer,
 *  когда другой плеер УЖЕ играет в тот же вывод, оставляет в аудио-чейне артефакт —
 *  новый трек продолжает играть с искажением, которое лечится только перезапуском
 *  воспроизведения. Пауза даёт системе спокойно убрать дорожку исходящего трека
 *  после того, как фейд уже дошёл до нуля (в этот момент исходящий играет тишину,
 *  так что задержка на слух неощутима). 180 мс на практике не всегда хватало —
 *  искажения всё равно прорывались. */
private const val OUTGOING_RELEASE_GRACE_MS = 500L

/**
 * Два MediaPlayer'а (A — мастер, B — следующий) для кроссфейда.
 *
 * Важно:
 *  • Длительность фейда считается по wall-clock, а не по сумме delay(16),
 *    иначе реальное перекрытие всегда короче настройки.
 *  • Перед стартом B снимаем onCompletion с A — иначе конец текущего трека
 *    вызывает playNext() и убивает переход.
 *  • Оба плеера получают USAGE_MEDIA, чтобы система не глушила один из них.
 *  • MediaPlayer.setPlaybackParams() с ненулевой скоростью на подготовленном,
 *    но не запущенном плеере РАВНОСИЛЕН start(). Поэтому скорость нельзя ставить
 *    предзагруженному треку B: он начинал играть (с громкостью 0) за 6+ секунд до
 *    кроссфейда, и к моменту фейда его начало уже было «проиграно в тишине».
 *    applySpeed() трогает только реально играющие плееры.
 */
class DualPlayerEngine(private val context: Context) {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var transitionJob: Job? = null
    @Volatile private var transitionRunning = false

    // @Volatile: шаги фейда теперь идут в фоне (Dispatchers.Default), а состояние
    // меняется с main — без volatile фоновый поток мог бы видеть устаревшие ссылки.
    @Volatile private var playerA: MediaPlayer? = null
    @Volatile private var playerB: MediaPlayer? = null

    @Volatile private var userVolumeL: Float = 1f
    @Volatile private var userVolumeR: Float = 1f
    @Volatile private var playbackSpeed: Float = 1f
    @Volatile private var nextPrepared: Boolean = false

    /**
     * Временный множитель громкости (0..1) поверх пользовательской: таймер сна
     * (затухание), восстановление после аудиофокуса. Раньше ViewModel применяла
     * его НАПРЯМУЮ через mediaPlayer.setVolume — это был ВТОРОЙ независимый
     * писатель громкости, который перебивал огибающую движка: громкость
     * «скакнула и вернулась» (или осталась скачком), потому что два источника
     * писали в один и тот же плеер несогласованные значения. Теперь множитель
     * живёт здесь и входит в ЕДИНУЮ формулу applyVolume — что бы ни происходило
     * (фейд, кроссфейд, duck), окончательную громкость считает только движок.
     */
    @Volatile private var playbackFraction: Float = 1f

    /**
     * Огибающая громкости мастера (0..1) поверх пользовательской громкости.
     * Служит для быстрых РУЧНЫХ фейдов (затухание старой песни перед переключением
     * и плавный старт новой): ViewModel двигает только её, не трогая userVolume/duck.
     * Во время кроссфейда не применяется — там громкостью рулит сам переход.
     */
    @Volatile private var masterEnvelope: Float = 1f

    /** Приглушение аудиофокусом (гс/уведомления) — общий множитель на оба плеера,
     *  чтобы duck работал и во время кроссфейда. */
    @Volatile private var duckFactor: Float = 1f

    /** Последняя применённая громкость ИСХОДЯЩЕГО плеера кроссфейда (0..1).
     *  Нужна, чтобы при отмене кроссфейда погасить исходящий плеер плавно,
     *  начиная с фактической громкости, а не со слепой единицы. */
    @Volatile private var lastOutgoingVolume: Float = 1f

    var onPlayerSwapped: ((masterPlayer: MediaPlayer) -> Unit)? = null

    /**
     * Вызывается, когда переходный (следующий) плеер подготовлен: даёт хозяину
     * шанс ЗАРАНЕЕ подготовить аудиоэффекты под его сессию, чтобы в момент
     * кроссфейда не создавать/освобождать AudioEffect посреди активного микса.
     */
    var onNextPrepared: ((sessionId: Int) -> Unit)? = null

    fun setMasterPlayer(player: MediaPlayer) {
        // Старые плееры освобождаем ВНЕ main thread: MediaPlayer.release() —
        // дорогая нативная операция, на main она давала кадры по 200–800 мс
        // (журнал 17.12: микрозависания сразу после «Мастер сменился»). Порядок
        // важен: сначала громкость НОВОМУ плееру (без щелчка тишины), потом
        // фоновый release старых.
        val oldA = playerA
        val oldB = playerB
        playerA = player
        playerB = null
        nextPrepared = false
        applyVolume(player, masterEnvelope)
        if (oldA != null || oldB != null) {
            scope.launch(Dispatchers.Default) {
                releaseQuiet(oldA)
                releaseQuiet(oldB)
            }
        }
    }

    /** Мгновенно ставит огибающую мастера (0..1) — без изменения пользовательской громкости. */
    fun setMasterEnvelope(envelope: Float) {
        masterEnvelope = envelope.coerceIn(0f, 1f)
        if (!transitionRunning) {
            playerA?.let { applyVolume(it, masterEnvelope) }
        }
    }

    /** Текущая огибающая мастера (чтобы фейд начинался от фактической громкости, а не с 1). */
    fun currentMasterEnvelope(): Float = masterEnvelope

    fun setUserVolume(volume: Float) {
        setUserVolume(volume, volume)
    }

    fun setUserVolume(left: Float, right: Float) {
        userVolumeL = left.coerceIn(0f, 1f)
        userVolumeR = right.coerceIn(0f, 1f)
        if (!transitionRunning) {
            playerA?.let { applyVolume(it, masterEnvelope) }
        }
    }

    /** Временный множитель громкости (сон/фокус) — единый путь через движок.
     *  Во время кроссфейда шаги фейда сами подхватят новое значение на своей
     *  следующей итерации (16 мс), поэтому рассинхрона не бывает. */
    fun setPlaybackFraction(fraction: Float) {
        playbackFraction = fraction.coerceIn(0f, 1f)
        if (!transitionRunning) {
            playerA?.let { applyVolume(it, masterEnvelope) }
        }
    }

    /** Текущий временный множитель (для диагностики в журнале). */
    fun currentPlaybackFraction(): Float = playbackFraction

    /** Общий множитель приглушения (0..1), действует на оба плеера мгновенно. */
    fun setDuckFactor(factor: Float) {
        duckFactor = factor.coerceIn(0f, 1f)
        if (!transitionRunning) {
            playerA?.let { applyVolume(it, masterEnvelope) }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = speed.coerceIn(0.25f, 3f)
        applySpeed(playerA)
        applySpeed(playerB)
    }

    fun isTransitionRunning(): Boolean = transitionRunning

    fun isNextPrepared(): Boolean = nextPrepared && playerB != null

    fun pause() {
        try { playerA?.pause() } catch (_: Exception) {}
        try { playerB?.pause() } catch (_: Exception) {}
    }

    fun resume() {
        try { playerA?.start() } catch (_: Exception) {}
        if (transitionRunning) {
            try { playerB?.start() } catch (_: Exception) {}
        }
    }

    fun prepareNext(uri: Uri, startPositionMs: Long = 0L) {
        try {
            // Старый переходный плеер освобождаем ВНЕ main thread (release()
            // блокирует вызывающий поток на сотни мс — в журнале это были кадры
            // 284 мс сразу после «Готовлю плеер следующего трека»). Новому плееру
            // это не мешает: каждый MediaPlayer живёт в своей аудио-сессии.
            val previousNext = playerB
            playerB = null
            nextPrepared = false
            if (previousNext != null) {
                scope.launch(Dispatchers.Default) { releaseQuiet(previousNext) }
            }
            val prepareStartedAt = android.os.SystemClock.elapsedRealtime()
            AppLogger.d("Переход", "Готовлю плеер следующего трека (источник: ${uri.scheme ?: "?"})")
            val player = MediaPlayer()
            configurePlayer(player)
            player.setVolume(0f, 0f)
            player.setOnPreparedListener {
                try {
                    if (startPositionMs > 0L) it.seekTo(startPositionMs.toInt())
                    // Здесь НЕ вызываем applySpeed(): это запустило бы плеер раньше времени.
                    // Скорость применяется в performOverlapTransition() сразу после start().
                    it.setVolume(0f, 0f)
                    nextPrepared = playerB === it
                    if (nextPrepared) {
                        AppLogger.timing("Переход", "Плеер следующего трека подготовлен", android.os.SystemClock.elapsedRealtime() - prepareStartedAt)
                        // Эффекты под новую сессию готовятся заранее — вне критического
                        // пути кроссфейда (см. onNextPrepared).
                        val sessionId = try { it.audioSessionId } catch (_: Exception) { 0 }
                        onNextPrepared?.invoke(sessionId)
                    }
                } catch (_: Exception) {
                    nextPrepared = false
                }
            }
            player.setOnErrorListener { mp, _, _ ->
                AppLogger.e("Переход", "Ошибка MediaPlayer при подготовке следующего трека")
                if (playerB === mp) {
                    nextPrepared = false
                    playerB = null
                }
                releaseQuiet(mp)
                true
            }
            // Играем напрямую по исходному URI: кусочное копирование в файловый кэш
            // убрано — оно меняло звучание трека на части устройств, а prepareAsync
            // по content:// на современных накопителях укладывается в сотни мс.
            player.setDataSource(context, uri)
            playerB = player
            player.prepareAsync()
        } catch (e: Exception) {
            AppLogger.e("Переход", "Не удалось запустить подготовку следующего трека", e)
            e.printStackTrace()
            nextPrepared = false
            playerB = null
        }
    }

    suspend fun waitUntilNextPrepared(timeoutMs: Long = 2_000L): Boolean {
        val start = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < timeoutMs) {
            if (isNextPrepared()) return true
            delay(40)
        }
        return isNextPrepared()
    }

    fun cancelNext() {
        val wasRunning = transitionRunning
        transitionJob?.cancel()
        transitionRunning = false
        nextPrepared = false
        val outgoing = playerB
        playerB = null
        if (outgoing != null && wasRunning) {
            // Отмена РАБОТАЮЩЕГО кроссфейда. МГНОВЕННЫЙ release() исходящего плеера,
            // когда другой плеер УЖЕ играет, на Xiaomi/Redmi портит эффект-чейн:
            // «испорченный» звук в новом треке, который лечится только
            // выключением-включением воспроизведения (см. комментарий у
            // OUTGOING_RELEASE_GRACE_MS — ровно этот сценарий попал в журнал
            // 17.12: перемотка на 79 с прервала кроссфейд в «передышке»,
            // исходящий плеер улетел в release посреди активного микса,
            // и на последующих треках пользователь услышал изменённый звук).
            // Поэтому гасим исходящий ПЛАВНО и освобождаем после той же передышки,
            // что и при штатном завершении кроссфейда.
            AppLogger.d(
                "Переход",
                "Отмена во время кроссфейда — исходящий плеер глушится плавно, release через " +
                    "${OUTGOING_RELEASE_GRACE_MS} мс (защита эффект-чейна Xiaomi)"
            )
            scope.launch { fadeOutAndReleaseCancelled(outgoing, lastOutgoingVolume) }
        } else if (outgoing != null) {
            // Отмена НЕ работающего кроссфейда: release вне main thread.
            scope.launch(Dispatchers.Default) { releaseQuiet(outgoing) }
        }
        playerA?.let { applyVolume(it, masterEnvelope) }
    }

    /**
     * Плавное глушение и освобождение плеера отменённого кроссфейда.
     * Вызывается ТОЛЬКО в scope движка (Main). Глушение стартует от последней
     * применённой громкости исходящего ([fromVolume]); если отмена
     * случилась в «передышке» после фейда — плеер уже молчит (isPlaying=false),
     * и лишний ramp не нужен: сразу передышка и release.
     */
    private suspend fun fadeOutAndReleaseCancelled(player: MediaPlayer, fromVolume: Float) {
        val wasPlaying = try { player.isPlaying } catch (_: Exception) { false }
        if (wasPlaying) {
            try {
                val from = fromVolume.coerceIn(0f, 1f)
                val fadeMs = 150L
                val start = SystemClock.uptimeMillis()
                // Глушение и release — вне main thread, как в штатном кроссфейде.
                // Громкость считается ЧЕРЕЗ applyVolume (user×duck×fraction×огибающая):
                // раньше здесь писали абсолютное значение в обход множителей — при
                // отмене кроссфейда громкость «скакнула» к полной на миг.
                withContext(Dispatchers.Default) {
                    while (true) {
                        val t = ((SystemClock.uptimeMillis() - start).toFloat() / fadeMs).coerceIn(0f, 1f)
                        try { applyVolume(player, from * (1f - t)) } catch (_: Exception) { break }
                        if (t >= 1f) break
                        delay(16)
                    }
                }
            } catch (_: Exception) {
            }
        }
        try { delay(OUTGOING_RELEASE_GRACE_MS) } catch (_: Exception) {}
        AppLogger.d(
            "Переход",
            "Исходящий плеер отменённого кроссфейда освобождён (плавное глушение + передышка " +
                "${OUTGOING_RELEASE_GRACE_MS} мс) — release не попал в активный микс"
        )
        withContext(Dispatchers.Default) { releaseQuiet(player) }
    }

    fun notifyMasterReleased() {
        transitionJob?.cancel()
        transitionRunning = false
        nextPrepared = false
        playerA = null
        val oldB = playerB
        playerB = null
        // release() старого переходного плеера — вне main thread.
        if (oldB != null) {
            scope.launch(Dispatchers.Default) { releaseQuiet(oldB) }
        }
    }

    fun performTransition(
        settings: TransitionSettings,
        onTransitionComplete: () -> Unit,
        onSwapReady: (() -> Unit)? = null
    ) {
        val next = playerB
        if (next == null || !nextPrepared) {
            AppLogger.w("Переход", "Кроссфейд не запущен: следующий плеер не готов")
            return
        }

        transitionJob?.cancel()
        transitionRunning = true

        transitionJob = scope.launch {
            try {
                performOverlapTransition(settings, next, onTransitionComplete, onSwapReady)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("Переход", "Ошибка во время кроссфейда", e)
                e.printStackTrace()
                playerA?.let { applyVolume(it, 1f) }
            } finally {
                transitionRunning = false
            }
        }
    }

    private suspend fun performOverlapTransition(
        settings: TransitionSettings,
        nextPlayer: MediaPlayer,
        onComplete: () -> Unit,
        onSwapReady: (() -> Unit)?
    ) {
        val outgoing = playerA ?: return
        val transitionTimer = AppLogger.beginTimer("Кроссфейд")
        AppLogger.event("Переход", "Кроссфейд запущен (фейд ${settings.durationMs} мс)")

        // Снимаем completion у исходящего — иначе конец трека вызовет playNext()
        // и пересоздаст плеер посреди кроссфейда.
        try { outgoing.setOnCompletionListener(null) } catch (_: Exception) {}
        try { nextPlayer.setOnCompletionListener(null) } catch (_: Exception) {}

        nextPlayer.setVolume(0f, 0f)
        nextPlayer.start()
        // Скорость — только после start(), иначе см. примечание в шапке класса.
        if (playbackSpeed != 1f) applySpeed(nextPlayer)

        // Исходящий в момент старта кроссфейда играет на полной громкости мастера.
        lastOutgoingVolume = 1f

        val fadeMs = settings.durationMs.toLong().coerceAtLeast(0L)

        if (fadeMs <= 0L) {
            // Gapless cut: следующий уже играет, старый глушим сразу.
            playerA = nextPlayer
            playerB = outgoing
            masterEnvelope = 1f
            applyVolume(nextPlayer, 1f)
            onPlayerSwapped?.invoke(nextPlayer)
            onSwapReady?.invoke()
            delay(OUTGOING_RELEASE_GRACE_MS)
            AppLogger.d("Переход", "Исходящий плеер освобождён (встык, пауза ${OUTGOING_RELEASE_GRACE_MS} мс)")
            // release() вне main thread — он блокирует поток на сотни мс.
            withContext(Dispatchers.Default) { releaseQuiet(outgoing) }
            playerB = null
            nextPrepared = false
            transitionTimer.finish("Переход", "смена без фейда завершена")
            onComplete()
            return
        }

        delay(16)

        playerA = nextPlayer
        playerB = outgoing
        onPlayerSwapped?.invoke(nextPlayer)
        onSwapReady?.invoke()

        val startAt = SystemClock.uptimeMillis()
        val stepMs = 16L
        // Фактическая длительность фейда. Может ужаться, если исходящий трек
        // отыграет раньше: длительность у VBR/MP3 MediaPlayer часто сообщает
        // неточно (реальное аудио кончается на секунду раньше заявленной),
        // и тогда после кроссфейда оставалась секунда «провисания».
        var effectiveFadeMs = fadeMs

        // Флаг «исходящий уже кончился»: запись в журнал — ОДИН раз на переход.
        // Раньше при elapsed+350 >= fadeMs сжатие становилось фиктивным (клампилось
        // обратно в fadeMs), условие effectiveFadeMs == fadeMs оставалось истинным,
        // и сообщение спамило на каждой итерации (в журнале пользователя — 9–12
        // одинаковых строк подряд на каждом кроссфейде).
        var earlyEndHandled = false

        // ФЕЙД ИДЁТ ВНЕ MAIN THREAD (Dispatchers.Default). Почему это важно для
        // ЗВУКА: шаги громкости считаются по wall-clock, но сами шаги выполнялись
        // на main — и когда UI в момент смены мастера зависал на 284–785 мс
        // (рекомпозиция экрана, новая обложка, release плееров — всё это видно
        // в журнале 17.12 на «Соберись»/«Мои приоритеты»), фейд «слипался»:
        // между соседними шагами громкость прыгала сразу на несколько процентов.
        // На слух это и было «изменившимся звуком» на новом треке. Теперь
        // огибающая двигается в фоне и от зависаний интерфейса не зависит;
        // MediaPlayer.setVolume потокобезопасен.
        // Ссылки на плееры захвачены заранее: во время фейда playerA/playerB
        // с main не меняются (отмена идёт через transitionJob.cancel()).
        withContext(Dispatchers.Default) {
            while (true) {
                val elapsed = SystemClock.uptimeMillis() - startAt

                // Исходящий плеер уже закончил реальное аудио? Не тянем тишину до
                // конца настройки — сжимаем остаток фейда, чтобы новый трек быстро
                // дошёл до полной громкости.
                if (!earlyEndHandled && elapsed > EARLY_END_GUARD_MS) {
                    val outgoingAlive = try { outgoing.isPlaying == true } catch (_: Exception) { false }
                    if (!outgoingAlive) {
                        earlyEndHandled = true
                        effectiveFadeMs = (elapsed + EARLY_END_COMPRESS_MS).coerceAtMost(fadeMs)
                        AppLogger.d("Переход", "Исходящий трек кончился раньше фейда — остаток сжат до $effectiveFadeMs мс")
                    }
                }

                val progress = (elapsed.toFloat() / effectiveFadeMs).coerceIn(0f, 1f)

                val volIn = fadeIn(progress, settings.curveIn)
                val volOut = fadeOut(progress, settings.curveOut)
                lastOutgoingVolume = volOut

                try {
                    applyVolume(nextPlayer, volIn)
                } catch (_: Exception) {
                    break
                }
                try {
                    applyVolume(outgoing, volOut)
                } catch (_: Exception) {
                }

                if (elapsed >= effectiveFadeMs) break
                delay(stepMs)
            }
        }

        masterEnvelope = 1f
        applyVolume(nextPlayer, 1f)
        // Отпускаем исходящий плеер с передышкой. Мгновенный release()
        // посреди активного микса на части прошивок (Xiaomi/Redmi) оставляет
        // артефакт в эффект-чейне — «испорченный» звук уже в новом треке,
        // который лечится только выключением-включением воспроизведения.
        // Исходящий в этот момент играет тишину (фейд дошёл до нуля), поэтому
        // полсекунды задержки на слух неощутимы.
        delay(OUTGOING_RELEASE_GRACE_MS)
        AppLogger.d("Переход", "Исходящий плеер освобождён (пауза ${OUTGOING_RELEASE_GRACE_MS} мс после фейда)")
        // release() — тяжёлая нативная операция: выполняем ВНЕ main thread,
        // иначе сразу после кроссфейда получаем кадры по 300–800 мс (журнал 17.12).
        withContext(Dispatchers.Default) { releaseQuiet(outgoing) }
        playerB = null
        nextPrepared = false
        transitionTimer.finish("Переход", "кроссфейд завершён")
        onComplete()
    }

    fun release() {
        transitionJob?.cancel()
        scope.cancel()
        releaseQuiet(playerA)
        releaseQuiet(playerB)
        playerA = null
        playerB = null
        nextPrepared = false
    }

    private fun configurePlayer(player: MediaPlayer) {
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
        } catch (_: Exception) {}
    }

    private fun applyVolume(player: MediaPlayer?, envelope: Float) {
        if (player == null) return
        // try/catch: плеер могли освободить из другой ветки (ошибка/восстановление
        // старого плеера) — setVolume на мёртвом плеере кидает IllegalStateException.
        try {
            // ЕДИНАЯ ФОРМУЛА громкости приложения: пользователь × duck × временный
            // множитель (сон/фокус) × огибающая (фейд/кроссфейд). Единственный
            // писатель MediaPlayer.setVolume в приложении — этот метод.
            val left = (userVolumeL * duckFactor * playbackFraction * envelope).coerceIn(0f, 1f)
            val right = (userVolumeR * duckFactor * playbackFraction * envelope).coerceIn(0f, 1f)
            player.setVolume(left, right)
        } catch (_: Exception) {}
    }

    private fun applySpeed(player: MediaPlayer?) {
        if (player == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            // Не играющему плееру (предзагруженный B, пауза) скорость не ставим:
            // setPlaybackParams с ненулевой скоростью сам вызовет start().
            if (!player.isPlaying) return
            player.playbackParams = PlaybackParams().apply { speed = playbackSpeed }
            // На части прошивок setPlaybackParams ставит плеер на паузу.
            if (!player.isPlaying) {
                player.start()
            }
        } catch (_: Exception) {}
    }

    private fun releaseQuiet(player: MediaPlayer?) {
        if (player == null) return
        try { player.setOnCompletionListener(null) } catch (_: Exception) {}
        try { player.setOnPreparedListener(null) } catch (_: Exception) {}
        try { player.setOnErrorListener(null) } catch (_: Exception) {}
        try { if (player.isPlaying) player.stop() } catch (_: Exception) {}
        try { player.release() } catch (_: Exception) {}
    }
}
