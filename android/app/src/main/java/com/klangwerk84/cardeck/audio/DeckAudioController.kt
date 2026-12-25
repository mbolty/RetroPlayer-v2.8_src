package com.klangwerk84.cardeck.audio

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.klangwerk84.cardeck.AudioPlaybackService
import com.klangwerk84.cardeck.NativeAudioTranscoder
import com.klangwerk84.cardeck.model.AnalogEffectsState
import com.klangwerk84.cardeck.model.StereoVuLevels
import com.klangwerk84.cardeck.model.Track
import java.io.File
import java.util.concurrent.Executors

/**
 * Controlador central nativo del motor de audio del coche (sin WebView ni JavaScript).
 *
 * Arquitectura inspirada en VLC para fluidez total:
 * - Usa Media3 ExoPlayer + extensión FFmpeg C++ (org.jellyfin.media3:media3-ffmpeg-decoder)
 *   para decodificar por hardware o software FFmpeg cualquier formato (MP3, M4A, OPUS, OGG, FLAC, WAV, WMA).
 * - Si un archivo .opus tiene cabecera no estándar o etiqueta ID3 pegada delante, hace fallback
 *   automático al decodificador WAV nativo (NativeAudioTranscoder).
 * - Conecta [RetroDspAudioProcessor] dentro del flujo PCM para aplicar EQ 7 bandas + efectos de cinta
 *   + vúmetros estéreo L/R a 60 fps reales.
 * - Integra [MediaSessionCompat] para responder a los botones físicos del volante del coche (Prev/Play/Next).
 */
@OptIn(UnstableApi::class)
class DeckAudioController(context: Context) {

    interface Listener {
        fun onPlaybackStateChanged(isPlaying: Boolean)
        fun onPositionChanged(positionSec: Double, durationSec: Double)
        fun onTrackEnded()
        fun onPlaybackError(message: String?)
        fun onExternalTransportNext()
        fun onExternalTransportPrev()
        fun onCheckpointRequested(trackId: String, positionSec: Double, wasPlaying: Boolean, flushSync: Boolean)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prepExecutor = Executors.newSingleThreadExecutor()

    val dspProcessor = RetroDspAudioProcessor()

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSessionCompat? = null
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private var currentTrack: Track? = null
    private var resumeTrackAfterWake: Track? = null
    private var resumePositionAfterWakeSec = 0.0
    private var pendingSeekSec: Double? = null
    private var retryTranscodeAttempted = false
    private var loadGeneration = 0L

    private var currentVolume = 0.85f
    private var isMuted = false
    private var isPlayingNow = false
    private var currentPosSec = 0.0
    private var currentDurSec = 0.0

    var listener: Listener? = null

