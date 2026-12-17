package com.musicplayer.viewmodel

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musicplayer.bridge.ExteraGramBridgeBatchItem
import com.musicplayer.bridge.ExteraGramBridgeContract
import com.musicplayer.bridge.ExteraGramBridgeStateStore
import com.musicplayer.data.PlayerSettings
import com.musicplayer.data.PreferencesManager
import com.musicplayer.data.RepeatMode
import com.musicplayer.data.Song
import com.musicplayer.data.sortedForOrder
import com.musicplayer.data.TransitionMode
import com.musicplayer.data.TransitionSettings
import com.musicplayer.data.UserAlbum
import com.musicplayer.data.lyrics.LyricsRepository
import com.musicplayer.data.lyrics.LyricsState
import com.musicplayer.data.log.AppLogger
import com.musicplayer.data.lyrics.SyncedLine
import com.musicplayer.data.player.DualPlayerEngine
import com.musicplayer.data.player.TransitionController
import com.musicplayer.data.stats.PlaybackStatsRepository
import com.musicplayer.repository.MusicRepository
import com.musicplayer.service.MusicService
import com.musicplayer.utils.SongsFileStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

class MusicViewModel(application: Application) : AndroidViewModel(application) {

    private val repository   = MusicRepository(application)
    private val prefs        = PreferencesManager(application)
    val statsRepository      = PlaybackStatsRepository(application)

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()

