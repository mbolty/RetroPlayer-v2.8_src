package com.klangwerk84.cardeck.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.klangwerk84.cardeck.R
import com.klangwerk84.cardeck.model.StorageEntry
import com.klangwerk84.cardeck.model.StorageListing
import com.klangwerk84.cardeck.model.Track
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Pantalla nativa de BIBLIOTECA + EXPLORADOR USB / MEMORIA.
 *
 * Utiliza [RecyclerView] con reciclado de vistas y caché LRU de miniaturas en segundo plano
 * para desplazarse a 60 fps reales incluso con colecciones USB grandes, sin WebView ni DOM lento.
 */
class LibraryScreenView(context: Context) : LinearLayout(context) {

    interface Callbacks {
        fun onBackToDeck()
        fun onSelectTrack(track: Track)
        fun onDeleteTrack(trackId: String)
        fun onPickAudioFiles()
        fun onPickMusicFolder()
        fun onScanDevice()
        fun onRequestStorageAccess()
        fun onRequestBasicPermission()
        fun onListDirectory(path: String): StorageListing
        fun onImportPaths(paths: List<String>)
    }

    var callbacks: Callbacks? = null

    private enum class FilterTab { ALL, BUILTIN, LOCAL }

    private var allTracks: List<Track> = emptyList()
    private var currentTrackId: String = ""
    private var isPlayingNow = false
    private var isImportingNow = false
    private var filterTab = FilterTab.ALL
    private var searchQuery = ""
    private var browserOpen = false
    private var dirData: StorageListing? = null
    private val selectedPaths = LinkedHashSet<String>()

    private val backBtn: DeckKeyButton
    private val headerTitle: TextView
    private val headerSubtitle: TextView
    private val browserToggleBtn: DeckKeyButton
    private val scanBtn: DeckKeyButton
    private val addBtn: DeckKeyButton

    private val permissionBanner: LinearLayout
    private val permissionText: TextView
    private val grantBasicBtn: DeckKeyButton
    private val grantAllBtn: DeckKeyButton

    private val noticeBanner: LinearLayout
    private val noticeText: TextView
    private val noticeFolderBtn: DeckKeyButton

    // Contenedor de Biblioteca normal
    private val libraryContainer: LinearLayout
    private val searchInput: EditText
    private val tabAllBtn: DeckKeyButton
    private val tabBuiltinBtn: DeckKeyButton
    private val tabLocalBtn: DeckKeyButton
    private val tracksRecycler: RecyclerView
    private val tracksAdapter: TrackListAdapter

    // Contenedor del Explorador de USB / Carpetas
    private val browserContainer: LinearLayout
    private val rootsRow: LinearLayout
    private val upDirBtn: DeckKeyButton
    private val pathLabel: TextView
    private val pickAndroidFolderBtn: DeckKeyButton
    private val importSelectedBtn: DeckKeyButton
    private val addWholeFolderBtn: DeckKeyButton
    private val browserRecycler: RecyclerView
    private val browserAdapter: BrowserEntryAdapter

    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbExecutor = Executors.newFixedThreadPool(2)
    private val thumbCache = object : LruCache<String, Bitmap>(64) {}

    init {
        orientation = VERTICAL
        val pad = RetroTheme.dpInt(context, 12f)
        setPadding(pad, pad, pad, pad)

        // =====================================================================
        // CABECERA SUPERIOR DE BIBLIOTECA
        // =====================================================================
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        backBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.BACK
            label = "VOLVER AL DECK"
            textSizeSp = 11.5f
            setOnClickListener {
                if (browserOpen) {
                    setBrowserMode(false)
                } else {
                    callbacks?.onBackToDeck()
                }
            }
        }

