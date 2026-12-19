package com.retro.player.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Visualizer
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.session.MediaButtonReceiver
import com.retro.player.R
import com.retro.player.Track
import com.retro.player.ui.MainActivity
import java.util.Locale

class MusicService : android.app.Service(), AudioManager.OnAudioFocusChangeListener {

    companion object {
        private const val TAG = "MusicService"
        private const val CHANNEL_ID = "retro_player_playback"
        private const val NOTIF_ID = 0xC0FF
        private const val MAX_CONSECUTIVE_ERRORS = 5
        private const val PREFS = "retro_player_prefs"
        private const val KEY_LAST_POSITION = "last_position"
        private const val KEY_SHUFFLE = "shuffle"
        private const val KEY_REPEAT = "repeat"
        private const val KEY_LAST_QUEUE = "last_queue"
        private const val KEY_LAST_INDEX = "last_index"
        private const val KEY_GAIN = "gain_millibels"
        const val ACTION_PLAY = "com.retro.player.PLAY"
        const val ACTION_PAUSE = "com.retro.player.PAUSE"
        const val ACTION_NEXT = "com.retro.player.NEXT"
        const val ACTION_PREV = "com.retro.player.PREV"
        const val ACTION_STOP = "com.retro.player.STOP"
        const val ACTION_TOGGLE = "com.retro.player.TOGGLE"
        const val ACTION_PLAY_URI = "com.retro.player.PLAY_URI"
        const val EXTRA_URI = "uri"
        const val EXTRA_TITLE = "title"
        const val EXTRA_ARTIST = "artist"
    }

    enum class RepeatMode { OFF, ALL, ONE }
    enum class PlayState { IDLE, PREPARING, PLAYING, PAUSED, INTERRUPTED, ENDED }

    var state: PlayState = PlayState.IDLE; private set
    var shuffle: Boolean = false; private set
    var repeatMode: RepeatMode = RepeatMode.OFF; private set
    private val queue = mutableListOf<Track>()
    private var currentIndex: Int = -1
    private var mediaPlayer: MediaPlayer? = null
    private var mediaSession: MediaSessionCompat? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var visualizer: Visualizer? = null
    private var equalizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var currentAudioSessionId: Int = 0
    private var gainMillibels: Int = 0
    private var coverBitmap: Bitmap? = null
    private var consecutiveErrors = 0
    private var currentCoverToken: Long = 0L
    private var pausedByTransientFocusLoss = false
    private var eqEnabled = false
    private lateinit var prefs: SharedPreferences
    var listener: Listener? = null

    interface Listener {
        fun onStateChanged(state: PlayState, position: Long, duration: Long)
        fun onTrackChanged(track: Track?, index: Int, total: Int)
        fun onCoverLoaded(bitmap: Bitmap?)
        fun onSpectrumUpdate(level: Float)
        fun onQueueChanged(size: Int)
    }

