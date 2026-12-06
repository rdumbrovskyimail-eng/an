package an.dynamics

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import an.core.ClinicalSafetyGuardrails
import an.core.FrameVisualState
import an.core.HardwareDisplaySpec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Без-GC One-Euro Filter (Casiez et al., CHI 2012) для 60 Гц потока датчиков:
 * подавляет микротремор руки в покое и мгновенно реагирует на намеренный наклон для 3D-параллакса.
 */
class OneEuroScalarFilter(
    private val minCutoffHz: Float = 1.05f,
    private val speedSlopeBeta: Float = 0.50f,
    private val derivativeCutoffHz: Float = 1.40f
) {
    private var initialized: Boolean = false
    private var prevFilteredValue: Float = 0f
    private var prevFilteredDerivative: Float = 0f

    fun reset() {
        initialized = false
        prevFilteredValue = 0f
        prevFilteredDerivative = 0f
    }

    fun filter(rawValue: Float, dtSeconds: Float): Float {
        if (!initialized) {
            initialized = true
            prevFilteredValue = rawValue
            prevFilteredDerivative = 0f
            return rawValue
        }
        val dt = dtSeconds.coerceIn(0.004f, 0.050f)
        val rawDerivative = (rawValue - prevFilteredValue) / dt
        val alphaDeriv = computeAlpha(derivativeCutoffHz, dt)
        val smoothedDeriv = prevFilteredDerivative + alphaDeriv * (rawDerivative - prevFilteredDerivative)
        prevFilteredDerivative = smoothedDeriv

        val adaptiveCutoff = minCutoffHz + speedSlopeBeta * abs(smoothedDeriv)
        val alphaVal = computeAlpha(adaptiveCutoff, dt)
        val result = prevFilteredValue + alphaVal * (rawValue - prevFilteredValue)
        prevFilteredValue = result
        return result
    }

    private fun computeAlpha(cutoffHz: Float, dt: Float): Float {
        val tau = 1.0f / (2.0f * PI.toFloat() * cutoffHz.coerceAtLeast(0.05f))
        return 1.0f / (1.0f + tau / dt)
    }
}

/**
 * Фиксированный пул волн от касаний экрана без единой аллокации памяти в 60.000 Гц рендерере.
 * Поддерживает до 10 одновременных дисперсионных волн на глади воды.
 */
class SomatosensoryRipplePool(val maxRipples: Int = 10) {
    val originX = FloatArray(maxRipples)
    val originY = FloatArray(maxRipples)
    val ageSeconds = FloatArray(maxRipples)
    val maxDurationSeconds = FloatArray(maxRipples)
    val strength = FloatArray(maxRipples)
    val active = BooleanArray(maxRipples)

    private var overwriteCursor: Int = 0

    fun clear() {
        active.fill(false)
        ageSeconds.fill(0f)
        strength.fill(0f)
        overwriteCursor = 0
    }

    fun spawnRipple(normX: Float, normY: Float, initialStrength: Float, durationSec: Float = 2.7f) {
        var targetSlot = -1
        for (i in 0 until maxRipples) {
            if (!active[i]) {
                targetSlot = i
                break
            }
        }
        if (targetSlot == -1) {
            targetSlot = overwriteCursor
            overwriteCursor = (overwriteCursor + 1) % maxRipples
        }

        originX[targetSlot] = normX.coerceIn(0f, 1f)
        originY[targetSlot] = normY.coerceIn(0f, 1f)
        ageSeconds[targetSlot] = 0f
        maxDurationSeconds[targetSlot] = durationSec.coerceIn(1.0f, 4.5f)
        strength[targetSlot] = initialStrength.coerceIn(0.05f, 1.0f)
        active[targetSlot] = true
    }

    fun advanceFrame(dtSec: Float) {
        for (i in 0 until maxRipples) {
            if (!active[i]) continue
            val nextAge = ageSeconds[i] + dtSec
            if (nextAge >= maxDurationSeconds[i]) {
                active[i] = false
                strength[i] = 0f
            } else {
                ageSeconds[i] = nextAge
            }
        }
    }