        val titleCol = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(RetroTheme.dpInt(context, 10f), 0, RetroTheme.dpInt(context, 8f), 0)
        }
        headerTitle = TextView(context).apply {
            typeface = RetroTheme.FONT_DISPLAY
            textSize = 17f
            setTextColor(RetroTheme.SCREEN_TITLE_TEXT)
            text = "BIBLIOTECA DE CINTAS"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        headerSubtitle = TextView(context).apply {
            typeface = RetroTheme.FONT_MONO
            textSize = 11f
            setTextColor(RetroTheme.SCREEN_SUBTITLE_TEXT)
            text = "5 pistas disponibles"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(headerTitle)
        titleCol.addView(headerSubtitle)

        browserToggleBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.FOLDER_OPEN
            label = "EXPLORAR CARPETAS"
            textSizeSp = 11f
            setOnClickListener {
                if (browserOpen) {
                    loadDirectory(dirData?.currentPath.orEmpty())
                } else {
                    setBrowserMode(true)
                    loadDirectory("")
                }
            }
        }

        scanBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.SCAN
            label = "ESCANEAR USB"
            textSizeSp = 11f
            setOnClickListener { callbacks?.onScanDevice() }
        }

        addBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.ADD
            label = "AÑADIR MÚSICA"
            isActiveKey = true
            textSizeSp = 11f
            setOnClickListener { callbacks?.onPickAudioFiles() }
        }

        val keyH = RetroTheme.dpInt(context, 44f)
        headerRow.addView(backBtn, LayoutParams(RetroTheme.dpInt(context, 138f), keyH))
        headerRow.addView(titleCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(browserToggleBtn, LayoutParams(RetroTheme.dpInt(context, 146f), keyH).apply {
            marginEnd = RetroTheme.dpInt(context, 6f)
        })
        headerRow.addView(scanBtn, LayoutParams(RetroTheme.dpInt(context, 118f), keyH).apply {
            marginEnd = RetroTheme.dpInt(context, 6f)
        })
        headerRow.addView(addBtn, LayoutParams(RetroTheme.dpInt(context, 124f), keyH))

        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // =====================================================================
        // BANNER DE PERMISOS ANDROID (Memoria / USB)
        // =====================================================================
        permissionBanner = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            val pH = RetroTheme.dpInt(context, 10f)
            val pV = RetroTheme.dpInt(context, 7f)
            setPadding(pH, pV, pH, pV)
            background = GradientDrawable().apply {
                setColor(RetroTheme.BANNER_WARN_BG)
                setStroke(RetroTheme.dpInt(context, 1f), RetroTheme.BANNER_WARN_BORDER)
                cornerRadius = RetroTheme.dp(context, 6f)
            }
        }
        permissionText = TextView(context).apply {
            typeface = RetroTheme.FONT_BODY
            textSize = 11.5f
            setTextColor(RetroTheme.BANNER_WARN_TEXT)
            text = "Android requiere permiso de Audio y Acceso a archivos para leer memorias USB sin bloqueos."
        }
        grantBasicBtn = DeckKeyButton(context).apply {
            label = "PERMISO AUDIO"
            textSizeSp = 10.5f
            setOnClickListener { callbacks?.onRequestBasicPermission() }
        }
        grantAllBtn = DeckKeyButton(context).apply {
            label = "CONCEDER ACCESO"
            isActiveKey = true
            textSizeSp = 10.5f
            setOnClickListener { callbacks?.onRequestStorageAccess() }
        }
        permissionBanner.addView(permissionText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        permissionBanner.addView(grantBasicBtn, LayoutParams(RetroTheme.dpInt(context, 118f), RetroTheme.dpInt(context, 36f)).apply {
            marginStart = RetroTheme.dpInt(context, 8f)
        })
        permissionBanner.addView(grantAllBtn, LayoutParams(RetroTheme.dpInt(context, 134f), RetroTheme.dpInt(context, 36f)).apply {
            marginStart = RetroTheme.dpInt(context, 6f)
        })
        addView(permissionBanner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = RetroTheme.dpInt(context, 8f)
        })

        // =====================================================================
        // BANNER DE PROGRESO / AVISOS DE IMPORTACIÓN
        // =====================================================================
        noticeBanner = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            val pH = RetroTheme.dpInt(context, 10f)
            val pV = RetroTheme.dpInt(context, 6f)
            setPadding(pH, pV, pH, pV)
            background = GradientDrawable().apply {
                setColor(RetroTheme.BANNER_NOTICE_BG)
                setStroke(RetroTheme.dpInt(context, 1f), RetroTheme.WOOD_TOP)
                cornerRadius = RetroTheme.dp(context, 6f)
            }
        }
        noticeText = TextView(context).apply {
            typeface = RetroTheme.FONT_BODY
            textSize = 12f
            setTextColor(RetroTheme.BANNER_NOTICE_TEXT)
        }
        noticeFolderBtn = DeckKeyButton(context).apply {
            label = "ELEGIR CARPETA"
            textSizeSp = 10.5f
            setOnClickListener { callbacks?.onPickMusicFolder() }
        }
        noticeBanner.addView(noticeText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        noticeBanner.addView(noticeFolderBtn, LayoutParams(RetroTheme.dpInt(context, 124f), RetroTheme.dpInt(context, 34f)).apply {
            marginStart = RetroTheme.dpInt(context, 8f)
        })
        addView(noticeBanner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = RetroTheme.dpInt(context, 6f)
        })

        // =====================================================================
        // MODO 1: BIBLIOTECA DE PISTAS (Buscador + Filtros + RecyclerView)
        // =====================================================================
        libraryContainer = LinearLayout(context).apply { orientation = VERTICAL }

        val searchRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchInput = EditText(context).apply {
            hint = "Buscar canción, artista o álbum..."
            setHintTextColor(RetroTheme.INPUT_HINT)
            setTextColor(RetroTheme.INPUT_TEXT)
            textSize = 13.5f
            typeface = RetroTheme.FONT_BODY
            isSingleLine = true
            val pH = RetroTheme.dpInt(context, 12f)
            setPadding(pH, 0, pH, 0)
            background = GradientDrawable().apply {
                setColor(RetroTheme.INPUT_BG)
                setStroke(RetroTheme.dpInt(context, 1.5f), RetroTheme.LIST_BORDER)
                cornerRadius = RetroTheme.dp(context, 6f)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    refreshFilteredTracks()
                }
            })
        }

        tabAllBtn = DeckKeyButton(context).apply {
            label = "TODAS"
            isActiveKey = true
            textSizeSp = 11f
            setOnClickListener { setFilter(FilterTab.ALL) }
        }
        tabBuiltinBtn = DeckKeyButton(context).apply {
            label = "CINTAS 80S"
            textSizeSp = 11f
            setOnClickListener { setFilter(FilterTab.BUILTIN) }
        }
        tabLocalBtn = DeckKeyButton(context).apply {
            label = "LOCALES"
            textSizeSp = 11f
            setOnClickListener { setFilter(FilterTab.LOCAL) }
        }

        val tabH = RetroTheme.dpInt(context, 40f)
        searchRow.addView(searchInput, LayoutParams(0, tabH, 1f).apply { marginEnd = RetroTheme.dpInt(context, 8f) })
        searchRow.addView(tabAllBtn, LayoutParams(RetroTheme.dpInt(context, 82f), tabH).apply { marginEnd = RetroTheme.dpInt(context, 4f) })
        searchRow.addView(tabBuiltinBtn, LayoutParams(RetroTheme.dpInt(context, 96f), tabH).apply { marginEnd = RetroTheme.dpInt(context, 4f) })
        searchRow.addView(tabLocalBtn, LayoutParams(RetroTheme.dpInt(context, 86f), tabH))

        tracksAdapter = TrackListAdapter()
        tracksRecycler = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = tracksAdapter
            setHasFixedSize(true)
            background = GradientDrawable().apply {
                setColor(RetroTheme.PANEL_ROW_BG)
                setStroke(RetroTheme.dpInt(context, 1.5f), RetroTheme.LIST_BORDER)
                cornerRadius = RetroTheme.dp(context, 7f)
            }
        }

        libraryContainer.addView(searchRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        libraryContainer.addView(tracksRecycler, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = RetroTheme.dpInt(context, 8f)
        })
        addView(libraryContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = RetroTheme.dpInt(context, 8f)
        })

        // =====================================================================
        // MODO 2: EXPLORADOR NATIVO DE USB Y CARPETAS
        // =====================================================================
        browserContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
        }

        rootsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val rootsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(rootsRow)
        }

        val pathBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pH = RetroTheme.dpInt(context, 8f)
            val pV = RetroTheme.dpInt(context, 6f)
            setPadding(pH, pV, pH, pV)
            background = GradientDrawable().apply {
                setColor(RetroTheme.INPUT_BG)
                setStroke(RetroTheme.dpInt(context, 1.5f), RetroTheme.LIST_BORDER)
                cornerRadius = RetroTheme.dp(context, 6f)
            }
        }
        upDirBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.UP
            label = "SUBIR"
            textSizeSp = 10.5f
            setOnClickListener { dirData?.parentPath?.takeIf { it.isNotBlank() }?.let { loadDirectory(it) } }
        }
        pathLabel = TextView(context).apply {
            typeface = RetroTheme.FONT_MONO
            textSize = 11.5f
            setTextColor(RetroTheme.LIST_SECONDARY_TEXT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            setPadding(RetroTheme.dpInt(context, 8f), 0, RetroTheme.dpInt(context, 8f), 0)
        }
        pickAndroidFolderBtn = DeckKeyButton(context).apply {
            label = "SELECTOR ANDROID"
            textSizeSp = 10.5f
            setOnClickListener { callbacks?.onPickMusicFolder() }
        }
        importSelectedBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.CHECK
            label = "IMPORTAR (0)"
            isActiveKey = true
            textSizeSp = 10.5f
            visibility = GONE
            setOnClickListener {
                if (selectedPaths.isNotEmpty()) {
                    callbacks?.onImportPaths(selectedPaths.toList())
                    setBrowserMode(false)
                }
            }
        }
        addWholeFolderBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.ADD
            label = "AÑADIR CARPETA"
            textSizeSp = 10.5f
            setOnClickListener {
                val p = dirData?.currentPath
                if (!p.isNullOrBlank()) {
                    callbacks?.onImportPaths(listOf(p))
                    setBrowserMode(false)
                }
            }
        }

        val pbH = RetroTheme.dpInt(context, 38f)
        pathBar.addView(upDirBtn, LayoutParams(RetroTheme.dpInt(context, 82f), pbH))
        pathBar.addView(pathLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        pathBar.addView(pickAndroidFolderBtn, LayoutParams(RetroTheme.dpInt(context, 130f), pbH).apply {
            marginEnd = RetroTheme.dpInt(context, 6f)
        })
        pathBar.addView(importSelectedBtn, LayoutParams(RetroTheme.dpInt(context, 122f), pbH).apply {
            marginEnd = RetroTheme.dpInt(context, 6f)
        })
        pathBar.addView(addWholeFolderBtn, LayoutParams(RetroTheme.dpInt(context, 126f), pbH))

        browserAdapter = BrowserEntryAdapter()
        browserRecycler = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = browserAdapter
            background = GradientDrawable().apply {
                setColor(RetroTheme.PANEL_ROW_BG)
                setStroke(RetroTheme.dpInt(context, 1.5f), RetroTheme.LIST_BORDER)
                cornerRadius = RetroTheme.dp(context, 7f)
            }
        }

        browserContainer.addView(rootsScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        browserContainer.addView(pathBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = RetroTheme.dpInt(context, 6f)
        })
        browserContainer.addView(browserRecycler, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = RetroTheme.dpInt(context, 6f)
        })
        addView(browserContainer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = RetroTheme.dpInt(context, 8f)
        })
    }

    // -------------------------------------------------------------------------
    // Actualización de datos
    // -------------------------------------------------------------------------

    fun setTracks(tracks: List<Track>, activeTrackId: String, isPlaying: Boolean) {
        allTracks = tracks
        currentTrackId = activeTrackId
        isPlayingNow = isPlaying
        if (!browserOpen) {
            headerSubtitle.text = "${tracks.size} ${if (tracks.size == 1) "pista disponible" else "pistas disponibles"}"
        }
        refreshFilteredTracks()
    }

    fun updateStorageAccessState(hasAllAccess: Boolean, hasBasicPermission: Boolean) {
        val showBanner = !hasAllAccess || !hasBasicPermission
        permissionBanner.visibility = if (showBanner) VISIBLE else GONE
        grantBasicBtn.visibility = if (!hasBasicPermission) VISIBLE else GONE
        grantAllBtn.visibility = if (!hasAllAccess) VISIBLE else GONE
        if (browserOpen) {
            loadDirectory(dirData?.currentPath.orEmpty())
        }
    }

    fun setImportStatus(importing: Boolean, notice: String?) {
        isImportingNow = importing
        addBtn.label = if (importing) "CARGANDO..." else "AÑADIR MÚSICA"
        addBtn.isEnabled = !importing
        scanBtn.isEnabled = !importing
        if (notice.isNullOrBlank()) {
            noticeBanner.visibility = GONE
        } else {
            noticeText.text = notice
            noticeFolderBtn.visibility = if (importing) GONE else VISIBLE
            noticeBanner.visibility = VISIBLE
        }
    }

    fun notifyTrackCoverUpdated(trackId: String) {
        thumbCache.remove(trackId)
        tracksAdapter.notifyDataSetChanged()
    }

    fun refreshBrowserIfOpen() {
        if (browserOpen) {
            loadDirectory(dirData?.currentPath.orEmpty())
        }
    }

    private fun setBrowserMode(open: Boolean) {
        browserOpen = open
        libraryContainer.visibility = if (open) GONE else VISIBLE
        browserContainer.visibility = if (open) VISIBLE else GONE
        backBtn.label = if (open) "VER BIBLIOTECA" else "VOLVER AL DECK"
        headerTitle.text = if (open) "EXPLORADOR USB / MEMORIA" else "BIBLIOTECA DE CINTAS"
        headerSubtitle.text = if (open) {
            "Selecciona carpetas o pistas MP3 / M4A / FLAC / OPUS directamente"
        } else {
            "${allTracks.size} ${if (allTracks.size == 1) "pista disponible" else "pistas disponibles"}"
        }
        browserToggleBtn.label = if (open) "ACTUALIZAR" else "EXPLORAR CARPETAS"
        browserToggleBtn.isActiveKey = open
    }

    private fun setFilter(tab: FilterTab) {
        filterTab = tab
        tabAllBtn.isActiveKey = tab == FilterTab.ALL
        tabBuiltinBtn.isActiveKey = tab == FilterTab.BUILTIN
        tabLocalBtn.isActiveKey = tab == FilterTab.LOCAL
        refreshFilteredTracks()
    }

    private fun refreshFilteredTracks() {
        val q = searchQuery.trim().lowercase(Locale.US)
        val filtered = allTracks.filter { t ->
            when (filterTab) {
                FilterTab.ALL -> true
                FilterTab.BUILTIN -> !t.isCustom
                FilterTab.LOCAL -> t.isCustom
            } && (q.isEmpty() ||
                t.title.lowercase(Locale.US).contains(q) ||
                t.artist.lowercase(Locale.US).contains(q) ||
                t.album.lowercase(Locale.US).contains(q))
        }
        tracksAdapter.submit(filtered)
    }

    private fun loadDirectory(path: String) {
        val listing = callbacks?.onListDirectory(path) ?: return
        dirData = listing
        selectedPaths.clear()
        updateImportSelectionButton()

        // Raíces de almacenamiento (Memoria Interna, USB...)
        rootsRow.removeAllViews()
        listing.roots.forEach { root ->
            val isCurrent = listing.currentPath == root.path ||
                listing.currentPath.startsWith("${root.path}/") ||
                (root.path == "mediastore://roots" && listing.currentPath.startsWith("mediastore://"))
            val btn = DeckKeyButton(context).apply {
                icon = DeckIcon.SCAN
                label = root.label
                isActiveKey = isCurrent
                textSizeSp = 11f
                setOnClickListener { loadDirectory(root.path) }
            }
            rootsRow.addView(btn, LayoutParams(RetroTheme.dpInt(context, 148f), RetroTheme.dpInt(context, 38f)).apply {
                marginEnd = RetroTheme.dpInt(context, 6f)
            })
        }

        upDirBtn.visibility = if (listing.parentPath.isNotBlank()) VISIBLE else GONE
        pathLabel.text = listing.currentPath.ifBlank { "Almacenamiento" }
        addWholeFolderBtn.visibility = if (listing.canList && listing.currentPath.isNotBlank() &&
            listing.currentPath != "mediastore://roots"
        ) VISIBLE else GONE

        browserAdapter.submit(listing.entries)
    }

    private fun updateImportSelectionButton() {
        if (selectedPaths.isEmpty()) {
            importSelectedBtn.visibility = GONE
        } else {
            importSelectedBtn.visibility = VISIBLE
            importSelectedBtn.label = "IMPORTAR (${selectedPaths.size})"
        }
    }

    override fun onDetachedFromWindow() {
        thumbExecutor.shutdownNow()
        super.onDetachedFromWindow()
    }

    // -------------------------------------------------------------------------
    // Adapter RecyclerView de Pistas (60 fps)
    // -------------------------------------------------------------------------

    private inner class TrackListAdapter : RecyclerView.Adapter<TrackListAdapter.TrackHolder>() {
        private var items: List<Track> = emptyList()

        fun submit(newItems: List<Track>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TrackHolder {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val pH = RetroTheme.dpInt(context, 10f)
                val pV = RetroTheme.dpInt(context, 8f)
                setPadding(pH, pV, pH, pV)
                layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
            return TrackHolder(row)
        }

        override fun onBindViewHolder(holder: TrackHolder, position: Int) {
            holder.bind(items[position], position)
        }

        override fun getItemCount(): Int = items.size

        inner class TrackHolder(private val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            private val idxText = TextView(context).apply {
                typeface = RetroTheme.FONT_MONO
                textSize = 11.5f
                gravity = Gravity.CENTER
            }
            private val thumbView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(RetroTheme.LIST_THUMB_BG)
            }
            private val titleTv = TextView(context).apply {
                typeface = RetroTheme.FONT_DISPLAY
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val subTv = TextView(context).apply {
                typeface = RetroTheme.FONT_BODY
                textSize = 11.5f
                setTextColor(RetroTheme.TEXT_MUTED)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val durTv = TextView(context).apply {
                typeface = RetroTheme.FONT_MONO
                textSize = 12f
                setTextColor(RetroTheme.LIST_SECONDARY_TEXT)
                gravity = Gravity.END
            }
            private val deleteBtn = DeckKeyButton(context).apply {
                label = "✕"
                textSizeSp = 12f
            }

            init {
                val thumbSize = RetroTheme.dpInt(context, 44f)
                val textCol = LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(titleTv)
                    addView(subTv)
                }
                root.addView(idxText, LayoutParams(RetroTheme.dpInt(context, 30f), LayoutParams.WRAP_CONTENT))
                root.addView(thumbView, LayoutParams(thumbSize, thumbSize).apply {
                    marginStart = RetroTheme.dpInt(context, 6f)
                    marginEnd = RetroTheme.dpInt(context, 10f)
                })
                root.addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                root.addView(durTv, LayoutParams(RetroTheme.dpInt(context, 48f), LayoutParams.WRAP_CONTENT).apply {
                    marginStart = RetroTheme.dpInt(context, 6f)
                })
                root.addView(deleteBtn, LayoutParams(RetroTheme.dpInt(context, 38f), RetroTheme.dpInt(context, 36f)).apply {
                    marginStart = RetroTheme.dpInt(context, 8f)
                })
            }

            fun bind(track: Track, pos: Int) {
                val isCurrent = track.id == currentTrackId
                root.setBackgroundColor(if (isCurrent) RetroTheme.PANEL_ROW_ACTIVE else Color.TRANSPARENT)

                idxText.text = when {
                    isCurrent && isPlayingNow -> "▶"
                    isCurrent -> "❚❚"
                    else -> String.format(Locale.US, "%02d", pos + 1)
                }
                idxText.setTextColor(if (isCurrent) RetroTheme.AMBER_BRIGHT else RetroTheme.LIST_INDEX_TEXT)

                titleTv.text = track.title
                titleTv.setTextColor(if (isCurrent) RetroTheme.AMBER_BRIGHT else RetroTheme.LIST_TITLE_TEXT)
                subTv.text = "${track.artist} · ${track.album} · .${track.fileExt}"
                durTv.text = formatDuration(track.durationSec)

                deleteBtn.visibility = if (track.isCustom) VISIBLE else GONE
                deleteBtn.setOnClickListener { callbacks?.onDeleteTrack(track.id) }
                root.setOnClickListener { callbacks?.onSelectTrack(track) }

                loadThumbInto(track, thumbView)
            }
        }
    }

    private fun loadThumbInto(track: Track, imageView: ImageView) {
        imageView.tag = track.id
        val cached = thumbCache.get(track.id)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }
        imageView.setImageResource(R.drawable.ic_notification_cassette)
        thumbExecutor.execute {
            val bmp: Bitmap? = try {
                when {
                    !track.coverPath.isNullOrBlank() && File(track.coverPath).exists() -> {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeFile(track.coverPath, opts)
                    }
                    track.coverDrawableRes != 0 -> {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeResource(resources, track.coverDrawableRes, opts)
                    }
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                thumbCache.put(track.id, bmp)
                mainHandler.post {
                    if (imageView.tag == track.id) {
                        imageView.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Adapter RecyclerView del Explorador de USB y Carpetas
    // -------------------------------------------------------------------------

    private inner class BrowserEntryAdapter : RecyclerView.Adapter<BrowserEntryAdapter.EntryHolder>() {
        private var entries: List<StorageEntry> = emptyList()

        fun submit(newEntries: List<StorageEntry>) {
            entries = newEntries
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EntryHolder {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val pH = RetroTheme.dpInt(context, 10f)
                val pV = RetroTheme.dpInt(context, 8f)
                setPadding(pH, pV, pH, pV)
                layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
            return EntryHolder(row)
        }

        override fun onBindViewHolder(holder: EntryHolder, position: Int) {
            holder.bind(entries[position])
        }

        override fun getItemCount(): Int = entries.size

        inner class EntryHolder(private val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            private val badgeTv = TextView(context).apply {
                typeface = RetroTheme.FONT_MONO
                textSize = 13f
                gravity = Gravity.CENTER
            }
            private val nameTv = TextView(context).apply {
                typeface = RetroTheme.FONT_DISPLAY
                textSize = 14f
                setTextColor(RetroTheme.LIST_TITLE_TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val sizeTv = TextView(context).apply {
                typeface = RetroTheme.FONT_MONO
                textSize = 11.5f
                setTextColor(RetroTheme.TEXT_MUTED)
            }
            private val actionBtn = DeckKeyButton(context).apply {
                textSizeSp = 10.5f
            }

            init {
                root.addView(badgeTv, LayoutParams(RetroTheme.dpInt(context, 30f), LayoutParams.WRAP_CONTENT))
                root.addView(nameTv, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = RetroTheme.dpInt(context, 6f)
                    marginEnd = RetroTheme.dpInt(context, 8f)
                })
                root.addView(sizeTv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = RetroTheme.dpInt(context, 8f)
                })
                root.addView(actionBtn, LayoutParams(RetroTheme.dpInt(context, 132f), RetroTheme.dpInt(context, 38f)))
            }

            fun bind(entry: StorageEntry) {
                if (entry.isDirectory) {
                    root.setBackgroundColor(Color.TRANSPARENT)
                    badgeTv.text = "📁"
                    badgeTv.setTextColor(RetroTheme.AMBER_BRIGHT)
                    nameTv.text = entry.name
                    sizeTv.text = ""
                    actionBtn.label = "IMPORTAR CARPETA"
                    actionBtn.isActiveKey = false
                    root.setOnClickListener { loadDirectory(entry.path) }
                    actionBtn.setOnClickListener {
                        callbacks?.onImportPaths(listOf(entry.path))
                        setBrowserMode(false)
                    }
                } else {
                    val isSel = entry.path in selectedPaths
                    root.setBackgroundColor(if (isSel) RetroTheme.PANEL_ROW_ACTIVE else Color.TRANSPARENT)
                    badgeTv.text = if (isSel) "☑" else "♪"
                    badgeTv.setTextColor(if (isSel) RetroTheme.AMBER_BRIGHT else RetroTheme.LIST_SECONDARY_TEXT)
                    nameTv.text = entry.name
                    sizeTv.text = formatFileSize(entry.sizeBytes)
                    actionBtn.label = "AÑADIR"
                    actionBtn.isActiveKey = isSel
                    root.setOnClickListener {
                        if (isSel) selectedPaths.remove(entry.path) else selectedPaths.add(entry.path)
                        updateImportSelectionButton()
                        notifyItemChanged(bindingAdapterPosition)
                    }
                    actionBtn.setOnClickListener {
                        callbacks?.onImportPaths(listOf(entry.path))
                        setBrowserMode(false)
                    }
                }
            }
        }
    }

    private fun formatDuration(sec: Int): String {
        if (sec <= 0) return "00:00"
        return String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60)
    }

    private fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        return if (bytes < 1024L * 1024L) {
            "${maxOf(1L, bytes / 1024L)} KB"
        } else {
            String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }
}
