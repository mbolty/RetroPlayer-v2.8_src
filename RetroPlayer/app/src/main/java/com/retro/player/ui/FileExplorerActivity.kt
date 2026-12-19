package com.retro.player.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.retro.player.R
import com.retro.player.Track
import com.retro.player.storage.CoverExtractor
import com.retro.player.storage.MusicScanner
import com.retro.player.storage.SafManager
import java.util.Locale

class FileExplorerActivity : AppCompatActivity() {

    private lateinit var scanner: MusicScanner
    private lateinit var coverExtractor: CoverExtractor
    private lateinit var safManager: SafManager
    private lateinit var adapter: FileAdapter
    private lateinit var list: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var pathText: TextView
    private lateinit var countText: TextView
    private lateinit var btnBack: Button
    private lateinit var btnLocal: Button
    private lateinit var btnUsb: Button
    private lateinit var btnFolders: Button
    private lateinit var btnArtists: Button
    private lateinit var btnAlbums: Button
    private lateinit var searchBox: EditText
    private lateinit var progressBar: ProgressBar

    private var allTracks: List<Track> = emptyList()
    private var displayedTracks: List<Track> = emptyList()
    private var scanThread: Thread? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_explorer)
        scanner = MusicScanner(this)
        coverExtractor = CoverExtractor(this)
        safManager = SafManager(this)

        list = findViewById(R.id.explorerList)
        emptyView = findViewById(R.id.explorerEmpty)
        pathText = findViewById(R.id.explorerPath)
        countText = findViewById(R.id.explorerTrackCount)
        btnBack = findViewById(R.id.btnExplorerBack)
        btnLocal = findViewById(R.id.btnSourceLocal)
        btnUsb = findViewById(R.id.btnSourceUsb)
        btnFolders = findViewById(R.id.btnViewFolders)
        btnArtists = findViewById(R.id.btnViewArtists)
        btnAlbums = findViewById(R.id.btnViewAlbums)
        searchBox = findViewById(R.id.searchBox)
        progressBar = findViewById(R.id.scanProgress)

        adapter = FileAdapter { entry, kind ->
            when (kind) {
                "track" -> entry.track?.let { playTrack(it) }
                "group" -> entry.group?.let { showGroup(it) }
            }
        }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        btnBack.setOnClickListener { finish() }
        btnLocal.setOnClickListener { startScan("all") }
        btnUsb.setOnClickListener { startScan("usb") }
        btnFolders.setOnClickListener { showGroups(MusicScanner.GroupMode.FOLDER) }
        btnArtists.setOnClickListener { showGroups(MusicScanner.GroupMode.ARTIST) }
        btnAlbums.setOnClickListener { showGroups(MusicScanner.GroupMode.ALBUM) }
        // RESCAN: fuerza al MediaStore a reindexar
        findViewById<Button>(R.id.btnRescan).setOnClickListener {
            pathText.text = "RESCANNING MEDIA STORE..."
            countText.text = "PLEASE WAIT"
            Thread {
                scanner.forceMediaRescan()
                try { Thread.sleep(3000) } catch (_: Exception) {}
                runOnUiThread {
                    pathText.text = "RESCAN COMPLETE — RE-SCANNING LIBRARY"
                    startScan("all")
                }
            }.start()
        }
        // DIAG: abre pantalla de diagnostico
        findViewById<Button>(R.id.btnDiag).setOnClickListener {
            startActivity(Intent(this, DiagnosticActivity::class.java))
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim() ?: ""
                displayedTracks = if (q.isBlank()) allTracks else scanner.search(allTracks, q)
                refreshList()
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        if (intent.getStringExtra("mode") == "search") {
            searchBox.visibility = View.VISIBLE
            startScan("all")
        } else {
            startScan("all")
        }
    }

    private fun startScan(mode: String) {
        scanThread?.interrupt()
        searchBox.visibility = if (intent.getStringExtra("mode") == "search") View.VISIBLE else View.GONE
        progressBar.visibility = View.VISIBLE
        emptyView.visibility = View.GONE
        pathText.text = "SCANNING..."
        countText.text = "0 TRACKS"

        scanThread = Thread {
            try {
                val safTrees = safManager.pruneInaccessible()
                val sources = scanner.discoverSources(safTrees)
                val toScan = when (mode) {
                    "local" -> sources.filter { !it.isUsb }
                    "usb" -> sources.filter { it.isUsb }
                    else -> sources
                }
                if (toScan.isEmpty()) {
                    runOnUiThread {
                        progressBar.visibility = View.GONE
                        showEmpty("NO SOURCES — Grant access or use SAF button")
                    }
                    return@Thread
                }
                val all = mutableListOf<Track>()
                for (src in toScan) {
                    val tracks = scanner.collectTracks(src)
                    all.addAll(tracks)
                    runOnUiThread {
                        pathText.text = "SCAN: ${src.name}"
                        countText.text = "${all.size} TRACKS"
                    }
                }
                if (all.isEmpty()) {
                    runOnUiThread {
                        progressBar.visibility = View.GONE
                        showEmpty("NO TRACKS FOUND — Grant ALL FILES or use SAF")
                    }
                    return@Thread
                }
                val filled = all.mapIndexed { i, t -> if (i < 100) coverExtractor.fillMetadata(t) else t }
                allTracks = filled
                displayedTracks = filled
                runOnUiThread {
                    progressBar.visibility = View.GONE
                    pathText.text = "${toScan.size} SOURCE(S) · ${all.size} TRACKS"
                    countText.text = "${all.size} TRACKS"
                    refreshList()
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                runOnUiThread { progressBar.visibility = View.GONE; showEmpty("SCAN FAILED") }
            }
        }.also { it.start() }
    }

    private fun refreshList() {
        val entries = displayedTracks.map { AdapterEntry(track = it) }
        adapter.submit(entries)
        if (entries.isEmpty()) showEmpty("NO MATCHES") else hideEmpty()
    }

    private fun showGroups(mode: MusicScanner.GroupMode) {
        searchBox.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        pathText.text = "GROUPING..."
        Thread {
            if (allTracks.isEmpty()) {
                val safTrees = safManager.pruneInaccessible()
                val sources = scanner.discoverSources(safTrees)
                val all = mutableListOf<Track>()
                sources.forEach { all.addAll(scanner.collectTracks(it)) }
                allTracks = all
            }
            val groups = when (mode) {
                MusicScanner.GroupMode.ARTIST -> scanner.groupByArtist(allTracks)
                MusicScanner.GroupMode.ALBUM -> scanner.groupByAlbum(allTracks)
                MusicScanner.GroupMode.FOLDER -> scanner.groupByFolder(allTracks)
            }
            runOnUiThread {
                progressBar.visibility = View.GONE
                val label = when (mode) {
                    MusicScanner.GroupMode.ARTIST -> "ARTISTS"
                    MusicScanner.GroupMode.ALBUM -> "ALBUMS"
                    MusicScanner.GroupMode.FOLDER -> "FOLDERS"
                }
                pathText.text = "$label · ${groups.size}"
                countText.text = "${allTracks.size} TRACKS"
                val entries = groups.map { AdapterEntry(group = it) }
                adapter.submit(entries)
                if (entries.isEmpty()) showEmpty("NO $label") else hideEmpty()
            }
        }.start()
    }

    private fun showGroup(group: MusicScanner.GroupEntry) {
        searchBox.visibility = View.GONE
        progressBar.visibility = View.GONE
        pathText.text = group.name.uppercase()
        countText.text = "${group.trackCount} TRACKS"
        displayedTracks = group.tracks
        val entries = group.tracks.map { AdapterEntry(track = it) }
        adapter.submit(entries)
        if (entries.isEmpty()) showEmpty("NO TRACKS") else hideEmpty()
    }

    private fun playTrack(track: Track) {
        val q = displayedTracks
        val index = q.indexOfFirst { it.uri == track.uri }
        val result = Intent().apply {
            putParcelableArrayListExtra("tracks", ArrayList(q))
            putExtra("index", if (index >= 0) index else 0)
        }
        setResult(Activity.RESULT_OK, result)
        finish()
    }

    private fun showEmpty(msg: String) {
        emptyView.text = msg
        emptyView.visibility = View.VISIBLE
        list.visibility = View.GONE
    }

    private fun hideEmpty() {
        emptyView.visibility = View.GONE
        list.visibility = View.VISIBLE
    }

    override fun onDestroy() { super.onDestroy(); scanThread?.interrupt() }

    data class AdapterEntry(
        val track: Track? = null,
        val group: MusicScanner.GroupEntry? = null
    )

    private class FileAdapter(val onClick: (AdapterEntry, String) -> Unit) :
        RecyclerView.Adapter<FileAdapter.VH>() {
        private val items = mutableListOf<AdapterEntry>()

        fun submit(newItems: List<AdapterEntry>) {
            items.clear(); items.addAll(newItems); notifyDataSetChanged()
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.itemIcon)
            val name: TextView = v.findViewById(R.id.itemName)
            val meta: TextView = v.findViewById(R.id.itemMeta)
            val badge: TextView = v.findViewById(R.id.itemBadge)
            val playing: View = v.findViewById(R.id.itemPlayingIndicator)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val entry = items[position]
            if (entry.track != null) {
                holder.name.text = entry.track.displayTitle.uppercase()
                val dur = entry.track.duration
                holder.meta.text = entry.track.displayArtist +
                    (if (dur > 0) " · ${dur.formatDur()}" else "")
                holder.icon.setImageResource(R.drawable.ic_track)
                holder.badge.text = ">"
                holder.itemView.setOnClickListener { onClick(entry, "track") }
                holder.playing.visibility = View.GONE
            } else if (entry.group != null) {
                holder.name.text = entry.group.name.uppercase()
                holder.meta.text = String.format(Locale.US, "%d TRACKS", entry.group.trackCount)
                holder.icon.setImageResource(R.drawable.ic_folder)
                holder.badge.text = ">"
                holder.itemView.setOnClickListener { onClick(entry, "group") }
                holder.playing.visibility = View.GONE
            }
        }
    }
}

private fun Long.formatDur(): String {
    val s = this / 1000
    return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}