    inner class LocalBinder : Binder() { val service: MusicService get() = this@MusicService }
    private val binder = LocalBinder()
    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        shuffle = prefs.getBoolean(KEY_SHUFFLE, false)
        repeatMode = RepeatMode.values().getOrNull(prefs.getInt(KEY_REPEAT, 0)) ?: RepeatMode.OFF
        gainMillibels = prefs.getInt(KEY_GAIN, 0)
        createNotificationChannel()
        setupMediaSession()
        ContextCompat.registerReceiver(this, commandReceiver,
            IntentFilter().apply {
                addAction(ACTION_PLAY); addAction(ACTION_PAUSE); addAction(ACTION_NEXT)
                addAction(ACTION_PREV); addAction(ACTION_STOP); addAction(ACTION_TOGGLE)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onDestroy() {
        saveState()
        try { unregisterReceiver(commandReceiver) } catch (_: Exception) {}
        releaseVisualizer(); releaseEqualizer(); releaseLoudness()
        try { mediaPlayer?.stop() } catch (_: Exception) {}
        mediaPlayer?.release(); mediaPlayer = null
        abandonFocus(); mediaSession?.release()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> resume()
            ACTION_PAUSE -> pause()
            ACTION_NEXT -> next()
            ACTION_PREV -> prev()
            ACTION_STOP -> stopAndRelease()
            ACTION_TOGGLE -> togglePlayPause()
            ACTION_PLAY_URI -> {
                val uriStr = intent.getStringExtra(EXTRA_URI) ?: return START_NOT_STICKY
                val title = intent.getStringExtra(EXTRA_TITLE) ?: ""
                val artist = intent.getStringExtra(EXTRA_ARTIST) ?: ""
                playExternalUri(android.net.Uri.parse(uriStr), title, artist)
            }
            Intent.ACTION_MEDIA_BUTTON -> MediaButtonReceiver.handleIntent(mediaSession, intent)
        }
        return START_NOT_STICKY
    }

    fun setQueue(tracks: List<Track>, startIndex: Int = 0, autoplay: Boolean = true) {
        queue.clear(); queue.addAll(tracks)
        currentIndex = if (queue.isEmpty()) -1 else startIndex.coerceIn(0, queue.size - 1)
        consecutiveErrors = 0
        listener?.onQueueChanged(queue.size); saveQueueState()
        if (autoplay && currentIndex >= 0) playCurrent()
        else if (currentIndex >= 0) {
            listener?.onTrackChanged(currentTrack, currentIndex, queue.size)
            state = PlayState.IDLE; listener?.onStateChanged(state, 0L, 0L)
        }
    }

    fun addToQueue(tracks: List<Track>, autoplayIfEmpty: Boolean = true) {
        val wasEmpty = queue.isEmpty()
        queue.addAll(tracks)
        listener?.onQueueChanged(queue.size); saveQueueState()
        if (wasEmpty && queue.isNotEmpty() && autoplayIfEmpty) { currentIndex = 0; playCurrent() }
    }

    fun removeFromQueue(position: Int) {
        if (position !in queue.indices) return
        val wasCurrent = position == currentIndex
        queue.removeAt(position)
        if (currentIndex > position) currentIndex--
        if (currentIndex >= queue.size) currentIndex = queue.size - 1
        listener?.onQueueChanged(queue.size); saveQueueState()
        if (wasCurrent) { if (queue.isEmpty()) stopAndRelease()
            else if (currentIndex >= 0) playCurrent() }
        else listener?.onTrackChanged(currentTrack, currentIndex, queue.size)
    }

    fun moveInQueue(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices) return
        val item = queue.removeAt(from); queue.add(to, item)
        if (currentIndex == from) currentIndex = to
        else if (from < currentIndex && to >= currentIndex) currentIndex--
        else if (from > currentIndex && to <= currentIndex) currentIndex++
        listener?.onQueueChanged(queue.size); saveQueueState()
    }

    fun clearQueue() {
        queue.clear(); currentIndex = -1
        listener?.onQueueChanged(0); stopAndRelease(); saveQueueState()
    }

    val currentTrack: Track? get() = queue.getOrNull(currentIndex)
    val queueSize: Int get() = queue.size
    val queueIndex: Int get() = currentIndex
    fun getQueue(): List<Track> = queue.toList()

    fun playCurrent() {
        if (currentIndex < 0 || currentIndex >= queue.size) return
        prepareAndPlay(queue[currentIndex])
    }

