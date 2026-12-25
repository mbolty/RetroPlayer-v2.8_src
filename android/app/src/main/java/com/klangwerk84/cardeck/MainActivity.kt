package com.klangwerk84.cardeck

import android.app.Activity
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Parcelable
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.klangwerk84.cardeck.audio.DeckAudioController
import com.klangwerk84.cardeck.audio.SynthAndFoleyGenerator
import com.klangwerk84.cardeck.model.AnalogEffectsState
import com.klangwerk84.cardeck.model.DeckCatalog
import com.klangwerk84.cardeck.model.DeckView
import com.klangwerk84.cardeck.model.RepeatMode
import com.klangwerk84.cardeck.model.StorageListing
import com.klangwerk84.cardeck.model.Track
import com.klangwerk84.cardeck.storage.MusicLibraryRepository
import com.klangwerk84.cardeck.ui.DeckChassisView
import com.klangwerk84.cardeck.ui.EqualizerFxView
import com.klangwerk84.cardeck.ui.LibraryScreenView
import com.klangwerk84.cardeck.ui.PlayerDeckView
import com.klangwerk84.cardeck.ui.RetroTheme
import kotlin.random.Random

/**
 * Actividad principal 100% nativa de 80sPlayer (sin WebView ni JavaScript).
 *
 * Conecta directamente:
 * - [MusicLibraryRepository]: escaneo USB/SD, extracción de portadas y guardado de estado.
 * - [DeckAudioController]: motor nativo Media3 ExoPlayer + FFmpeg C++ + DSP 7 bandas + vúmetros.
 * - [PlayerDeckView], [LibraryScreenView] y [EqualizerFxView]: interfaz retro hardware-accelerated.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var repository: MusicLibraryRepository
    private lateinit var audioController: DeckAudioController

    private lateinit var rootContainer: FrameLayout
    private lateinit var chassisView: DeckChassisView
    private lateinit var playerDeckView: PlayerDeckView
    private lateinit var libraryScreenView: LibraryScreenView
    private lateinit var equalizerFxView: EqualizerFxView
    private var splashView: CassetteSplashView? = null
    private var splashDismissed = false
    private var splashStartMs = 0L

    // Estado vivo del autorradio
    private var tracks: List<Track> = DeckCatalog.BUILTIN_80S_TRACKS
    private var currentTrack: Track = DeckCatalog.BUILTIN_80S_TRACKS.first()
    private var activeView: DeckView = DeckView.DECK
    private var eqBands = FloatArray(7) { 0f }
    private var activePresetId = "flat"
    private var effects = AnalogEffectsState()
    private var volume = 0.85f
    private var isMuted = false
    private var shuffle = false
    private var repeatMode = RepeatMode.ALL
    private var nightBrightness = 0.85f
    private var lastCheckpointSaveMs = 0L

    // Control de permisos y selectores externos
    private var systemReceiverRegistered = false
    private var pendingWakeAudioReset = false
    private var pendingPermissionAction: String? = null
    private var pendingAfterSettingsAction: String? = null
    private var pendingRetryUris: List<Uri>? = null

    // -------------------------------------------------------------------------
    // Receptor de eventos de encendido/apagado del coche (ACC OFF / ON)
    // -------------------------------------------------------------------------

    private val systemPowerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF,
                Intent.ACTION_SHUTDOWN,
                "android.intent.action.QUICKBOOT_POWEROFF",
                "com.htc.intent.action.QUICKBOOT_POWEROFF" -> {
                    pendingWakeAudioReset = true
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    audioController.suspendForHardwareSleep()
                }
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    audioController.pause()
                }
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> {
                    if (pendingWakeAudioReset) {
                        pendingWakeAudioReset = false
                        audioController.wakeFromHardwareSleep()
                    }
                    applyCarLightsScreenBrightness(resources.configuration)
                }
                Intent.ACTION_CONFIGURATION_CHANGED,
                UiModeManager.ACTION_ENTER_CAR_MODE,
                UiModeManager.ACTION_EXIT_CAR_MODE,
                "android.app.action.NIGHT_MODE_CHANGED" -> {
                    // El autorradio cambió de modo día/noche al encender o apagar las luces del vehículo
                    applyCarLightsScreenBrightness(resources.configuration)
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Launchers de permisos y selectores de archivos / carpetas Android
    // -------------------------------------------------------------------------

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val action = pendingPermissionAction
            pendingPermissionAction = null
            syncStoragePermissionUi()
            when (action) {
                ACTION_SCAN -> {
                    if (repository.hasBasicAudioPermission() || repository.hasAllFilesAccess()) {
                        startDeviceScan()
                    } else {
                        libraryScreenView.setImportStatus(false, "Concede permiso de almacenamiento/audio para escanear USB y memoria.")
                    }
                }
                ACTION_REQUEST_ALL_ACCESS -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                        launchAllFilesSettings(ACTION_REFRESH_BROWSER)
                    } else {
                        syncStoragePermissionUi()
                    }
                }
                ACTION_RETRY_PICK -> {
                    val uris = pendingRetryUris
                    pendingRetryUris = null
                    if (!uris.isNullOrEmpty()) {
                        libraryScreenView.setImportStatus(true, "Importando archivos...")
                        repository.importPickedUrisAsync(uris)
                    }
                }
            }
        }

    private val folderTreeLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val treeUri = result.data?.data
            if (result.resultCode != Activity.RESULT_OK || treeUri == null) return@registerForActivityResult
            try {
                contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            libraryScreenView.setImportStatus(true, "Leyendo carpeta seleccionada...")
            repository.importFromDocumentTreeAsync(treeUri)
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uris = extractUrisFromResult(result.data)
            if (uris.isNotEmpty()) {
                libraryScreenView.setImportStatus(true, "Importando pistas seleccionadas...")
                repository.importPickedUrisAsync(uris)
            } else if (result.resultCode == Activity.RESULT_OK) {
                libraryScreenView.setImportStatus(false, "El selector externo no devolvió archivos. Usa EXPLORAR CARPETAS.")
            }
        }

    // -------------------------------------------------------------------------
    // Ciclo de vida principal
    // -------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyImmersiveFullscreen()
        applyCarLightsScreenBrightness(resources.configuration)

        repository = MusicLibraryRepository(this)
        audioController = DeckAudioController(this)

        // Cargamos ajustes guardados del usuario y pistas locales previas
        val savedSettings = repository.loadDeckSettings()
        eqBands = savedSettings.eqBands
        activePresetId = savedSettings.activePresetId
        effects = savedSettings.effects
        volume = savedSettings.volume
        isMuted = savedSettings.isMuted
        shuffle = savedSettings.shuffle
        repeatMode = savedSettings.repeatMode
        nightBrightness = savedSettings.nightBrightness
        tracks = repository.getAllTracks()

        // Construimos la jerarquía de vistas nativas dentro del chasis aluminio + nogal
        buildNativeDeckUi()
        wireCallbacks()

        // Restauramos punto exacto de reproducción si existía (pista + segundo)
        val checkpoint = repository.loadPlaybackCheckpoint()
        val restoredTrack = checkpoint?.let { cp -> tracks.firstOrNull { it.id == cp.trackId } }
        currentTrack = restoredTrack ?: tracks.first()
        val startPosSec = if (restoredTrack != null) checkpoint.positionSec else 0.0
        val autoResume = restoredTrack != null && checkpoint.wasPlaying

        applyAllAudioSettings()
        refreshAllUiStates()

        audioController.loadTrack(currentTrack, autoPlay = autoResume, startAtSec = startPosSec)
        repository.repairMissingCoversAsync()
        handleIncomingExternalIntent(intent)

        registerCarPowerReceiver()
        dismissSplashOverlay(minDisplayMs = 600L)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (activeView != DeckView.DECK) {
                    navigateTo(DeckView.DECK)
                } else {
                    moveTaskToBack(true)
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        applyCarLightsScreenBrightness(resources.configuration)
        if (pendingWakeAudioReset) {
            pendingWakeAudioReset = false
            audioController.wakeFromHardwareSleep()
        }
        syncStoragePermissionUi()
        if (pendingAfterSettingsAction != null &&
            (repository.hasAllFilesAccess() || repository.hasBasicAudioPermission())
        ) {
            val action = pendingAfterSettingsAction
            pendingAfterSettingsAction = null
            if (action == ACTION_SCAN) startDeviceScan()
        }
    }

    override fun onPause() {
        super.onPause()
        repository.savePlaybackCheckpoint(
            trackId = currentTrack.id,
            positionSec = audioController.getPositionSec(),
            wasPlaying = audioController.isPlaying(),
            flushSync = true
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingExternalIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Actualización instantánea si el autorradio cambia uiMode al detectar luces ON/OFF
        applyCarLightsScreenBrightness(newConfig)
        applyImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    override fun onDestroy() {
        repository.savePlaybackCheckpoint(
            trackId = currentTrack.id,
            positionSec = audioController.getPositionSec(),
            wasPlaying = audioController.isPlaying(),
            flushSync = true
        )
        splashView?.stop()
        splashView = null
        if (systemReceiverRegistered) {
            try { unregisterReceiver(systemPowerReceiver) } catch (_: Exception) {}
            systemReceiverRegistered = false
        }
        audioController.destroy()
        repository.shutdown()
        try { stopService(Intent(this, AudioPlaybackService::class.java)) } catch (_: Exception) {}
        super.onDestroy()
    }

    // -------------------------------------------------------------------------
    // Construcción de la interfaz nativa (0% WebView)
    // -------------------------------------------------------------------------

    private fun buildNativeDeckUi() {
        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(RetroTheme.WINDOW_BG)
        }

        chassisView = DeckChassisView(this)
        val stageFrame = FrameLayout(this)

        playerDeckView = PlayerDeckView(this)
        libraryScreenView = LibraryScreenView(this).apply { visibility = View.GONE }
        equalizerFxView = EqualizerFxView(this).apply { visibility = View.GONE }

        val match = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        stageFrame.addView(playerDeckView, match)
        stageFrame.addView(libraryScreenView, match)
        stageFrame.addView(equalizerFxView, match)

        chassisView.addView(stageFrame, match)
        rootContainer.addView(chassisView, match)

        // Overlay de arranque inmediato (se desvanece tras ~600 ms)
        val splash = CassetteSplashView(this).also { it.start() }
        rootContainer.addView(splash, match)
        splashView = splash
        splashStartMs = SystemClock.elapsedRealtime()

        setContentView(rootContainer)
    }

    private fun wireCallbacks() {
        playerDeckView.setVuProvider { audioController.sampleVuLevels() }

        // Callbacks del Deck principal
        playerDeckView.callbacks = object : PlayerDeckView.Callbacks {
            override fun onTogglePlay() {
                if (audioController.isPlaying()) {
                    SynthAndFoleyGenerator.playMechanicalStopClack(effects.mechanicalSounds)
                    audioController.pause()
                } else {
                    SynthAndFoleyGenerator.playMechanicalPlayClunk(effects.mechanicalSounds)
                    audioController.play()
                }
            }

            override fun onPrev() {
                SynthAndFoleyGenerator.playMotorSeekWhir(effects.mechanicalSounds)
                playPreviousTrack()
            }

            override fun onNext() {
                SynthAndFoleyGenerator.playMotorSeekWhir(effects.mechanicalSounds)
                playNextTrack(fromUser = true)
            }

            override fun onSeek(seconds: Double) {
                SynthAndFoleyGenerator.playMotorSeekWhir(effects.mechanicalSounds)
                audioController.seekTo(seconds)
            }

            override fun onToggleShuffle() {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                shuffle = !shuffle
                persistSettings()
                playerDeckView.updateTransportModes(shuffle, repeatMode)
            }

            override fun onCycleRepeat() {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                repeatMode = when (repeatMode) {
                    RepeatMode.OFF -> RepeatMode.ALL
                    RepeatMode.ALL -> RepeatMode.ONE
                    RepeatMode.ONE -> RepeatMode.OFF
                }
                persistSettings()
                playerDeckView.updateTransportModes(shuffle, repeatMode)
            }

            override fun onChangeVolume(volume: Float) {
                this@MainActivity.volume = volume.coerceIn(0f, 1f)
                if (this@MainActivity.volume > 0f) isMuted = false
                audioController.applyVolume(this@MainActivity.volume, isMuted)
                playerDeckView.updateVolume(this@MainActivity.volume, isMuted)
                persistSettings()
            }

            override fun onToggleMute() {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                isMuted = !isMuted
                audioController.applyVolume(volume, isMuted)
                playerDeckView.updateVolume(volume, isMuted)
                persistSettings()
            }

            override fun onNavigate(view: DeckView) {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                navigateTo(view)
            }
        }

        // Callbacks de Biblioteca y Explorador USB
        libraryScreenView.callbacks = object : LibraryScreenView.Callbacks {
            override fun onBackToDeck() {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                navigateTo(DeckView.DECK)
            }

            override fun onSelectTrack(track: Track) {
                SynthAndFoleyGenerator.playCassetteInsertSound(effects.mechanicalSounds)
                selectAndPlayTrack(track)
                navigateTo(DeckView.DECK)
            }

            override fun onDeleteTrack(trackId: String) {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                tracks = repository.deleteCustomTrack(trackId)
                if (currentTrack.id == trackId) {
                    currentTrack = tracks.first()
                    audioController.loadTrack(currentTrack, autoPlay = false, startAtSec = 0.0)
                    playerDeckView.bindTrack(currentTrack)
                    playerDeckView.updateProgress(0.0, currentTrack.durationSec.toDouble())
                }
                libraryScreenView.setTracks(tracks, currentTrack.id, audioController.isPlaying())
            }

            override fun onPickAudioFiles() {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                launchAudioPicker()
            }

            override fun onPickMusicFolder() {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                launchFolderTreePicker()
            }

            override fun onScanDevice() {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                if (repository.hasBasicAudioPermission() || repository.hasAllFilesAccess()) {
                    startDeviceScan()
                } else {
                    pendingPermissionAction = ACTION_SCAN
                    permissionLauncher.launch(repository.requiredAudioPermissions())
                }
            }

            override fun onRequestStorageAccess() {
                requestAllFilesAccessInternal(ACTION_REFRESH_BROWSER)
            }

            override fun onRequestBasicPermission() {
                pendingPermissionAction = ACTION_REFRESH_BROWSER
                permissionLauncher.launch(repository.requiredAudioPermissions())
            }

            override fun onListDirectory(path: String): StorageListing {
                return repository.listStorageDirectory(path)
            }

            override fun onImportPaths(paths: List<String>) {
                libraryScreenView.setImportStatus(true, "Leyendo pistas seleccionadas...")
                repository.importFromPathsAsync(paths)
            }
        }

        // Callbacks de EQ & FX Analógicos
        equalizerFxView.callbacks = object : EqualizerFxView.Callbacks {
            override fun onBackToDeck() {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                navigateTo(DeckView.DECK)
            }

            override fun onChangeBand(bandIndex: Int, db: Float) {
                if (bandIndex in 0 until 7) {
                    eqBands[bandIndex] = db.coerceIn(-12f, 12f)
                    activePresetId = "custom"
                    audioController.applyEqBands(eqBands)
                    equalizerFxView.bindState(eqBands, activePresetId, effects, nightBrightness)
                    persistSettings()
                }
            }

            override fun onSelectPreset(presetId: String) {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                val preset = DeckCatalog.CLASSIC_80S_PRESETS.firstOrNull { it.id == presetId } ?: return
                eqBands = preset.bandsDb.copyOf()
                activePresetId = preset.id
                audioController.applyEqBands(eqBands)
                equalizerFxView.bindState(eqBands, activePresetId, effects, nightBrightness)
                persistSettings()
            }

            override fun onResetEq() {
                SynthAndFoleyGenerator.playTactileButtonClick(effects.mechanicalSounds)
                eqBands = FloatArray(7) { 0f }
                activePresetId = "flat"
                audioController.applyEqBands(eqBands)
                equalizerFxView.bindState(eqBands, activePresetId, effects, nightBrightness)
                persistSettings()
            }

            override fun onChangeEffects(next: AnalogEffectsState) {
                SynthAndFoleyGenerator.playTactileButtonClick(next.mechanicalSounds)
                effects = next
                audioController.applyEffects(effects)
                equalizerFxView.bindState(eqBands, activePresetId, effects, nightBrightness)
                persistSettings()
            }

            override fun onChangeNightBrightness(value: Float) {
                nightBrightness = value.coerceIn(0.18f, 1f)
                chassisView.setNightBrightness(nightBrightness)
                playerDeckView.updateNightBrightness(nightBrightness)
                persistSettings()
            }
        }

        // Listener del controlador de audio Media3
        audioController.listener = object : DeckAudioController.Listener {
            override fun onPlaybackStateChanged(isPlaying: Boolean) {
                playerDeckView.updatePlaybackState(isPlaying)
                libraryScreenView.setTracks(tracks, currentTrack.id, isPlaying)
                if (isPlaying) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            override fun onPositionChanged(positionSec: Double, durationSec: Double) {
                playerDeckView.updateProgress(positionSec, durationSec)
                val now = SystemClock.elapsedRealtime()
                if (audioController.isPlaying() && now - lastCheckpointSaveMs >= 2000L) {
                    lastCheckpointSaveMs = now
                    repository.savePlaybackCheckpoint(currentTrack.id, positionSec, wasPlaying = true, flushSync = false)
                }
            }

            override fun onTrackEnded() {
                when (repeatMode) {
                    RepeatMode.ONE -> {
                        audioController.seekTo(0.0)
                        audioController.play()
                    }
                    RepeatMode.ALL -> playNextTrack(fromUser = false)
                    RepeatMode.OFF -> {
                        val idx = tracks.indexOfFirst { it.id == currentTrack.id }
                        if (idx >= 0 && idx < tracks.lastIndex) {
                            playNextTrack(fromUser = false)
                        }
                    }
                }
            }

            override fun onPlaybackError(message: String?) {
                playerDeckView.setPlaybackError(message)
            }

            override fun onExternalTransportNext() {
                playNextTrack(fromUser = true)
            }

            override fun onExternalTransportPrev() {
                playPreviousTrack()
            }

            override fun onCheckpointRequested(trackId: String, positionSec: Double, wasPlaying: Boolean, flushSync: Boolean) {
                repository.savePlaybackCheckpoint(trackId, positionSec, wasPlaying, flushSync)
            }
        }

        // Listener del repositorio USB / Biblioteca
        repository.listener = object : MusicLibraryRepository.Listener {
            override fun onScanProgress(message: String) {
                libraryScreenView.setImportStatus(true, message)
            }

            override fun onTracksImported(newTracks: List<Track>, fullList: List<Track>) {
                tracks = fullList
                val firstNew = newTracks.firstOrNull()
                libraryScreenView.setImportStatus(
                    false,
                    "${newTracks.size} ${if (newTracks.size == 1) "pista importada" else "pistas importadas"} correctamente."
                )
                if (firstNew != null) {
                    SynthAndFoleyGenerator.playCassetteInsertSound(effects.mechanicalSounds)
                    selectAndPlayTrack(firstNew)
                } else {
                    libraryScreenView.setTracks(tracks, currentTrack.id, audioController.isPlaying())
                }
            }

            override fun onImportError(message: String) {
                libraryScreenView.setImportStatus(false, message)
            }

            override fun onCoverRepaired(trackId: String, coverPath: String) {
                tracks = repository.getAllTracks()
                tracks.firstOrNull { it.id == trackId }?.let { updated ->
                    if (currentTrack.id == trackId) {
                        currentTrack = updated
                    }
                    playerDeckView.refreshCoverIfMatches(trackId, updated)
                }
                libraryScreenView.setTracks(tracks, currentTrack.id, audioController.isPlaying())
                libraryScreenView.notifyTrackCoverUpdated(trackId)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Lógica de navegación y control de lista de reproducción
    // -------------------------------------------------------------------------

    private fun navigateTo(view: DeckView) {
        activeView = view
        playerDeckView.visibility = if (view == DeckView.DECK) View.VISIBLE else View.GONE
        libraryScreenView.visibility = if (view == DeckView.LIBRARY) View.VISIBLE else View.GONE
        equalizerFxView.visibility = if (view == DeckView.EQ_FX) View.VISIBLE else View.GONE
        if (view == DeckView.LIBRARY) {
            syncStoragePermissionUi()
            libraryScreenView.setTracks(tracks, currentTrack.id, audioController.isPlaying())
        } else if (view == DeckView.EQ_FX) {
            equalizerFxView.bindState(eqBands, activePresetId, effects, nightBrightness)
        }
    }

    private fun selectAndPlayTrack(track: Track) {
        currentTrack = track
        playerDeckView.bindTrack(track)
        audioController.loadTrack(track, autoPlay = true, startAtSec = 0.0)
        libraryScreenView.setTracks(tracks, currentTrack.id, isPlaying = true)
    }

    private fun playNextTrack(fromUser: Boolean) {
        if (tracks.isEmpty()) return
        val nextTrack = if (shuffle && tracks.size > 1) {
            val candidates = tracks.filter { it.id != currentTrack.id }
            candidates[Random.nextInt(candidates.size)]
        } else {
            val idx = tracks.indexOfFirst { it.id == currentTrack.id }
            if (idx < 0) tracks.first() else tracks[(idx + 1) % tracks.size]
        }
        if (fromUser || nextTrack.id != currentTrack.id || repeatMode == RepeatMode.ALL) {
            selectAndPlayTrack(nextTrack)
        }
    }

    private fun playPreviousTrack() {
        if (tracks.isEmpty()) return
        if (audioController.getPositionSec() > 4.0) {
            audioController.seekTo(0.0)
            return
        }
        val idx = tracks.indexOfFirst { it.id == currentTrack.id }
        val prevIdx = if (idx <= 0) tracks.lastIndex else idx - 1
        selectAndPlayTrack(tracks[prevIdx])
    }

    private fun applyAllAudioSettings() {
        audioController.applyEqBands(eqBands)
        audioController.applyEffects(effects)
        audioController.applyVolume(volume, isMuted)
    }

    private fun refreshAllUiStates() {
        chassisView.setNightBrightness(nightBrightness)
        playerDeckView.bindTrack(currentTrack)
        playerDeckView.updatePlaybackState(audioController.isPlaying())
        playerDeckView.updateTransportModes(shuffle, repeatMode)
        playerDeckView.updateVolume(volume, isMuted)
        playerDeckView.updateNightBrightness(nightBrightness)
        libraryScreenView.setTracks(tracks, currentTrack.id, audioController.isPlaying())
        equalizerFxView.bindState(eqBands, activePresetId, effects, nightBrightness)
        syncStoragePermissionUi()
    }

    private fun persistSettings() {
        repository.saveDeckSettings(
            MusicLibraryRepository.DeckSettings(
                eqBands = eqBands,
                activePresetId = activePresetId,
                effects = effects,
                volume = volume,
                isMuted = isMuted,
                shuffle = shuffle,
                repeatMode = repeatMode,
                nightBrightness = nightBrightness
            )
        )
    }

    // -------------------------------------------------------------------------
    // Escaneo, selectores nativos e intents externos ("Abrir con 80sPlayer")
    // -------------------------------------------------------------------------

    private fun startDeviceScan() {
        libraryScreenView.setImportStatus(true, "Escaneando memoria interna y USB...")
        repository.scanDeviceAudioAsync()
    }

    private fun syncStoragePermissionUi() {
        libraryScreenView.updateStorageAccessState(
            hasAllAccess = repository.hasAllFilesAccess(),
            hasBasicPermission = repository.hasBasicAudioPermission()
        )
    }

    private fun launchAllFilesSettings(afterAction: String?) {
        pendingAfterSettingsAction = afterAction
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                })
                return
            } catch (_: Exception) {
            }
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                return
            } catch (_: Exception) {
            }
        }
    }

    private fun requestAllFilesAccessInternal(afterAction: String?) {
        pendingAfterSettingsAction = afterAction
        if (!repository.hasBasicAudioPermission()) {
            pendingPermissionAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                ACTION_REQUEST_ALL_ACCESS
            } else {
                afterAction ?: ACTION_REFRESH_BROWSER
            }
            permissionLauncher.launch(repository.requiredAudioPermissions())
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            launchAllFilesSettings(afterAction)
        }
    }

    private fun findDocumentsUiPackage(): String? {
        for (pkg in listOf("com.google.android.documentsui", "com.android.documentsui")) {
            try {
                val probe = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    setPackage(pkg)
                }
                if (probe.resolveActivity(packageManager) != null) return pkg
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun launchAudioPicker() {
        val docsPkg = findDocumentsUiPackage()
        val primary = if (docsPkg != null) {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                setPackage(docsPkg)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "application/ogg", "application/x-ogg", "application/octet-stream"))
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
        } else {
            Intent.createChooser(
                Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    type = "audio/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                },
                "Seleccionar música"
            )
        }
        try {
            fileChooserLauncher.launch(primary)
        } catch (_: Exception) {
            try {
                fileChooserLauncher.launch(
                    Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                )
            } catch (e: Exception) {
                libraryScreenView.setImportStatus(false, e.message ?: "No se pudo abrir el selector de archivos")
            }
        }
    }

    private fun launchFolderTreePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        findDocumentsUiPackage()?.let { intent.setPackage(it) }
        try {
            folderTreeLauncher.launch(intent)
        } catch (_: Exception) {
            try {
                folderTreeLauncher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
            } catch (_: Exception) {
                libraryScreenView.setImportStatus(false, "Este dispositivo no incluye selector de carpetas. Usa EXPLORAR CARPETAS.")
            }
        }
    }

    private fun handleIncomingExternalIntent(incoming: Intent?) {
        if (incoming == null) return
        val action = incoming.action ?: return
        if (action != Intent.ACTION_VIEW && action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = extractUrisFromResult(incoming)
        if (uris.isNotEmpty()) {
            incoming.action = null
            libraryScreenView.setImportStatus(true, "Cargando pista externa...")
            repository.importPickedUrisAsync(uris)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractUrisFromResult(data: Intent?): List<Uri> {
        if (data == null) return emptyList()
        val uris = LinkedHashSet<Uri>()

        fun addAny(value: Any?) {
            when (value) {
                is Uri -> uris.add(value)
                is String -> {
                    val trimmed = value.trim()
                    if (trimmed.startsWith("/")) uris.add(Uri.fromFile(java.io.File(trimmed)))
                    else if (trimmed.startsWith("file://") || trimmed.startsWith("content://")) uris.add(Uri.parse(trimmed))
                }
                is ArrayList<*> -> value.forEach { addAny(it) }
                is Array<*> -> value.forEach { addAny(it) }
                is Parcelable -> if (value is Bundle) {
                    for (k in value.keySet()) addAny(value.get(k))
                }
            }
        }

        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { uris.add(it) }
                clip.getItemAt(i).text?.toString()?.let { addAny(it) }
            }
        }
        data.data?.let { uris.add(it) }
        if (uris.isEmpty()) data.dataString?.let { addAny(it) }
        try { data.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) } } catch (_: Exception) {}
        try { data.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) } } catch (_: Exception) {}
        data.extras?.let { ex ->
            for (k in ex.keySet()) {
                try { addAny(ex.get(k)) } catch (_: Exception) {}
            }
        }
        return uris.toList()
    }

    private fun registerCarPowerReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SHUTDOWN)
            addAction("android.intent.action.QUICKBOOT_POWEROFF")
            addAction("com.htc.intent.action.QUICKBOOT_POWEROFF")
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            addAction(UiModeManager.ACTION_ENTER_CAR_MODE)
            addAction(UiModeManager.ACTION_EXIT_CAR_MODE)
            addAction("android.app.action.NIGHT_MODE_CHANGED")
        }
        ContextCompat.registerReceiver(this, systemPowerReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        systemReceiverRegistered = true
    }

    /**
     * Detecta si el autorradio ha activado el modo nocturno por señal de luces del vehículo (ILL / CAN-Bus)
     * y ajusta el brillo de la pantalla de esta ventana al 50% (luces ON) o al 100% (luces OFF),
     * sin modificar nunca la iluminación de los vúmetros ([VuMeterView]).
     */
    private fun applyCarLightsScreenBrightness(config: Configuration) {
        val nightMask = config.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val lightsOn = when (nightMask) {
            Configuration.UI_MODE_NIGHT_YES -> true
            Configuration.UI_MODE_NIGHT_NO -> false
            else -> {
                val uiModeMgr = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
                uiModeMgr?.nightMode == UiModeManager.MODE_NIGHT_YES
            }
        }
        val targetBrightness = if (lightsOn) CAR_LIGHTS_ON_BRIGHTNESS else CAR_LIGHTS_OFF_BRIGHTNESS
        val lp = window.attributes
        if (lp.screenBrightness != targetBrightness) {
            lp.screenBrightness = targetBrightness
            window.attributes = lp
        }
    }

    private fun dismissSplashOverlay(minDisplayMs: Long) {
        if (splashDismissed) return
        val splash = splashView ?: return
        val elapsed = SystemClock.elapsedRealtime() - splashStartMs
        val waitMs = (minDisplayMs - elapsed).coerceAtLeast(0L)
        if (waitMs > 0L) {
            splash.postDelayed({ dismissSplashOverlay(0L) }, waitMs)
            return
        }
        splashDismissed = true
        splash.animate()
            .alpha(0f)
            .setDuration(260L)
            .withEndAction {
                splash.stop()
                rootContainer.removeView(splash)
                splashView = null
            }
            .start()
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    companion object {
        private const val ACTION_SCAN = "scan"
        private const val ACTION_RETRY_PICK = "retry_pick"
        private const val ACTION_REFRESH_BROWSER = "refresh_browser"
        private const val ACTION_REQUEST_ALL_ACCESS = "request_all_access"
        private const val CAR_LIGHTS_ON_BRIGHTNESS = 0.50f
        private const val CAR_LIGHTS_OFF_BRIGHTNESS = 1.00f
    }
}
