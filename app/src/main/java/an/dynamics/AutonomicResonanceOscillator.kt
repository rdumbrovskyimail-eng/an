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
    @PublishedApi internal var headIndex: Int = 0
    @PublishedApi internal var filledCount: Int = 0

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
     * Inline-итератор от самого свежего (age = 0) к самому старому образцу.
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
 * 1) Отсутствие фазовых разрывов при изменении частоты BLS, саккадного перехода или темпа дыхания;
 * 2) Истинно C2-гладкую 4-фазную кривую диафрагмального дыхания (4с вдох / 6с выдох + вагусная пауза);
 * 3) Строго периодичную систоло-дикротическую волну с физиологической RSA-связкой;
 * 4) Фазово-точный детектор разворота ЭМДР-сферы (0.25 / 0.75 цикла) без дребезга;
 * 5) C2-непрерывный 3-секундный аварийный выход «Soft-Landing» с реальным торможением оптического потока.
 */
class AutonomicResonanceOscillator(
    var calibration: AutonomicCalibrationProfile = AutonomicCalibrationProfile()
) {
    val trailBuffer = BilateralTrailRingBuffer(capacity = 18)

    private var breathPhase: Double = 0.0
    private var cardioPhase: Double = 0.0
    private var bilateralPhase: Double = 0.0
    private var opticFlowPhaseAccum: Double = 0.0

    // Текущие сглаженные параметры ЭМДР-сферы (исключают рывки на переходах 8->9->10->11->12)
    private var smoothedBlsHz: Float = 0.0f
    private var smoothedBlsSpread: Float = 0.88f
    private var smoothedSaccadeMix: Float = 0.0f

    var rescueState: GroundingRescueState = GroundingRescueState.INACTIVE
        private set
    private var rescueRampLinear: Float = 0.0f
    private var rescueMixWeight: Float = 0.0f

    fun reset() {
        breathPhase = 0.0
        cardioPhase = 0.0
        bilateralPhase = 0.0
        opticFlowPhaseAccum = 0.0
        smoothedBlsHz = 0.0f
        smoothedBlsSpread = 0.88f
        smoothedSaccadeMix = 0.0f
        rescueState = GroundingRescueState.INACTIVE
        rescueRampLinear = 0.0f
        rescueMixWeight = 0.0f
        trailBuffer.reset()
    }

    fun resetOpticFlowPhase() {
        opticFlowPhaseAccum = 0.0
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
     * При [advanceTime] = false (статичная перерисовка на паузе) вычисляет кадр без сдвига фаз и следа.
     */
    fun refineFrameDynamics(
        targetBlsHz: Float,
        targetSaccadeMix: Float,
        targetSaccadeIsiMs: Float,
        state: FrameVisualState,
        advanceTime: Boolean = true
    ) {
        val dt = if (advanceTime) HardwareDisplaySpec.FRAME_DURATION_SEC.toDouble() else 0.0

        // 1. Обновление C2-кривой аварийного заземления (180 кадров = 3.000 сек)
        if (advanceTime) {
            updateRescueEnvelope()
        }

        // 2. Резонансное 4-фазное дыхание (Вдох -> Апекс -> Пассивный C2-выдох -> Вагусная пауза)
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

        // 3. Кардио-визуальная систоло-дикротическая волна с фазово-связанной RSA-модуляцией
        val baseCardioHz = calibration.restingHeartRateBpm.toHz()
        val rsaFactor = if (calibration.enableRsaCoupling) {
            // Пик вагусного ускорения приходится на активный вдох, замедление — на выдох
            val rsaBias = if (state.breathIsInhale) 0.55f else -0.45f
            1.0f + 0.052f * ((breathWave - 0.5f) * 1.4f + rsaBias * 0.35f)
        } else {
            1.0f
        }
        val instCardioHz = (baseCardioHz * rsaFactor).coerceIn(0.60f, 1.40f)
        cardioPhase = (cardioPhase + instCardioHz.toDouble() * dt) % 1.0
        state.cardioPulseEnvelope = evaluateArterialDicroticWave(cardioPhase.toFloat())
        state.cardioBlendWeight = lerp(state.cardioBlendWeight, 0.38f, rescueMixWeight)

        // 4. Непрерывная двусторонняя стимуляция (EMDR Smooth Pursuit + Predictive Saccades)
        val desiredHz = targetBlsHz * (1.0f - rescueMixWeight)
        val desiredSaccadeMix = (targetSaccadeMix * (1.0f - rescueMixWeight)).coerceIn(0f, 1f)
        val desiredSpread = lerp(state.peripheralAnchorSpread.coerceIn(0.75f, 0.94f), 0.0f, rescueMixWeight)

        if (advanceTime) {
            smoothedBlsHz += (desiredHz - smoothedBlsHz) * 0.045f
            smoothedSaccadeMix += (desiredSaccadeMix - smoothedSaccadeMix) * 0.040f
            smoothedBlsSpread += (desiredSpread - smoothedBlsSpread) * 0.050f
        }

        val prevPhase = bilateralPhase
        bilateralPhase = (bilateralPhase + smoothedBlsHz.toDouble() * dt) % 1.0
        val angle = 2.0 * PI * bilateralPhase

        val sinA = sin(angle).toFloat()
        val cosA = cos(angle).toFloat()

        val isiNorm = (targetSaccadeIsiMs / 1000.0f).coerceIn(0.65f, 1.60f)
        val steepness = (2.30f * (1.15f / isiNorm)).coerceIn(1.5f, 3.4f)
        val normDenom = tanh(steepness.toDouble()).toFloat()
        val tanhInner = tanh((sinA * steepness).toDouble()).toFloat()
        val predictiveX = tanhInner / normDenom

        // Производная d/d(phase) для точного сопоставления скорости
        val dPredDx = (steepness * (1.0f - tanhInner * tanhInner)) / normDenom
        val effectiveSlope = lerp(1.0f, dPredDx, smoothedSaccadeMix)

        val finalX = lerp(sinA, predictiveX, smoothedSaccadeMix) * smoothedBlsSpread
        // Мягкая верхняя дуга над горизонтом в режиме саккадных мостов
        val arcY = (0.038f * cos(2.0 * angle).toFloat() + 0.014f * sinA) * smoothedSaccadeMix

        val effectiveOrbVis = state.bilateralOrbVisibility * (1.0f - rescueMixWeight)

        // Точный фазовый детектор разворота на правом (0.25) и левом (0.75) краях
        val crossedRightApex = crossedPhaseMark(prevPhase, bilateralPhase, 0.25)
        val crossedLeftApex = crossedPhaseMark(prevPhase, bilateralPhase, 0.75)
        val turnedAtEdge = advanceTime &&
            (crossedRightApex || crossedLeftApex) &&
            smoothedBlsHz > 0.04f &&
            effectiveOrbVis > 0.15f

        state.bilateralX = finalX
        state.bilateralY = arcY
        state.bilateralVelocity = cosA * effectiveSlope * smoothedBlsHz
        state.bilateralOrbVisibility = effectiveOrbVis
        state.saccadeBridgeMix = smoothedSaccadeMix
        state.bilateralTurnEdgePulse = if (turnedAtEdge) {
            1.0f
        } else if (advanceTime) {
            (state.bilateralTurnEdgePulse * 0.74f).coerceAtLeast(0f)
        } else {
            state.bilateralTurnEdgePulse
        }
        state.audioBilateralPan = if (effectiveOrbVis > 0.05f) {
            (finalX * effectiveOrbVis).coerceIn(-0.88f, 0.88f)
        } else {
            0.0f
        }

        if (advanceTime) {
            trailBuffer.pushSample(finalX, arcY, effectiveOrbVis)
        }

        // 5. Единая интеграция оптического потока ПОСЛЕ rescue-демпфирования
        // Гарантирует полную остановку потока воды при включении «Заземли меня»
        val effectiveFlowSpeed = state.opticFlowSpeedMetersPerSec * (1.0f - rescueMixWeight)
        state.opticFlowSpeedMetersPerSec = effectiveFlowSpeed
        if (advanceTime) {
            opticFlowPhaseAccum += effectiveFlowSpeed.toDouble() * dt
        }
        state.opticFlowPhaseAccum = opticFlowPhaseAccum.toFloat()

        // 6. Мягкое успокоение среды в режиме Rescue Override (сохраняя дыхательный тактильный якорь)
        if (rescueMixWeight > 0.001f) {
            state.dissociationVeilDensity = lerp(state.dissociationVeilDensity, 0.36f, rescueMixWeight * 0.45f)
            state.fractalVisibility = lerp(state.fractalVisibility, 0.38f, rescueMixWeight)
            state.crepuscularRayStrength *= (1.0f - rescueMixWeight * 0.65f)
            state.waterReflectionWeight = lerp(state.waterReflectionWeight, 0.72f, rescueMixWeight)
            state.audioOceanGain = lerp(state.audioOceanGain, 0.38f, rescueMixWeight)
            state.hapticIntensity = lerp(state.hapticIntensity, 0.42f, rescueMixWeight)
        }

        // 7. Пересчёт итоговой мягкой целевой яркости (до единого safety-клампинга dL/dt)
        val breathLumMod = effectiveRespWeight * (breathWave - 0.5f) * 0.030f
        val cardioLumMod = state.cardioBlendWeight * (state.cardioPulseEnvelope - 0.5f) * 0.015f
        state.targetLuminance = (state.targetLuminance + breathLumMod + cardioLumMod)
            .coerceIn(0.06f, 0.92f)
    }

    /**
     * Истинно C2-непрерывная кривая 4-фазного физиологического дыхания:
     * гарантирует строго нулевую 1-ю и 2-ю производную на всех границах фаз (0, inh, apexEnd, exhEnd, 1).
     * На выдохе применяет монотонно-искажённый квинтический Hermite, точно передающий
     * быструю упругую отдачу лёгких в начале и плавное вагусное замедление к концу.
     */
    private fun evaluateFourPhaseBreathCurve(p: Float): Float {
        val inh = calibration.inhaleFraction
        val apexEnd = inh + calibration.apexPauseFraction
        val exhEnd = apexEnd + calibration.exhaleFraction

        return when {
            p < inh -> {
                val u = (p / inh).coerceIn(0f, 1f)
                smootherStepQuintic(u)
            }

            p < apexEnd -> 1.0f

            p < exhEnd -> {
                val u = ((p - apexEnd) / calibration.exhaleFraction).coerceIn(0f, 1f)
                // Монотонная деформация времени (производная > 0 везде на [0, 1]),
                // сохраняющая нулевую 1-ю и 2-ю производные у smootherStepQuintic на краях 0 и 1
                val warpedU = (u + 0.42f * u * (1.0f - u)).coerceIn(0f, 1f)
                (1.0f - smootherStepQuintic(warpedU)).coerceIn(0f, 1f)
            }

            else -> 0.0f
        }
    }

    /**
     * Строго периодичная (C-infinity по модулю 1.0) артериальная волна:
     * систолический пик (t=0.28) + дикротическая волна (t=0.56) со свёрнутыми хвостами.
     */
    private fun evaluateArterialDicroticWave(p: Float): Float {
        val sysD = wrappedPhaseDelta(p, 0.28f) / 0.105f
        val dicD = wrappedPhaseDelta(p, 0.56f) / 0.145f
        val systolic = exp((-sysD * sysD).toDouble()).toFloat()
        val dicrotic = 0.34f * exp((-dicD * dicD).toDouble()).toFloat()
        return (systolic + dicrotic).coerceIn(0f, 1f)
    }

    private fun wrappedPhaseDelta(p: Float, center: Float): Float {
        var d = p - center
        if (d > 0.5f) d -= 1.0f
        if (d < -0.5f) d += 1.0f
        return d
    }

    private fun crossedPhaseMark(prev: Double, curr: Double, mark: Double): Boolean {
        return if (curr >= prev) {
            prev < mark && curr >= mark
        } else {
            // Переход через границу 1.0 -> 0.0
            prev < mark || curr >= mark
        }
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
     * Оценка актуальности текстовой дыхательной подсказки для UI.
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