    // Debounced save job — batches rapid song-list changes into a single disk write
    private var saveSongsJob: Job? = null
    private fun debouncedSaveSongs(songs: List<Song>) {
        saveSongsJob?.cancel()
        saveSongsJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(300L)  // wait 300ms for burst to settle
            // Save to fast file storage (primary) + legacy SharedPrefs (backup compatibility)
            SongsFileStorage.save(getApplication(), songs)
            prefs.saveSongs(songs)
        }
    }

    private var saveSettingsJob: Job? = null
    private fun debouncedSaveSettings(settings: PlayerSettings) {
        saveSettingsJob?.cancel()
        saveSettingsJob = viewModelScope.launch(Dispatchers.IO) {
            delay(220L)
            prefs.saveSettings(settings)
        }
    }

    // ── Splash / startup state ────────────────────────────────────────────────
    /** true когда первичная загрузка завершена и можно показывать UI */
    private val _isAppReady = MutableStateFlow(false)
    val isAppReady: StateFlow<Boolean> = _isAppReady.asStateFlow()

    /** Сколько песен уже загружено (для прогресс-бара сплеша) */
    private val _splashLoadedCount = MutableStateFlow(0)
    val splashLoadedCount: StateFlow<Int> = _splashLoadedCount.asStateFlow()

    private val _splashTotalCount = MutableStateFlow(0)
    val splashTotalCount: StateFlow<Int> = _splashTotalCount.asStateFlow()

    // ── Background lyrics prefetch ────────────────────────────────────────────
    /** ID песен для которых тексты уже скачаны в фоне */
    private val _prefetchedLyricIds = MutableStateFlow<Set<Long>>(emptySet())

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentPosition = MutableStateFlow(0L)
    val currentPosition: StateFlow<Long> = _currentPosition.asStateFlow()

    private val _duration = MutableStateFlow(0L)
    val duration: StateFlow<Long> = _duration.asStateFlow()

    private val _volume = MutableStateFlow(prefs.loadVolume())
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(prefs.loadSpeed())
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    // ── Lyrics (auto-search via LRCLIB) ──────────────────────────────────────
    private val lyricsRepository = LyricsRepository(application)

    private val _lyricsState = MutableStateFlow<LyricsState>(LyricsState.Idle)
    val lyricsState: StateFlow<LyricsState> = _lyricsState.asStateFlow()

    private var lyricsSearchJob: Job? = null

    private val _favourites = MutableStateFlow(prefs.loadFavourites())
    val favourites: StateFlow<Set<Long>> = _favourites.asStateFlow()

    private val _userAlbums = MutableStateFlow(prefs.loadUserAlbums())
    val userAlbums: StateFlow<List<UserAlbum>> = _userAlbums.asStateFlow()

    private val _settings = MutableStateFlow(prefs.loadSettings())
    val settings: StateFlow<PlayerSettings> = _settings.asStateFlow()

    // ── Custom artwork per song ───────────────────────────────────────────────
    private val _customArtMap = MutableStateFlow(prefs.loadAllCustomArts())
    val customArtMap: StateFlow<Map<Long, android.net.Uri>> = _customArtMap.asStateFlow()

    // ── Centralised palette colour cache ──────────────────────────────────────
    // Pre-loaded from artwork URIs so SongRow never does disk I/O on-screen.
    private val _songColors = MutableStateFlow<Map<Long, androidx.compose.ui.graphics.Color>>(emptyMap())
    val songColors: StateFlow<Map<Long, androidx.compose.ui.graphics.Color>> = _songColors.asStateFlow()

    /** Load palette colours for all songs that have artwork. Idempotent — skips already-cached IDs.
     *  Processes songs in batches to avoid N recompositions for large libraries. */
    fun warmPaletteCache(songs: List<com.musicplayer.data.Song>) {
        val ctx = getApplication<android.app.Application>()
        // Filter to only uncached songs with art
        val toLoad = songs.filter { song ->
            val uri = _customArtMap.value[song.id] ?: song.albumArtUri
            uri != null && !_songColors.value.containsKey(song.id)
        }
        if (toLoad.isEmpty()) return

        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // Process in batches of 8; pause between batches so main thread stays fluid
            toLoad.chunked(8).forEach { batch ->
                val batchColors = mutableMapOf<Long, androidx.compose.ui.graphics.Color>()
                batch.forEach { song ->
                    val uri = _customArtMap.value[song.id] ?: song.albumArtUri ?: return@forEach
                    if (_songColors.value.containsKey(song.id)) return@forEach
                    val color = com.musicplayer.data.SongColorCache.getColor(ctx, uri) ?: return@forEach
                    batchColors[song.id] = color
                }
                if (batchColors.isNotEmpty()) {
                    _songColors.value = _songColors.value + batchColors  // single emit per batch
                }
                // Yield between batches to prevent IO starvation on large libraries
                kotlinx.coroutines.delay(40L)
            }
        }
    }

    fun setCustomArt(songId: Long, uri: android.net.Uri?) {
        val updated = _customArtMap.value.toMutableMap()
        if (uri == null) {
            updated.remove(songId)
            // Invalidate cached colour so it gets re-derived from album art
            _songColors.value = _songColors.value - songId
        } else {
            try {
                getApplication<Application>().contentResolver
                    .takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            updated[songId] = uri
            com.musicplayer.data.SongColorCache.invalidate(uri)
            _songColors.value = _songColors.value - songId
            // Re-load colour for new artwork
            val song = _songs.value.firstOrNull { it.id == songId }
            if (song != null) warmPaletteCache(listOf(song))
        }
        _customArtMap.value = updated
        prefs.saveCustomArt(songId, uri?.toString())
    }

    fun getCustomArt(songId: Long): android.net.Uri? = _customArtMap.value[songId]

    fun setCustomArtForAll(uri: android.net.Uri) {
        try {
            getApplication<Application>().contentResolver
                .takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
        val updated = _customArtMap.value.toMutableMap()
        _songs.value.forEach { song ->
            updated[song.id] = uri
            prefs.saveCustomArt(song.id, uri.toString())
        }
        _customArtMap.value = updated
    }

    fun resetAllCustomArt() {
        _customArtMap.value.keys.forEach { songId -> prefs.saveCustomArt(songId, null) }
        _customArtMap.value = emptyMap()
    }

    // ── Custom Title / Artist overrides ──────────────────────────────────────
    private val _customTitleMap  = MutableStateFlow(prefs.loadAllCustomTitles())
    val customTitleMap: StateFlow<Map<Long, String>> = _customTitleMap.asStateFlow()

    private val _customArtistMap = MutableStateFlow(prefs.loadAllCustomArtists())
    val customArtistMap: StateFlow<Map<Long, String>> = _customArtistMap.asStateFlow()

    fun setCustomTitle(songId: Long, title: String?) {
        AppLogger.event("Медиатека", if (title.isNullOrBlank()) "Сброшено своё название трека #$songId" else "Своё название трека #$songId: «$title»")
        val updated = _customTitleMap.value.toMutableMap()
        if (title.isNullOrBlank()) updated.remove(songId) else updated[songId] = title
        _customTitleMap.value = updated
        prefs.saveCustomTitle(songId, title)
    }

    fun setCustomArtist(songId: Long, artist: String?) {
        AppLogger.event("Медиатека", if (artist.isNullOrBlank()) "Сброшен свой исполнитель трека #$songId" else "Свой исполнитель трека #$songId: «$artist»")
        val updated = _customArtistMap.value.toMutableMap()
        if (artist.isNullOrBlank()) updated.remove(songId) else updated[songId] = artist
        _customArtistMap.value = updated
        prefs.saveCustomArtist(songId, artist)
    }

    // ── Orb settings ─────────────────────────────────────────────────────────
    // ── Top Bar Settings ──────────────────────────────────────────────────────
    private val _topBarSettings = MutableStateFlow(prefs.loadTopBarSettings())
    val topBarSettings: StateFlow<com.musicplayer.data.TopBarSettings> = _topBarSettings.asStateFlow()

    fun updateTopBarSettings(t: com.musicplayer.data.TopBarSettings) {
        AppLogger.d("Настройки", "Обновлены настройки верхней панели")
        _topBarSettings.value = t
        prefs.saveTopBarSettings(t)
    }

    // ── EQ state (saved / restored) ───────────────────────────────────────────
    private val _eqGains = MutableStateFlow(prefs.loadEqGains())
    val eqGains: StateFlow<List<Float>> = _eqGains.asStateFlow()

    private val _eqEnabled = MutableStateFlow(prefs.loadEqEnabled())
    val eqEnabled: StateFlow<Boolean> = _eqEnabled.asStateFlow()

    private val _eqPresetName = MutableStateFlow(prefs.loadEqPresetName())
    val eqPresetName: StateFlow<String> = _eqPresetName.asStateFlow()

    // Вывод звука: только СТЕРЕО. «Динамик»/«Трубка» убраны — смена режима
    // вывода на части прошивок ломала звук и не меняла реальный аудиотракт.
    private val _audioOutput = MutableStateFlow(prefs.loadAudioOutput())
    val audioOutput: StateFlow<String> = _audioOutput.asStateFlow()

    // ── Pre-Amp gain (-12..+12 dB, applied as volume multiplier) ─────────────
    private val _preampGain = MutableStateFlow(prefs.loadPreAmpGain())
    val preampGain: StateFlow<Float> = _preampGain.asStateFlow()

    // ── L/R Balance (-1 = full left, 0 = center, +1 = full right) ────────────
    private val _audioBalance = MutableStateFlow(prefs.loadAudioBalance())
    val audioBalance: StateFlow<Float> = _audioBalance.asStateFlow()

    /** Equalizer Android effect (null, когда EQ выключен — объект НЕ существует).
     *  3D-эффект (android.media.audiofx.Virtualizer) ПОЛНОСТЬЮ УДАЛЁН: на планшете
     *  (Xiaomi + Dolby Atmos) он перехватывал управление громкостью — музыка играла
     *  громко даже при выключенном звуке устройства и «менялась» на низкой
     *  громкости. Пользователь экспериментально подтвердил: без 3D-переключателя
     *  громкость чётко следует системной.
     *
     *  ПРИНЦИП «ЧИСТОЙ ЦЕПИ» (полное отделение звука от эффектов): объект EQ
     *  создаётся ТОЛЬКО когда пользователь включил эквалайзер. Раньше даже с
     *  выключенным EQ объект создавался (enabled=false) на каждой сессии —
     *  и часть прошивок продолжала прогонять звук через свой обработчик,
     *  из-за чего звук «менялся» то сам, то после переходов. Теперь при
     *  выключенном EQ в цепи вообще нет эффектов приложения: звук идёт
     *  MediaPlayer → системный STREAM_MUSIC, громкость — только системная. */
    private var androidEqualizer: android.media.audiofx.Equalizer? = null
    /** Сессия, к которой привязан эквалайзер. Все плееры (мастер и переходный)
     *  работают в одной сессии — эффект не пересоздаётся посреди кроссфейда
     *  и действует на оба трека одновременно. */
    private var eqSessionId: Int = -1
    /**
     * Эквалайзер, подготовленный ЗАРАНЕЕ под сессию СЛЕДУЮЩЕГО (переходного) плеера
     * кроссфейда. Создаётся в тихий момент (при prepareNext) и поднимается уже
     * ПОСЛЕ конца кроссфейда: создание/освобождение AudioEffect посреди активного
     * микса на части прошивок (Xiaomi/Redmi) звучит как искажение звука после
     * перехода, которое лечится только выключением-включением воспроизведения.
     */
    private var pendingEqualizer: android.media.audiofx.Equalizer? = null
    private var pendingEqSessionId: Int = -1

    fun updateEqGains(gains: List<Float>) {
        // Непрерывный драг рычажков: пишем в журнал не чаще раза в 400 мс на ключ.
        AppLogger.debugThrottled("eq-gains", 400L, "Эквалайзер") {
            "Полосы (dB): " + gains.joinToString(" ") { "%.1f".format(it) }
        }
        _eqGains.value = gains
        prefs.saveEqGains(gains)
        applyEqToPlayer()
    }

    fun setEqEnabled(enabled: Boolean) {
        _eqEnabled.value = enabled
        prefs.saveEqEnabled(enabled)
        if (enabled) {
            // Включили: прикрепляем эффект к ТЕКУЩЕЙ сессии (если плеер уже играет).
            val sid = try { mediaPlayer?.audioSessionId } catch (_: Exception) { -1 }
            if (sid != null && sid > 0) {
                attachEqualizerToSession(sid)
            } else {
                AppLogger.d("Эффекты", "EQ включён: плеер не играет — эффект будет прикреплён при старте следующего трека")
            }
        } else {
            // ВЫключили: эффект освобождается ПОЛНОСТЬЮ, а не просто disabled.
            // Почему это важно: объект Equalizer, висящий в цепи даже выключенным,
            // заставляет часть прошивок (Xiaomi + Dolby Atmos) держать обработку
            // включённой — громкость «не совсем» следует системной. Полное
            // освобождение оставляет в аудио-цепи ТОЛЬКО MediaPlayer → STREAM_MUSIC:
            // ровно то состояние, которое пользователь проверил как «громкость чёткая».
            try { androidEqualizer?.release() } catch (_: Exception) {}
            androidEqualizer = null
            eqSessionId = -1
            releasePendingEffects()
            AppLogger.event(
                "Эффекты",
                "EQ выключен: эффект-объект освобождён ПОЛНОСТЬЮ — в аудио-цепи не осталось " +
                    "эффектов приложения; " + deviceAudioSnapshot()
            )
        }
        AppLogger.event(
            "Эквалайзер",
            "Эквалайзер ${if (enabled) "включён" else "выключен"} (эффект EQ: ${if (enabled) "прикреплён к сессии $eqSessionId" else "объект не существует — цепь чистая"})"
        )
    }

    fun setEqPresetName(name: String) {
        AppLogger.event("Эквалайзер", "Пресет: $name")
        _eqPresetName.value = name
        prefs.saveEqPresetName(name)
    }

    fun setAudioOutput(output: String) {
        AppLogger.event("Эквалайзер", "Вывод звука: $output (доступен только стерео)")
        _audioOutput.value = output
        prefs.saveAudioOutput(output)
    }

    fun setPreAmpGain(gain: Float) {
        _preampGain.value = gain.coerceIn(-12f, 12f)
        prefs.savePreAmpGain(_preampGain.value)
        // Как в прошлой версии: preamp — МНОЖИТЕЛЬ громкости (кламп ≤ 1.0),
        // а не LoudnessEnhancer. Подробности — в комментарии у currentUserVolumePair.
        AppLogger.debugThrottled("eq-preamp", 500L, "Эквалайзер") {
            val factor = Math.pow(10.0, (_preampGain.value / 20.0).toDouble()).toFloat()
            val clamped = factor > 1f
            "Pre-Amp: %.1f дБ (множитель %.2f%s) — громкость переприменена"
                .format(_preampGain.value, factor, if (clamped) ", усиление ограничено 1.0" else "")
        }
        applyVolumeWithBalance()
    }

    fun setAudioBalance(balance: Float) {
        _audioBalance.value = balance.coerceIn(-1f, 1f)
        prefs.saveAudioBalance(_audioBalance.value)
        AppLogger.debugThrottled("eq-balance", 500L, "Эквалайзер") {
            val (l, r) = currentUserVolumePair()
            "Баланс Л/П: %+.2f → громкость L=%.3f R=%.3f (источник: MusicViewModel.currentUserVolumePair)"
                .format(_audioBalance.value, l, r)
        }
        applyVolumeWithBalance()
    }

    /** Apply current volume + preamp + balance to the player.
     *
     *  ПОЛНАЯ ПЕРЕДЕЛКА (звук больше не «скачет»): единственный писатель
     *  MediaPlayer.setVolume в приложении — DualPlayerEngine.applyVolume.
     *  Раньше здесь был ВТОРОЙ прямой вызов mediaPlayer?.setVolume — он
     *  соревновался с огибающей движка (фейд/кроссфейд/duck) и давал те самые
     *  «скакнуло и вернулось» / «осталось скачком»: два источника писали в один
     *  плеер несогласованные значения. Теперь громкость однажды сводится в пару
     *  L/R (слайдер × preamp × баланс) и передаётся движку — дальше её считает
     *  только движок, вместе со всеми своими множителями. */
    private fun applyVolumeWithBalance() {
        val (left, right) = currentUserVolumePair()
        dualEngine.setUserVolume(left, right)
        AppLogger.debugThrottled("volume-apply", 500L, "Громкость") {
            "Применена громкость: L=%.3f R=%.3f (слайдер %d%%, preamp %.1f дБ, баланс %+.2f) — " +
                "единый путь: MusicViewModel.applyVolumeWithBalance → DualPlayerEngine.setUserVolume"
                .format(left, right, (_volume.value * 100).toInt(), _preampGain.value, _audioBalance.value)
        }
    }

    /** Временный множитель громкости (0..1): затухание таймера сна, восстановление
     *  после аудиофокуса. ПОЛНАЯ ПЕРЕДЕЛКА: раньше множитель ставился НАПРЯМУЮ в
     *  mediaPlayer.setVolume В ОБХОД движка — второй писатель громкости перебивал
     *  огибающую (сон-фейд vs кроссфейд vs duck) и громкость «скакала» туда-обратно.
     *  Теперь множитель живёт в движке и входит в его единую формулу
     *  user × duck × fraction × огибающая. */
    private fun applyPlaybackVolume(fraction: Float) {
        dualEngine.setPlaybackFraction(fraction)
        AppLogger.debugThrottled("volume-direct", 500L, "Громкость") {
            "Временный множитель громкости: %.2f (таймер сна/аудиофокус) — применён через " +
                "DualPlayerEngine.setPlaybackFraction, окончательную громкость считает движок"
                .format(fraction)
        }
    }

    private fun applyEqToPlayer() {
        applyEqGainsTo(androidEqualizer)
    }

    /** Уровни полос применяются к любой паре эффектов: активной или готовящейся. */
    private fun applyEqGainsTo(eq: android.media.audiofx.Equalizer?) {
        if (eq == null) return
        val gains = _eqGains.value
        val numBands = eq.numberOfBands.toInt()
        gains.take(numBands).forEachIndexed { i, gain ->
            try {
                // Android EQ uses millibels (100 * dB)
                eq.setBandLevel(i.toShort(), (gain * 100).toInt().toShort())
            } catch (_: Exception) {}
        }
    }

    /** Краткий снимок системной громкости — прикладывается к записям о звуке,
     *  чтобы в логах было видно, ЧТО делало устройство в момент смены звучания
     *  (в том числе при подозрении на Dolby Atmos). */
    private fun deviceAudioSnapshot(): String {
        return try {
            val am = getApplication<Application>().getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val idx = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val mute = am.isStreamMute(AudioManager.STREAM_MUSIC)
            val musicActive = am.isMusicActive
            "устройство: STREAM_MUSIC $idx/$max${if (mute) " MUTE" else ""}, musicActive=$musicActive; " +
                "вывод: стерео; 3D-эффект удалён"
        } catch (_: Exception) {
            "устройство: состояние недоступно"
        }
    }

    /** Освобождает эквалайзер, подготовленный под отменённый/устаревший переход. */
    private fun releasePendingEffects() {
        val hadPending = pendingEqualizer != null || pendingEqSessionId != -1
        if (hadPending) {
            AppLogger.d("Эффекты", "Освобождаю подготовленный эквалайзер (сессия $pendingEqSessionId) — переход отменён/не актуален")
        }
        try { pendingEqualizer?.release() } catch (_: Exception) {}
        pendingEqualizer = null
        pendingEqSessionId = -1
    }

    /**
     * Готовит эквалайзер под сессию переходного плеера ЗАРАНЕЕ (вызывается из
     * DualPlayerEngine.onNextPrepared — задолго до кроссфейда). Активную сессию
     * не трогаем: исходящий трек продолжает играть со своими эффектами.
     */
    private fun prepareEffectsForSession(sessionId: Int) {
        if (sessionId <= 0) return
        // EQ выключен — готовить эффект нечего: цепь остаётся чистой (без AudioEffect).
        if (!_eqEnabled.value) {
            releasePendingEffects()
            AppLogger.d(
                "Эффекты",
                "EQ выключен — под сессию $sessionId эффект не готовится, аудио-цепь остаётся " +
                    "чистой (только MediaPlayer → STREAM_MUSIC)"
            )
            return
        }
        if (pendingEqSessionId == sessionId && pendingEqualizer != null) {
            try { pendingEqualizer?.enabled = _eqEnabled.value } catch (_: Exception) {}
            return
        }
        AppLogger.d(
            "Эффекты",
            "Готовлю эквалайзер заранее под сессию $sessionId " +
                "(EQ=${if (_eqEnabled.value) "вкл" else "выкл"}; 3D-эффект удалён — Virtualizer ломал системную громкость); " +
                deviceAudioSnapshot()
        )
        releasePendingEffects()
        try {
            pendingEqualizer = android.media.audiofx.Equalizer(0, sessionId).apply {
                enabled = _eqEnabled.value
            }
            applyEqGainsTo(pendingEqualizer)
        } catch (_: Exception) {
            pendingEqualizer = null
        }
        // Pre-Amp больше НЕ эффект: усиление живёт множителем громкости,
        // как в прошлой версии (см. currentUserVolumePair).
        pendingEqSessionId = sessionId
    }

    /**
     * Кроссфейд завершён: поднимаем заранее подготовленный эквалайзер и
     * освобождаем эквалайзер исходящей сессии. К этому моменту исходящий плеер уже
     * released — AudioEffect-объект меняется в тихой точке, без артефактов
     * в эффект-чейне (именно они давали «испорченный» звук после перехода).
     */
    private fun commitPreparedEffects() {
        val fromSession = eqSessionId
        val toSession = pendingEqSessionId
        try { androidEqualizer?.release() } catch (_: Exception) {}
        androidEqualizer = pendingEqualizer
        // EQ выключен → pendingEqualizer == null: подмена проходит «вхолостую»,
        // объекты не создаются — звук после кроссфейда идёт по чистой цепи.
        eqSessionId = if (toSession >= 0) toSession else -1
        pendingEqualizer = null
        pendingEqSessionId = -1
        // Переприменяем настройки: пока шёл кроссфейд, пользователь мог менять EQ.
        applyEqToPlayer()
        try { androidEqualizer?.enabled = _eqEnabled.value } catch (_: Exception) {}
        // ВАЖНО ДЛЯ РАЗБОРА «изменившегося звука после перехода»: эта запись
        // фиксирует смену сессии/состояния эффектов и громкость устройства
        // сразу после кроссфейда.
        AppLogger.event(
            "Эффекты",
            "Кроссфейд завершён: подмена эквалайзера в тихой точке " +
                "(сессия $fromSession → $toSession, EQ=${if (_eqEnabled.value) "вкл" else "выкл, объект не существует — цепь чистая"}); " +
                deviceAudioSnapshot() + " — если звучание изменилось, сопоставьте с этой записью"
        )
    }

    private fun attachEqualizerToSession(sessionId: Int) {
        // ПРИНЦИП «ЧИСТОЙ ЦЕПИ»: с выключенным эквалайзером объект НЕ создаётся
        // вовсе. Раньше здесь всегда создавался Equalizer (enabled=false) — объект
        // в цепи заставлял часть прошивок (Xiaomi + Dolby Atmos) держать свою
        // обработку активной, и звук «менялся» то на низких громкостях, то после
        // переходов. Теперь при выключенном EQ просто следим, чтобы в цепи не
        // осталось старых эффектов, и выходим.
        if (!_eqEnabled.value) {
            releasePendingEffects()
            if (androidEqualizer != null) {
                try { androidEqualizer?.release() } catch (_: Exception) {}
                androidEqualizer = null
                eqSessionId = -1
                AppLogger.d("Эффекты", "EQ выключен: остатки эффектов прошлой сессии освобождены, цепь чистая (сессия $sessionId)")
            } else {
                AppLogger.d("Эффекты", "EQ выключен — эффект не создаётся, аудио-цепь чистая (сессия $sessionId)")
            }
            return
        }

        // Эквалайзер уже висит на этой сессии — просто переприменяем уровни:
        // пересоздание посреди кроссфейда звучало бы как «сброс на базовые настройки».
        if (androidEqualizer != null && eqSessionId == sessionId) {
            AppLogger.d("Эффекты", "Сессия $sessionId та же — переприменены уровни EQ, новые объекты не создаются")
            applyEqToPlayer()
            try { androidEqualizer?.enabled = _eqEnabled.value } catch (_: Exception) {}
            releasePendingEffects()
            return
        }

        // Release old instances (плюс «подготовленные», если запланированный переход был отменён)
        val oldSession = eqSessionId
        releasePendingEffects()
        androidEqualizer?.release()
        androidEqualizer = null

        try {
            androidEqualizer = android.media.audiofx.Equalizer(0, sessionId).apply {
                enabled = _eqEnabled.value
            }
            applyEqToPlayer()
        } catch (_: Exception) {}

        eqSessionId = sessionId
        // Подробная запись состояния цепи: пользователь разбирается, почему после
        // перехода «меняется звук» — теперь прикрепление эквалайзера и громкость
        // устройства видны в логах.
        AppLogger.event(
            "Эффекты",
            "Эквалайзер прикреплён к сессии $sessionId (была $oldSession): " +
                "EQ=${if (_eqEnabled.value) "вкл" else "выкл"}, " +
                "полосы=" + _eqGains.value.joinToString(" ") { "%.1f".format(it) } + "; " +
                deviceAudioSnapshot()
        )
    }

    private val _bridgeQueueUris = MutableStateFlow<List<String>>(emptyList())
    val bridgeQueueUris: StateFlow<List<String>> = _bridgeQueueUris.asStateFlow()
    private var bridgeLastBatchSummary: String = ""

    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null
    private var musicService: MusicService? = null

    // Поколение воспроизведения — растёт на каждой команде переключения трека.
    // Все асинхронные колбэки (onPrepared/onError) и фейды проверяют его, чтобы
    // отработать только для актуального плеера (защита от двойного звука).
    // @Volatile — фейды теперь читают его из фонового потока (Dispatchers.Default).
    @Volatile private var playbackGeneration = 0
    /** Активный фейд переключения (затухание старой / нарастание новой). */
    private var switchFadeJob: Job? = null
    /**
     * Трек, к которому УЖЕ началось, но ещё не завершилось переключение
     * (идёт фейд/готовится плеер). Очередь показывает его как якорь вместо
     * текущего трека — иначе новая песня на время анимации исчезала из
     * списка, а через секунду появлялась снова.
     */
    private var pendingQueueSongId: Long? = null

    // ── Transition Engine ────────────────────────────────────────────────────
    // Движок кроссфейда (два MediaPlayer) + контроллер расписания переходов.
    // Адаптировано из DualPlayerEngine / TransitionController (PixelPlay).
    // АВТОпереход — наложение двух плееров (кроссфейд) с длительностью ИЗ
    // НАСТРОЕК переходов — главная фишка приложения. Ручное переключение —
    // последовательный фейд огибающей (0.2–1.0 с, свой слайдер).
    private val dualEngine         = DualPlayerEngine(application)
    private val transitionCtrl     = TransitionController(dualEngine)

    private val _transitionSettings = MutableStateFlow(prefs.loadTransitionSettings())
    val transitionSettings: StateFlow<TransitionSettings> = _transitionSettings.asStateFlow()

    // ── Playback stats tracking ───────────────────────────────────────────────
    private var trackingStartMs: Long = 0L
    private var trackingSongId: Long  = -1L

    /** Суммарное время прослушивания по каждой песне (мс) — для строк
     *  «прослушано» на страницах альбомов/плейлистов. */
    private val _listenedBySong = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val listenedBySong: StateFlow<Map<Long, Long>> = _listenedBySong.asStateFlow()

    private fun refreshListenedStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _listenedBySong.value = statsRepository.listenedMsBySong()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            musicService = (service as MusicService.MusicBinder).getService().also { svc ->
                svc.onPlayPause = { togglePlayPause() }
                // Семантические команды из MediaSession (медиа-кнопки, шторка TG):
                // НЕ тогглы — «пауза» глушит только играющего, «плей» будит только спящего.
                svc.onPlayCommand  = { externalPlayCommand() }
                svc.onPauseCommand = { externalPauseCommand() }
                svc.onPrev      = { playPrevious() }
                svc.onNext      = { playNext() }
                svc.onStop      = { stopPlaybackFromBridge(clearSong = true) }
                svc.onSeekTo    = { seekTo(it) }
            }
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            musicService = null
        }
    }

    init {
        // Заранее готовим аудиоэффекты под сессию переходного плеера кроссфейда:
        // их создание/освобождение выносится из активного микса (см. комментарий
        // к prepareEffectsForSession — причина «испорченного» звука после перехода).
        dualEngine.onNextPrepared = { sessionId -> prepareEffectsForSession(sessionId) }

        // Launch service immediately so it's ready
        val intent = Intent(application, MusicService::class.java)
        application.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        application.startService(intent)

        refreshListenedStats()

        // Load songs in background — use fast file storage when available,
        // fall back to legacy SharedPreferences on first run (migration)
        viewModelScope.launch(Dispatchers.IO) {
            val loadTimer = AppLogger.beginTimer("Загрузка медиатеки")
            val saved: List<Song> = run {
                // Fast path: file-based JSON (10–20× faster than SharedPrefs for big libraries)
                val fromFile = SongsFileStorage.load(application)
                if (fromFile != null) {
                    fromFile
                } else {
                    // First run or old install — migrate from SharedPreferences
                    val legacy = prefs.loadSongs()
                    if (legacy.isNotEmpty()) {
                        // Persist to fast storage so next launch is instant
                        SongsFileStorage.save(application, legacy)
                    }
                    legacy
                }
            }

            _splashTotalCount.value = saved.size.coerceAtLeast(1)

            if (saved.isNotEmpty()) {
                // Load all songs at once — no per-chunk delay needed, IO thread is non-blocking
                _songs.value = saved
                _splashLoadedCount.value = saved.size
            }

            if (_songs.value.isNotEmpty()) {
                normalizeUserAlbums(_songs.value)
            }

            loadTimer.finish("Медиатека", "в библиотеке треков: ${_songs.value.size}")
            AppLogger.event("Медиатека", "Приложение готово")
            _splashLoadedCount.value = _splashTotalCount.value
            syncBridgeState()
            _isAppReady.value = true

            // Defer heavy work: let user interact with the app first
            kotlinx.coroutines.delay(3000L)
            prefetchLyricsForLibrary()
        }
    }

    // ── Song management ──────────────────────────────────────────────────────

    fun addSongFromUri(uri: Uri, autoPlay: Boolean = false, onComplete: ((Song?) -> Unit)? = null) {
        viewModelScope.launch {
            val resolveTimer = AppLogger.beginTimer("Определение музыки")
            val song = kotlinx.coroutines.withContext(Dispatchers.IO) {
                repository.getSongFromUri(getApplication(), uri)
            }
            resolveTimer.finish("Определение музыки", song?.let { "трек: ${it.title}" } ?: "трек не распознан")

            var targetSong: Song? = null
            if (song != null) {
                val resolvedSong = _songs.value.firstOrNull { existing ->
                    existing.uri == uri || (song.id != 0L && existing.id == song.id)
                } ?: song
                targetSong = resolvedSong

                if (_songs.value.none { existing -> existing.uri == resolvedSong.uri || existing.id == resolvedSong.id }) {
                    val newList = _songs.value + resolvedSong
                    _songs.value = newList
                    debouncedSaveSongs(newList)
                    normalizeUserAlbums(newList)
                    syncBridgeState()
                }

                if (autoPlay) {
                    playSong(resolvedSong)
                }
            }

            onComplete?.invoke(targetSong)
        }
    }

    fun scanAndAddAllMusic(onComplete: (() -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val rescanTimer = AppLogger.beginTimer("Сканирование медиатеки")
            val found    = repository.scanAllMusic(30_000L)
            val existingUris = _songs.value.map { it.uri }.toSet()
            // Also track file names of existing file:// URIs to block MediaStore duplicates
            val existingFileNames = _songs.value
                .mapNotNull { song ->
                    song.uri.scheme?.let { scheme ->
                        if (scheme == "file") song.uri.lastPathSegment else null
                    }
                }.toSet()
            val newSongs = found.filter { s ->
                s.uri !in existingUris &&
                s.uri.lastPathSegment !in existingFileNames
            }.map { s ->
                // Strip albumArtUri for songs from the MusicPlayer download folder
                if (s.folderPath?.contains("MusicPlayer") == true) s.copy(albumArtUri = null)
                else s
            }
            // Refresh album ordering for tracks already present in pre-track-number caches,
            // retaining their custom titles, covers and hidden state.
            val scannedByUri = found.associateBy { it.uri }
            val refreshedSongs = _songs.value.map { existing ->
                scannedByUri[existing.uri]?.let { scanned ->
                    existing.copy(trackNumber = scanned.trackNumber)
                } ?: existing
            }
            val newList = (refreshedSongs + newSongs).sortedBy { it.title }
            _songs.value = newList
            rescanTimer.finish("Медиатека", "новых треков: ${newSongs.size}, всего: ${newList.size}")
            debouncedSaveSongs(newList)
            normalizeUserAlbums(newList)
            syncBridgeState()
            onComplete?.invoke()
        }
    }

    /**
     * Adds a song downloaded from online search to the local library.
     * Avoids duplicates by checking the URI.
     */
    fun addDownloadedSong(song: Song) {
        if (_songs.value.any { it.uri == song.uri }) {
            AppLogger.d("Медиатека", "Скачанный трек уже в библиотеке: ${song.title}")
            return
        }
        AppLogger.event("Медиатека", "Добавлен скачанный трек: ${song.title}")
        val newList = (_songs.value + song).sortedBy { it.title }
        _songs.value = newList
        debouncedSaveSongs(newList)
        normalizeUserAlbums(newList)
        syncBridgeState()
        // Warm palette cache for the new song
        warmPaletteCache(listOf(song))
    }

    fun removeSong(song: Song) {
        AppLogger.event("Медиатека", "Удалён трек: ${song.title}")
        val newList = _songs.value.toMutableList()
        val idx     = newList.indexOf(song)
        newList.remove(song)
        _songs.value = newList
        debouncedSaveSongs(newList)
        normalizeUserAlbums(newList)

        if (_currentSong.value?.id == song.id) {
            stopPlayback()
            _currentSong.value  = null
            _currentIndex.value = -1
        } else if (_currentIndex.value > idx) {
            _currentIndex.value = _currentIndex.value - 1
        }
        syncBridgeState()
    }

    fun searchLibrary(query: String, limit: Int = 8): List<Song> {
        val needle = query.trim().lowercase()
        if (needle.isBlank()) return emptyList()

        return _songs.value.mapNotNull { song ->
            val title = song.title.lowercase()
            val artist = song.artist.lowercase()
            val album = song.album.lowercase()
            val combined = "$title $artist $album"
            val score = when {
                title == needle -> 320
                "$artist - $title" == needle -> 300
                title.startsWith(needle) -> 260
                artist.startsWith(needle) -> 220
                title.contains(needle) -> 180
                artist.contains(needle) -> 160
                album.contains(needle) -> 120
                combined.contains(needle) -> 90
                else -> 0
            }
            if (score > 0) song to score else null
        }
            .sortedWith(compareByDescending<Pair<Song, Int>> { it.second }.thenBy { it.first.title.lowercase() })
            .take(limit)
            .map { it.first }
    }

    fun playByQuery(query: String): Song? {
        val match = searchLibrary(query, limit = 1).firstOrNull() ?: run {
            AppLogger.d("Воспроизведение", "Запрос «$query» не нашёл трека в библиотеке")
            return null
        }
        AppLogger.event("Воспроизведение", "Запрос «$query» → трек «${match.title}»")
        playSong(match)
        return match
    }

    private fun setBridgeQueueFromSongs(songs: List<Song>) {
        AppLogger.debugThrottled("bridge-queue", 800L, "Очередь") {
            "Очередь установлена: ${songs.size} треков"
        }
        _bridgeQueueUris.value = songs
            .distinctBy { it.uri.toString() }
            .map { it.uri.toString() }
    }

    private fun resolveBridgeQueueSongs(): List<Song> {
        val uris = _bridgeQueueUris.value
        if (uris.isEmpty()) return emptyList()
        val songsByUri = _songs.value.associateBy { it.uri.toString() }
        return uris.mapNotNull { songsByUri[it] }
    }

    /**
     * Активный список воспроизведения.
     *
     * Если запущена явная очередь (плейлист / альбом / собранная очередь) — возвращается
     * именно она в своём порядке, иначе вся отсортированная библиотека.
     * ВСЕ навигационные пути (next / prev / shuffle / кроссфейд / свайп обложки / лист очереди)
     * обязаны использовать один и тот же список, чтобы shuffle и repeat не выпадали
     * из плейлиста в общую библиотеку.
     */
    private fun activePlaybackSongs(): List<Song> {
        val explicit = resolveBridgeQueueSongs()
        return if (explicit.isNotEmpty()) explicit else sortedVisibleSongs(getVisibleSongs())
    }

    private fun bridgeQueueRelative(step: Int): Song? {
        val current = _currentSong.value ?: return null
        val queue = resolveBridgeQueueSongs()
        if (queue.isEmpty()) return null
        val currentIdx = queue.indexOfFirst { it.uri == current.uri }
        if (currentIdx < 0) return null
        val targetIdx = currentIdx + step
        if (targetIdx !in queue.indices) return null
        return queue[targetIdx]
    }

    private fun clearBridgeQueue() {
        _bridgeQueueUris.value = emptyList()
        // Очередь сброшена — индексы shuffle, построенные по прежней очереди, больше невалидны
        resetShuffleState()
    }

    fun buildActiveQueueSnapshot(): List<Song> {
        return resolveBridgeQueueSongs().takeIf { it.isNotEmpty() } ?: getSortedSongs()
    }

    fun playFromActiveQueue(song: Song) {
        val preserveBridgeQueue = resolveBridgeQueueSongs().isNotEmpty()
        playSong(song, preserveBridgeQueue = preserveBridgeQueue)
    }

    data class PlayerQueue(val songs: List<Song>, val currentIndex: Int, val shuffled: Boolean)

    private val _queueRevision = MutableStateFlow(0)
    val queueRevision: StateFlow<Int> = _queueRevision.asStateFlow()

    private fun normalizeShuffleUpcoming(sorted: List<Song>, current: Song) {
        val valid = shuffleRemaining.filter { it in sorted.indices && sorted[it].id != current.id }
        shuffleRemaining = if (valid.isNotEmpty()) {
            valid.toMutableList()
        } else {
            sorted.indices.filter { sorted[it].id != current.id }.shuffled().toMutableList()
        }
    }

    fun playerQueue(): PlayerQueue {
        val current = _currentSong.value
        val sorted = activePlaybackSongs()
        if (_settings.value.shuffleEnabled && current != null && sorted.size > 1) {
            normalizeShuffleUpcoming(sorted, current)
            // Прошлые треки НЕ выбрасываем из списка: очередь показывает историю
            // (прослушанное помечается как played), затем текущий трек и будущие.
            // Раньше при переходе на следующую песню она исчезала из очереди, и
            // после возврата назад «Следующий» выкидывал на посторонний трек.
            // Пока переключение «в полёте», якорем служит ЦЕЛЕВОЙ трек — тогда он
            // не исчезает из списка на время анимации и не появляется повторно.
            val pendingSong = pendingQueueSongId?.let { pid -> sorted.firstOrNull { it.id == pid } }
            val anchor = pendingSong ?: current
            val historySongs = previousTrackHistory
                .mapNotNull { id -> sorted.firstOrNull { it.id == id } }
                .distinctBy { it.id }
                .filter { it.id != anchor.id }
            return PlayerQueue(
                historySongs + listOf(anchor) + shuffleRemaining.map { sorted[it] },
                historySongs.size,
                true
            )
        }
        val list = sorted
        // В явной очереди тот же принцип: посреди переключения якорь — целевой трек,
        // чтобы строка не мигала «пропала/вернулась».
        val anchorSong = pendingQueueSongId
            ?.let { pid -> list.firstOrNull { it.id == pid } }
            ?: current
        return PlayerQueue(list, list.indexOfFirst { it.uri == anchorSong?.uri }, false)
    }

    fun playQueueItem(index: Int) {
        val queue = playerQueue()
        val target = queue.songs.getOrNull(index) ?: return
        if (index == queue.currentIndex) {
            if (!_isPlaying.value) togglePlayPause()
            return
        }
        AppLogger.event("Очередь", "Тап по треку очереди: «${target.title}» (позиция $index)")
        clearRedoStack()
        if (queue.shuffled) {
            // Тот же индексный пространство, на котором построен playerQueue():
            // явная очередь (плейлист) или вся библиотека — но никогда не смешивать их.
            val sorted = activePlaybackSongs()
            val targetIndex = sorted.indexOfFirst { it.id == target.id }
            if (targetIndex < 0) return
            val position = shuffleRemaining.indexOf(targetIndex)
            if (position >= 0) {
                shuffleRemaining = shuffleRemaining.drop(position + 1).toMutableList()
            } else if (index < queue.currentIndex) {
                // Тап по прошлому треку: запоминаем, откуда ушли — «Следующий»
                // вернёт нас на прежний путь, а не бросит кубик заново.
                rememberRedoTarget()
            }
            _currentIndex.value = targetIndex
            startPlayback(target)
        } else {
            playFromActiveQueue(target)
        }
    }

    fun moveQueueItem(from: Int, to: Int) {
        if (from == to) return
        val queue = playerQueue()
        if (from !in queue.songs.indices || to !in queue.songs.indices) return
        AppLogger.event(
            "Очередь",
            "Порядок очереди изменён: $from → $to («${queue.songs.getOrNull(from)?.title ?: "?"}»)"
        )
        if (queue.shuffled) {
            // Двигать можно только будущие треки: история и текущий фиксированы.
            if (from <= queue.currentIndex || to <= queue.currentIndex) return
            val moved = shuffleRemaining.removeAt(from - queue.currentIndex - 1)
            shuffleRemaining.add(to - queue.currentIndex - 1, moved)
            _queueRevision.value += 1
            return
        }
        val reordered = queue.songs.toMutableList()
        reordered.add(to, reordered.removeAt(from))
        setBridgeQueueFromSongs(reordered)
    }

    fun moveQueueItemNext(index: Int) {
        val queue = playerQueue()
        if (index !in queue.songs.indices || index == queue.currentIndex) return
        AppLogger.event("Очередь", "Слушать следующим: «${queue.songs.getOrNull(index)?.title ?: "?"}»")
        if (queue.shuffled) {
            if (index <= queue.currentIndex) return
            val moved = shuffleRemaining.removeAt(index - queue.currentIndex - 1)
            shuffleRemaining.add(0, moved)
            _queueRevision.value += 1
            return
        }
        val reordered = queue.songs.toMutableList()
        val moved = reordered.removeAt(index)
        val currentPosition = reordered.indexOfFirst { it.uri == _currentSong.value?.uri }
        reordered.add(currentPosition + 1, moved)
        setBridgeQueueFromSongs(reordered)
    }

    fun removeQueueItem(index: Int) {
        val queue = playerQueue()
        if (queue.songs.size <= 1 || index !in queue.songs.indices) return
        AppLogger.event("Очередь", "Убран из очереди: «${queue.songs.getOrNull(index)?.title ?: "?"}»")
        if (queue.shuffled) {
            when {
                index == queue.currentIndex -> {
                    val removedId = queue.songs[index].id
                    playNext()
                    // Песню УДАЛИЛИ из очереди — playNext успел запомнить её как
                    // «предыдущую». Убираем её из истории и из будущих shuffle-треков,
                    // иначе удалённая песня оставалась висеть в списке очереди.
                    val historyIdx = previousTrackHistory.lastIndexOf(removedId)
                    if (historyIdx >= 0) previousTrackHistory.removeAt(historyIdx)
                    if (_settings.value.shuffleEnabled) {
                        val removedSortedIdx = activePlaybackSongs().indexOfFirst { it.id == removedId }
                        if (removedSortedIdx >= 0) shuffleRemaining.remove(removedSortedIdx)
                    }
                    _queueRevision.value += 1
                }
                index < queue.currentIndex -> {
                    // Удаление из истории прослушивания: прошлые треки больше
                    // не выбрасываются из очереди автоматически — только вручную.
                    val removedId = queue.songs[index].id
                    val historyIdx = previousTrackHistory.lastIndexOf(removedId)
                    if (historyIdx >= 0) previousTrackHistory.removeAt(historyIdx)
                    _queueRevision.value += 1
                }
                else -> {
                    shuffleRemaining.removeAt(index - queue.currentIndex - 1)
                    _queueRevision.value += 1
                }
            }
            return
        }
        val remaining = queue.songs.toMutableList()
        remaining.removeAt(index)
        setBridgeQueueFromSongs(remaining)
        if (index == queue.currentIndex) {
            playSong(remaining[index.coerceAtMost(remaining.lastIndex)], preserveBridgeQueue = true)
        }
    }

    fun playQueue(songs: List<Song>, startIndex: Int = 0) {
        val queue = songs.distinctBy { it.uri.toString() }
        if (queue.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, queue.lastIndex)
        // Новая очередь (плейлист/альбом): старое shuffle-состояние построено по
        // прежнему списку и невалидно — сбрасываем, чтобы shuffle работал внутри новой очереди
        resetShuffleState()
        setBridgeQueueFromSongs(queue)
        playSong(queue[safeIndex], preserveBridgeQueue = true)
    }

    fun playQueueFrom(song: Song, songs: List<Song>) {
        val queue = songs.distinctBy { it.uri.toString() }
        if (queue.isEmpty()) return
        val startIndex = queue.indexOfFirst { it.uri == song.uri }
            .takeIf { it >= 0 }
            ?: 0
        playQueue(queue, startIndex)
    }

    fun playAlbum(albumSongs: List<Song>, startSong: Song? = null) {
        if (startSong == null) {
            playQueue(albumSongs, 0)
            return
        }
        playQueueFrom(startSong, albumSongs)
    }

    fun resolveSongsByIds(songIds: Collection<Long>): List<Song> {
        if (songIds.isEmpty()) return emptyList()
        val songMap = _songs.value.associateBy { it.id }
        return songIds.mapNotNull(songMap::get)
    }

    fun resolveUserAlbumSongs(albumId: String): List<Song> {
        val album = _userAlbums.value.firstOrNull { it.id == albumId } ?: return emptyList()
        return resolveSongsByIds(album.songIds)
    }

    /**
     * Запуск плейлиста по id (для bridge-команд и HTTP API).
     * Очередь = ровно треки плейлиста, shuffle/repeat работают внутри неё.
     * @return true, если плейлист найден и запуск произошёл.
     */
    fun playPlaylistById(playlistId: String): Boolean {
        if (playlistId.isBlank()) return false
        val album = _userAlbums.value.firstOrNull { it.id == playlistId } ?: return false
        val songs = resolveSongsByIds(album.songIds)
        if (songs.isEmpty()) return false
        playQueue(songs, 0)
        return true
    }

    fun createUserAlbum(
        name: String,
        songIds: Collection<Long> = emptyList(),
        coverSongId: Long? = null,
        customCoverUri: String? = null,
        motionCoverUri: String? = null,
        description: String = "",
        isPinned: Boolean = false
    ): UserAlbum? {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return null
        val validSongIds = normalizeSongIds(songIds)
        val resolvedCoverSongId = resolveAlbumCover(validSongIds, coverSongId)
        val normalizedCustomCoverUri = normalizeOptionalUri(customCoverUri)
        val normalizedMotionCoverUri: String? = null
        persistReadableUri(normalizedCustomCoverUri)
        persistReadableUri(normalizedMotionCoverUri)
        val now = System.currentTimeMillis()
        val album = UserAlbum(
            id = UUID.randomUUID().toString(),
            name = trimmedName,
            songIds = validSongIds,
            coverSongId = resolvedCoverSongId,
            customCoverUri = normalizedCustomCoverUri,
            motionCoverUri = normalizedMotionCoverUri,
            description = description.trim(),
            isPinned = isPinned,
            updatedAt = now,
            createdAt = now
        )
        val updated = (_userAlbums.value + album).sortedBy { it.name.lowercase() }
        persistUserAlbums(updated)
        AppLogger.event("Плейлисты", "Создан плейлист «${album.name}» (треков: ${validSongIds.size})")
        return album
    }

    fun renameUserAlbum(albumId: String, name: String) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return
        val now = System.currentTimeMillis()
        val updated = _userAlbums.value.map { album ->
            if (album.id == albumId) album.copy(name = trimmedName, updatedAt = now) else album
        }
        persistUserAlbums(updated)
        AppLogger.event("Плейлисты", "Плейлист переименован в «$trimmedName»")
    }

    fun deleteUserAlbum(albumId: String) {
        val removed = _userAlbums.value.firstOrNull { it.id == albumId }
        persistUserAlbums(_userAlbums.value.filterNot { it.id == albumId })
        if (removed != null) AppLogger.event("Плейлисты", "Удалён плейлист «${removed.name}»")
    }

    fun replaceUserAlbumSongs(albumId: String, songIds: Collection<Long>, coverSongId: Long? = null) {
        val normalizedSongIds = normalizeSongIds(songIds)
        val now = System.currentTimeMillis()
        val updated = _userAlbums.value.map { album ->
            if (album.id != albumId) return@map album
            album.copy(
                songIds = normalizedSongIds,
                coverSongId = resolveAlbumCover(normalizedSongIds, coverSongId ?: album.coverSongId),
                updatedAt = now
            )
        }
        persistUserAlbums(updated)
    }

    fun addSongsToUserAlbum(albumId: String, songIds: Collection<Long>) {
        if (songIds.isEmpty()) return
        val now = System.currentTimeMillis()
        val updated = _userAlbums.value.map { album ->
            if (album.id != albumId) return@map album
            val mergedSongIds = normalizeSongIds(album.songIds + songIds)
            album.copy(
                songIds = mergedSongIds,
                coverSongId = resolveAlbumCover(mergedSongIds, album.coverSongId),
                updatedAt = now
            )
        }
        persistUserAlbums(updated)
        AppLogger.event("Плейлисты", "В «${albumNameById(albumId)}» добавлено треков: ${songIds.size}")
    }

    /**
     * Добавляет выбранные песни сразу в несколько плейлистов за один проход:
     * режим выделения в медиатеке → «Добавить в плейлисты» → отметить плейлисты
     * → «Сохранить». Дубликаты в плейлисте не создаются (normalizeSongIds),
     * обложка плейлиста обновляется, если её ещё не было. Одна запись в prefs.
     */
    fun addSongsToUserAlbums(albumIds: Collection<String>, songIds: Collection<Long>) {
        if (songIds.isEmpty() || albumIds.isEmpty()) return
        val wanted = albumIds.toSet()
        val now = System.currentTimeMillis()
        val updated = _userAlbums.value.map { album ->
            if (album.id !in wanted) return@map album
            val mergedSongIds = normalizeSongIds(album.songIds + songIds)
            album.copy(
                songIds = mergedSongIds,
                coverSongId = resolveAlbumCover(mergedSongIds, album.coverSongId),
                updatedAt = now
            )
        }
        persistUserAlbums(updated)
        AppLogger.event("Плейлисты", "Добавлено треков: ${songIds.size} в плейлисты (${wanted.size} шт.)")
    }

    fun removeSongsFromUserAlbum(albumId: String, songIds: Collection<Long>) {
        if (songIds.isEmpty()) return
        val removedIds = songIds.toSet()
        val now = System.currentTimeMillis()
        val updated = _userAlbums.value.map { album ->
            if (album.id != albumId) return@map album
            val remainingSongIds = album.songIds.filterNot { it in removedIds }
            album.copy(
                songIds = remainingSongIds,
                coverSongId = resolveAlbumCover(remainingSongIds, album.coverSongId),
                updatedAt = now
            )
        }
        persistUserAlbums(updated)
        AppLogger.event("Плейлисты", "Из «${albumNameById(albumId)}» убрано треков: ${songIds.size}")
    }

    fun setUserAlbumCover(albumId: String, songId: Long?) {
        val now = System.currentTimeMillis()
        val updated = _userAlbums.value.map { album ->
            if (album.id != albumId) return@map album
            album.copy(
                coverSongId = resolveAlbumCover(album.songIds, songId),
                updatedAt = now
            )
        }
        persistUserAlbums(updated)
    }

    fun updateUserAlbumDetails(
        albumId: String,
        name: String,
        description: String,
        songIds: Collection<Long>,
        coverSongId: Long? = null,
        customCoverUri: String? = null,
        motionCoverUri: String? = null,
        isPinned: Boolean = false
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return
        val normalizedSongIds = normalizeSongIds(songIds)
        val normalizedCustomCoverUri = normalizeOptionalUri(customCoverUri)
        val normalizedMotionCoverUri: String? = null
        persistReadableUri(normalizedCustomCoverUri)
        persistReadableUri(normalizedMotionCoverUri)
        val now = System.currentTimeMillis()
        val updated = _userAlbums.value.map { album ->
            if (album.id != albumId) return@map album
            album.copy(
                name = trimmedName,
                description = description.trim(),
                songIds = normalizedSongIds,
                coverSongId = resolveAlbumCover(normalizedSongIds, coverSongId ?: album.coverSongId),
                customCoverUri = normalizedCustomCoverUri,
                motionCoverUri = normalizedMotionCoverUri,
                isPinned = isPinned,
                updatedAt = now
            )
        }
        persistUserAlbums(updated)
    }

    private fun rememberBridgeBatchSummary(summary: String) {
        bridgeLastBatchSummary = summary
    }

    fun importBridgeBatch(
        items: List<ExteraGramBridgeBatchItem>,
        mode: String = ExteraGramBridgeContract.TYPE_IMPORT_BATCH,
        onComplete: ((List<Song>) -> Unit)? = null,
    ) {
        AppLogger.event("Bridge", "Импорт пакета из ExteraGram: ${items.size} позиций, режим $mode")
        viewModelScope.launch {
            if (items.isEmpty()) {
                onComplete?.invoke(emptyList())
                return@launch
            }

            var library = _songs.value
            var changed = false
            val resolved = mutableListOf<Song>()

            items.forEach { item ->
                var targetSong: Song? = null
                val parsedUri = item.uri.takeIf { it.isNotBlank() }?.let { raw ->
                    runCatching { Uri.parse(raw) }.getOrNull()
                }

                if (parsedUri != null) {
                    val importedSong = kotlinx.coroutines.withContext(Dispatchers.IO) {
                        repository.getSongFromUri(getApplication(), parsedUri)
                    }
                    if (importedSong != null) {
                        val existing = library.firstOrNull { existingSong ->
                            existingSong.uri == parsedUri || (importedSong.id != 0L && existingSong.id == importedSong.id)
                        }
                        targetSong = existing ?: importedSong
                        if (existing == null) {
                            library = library + importedSong
                            changed = true
                        }
                    }
                }

                if (targetSong == null) {
                    val query = listOf(item.artist, item.title, item.query)
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                        .trim()
                    if (query.isNotBlank()) {
                        targetSong = searchLibrary(query, limit = 1).firstOrNull()
                    }
                }

                val resolvedSong = targetSong
                if (resolvedSong != null && resolved.none { it.uri == resolvedSong.uri }) {
                    resolved += resolvedSong
                }
            }

            if (changed) {
                _songs.value = library
                debouncedSaveSongs(library)
            }

            val unique = resolved.distinctBy { it.uri.toString() }
            if (unique.isNotEmpty()) {
                rememberBridgeBatchSummary("Telegram batch: ${unique.size} трек(ов)")
                when (mode) {
                    ExteraGramBridgeContract.TYPE_IMPORT_BATCH -> {
                        setBridgeQueueFromSongs(unique)
                    }

                    ExteraGramBridgeContract.TYPE_IMPORT_BATCH_AND_PLAY -> {
                        setBridgeQueueFromSongs(unique)
                        playSong(unique.first(), preserveBridgeQueue = true)
                    }

                    ExteraGramBridgeContract.TYPE_QUEUE_BATCH_APPEND -> {
                        val merged = (resolveBridgeQueueSongs() + unique)
                            .distinctBy { it.uri.toString() }
                        setBridgeQueueFromSongs(merged)
                        if (_currentSong.value == null) {
                            playSong(merged.first(), preserveBridgeQueue = true)
                        }
                    }
                }
            }

            syncBridgeState()
            onComplete?.invoke(unique)
        }
    }

    fun stopPlaybackFromBridge(clearSong: Boolean = true) {
        AppLogger.event("Воспроизведение", "Внешняя команда СТОП (bridge/HTTP), clearSong=$clearSong")
        clearRedoStack()
        stopPlayback()
        if (clearSong) {
            _currentSong.value = null
            _currentIndex.value = -1
            _duration.value = 0L
            clearBridgeQueue()
            // Музыки больше нет — убираем уведомление и гасим сессию, иначе
            // в шторке останется «мёртвая» карточка с нерабочими кнопками.
            musicService?.stopForegroundPlayback()
        }
        syncBridgeState()
    }

    // ── Playback ─────────────────────────────────────────────────────────────

    /** Returns the song list sorted according to current settings (mirrors HomeScreen logic). */
    private fun getSortedSongs(): List<Song> =
        _songs.value.sortedForOrder(
            _settings.value.sortOrder,
            titleKey  = { it.title.lowercase() },
            artistKey = { it.artist.lowercase() }
        )

    fun playSong(song: Song, preserveBridgeQueue: Boolean = false, animateSwitch: Boolean? = null) {
        AppLogger.event("Воспроизведение", "Запуск трека «${song.title}» (${if (preserveBridgeQueue) "внутри очереди" else "из библиотеки"})")
        clearRedoStack()
        if (!preserveBridgeQueue) {
            clearBridgeQueue()
        }
        val sorted = sortedVisibleSongs(getVisibleSongs())
        _currentIndex.value = sorted.indexOf(song).takeIf { it >= 0 } ?: -1
        startPlayback(song, animateSwitch = animateSwitch)
    }

    /**
     * Remembers tracks that were actually played so the Previous button is meaningful even
     * while shuffle is enabled. This is a back-stack, not a second randomizer.
     */
    private fun rememberPreviousTrack(nextSong: Song) {
        val current = _currentSong.value ?: return
        if (current.id == nextSong.id) return
        if (previousTrackHistory.lastOrNull() != current.id) {
            previousTrackHistory += current.id
        }
        if (previousTrackHistory.size > MAX_PREVIOUS_TRACKS) {
            previousTrackHistory.removeAt(0)
        }
    }

    /** Запоминаем трек, с которого ушли НАЗАД: «Следующий» вернёт нас по этому пути (redo). */
    private fun rememberRedoTarget() {
        val current = _currentSong.value ?: return
        if (redoTrackHistory.lastOrNull() == current.id) return
        redoTrackHistory += current.id
        if (redoTrackHistory.size > MAX_PREVIOUS_TRACKS) {
            redoTrackHistory.removeAt(0)
        }
    }

    private fun clearRedoStack() {
        redoTrackHistory.clear()
    }

    /** Длительность затухания/нарастания при ПЛАВНОМ ручном переключении (мс). */
    private fun manualSwitchFadeMs(): Long =
        _settings.value.manualSwitchFadeMs
            .coerceIn(MANUAL_SWITCH_FADE_MIN_MS, MANUAL_SWITCH_FADE_MAX_MS)
            .toLong()

    private fun notificationArtUri(song: Song): Uri? =
        _customArtMap.value[song.id] ?: song.albumArtUri

    private fun pushNotificationState(forceMetadata: Boolean) {
        val song = _currentSong.value ?: return
        val player = mediaPlayer
        // Плеер мог быть ещё не подготовлен (prepareAsync) или уже освобождён —
        // currentPosition/duration на таком плеере кидают IllegalStateException.
        val positionMs = try {
            player?.currentPosition?.toLong()?.coerceAtLeast(0L)
        } catch (_: Exception) { null } ?: _currentPosition.value
        val durationMs = try {
            player?.duration?.toLong()?.coerceAtLeast(0L)
        } catch (_: Exception) { null } ?: _duration.value
        val isPlaying = _isPlaying.value
        val playbackSpeed = if (isPlaying) _playbackSpeed.value else 0f

        if (forceMetadata) {
            musicService?.updateNotification(
                title = song.title,
                artist = song.artist,
                albumArtUri = notificationArtUri(song),
                isPlaying = isPlaying,
                durationMs = durationMs,
                positionMs = positionMs,
                playbackSpeed = playbackSpeed
            )
        } else {
            musicService?.updatePlaybackState(
                positionMs = positionMs,
                durationMs = durationMs,
                isPlaying = isPlaying,
                playbackSpeed = playbackSpeed
            )
        }
    }

    private fun startPlayback(song: Song, rememberHistory: Boolean = true, animateSwitch: Boolean? = null) {
        AppLogger.event("Воспроизведение", "Переключение на «${song.title}» — ${song.artist}")
        if (rememberHistory) rememberPreviousTrack(song)
        // Переключение началось: целевой трек становится «якорем» очереди,
        // чтобы он не пропадал из списка до момента фактического старта.
        pendingQueueSongId = song.id
        flushStatsIfNeeded()  // record previous song before switching
        // Поколение воспроизведения: каждая новая команда переключения инвалидирует
        // «старые» колбэки (onPrepared/onError/фейды) — защита от гонок и двойного
        // звука при быстром листании треков.
        playbackGeneration += 1
        val gen = playbackGeneration
        switchFadeJob?.cancel()

        val animate = (animateSwitch ?: _settings.value.manualSwitchAnimation) &&
            _isPlaying.value && mediaPlayer != null
        if (animate) {
            // Плавный РУЧНОЙ переход, последовательно: старая песня быстро и линейно
            // затухает, затем останавливается, и только ПОСЛЕ этого стартует новая —
            // с таким же линейным нарастанием (длительность — из настроек, 0.2–1.0 с).
            // Никакого кроссфейда.
            transitionCtrl.cancelPendingTransition()
            switchFadeJob = viewModelScope.launch {
                if (!runLinearMasterFade(toZero = true, gen = gen, fadeMs = manualSwitchFadeMs())) return@launch
                stopPlayback()
                beginPlayback(song, gen, animateIn = true)
            }
        } else {
            // Резкая смена (как раньше): глушим текущий плеер, отменяем запланированный
            // переход и готовим новый. Порядок «сначала stop, потом cancel» сохранён:
            // notifyMasterReleased внутри stopPlayback обнуляет playerA в движке.
            stopPlayback()
            transitionCtrl.cancelPendingTransition()
            beginPlayback(song, gen, animateIn = false)
        }
    }

    /**
     * Линейный фейд огибающей мастера (ручное переключение и автопереход).
     * Двигает только masterEnvelope движка — пользовательская громкость, preamp
     * и duck остаются на месте. Возвращает false, если во время фейда пришла новая
     * команда переключения (поколение сменилось) — тогда фейд бросаем.
     */
    private suspend fun runLinearMasterFade(toZero: Boolean, gen: Int, fadeMs: Long): Boolean {
        // Начинаем от ФАКТИЧЕСКОЙ огибающей: если предыдущий плавный переход был
        // прерван на середине, фейд не будет делать скачок громкости.
        val from = dualEngine.currentMasterEnvelope()
        val target = if (toZero) 0f else 1f
        if (fadeMs <= 0L) {
            dualEngine.setMasterEnvelope(target)
            return gen == playbackGeneration
        }
        val start = SystemClock.uptimeMillis()
        // Огибающая двигается ВНЕ main thread (Dispatchers.Default) — как и
        // кроссфейд в DualPlayerEngine: микрозависания интерфейса (кадры по
        // 300–800 мс при смене трека) больше не «слипают» шаги громкости в
        // слышимые скачки. Поколение проверяем В НАЧАЛЕ шага: устаревший фейд
        // не успеет коснуться громкости нового плеера.
        withContext(Dispatchers.Default) {
            while (true) {
                if (gen != playbackGeneration) break
                val progress = ((SystemClock.uptimeMillis() - start).toFloat() / fadeMs)
                    .coerceIn(0f, 1f)
                val envelope = from + (target - from) * progress
                dualEngine.setMasterEnvelope(envelope)
                if (progress >= 1f) break
                delay(16)
            }
        }
        return gen == playbackGeneration
    }

    /**
     * Создаёт и ГОТОВИТ новый плеер асинхронно (prepareAsync). Синхронный prepare()
     * на главном потоке блокировал UI на 50–500 мс на каждом переключении — это и
     * был «мини-фриз» между песнями. Все обновления состояния происходят в onPrepared.
     */
    private fun beginPlayback(song: Song, gen: Int, animateIn: Boolean, fadeMs: Long = manualSwitchFadeMs(), startPositionMs: Long = 0L) {
        val player = MediaPlayer()
        val prepareTimer = AppLogger.beginTimer("Подготовка трека")
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            // Играем напрямую по исходному URI. Кусочное копирование в файловый кэш
            // (TrackPreloader) убрано: на слух оно меняло звучание трека на части
            // устройств, а выгода в скорости подготовки перекрывалась артефактами.
            player.setDataSource(getApplication(), song.uri)
        } catch (e: Exception) {
            AppLogger.e("Воспроизведение", "Не удалось открыть источник «${song.title}»", e)
            prepareTimer.cancel()
            e.printStackTrace()
            try { player.release() } catch (_: Exception) {}
            pendingQueueSongId = null   // трек не запустится — снимаем «якорь» очереди
            showPlaybackErrorToast(e)
            return
        }

        player.setOnPreparedListener { prepared ->
            // Пока готовился этот плеер, пришла новая команда (next/prev) — он уже
            // не актуален: молча освобождаем и не трогаем состояние.
            if (gen != playbackGeneration) {
                try { prepared.release() } catch (_: Exception) {}
                return@setOnPreparedListener
            }
            try {
                // Фокус запрашиваем до старта звука: если его уже забрал гс/навигатор,
                // система сразу даст LOSS и мы не начнём играть поверх чужого звука.
                requestAudioFocusIfNeeded()
                prepared.isLooping = (_settings.value.repeatMode == RepeatMode.ONE)
                prepared.setOnCompletionListener { onSongComplete() }
                if (animateIn) {
                    // Громкость ноль ДО start(): иначе был бы слышен щелчок на полном объёме.
                    prepared.setVolume(0f, 0f)
                }
                prepared.start()
                // Восстановление после «мёртвого» плеера: продолжаем с той же позиции.
                if (startPositionMs > 0L) {
                    try { prepared.seekTo(startPositionMs.toInt()) } catch (_: Exception) {}
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && _playbackSpeed.value != 1f) {
                    try {
                        prepared.playbackParams = PlaybackParams().apply { speed = _playbackSpeed.value }
                    } catch (_: Exception) {}
                }

                mediaPlayer        = prepared
                // Огибающая мастера: 0 для плавного нарастания, 1 для обычного старта
                // (предыдущий фейд мог оборваться на середине — сбрасываем «хвост»).
                dualEngine.setMasterEnvelope(if (animateIn) 0f else 1f)
                dualEngine.setMasterPlayer(prepared)
                dualEngine.setPlaybackSpeed(_playbackSpeed.value)
                if (animateIn) {
                    switchFadeJob = viewModelScope.launch {
                        if (runLinearMasterFade(toZero = false, gen = gen, fadeMs = fadeMs)) {
                            applyVolumeWithBalance()
                        }
                    }
                } else {
                    applyVolumeWithBalance()   // volume + preamp + L/R balance
                }
                _currentSong.value = song
                pendingQueueSongId = null   // переключение завершилось — якорь больше не нужен
                _isPlaying.value   = true
                _duration.value    = try {
                    prepared.duration.toLong().coerceAtLeast(0L)
                } catch (_: Exception) { song.duration }
                trackingStartMs    = System.currentTimeMillis()
                trackingSongId     = song.id
                startProgressTracking()
                loadLyricsForSong(song)
                pushNotificationState(forceMetadata = true)
                syncBridgeState()

                dualEngine.onPlayerSwapped = { newMaster ->
                    // Вызывается когда кроссфейд поменял плееры местами —
                    // обновляем ссылку на активный MediaPlayer и вешаем completion.
                    // ЭФФЕКТЫ здесь НЕ трогаем: пара для новой сессии подготовлена
                    // заранее (prepareEffectsForSession), а старая освобождается
                    // уже после конца кроссфейда (commitPreparedEffects) — иначе
                    // release() AudioEffect посреди активного микса искажал звук.
                    mediaPlayer = newMaster
                    try { newMaster.setOnCompletionListener { onSongComplete() } } catch (_: Exception) {}
                    try { newMaster.isLooping = (_settings.value.repeatMode == RepeatMode.ONE) } catch (_: Exception) {}
                    val swappedSession = try { newMaster.audioSessionId } catch (_: Exception) { -1 }
                    AppLogger.event(
                        "Эффекты",
                        "Мастер сменился после кроссфейда: активная сессия $swappedSession; " +
                            "EQ=${if (_eqEnabled.value) "вкл" else "выкл"}; 3D-эффект удалён; " +
                            deviceAudioSnapshot() + " — если звучание изменилось, сопоставьте с этой записью"
                    )
                }
                // Attach equalizer effects to the new MediaPlayer's audio session
                try { attachEqualizerToSession(prepared.audioSessionId) } catch (_: Exception) {}
                scheduleNextTransition(song)
                prepareTimer.finish("Плеер", "трек запущен: ${song.title}")
            } catch (e: Exception) {
                AppLogger.e("Воспроизведение", "Ошибка при запуске трека «${song.title}»", e)
                e.printStackTrace()
                showPlaybackErrorToast(e)
            }
        }
        player.setOnErrorListener { _, what, extra ->
            if (gen != playbackGeneration) return@setOnErrorListener true
            pendingQueueSongId = null   // трек не запустится — снимаем «якорь» очереди
            mediaPlayer = null
            _isPlaying.value = false
            stopProgressTracking()
            AppLogger.e("Воспроизведение", "Ошибка декодера MediaPlayer (what=$what, extra=$extra) на «${song.title}»")
            showPlaybackErrorToast(RuntimeException("ошибка декодера (what=$what, extra=$extra)"))
            true
        }
        mediaPlayer = player
        player.prepareAsync()
    }

    /** Ошибка запуска трека не должна проходить молча: трек «не включался». */
    private fun showPlaybackErrorToast(e: Exception) {
        val reason = if (e is SecurityException) {
            "нет доступа к файлу. Разреши «Музыка и аудио» в настройках приложения"
        } else {
            "${e.javaClass.simpleName}: ${e.message ?: "неизвестная ошибка"}"
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(
                getApplication(),
                "Не удалось включить трек: $reason",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Пользовательская громкость (preamp + баланс) — база для фейдов и duck.
     *
     *  ФОРМУЛА КАК В ПРОШЛОЙ ВЕРСИИ, по просьбе пользователя: линейный слайдер,
     *  preamp — множитель 10^(дБ/20), результат клампится в 0..1 и подаётся
     *  напрямую в MediaPlayer.setVolume. Никаких кубических кривых и никакого
     *  LoudnessEnhancer: всегда-включённый эффект на планшете (Xiaomi + Dolby
     *  Atmos) ломал громкость — она становилась одинаковой и громкой, игнорируя
     *  системную, вплоть до «играет при выключенном звуке планшета». */
    private fun currentUserVolumePair(): Pair<Float, Float> {
        val vol = _volume.value.coerceIn(0f, 1f)
        val preampFactor = Math.pow(10.0, (_preampGain.value / 20.0).toDouble()).toFloat()
        val effective = (vol * preampFactor).coerceIn(0f, 1f)
        val balance = _audioBalance.value
        val left = if (balance > 0) effective * (1f - balance) else effective
        val right = if (balance < 0) effective * (1f + balance) else effective
        return left to right
    }

    // ── Планирование кроссфейда ──────────────────────────────────────────────

    /** Планирует автопереход-кроссфейд к следующему треку (если включено). */
    private fun scheduleNextTransition(currentSong: Song) {
        // Расписание пересобирается — эффекты под прежний переходный плеер больше
        // не нужны (сам плеер будет создан заново). ИСКЛЮЧЕНИЕ: если кроссфейд
        // СЕЙЧАС идёт (перемотка посреди него), его подготовленный эквалайзер
        // нужен для подмены в тихой точке — не трогаем, иначе после фейда
        // эквалайзер останется на старой (уже мёртвой) сессии.
        if (!dualEngine.isTransitionRunning()) {
            releasePendingEffects()
        } else {
            AppLogger.d(
                "Эффекты",
                "Кроссфейд в процессе — подготовленный эквалайзер не трогаем (нужен для подмены после фейда)"
            )
        }
        val settings = _transitionSettings.value
        if (settings.mode == TransitionMode.NONE || _settings.value.repeatMode == RepeatMode.ONE) {
            // Повтор одного трека играется сам собой (isLooping) — переход «в самого себя»
            // дал бы эхо начала трека на протяжении всего фейда. При смене режима посреди
            // трека обязательно гасим уже запланированный переход.
            transitionCtrl.cancelPendingTransition()
            return
        }

        val nextSong = peekNextSong(currentSong) ?: return

        if (settings.durationMs <= 0) {
            // «Встык»: анимации нет — смена произойдёт по факту окончания трека
            // (onSongComplete → playNext).
            // Отдельное расписание не строим, чтобы не гонять его с onCompletion.
            transitionCtrl.cancelPendingTransition()
            return
        }

        // Поколение на момент планирования: если посреди перехода пришла ручная
        // смена (generation растёт), «поздние» колбэки кроссфейда глушим — иначе
        // завершение прерванного кроссфейда перепланировало бы переход к уже
        // неактуальному треку.
        val scheduledGen = playbackGeneration
        transitionCtrl.scheduleTransition(
            currentSong          = currentSong,
            nextSong             = nextSong,
            getPositionMs        = {
                try { mediaPlayer?.currentPosition?.toLong() ?: 0L } catch (_: Exception) { 0L }
            },
            getDurationMs        = {
                try { mediaPlayer?.duration?.toLong()?.coerceAtLeast(0L) ?: 0L } catch (_: Exception) { 0L }
            },
            settings             = settings,
            onTransitionComplete = {
                if (playbackGeneration == scheduledGen) finishEngineTransition(nextSong)
            },
            onSwapReady          = { swappedToSong ->
                if (playbackGeneration == scheduledGen) swapUiToSong(swappedToSong, recordHistory = true)
            }
        )
    }

    /** Финализация после кроссфейда (метаданные уже обновлены при onPlayerSwapped). */
    private fun finishEngineTransition(nextSong: Song) {
        // Смена эффектов на заранее подготовленную пару — в тихой точке после
        // release() исходящего плеера (см. комментарий в commitPreparedEffects).
        commitPreparedEffects()
        flushStatsIfNeeded()
        _duration.value = try {
            mediaPlayer?.duration?.toLong() ?: nextSong.duration
        } catch (_: Exception) {
            nextSong.duration
        }
        applyVolumeWithBalance()
        // Планируем следующий переход
        scheduleNextTransition(nextSong)
    }

    /**
     * Обновление UI в начале кроссфейда: название/обложка соответствуют уже играющему
     * треку. Вызывается планировщиком через onSwapReady в момент смены мастеров.
     */
    private fun swapUiToSong(swappedToSong: Song, recordHistory: Boolean) {
        // Сначала сбрасываем статистику ИСХОДЯЩЕГО трека: после смены
        // trackingSongId накопленное время прослушивания потерялось бы.
        flushStatsIfNeeded()
        if (recordHistory) {
            rememberPreviousTrack(swappedToSong)
        }
        _currentSong.value  = swappedToSong
        pendingQueueSongId  = null
        // Индекс и «съедание» shuffle-очереди считаем в активном списке
        // (плейлист, если он запущен, иначе библиотека) — иначе кроссфейд
        // рассинхронизирует shuffle с плейлистом.
        val list = activePlaybackSongs()
        val idx = list.indexOfFirst { it.id == swappedToSong.id }
        if (idx >= 0) {
            if (resolveBridgeQueueSongs().isEmpty()) {
                _currentIndex.value = idx
            }
            // Кроссфейд не проходит через playNext(), поэтому «съедаем» трек из
            // shuffle-очереди здесь. Иначе он оставался первым в очереди, и
            // кнопка «Следующий» запускала ту же самую песню заново.
            if (_settings.value.shuffleEnabled && shuffleRemaining.remove(idx)) {
                _queueRevision.value += 1
            }
        }
        trackingStartMs     = System.currentTimeMillis()
        trackingSongId      = swappedToSong.id
        _currentPosition.value = 0L
        _duration.value = try {
            mediaPlayer?.duration?.toLong() ?: swappedToSong.duration
        } catch (_: Exception) {
            swappedToSong.duration
        }
        _isPlaying.value = true
        startProgressTracking()
        loadLyricsForSong(swappedToSong)
        pushNotificationState(forceMetadata = true)
        syncBridgeState()
    }

    /** Следующий трек без запуска playback — для планирования кроссфейда. */
    private fun peekNextSong(currentSong: Song): Song? {
        // Работаем строго в активном списке (плейлист или библиотека),
        // чтобы кроссфейд не уводил воспроизведение за пределы плейлиста.
        val active = activePlaybackSongs()
        if (active.isEmpty()) return null

        if (_settings.value.shuffleEnabled) {
            if (active.size < 2) return currentSong
            // Используем ту же очередь, что и playNext()/playerQueue(): трек, к которому
            // готовится кроссфейд, и трек, который выберет кнопка «Следующий», совпадают.
            normalizeShuffleUpcoming(active, currentSong)
            return shuffleRemaining.firstOrNull()?.let { active.getOrNull(it) } ?: currentSong
        }

        val idx = active.indexOfFirst { it.id == currentSong.id }.takeIf { it >= 0 }
            ?: _currentIndex.value.coerceIn(0, (active.size - 1).coerceAtLeast(0))
        return when (_settings.value.repeatMode) {
            RepeatMode.ONE -> currentSong
            RepeatMode.ALL -> active.getOrNull((idx + 1) % active.size)
            RepeatMode.NONE -> active.getOrNull(idx + 1)
        }
    }

    private fun sortedVisibleSongs(visible: List<Song>): List<Song> {
        return visible.sortedForOrder(
            _settings.value.sortOrder,
            titleKey  = { it.displayTitle().lowercase() },
            artistKey = { it.displayArtist().lowercase() }
        )
    }

    /** Обновляет настройки кроссфейда (вызывается из EditTransitionScreen). */
    fun updateTransitionSettings(settings: TransitionSettings) {
        AppLogger.event(
            "Переходы",
            "Настройки переходов: режим ${settings.mode}, длительность ${settings.durationMs} мс, " +
                "кривая вх/вых ${settings.curveIn}/${settings.curveOut} — расписание пересобрано"
        )
        _transitionSettings.value = settings
        prefs.saveTransitionSettings(settings)
        // Переплановываем для текущего трека
        _currentSong.value?.let { scheduleNextTransition(it) }
    }

    /** Records elapsed time for the current song to the stats repository. */
    private fun flushStatsIfNeeded() {
        val songId = trackingSongId
        val start  = trackingStartMs
        if (songId < 0 || start <= 0L) return
        val elapsed = System.currentTimeMillis() - start
        val song    = _currentSong.value
        val maxDur  = song?.duration ?: Long.MAX_VALUE
        // Only record if listened at least 10 seconds
        val toRecord = elapsed.coerceAtMost(maxDur)
        if (toRecord >= 10_000L) {
            viewModelScope.launch(Dispatchers.IO) {
                statsRepository.recordPlayback(songId, toRecord)
                // Инкрементально обновляем карту «прослушано», чтобы строки
                // на страницах коллекций обновлялись без перечитывания файла.
                _listenedBySong.value = _listenedBySong.value.toMutableMap().apply {
                    merge(songId, toRecord, Long::plus)
                }
            }
        }
        trackingStartMs = 0L
        trackingSongId  = -1L
    }

    // ── Audio focus: гс в Telegram, навигатор, звонки ─────────────────────────
    //
    // Правила ровно как просил пользователь:
    //  • играли → гс начался → пауза; гс закончился → играем дальше;
    //  • уже стояли на паузе → гс ничего не меняет (музыка НЕ включается);
    //  • фокус забрал другой музыкальный плеер → останавливаемся без автопродолжения.
    private val audioManager by lazy {
        getApplication<Application>().getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    private var focusHeld = false
    /** Играли до временной потери фокуса — вернуть воспроизведение после него. */
    private var resumeOnFocusGain = false
    private var duckedByFocus = false
    /** Внешняя «пауза» пришла, когда мы уже молчали (гс в TG): её «плей» после
     *  гса один раз проглатываем — пользователь музыку сам не включал.
     *  TTL — если ожидаемый «плей» так и не пришёл, флаг устаревает. */
    private var swallowNextExternalPlay = false
    private var swallowNextExternalPlayAt = 0L

    /** Современный API фокуса (API 26+). */
    private val focusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                AppLogger.d("Аудиофокус", "LOSS_TRANSIENT: временный перехват фокуса")
                if (_isPlaying.value) {
                    resumeOnFocusGain = true
                    pausePlaybackInternal(abandonFocus = false)
                } else {
                    // И так молчали — после гса ничего не включаем.
                    resumeOnFocusGain = false
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                AppLogger.d("Аудиофокус", "LOSS_TRANSIENT_CAN_DUCK: приглушение громкости")
                // Короткий фон (звук уведомления): приглушаемся, не останавливаясь.
                // Только через движок: мастер и предзагруженный плеер там оба,
                // и двойного умножения громкости не будет.
                if (_isPlaying.value) {
                    duckedByFocus = true
                    dualEngine.setDuckFactor(DUCK_VOLUME)
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                AppLogger.d("Аудиофокус", "GAIN: фокус вернулся")
                if (duckedByFocus) {
                    duckedByFocus = false
                    if (_isPlaying.value) applyPlaybackVolume(1f)
                    dualEngine.setDuckFactor(1f)
                } else if (resumeOnFocusGain && !_isPlaying.value) {
                    // Возвращаем ТОЛЬКО то, что сами поставили на паузу из-за фокуса.
                    resumeOnFocusGain = false
                    resumePlaybackInternal()
                } else {
                    resumeOnFocusGain = false
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                AppLogger.d("Аудиофокус", "LOSS: фокус забран надолго (другой плеер)")
                // Фокус надолго забрал другой плеер — встаём без автопродолжения.
                resumeOnFocusGain = false
                if (_isPlaying.value) pausePlaybackInternal(abandonFocus = false)
                abandonAudioFocus()
            }
        }
    }

    private fun requestAudioFocusIfNeeded(): Boolean {
        if (focusHeld) return true
        // AudioFocusRequest — с API 26 (наш minSdk), немой requestAudioFocus(...) устарел.
        val result = runCatching {
            audioManager.requestAudioFocus(focusRequest)
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        focusHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        AppLogger.d("Аудиофокус", "Запрос фокуса: ${if (focusHeld) "выдан" else "отказ"}")
        return focusHeld
    }

    private fun abandonAudioFocus() {
        if (focusHeld) {
            runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
            focusHeld = false
            AppLogger.d("Аудиофокус", "Фокус отдан системе")
        }
        duckedByFocus = false
        resumeOnFocusGain = false
        dualEngine.setDuckFactor(1f)
    }

    /** Внутренняя пауза без тоггла. [abandonFocus] — отдавать ли фокус системе. */
    private fun pausePlaybackInternal(abandonFocus: Boolean) {
        val player = mediaPlayer
        AppLogger.d("Воспроизведение", "Пауза (abandonFocus=$abandonFocus)")
        flushStatsIfNeeded()
        dualEngine.pause()
        if (player != null) {
            try { if (player.isPlaying) player.pause() } catch (_: Exception) {}
        }
        // ВАЖНО: даже если mediaPlayer == null (гонка перехода/ошибка), состояние
        // «играет» обязано сброситься — иначе шторка оставалась с кнопкой «пауза»,
        // первое нажатие «плей» ничего не делало, и лишь второе запускало трек.
        _isPlaying.value = false
        stopProgressTracking()
        pushNotificationState(forceMetadata = true)
        syncBridgeState()
        if (abandonFocus) abandonAudioFocus()
    }

    /** Внутренний старт/возобновление без тоггла. */
    private fun resumePlaybackInternal() {
        val player = mediaPlayer
        // Проверка «живости»: обращение к освобождённому плееру кидает исключение.
        // Если плеер мёртв/отсутствует — пересоздаём воспроизведение текущего трека
        // с сохранением позиции. Это лечит и «испорченный» звук после сбоев
        // аудиоцепи: новый плеер поднимается с чистой цепочкой эффектов.
        if (player == null || !runCatching { player.isPlaying }.isSuccess) {
            val song = _currentSong.value
            if (song == null) {
                AppLogger.w("Воспроизведение", "Возобновление невозможно: трек не выбран")
                return
            }
            val resumeAtMs = _currentPosition.value
            AppLogger.w("Воспроизведение", "Плеер мёртв/отсутствует — перезапускаю «${song.title}» с ${resumeAtMs / 1000} с")
            playbackGeneration += 1
            stopPlayback()
            beginPlayback(song, playbackGeneration, animateIn = false, startPositionMs = resumeAtMs)
            return
        }
        AppLogger.d("Воспроизведение", "Возобновление воспроизведения")
        requestAudioFocusIfNeeded()
        dualEngine.resume()
        try { player.start() } catch (_: Exception) {}
        val song = _currentSong.value
        if (song != null) {
            trackingStartMs = System.currentTimeMillis()
            trackingSongId  = song.id
        }
        _isPlaying.value = true
        dualEngine.setDuckFactor(1f)
        applyPlaybackVolume(1f)
        startProgressTracking()
        pushNotificationState(forceMetadata = true)
        syncBridgeState()
    }

    fun togglePlayPause() {
        AppLogger.d("Воспроизведение", if (_isPlaying.value) "Пауза (кнопка)" else "Продолжить (кнопка)")
        if (_isPlaying.value) {
            pausePlaybackInternal(abandonFocus = true)
        } else {
            // Пользователь сам нажал играть — внешний «плей» больше не глотаем.
            swallowNextExternalPlay = false
            resumePlaybackInternal()
        }
    }

    /** Семантическое «ИГРАТЬ» извне (медиа-кнопки, шторка Telegram): не тоггл. */
    fun externalPlayCommand() {
        AppLogger.d("Воспроизведение", "Внешняя команда ИГРАТЬ (шторка/медиа-кнопка)")
        if (swallowNextExternalPlay) {
            swallowNextExternalPlay = false
            val fresh = SystemClock.uptimeMillis() - swallowNextExternalPlayAt <= SWALLOW_TTL_MS
            if (fresh) {
                // Нам посылали «паузу», когда мы уже молчали (гс в TG): его «плей» —
                // не команда пользователя, музыку самовольно не включаем.
                AppLogger.d("Воспроизведение", "Внешний «плей» проглочен: это автоответ после гс, не команда пользователя")
                return
            }
            // Флаг устарел (гс давно кончился, «плей» не пришёл) — считаем команду настоящей.
        }
        if (!_isPlaying.value) {
            resumePlaybackInternal()
        }
    }

    /** Семантическая «ПАУЗА» извне: глушим только если реально играем. */
    fun externalPauseCommand() {
        AppLogger.d("Воспроизведение", "Внешняя команда ПАУЗА (шторка/медиа-кнопка)")
        if (_isPlaying.value) {
            pausePlaybackInternal(abandonFocus = false)
        } else {
            // Уже молчали — значит «плей» после гса надо проглотить.
            swallowNextExternalPlay = true
            swallowNextExternalPlayAt = SystemClock.uptimeMillis()
            AppLogger.d("Воспроизведение", "Пауза пришла в тишине — следующий внешний «плей» будет проглочен")
        }
    }

    fun seekTo(position: Long) {
        val crossfadeInFlight = dualEngine.isTransitionRunning()
        AppLogger.d(
            "Воспроизведение",
            "Перемотка: ${position / 1000} с" +
                if (crossfadeInFlight) {
                    " (кроссфейд в процессе — НЕ прерываем: мгновенный release исходящего плеера " +
                        "посреди микса портит звук на Xiaomi; кроссфейд завершится сам)"
                } else {
                    ""
                }
        )
        // Перемотка отменяет только ЗАПЛАНИРОВАННЫЙ переход. Идущий кроссфейд не
        // убиваем: его отмена означала мгновенный release() исходящего плеера
        // посреди активного микса (порча эффект-чейна на Xiaomi — именно это
        // дало «изменившийся звук» в журнале 17.12) плюс потерю подготовленного
        // эквалайзера. Кроссфейд сам корректно завершится: освободит исходящий
        // плеер с передышкой, подменит эквалайзер и пересоберёт расписание.
        transitionCtrl.cancelScheduledTransitionOnly()
        // Перемотка посреди фейда переключения отменяет сам фейд: пользователь
        // решил остаться/разобраться на этом треке — громкость возвращаем сразу.
        if (switchFadeJob?.isActive == true) {
            switchFadeJob?.cancel()
            switchFadeJob = null
            dualEngine.setMasterEnvelope(1f)
        }
        // Плеер мог быть ещё не подготовлен (prepareAsync идёт) — seekTo на таком
        // плеере кидает IllegalStateException, глушим это молча.
        try { mediaPlayer?.seekTo(position.toInt()) } catch (_: Exception) {}
        _currentPosition.value = position
        // Фейд мог успеть снять completion у мастера (performOverlapTransition делает
        // это в момент старта) — возвращаем его, иначе трек после перемотки доиграет
        // до конца и не перейдёт к следующему.
        mediaPlayer?.let { mp ->
            try {
                mp.setOnCompletionListener { p -> if (mediaPlayer === p) onSongComplete() }
            } catch (_: Exception) {}
        }
        // Перепланируем переход с новой позиции
        _currentSong.value?.let { scheduleNextTransition(it) }
        pushNotificationState(forceMetadata = false)
        syncBridgeState(position)
    }

    fun setVolume(volume: Float) {
        _volume.value = volume.coerceIn(0f, 1f)
        prefs.saveVolume(_volume.value)
        AppLogger.eventThrottled("volume", 400L, "Громкость") {
            val (l, r) = currentUserVolumePair()
            "Громкость приложения: %d%% → L=%.3f R=%.3f, preamp %.1f дБ; %s " +
                "(метод: MusicViewModel.setVolume → currentUserVolumePair)"
                .format((_volume.value * 100).toInt(), l, r, _preampGain.value, deviceAudioSnapshot())
        }
        applyVolumeWithBalance()
    }

    fun setPlaybackSpeed(speed: Float) {
        _playbackSpeed.value = speed
        prefs.saveSpeed(speed)
        AppLogger.eventThrottled("speed", 400L, "Воспроизведение") {
            "Скорость воспроизведения: x%.2f".format(speed)
        }
        dualEngine.setPlaybackSpeed(speed)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            mediaPlayer?.let { player ->
                try {
                    player.playbackParams = PlaybackParams().apply { this.speed = speed }
                } catch (e: Exception) { e.printStackTrace() }
            }
        }
        pushNotificationState(forceMetadata = false)
    }

    // ── Lyrics ────────────────────────────────────────────────────────────────

    /**
     * Auto-search lyrics for a song. Called when song starts or user opens LyricsScreen.
     * Searches in order: memory cache → disk cache → local .lrc → LRCLIB API
     */
    fun loadLyricsForSong(song: Song) {
        lyricsSearchJob?.cancel()
        // Показываем Loading только если нет кэша (чтобы не мелькало)
        _lyricsState.value = LyricsState.Loading
        lyricsSearchJob = viewModelScope.launch {
            try {
                // getLyrics уже проверяет memory cache → disk cache → API
                // Если текст уже скачан в фоне — вернётся мгновенно
                val result = lyricsRepository.getLyrics(song)
                _lyricsState.value = if (result != null && result.isValid()) {
                    LyricsState.Found(result)
                } else {
                    LyricsState.NotFound
                }
            } catch (e: Exception) {
                AppLogger.e("Тексты", "Не удалось получить текст для «${song.title}»", e)
                _lyricsState.value = LyricsState.Error(e.message ?: "Ошибка поиска")
            }
        }
    }

    /**
     * Фоновая загрузка текстов для всей библиотеки.
     * Работает тихо, не влияет на текущее воспроизведение.
     * Запускается один раз при старте, пропускает уже скачанные.
     */
    fun prefetchLyricsForLibrary() {
        viewModelScope.launch(Dispatchers.IO) {
            val songs = _songs.value
            if (songs.isEmpty()) return@launch

            // Проверяем какие уже есть на диске
            val toFetch = songs.filter { song ->
                val cacheFile = java.io.File(
                    getApplication<android.app.Application>().filesDir,
                    "lyrics/${song.id}.json"
                )
                !cacheFile.exists()
            }

            if (toFetch.isEmpty()) {
                AppLogger.d("Тексты", "Все тексты уже в кэше — фоновая загрузка не нужна")
                return@launch
            }
            AppLogger.i("Тексты", "Фоновая загрузка текстов: ${toFetch.size} треков")

            // Грузим по одной с задержкой чтобы не нагружать сеть
            toFetch.forEach { song ->
                try {
                    val result = lyricsRepository.getLyrics(song)
                    if (result != null && result.isValid()) {
                        _prefetchedLyricIds.value = _prefetchedLyricIds.value + song.id
                        // Текст нашёлся в фоне для ТЕКУЩЕГО трека — показываем его
                        // сразу, без перезахода в карточку песни. Раньше он
                        // «подхватывался» только повторным открытием экрана.
                        if (_currentSong.value?.id == song.id &&
                            _lyricsState.value !is LyricsState.Found
                        ) {
                            _lyricsState.value = LyricsState.Found(result)
                            AppLogger.d("Тексты", "Текст текущего трека появился из фоновой загрузки")
                        }
                    }
                } catch (_: Exception) {}
                // Задержка между запросами — уважаем rate limit API
                kotlinx.coroutines.delay(600L)
            }
        }
    }

    /**
     * Force refresh lyrics from API (ignore all caches).
     */
    fun refreshLyrics() {
        val song = _currentSong.value ?: return
        lyricsSearchJob?.cancel()
        _lyricsState.value = LyricsState.Loading
        lyricsSearchJob = viewModelScope.launch {
            try {
                lyricsRepository.clearCache(song.id)
                val result = lyricsRepository.getLyrics(song, forceRefresh = true)
                _lyricsState.value = if (result != null && result.isValid()) {
                    LyricsState.Found(result)
                } else {
                    LyricsState.NotFound
                }
            } catch (e: Exception) {
                AppLogger.e("Тексты", "Не удалось обновить текст для «${song.title}»", e)
                _lyricsState.value = LyricsState.Error(e.message ?: "Ошибка поиска")
            }
        }
    }

    // ── Ручное редактирование текста (тайминги строк и слов) ─────────────────

    /** Есть ли у трека текст, отредактированный пользователем. */
    fun hasCustomLyrics(songId: Long): Boolean = lyricsRepository.hasCustomLyrics(songId)

    /** Точная позиция воспроизведения (для тап-синхронизации; _currentPosition обновляется реже). */
    fun getExactPositionMs(): Long {
        val exact = try { mediaPlayer?.currentPosition?.toLong() } catch (_: Exception) { null }
        return exact ?: _currentPosition.value
    }

    /**
     * Сохраняет отредактированный текст. Если это текущий трек — плеер сразу
     * показывает новый текст (с пословной анимацией, если у строк есть тайминги слов).
     */
    fun saveCustomLyrics(song: Song, lines: List<SyncedLine>, onDone: (Boolean) -> Unit = {}) {
        AppLogger.event("Тексты", "Сохранение ручной правки текста: «${song.title}» (${lines.size} строк)")
        viewModelScope.launch {
            val saved = try {
                lyricsRepository.saveCustomLyrics(song.id, lines)
            } catch (_: Exception) {
                null
            }
            if (saved != null && _currentSong.value?.id == song.id) {
                _lyricsState.value = LyricsState.Found(saved)
            }
            onDone(saved != null)
        }
    }

    /** Удаляет ручную правку и заново загружает текст из обычных источников. */
    fun resetCustomLyrics(song: Song) {
        AppLogger.event("Тексты", "Сброшена ручная правка текста: «${song.title}»")
        lyricsRepository.deleteCustomLyrics(song.id)
        if (_currentSong.value?.id == song.id) refreshLyrics()
    }

    // ── Favourites ────────────────────────────────────────────────────────────

    fun toggleFavourite(songId: Long) {
        val current = _favourites.value.toMutableSet()
        val songTitle = _songs.value.firstOrNull { it.id == songId }?.title ?: "#$songId"
        if (songId in current) {
            current.remove(songId)
            AppLogger.event("Избранное", "Убрано из избранного: $songTitle")
        } else {
            current.add(songId)
            AppLogger.event("Избранное", "Добавлено в избранное: $songTitle")
        }
        _favourites.value = current
        prefs.saveFavourites(current)
    }

    fun isFavourite(songId: Long) = songId in _favourites.value

    private fun normalizeSongIds(songIds: Collection<Long>): List<Long> {
        val validSongIds = _songs.value.asSequence().map { it.id }.toHashSet()
        return songIds
            .distinct()
            .filter { it in validSongIds }
    }

    private fun resolveAlbumCover(songIds: List<Long>, preferredCoverSongId: Long?): Long? {
        return preferredCoverSongId
            ?.takeIf { it in songIds }
            ?: songIds.firstOrNull()
    }

    private fun normalizeOptionalUri(uriString: String?): String? =
        uriString?.trim()?.takeIf { it.isNotBlank() }

    private fun persistReadableUri(uriString: String?) {
        val uri = uriString?.let(android.net.Uri::parse) ?: return
        try {
            getApplication<Application>().contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {}
    }

    private fun normalizeUserAlbums(library: List<Song>) {
        val validSongIds = library.asSequence().map { it.id }.toHashSet()
        val normalized = _userAlbums.value.map { album ->
            val normalizedSongIds = album.songIds
                .distinct()
                .filter { it in validSongIds }
            album.copy(
                songIds = normalizedSongIds,
                coverSongId = album.coverSongId?.takeIf { it in normalizedSongIds } ?: normalizedSongIds.firstOrNull(),
                motionCoverUri = null
            )
        }
        if (normalized != _userAlbums.value) {
            persistUserAlbums(normalized)
        }
    }

    /** Имя плейлиста по id — для понятных записей в журнале. */
    private fun albumNameById(albumId: String): String =
        _userAlbums.value.firstOrNull { it.id == albumId }?.name ?: albumId

    private fun persistUserAlbums(albums: List<UserAlbum>) {
        val normalized = albums
            .distinctBy { it.id }
            .map { album ->
                val normalizedSongIds = normalizeSongIds(album.songIds)
                val normalizedCustomCoverUri = normalizeOptionalUri(album.customCoverUri)
                val normalizedMotionCoverUri: String? = null
                persistReadableUri(normalizedCustomCoverUri)
                persistReadableUri(normalizedMotionCoverUri)
                album.copy(
                    name = album.name.trim().ifBlank { "Мой плейлист" },
                    description = album.description.trim(),
                    songIds = normalizedSongIds,
                    coverSongId = resolveAlbumCover(normalizedSongIds, album.coverSongId),
                    customCoverUri = normalizedCustomCoverUri,
                    motionCoverUri = normalizedMotionCoverUri,
                    updatedAt = album.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                )
            }
            .sortedWith(
                compareByDescending<UserAlbum> { it.isPinned }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.createdAt }
            )
        _userAlbums.value = normalized
        prefs.saveUserAlbums(normalized)
    }

    /** Returns the track that a cover swipe would reveal without mutating playback state. */
    fun playerNeighbour(forward: Boolean): Song? {
        val current = _currentSong.value ?: return null
        if (!forward && _currentPosition.value > 3000L) return null
        // Свайп обложки листает тот же активный список, что и кнопки next/prev:
        // плейлист, если он запущен, иначе библиотеку.
        val sorted = activePlaybackSongs()
        if (sorted.size < 2) return null
        val index = sorted.indexOfFirst { it.id == current.id }.takeIf { it >= 0 }
            ?: _currentIndex.value.coerceIn(0, sorted.lastIndex)
        if (_settings.value.shuffleEnabled && forward) {
            normalizeShuffleUpcoming(sorted, current)
            shuffleRemaining.firstOrNull()?.let { return sorted.getOrNull(it) }
        }
        val raw = if (forward) index + 1 else index - 1
        val target = when {
            raw in sorted.indices -> raw
            _settings.value.repeatMode == RepeatMode.ALL -> (raw + sorted.size) % sorted.size
            else -> return null
        }
        return sorted.getOrNull(target)
    }

    /**
     * Следующий трек. [manual] = false для автопродолжения по окончании трека:
     * тогда плавная ручная анимация НЕ применяется, смена идёт как обычно.
     */
    fun playNext(manual: Boolean = true) {
        AppLogger.event("Воспроизведение", "Следующий трек (${if (manual) "вручную" else "автоматически"})")
        // null = брать настройку manualSwitchAnimation; false = точно резко.
        val animateSwitch = if (manual) null else false
        // Если только что ушли назад по истории — «Следующий» сначала проходит ПРЯМО
        // по тому же пути (redo), а не бросает кубик заново. Иначе после «Назад»
        // следующей играла посторонняя песня, а не та, что была до отхода назад.
        if (manual && redoTrackHistory.isNotEmpty()) {
            val songsById = _songs.value.associateBy { it.id }
            while (redoTrackHistory.isNotEmpty()) {
                val redoId = redoTrackHistory.removeAt(redoTrackHistory.lastIndex)
                val redoSong = songsById[redoId]
                if (redoSong != null) {
                    val sorted = sortedVisibleSongs(getVisibleSongs())
                    _currentIndex.value = sorted.indexOfFirst { it.id == redoSong.id }
                        .takeIf { it >= 0 } ?: -1
                    startPlayback(redoSong, animateSwitch = animateSwitch)
                    return
                }
            }
        } else {
            clearRedoStack()
        }
        val queueActive = resolveBridgeQueueSongs().isNotEmpty()

        // Без shuffle: явная очередь (плейлист) листается по порядку — по кругу, доиграв до конца.
        if (!_settings.value.shuffleEnabled) bridgeQueueRelative(1)?.let { nextSong ->
            val sorted = getSortedSongs()
            _currentIndex.value = sorted.indexOf(nextSong).takeIf { it >= 0 } ?: _songs.value.indexOf(nextSong)
            playSong(nextSong, preserveBridgeQueue = true, animateSwitch = animateSwitch)
            return
        }

        // Явная очередь (плейлист) активна — навигация строго внутри неё,
        // и в shuffle, и в обычном режиме. Библиотека не подмешивается.
        if (queueActive) {
            val queue = resolveBridgeQueueSongs()
            if (queue.isEmpty()) return
            val currentIdx = queue.indexOfFirst { it.uri == _currentSong.value?.uri }
            val nextIdx = if (_settings.value.shuffleEnabled) {
                getNextShuffleIndex(currentIdx.coerceAtLeast(0), queue.size)
            } else {
                when {
                    currentIdx < 0 -> 0
                    currentIdx + 1 < queue.size -> currentIdx + 1
                    else -> 0 // конец плейлиста — идём по кругу (для repeat ALL и ручного next)
                }
            }
            val nextSong = queue[nextIdx]
            val libSorted = getSortedSongs()
            _currentIndex.value = libSorted.indexOf(nextSong).takeIf { it >= 0 } ?: _songs.value.indexOf(nextSong)
            startPlayback(nextSong, animateSwitch = animateSwitch)
            return
        }

        val visibleSongs = getVisibleSongs()
        val sorted = sortedVisibleSongs(visibleSongs)

        if (sorted.isEmpty()) return

        val nextIdx = if (_settings.value.shuffleEnabled) {
            val currentIdx = sorted.indexOfFirst { it.id == _currentSong.value?.id }
                .takeIf { it >= 0 }
                ?: _currentIndex.value
            getNextShuffleIndex(currentIdx, sorted.size)
        } else {
            (_currentIndex.value + 1) % sorted.size
        }

        _currentIndex.value = nextIdx
        startPlayback(sorted[nextIdx], animateSwitch = animateSwitch)
    }

    fun playPrevious() {
        AppLogger.event("Воспроизведение", "Предыдущий трек")
        // Самый ПЕРВЫЙ трек за запуск приложения: истории ещё нет — «Назад»
        // просто перематывает трек в начало, даже если прошла всего секунда.
        // Никаких перескоков на соседние треки (раньше уводило «вперёд»).
        if (previousTrackHistory.isEmpty() && redoTrackHistory.isEmpty()) {
            seekTo(0L)
            return
        }
        // Keep the familiar player behaviour: pressing Previous near the start goes back
        // through listening history; while a track is already playing, restart it first.
        if (_currentPosition.value > 3000L) {
            clearRedoStack()
            seekTo(0L)
            return
        }

        val songsById = _songs.value.associateBy { it.id }
        while (previousTrackHistory.isNotEmpty()) {
            val previousId = previousTrackHistory.removeAt(previousTrackHistory.lastIndex)
            val previousSong = songsById[previousId] ?: continue
            // Запоминаем, откуда ушли: «Следующий» вернёт нас по этому пути.
            rememberRedoTarget()
            val sorted = sortedVisibleSongs(getVisibleSongs())
            _currentIndex.value = sorted.indexOfFirst { it.id == previousSong.id }
                .takeIf { it >= 0 }
                ?: -1
            val preserveQueue = resolveBridgeQueueSongs().isNotEmpty()
            startPlayback(previousSong, rememberHistory = false)
            if (!preserveQueue) clearBridgeQueue()
            return
        }

        // No history yet (for example after app relaunch): use the deterministic previous
        // item in the active queue. Never generate a random track for the Previous button.
        clearRedoStack()
        if (!_settings.value.shuffleEnabled) bridgeQueueRelative(-1)?.let { previousSong ->
            val sorted = getSortedSongs()
            _currentIndex.value = sorted.indexOf(previousSong).takeIf { it >= 0 }
                ?: _songs.value.indexOf(previousSong)
            playSong(previousSong, preserveBridgeQueue = true)
            return
        }

        // В том числе при включённом shuffle предыдущий трек берётся из активного
        // списка (плейлиста, если он запущен), а не из всей библиотеки.
        val sorted = activePlaybackSongs()
        if (sorted.isEmpty()) return
        val currentIndex = sorted.indexOfFirst { it.id == _currentSong.value?.id }
            .takeIf { it >= 0 }
            ?: _currentIndex.value.coerceIn(0, sorted.lastIndex)
        // На ПЕРВОМ треке «Назад» всегда просто перематывает на начало —
        // никаких перескоков на последний/следующий трек.
        if (currentIndex <= 0) {
            seekTo(0L)
            return
        }
        val previousIndex = currentIndex - 1
        if (resolveBridgeQueueSongs().isEmpty()) {
            _currentIndex.value = previousIndex
        }
        startPlayback(sorted[previousIndex])
    }

    fun toggleShuffle() {
        val updated = _settings.value.copy(shuffleEnabled = !_settings.value.shuffleEnabled)
        _settings.value = updated
        prefs.saveSettings(updated)
        // Сбросить состояние shuffle при переключении
        if (updated.shuffleEnabled) {
            resetShuffleState()
        }
        AppLogger.event("Воспроизведение", "Shuffle ${if (updated.shuffleEnabled) "включён" else "выключен"}")
    }

    fun toggleRepeat() {
        val next = when (_settings.value.repeatMode) {
            RepeatMode.NONE -> RepeatMode.ALL
            RepeatMode.ALL  -> RepeatMode.ONE
            RepeatMode.ONE  -> RepeatMode.NONE
        }
        val updated = _settings.value.copy(repeatMode = next)
        _settings.value = updated
        prefs.saveSettings(updated)
        mediaPlayer?.isLooping = (next == RepeatMode.ONE)
        AppLogger.event("Воспроизведение", "Режим повтора: ${next.name}")
    }

    fun updateSettings(settings: PlayerSettings) {
        val old = _settings.value
        _settings.value = settings
        debouncedSaveSettings(settings)
        // Журнал: пишем, какие именно поля настроек изменились (без спама —
        // только реально изменившиеся), чтобы видеть каждое действие пользователя.
        val changes = mutableListOf<String>()
        if (old.theme != settings.theme)                     changes += "тема=${settings.theme.name}"
        if (old.interfaceStyle != settings.interfaceStyle)   changes += "стиль=${settings.interfaceStyle.name}"
        if (old.selectedFontId != settings.selectedFontId)   changes += "шрифт=${settings.selectedFontId}"
        if (old.customFontUri != settings.customFontUri)     changes += "свой шрифт=${settings.customFontUri.isNotBlank()}"
        if (old.sortOrder != settings.sortOrder)             changes += "сортировка=${settings.sortOrder.name}"
        if (old.useWavySeekBar != settings.useWavySeekBar)   changes += "волнистый ползунок=${settings.useWavySeekBar}"
        if (old.coloredPlayerButtons != settings.coloredPlayerButtons) changes += "кнопки в цвет трека=${settings.coloredPlayerButtons}"
        if (old.coloredQueuePanel != settings.coloredQueuePanel)       changes += "панель очереди в цвет трека=${settings.coloredQueuePanel}"
        if (old.shuffleEnabled != settings.shuffleEnabled)   changes += "перемешивание=${settings.shuffleEnabled}"
        if (old.repeatMode != settings.repeatMode)           changes += "повтор=${settings.repeatMode.name}"
        if (old.crossfadeDuration != settings.crossfadeDuration) changes += "кроссфейд=${settings.crossfadeDuration}мс"
        if (old.manualSwitchAnimation != settings.manualSwitchAnimation) changes += "плавное переключение=${settings.manualSwitchAnimation}"
        if (old.manualSwitchFadeMs != settings.manualSwitchFadeMs)       changes += "фейд переключения=${settings.manualSwitchFadeMs}мс"
        if (old.showHiddenTracks != settings.showHiddenTracks) changes += "скрытые треки=${settings.showHiddenTracks}"
        if (old.pauseOnHeadphoneDisconnect != settings.pauseOnHeadphoneDisconnect) changes += "пауза при отключении наушников=${settings.pauseOnHeadphoneDisconnect}"
        if (old.screenTransitionAnim != settings.screenTransitionAnim) changes += "анимация экранов №${settings.screenTransitionAnim}"
        if (old.tabSwitchAnim != settings.tabSwitchAnim)     changes += "анимация вкладок №${settings.tabSwitchAnim}"
        if (old.playerEnterAnim != settings.playerEnterAnim) changes += "анимация плеера №${settings.playerEnterAnim}"
        if (old.uiScale != settings.uiScale)                 changes += "масштаб UI=${settings.uiScale}"
        if (changes.isNotEmpty()) {
            AppLogger.event("Настройки", "Изменено: ${changes.joinToString("; ")}")
        }
    }

    // ── Internal ──────────────────────────────────────────────────────────────

    private fun onSongComplete() {
        // Трек мог доиграть ПОСРЕДИ последовательного перехода (фейд ещё идёт) —
        // в этом случае смену уже ведёт switchFadeJob, playNext() запускать нельзя.
        if (switchFadeJob?.isActive == true) return
        if (dualEngine.isTransitionRunning()) return
        flushStatsIfNeeded()
        AppLogger.d("Воспроизведение", "Трек доиграл до конца: ${_currentSong.value?.title ?: "?"}")
        when (_settings.value.repeatMode) {
            RepeatMode.ONE  -> { mediaPlayer?.seekTo(0); mediaPlayer?.start(); startProgressTracking() }
            RepeatMode.ALL  -> playNext(manual = false)
            RepeatMode.NONE -> {
                // При активной очереди (плейлисте) доигрывание останавливается на её последнем
                // треке, а не улетает играть дальше всю библиотеку.
                // В плейлисте с shuffle учитываем ещё и не догрызенную shuffle-очередь:
                // последовательный «следующий» мог уже закончиться, а случайный — нет.
                val queueActive = resolveBridgeQueueSongs().isNotEmpty()
                val hasMore = if (queueActive) {
                    bridgeQueueRelative(1) != null ||
                        (_settings.value.shuffleEnabled && shuffleRemaining.isNotEmpty())
                } else {
                    // Библиотека — прежняя логика остановки по индексу
                    _currentIndex.value < getVisibleSongs().size - 1
                }
                if (hasMore) {
                    playNext(manual = false)
                } else {
                    _isPlaying.value       = false
                    _currentPosition.value = 0
                    stopProgressTracking()
                    abandonAudioFocus()
                    pushNotificationState(forceMetadata = true)
                }
            }
        }
        syncBridgeState()
    }

    private fun startProgressTracking() {
        stopProgressTracking()
        progressJob = viewModelScope.launch {
            var lastBridgeSyncMs = 0L
            while (true) {
                // Плеер мог быть ещё не подготовлен (prepareAsync) или уже освобождён —
                // isPlaying/currentPosition на таком плеере кидают IllegalStateException.
                val player = mediaPlayer
                val playing = try { player?.isPlaying == true } catch (_: Exception) { false }
                if (player != null && playing) {
                    val current = try {
                        player.currentPosition.toLong()
                    } catch (_: Exception) { _currentPosition.value }
                    _currentPosition.value = current
                    val now = System.currentTimeMillis()
                    if (now - lastBridgeSyncMs >= 1000L) {
                        pushNotificationState(forceMetadata = false)
                        syncBridgeState(current)
                        lastBridgeSyncMs = now
                    }
                }
                delay(200)
            }
        }
    }

    private fun stopProgressTracking() { progressJob?.cancel(); progressJob = null }

    private fun stopPlayback() {
        AppLogger.debugThrottled("stop-playback", 300L, "Воспроизведение") {
            "Стоп воспроизведения: плеер освобождается (источник: MusicViewModel.stopPlayback)"
        }
        flushStatsIfNeeded()
        stopProgressTracking()           // ← сначала останавливаем корутину,
        val player = mediaPlayer         //   чтобы она не обратилась к уже
        mediaPlayer = null               //   освобождённому MediaPlayer
        _isPlaying.value = false
        _currentPosition.value = 0
        abandonAudioFocus()
        // Уведомляем DualEngine ПЕРЕД release(), пока объект ещё технически жив,
        // но ПОСЛЕ того как обнулили mediaPlayer — чтобы cancelNext() не пытался
        // вызывать setVolume() на уже мёртвом плеере в следующем startPlayback()
        dualEngine.notifyMasterReleased()
        player?.let {
            // Обнуляем слушатель ДО release() — предотвращает ложное срабатывание
            // onCompletion после освобождения плеера (был краш при удалении трека)
            try { it.setOnCompletionListener(null) } catch (_: Exception) {}
            try { if (it.isPlaying) it.stop() } catch (_: Exception) {}
            // release() — дорогая нативная операция (блокирует поток на сотни мс):
            // уводим ВНЕ main thread, чтобы переключение трека не давало кадры-
            // тормоза. Плеер уже остановлен и никем не используется.
            viewModelScope.launch(Dispatchers.Default) {
                try { it.release() } catch (_: Exception) {}
            }
        }
        _duration.value = 0L
        syncBridgeState()
    }

    private fun syncBridgeState(positionOverride: Long? = null) {
        val song = _currentSong.value
        ExteraGramBridgeStateStore.syncPlayback(
            context = getApplication(),
            title = song?.title.orEmpty(),
            artist = song?.artist.orEmpty(),
            album = song?.album.orEmpty(),
            isPlaying = _isPlaying.value,
            hasSong = song != null,
            durationMs = _duration.value,
            positionMs = positionOverride ?: _currentPosition.value,
            currentUri = song?.uri?.toString().orEmpty(),
            librarySize = _songs.value.size,
            bridgeQueueSize = resolveBridgeQueueSongs().size,
            lastBatchSummary = bridgeLastBatchSummary,
        )
    }

    // ── Sleep Timer ───────────────────────────────────────────────────────────
    private val _sleepTimerState = MutableStateFlow(SleepTimerState())
    val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

    private var sleepTimerJob: Job? = null

    fun startSleepTimer(
        hours: Int,
        minutes: Int,
        seconds: Int = 0,
        fadeOut: Boolean,
        stopAfterTrack: Boolean,
        action: SleepTimerAction
    ) {
        sleepTimerJob?.cancel()
        val totalSeconds = hours * 3600 + minutes * 60 + seconds
        if (totalSeconds <= 0 && !stopAfterTrack) return

        val timeText = "%d:%02d:%02d".format(hours, minutes, seconds)
        AppLogger.event(
            "Сон-таймер",
            "Запущен на $timeText — затухание: $fadeOut, после трека: $stopAfterTrack, " +
                "действие: ${if (action == SleepTimerAction.PAUSE) "пауза" else "стоп"}"
        )

        _sleepTimerState.value = SleepTimerState(
            isRunning = true,
            remainingSeconds = totalSeconds,
            fadeOut = fadeOut,
            stopAfterTrack = stopAfterTrack,
            action = action
        )

        sleepTimerJob = viewModelScope.launch {
            var remaining = totalSeconds
            while (remaining > 0) {
                delay(1000L)
                remaining--
                // Fade out: gradually lower volume in the last 30 seconds
                if (fadeOut && remaining in 1..30) {
                    val volumeFraction = remaining / 30f
                    AppLogger.debugThrottled("sleep-fade", 2000L, "Сон-таймер") {
                        "Затухание: громкость ${(volumeFraction * 100).toInt()}%"
                    }
                    applyPlaybackVolume(volumeFraction)
                }
                _sleepTimerState.value = _sleepTimerState.value.copy(remainingSeconds = remaining)
            }

            if (stopAfterTrack) {
                // Wait until the current track ends (poll isPlaying)
                while (_isPlaying.value) {
                    delay(500L)
                }
            }

            // Execute the action
            AppLogger.event(
                "Сон-таймер",
                if (action == SleepTimerAction.PAUSE) "Время вышло — ставлю музыку на паузу"
                else "Время вышло — останавливаю воспроизведение"
            )
            when (action) {
                SleepTimerAction.PAUSE -> {
                    if (_isPlaying.value) togglePlayPause()
                }
                SleepTimerAction.STOP -> {
                    stopPlayback()
                }
            }
            // Restore volume
            if (fadeOut) {
                applyPlaybackVolume(1f)
            }
            _sleepTimerState.value = SleepTimerState()
        }
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        // Restore volume in case fade-out was active
        applyPlaybackVolume(1f)
        AppLogger.event(
            "Сон-таймер",
            "Отменён пользователем (осталось ${_sleepTimerState.value.remainingSeconds} с)"
        )
        _sleepTimerState.value = SleepTimerState()
    }

    // ── Управление скрытыми треками ───────────────────────────────────────────

    /** Скрыть трек из библиотеки (без удаления файла) */
    fun hideSong(song: Song) {
        AppLogger.event("Медиатека", "Трек скрыт: ${song.title}")
        val updated = _songs.value.map {
            if (it.id == song.id) it.copy(isHidden = true) else it
        }
        _songs.value = updated
        debouncedSaveSongs(updated)
    }

    /** Показать скрытый трек */
    fun unhideSong(song: Song) {
        AppLogger.event("Медиатека", "Трек возвращён из скрытых: ${song.title}")
        val updated = _songs.value.map {
            if (it.id == song.id) it.copy(isHidden = false) else it
        }
        _songs.value = updated
        debouncedSaveSongs(updated)
    }

    /** Получить список скрытых треков */
    fun getHiddenSongs(): List<Song> = _songs.value.filter { it.isHidden }

    /** Получить видимые треки (с учетом настроек showHiddenTracks) */
    fun getVisibleSongs(): List<Song> {
        val allSongs = _songs.value
        return if (_settings.value.showHiddenTracks) {
            allSongs
        } else {
            allSongs.filter { !it.isHidden }
        }
    }

    // ── Редактирование метаданных ─────────────────────────────────────────────

    /** Обновить локальные метаданные трека */
    fun updateSongMetadata(
        song: Song,
        newTitle: String? = null,
        newArtist: String? = null,
        newAlbumArtUri: Uri? = null
    ) {
        AppLogger.event(
            "Медиатека",
            "Метаданные трека «${song.title}»: название=${if (newTitle.isNullOrBlank()) "сброс" else "изменено"}, " +
                "исполнитель=${if (newArtist.isNullOrBlank()) "сброс" else "изменено"}, " +
                "обложка=${if (newAlbumArtUri != null) "обновлена" else "не тронута"}"
        )
        val updated = _songs.value.map {
            if (it.id == song.id) {
                it.copy(
                    customTitle = newTitle?.ifBlank { null },
                    customArtist = newArtist?.ifBlank { null },
                    customAlbumArtUri = newAlbumArtUri
                )
            } else {
                it
            }
        }
        _songs.value = updated
        debouncedSaveSongs(updated)

        // Обновить UI если это текущий трек
        if (_currentSong.value?.id == song.id) {
            _currentSong.value = updated.find { it.id == song.id }
            pushNotificationState(forceMetadata = true)
        }
    }

    /** Сбросить кастомные метаданные трека */
    fun resetSongMetadata(song: Song) {
        updateSongMetadata(song, newTitle = "", newArtist = "", newAlbumArtUri = null)
    }

    // ── Улучшенный shuffle ────────────────────────────────────────────────────

    private var shuffleHistory = mutableListOf<Int>()  // история воспроизведенных индексов
    private var shuffleRemaining = mutableListOf<Int>()  // оставшиеся треки для shuffle
    private val previousTrackHistory = mutableListOf<Long>()
    /** Путь «вперёд» после отхода назад: «Следующий» сначала идёт по нему (redo). */
    private val redoTrackHistory = mutableListOf<Long>()
    private companion object {
        const val MAX_PREVIOUS_TRACKS = 100
        /** Громкость при «утином» приглушении (короткие звуки поверх музыки). */
        const val DUCK_VOLUME = 0.25f
        /** Сколько времени «глотатель» внешнего плея остаётся заряженным. */
        const val SWALLOW_TTL_MS = 30_000L
        /** Границы слайдера длительности анимации ручного переключения (мс). */
        const val MANUAL_SWITCH_FADE_MIN_MS = 200
        const val MANUAL_SWITCH_FADE_MAX_MS = 1000
    }

    /** Генерирует следующий случайный индекс с учетом истории */
    private fun getNextShuffleIndex(currentIndex: Int, listSize: Int): Int {
        if (listSize <= 1) return 0

        // Выкидываем текущий трек и индексы, которых уже нет в списке
        // (список мог измениться, а кроссфейд мог перейти на трек из очереди).
        shuffleRemaining = shuffleRemaining
            .filter { it in 0 until listSize && it != currentIndex }
            .toMutableList()

        // Если список закончился, перезапускаем с новой перемешкой
        if (shuffleRemaining.isEmpty()) {
            shuffleRemaining = (0 until listSize)
                .filter { it != currentIndex }
                .shuffled()
                .toMutableList()
        }

        return shuffleRemaining.removeAt(0)
    }

    /** Сброс состояния shuffle (вызывается при изменении библиотеки) */
    fun resetShuffleState() {
        shuffleHistory.clear()
        shuffleRemaining.clear()
        redoTrackHistory.clear()
    }

    override fun onCleared() {
        saveSettingsJob?.cancel()
        sleepTimerJob?.cancel()
        prefs.saveSettings(_settings.value)
        super.onCleared()
        stopPlayback()
        // Активность уничтожена (выход из приложения) — плеер всё равно молчит:
        // убираем уведомление и гасим сессию, чтобы в шторке не осталась мёртвая
        // карточка с нерабочими кнопками и нулевой длительностью.
        musicService?.stopForegroundPlayback()
        transitionCtrl.release()
        dualEngine.release()
        try { androidEqualizer?.release() } catch (_: Exception) {}
        releasePendingEffects()
        try { getApplication<Application>().unbindService(serviceConnection) } catch (e: Exception) {}
    }
}
