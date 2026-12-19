package com.retro.player.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.retro.player.storage.MusicScanner

/** Watches USB device and mounted-volume events without polling the filesystem. */
class UsbHotplugDetector(private val context: Context) {
    companion object { private const val TAG = "UsbHotplug" }

    interface Listener { fun onUsbStateChanged(sources: List<MusicScanner.SourceLocation>) }

    private var listener: Listener? = null
    private var registered = false
    private val scanner = MusicScanner(context.applicationContext)
    private val handler = Handler(Looper.getMainLooper())
    private val refreshTask = Runnable {
        try { listener?.onUsbStateChanged(scanner.discoverSources()) }
        catch (e: Exception) { Log.w(TAG, "USB refresh failed", e) }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> scheduleRefresh()
            }
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_MEDIA_MOUNTED, Intent.ACTION_MEDIA_UNMOUNTED,
                Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_REMOVED -> scheduleRefresh()
            }
        }
    }

    @Synchronized
    fun start(listener: Listener) {
        this.listener = listener
        if (registered) return

        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        val volumeFilter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        try {
            ContextCompat.registerReceiver(context, usbReceiver, usbFilter, ContextCompat.RECEIVER_EXPORTED)
            ContextCompat.registerReceiver(context, volumeReceiver, volumeFilter, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        } catch (e: Exception) {
            try { context.unregisterReceiver(usbReceiver) } catch (_: Exception) {}
            try { context.unregisterReceiver(volumeReceiver) } catch (_: Exception) {}
            registered = false
            Log.e(TAG, "Unable to register USB receivers", e)
        }
    }

    @Synchronized
    fun stop() {
        handler.removeCallbacks(refreshTask)
        if (registered) {
            try { context.unregisterReceiver(usbReceiver) } catch (_: Exception) {}
            try { context.unregisterReceiver(volumeReceiver) } catch (_: Exception) {}
        }
        registered = false
        listener = null
    }

    private fun scheduleRefresh() {
        handler.removeCallbacks(refreshTask)
        handler.postDelayed(refreshTask, 900L)
    }
}
