package com.fraypad.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToInt

private class AndroidUdpSocket : UdpSocketHandle {
    private val socket = DatagramSocket()
    private var cachedHost: String? = null
    private var cachedAddr: InetAddress? = null

    override fun send(host: String, port: Int, data: ByteArray) {
        val addr = if (host == cachedHost && cachedAddr != null) {
            cachedAddr!!
        } else {
            InetAddress.getByName(host).also {
                cachedHost = host
                cachedAddr = it
            }
        }
        socket.send(DatagramPacket(data, data.size, addr, port))
    }

    override fun receive(timeoutMs: Int): ByteArray? {
        socket.soTimeout = timeoutMs
        val buf = ByteArray(64)
        val pkt = DatagramPacket(buf, buf.size)
        return try {
            socket.receive(pkt)
            buf.copyOf(pkt.length)
        } catch (_: SocketTimeoutException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    override fun close() {
        socket.close()
    }
}

class AndroidPlatformServices(private val context: Context) : PlatformServices {
    private val prefs = context.getSharedPreferences("fraypad_prefs", Context.MODE_PRIVATE)
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
    private val wifiLock: WifiManager.WifiLock? = run {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wm?.createWifiLock(mode, "fraypad:lowlatency")?.apply { setReferenceCounted(false) }
    }

    override fun openUdpSocket(): UdpSocketHandle = AndroidUdpSocket()

    override fun createSignal(): ThreadSignal = object : ThreadSignal {
        private val lock = Object()
        override fun signal() {
            synchronized(lock) { lock.notifyAll() }
        }
        override fun awaitMs(timeoutMs: Long) {
            synchronized(lock) { lock.wait(timeoutMs) }
        }
    }

    override fun rumble(strong: Int, weak: Int, durationMs: Int) {
        val vib = vibrator ?: return
        val peak = max(strong, weak).coerceIn(0, 65535)
        if (peak == 0) {
            vib.cancel()
            return
        }
        val amp = ((peak / 65535f) * 255f).roundToInt().coerceIn(1, 255)
        if (durationMs <= 0) {
            vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 1000L), intArrayOf(0, amp), 0))
        } else {
            vib.vibrate(VibrationEffect.createOneShot(durationMs.toLong(), amp))
        }
    }

    override fun hapticTap(durationMs: Int) {
        val vib = vibrator ?: return
        vib.vibrate(VibrationEffect.createOneShot(durationMs.toLong().coerceAtLeast(1L), 90))
    }

    override fun setLowLatencyWifi(enabled: Boolean) {
        val lock = wifiLock ?: return
        runCatching {
            if (enabled && !lock.isHeld) {
                lock.acquire()
            } else if (!enabled && lock.isHeld) {
                lock.release()
            }
        }
    }

    override fun loadSetting(key: String): String? = prefs.getString(key, null)

    override fun saveSetting(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun copyToClipboard(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Fraypad Layout", text))
    }

    override fun readFromClipboard(): String? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val item = cm.primaryClip?.getItemAt(0) ?: return null
        return item.coerceToText(context)?.toString()
    }

    override fun currentTimeMs(): Long = System.nanoTime() / 1_000_000L

    override fun spawnDaemon(name: String, block: () -> Unit) {
        thread(isDaemon = true, name = name, block = block)
    }

    override fun sleepMs(ms: Long) {
        Thread.sleep(ms)
    }
}

internal object AndroidContextHolder {
    lateinit var appContext: Context
}

actual fun createPlatformServices(): PlatformServices =
    AndroidPlatformServices(AndroidContextHolder.appContext)
