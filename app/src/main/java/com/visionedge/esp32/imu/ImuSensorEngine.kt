package com.visionedge.esp32.imu

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class ImuFilterType(val label: String) {
    RAW("Raw"),
    KALMAN("Kalman"),
    MADGWICK("Madgwick"),
    MAHONY("Mahony")
}

data class ImuReading(
    val rollX: Float = 0f,
    val pitchY: Float = 0f,
    val yawZ: Float = 0f,
    val ax: Float = 0f,
    val ay: Float = 0f,
    val az: Float = 0f,
    val gx: Float = 0f,
    val gy: Float = 0f,
    val gz: Float = 0f,
    val mx: Float = 0f,
    val my: Float = 0f,
    val mz: Float = 0f,
    val filter: ImuFilterType = ImuFilterType.MADGWICK,
    val activity: String = "STILL",
    val activityLevel: Float = 0f,
    val speedMps: Float = 0f,
    val stepCount: Int = 0,
    val tapCount: Int = 0,
    val lastTapMs: Long = 0L,
    val isTilted: Boolean = false
) {
    fun toEsp32Json(): String {
        return String.format(
            Locale.US,
            """{"m":"imu","f":"%s","x":%.1f,"y":%.1f,"z":%.1f,"act":"%s","spd":%.2f,"steps":%d,"taps":%d,"ax":%.2f,"ay":%.2f,"az":%.2f}""",
            filter.name,
            rollX,
            pitchY,
            yawZ,
            activity,
            speedMps,
            stepCount,
            tapCount,
            ax,
            ay,
            az
        )
    }
}

/**
 * 9-axis smartphone IMU reader (Accelerometer + Gyroscope + Magnetometer)
 * supporting Raw, Kalman, Madgwick, and Mahony sensor fusion filters.
 */
