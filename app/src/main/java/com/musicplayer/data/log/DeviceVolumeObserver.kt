package com.musicplayer.data.log

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread

/**
 * Наблюдатель громкости УСТРОЙСТВА (системный STREAM_MUSIC).
 *
 * Зачем: пользователь просил записывать в журнал КАЖДОЕ изменение громкости
 * на устройстве — увеличение, уменьшение, mute. Приложение играет через
 * MediaPlayer.setVolume, который умножается на системный STREAM_MUSIC, поэтому
 * фактическая громкость зависит именно от этого стрима.
 *
 * Как: каждые [POLL_MS] мс читаем AudioManager.getStreamVolume(STREAM_MUSIC)
 * и сравниваем с предыдущим значением. Опрос идёт на ОТДЕЛЬНОМ фоновом потоке
 * (HandlerThread), а не на main: getStreamVolume/isStreamMute — это binder-вызовы,
 * и когда окно логов открыто, они не должны подмешиваться в кадры UI — сам журнал
 * ловит микрозависания, и опрос на main порождал бы лишние «зависания из ниоткуда».
 * Наблюдатель работает ТОЛЬКО пока открыто окно логов (его запускает/останавливает
 * DebugLogOverlay) — без открытой панели опроса и записей нет вообще, как и требует
 * правило «логируем только при открытом окне логов».
 *
 * В каждой записи указан метод-источник (DeviceVolumeObserver.check) — «какой
 * код взял эти проценты/значения».
 */
object DeviceVolumeObserver {

    /** Период опроса системной громкости. */
    private const val POLL_MS = 400L

    /** Фоновый поток опроса: binder-вызовы AudioManager не должны падать на main. */
    private val handlerThread by lazy {
        HandlerThread("DeviceVolumeObserver").apply { start() }
    }

    private val handler by lazy { Handler(handlerThread.looper) }

    @Volatile private var running = false
    private var appContext: Context? = null
    /** Кэшированный AudioManager: раньше getSystemService выполнялся на КАЖДОМ
     *  тике (каждые 400 мс) — лишний binder-вызов и аллокация на фоне. */
    private var audioManager: AudioManager? = null
    private var lastIndex = -1
    private var lastMax = -1
    private var lastMute = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                check()
            } catch (_: Throwable) {
                // Наблюдатель не имеет права уронить приложение.
            }
            if (running) handler.postDelayed(this, POLL_MS)
        }
    }

    /** Запуск наблюдателя; повторный вызов безопасен. */
    fun start(context: Context) {
        if (running) return
        appContext = context.applicationContext
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = am
        running = true
        lastIndex = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        lastMax = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        lastMute = am.isStreamMute(AudioManager.STREAM_MUSIC)
        val muteText = if (lastMute) " (MUTE)" else ""
        AppLogger.event(
            "Громкость устройства",
            "Наблюдатель запущен: STREAM_MUSIC $lastIndex/$lastMax$muteText " +
                "(метод: DeviceVolumeObserver.start; опрос AudioManager каждые $POLL_MS мс, " +
                "только пока открыто окно логов)"
        )
        handler.postDelayed(tick, POLL_MS)
    }

    /** Остановка наблюдателя; повторный вызов безопасен. */
    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(tick)
        audioManager = null
        AppLogger.event(
            "Громкость устройства",
            "Наблюдатель остановлен (окно логов закрыто) — метод: DeviceVolumeObserver.stop"
        )
    }

    private fun check() {
        // AudioManager закэширован на старте: тик делает только два binder-вызова
        // (getStreamVolume/isStreamMute) без лишних getSystemService и аллокаций.
        val am = audioManager ?: appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val index = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val mute = am.isStreamMute(AudioManager.STREAM_MUSIC)
        if (index == lastIndex && max == lastMax && mute == lastMute) return

        val direction = when {
            index > lastIndex -> "увеличение"
            index < lastIndex -> "уменьшение"
            else -> "индекс не изменился (mute/другое)"
        }
        val percent = if (max > 0) index * 100 / max else 0
        val muteText = if (mute) ", MUTE" else ""
        AppLogger.event(
            "Громкость устройства",
            "Изменение громкости УСТРОЙСТВА (STREAM_MUSIC): " +
                "$lastIndex/$lastMax → $index/$max ($percent%), $direction$muteText — " +
                "приложение играет через системный стрим и обязано следовать этой громкости " +
                "(метод: DeviceVolumeObserver.check, опрос AudioManager)"
        )
        lastIndex = index
        lastMax = max
        lastMute = mute
    }
}
