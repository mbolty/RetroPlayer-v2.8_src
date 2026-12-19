package com.retro.player.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.retro.player.R
import com.retro.player.service.MusicService
import java.util.Locale

class EqualizerActivity : AppCompatActivity() {
    companion object {
        val PRESET_FLAT = shortArrayOf(0, 0, 0, 0, 0)
        val PRESET_BASS = shortArrayOf(1200, 800, 400, 0, 0)
        val PRESET_TREBLE = shortArrayOf(0, 0, 400, 800, 1200)
        val PRESET_ROCK = shortArrayOf(800, 400, 0, 600, 1000)
    }
    private var service: MusicService? = null
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? MusicService.LocalBinder)?.service; bound = true; buildEqualizerUI()
        }
        override fun onServiceDisconnected(name: ComponentName?) { service = null; bound = false }
    }
    private lateinit var statusText: TextView
    private lateinit var bandsRow: LinearLayout
    private lateinit var btnToggle: Button
    private lateinit var gainSeekBar: SeekBar
    private lateinit var gainLabel: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_equalizer)
        statusText = findViewById(R.id.eqStatusText)
        bandsRow = findViewById(R.id.eqBandsRow)
        btnToggle = findViewById(R.id.btnEqToggle)
        gainSeekBar = findViewById(R.id.gainSeekBar)
        gainLabel = findViewById(R.id.gainLabel)
        findViewById<Button>(R.id.btnEqBack).setOnClickListener { finish() }
        btnToggle.setOnClickListener {
            val s = service ?: return@setOnClickListener
            val newState = !btnToggle.isActivated
            s.setEqualizerEnabled(newState); btnToggle.isActivated = newState
            btnToggle.text = if (newState) "ON" else "OFF"
        }
        gainSeekBar.max = 2000
        gainSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) { service?.setGain(p); gainLabel.text = String.format(Locale.US, "+%d dB", p / 100) }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        findViewById<Button>(R.id.btnPresetFlat).setOnClickListener { applyPreset(PRESET_FLAT) }
        findViewById<Button>(R.id.btnPresetBass).setOnClickListener { applyPreset(PRESET_BASS) }
        findViewById<Button>(R.id.btnPresetTreble).setOnClickListener { applyPreset(PRESET_TREBLE) }
        findViewById<Button>(R.id.btnPresetRock).setOnClickListener { applyPreset(PRESET_ROCK) }
    }
    override fun onStart() { super.onStart(); bindService(Intent(this, MusicService::class.java), connection, Context.BIND_AUTO_CREATE) }
    override fun onStop() { super.onStop(); if (bound) { unbindService(connection); bound = false } }
    private fun buildEqualizerUI() {
        val s = service ?: run { statusText.text = "SERVICE NOT AVAILABLE"; return }
        val info = s.getEqualizerInfo() ?: run { statusText.text = "EQUALIZER NOT AVAILABLE\nStart playback first."; return }
        statusText.visibility = View.GONE; bandsRow.visibility = View.VISIBLE; bandsRow.removeAllViews()
        val minLevel = info.minLevel.toInt(); val maxLevel = info.maxLevel.toInt()
        for (i in 0 until info.count) {
            val freq = info.freqs[i]; val freqLabel = if (freq >= 1000) "${freq / 1000}K" else "$freq"
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f) }
            val slider = VerticalSlider(this).apply { min = minLevel; max = maxLevel; progress = 0; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f); onProgressChanged = { value -> service?.setEqualizerBand(i, value.toShort()) } }
            val label = TextView(this).apply { text = freqLabel; setTextColor(getColor(R.color.cyan_bright)); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, 8, 0, 0) }
            col.addView(slider); col.addView(label); bandsRow.addView(col)
        }
        btnToggle.isActivated = true; btnToggle.text = "ON"; s.setEqualizerEnabled(true)
        val savedGain = s.getGain(); gainSeekBar.progress = savedGain; gainLabel.text = String.format(Locale.US, "+%d dB", savedGain / 100)
    }
    private fun applyPreset(preset: ShortArray) {
        val s = service ?: return; val info = s.getEqualizerInfo() ?: return
        for (i in 0 until minOf(preset.size, info.count)) s.setEqualizerBand(i, preset[i])
        for (i in 0 until bandsRow.childCount) {
            val col = bandsRow.getChildAt(i) as? LinearLayout ?: continue
            val slider = col.getChildAt(0) as? VerticalSlider ?: continue
            if (i < preset.size) slider.progress = preset[i].toInt()
        }
    }
}
