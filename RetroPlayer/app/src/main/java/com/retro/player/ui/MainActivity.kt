package com.retro.player.ui

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.retro.player.R
import com.retro.player.Track
import com.retro.player.eq.SpectrumView
import com.retro.player.service.MusicService
import com.retro.player.service.formatDuration
import com.retro.player.storage.CoverExtractor
import com.retro.player.storage.MusicScanner
import com.retro.player.storage.SafManager
import com.retro.player.usb.UsbHotplugDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), MusicService.Listener, UsbHotplugDetector.Listener {

    companion object { private const val TAG = "MainActivity" }

    private lateinit var scanner: MusicScanner
    private lateinit var coverExtractor: CoverExtractor
    private lateinit var safManager: SafManager
    private lateinit var usbDetector: UsbHotplugDetector

    private var service: MusicService? = null
    private var bound = false
    private var permissionGranted = false
    private var libraryInitialized = false

    private lateinit var coverArt: ImageView
    private lateinit var titleText: TextView
    private lateinit var artistText: TextView
    private lateinit var elapsedText: TextView
    private lateinit var durationText: TextView
    private lateinit var progressBar: SeekBar
    private lateinit var trackCounter: TextView
    private lateinit var statusFlags: TextView
    private lateinit var sourceIndicator: TextView
    private lateinit var eqStatus: TextView
    private lateinit var spectrumView: SpectrumView
    private lateinit var permissionOverlay: View
    private lateinit var btnGrant: Button
    private lateinit var btnGrantManageStorage: Button
    private lateinit var btnPlayPause: Button
    private lateinit var btnPrev: Button
    private lateinit var btnNext: Button
    private lateinit var btnShuffle: Button
    private lateinit var btnRepeat: Button
    private lateinit var btnFiles: Button
    private lateinit var btnQueue: Button
    private lateinit var btnSearch: Button
    private lateinit var btnEq: Button
    private lateinit var btnSaf: Button

    private var userSeeking = false
    private var updateJob: Job? = null
    private var coverLoadJob: Job? = null
    private var libraryScanJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main)
    private var lastLoadedCoverToken: Long = 0L

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = (binder as? MusicService.LocalBinder)?.service ?: return
            service = s; bound = true; s.listener = this@MainActivity
            maybeInitializeLibrary()
            val trk = s.currentTrack
            onTrackChanged(trk, s.queueIndex, s.queueSize)
            onStateChanged(s.state, s.currentPosition(), s.duration())
            if (trk != null) loadCoverAsync(trk, s.coverTokenForCurrentTrack())
        }
        override fun onServiceDisconnected(name: ComponentName?) { service = null; bound = false }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        // Notification and microphone permissions are optional; only audio-storage
        // access (or a persisted SAF tree) may unlock automatic library scanning.
        permissionGranted = hasAnyAccess() || safManager.persistedTrees().isNotEmpty()
        if (permissionGranted) hidePermissionOverlay() else showPermissionOverlay()
        maybeInitializeLibrary()
    }

    private val openExplorerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && bound) {
            val list = if (Build.VERSION.SDK_INT >= 33) {
                result.data?.getParcelableArrayListExtra("tracks", Track::class.java)
            } else { @Suppress("DEPRECATION") result.data?.getParcelableArrayListExtra("tracks") }
            val index = result.data?.getIntExtra("index", 0) ?: 0
            if (list != null && list.isNotEmpty()) {
                service?.setQueue(list, index)
                loadCoverAsync(list[index], service?.coverTokenForCurrentTrack() ?: 0L)
            }
        }
    }

    private val openQueueLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && bound) {
            when (result.data?.getStringExtra("action")) {
                "play_at" -> {
                    val pos = result.data?.getIntExtra("position", -1) ?: -1
                    if (pos >= 0) service?.setQueue(service?.getQueue() ?: emptyList(), pos)
                }
                "remove" -> {
                    val pos = result.data?.getIntExtra("position", -1) ?: -1
                    if (pos >= 0) service?.removeFromQueue(pos)
                }
            }
        }
    }

    private val openSafTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            if (safManager.addTree(uri)) {
                permissionGranted = true
                hidePermissionOverlay()
                libraryInitialized = false
                maybeInitializeLibrary()
            } else {
                Log.w(TAG, "No se pudo conservar el permiso SAF para $uri")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        scanner = MusicScanner(this)
        coverExtractor = CoverExtractor(this)
        safManager = SafManager(this)
        usbDetector = UsbHotplugDetector(this)
        enableFullscreen()
        bindViews()
        setupListeners()
        startService(Intent(this, MusicService::class.java))
        ensurePermission()
        handleIncomingIntent(intent)
    }

    private fun enableFullscreen() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(false)
                val controller = window.insetsController
                if (controller != null) {
                    controller.hide(android.view.WindowInsets.Type.systemBars())
                    controller.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                    android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                    android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
            }
            window.attributes = window.attributes.apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        } catch (e: Exception) { Log.w(TAG, "enableFullscreen: ${e.message}") }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableFullscreen()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIncomingIntent(intent) }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val title = intent.getStringExtra(MusicService.EXTRA_TITLE) ?: ""
        val artist = intent.getStringExtra(MusicService.EXTRA_ARTIST) ?: ""
        startService(Intent(this, MusicService::class.java).apply {
            action = MusicService.ACTION_PLAY_URI
            putExtra(MusicService.EXTRA_URI, uri.toString())
            putExtra(MusicService.EXTRA_TITLE, title)
            putExtra(MusicService.EXTRA_ARTIST, artist)
        })
    }

    private fun bindViews() {
        coverArt = findViewById(R.id.coverArt)
        titleText = findViewById(R.id.titleText)
        artistText = findViewById(R.id.artistText)
        elapsedText = findViewById(R.id.elapsedText)
        durationText = findViewById(R.id.durationText)
        progressBar = findViewById(R.id.progressBar)
        trackCounter = findViewById(R.id.trackCounter)
        statusFlags = findViewById(R.id.statusFlags)
        sourceIndicator = findViewById(R.id.sourceIndicator)
        eqStatus = findViewById(R.id.eqStatus)
        spectrumView = findViewById(R.id.spectrumView)
        permissionOverlay = findViewById(R.id.permissionOverlay)
        btnGrant = findViewById(R.id.btnGrantPermission)
        btnGrantManageStorage = findViewById(R.id.btnGrantManageStorage)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnShuffle = findViewById(R.id.btnShuffle)
        btnRepeat = findViewById(R.id.btnRepeat)
        btnFiles = findViewById(R.id.btnFiles)
        btnQueue = findViewById(R.id.btnQueue)
        btnSearch = findViewById(R.id.btnSearch)
        btnEq = findViewById(R.id.btnEq)
        btnSaf = findViewById(R.id.btnSaf)
    }

    private fun setupListeners() {
        btnPlayPause.setOnClickListener { service?.togglePlayPause() }
        btnNext.setOnClickListener { service?.next() }
        btnPrev.setOnClickListener { service?.prev() }
        btnShuffle.setOnClickListener { service?.toggleShuffle(); refreshToggles() }
        btnRepeat.setOnClickListener { service?.toggleRepeat(); refreshToggles() }
        btnFiles.setOnClickListener { openExplorerLauncher.launch(Intent(this, FileExplorerActivity::class.java)) }
        btnQueue.setOnClickListener { openQueueLauncher.launch(Intent(this, QueueActivity::class.java)) }
        btnSearch.setOnClickListener {
            openExplorerLauncher.launch(
                Intent(this, FileExplorerActivity::class.java).apply { putExtra("mode", "search") })
        }
        btnEq.setOnClickListener { startActivity(Intent(this, EqualizerActivity::class.java)) }
        btnSaf.setOnClickListener { openSafTreeLauncher.launch(null) }
        btnGrant.setOnClickListener { ensurePermission(force = true) }
        btnGrantManageStorage.setOnClickListener { requestManageStorage() }

        progressBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) { val d = service?.duration() ?: 0L; elapsedText.text = (d * progress / 100).formatDuration() }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { userSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                userSeeking = false
                val d = service?.duration() ?: 0L
                service?.seekTo(d * (sb?.progress ?: 0) / 100)
            }
        })
    }

    private fun requestManageStorage() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .setData(Uri.parse("package:$packageName"))
                startActivity(intent)
            } catch (e: Exception) {
                val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                startActivity(intent)
            }
        }
    }

    private fun refreshToggles() {
        val s = service ?: return
        btnShuffle.isActivated = s.shuffle
        btnRepeat.isActivated = s.repeatMode != MusicService.RepeatMode.OFF
        val sb = StringBuilder()
        if (s.shuffle) sb.append("SHUF ")
        sb.append(when (s.repeatMode) {
            MusicService.RepeatMode.OFF -> "RPT·OFF"
            MusicService.RepeatMode.ALL -> "RPT·ALL"
            MusicService.RepeatMode.ONE -> "RPT·ONE"
        })
        statusFlags.text = sb.toString()
    }

    override fun onStart() {
        super.onStart()
        if (!bound) bindService(Intent(this, MusicService::class.java), connection, Context.BIND_AUTO_CREATE)
        usbDetector.start(this); startUpdateLoop()
    }

    override fun onStop() {
        super.onStop()
        updateJob?.cancel(); usbDetector.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (bound) { service?.listener = null; unbindService(connection); bound = false }
        coverLoadJob?.cancel()
        libraryScanJob?.cancel()
    }

    override fun onResume() {
        super.onResume()
        // Si el usuario concedió MANAGE_EXTERNAL_STORAGE desde Settings, re-inicializar
        val accessNow = hasAnyAccess() ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) ||
            safManager.persistedTrees().isNotEmpty()
        if (accessNow && !permissionGranted) {
            permissionGranted = true
            hidePermissionOverlay()
            libraryInitialized = false
            maybeInitializeLibrary()
        }
    }

    private fun startUpdateLoop() {
        updateJob?.cancel()
        updateJob = scope.launch {
            while (isActive) {
                delay(200)
                val s = service ?: continue
                if (!userSeeking) {
                    val pos = s.currentPosition(); val dur = s.duration()
                    if (dur > 0) progressBar.progress = (pos * 100 / dur).toInt()
                    elapsedText.text = pos.formatDuration(); durationText.text = dur.formatDuration()
                }
                refreshToggles()
            }
        }
    }

    override fun onStateChanged(state: MusicService.PlayState, position: Long, duration: Long) {
        runOnUiThread {
            when (state) {
                MusicService.PlayState.PLAYING -> {
                    btnPlayPause.text = "PAUSE"
                    btnPlayPause.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_pause, 0, 0)
                    spectrumView.setMode(SpectrumView.Mode.PLAYING); eqStatus.text = "PLAY"
                }
                MusicService.PlayState.PAUSED -> {
                    btnPlayPause.text = "PLAY"
                    btnPlayPause.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_play, 0, 0)
                    spectrumView.setMode(SpectrumView.Mode.PAUSED); eqStatus.text = "PAUSE"
                }
                MusicService.PlayState.INTERRUPTED -> {
                    btnPlayPause.text = "PLAY"
                    btnPlayPause.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_play, 0, 0)
                    spectrumView.setMode(SpectrumView.Mode.PAUSED); eqStatus.text = "INTERRUPT"
                }
                MusicService.PlayState.PREPARING -> {
                    btnPlayPause.text = "LOAD"
                    spectrumView.setMode(SpectrumView.Mode.PAUSED); eqStatus.text = "LOADING"
                }
                MusicService.PlayState.IDLE -> {
                    btnPlayPause.text = "PLAY"
                    btnPlayPause.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_play, 0, 0)
                    spectrumView.setMode(SpectrumView.Mode.IDLE); eqStatus.text = "STANDBY"
                }
                MusicService.PlayState.ENDED -> {
                    btnPlayPause.text = "PLAY"
                    btnPlayPause.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_play, 0, 0)
                    spectrumView.setMode(SpectrumView.Mode.IDLE); eqStatus.text = "ENDED"
                }
            }
            elapsedText.text = position.formatDuration(); durationText.text = duration.formatDuration()
            if (duration > 0 && !userSeeking) progressBar.progress = (position * 100 / duration).toInt()
        }
    }

    override fun onTrackChanged(track: Track?, index: Int, total: Int) {
        runOnUiThread {
            if (track == null) {
                titleText.text = getString(R.string.no_track)
                artistText.text = getString(R.string.no_artist)
                trackCounter.text = "TRK 00/00"; sourceIndicator.text = "—"
                coverArt.setImageResource(R.drawable.ic_cover_placeholder)
            } else {
                titleText.text = track.displayTitle
                artistText.text = track.displayArtist
                trackCounter.text = String.format("TRK %02d/%02d", index + 1, total)
                sourceIndicator.text = when (track.source) {
                    Track.Source.USB -> "USB"; Track.Source.SAF -> "SAF"
                    Track.Source.LOCAL -> "LOCAL"; Track.Source.MEDIASTORE -> "MS"
                }
            }
        }
    }

    override fun onCoverLoaded(bitmap: Bitmap?) {
        runOnUiThread {
            if (bitmap != null) coverArt.setImageBitmap(bitmap)
            else coverArt.setImageResource(R.drawable.ic_cover_placeholder)
        }
    }

    override fun onSpectrumUpdate(level: Float) {
        if (level < 0) spectrumView.setMode(SpectrumView.Mode.IDLE) else spectrumView.pulse(level)
    }

    override fun onQueueChanged(size: Int) {}

    override fun onUsbStateChanged(sources: List<MusicScanner.SourceLocation>) {
        runOnUiThread { sourceIndicator.text = if (sources.any { it.isUsb }) "USB+" else "LOCAL" }
    }

    private fun maybeInitializeLibrary() {
        if (libraryInitialized || !bound || !permissionGranted) return
        libraryInitialized = true
        libraryScanJob?.cancel()
        libraryScanJob = scope.launch(Dispatchers.IO) {
            try {
                val safTrees = safManager.pruneInaccessible()
                val sources = scanner.discoverSources(safTrees)
                var tracks: List<Track> = emptyList()

                // Prefer MediaStore, then direct local storage, then explicitly granted SAF trees.
                sources.firstOrNull { it.isMediaStore }?.let { source ->
                    tracks = scanner.collectTracks(source)
                }
                if (tracks.isEmpty()) {
                    sources.firstOrNull { !it.isUsb && !it.isSaf && !it.isMediaStore }?.let { source ->
                        tracks = scanner.collectTracks(source)
                    }
                }
                if (tracks.isEmpty()) {
                    for (treeUri in safTrees) {
                        val source = sources.firstOrNull { it.isSaf && it.rootUri == treeUri }
                            ?: continue
                        tracks = scanner.collectTracks(source)
                        if (tracks.isNotEmpty()) break
                    }
                }

                if (tracks.isEmpty()) {
                    withContext(Dispatchers.Main) { libraryInitialized = false }
                    return@launch
                }

                // Read heavier metadata for a small initial batch; the rest remain available
                // immediately and can be enriched on demand when a track is selected.
                val initial = tracks.take(100).map { coverExtractor.fillMetadata(it) }
                val completeList = initial + tracks.drop(100)
                withContext(Dispatchers.Main) {
                    if (bound && service != null) {
                        service?.addToQueue(completeList, autoplayIfEmpty = false)
                    } else {
                        libraryInitialized = false
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e(TAG, "Library scan failed", error)
                withContext(Dispatchers.Main) { libraryInitialized = false }
            }
        }
    }

    private fun ensurePermission(force: Boolean = false) {
        val storagePermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

        val hasManageStorage = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()
        permissionGranted = hasAnyAccess() || hasManageStorage ||
            safManager.persistedTrees().isNotEmpty()

        if (permissionGranted) {
            hidePermissionOverlay()
            maybeInitializeLibrary()
            return
        }

        showPermissionOverlay()
        if (force || ContextCompat.checkSelfPermission(this, storagePermission) !=
            PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(storagePermission))
        }
    }

    private fun hasAnyAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun showPermissionOverlay() { permissionOverlay.visibility = View.VISIBLE }
    private fun hidePermissionOverlay() { permissionOverlay.visibility = View.GONE }

    private fun loadCoverAsync(track: Track, token: Long) {
        coverLoadJob?.cancel()
        lastLoadedCoverToken = token
        coverLoadJob = scope.launch(Dispatchers.IO) {
            try {
                val bmp = coverExtractor.extract(track)
                if (token != lastLoadedCoverToken) return@launch
                launch(Dispatchers.Main) {
                    if (token == lastLoadedCoverToken) service?.setCoverBitmap(bmp, token)
                }
            } catch (_: kotlinx.coroutines.CancellationException) {}
        }
    }
}
