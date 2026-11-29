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
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.ui.Modifier
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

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
            val deadzone = 0.5f
            val maxAngle = (32f / gyroSensitivity).coerceIn(8f, 55f)
            @Suppress("DEPRECATION")
            val rotation = windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_90
            val rotSign = if (rotation == Surface.ROTATION_270) -1f else 1f
            val steer = if (abs(deltaDeg) < deadzone) {
                0f
            } else {
                val sign = (if (deltaDeg > 0f) -1f else 1f) * rotSign
                val norm = ((abs(deltaDeg) - deadzone) / (maxAngle - deadzone)).coerceIn(0f, 1f)
                sign * norm
            }
            cb(steer)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    override fun openUdpSocket(): UdpSocketHandle = JvmUdpSocket()

    override fun broadcastAddresses(): List<String> = jvmBroadcastAddresses()

    override fun createSignal(): ThreadSignal = createJvmSignal()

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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val effect = if (durationMs > 15) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK
            vib.vibrate(VibrationEffect.createPredefined(effect))
        } else {
            vib.vibrate(VibrationEffect.createOneShot(durationMs.toLong().coerceAtLeast(1L), 90))
        }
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

    override fun currentTimeMs(): Long = jvmCurrentTimeMs()

    override fun spawnDaemon(name: String, block: () -> Unit) = jvmSpawnDaemon(name, block)

    override fun sleepMs(ms: Long) = jvmSleepMs(ms)

    override fun setGyroListener(listener: ((steerX: Float) -> Unit)?) {
        gyroCallback = listener
        sensorManager?.unregisterListener(sensorListener)
        if (listener != null && rotSensor != null) {
            zeroPitchRad = null
            sensorManager?.registerListener(sensorListener, rotSensor, SensorManager.SENSOR_DELAY_FASTEST)
        }
    }

    override fun setGyroSensitivity(sensitivity: Float) {
        gyroSensitivity = sensitivity.coerceIn(0.5f, 3.5f)
    }

    override fun calibrateGyro() {
        zeroPitchRad = lastPitchRad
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

    override val supportsQrScan: Boolean = true

    override fun scanPairingQr(onResult: (String?) -> Unit) {
        AndroidContextHolder.launchQrScan(onResult)
    }

    override fun setLandscapeMode(landscape: Boolean) {
        AndroidContextHolder.setLandscapeMode(landscape)
    }
}

internal object AndroidContextHolder {
    lateinit var appContext: Context
    var onPause: (() -> Unit)? = null
    var onResume: (() -> Unit)? = null
    var launchExport: (String, String, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) }
    var launchImport: ((String?) -> Unit) -> Unit = { cb -> cb(null) }
    var launchQrScan: ((String?) -> Unit) -> Unit = { cb -> cb(null) }
    var setLandscapeMode: (Boolean) -> Unit = {}
}

actual fun createPlatformServices(): PlatformServices =
    AndroidPlatformServices(AndroidContextHolder.appContext)

actual fun Modifier.padSystemGestureExclusion(): Modifier = this.systemGestureExclusion()

actual fun sha256(data: ByteArray): ByteArray = jvmSha256(data)
actual fun randomBytes(len: Int): ByteArray = jvmRandomBytes(len)
actual fun x25519(scalar: ByteArray, uCoord: ByteArray): ByteArray = jvmX25519(scalar, uCoord)
actual fun aeadSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray> =
    jvmAeadSeal(key, nonce, aad, plaintext)
actual fun aeadOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, ct: ByteArray, tag: ByteArray): ByteArray? =
    jvmAeadOpen(key, nonce, aad, ct, tag)
actual fun base64UrlEncode(bytes: ByteArray): String = jvmBase64UrlEncode(bytes)
actual fun base64UrlDecode(str: String): ByteArray? = jvmBase64UrlDecode(str)
