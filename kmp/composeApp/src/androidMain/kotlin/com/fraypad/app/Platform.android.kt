package com.fraypad.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Surface
import android.view.WindowManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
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

    override fun receive(timeoutMs: Int): ByteArray? = receiveFrom(timeoutMs)?.data

    override fun receiveFrom(timeoutMs: Int): ReceivedDatagram? {
        socket.soTimeout = timeoutMs
        val buf = ByteArray(64)
        val pkt = DatagramPacket(buf, buf.size)
        return try {
            socket.receive(pkt)
            val sender = pkt.address?.hostAddress ?: return null
            ReceivedDatagram(sender, buf.copyOf(pkt.length))
        } catch (_: SocketTimeoutException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    override fun setBroadcast(enabled: Boolean) {
        socket.broadcast = enabled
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

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val rotSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private var gyroCallback: ((Float) -> Unit)? = null
    private var gyroSensitivity: Float = 1.5f
    private var zeroPitchRad: Float? = null
    private var lastPitchRad: Float = 0f
    private var smoothedSteer: Float = 0f
    private var lastRumbleMs: Long = 0L
    private var lastRumbleAmp: Int = 0

    private val sensorListener = object : SensorEventListener {
        private val rotMatrix = FloatArray(9)
        private val orientation = FloatArray(3)

        override fun onSensorChanged(event: SensorEvent) {
            val cb = gyroCallback ?: return
            SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
            SensorManager.getOrientation(rotMatrix, orientation)
            // In landscape orientation, orientation[1] (pitch) tracks left/right tilt steering.
            val pitch = orientation[1]
            lastPitchRad = pitch
            val zero = zeroPitchRad ?: pitch.also { zeroPitchRad = it }
            val deltaDeg = Math.toDegrees((pitch - zero).toDouble()).toFloat()
            val deadzone = 1.0f
            val maxAngle = (32f / gyroSensitivity).coerceIn(8f, 55f)
            @Suppress("DEPRECATION")
            val rotation = windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_90
            val rotSign = if (rotation == Surface.ROTATION_270) -1f else 1f
            val rawSteer = if (abs(deltaDeg) < deadzone) {
                0f
            } else {
                val sign = (if (deltaDeg > 0f) -1f else 1f) * rotSign
                val norm = ((abs(deltaDeg) - deadzone) / (maxAngle - deadzone)).coerceIn(0f, 1f)
                sign * norm.pow(1.35f)
            }
            smoothedSteer = 0.30f * rawSteer + 0.70f * smoothedSteer
            if (rawSteer == 0f && abs(smoothedSteer) < 0.01f) {
                smoothedSteer = 0f
            }
            cb(smoothedSteer)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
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
        val now = currentTimeMs()
        if (peak == 0) {
            vib.cancel()
            lastRumbleAmp = 0
            lastRumbleMs = now
            return
        }
        val amp = ((peak / 65535f) * 255f).roundToInt().coerceIn(1, 255)
        if (now - lastRumbleMs < 25L && abs(amp - lastRumbleAmp) < 32) {
            return
        }
        lastRumbleMs = now
        lastRumbleAmp = amp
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
        prefs.edit().putString(key, value).commit()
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

    override fun setGyroListener(listener: ((steerX: Float) -> Unit)?) {
        gyroCallback = listener
        sensorManager?.unregisterListener(sensorListener)
        smoothedSteer = 0f
        if (listener != null && rotSensor != null) {
            zeroPitchRad = null
            sensorManager?.registerListener(sensorListener, rotSensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun setGyroSensitivity(sensitivity: Float) {
        gyroSensitivity = sensitivity.coerceIn(0.5f, 3.5f)
    }

    override fun calibrateGyro() {
        zeroPitchRad = lastPitchRad
        smoothedSteer = 0f
    }

    override fun setLifecycleCallbacks(onPause: (() -> Unit)?, onResume: (() -> Unit)?) {
        AndroidContextHolder.onPause = onPause
        AndroidContextHolder.onResume = onResume
    }

    override fun exportJsonFile(suggestedName: String, content: String, onDone: (Boolean) -> Unit) {
        AndroidContextHolder.launchExport(suggestedName, content, onDone)
    }

    override fun importJsonFile(onResult: (String?) -> Unit) {
        AndroidContextHolder.launchImport(onResult)
    }
}

internal object AndroidContextHolder {
    lateinit var appContext: Context
    var onPause: (() -> Unit)? = null
    var onResume: (() -> Unit)? = null
    var launchExport: (String, String, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) }
    var launchImport: ((String?) -> Unit) -> Unit = { cb -> cb(null) }
}

actual fun createPlatformServices(): PlatformServices =
    AndroidPlatformServices(AndroidContextHolder.appContext)