    fun resume() {
        when (state) {
            PlayState.PAUSED, PlayState.INTERRUPTED -> {
                if (mediaPlayer != null) {
                    if (requestFocus() != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
                    try {
                        mediaPlayer?.start()
                        state = PlayState.PLAYING
                        updatePlaybackState()
                        startForeground(NOTIF_ID, buildNotification())
                        startVisualizer(); applyEqualizerToCurrentSession(); applyGainToCurrentSession()
                        listener?.onStateChanged(state, currentPosition(), duration())
                    } catch (e: Exception) {
                        Log.w(TAG, "resume: ${e.message}")
                        releasePlayerSafely(); state = PlayState.IDLE
                    }
                } else playCurrent()
            }
            PlayState.ENDED, PlayState.IDLE -> {
                if (queue.isNotEmpty()) { if (currentIndex < 0) currentIndex = 0; playCurrent() }
            }
            PlayState.PLAYING, PlayState.PREPARING -> {}
        }
    }

    fun pause() {
        if (state == PlayState.PLAYING || state == PlayState.PREPARING) {
            try { mediaPlayer?.pause() } catch (_: Exception) {}
            state = PlayState.PAUSED
            updatePlaybackState(); stopForeground(STOP_FOREGROUND_DETACH)
            releaseVisualizer(); notifyNotification(buildNotification()); saveState()
            listener?.onStateChanged(state, currentPosition(), duration())
        }
    }

    fun togglePlayPause() {
        when (state) {
            PlayState.PLAYING -> pause()
            PlayState.PREPARING -> { }
            else -> { if (mediaPlayer == null && queue.isNotEmpty()) playCurrent() else resume() }
        }
    }

    fun stopAndRelease() {
        saveState()
        try { mediaPlayer?.stop() } catch (_: Exception) {}
        releasePlayerSafely(); state = PlayState.IDLE
        releaseVisualizer(); releaseEqualizer(); releaseLoudness()
        updatePlaybackState(); stopForeground(STOP_FOREGROUND_REMOVE)
        listener?.onStateChanged(state, 0L, 0L)
    }

    fun next(userInitiated: Boolean = true) {
        if (queue.isEmpty()) return
        if (shuffle && queue.size > 1) { currentIndex = randomNotCurrent(); consecutiveErrors = 0; playCurrent(); return }
        val nextIndex = currentIndex + 1
        if (nextIndex < queue.size) { currentIndex = nextIndex; consecutiveErrors = 0; playCurrent() }
        else { if (repeatMode == RepeatMode.ALL) { currentIndex = 0; consecutiveErrors = 0; playCurrent() }
            else finishQueue() }
    }

    fun prev() {
        if (queue.isEmpty()) return
        if (mediaPlayer != null && currentPosition() > 3000) { seekTo(0); return }
        val prevIndex = currentIndex - 1
        currentIndex = if (prevIndex < 0) { if (repeatMode == RepeatMode.ALL) queue.size - 1 else 0 } else prevIndex
        consecutiveErrors = 0; playCurrent()
    }

    fun seekTo(ms: Long) {
        try { mediaPlayer?.seekTo(ms.toInt()) } catch (_: Exception) {}
        listener?.onStateChanged(state, ms, duration()); updatePlaybackState()
    }

    fun toggleShuffle() {
        shuffle = !shuffle
        prefs.edit().putBoolean(KEY_SHUFFLE, shuffle).apply()
        updatePlaybackState(); listener?.onStateChanged(state, currentPosition(), duration())
    }

    fun toggleRepeat() {
        repeatMode = when (repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL; RepeatMode.ALL -> RepeatMode.ONE; RepeatMode.ONE -> RepeatMode.OFF
        }
        prefs.edit().putInt(KEY_REPEAT, repeatMode.ordinal).apply()
        updatePlaybackState(); listener?.onStateChanged(state, currentPosition(), duration())
    }

    private fun randomNotCurrent(): Int {
        if (queue.size <= 1) return currentIndex
        var r: Int; do { r = (Math.random() * queue.size).toInt() } while (r == currentIndex); return r
    }

    fun currentPosition(): Long = try { mediaPlayer?.currentPosition?.toLong() ?: 0L } catch (_: Exception) { 0L }
    fun duration(): Long = try { mediaPlayer?.duration?.toLong() ?: 0L } catch (_: Exception) { 0L }

    fun setCoverBitmap(b: Bitmap?, token: Long) {
        if (token != currentCoverToken) return
        coverBitmap = b; listener?.onCoverLoaded(b)
        if (state == PlayState.PLAYING || state == PlayState.PAUSED) notifyNotification(buildNotification())
    }

    fun coverTokenForCurrentTrack(): Long = currentCoverToken

    private fun finishQueue() {
        releasePlayerSafely(); state = PlayState.ENDED
        if (currentIndex >= queue.size) currentIndex = queue.size - 1
        releaseVisualizer(); releaseEqualizer(); releaseLoudness()
        updatePlaybackState(); stopForeground(STOP_FOREGROUND_DETACH)
        notifyNotification(buildNotification()); saveState()
        listener?.onStateChanged(state, 0L, 0L)
        listener?.onTrackChanged(currentTrack, currentIndex, queue.size)
    }

    private fun playExternalUri(uri: android.net.Uri, title: String, artist: String) {
        setQueue(listOf(Track(
            id = System.currentTimeMillis(), uri = uri,
            title = title.ifBlank { uri.lastPathSegment ?: "EXTERNAL" },
            artist = artist, album = "", duration = 0L, sizeBytes = 0L,
            source = Track.Source.LOCAL)), 0, autoplay = true)
    }

    private fun prepareAndPlay(track: Track) {
        releasePlayerSafely(); state = PlayState.PREPARING
        currentCoverToken = System.nanoTime() + queueIndex.toLong()
        listener?.onTrackChanged(track, currentIndex, queue.size)
        listener?.onStateChanged(state, 0L, 0L)
        try {
            val mp = MediaPlayer()
            mp.setOnPreparedListener {
                if (currentTrack?.uri != track.uri) { it.release(); return@setOnPreparedListener }
                if (requestFocus() != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    it.release(); state = PlayState.PAUSED
                    listener?.onStateChanged(state, 0L, duration()); return@setOnPreparedListener
                }
                try { it.start() } catch (e: Exception) {
                    handleErrorAndAdvance("start failed"); return@setOnPreparedListener
                }
                state = PlayState.PLAYING; consecutiveErrors = 0
                startForeground(NOTIF_ID, buildNotification())
                startVisualizer(); applyEqualizerToCurrentSession(); applyGainToCurrentSession()
                updatePlaybackState(); updateMetadata(track)
                listener?.onStateChanged(state, 0L, duration())
            }
            mp.setOnCompletionListener {
                when (repeatMode) {
                    RepeatMode.ONE -> { playCurrent() } // FIX
                    else -> next(userInitiated = false)
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "MediaPlayer error $what/$extra")
                handleErrorAndAdvance("error $what/$extra"); true
            }
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            when (track.uri.scheme) {
                "file" -> mp.setDataSource(track.uri.path)
                "content" -> mp.setDataSource(this, track.uri)
                else -> { handleErrorAndAdvance("bad scheme"); return }
            }
            mp.prepareAsync(); mediaPlayer = mp
            try { currentAudioSessionId = mp.audioSessionId; ensureLoudnessForSession(currentAudioSessionId) } catch (_: Exception) {}
        } catch (e: Exception) { Log.e(TAG, "prepare: ${e.message}"); handleErrorAndAdvance("Exception") }
    }

    private fun handleErrorAndAdvance(reason: String) {
        releasePlayerSafely(); consecutiveErrors++
        Log.w(TAG, "handleErrorAndAdvance #$consecutiveErrors: $reason")
        if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
            consecutiveErrors = 0; state = PlayState.IDLE
            listener?.onStateChanged(state, 0L, 0L); return
        }
        if (queue.isEmpty() || currentIndex < 0) { state = PlayState.IDLE; listener?.onStateChanged(state, 0L, 0L); return }
        next(userInitiated = false)
    }

