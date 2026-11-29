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
import kotlin.math.atan2
import kotlin.math.hypot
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
    private var gyroCallback: ((Float, Float) -> Unit)? = null
    private var gyroSensitivityX: Float = 1.5f
    private var gyroSensitivityY: Float = 1.5f
    private var gyroStyle: GyroStyle = GyroStyle.ROLL
    private var zeroQuat: FloatArray? = null
    private var lastQuat: FloatArray = floatArrayOf(1f, 0f, 0f, 0f)
    private var lastRumbleMs: Long = 0L
    private var lastRumbleAmp: Int = 0

    private val sensorListener = object : SensorEventListener {
        private val currQuat = FloatArray(4)

        override fun onSensorChanged(event: SensorEvent) {
            val cb = gyroCallback ?: return
            SensorManager.getQuaternionFromVector(currQuat, event.values)
            currQuat.copyInto(lastQuat)
            val zero = zeroQuat ?: currQuat.copyOf().also { zeroQuat = it }

            // Relative quaternion: q_rel = conj(zero) * curr
            val zw = zero[0]; val zx = -zero[1]; val zy = -zero[2]; val zz = -zero[3]
            val cw = currQuat[0]; val cx = currQuat[1]; val cy = currQuat[2]; val cz = currQuat[3]
            var rw = zw * cw - zx * cx - zy * cy - zz * cz
            var rx = zw * cx + zx * cw + zy * cz - zz * cy
            var ry = zw * cy - zx * cz + zy * cw + zz * cx
            var rz = zw * cz + zx * cy - zy * cx + zz * cw
            if (rw < 0f) {
                rw = -rw; rx = -rx; ry = -ry; rz = -rz
            }

            // World +Z (up) in calibrated device frame, projected to device XZ plane:
            // ROLL: tilt left/right when flat (rx) or steering wheel when upright (-rz).
            // YAW: turn left/right around gravity (height axis -rz when flat, -rx when upright).
            val uxRaw = 2f * (zero[1] * zero[3] - zero[0] * zero[2])
            val uzRaw = zero[0] * zero[0] - zero[1] * zero[1] - zero[2] * zero[2] + zero[3] * zero[3]
            val xzLen = hypot(uxRaw, uzRaw)
            val ux = if (xzLen > 0.05f) uxRaw / xzLen else 0f
            val uz = if (xzLen > 0.05f) uzRaw / xzLen else 1f
            val steerComp = when (gyroStyle) {
                GyroStyle.ROLL -> uz * rx - ux * rz
                GyroStyle.YAW -> -(ux * rx + uz * rz)
            }

            // Gimbal-free 360 deg tilt angles: X = steering/yaw, Y = forward/back pitch (-Y = up).
            val deltaXDeg = -Math.toDegrees(2.0 * atan2(steerComp.toDouble(), rw.toDouble())).toFloat()
            val deltaYDeg = -Math.toDegrees(2.0 * atan2(ry.toDouble(), rw.toDouble())).toFloat()

            val deadzone = 0.5f
            @Suppress("DEPRECATION")
            val rotation = windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_90
            val rotSign = if (rotation == Surface.ROTATION_270) -1f else 1f

            fun mapAxis(deltaDeg: Float, sensitivity: Float, baseDeg: Float, maxCap: Float): Float {
                val maxAngle = (baseDeg / sensitivity).coerceIn(8f, maxCap)
                return if (abs(deltaDeg) < deadzone) {
                    0f
                } else {
                    val sign = (if (deltaDeg > 0f) -1f else 1f) * rotSign
                    val norm = ((abs(deltaDeg) - deadzone) / (maxAngle - deadzone)).coerceIn(0f, 1f)
                    sign * norm
                }
            }

            val baseXDeg = if (gyroStyle == GyroStyle.YAW) 54f else 34f
            val maxCapX = if (gyroStyle == GyroStyle.YAW) 90f else 55f
            cb(
                mapAxis(deltaXDeg, gyroSensitivityX, baseXDeg, maxCapX),
                mapAxis(deltaYDeg, gyroSensitivityY, 28f, 55f),
            )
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

    override fun setGyroListener(listener: ((x: Float, y: Float) -> Unit)?) {
        gyroCallback = listener
        sensorManager?.unregisterListener(sensorListener)
        if (listener != null && rotSensor != null) {
            zeroQuat = null
            sensorManager?.registerListener(sensorListener, rotSensor, SensorManager.SENSOR_DELAY_FASTEST)
        }
    }

    override fun setGyroConfig(sensitivityX: Float, sensitivityY: Float, style: GyroStyle) {
        gyroSensitivityX = sensitivityX.coerceIn(0.5f, 3.5f)
        gyroSensitivityY = sensitivityY.coerceIn(0.5f, 3.5f)
        gyroStyle = style
    }

    override fun calibrateGyro() {
        zeroQuat = lastQuat.copyOf()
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
