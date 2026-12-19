package com.retro.player.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.retro.player.R
import com.retro.player.Track
import com.retro.player.service.MusicService
import com.retro.player.service.formatDuration

class QueueActivity : AppCompatActivity() {

    private var service: MusicService? = null
    private var bound = false
    private lateinit var adapter: QueueAdapter

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? MusicService.LocalBinder)?.service
            bound = true
            adapter.submit(service?.getQueue() ?: emptyList(), service?.queueIndex ?: -1)
        }
        override fun onServiceDisconnected(name: ComponentName?) { service = null; bound = false }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_queue)
        adapter = QueueAdapter { pos, action ->
            when (action) {
                "play" -> {
                    val s = service ?: return@QueueAdapter
                    val q = s.getQueue()
                    if (pos in q.indices) { s.setQueue(q, pos); finish() }
                }
                "remove" -> {
                    service?.removeFromQueue(pos)
                    adapter.submit(service?.getQueue() ?: emptyList(), service?.queueIndex ?: -1)
                }
                "up" -> {
                    if (pos > 0) {
                        service?.moveInQueue(pos, pos - 1)
                        adapter.submit(service?.getQueue() ?: emptyList(), service?.queueIndex ?: -1)
                    }
                }
                "down" -> {
                    val q = service?.getQueue() ?: return@QueueAdapter
                    if (pos < q.size - 1) {
                        service?.moveInQueue(pos, pos + 1)
                        adapter.submit(service?.getQueue() ?: emptyList(), service?.queueIndex ?: -1)
                    }
                }
            }
        }
        val list = findViewById<RecyclerView>(R.id.queueList)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<Button>(R.id.btnQueueBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnQueueClear).setOnClickListener { service?.clearQueue(); finish() }
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, MusicService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        super.onStop()
        if (bound) { unbindService(connection); bound = false }
    }

    private class QueueAdapter(val onAction: (Int, String) -> Unit) :
        RecyclerView.Adapter<QueueAdapter.VH>() {
        private val items = mutableListOf<Track>()
        private var currentIdx = -1

        fun submit(newItems: List<Track>, idx: Int) {
            items.clear(); items.addAll(newItems); currentIdx = idx; notifyDataSetChanged()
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
            val t = items[position]
            holder.name.text = t.displayTitle
            holder.meta.text = "${t.displayArtist} · ${t.duration.formatDuration()}"
            holder.icon.setImageResource(R.drawable.ic_track)
            val isCurrent = position == currentIdx
            holder.playing.visibility = if (isCurrent) View.VISIBLE else View.GONE
            holder.badge.text = if (isCurrent) "▶" else ""
            holder.itemView.setOnClickListener { onAction(position, "play") }
            holder.itemView.setOnLongClickListener { onAction(position, "up"); true }
            holder.badge.setOnClickListener { onAction(position, "down") }
        }
    }
}