    /**
     * Inline-итератор волн для упаковки в uniform `float4[10]` AGSL-шейдеров.
     * Поддерживает Kotlin 2.2 non-local `break` / `continue`.
     */
    inline fun forEachWave(visitor: (slot: Int, x: Float, y: Float, radiusProgress: Float, alpha: Float) -> Unit) {
        for (i in 0 until maxRipples) {
            if (!active[i]) continue
            val p = (ageSeconds[i] / maxDurationSeconds[i]).coerceIn(0f, 1f)
            val fadeIn = (p / 0.04f).coerceIn(0f, 1f)
            val fadeOut = (1f - p) * (1f - p)
            val env = strength[i] * fadeIn * fadeOut
            visitor(i, originX[i], originY[i], p, env)
        }
    }
}

/**
 * Сенсомоторное поле движка `an`:
 * 1) Аппаратная обработка гироскопа (TYPE_GAME_ROTATION_VECTOR) относительно плавно
 *    адаптирующейся позы пользователя — комфортно работает стоя, сидя и лёжа;
 * 2) Анти-Трокслер квазипериодический микро-дрейф поля (защита от диссоциативного зависания);
 * 3) Демпфированный 2D-пружинный курсор, 10-слотовый пул волн и расчёт соматической теплоты ладони;
 * 4) Вызывается строго 1 раз за кадр 60.000 Hz.
 */
class SomaticSpringField(context: Context) : SensorEventListener {

    private val sensorManager: SensorManager =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val gameRotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    val ripplePool = SomatosensoryRipplePool(maxRipples = 10)

    private val filterX = OneEuroScalarFilter(minCutoffHz = 1.0f, speedSlopeBeta = 0.55f)
    private val filterY = OneEuroScalarFilter(minCutoffHz = 1.0f, speedSlopeBeta = 0.55f)

    private val currentQuat = FloatArray(4).apply { this[3] = 1f }
    private val baselineQuat = FloatArray(4).apply { this[3] = 1f }
    @Volatile private var hasQuaternionBaseline: Boolean = false
    @Volatile private var rawDeltaTiltX: Float = 0f
    @Volatile private var rawDeltaTiltY: Float = 0f

    // Состояние касания экрана и критически демпфированной 2D-пружины
    private var pointerDown: Boolean = false
    private var targetTouchX: Float = 0.5f
    private var targetTouchY: Float = 0.5f
    private var springTouchX: Float = 0.5f
    private var springTouchY: Float = 0.5f
    private var touchVelX: Float = 0f
    private var touchVelY: Float = 0f
    private var lastRippleSpawnX: Float = 0.5f
    private var lastRippleSpawnY: Float = 0.5f
    private var rippleCooldownFrames: Int = 0

    var touchEnergy: Float = 0f
        private set
    var touchSpeedNormalized: Float = 0f
        private set
    var palmGroundingWarmth: Float = 0f
        private set
    var antiTroxlerDriftX: Float = 0f
        private set
    var antiTroxlerDriftY: Float = 0f
        private set

    var smoothedParallaxX: Float = 0f
        private set
    var smoothedParallaxY: Float = 0f
        private set

    private var sensorsRegistered: Boolean = false
    private var driftTimeAccumSec: Double = 0.0

    fun startSensors() {
        if (sensorsRegistered) return
        val sensor = gameRotationSensor ?: return
        sensorsRegistered = sensorManager.registerListener(
            this,
            sensor,
            SensorManager.SENSOR_DELAY_GAME
        )
    }

    fun stopSensors() {
        if (!sensorsRegistered) return
        sensorManager.unregisterListener(this)
        sensorsRegistered = false
    }

    fun recalibratePostureBaseline() {
        hasQuaternionBaseline = false
        filterX.reset()
        filterY.reset()
    }

    fun reset() {
        ripplePool.clear()
        filterX.reset()
        filterY.reset()
        hasQuaternionBaseline = false
        rawDeltaTiltX = 0f
        rawDeltaTiltY = 0f
        pointerDown = false
        targetTouchX = 0.5f
        targetTouchY = 0.5f
        springTouchX = 0.5f
        springTouchY = 0.5f
        touchVelX = 0f
        touchVelY = 0f
        touchEnergy = 0f
        touchSpeedNormalized = 0f
        palmGroundingWarmth = 0f
        antiTroxlerDriftX = 0f
        antiTroxlerDriftY = 0f
        smoothedParallaxX = 0f
        smoothedParallaxY = 0f
        driftTimeAccumSec = 0.0
    }