    private val progressRunnable = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                val durMs = p.duration
                val posMs = p.currentPosition
                if (durMs > 0L && durMs != C.TIME_UNSET) {
                    currentDurSec = durMs / 1000.0
                }
                if (posMs >= 0L) {
                    currentPosSec = posMs / 1000.0
                }
                listener?.onPositionChanged(currentPosSec, currentDurSec)
                updateMediaSessionPlaybackState()
            }
            if (isPlayingNow) {
                mainHandler.postDelayed(this, 200L)
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> pause()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                player?.volume = if (isMuted) 0f else currentVolume * 0.25f
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                player?.volume = if (isMuted) 0f else currentVolume
            }
        }
    }

    init {
        SynthAndFoleyGenerator.warmUpFoley(appContext)
        initMediaSession()
        ensurePlayer()
    }

    // -------------------------------------------------------------------------
    // Creación y reconstrucción segura de ExoPlayer + FFmpeg + DSP
    // -------------------------------------------------------------------------

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }

        // Configuramos RenderersFactory con prioridad para FFmpeg (reproduce todo tipo de .opus / .wma / .flac sin fallos de Rockchip)
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false) // Forza PCM 16-bit estándar para DSP rápido y limpio
                    .setAudioProcessors(arrayOf(dspProcessor))
                    .build()
            }
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        val mediaAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val exo = ExoPlayer.Builder(appContext, renderersFactory)
            .setAudioAttributes(mediaAttrs, false)
            .build()

        exo.volume = if (isMuted) 0f else currentVolume

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val durMs = exo.duration
                    if (durMs > 0L && durMs != C.TIME_UNSET) {
                        currentDurSec = durMs / 1000.0
                    }
                    val pending = pendingSeekSec
                    if (pending != null && pending > 0.25) {
                        pendingSeekSec = null
                        val maxMs = if (durMs > 1000L) durMs - 300L else Long.MAX_VALUE
                        val targetMs = ((pending * 1000.0).toLong()).coerceIn(0L, maxMs)
                        exo.seekTo(targetMs)
                        currentPosSec = targetMs / 1000.0
                    }
                    listener?.onPositionChanged(currentPosSec, currentDurSec)
                    updateMediaSessionMetadata()
                    updateMediaSessionPlaybackState()
                } else if (playbackState == Player.STATE_ENDED) {
                    isPlayingNow = false
                    dspProcessor.setPlaybackRunning(false)
                    mainHandler.removeCallbacks(progressRunnable)
                    listener?.onPlaybackStateChanged(false)
                    updateMediaSessionPlaybackState()
                    listener?.onTrackEnded()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isPlayingNow = isPlaying
                dspProcessor.setPlaybackRunning(isPlaying)
                listener?.onPlaybackStateChanged(isPlaying)
                updateMediaSessionPlaybackState()

                if (isPlaying) {
                    mainHandler.removeCallbacks(progressRunnable)
                    mainHandler.post(progressRunnable)
                    startForegroundDeckService()
                } else {
                    mainHandler.removeCallbacks(progressRunnable)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val track = currentTrack
                if (track != null && track.isCustom && track.audioUri != null && !retryTranscodeAttempted) {
                    // Fallback silencioso a WAV nativo si un archivo .opus tiene cabecera corrupta o ID3 delante
                    retryTranscodeAttempted = true
                    val targetGen = loadGeneration
                    val posSave = currentPosSec
                    prepExecutor.execute {
                        val wav = NativeAudioTranscoder.ensureWavFile(appContext, track.audioUri)
                        mainHandler.post {
                            if (targetGen != loadGeneration) return@post
                            if (wav != null && wav.exists()) {
                                pendingSeekSec = posSave
                                preparePlayerWithUri(Uri.fromFile(wav), autoPlay = true)
                            } else {
                                listener?.onPlaybackError("No se pudo reproducir «${track.title}» (${track.fileExt}).")
                            }
                        }
                    }
                } else {
                    isPlayingNow = false
                    dspProcessor.setPlaybackRunning(false)
                    listener?.onPlaybackStateChanged(false)
                    listener?.onPlaybackError("Error de reproducción en «${track?.title ?: "pista"}».")
                }
            }
        })

        player = exo
        return exo
    }

    // -------------------------------------------------------------------------
    // Controles principales del Deck
    // -------------------------------------------------------------------------

    fun loadTrack(track: Track, autoPlay: Boolean, startAtSec: Double = 0.0) {
        currentTrack = track
        resumeTrackAfterWake = null
        retryTranscodeAttempted = false
        listener?.onPlaybackError(null)
        loadGeneration++
        val myGen = loadGeneration

        currentPosSec = startAtSec.coerceAtLeast(0.0)
        currentDurSec = track.durationSec.toDouble()
        pendingSeekSec = if (startAtSec > 0.25) startAtSec else null
        listener?.onPositionChanged(currentPosSec, currentDurSec)
        updateMediaSessionMetadata()

        if (!track.isCustom || track.audioUri == null) {
            // Pista demo sintetizada: generamos o leemos WAV cacheado en segundo plano (<100 ms)
            prepExecutor.execute {
                val wavFile = SynthAndFoleyGenerator.getOrCreateSynthTrackFile(appContext, track)
                mainHandler.post {
                    if (myGen != loadGeneration) return@post
                    preparePlayerWithUri(Uri.fromFile(wavFile), autoPlay)
                }
            }
        } else {
            preparePlayerWithUri(track.audioUri, autoPlay)
        }
    }

    private fun preparePlayerWithUri(uri: Uri, autoPlay: Boolean) {
        val exo = ensurePlayer()
        if (autoPlay) {
            requestCarAudioFocus()
        }
        exo.setMediaItem(MediaItem.fromUri(uri))
        exo.prepare()
        exo.playWhenReady = autoPlay
        if (autoPlay) {
            startForegroundDeckService()
        }
    }

    fun play() {
        val track = currentTrack ?: return
        val exo = ensurePlayer()
        if (exo.playbackState == Player.STATE_IDLE) {
            loadTrack(track, autoPlay = true, startAtSec = currentPosSec)
            return
        }
        if (exo.playbackState == Player.STATE_ENDED) {
            exo.seekTo(0L)
        }
        requestCarAudioFocus()
        exo.playWhenReady = true
        exo.play()
        startForegroundDeckService()
    }

    fun pause() {
        resumeTrackAfterWake = null
        player?.playWhenReady = false
        player?.pause()
        currentTrack?.let { t ->
            listener?.onCheckpointRequested(t.id, currentPosSec, wasPlaying = false, flushSync = false)
        }
    }

    fun seekTo(seconds: Double) {
        val clamped = seconds.coerceAtLeast(0.0)
        currentPosSec = clamped
        val exo = player
        if (exo == null || exo.playbackState == Player.STATE_IDLE) {
            pendingSeekSec = clamped
            listener?.onPositionChanged(currentPosSec, currentDurSec)
            return
        }
        val durMs = exo.duration
        val maxMs = if (durMs > 500L && durMs != C.TIME_UNSET) durMs - 250L else Long.MAX_VALUE
        val targetMs = ((clamped * 1000.0).toLong()).coerceIn(0L, maxMs)
        exo.seekTo(targetMs)
        listener?.onPositionChanged(clamped, currentDurSec)
        updateMediaSessionPlaybackState()
    }

    fun applyEqBands(bandsDb: FloatArray) {
        dspProcessor.setEqBands(bandsDb)
    }

    fun applyEffects(fx: AnalogEffectsState) {
        dspProcessor.setEffects(fx)
    }

    fun applyVolume(volume: Float, muted: Boolean) {
        currentVolume = volume.coerceIn(0f, 1f)
        isMuted = muted
        dspProcessor.setVolume(currentVolume, muted)
        player?.volume = if (muted) 0f else currentVolume
    }

    fun sampleVuLevels(): StereoVuLevels = dspProcessor.sampleSmoothedVuLevels()

    fun isPlaying(): Boolean = isPlayingNow
    fun getPositionSec(): Double = currentPosSec
    fun getDurationSec(): Double = currentDurSec

    // -------------------------------------------------------------------------
    // Gestión de suspensión / corte de contacto del coche (Rockchip / ACC)
    // -------------------------------------------------------------------------

    fun suspendForHardwareSleep() {
        val exo = player
        val wasPlaying = exo?.isPlaying == true || exo?.playWhenReady == true
        val livePos = if (exo != null && exo.currentPosition >= 0L) {
            exo.currentPosition / 1000.0
        } else {
            currentPosSec
        }
        val active = currentTrack
        if (wasPlaying && active != null) {
            resumeTrackAfterWake = active
            resumePositionAfterWakeSec = livePos
            listener?.onCheckpointRequested(active.id, livePos, wasPlaying = true, flushSync = true)
        } else {
            if (active != null) {
                listener?.onCheckpointRequested(active.id, livePos, wasPlaying = false, flushSync = true)
            }
            if (resumeTrackAfterWake == null) {
                resumePositionAfterWakeSec = 0.0
            }
        }
        releasePlayerInstance()
        try {
            appContext.stopService(Intent(appContext, AudioPlaybackService::class.java))
        } catch (_: Exception) {
        }
    }

    fun wakeFromHardwareSleep() {
        val track = resumeTrackAfterWake ?: return
        val pos = resumePositionAfterWakeSec
        resumeTrackAfterWake = null
        mainHandler.postDelayed({
            if (currentTrack?.id == track.id || currentTrack == null) {
                loadTrack(track, autoPlay = true, startAtSec = pos)
            }
        }, 380L)
    }

    private fun releasePlayerInstance() {
        mainHandler.removeCallbacks(progressRunnable)
        isPlayingNow = false
        dspProcessor.setPlaybackRunning(false)
        try {
            player?.stop()
            player?.release()
        } catch (_: Exception) {
        }
        player = null
        listener?.onPlaybackStateChanged(false)
        updateMediaSessionPlaybackState()
    }

    fun destroy() {
        releasePlayerInstance()
        abandonCarAudioFocus()
        try {
            mediaSession?.isActive = false
            mediaSession?.release()
        } catch (_: Exception) {
        }
        mediaSession = null
        SynthAndFoleyGenerator.releaseFoley()
        prepExecutor.shutdownNow()
    }

    // -------------------------------------------------------------------------
    // MediaSessionCompat (controles del volante y notificación del autorradio)
    // -------------------------------------------------------------------------

    private fun initMediaSession() {
        val session = MediaSessionCompat(appContext, "Klangwerk84CarDeck").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { play() }
                override fun onPause() { pause() }
                override fun onStop() { pause() }
                override fun onSkipToNext() { listener?.onExternalTransportNext() }
                override fun onSkipToPrevious() { listener?.onExternalTransportPrev() }
                override fun onSeekTo(pos: Long) { seekTo(pos / 1000.0) }
            })
            isActive = true
        }
        mediaSession = session
        AudioPlaybackService.activeSessionToken = session.sessionToken
    }

    private fun updateMediaSessionMetadata() {
        val session = mediaSession ?: return
        val track = currentTrack ?: return
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, track.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, track.artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "${track.album} (${track.year})")
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, (currentDurSec * 1000.0).toLong())

        loadTrackCoverBitmap(track)?.let { bmp ->
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
        }
        session.setMetadata(builder.build())
        AudioPlaybackService.currentNotificationTitle = track.title
        AudioPlaybackService.currentNotificationSubtitle = "${track.artist} · ${track.album}"
        if (isPlayingNow) {
            startForegroundDeckService()
        }
    }

    private fun updateMediaSessionPlaybackState() {
        val session = mediaSession ?: return
        val state = if (isPlayingNow) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        val posMs = (currentPosSec * 1000.0).toLong()
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SEEK_TO

        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, posMs, if (isPlayingNow) 1f else 0f)
                .build()
        )
    }

    private fun loadTrackCoverBitmap(track: Track): Bitmap? {
        return try {
            when {
                !track.coverPath.isNullOrBlank() && File(track.coverPath).exists() -> {
                    BitmapFactory.decodeFile(track.coverPath)
                }
                track.coverDrawableRes != 0 -> {
                    BitmapFactory.decodeResource(appContext.resources, track.coverDrawableRes)
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun startForegroundDeckService() {
        try {
            ContextCompat.startForegroundService(
                appContext,
                Intent(appContext, AudioPlaybackService::class.java)
            )
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun requestCarAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                val attrs = PlatformAudioAttributes.Builder()
                    .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                    .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
            }
            focusRequest?.let { audioManager.requestAudioFocus(it) }
        } else {
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun abandonCarAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            audioManager.abandonAudioFocus(focusChangeListener)
        }
    }
}