    private fun releasePlayerSafely() {
        try { mediaPlayer?.release() } catch (_: Exception) {}
        mediaPlayer = null; releaseVisualizer()
    }

    private fun startVisualizer() {
        releaseVisualizer()
        try {
            val mp = mediaPlayer ?: return
            val audioSession = mp.audioSessionId
            if (audioSession <= 0) return
            visualizer = Visualizer(audioSession).apply {
                captureSize = Visualizer.getCaptureSizeRange()[0]
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, w: ByteArray?, s: Int) {}
                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, s: Int) {
                        if (fft == null) return
                        var sum = 0.0; var count = 0; var i = 2
                        while (i < fft.size) {
                            val mag = Math.sqrt(((fft[i] * fft[i] + fft[i+1] * fft[i+1]).toDouble()))
                            sum += mag; count++; i += 2
                        }
                        if (count > 0) listener?.onSpectrumUpdate((sum / count / 255.0).toFloat())
                    }
                }, Visualizer.getMaxCaptureRate() / 2, false, true)
                enabled = true
            }
        } catch (e: Exception) { Log.w(TAG, "Visualizer: ${e.message}") }
    }

    private fun releaseVisualizer() {
        try { visualizer?.enabled = false; visualizer?.release() } catch (_: Exception) {}
        visualizer = null; listener?.onSpectrumUpdate(-1f)
    }

    data class EqBandInfo(val count: Int, val freqs: IntArray, val minLevel: Short, val maxLevel: Short)

    fun getEqualizerInfo(): EqBandInfo? {
        val eq = ensureEqualizer() ?: return null
        return try {
            val n = eq.numberOfBands.toInt()
            val freqs = IntArray(n)
            for (i in 0 until n) freqs[i] = (eq.getCenterFreq(i.toShort()) / 1000).toInt()
            EqBandInfo(n, freqs, eq.bandLevelRange[0], eq.bandLevelRange[1])
        } catch (_: Exception) { null }
    }

    fun setEqualizerBand(band: Int, level: Short) {
        try { val eq = ensureEqualizer() ?: return
            if (band < 0 || band >= eq.numberOfBands) return
            eq.setBandLevel(band.toShort(), level) } catch (_: Exception) {}
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        eqEnabled = enabled
        try { ensureEqualizer()?.enabled = enabled } catch (_: Exception) {}
    }

    private fun ensureEqualizer(): Equalizer? {
        if (equalizer != null) return equalizer
        val mp = mediaPlayer ?: return null
        try { val eq = Equalizer(0, mp.audioSessionId); eq.enabled = eqEnabled; equalizer = eq; return eq }
        catch (_: Exception) { return null }
    }

    private fun applyEqualizerToCurrentSession() { if (eqEnabled) ensureEqualizer()?.enabled = true }

    private fun releaseEqualizer() {
        try { equalizer?.enabled = false; equalizer?.release() } catch (_: Exception) {}
        equalizer = null
    }

    fun setGain(millibels: Int) {
        gainMillibels = millibels
        prefs.edit().putInt(KEY_GAIN, millibels).apply()
        applyGainToCurrentSession()
        listener?.onStateChanged(state, currentPosition(), duration())
    }

    fun getGain(): Int = gainMillibels

    private fun ensureLoudnessForSession(sessionId: Int) {
        try {
            if (loudnessEnhancer != null) {
                try { loudnessEnhancer?.release() } catch (_: Exception) {}
                loudnessEnhancer = null
            }
            if (sessionId > 0) {
                loudnessEnhancer = LoudnessEnhancer(sessionId)
                Log.d(TAG, "LoudnessEnhancer created for session $sessionId")
                applyGainToCurrentSession()
            }
        } catch (e: Exception) { Log.w(TAG, "ensureLoudness: ${e.message}") }
    }

    private fun applyGainToCurrentSession() {
        try {
            val mp = mediaPlayer
            if (mp != null) {
                val sid = mp.audioSessionId
                if (sid != currentAudioSessionId || loudnessEnhancer == null) {
                    currentAudioSessionId = sid; ensureLoudnessForSession(sid)
                }
            }
            if (loudnessEnhancer != null) {
                loudnessEnhancer?.setTargetGain(gainMillibels)
                Log.d(TAG, "LoudnessEnhancer setTargetGain($gainMillibels)")
            }
        } catch (e: Exception) { Log.w(TAG, "applyGain: ${e.message}") }
    }

    private fun releaseLoudness() {
        try { loudnessEnhancer?.release() } catch (_: Exception) {}
        loudnessEnhancer = null
    }

    private fun setupMediaSession() {
        mediaSession = MediaSessionCompat(this, "RetroPlayer").apply {
            @Suppress("DEPRECATION")
            setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { resume() }
                override fun onPause() { pause() }
                override fun onSkipToNext() { next() }
                override fun onSkipToPrevious() { prev() }
                override fun onStop() { stopAndRelease() }
                override fun onSeekTo(pos: Long) { this@MusicService.seekTo(pos) }
            })
            isActive = true
        }
    }

    private fun updatePlaybackState() {
        val builder = PlaybackStateCompat.Builder()
            .setActions(PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_SEEK_TO)
        val st = when (state) {
            PlayState.PLAYING -> PlaybackStateCompat.STATE_PLAYING
            PlayState.PAUSED -> PlaybackStateCompat.STATE_PAUSED
            PlayState.INTERRUPTED -> PlaybackStateCompat.STATE_PAUSED
            PlayState.PREPARING -> PlaybackStateCompat.STATE_BUFFERING
            PlayState.IDLE -> PlaybackStateCompat.STATE_NONE
            PlayState.ENDED -> PlaybackStateCompat.STATE_STOPPED
        }
        builder.setState(st, currentPosition(), 1.0f)
        mediaSession?.setPlaybackState(builder.build())
    }

    private fun updateMetadata(track: Track) {
        val md = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, track.displayTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, track.displayArtist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, track.album.ifBlank { "UNKNOWN ALBUM" })
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration())
        coverBitmap?.let { md.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
        mediaSession?.setMetadata(md.build())
    }

    override fun onAudioFocusChange(focus: Int) {
        when (focus) {
            AudioManager.AUDIOFOCUS_LOSS -> { pausedByTransientFocusLoss = false; stopAndRelease() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (state == PlayState.PLAYING || state == PlayState.PREPARING) {
                    try { mediaPlayer?.pause() } catch (_: Exception) {}
                    state = PlayState.INTERRUPTED; pausedByTransientFocusLoss = true
                    releaseVisualizer(); updatePlaybackState()
                    stopForeground(STOP_FOREGROUND_DETACH); notifyNotification(buildNotification())
                    listener?.onStateChanged(state, currentPosition(), duration())
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                try { mediaPlayer?.setVolume(0.3f, 0.3f) } catch (_: Exception) {}
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                try { mediaPlayer?.setVolume(1f, 1f) } catch (_: Exception) {}
                if (pausedByTransientFocusLoss && state == PlayState.INTERRUPTED) {
                    pausedByTransientFocusLoss = false; resume()
                }
            }
        }
    }

    private fun requestFocus(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs).setOnAudioFocusChangeListener(this)
                .setWillPauseWhenDucked(false).build()
            audioFocusRequest = req
            return audioManager?.requestAudioFocus(req) ?: AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        @Suppress("DEPRECATION")
        return audioManager?.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            ?: AudioManager.AUDIOFOCUS_REQUEST_FAILED
    }

    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }; audioFocusRequest = null
        } else { @Suppress("DEPRECATION") audioManager?.abandonAudioFocus(this) }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.notif_channel_desc); setShowBadge(false) }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val sessionToken = mediaSession?.sessionToken
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val playing = state == PlayState.PLAYING
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle(currentTrack?.displayTitle ?: getString(R.string.no_track))
            .setContentText(currentTrack?.displayArtist ?: "")
            .setContentIntent(pi).setOnlyAlertOnce(true).setOngoing(playing)
        if (sessionToken != null) {
            builder.setStyle(androidx.media.app.NotificationCompat.MediaStyle()
                .setMediaSession(sessionToken).setShowActionsInCompactView(0, 1, 2))
        }
        builder.addAction(R.drawable.ic_prev, "PREV", commandPendingIntent(ACTION_PREV, 1))
        builder.addAction(if (playing) R.drawable.ic_pause else R.drawable.ic_play,
            if (playing) "PAUSE" else "PLAY", commandPendingIntent(ACTION_TOGGLE, 2))
        builder.addAction(R.drawable.ic_next, "NEXT", commandPendingIntent(ACTION_NEXT, 3))
        coverBitmap?.let { builder.setLargeIcon(it) }
        return builder.build()
    }

    private fun commandPendingIntent(action: String, code: Int): PendingIntent {
        val intent = Intent(action).setPackage(packageName)
        return PendingIntent.getBroadcast(this, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun notifyNotification(notif: Notification) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notif)
    }

    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PLAY -> resume(); ACTION_PAUSE -> pause(); ACTION_NEXT -> next()
                ACTION_PREV -> prev(); ACTION_STOP -> stopAndRelease(); ACTION_TOGGLE -> togglePlayPause()
            }
        }
    }

    private fun saveState() { prefs.edit().putLong(KEY_LAST_POSITION, currentPosition()).apply() }

    private fun saveQueueState() {
        val sb = StringBuilder()
        queue.forEachIndexed { i, t -> if (i > 0) sb.append("\n"); sb.append(t.uri.toString()) }
        prefs.edit().putString(KEY_LAST_QUEUE, sb.toString()).putInt(KEY_LAST_INDEX, currentIndex).apply()
    }

    fun getLastSavedPosition(): Long = prefs.getLong(KEY_LAST_POSITION, 0L)
    fun getLastSavedQueue(): List<String> =
        prefs.getString(KEY_LAST_QUEUE, "")?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()
    fun getLastSavedIndex(): Int = prefs.getInt(KEY_LAST_INDEX, -1)
}

fun Long.formatDuration(): String {
    val totalSec = this / 1000; val mm = totalSec / 60; val ss = totalSec % 60
    return String.format(Locale.US, "%02d:%02d", mm, ss)
}
