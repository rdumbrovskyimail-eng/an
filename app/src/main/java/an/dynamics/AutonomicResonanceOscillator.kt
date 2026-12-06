package an.dynamics

import an.core.FrameVisualState
import an.core.HardwareDisplaySpec
import an.core.MacroPhase
import an.core.RespirationHz
import an.core.TherapeuticModality
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh

@JvmInline
value class PhaseUnit(val value: Float) {
    fun wrapped(): PhaseUnit {
        var v = value % 1.0f
        if (v < 0f) v += 1.0f
        return PhaseUnit(v)
    }
}

@JvmInline
value class BpmRate(val bpm: Float) {
    fun toHz(): Float = (bpm / 60.0f).coerceIn(0.65f, 1.50f)
}

/**
 * Профиль индивидуальной резонансной частоты барорефлекса (Lehrer & Vaschillo).
 * Стандарт: 0.100 Гц (6.0 вдохов/мин = ровно 600 кадров при 60 Гц),
 * с возможностью тонкой калибровки под конституцию пользователя.
 */
data class AutonomicCalibrationProfile(
    val targetRespirationHz: RespirationHz = RespirationHz(0.100f),
    val restingHeartRateBpm: BpmRate = BpmRate(57.0f),
    val enableRsaCoupling: Boolean = true,
    val inhaleFraction: Float = 0.38f,
    val apexPauseFraction: Float = 0.04f,
    val exhaleFraction: Float = 0.48f,
    val restPauseFraction: Float = 0.10f
) {
    init {
        val sum = inhaleFraction + apexPauseFraction + exhaleFraction + restPauseFraction
        require(abs(sum - 1.0f) < 0.001f) { "Respiratory cycle fractions must sum to 1.0, got $sum" }
    }
}

/**
 * Режим экстренного мягкого выхода из любой фазы в безопасное спокойное дыхание 0.1 Гц.
 */
enum class GroundingRescueState {
    INACTIVE,
    RAMPING_TO_SAFE_HARBOR, // 180 кадров (3.0 сек) C2-спуска к безопасному горизонту
    HOLDING_SAFE_HARBOR     // удержание спокойного дыхательного заземления
}

/**
 * Без-GC кольцевой буфер следа (хвоста) ЭМДР-сферы для построения акварельной траектории на GPU.
 * Хранит последние 18 кадров (300 мс @ 60 Гц) в плоских примитивных массивах.
 */
class BilateralTrailRingBuffer(val capacity: Int = 18) {
    val xCoords = FloatArray(capacity)
    val yCoords = FloatArray(capacity)
    val energies = FloatArray(capacity)
    private var headIndex: Int = 0
    private var filledCount: Int = 0

    fun reset() {
        xCoords.fill(0f)
        yCoords.fill(0f)
        energies.fill(0f)
        headIndex = 0
        filledCount = 0
    }

    fun pushSample(x: Float, y: Float, visibilityEnergy: Float) {
        xCoords[headIndex] = x
        yCoords[headIndex] = y
        energies[headIndex] = visibilityEnergy.coerceIn(0f, 1f)
        headIndex = (headIndex + 1) % capacity
        if (filledCount < capacity) filledCount++
    }

    /**
     * Inline-итератор от самого свежего (age = 0) к самому старому образцу
     * с поддержкой Kotlin 2.2 non-local `break`/`continue`.
     */
    inline fun forEachFromNewest(visitor: (ageIndex: Int, x: Float, y: Float, decayAlpha: Float) -> Unit) {
        for (age in 0 until filledCount) {
            val slot = (headIndex - 1 - age + capacity) % capacity
            val baseEnergy = energies[slot]
            if (baseEnergy <= 0.002f) continue
            val ageDecay = 1.0f - (age.toFloat() / capacity.toFloat())
            visitor(age, xCoords[slot], yCoords[slot], baseEnergy * ageDecay * ageDecay)
        }
    }
}