class ImuSensorEngine(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val magSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val _reading = MutableStateFlow(ImuReading())
    val reading: StateFlow<ImuReading> = _reading.asStateFlow()

    private val _filterType = MutableStateFlow(ImuFilterType.MADGWICK)
    val filterType: StateFlow<ImuFilterType> = _filterType.asStateFlow()

    private val _mirrorX = MutableStateFlow(false)
    val mirrorX: StateFlow<Boolean> = _mirrorX.asStateFlow()

    private val _mirrorY = MutableStateFlow(false)
    val mirrorY: StateFlow<Boolean> = _mirrorY.asStateFlow()

    private val _mirrorZ = MutableStateFlow(false)
    val mirrorZ: StateFlow<Boolean> = _mirrorZ.asStateFlow()

    @Volatile private var tareRoll = 0f
    @Volatile private var tarePitch = 0f
    @Volatile private var tareYaw = 0f
    @Volatile private var rawRollDeg = 0f
    @Volatile private var rawPitchDeg = 0f
    @Volatile private var rawYawDeg = 0f

    private var isRunning = false
    private var lastGyroNs = 0L

    private val accel = FloatArray(3)
    private val gyro = FloatArray(3)
    private val mag = FloatArray(3)
    private val gravity = floatArrayOf(0f, 0f, 9.81f)
    private var hasMag = false

    private var stepCount = 0
    private var tapCount = 0
    private var lastTapMs = 0L
    private var lastStepMs = 0L
    private var prevStepAbove = false
    private var estimatedSpeedMps = 0f

    private val kalmanRoll = Kalman1D()
    private val kalmanPitch = Kalman1D()
    private val madgwick = MadgwickFilter()
    private val mahony = MahonyFilter()

    fun setFilter(type: ImuFilterType) {
        _filterType.value = type
        kalmanRoll.reset()
        kalmanPitch.reset()
        madgwick.reset()
        mahony.reset()
    }

    fun toggleMirrorX() {
        _mirrorX.value = !_mirrorX.value
    }

    fun toggleMirrorY() {
        _mirrorY.value = !_mirrorY.value
    }

    fun toggleMirrorZ() {
        _mirrorZ.value = !_mirrorZ.value
    }

    fun tare() {
        tareRoll = rawRollDeg
        tarePitch = rawPitchDeg
        tareYaw = rawYawDeg
    }

    fun resetTare() {
        tareRoll = 0f
        tarePitch = 0f
        tareYaw = 0f
    }

    fun resetFusionCounters() {
        stepCount = 0
        tapCount = 0
        lastTapMs = 0L
        estimatedSpeedMps = 0f
    }

    private fun wrapAngle180(angle: Float): Float {
        var a = angle
        while (a > 180f) a -= 360f
        while (a < -180f) a += 360f
        return a
    }

    private var simulationJob: Job? = null

    fun start() {
        if (isRunning) return
        val sm = sensorManager
        lastGyroNs = 0L
        val hasSensors = accelSensor != null && gyroSensor != null
        if (hasSensors && sm != null) {
            accelSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            gyroSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            magSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        } else {
            startSimulationLoop()
        }
        isRunning = true
    }

    fun stop() {
        if (!isRunning) return
        sensorManager?.unregisterListener(this)
        simulationJob?.cancel()
        simulationJob = null
        isRunning = false
    }

    private fun startSimulationLoop() {
        simulationJob?.cancel()
        simulationJob = CoroutineScope(Dispatchers.Default + SupervisorJob()).launch {
            var t = 0f
            while (isRunning) {
                t += 0.05f
                val simRoll = (sin(t.toDouble()) * 25.0).toFloat()
                val simPitch = (cos(t.toDouble() * 0.8) * 20.0).toFloat()
                val simYaw = (t * 10f) % 360f - 180f
                val simAx = (sin(t.toDouble()) * 1.5).toFloat()
                val simAy = (cos(t.toDouble()) * 1.5).toFloat()
                val simAz = (9.81 + sin(t.toDouble() * 2.0) * 0.5).toFloat()

                stepCount = (t * 2).toInt()
                tapCount = if ((t * 0.5).toInt() % 5 == 0) 1 else 0
                estimatedSpeedMps = (1.2f + sin(t.toDouble()).toFloat() * 0.5f).coerceAtLeast(0f)

                val reading = ImuReading(
                    rollX = simRoll,
                    pitchY = simPitch,
                    yawZ = simYaw,
                    ax = simAx,
                    ay = simAy,
                    az = simAz,
                    gx = 0.1f,
                    gy = 0.1f,
                    gz = 0.05f,
                    mx = 30f,
                    my = 10f,
                    mz = -20f,
                    filter = _filterType.value,
                    activity = if (estimatedSpeedMps > 0.5f) "WALKING" else "STILL",
                    activityLevel = estimatedSpeedMps * 0.5f,
                    speedMps = estimatedSpeedMps,
                    stepCount = stepCount,
                    tapCount = tapCount,
                    lastTapMs = if (tapCount > 0) System.currentTimeMillis() else lastTapMs,
                    isTilted = abs(simRoll) > 15f || abs(simPitch) > 15f
                )
                _reading.value = reading
                delay(50L)
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, accel, 0, 3)
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(event.values, 0, mag, 0, 3)
                hasMag = true
            }
            Sensor.TYPE_GYROSCOPE -> {
                System.arraycopy(event.values, 0, gyro, 0, 3)
                val dt = if (lastGyroNs == 0L) 0.02f else ((event.timestamp - lastGyroNs) * 1e-9f).coerceIn(0.001f, 0.1f)
                lastGyroNs = event.timestamp
                updateOrientation(dt)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun updateOrientation(dt: Float) {
        val ax = accel[0]
        val ay = accel[1]
        val az = accel[2]
        val gx = gyro[0]
        val gy = gyro[1]
        val gz = gyro[2]
        val mx = mag[0]
        val my = mag[1]
        val mz = mag[2]

        val rawRoll = atan2(ay, az) * RAD_TO_DEG
        val rawPitch = atan2(-ax, sqrt(ay * ay + az * az)) * RAD_TO_DEG
        val rawYaw = computeTiltCompensatedYaw(rawRoll * DEG_TO_RAD, rawPitch * DEG_TO_RAD, mx, my, mz)

        val filter = _filterType.value
        val (r, p, y) = when (filter) {
            ImuFilterType.RAW -> Triple(rawRoll, rawPitch, rawYaw)
            ImuFilterType.KALMAN -> {
                val kr = kalmanRoll.update(rawRoll, gx * RAD_TO_DEG, dt)
                val kp = kalmanPitch.update(rawPitch, gy * RAD_TO_DEG, dt)
                Triple(kr, kp, rawYaw)
            }
            ImuFilterType.MADGWICK -> {
                if (hasMag) madgwick.update9Dof(gx, gy, gz, ax, ay, az, mx, my, mz, dt)
                else madgwick.update6Dof(gx, gy, gz, ax, ay, az, dt)
                madgwick.toEulerDeg()
            }
            ImuFilterType.MAHONY -> {
                if (hasMag) mahony.update9Dof(gx, gy, gz, ax, ay, az, mx, my, mz, dt)
                else mahony.update6Dof(gx, gy, gz, ax, ay, az, dt)
                mahony.toEulerDeg()
            }
        }

        rawRollDeg = r
        rawPitchDeg = p
        rawYawDeg = y

        val sx = if (_mirrorX.value) -1f else 1f
        val sy = if (_mirrorY.value) -1f else 1f
        val sz = if (_mirrorZ.value) -1f else 1f

        val finalRoll = wrapAngle180(r - tareRoll) * sx
        val finalPitch = wrapAngle180(p - tarePitch) * sy
        val finalYaw = wrapAngle180(y - tareYaw) * sz

        // High-pass linear acceleration (gravity separation)
        val gAlpha = 0.82f
        gravity[0] = gAlpha * gravity[0] + (1f - gAlpha) * ax
        gravity[1] = gAlpha * gravity[1] + (1f - gAlpha) * ay
        gravity[2] = gAlpha * gravity[2] + (1f - gAlpha) * az
        val linX = ax - gravity[0]
        val linY = ay - gravity[1]
        val linZ = az - gravity[2]
        val linMag = sqrt(linX * linX + linY * linY + linZ * linZ)
        val gyroMag = sqrt(gx * gx + gy * gy + gz * gz)
        val nowMs = System.currentTimeMillis()

        // Tap / Bump detection (sharp impulse with 250ms debounce)
        if (linMag > 7.5f && (nowMs - lastTapMs) > 250L) {
            tapCount++
            lastTapMs = nowMs
        }

        // Step detection (rhythmic vertical/linear peak with 320ms debounce)
        val stepAbove = linMag in 1.6f..6.8f
        if (stepAbove && !prevStepAbove && (nowMs - lastStepMs) > 320L) {
            stepCount++
            lastStepMs = nowMs
        }
        prevStepAbove = stepAbove

        // Activity classification
        val activity = when {
            linMag < 0.35f && gyroMag < 0.15f -> "STILL"
            linMag >= 5.0f -> "FAST / SHAKE"
            (nowMs - lastStepMs) < 1200L -> "WALKING"
            else -> "MOVING"
        }
        val activityLevel = (linMag / 6.0f).coerceIn(0f, 1f)

        // Speed estimation with Zero-Velocity Update (ZUPT) decay when stationary
        if (activity == "STILL") {
            estimatedSpeedMps *= 0.70f
            if (estimatedSpeedMps < 0.03f) estimatedSpeedMps = 0f
        } else {
            val deltaV = (linMag - 0.30f).coerceAtLeast(0f) * dt
            estimatedSpeedMps = (estimatedSpeedMps * 0.96f + deltaV).coerceIn(0f, 12f)
        }

        val isTilted = kotlin.math.abs(finalRoll) > 45f || kotlin.math.abs(finalPitch) > 45f

        _reading.value = ImuReading(
            rollX = finalRoll,
            pitchY = finalPitch,
            yawZ = finalYaw,
            ax = ax * sx,
            ay = ay * sy,
            az = az * sz,
            gx = gx * sx,
            gy = gy * sy,
            gz = gz * sz,
            mx = mx * sx,
            my = my * sy,
            mz = mz * sz,
            filter = filter,
            activity = activity,
            activityLevel = activityLevel,
            speedMps = estimatedSpeedMps,
            stepCount = stepCount,
            tapCount = tapCount,
            lastTapMs = lastTapMs,
            isTilted = isTilted
        )
    }

    private fun computeTiltCompensatedYaw(
        rollRad: Float,
        pitchRad: Float,
        mx: Float,
        my: Float,
        mz: Float
    ): Float {
        if (!hasMag) return 0f
        val xh = mx * cos(pitchRad) + mz * sin(pitchRad)
        val yh = mx * sin(rollRad) * sin(pitchRad) + my * cos(rollRad) - mz * sin(rollRad) * cos(pitchRad)
        return atan2(-yh, xh) * RAD_TO_DEG
    }

    private class Kalman1D {
        private var qAngle = 0.001f
        private var qBias = 0.003f
        private var rMeasure = 0.03f
        private var angle = 0f
        private var bias = 0f
        private var p00 = 0f
        private var p01 = 0f
        private var p10 = 0f
        private var p11 = 0f

        fun update(newAngle: Float, newRate: Float, dt: Float): Float {
            val rate = newRate - bias
            angle += dt * rate
            p00 += dt * (dt * p11 - p01 - p10 + qAngle)
            p01 -= dt * p11
            p10 -= dt * p11
            p11 += qBias * dt

            val y = newAngle - angle
            val s = p00 + rMeasure
            val k0 = p00 / s
            val k1 = p10 / s
            angle += k0 * y
            bias += k1 * y

            val p00T = p00
            val p01T = p01
            p00 -= k0 * p00T
            p01 -= k0 * p01T
            p10 -= k1 * p00T
            p11 -= k1 * p01T
            return angle
        }

        fun reset() {
            angle = 0f; bias = 0f; p00 = 0f; p01 = 0f; p10 = 0f; p11 = 0f
        }
    }

    private class MadgwickFilter(private val beta: Float = 0.1f) {
        private var q0 = 1f
        private var q1 = 0f
        private var q2 = 0f
        private var q3 = 0f

        fun reset() {
            q0 = 1f; q1 = 0f; q2 = 0f; q3 = 0f
        }

        fun update6Dof(gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float, dt: Float) {
            var qDot1 = 0.5f * (-q1 * gx - q2 * gy - q3 * gz)
            var qDot2 = 0.5f * (q0 * gx + q2 * gz - q3 * gy)
            var qDot3 = 0.5f * (q0 * gy - q1 * gz + q3 * gx)
            var qDot4 = 0.5f * (q0 * gz + q1 * gy - q2 * gx)

            val norm = sqrt(ax * ax + ay * ay + az * az)
            if (norm > 1e-4f) {
                val nAx = ax / norm; val nAy = ay / norm; val nAz = az / norm
                val _2q0 = 2f * q0; val _2q1 = 2f * q1; val _2q2 = 2f * q2; val _2q3 = 2f * q3
                val _4q0 = 4f * q0; val _4q1 = 4f * q1; val _4q2 = 4f * q2
                val _8q1 = 8f * q1; val _8q2 = 8f * q2
                val q0q0 = q0 * q0; val q1q1 = q1 * q1; val q2q2 = q2 * q2; val q3q3 = q3 * q3

                var s0 = _4q0 * q2q2 + _2q2 * nAx + _4q0 * q1q1 - _2q1 * nAy
                var s1 = _4q1 * q3q3 - _2q3 * nAx + 4f * q0q0 * q1 - _2q0 * nAy - _4q1 + _8q1 * q1q1 + _8q1 * q2q2 + _4q1 * nAz
                var s2 = 4f * q0q0 * q2 + _2q0 * nAx + _4q2 * q3q3 - _2q3 * nAy - _4q2 + _8q2 * q1q1 + _8q2 * q2q2 + _4q2 * nAz
                var s3 = 4f * q1q1 * q3 - _2q1 * nAx + 4f * q2q2 * q3 - _2q2 * nAy

                val sNorm = sqrt(s0 * s0 + s1 * s1 + s2 * s2 + s3 * s3)
                if (sNorm > 1e-6f) {
                    s0 /= sNorm; s1 /= sNorm; s2 /= sNorm; s3 /= sNorm
                    qDot1 -= beta * s0; qDot2 -= beta * s1; qDot3 -= beta * s2; qDot4 -= beta * s3
                }
            }
            q0 += qDot1 * dt; q1 += qDot2 * dt; q2 += qDot3 * dt; q3 += qDot4 * dt
            normalizeQuat()
        }

        fun update9Dof(
            gx: Float, gy: Float, gz: Float,
            ax: Float, ay: Float, az: Float,
            mx: Float, my: Float, mz: Float,
            dt: Float
        ) {
            val mNorm = sqrt(mx * mx + my * my + mz * mz)
            if (mNorm < 1e-4f) {
                update6Dof(gx, gy, gz, ax, ay, az, dt)
                return
            }
            val aNorm = sqrt(ax * ax + ay * ay + az * az)
            if (aNorm < 1e-4f) return
            val nAx = ax / aNorm; val nAy = ay / aNorm; val nAz = az / aNorm
            val nMx = mx / mNorm; val nMy = my / mNorm; val nMz = mz / mNorm

            val _2q0mx = 2f * q0 * nMx; val _2q0my = 2f * q0 * nMy; val _2q0mz = 2f * q0 * nMz
            val _2q1mx = 2f * q1 * nMx
            val _2q0 = 2f * q0; val _2q1 = 2f * q1; val _2q2 = 2f * q2; val _2q3 = 2f * q3
            val _2q0q2 = 2f * q0 * q2; val _2q2q3 = 2f * q2 * q3
            val q0q0 = q0 * q0; val q0q1 = q0 * q1; val q0q2 = q0 * q2; val q0q3 = q0 * q3
            val q1q1 = q1 * q1; val q1q2 = q1 * q2; val q1q3 = q1 * q3
            val q2q2 = q2 * q2; val q2q3 = q2 * q3; val q3q3 = q3 * q3

            val hx = nMx * q0q0 - _2q0my * q3 + _2q0mz * q2 + nMx * q1q1 + _2q1 * nMy * q2 + _2q1 * nMz * q3 - nMx * q2q2 - nMx * q3q3
            val hy = _2q0mx * q3 + nMy * q0q0 - _2q0mz * q1 + _2q1mx * q2 - nMy * q1q1 + nMy * q2q2 + _2q2 * nMz * q3 - nMy * q3q3
            val _2bx = sqrt(hx * hx + hy * hy)
            val _2bz = -_2q0mx * q2 + _2q0my * q1 + nMz * q0q0 + _2q1mx * q3 - nMz * q1q1 + _2q2 * nMy * q3 - nMz * q2q2 + nMz * q3q3
            val _4bx = 2f * _2bx; val _4bz = 2f * _2bz

            var s0 = -_2q2 * (2f * q1q3 - _2q0q2 - nAx) + _2q1 * (2f * q0q1 + _2q2q3 - nAy) - _2bz * q2 * (_2bx * (0.5f - q2q2 - q3q3) + _2bz * (q1q3 - q0q2) - nMx) + (-_2bx * q3 + _2bz * q1) * (_2bx * (q1q2 - q0q3) + _2bz * (q0q1 + q2q3) - nMy) + _2bx * q2 * (_2bx * (q0q2 + q1q3) + _2bz * (0.5f - q1q1 - q2q2) - nMz)
            var s1 = _2q3 * (2f * q1q3 - _2q0q2 - nAx) + _2q0 * (2f * q0q1 + _2q2q3 - nAy) - 4f * q1 * (1f - 2f * q1q1 - 2f * q2q2 - nAz) + _2bz * q3 * (_2bx * (0.5f - q2q2 - q3q3) + _2bz * (q1q3 - q0q2) - nMx) + (_2bx * q2 + _2bz * q0) * (_2bx * (q1q2 - q0q3) + _2bz * (q0q1 + q2q3) - nMy) + (_2bx * q3 - _4bz * q1) * (_2bx * (q0q2 + q1q3) + _2bz * (0.5f - q1q1 - q2q2) - nMz)
            var s2 = -_2q0 * (2f * q1q3 - _2q0q2 - nAx) + _2q3 * (2f * q0q1 + _2q2q3 - nAy) - 4f * q2 * (1f - 2f * q1q1 - 2f * q2q2 - nAz) + (-_4bx * q2 - _2bz * q0) * (_2bx * (0.5f - q2q2 - q3q3) + _2bz * (q1q3 - q0q2) - nMx) + (_2bx * q1 + _2bz * q3) * (_2bx * (q1q2 - q0q3) + _2bz * (q0q1 + q2q3) - nMy) + (_2bx * q0 - _4bz * q2) * (_2bx * (q0q2 + q1q3) + _2bz * (0.5f - q1q1 - q2q2) - nMz)
            var s3 = _2q1 * (2f * q1q3 - _2q0q2 - nAx) + _2q2 * (2f * q0q1 + _2q2q3 - nAy) + (-_4bx * q3 + _2bz * q1) * (_2bx * (0.5f - q2q2 - q3q3) + _2bz * (q1q3 - q0q2) - nMx) + (-_2bx * q0 + _2bz * q2) * (_2bx * (q1q2 - q0q3) + _2bz * (q0q1 + q2q3) - nMy) + _2bx * q1 * (_2bx * (q0q2 + q1q3) + _2bz * (0.5f - q1q1 - q2q2) - nMz)

            val sNorm = sqrt(s0 * s0 + s1 * s1 + s2 * s2 + s3 * s3)
            if (sNorm > 1e-6f) {
                s0 /= sNorm; s1 /= sNorm; s2 /= sNorm; s3 /= sNorm
            }
            val qDot1 = 0.5f * (-q1 * gx - q2 * gy - q3 * gz) - beta * s0
            val qDot2 = 0.5f * (q0 * gx + q2 * gz - q3 * gy) - beta * s1
            val qDot3 = 0.5f * (q0 * gy - q1 * gz + q3 * gx) - beta * s2
            val qDot4 = 0.5f * (q0 * gz + q1 * gy - q2 * gx) - beta * s3

            q0 += qDot1 * dt; q1 += qDot2 * dt; q2 += qDot3 * dt; q3 += qDot4 * dt
            normalizeQuat()
        }

        private fun normalizeQuat() {
            val n = sqrt(q0 * q0 + q1 * q1 + q2 * q2 + q3 * q3)
            if (n > 1e-6f) {
                q0 /= n; q1 /= n; q2 /= n; q3 /= n
            }
        }

        fun toEulerDeg(): Triple<Float, Float, Float> {
            val roll = atan2(2f * (q0 * q1 + q2 * q3), 1f - 2f * (q1 * q1 + q2 * q2)) * RAD_TO_DEG
            val sinp = (2f * (q0 * q2 - q3 * q1)).coerceIn(-1f, 1f)
            val pitch = kotlin.math.asin(sinp) * RAD_TO_DEG
            val yaw = atan2(2f * (q0 * q3 + q1 * q2), 1f - 2f * (q2 * q2 + q3 * q3)) * RAD_TO_DEG
            return Triple(roll, pitch, yaw)
        }
    }

    private class MahonyFilter(private val kp: Float = 1.0f, private val ki: Float = 0.02f) {
        private var q0 = 1f; private var q1 = 0f; private var q2 = 0f; private var q3 = 0f
        private var ix = 0f; private var iy = 0f; private var iz = 0f

        fun reset() {
            q0 = 1f; q1 = 0f; q2 = 0f; q3 = 0f; ix = 0f; iy = 0f; iz = 0f
        }

        fun update6Dof(gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float, dt: Float) {
            var mgx = gx; var mgy = gy; var mgz = gz
            val aNorm = sqrt(ax * ax + ay * ay + az * az)
            if (aNorm > 1e-4f) {
                val nAx = ax / aNorm; val nAy = ay / aNorm; val nAz = az / aNorm
                val vx = q1 * q3 - q0 * q2
                val vy = q0 * q1 + q2 * q3
                val vz = q0 * q0 - 0.5f + q3 * q3
                val ex = nAy * vz - nAz * vy
                val ey = nAz * vx - nAx * vz
                val ez = nAx * vy - nAy * vx
                ix += ki * ex * dt; iy += ki * ey * dt; iz += ki * ez * dt
                mgx += kp * ex + ix; mgy += kp * ey + iy; mgz += kp * ez + iz
            }
            integrate(mgx, mgy, mgz, dt)
        }

        fun update9Dof(
            gx: Float, gy: Float, gz: Float,
            ax: Float, ay: Float, az: Float,
            mx: Float, my: Float, mz: Float,
            dt: Float
        ) {
            val mNorm = sqrt(mx * mx + my * my + mz * mz)
            if (mNorm < 1e-4f) {
                update6Dof(gx, gy, gz, ax, ay, az, dt)
                return
            }
            val aNorm = sqrt(ax * ax + ay * ay + az * az)
            if (aNorm < 1e-4f) return
            val nAx = ax / aNorm; val nAy = ay / aNorm; val nAz = az / aNorm
            val nMx = mx / mNorm; val nMy = my / mNorm; val nMz = mz / mNorm

            val q0q0 = q0 * q0; val q0q1 = q0 * q1; val q0q2 = q0 * q2; val q0q3 = q0 * q3
            val q1q1 = q1 * q1; val q1q2 = q1 * q2; val q1q3 = q1 * q3
            val q2q2 = q2 * q2; val q2q3 = q2 * q3; val q3q3 = q3 * q3

            val hx = 2f * (nMx * (0.5f - q2q2 - q3q3) + nMy * (q1q2 - q0q3) + nMz * (q1q3 + q0q2))
            val hy = 2f * (nMx * (q1q2 + q0q3) + nMy * (0.5f - q1q1 - q3q3) + nMz * (q2q3 - q0q1))
            val bx = sqrt(hx * hx + hy * hy)
            val bz = 2f * (nMx * (q1q3 - q0q2) + nMy * (q2q3 + q0q1) + nMz * (0.5f - q1q1 - q2q2))

            val vx = q1q3 - q0q2
            val vy = q0q1 + q2q3
            val vz = q0q0 - 0.5f + q3q3
            val wx = bx * (0.5f - q2q2 - q3q3) + bz * (q1q3 - q0q2)
            val wy = bx * (q1q2 - q0q3) + bz * (q0q1 + q2q3)
            val wz = bx * (q0q2 + q1q3) + bz * (0.5f - q1q1 - q2q2)

            val ex = (nAy * vz - nAz * vy) + (nMy * wz - nMz * wy)
            val ey = (nAz * vx - nAx * vz) + (nMz * wx - nMx * wz)
            val ez = (nAx * vy - nAy * vx) + (nMx * wy - nMy * wx)

            ix += ki * ex * dt; iy += ki * ey * dt; iz += ki * ez * dt
            integrate(gx + kp * ex + ix, gy + kp * ey + iy, gz + kp * ez + iz, dt)
        }

        private fun integrate(gx: Float, gy: Float, gz: Float, dt: Float) {
            val h = 0.5f * dt
            val qa = q0; val qb = q1; val qc = q2
            q0 += (-qb * gx - qc * gy - q3 * gz) * h
            q1 += (qa * gx + qc * gz - q3 * gy) * h
            q2 += (qa * gy - qb * gz + q3 * gx) * h
            q3 += (qa * gz + qb * gy - qc * gx) * h
            val n = sqrt(q0 * q0 + q1 * q1 + q2 * q2 + q3 * q3)
            if (n > 1e-6f) {
                q0 /= n; q1 /= n; q2 /= n; q3 /= n
            }
        }

        fun toEulerDeg(): Triple<Float, Float, Float> {
            val roll = atan2(2f * (q0 * q1 + q2 * q3), 1f - 2f * (q1 * q1 + q2 * q2)) * RAD_TO_DEG
            val sinp = (2f * (q0 * q2 - q3 * q1)).coerceIn(-1f, 1f)
            val pitch = kotlin.math.asin(sinp) * RAD_TO_DEG
            val yaw = atan2(2f * (q0 * q3 + q1 * q2), 1f - 2f * (q2 * q2 + q3 * q3)) * RAD_TO_DEG
            return Triple(roll, pitch, yaw)
        }
    }

    companion object {
        private const val RAD_TO_DEG = (180.0 / PI).toFloat()
        private const val DEG_TO_RAD = (PI / 180.0).toFloat()
    }
}