    fun onTouchDown(normX: Float, normY: Float) {
        val nx = normX.coerceIn(0f, 1f)
        val ny = normY.coerceIn(0f, 1f)
        pointerDown = true
        targetTouchX = nx
        targetTouchY = ny
        if (touchEnergy < 0.08f) {
            springTouchX = nx
            springTouchY = ny
            touchVelX = 0f
            touchVelY = 0f
        }
        ripplePool.spawnRipple(nx, ny, initialStrength = 0.86f, durationSec = 2.9f)
        lastRippleSpawnX = nx
        lastRippleSpawnY = ny
        rippleCooldownFrames = 5
    }

    fun onTouchMove(normX: Float, normY: Float) {
        val nx = normX.coerceIn(0f, 1f)
        val ny = normY.coerceIn(0f, 1f)
        pointerDown = true
        targetTouchX = nx
        targetTouchY = ny

        val dx = nx - lastRippleSpawnX
        val dy = ny - lastRippleSpawnY
        val dist = sqrt(dx * dx + dy * dy)
        if (dist > 0.070f && rippleCooldownFrames <= 0) {
            val speedScaledStrength = (0.45f + dist * 2.15f).coerceIn(0.40f, 0.92f)
            ripplePool.spawnRipple(nx, ny, initialStrength = speedScaledStrength, durationSec = 2.5f)
            lastRippleSpawnX = nx
            lastRippleSpawnY = ny
            rippleCooldownFrames = 6
        }
    }

    fun onTouchUp() {
        pointerDown = false
    }