/**
 * Фазово-непрерывный автономный осциллятор движка `an`.
 *
 * Гарантирует:
 * 1) Отсутствие фазовых разрывов при изменении частоты BLS или темпа дыхания;
 * 2) Точную 4-фазную кривую диафрагмального дыхания с плавной посадкой на вагусную паузу;
 * 3) Периодически гладкую систоло-дикротическую волну с RSA-модуляцией;
 * 4) C2-непрерывный 3-секундный аварийный выход «Soft-Landing» при сенсорном перегрузе.
 */
class AutonomicResonanceOscillator(
    var calibration: AutonomicCalibrationProfile = AutonomicCalibrationProfile()
) {
    val trailBuffer = BilateralTrailRingBuffer(capacity = 18)

    private var breathPhase: Double = 0.0
    private var cardioPhase: Double = 0.0
    private var bilateralPhase: Double = 0.0

    // Текущая сглаженная частота и размах ЭМДР-сферы (исключают рывки на переходах 8->9->10->11)
    private var smoothedBlsHz: Float = 0.0f
    private var smoothedBlsSpread: Float = 0.88f

    var rescueState: GroundingRescueState = GroundingRescueState.INACTIVE
        private set
    private var rescueRampLinear: Float = 0.0f
    private var rescueMixWeight: Float = 0.0f
    private var prevBilateralX: Float = 0.0f
    private var bilateralSideSign: Int = 1

    fun reset() {
        breathPhase = 0.0
        cardioPhase = 0.0
        bilateralPhase = 0.0
        smoothedBlsHz = 0.0f
        smoothedBlsSpread = 0.88f
        rescueState = GroundingRescueState.INACTIVE
        rescueRampLinear = 0.0f
        rescueMixWeight = 0.0f
        prevBilateralX = 0.0f
        bilateralSideSign = 1
        trailBuffer.reset()
    }

    fun triggerGroundingRescue() {
        rescueState = GroundingRescueState.RAMPING_TO_SAFE_HARBOR
    }

    fun releaseGroundingRescue() {
        if (rescueState != GroundingRescueState.INACTIVE) {
            rescueState = GroundingRescueState.INACTIVE
        }
    }

    /**
     * Накладывает точные непрерывные осцилляторы поверх базового состояния блока (один проход на кадр).
     */
    fun refineFrameDynamics(
        targetBlsHz: Float,
        targetSaccadeMix: Float,
        targetSaccadeIsiMs: Float,
        state: FrameVisualState
    ) {
        val dt = HardwareDisplaySpec.FRAME_DURATION_SEC.toDouble()

        // 1. Обновление C2-кривой аварийного заземления (180 кадров = 3.000 сек)
        updateRescueEnvelope()

        // 2. Резонансное 4-фазное дыхание (Вдох -> Апекс -> Пассивный выдох -> Вагусная пауза)
        val respHz = calibration.targetRespirationHz.clampedSafe().hz.toDouble()
        breathPhase = (breathPhase + respHz * dt) % 1.0
        val bPhase = breathPhase.toFloat()

        val breathWave = evaluateFourPhaseBreathCurve(bPhase)
        val inhaleWindowEnd = calibration.inhaleFraction + calibration.apexPauseFraction * 0.5f

        state.breathPhase01 = bPhase
        state.breathAperture = breathWave
        state.breathIsInhale = bPhase < inhaleWindowEnd

        val effectiveRespWeight = lerp(state.respirationWeight, 1.0f, rescueMixWeight)
        state.respirationWeight = effectiveRespWeight

        // 3. Кардио-визуальная систоло-дикротическая волна с RSA-модуляцией
        val baseCardioHz = calibration.restingHeartRateBpm.toHz()
        val rsaFactor = if (calibration.enableRsaCoupling) {
            1.0f + 0.045f * (breathWave - 0.5f) * 2.0f
        } else {
            1.0f
        }
        val instCardioHz = (baseCardioHz * rsaFactor).coerceIn(0.60f, 1.40f)
        cardioPhase = (cardioPhase + instCardioHz.toDouble() * dt) % 1.0
        state.cardioPulseEnvelope = evaluateArterialDicroticWave(cardioPhase.toFloat())
        state.cardioBlendWeight = lerp(state.cardioBlendWeight, 0.35f, rescueMixWeight)

        // 4. Непрерывная двусторонняя стимуляция (EMDR Smooth Pursuit + Predictive Saccades)
        val desiredHz = targetBlsHz * (1.0f - rescueMixWeight)
        smoothedBlsHz += (desiredHz - smoothedBlsHz) * 0.045f

        bilateralPhase = (bilateralPhase + smoothedBlsHz.toDouble() * dt) % 1.0
        val angle = 2.0 * PI * bilateralPhase

        val rawHarmonicX = sin(angle).toFloat()
        val harmonicVel = cos(angle).toFloat()

        val saccadeMix = (targetSaccadeMix * (1.0f - rescueMixWeight)).coerceIn(0f, 1f)
        val isiNorm = (targetSaccadeIsiMs / 1000.0f).coerceIn(0.65f, 1.60f)
        val steepness = (2.25f * (1.15f / isiNorm)).coerceIn(1.5f, 3.4f)
        val normDenom = tanh(steepness.toDouble()).toFloat()
        val predictiveX = tanh((rawHarmonicX * steepness).toDouble()).toFloat() / normDenom

        val targetSpread = lerp(state.peripheralAnchorSpread.coerceIn(0.75f, 0.94f), 0.0f, rescueMixWeight)
        smoothedBlsSpread += (targetSpread - smoothedBlsSpread) * 0.05f

        val finalX = lerp(rawHarmonicX, predictiveX, saccadeMix) * smoothedBlsSpread
        val arcY = (0.042f * cos(2.0 * angle).toFloat() + 0.016f * sin(angle).toFloat()) * saccadeMix

        val effectiveOrbVis = state.bilateralOrbVisibility * (1.0f - rescueMixWeight)

        // Детектор разворота на левом/правом крае для LRA-тактильного якоря
        val velSign = if (finalX - prevBilateralX >= 0f) 1 else -1
        val edgeReached = abs(finalX) > (smoothedBlsSpread * 0.86f)
        val turnedAtEdge = (velSign != bilateralSideSign) && edgeReached && effectiveOrbVis > 0.15f
        if (velSign != bilateralSideSign && abs(finalX) > 0.25f) {
            bilateralSideSign = velSign
        }
        prevBilateralX = finalX

        state.bilateralX = finalX
        state.bilateralY = arcY
        state.bilateralVelocity = harmonicVel * smoothedBlsHz
        state.bilateralOrbVisibility = effectiveOrbVis
        state.saccadeBridgeMix = saccadeMix
        state.bilateralTurnEdgePulse = if (turnedAtEdge) {
            1.0f
        } else {
            (state.bilateralTurnEdgePulse * 0.72f).coerceAtLeast(0f)
        }
        state.audioBilateralPan = if (effectiveOrbVis > 0.05f) {
            (finalX * effectiveOrbVis).coerceIn(-0.88f, 0.88f)
        } else {
            0.0f
        }

        trailBuffer.pushSample(finalX, arcY, effectiveOrbVis)

        // 5. Мягкое демпфирование среды в режиме Rescue Override
        if (rescueMixWeight > 0.001f) {
            state.opticFlowSpeedMetersPerSec *= (1.0f - rescueMixWeight)
            state.dissociationVeilDensity = lerp(state.dissociationVeilDensity, 0.38f, rescueMixWeight * 0.45f)
            state.fractalVisibility = lerp(state.fractalVisibility, 0.34f, rescueMixWeight)
            state.crepuscularRayStrength *= (1.0f - rescueMixWeight * 0.6f)
            state.waterReflectionWeight = lerp(state.waterReflectionWeight, 0.65f, rescueMixWeight)
            state.audioOceanGain = lerp(state.audioOceanGain, 0.36f, rescueMixWeight)
        }

        // 6. Пересчёт итоговой мягкой целевой яркости (до единого safety-клампинга dL/dt)
        val breathLumMod = effectiveRespWeight * (breathWave - 0.5f) * 0.032f
        val cardioLumMod = state.cardioBlendWeight * (state.cardioPulseEnvelope - 0.5f) * 0.016f
        state.targetLuminance = (state.targetLuminance + breathLumMod + cardioLumMod)
            .coerceIn(0.06f, 0.92f)
    }

    /**
     * Кривая 4-фазного физиологического дыхания:
     * гарантирует гладкое приземление точно в 0.0000 к началу вагусной паузы (без скачка в конце выдоха).
     */
    private fun evaluateFourPhaseBreathCurve(p: Float): Float {
        val inh = calibration.inhaleFraction
        val apexEnd = inh + calibration.apexPauseFraction
        val exhEnd = apexEnd + calibration.exhaleFraction

        return when {
            p < inh -> {
                val u = (p / inh).coerceIn(0f, 1f)
                val s = 0.5f - 0.5f * cos(PI.toFloat() * u)
                s * s * (3f - 2f * s)
            }

            p < apexEnd -> 1.0f

            p < exhEnd -> {
                val u = ((p - apexEnd) / calibration.exhaleFraction).coerceIn(0f, 1f)
                val cosineDecay = 0.5f + 0.5f * cos(PI.toFloat() * u)
                val expTailFloor = exp(-2.8)
                val zeroedExp = ((exp(-2.8 * u.toDouble()) - expTailFloor) / (1.0 - expTailFloor)).toFloat()
                (cosineDecay * 0.74f + zeroedExp * 0.26f).coerceIn(0f, 1f)
            }

            else -> 0.0f
        }
    }

    /**
     * Периодически гладкая артериальная волна (систола t=0.30 + дикротическая волна t=0.58),
     * затухающая практически в ноль на границах цикла 0.0 и 1.0.
     */
    private fun evaluateArterialDicroticWave(p: Float): Float {
        val d1 = (p - 0.30f) / 0.105f
        val d2 = (p - 0.58f) / 0.145f
        val systolic = exp((-d1 * d1).toDouble()).toFloat()
        val dicrotic = 0.34f * exp((-d2 * d2).toDouble()).toFloat()
        return ((systolic + dicrotic) - 0.0004f).coerceIn(0f, 1f)
    }

    private fun updateRescueEnvelope() {
        val step = 1.0f / 180.0f // 3.000 сек @ 60 Гц
        when (rescueState) {
            GroundingRescueState.INACTIVE if rescueRampLinear > 0f -> {
                rescueRampLinear = max(0.0f, rescueRampLinear - step)
            }

            GroundingRescueState.RAMPING_TO_SAFE_HARBOR -> {
                rescueRampLinear = min(1.0f, rescueRampLinear + step)
                if (rescueRampLinear >= 0.999f) {
                    rescueRampLinear = 1.0f
                    rescueState = GroundingRescueState.HOLDING_SAFE_HARBOR
                }
            }

            GroundingRescueState.HOLDING_SAFE_HARBOR -> {
                rescueRampLinear = 1.0f
            }

            else -> Unit
        }
        rescueMixWeight = smootherStepQuintic(rescueRampLinear)
    }

    /**
     * Оценка актуальности текстовой дыхательной подсказки для UI (с Kotlin 2.2 guard).
     */
    fun recommendedRespirationFocusHint(state: FrameVisualState): Float = when (state.activeMacroPhase) {
        MacroPhase.PHASE_2_AUTONOMIC_RESONANCE if state.respirationWeight > 0.7f -> 1.0f
        MacroPhase.PHASE_3_BILATERAL_DEACTIVATION if state.modality == TherapeuticModality.PREDICTIVE_SACCADES -> 0.35f
        else if rescueMixWeight > 0.1f -> 1.0f
        else -> state.respirationWeight * 0.6f
    }

    private fun smootherStepQuintic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * x * (x * (x * 6f - 15f) + 10f)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}