    /**
     * Однократное обновление физики поля за кадр 60.000 Hz и запись в FrameVisualState.
     */
    fun stepFrame60Hz(state: FrameVisualState) {
        val dt = HardwareDisplaySpec.FRAME_DURATION_SEC
        if (rippleCooldownFrames > 0) rippleCooldownFrames--

        // 1. Анти-Трокслер квазипериодический микро-дрейф (несоизмеримые частоты 1 : sqrt(2) : phi)
        driftTimeAccumSec += dt.toDouble()
        val omega = max(
            ClinicalSafetyGuardrails.MIN_ANTI_TROXLER_DRIFT_RAD_PER_SEC,
            0.068f
        ).toDouble()
        val t = driftTimeAccumSec * omega
        antiTroxlerDriftX = (0.014 * sin(t) + 0.007 * cos(t * 1.41421356)).toFloat()
        antiTroxlerDriftY = (0.011 * cos(t * 1.61803399) + 0.005 * sin(t * 2.23606798)).toFloat()

        // 2. One-Euro фильтрация относительного наклона устройства
        val filteredRoll = filterX.filter(rawDeltaTiltY, dt)
        val filteredPitch = filterY.filter(rawDeltaTiltX, dt)

        val gain = state.gyroParallaxGain.coerceIn(0f, 1.2f)
        val boundedX = tanh((filteredRoll * 2.2f).toDouble()).toFloat() * 0.16f * gain
        val boundedY = tanh((filteredPitch * 2.2f).toDouble()).toFloat() * 0.12f * gain
        smoothedParallaxX = boundedX
        smoothedParallaxY = boundedY

        state.gyroParallaxX = boundedX
        state.gyroParallaxY = boundedY

        // 3. Критически демпфированная 2D-пружина касания (omega_n = 14 rad/s, zeta = 0.92)
        val omegaN = 14.0f
        val zeta = 0.92f
        val ax = omegaN * omegaN * (targetTouchX - springTouchX) - 2.0f * zeta * omegaN * touchVelX
        val ay = omegaN * omegaN * (targetTouchY - springTouchY) - 2.0f * zeta * omegaN * touchVelY
        touchVelX += ax * dt
        touchVelY += ay * dt
        springTouchX = (springTouchX + touchVelX * dt).coerceIn(0f, 1f)
        springTouchY = (springTouchY + touchVelY * dt).coerceIn(0f, 1f)

        val speed = sqrt(touchVelX * touchVelX + touchVelY * touchVelY)
        touchSpeedNormalized = (speed / 2.2f).coerceIn(0f, 1f)

        // 4. Энергия касания и соматическое тепло удержания ладони/пальца на стекле
        if (pointerDown) {
            touchEnergy = min(1.0f, touchEnergy + dt * 4.8f)
            val stillness = (1.0f - touchSpeedNormalized).coerceIn(0f, 1f)
            palmGroundingWarmth = min(1.0f, palmGroundingWarmth + dt * (0.35f + 0.45f * stillness))
        } else {
            touchEnergy = max(0.0f, touchEnergy - dt * 1.45f)
            palmGroundingWarmth = max(0.0f, palmGroundingWarmth - dt * 0.55f)
        }

        ripplePool.advanceFrame(dt)

        state.activeTouchX = springTouchX
        state.activeTouchY = springTouchY
        state.touchEnergy = touchEnergy
        state.audioTouchHarmonicGain = (touchEnergy * (0.25f + 0.75f * touchSpeedNormalized) *
            state.somaticAgencyWeight).coerceIn(0f, 1f)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val type = event.sensor.type
        if (type != Sensor.TYPE_GAME_ROTATION_VECTOR && type != Sensor.TYPE_ROTATION_VECTOR) return
        if (event.values.size < 3) return

        val qx = event.values[0]
        val qy = event.values[1]
        val qz = event.values[2]
        val qw = if (event.values.size >= 4) {
            event.values[3]
        } else {
            val sq = 1.0f - (qx * qx + qy * qy + qz * qz)
            if (sq > 0f) sqrt(sq) else 0f
        }

        val norm = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        if (norm < 1e-5f) return
        val invNorm = 1.0f / norm
        val nx = qx * invNorm
        val ny = qy * invNorm
        val nz = qz * invNorm
        val nw = qw * invNorm

        currentQuat[0] = nx
        currentQuat[1] = ny
        currentQuat[2] = nz
        currentQuat[3] = nw

        if (!hasQuaternionBaseline) {
            baselineQuat[0] = nx
            baselineQuat[1] = ny
            baselineQuat[2] = nz
            baselineQuat[3] = nw
            hasQuaternionBaseline = true
            rawDeltaTiltX = 0f
            rawDeltaTiltY = 0f
            return
        }

        // Плавная адаптация базовой позы (nlerp, tau ~ 4.2 сек при 50 Гц)
        val dot = baselineQuat[0] * nx + baselineQuat[1] * ny + baselineQuat[2] * nz + baselineQuat[3] * nw
        val sign = if (dot < 0f) -1f else 1f
        val adaptAlpha = 0.0048f

        var bx = baselineQuat[0] + adaptAlpha * (nx * sign - baselineQuat[0])
        var by = baselineQuat[1] + adaptAlpha * (ny * sign - baselineQuat[1])
        var bz = baselineQuat[2] + adaptAlpha * (nz * sign - baselineQuat[2])
        var bw = baselineQuat[3] + adaptAlpha * (nw * sign - baselineQuat[3])
        val bNorm = sqrt(bx * bx + by * by + bz * bz + bw * bw)
        if (bNorm > 1e-5f) {
            val bInv = 1.0f / bNorm
            bx *= bInv; by *= bInv; bz *= bInv; bw *= bInv
            baselineQuat[0] = bx; baselineQuat[1] = by; baselineQuat[2] = bz; baselineQuat[3] = bw
        }

        // Относительный кватернион: delta = conj(baseline) * current
        var dx = bw * nx - bx * nw - by * nz + bz * ny
        var dy = bw * ny + bx * nz - by * nw - bz * nx
        val dw = bw * nw + bx * nx + by * ny + bz * nz
        if (dw < 0f) {
            dx = -dx
            dy = -dy
        }

        rawDeltaTiltX = (2.0f * dx).coerceIn(-0.65f, 0.65f)
        rawDeltaTiltY = (2.0f * dy).coerceIn(-0.65f, 0.65f)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) {
            rawDeltaTiltX *= 0.5f
            rawDeltaTiltY *= 0.5f
        }
    }
}