package an.haptics

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import an.core.FrameVisualState
import an.core.MacroPhase
import an.core.TherapeuticModality
import an.timing.ThermalGuardTier
import kotlin.math.roundToInt

enum class HapticCueType {
    RESPIRATION_CREST_TRANSITION, // Бархатная смена фазы дыхания (вдох <-> выдох)
    CARDIO_GENTLE_LUB,            // Мягкая кардио-когерентная пульсация
    BILATERAL_EDGE_ANCHOR,        // Лево-правый тактильный якорь при развороте ЭМДР-сферы
    TOUCH_WATER_RIPPLE,           // Тактильная рябь воды под пальцем
    GROUNDING_RESCUE_PULSE        // Спокойный отклик включения мягкого заземления
}

enum class HapticComfortLevel(val masterGain: Float, val labelRu: String) {
    OFF(0.0f, "Выключено"),
    DELICATE(0.45f, "Деликатный (рекомендуется при ДПДР)"),
    BALANCED(0.75f, "Сбалансированный"),
    GROUNDING_DEEP(1.00f, "Глубокое заземление")
}

/**
 * Без-GC контроллер линейного X-axis LRA вибромотора для Samsung Galaxy S23 Ultra.
 *
 * Архитектурные улучшения:
 * 1) Аппаратные примитивы (`THUD`, `LOW_TICK`, `SLOW_RISE`) проверяются индивидуально под каждую задачу:
 *    при отсутствии конкретного примитива исключён тихий отказ `VibrationEffect.Composition`, вместо него
 *    автоматически запускается калиброванный плавный `createWaveform` с колоколообразной амплитудой;
 * 2) Адаптивное тепловое троттлирование (при `SEVERE_PROTECT` отключаются необязательные микро-импульсы);
 * 3) Полный запрет на резкие механические импульсы — только мягкие телесные сигналы.
 */
class S23UltraHapticBridge(
    context: Context,
    var comfortLevel: HapticComfortLevel = HapticComfortLevel.DELICATE
) {
    private val appContext: Context = context.applicationContext
    private val vibrator: Vibrator = resolveVibrator(appContext)
    private val supportsAmplitude: Boolean = vibrator.hasAmplitudeControl()

    private val supportsLowTick: Boolean
    private val supportsThud: Boolean
    private val supportsSlowRise: Boolean

    private val mediaVibrationAttrs: VibrationAttributes? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_MEDIA)
                .build()
        } else {
            null
        }

    private val legacyAudioAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    // Кольцевая очередь на 4 слота без аллокаций памяти
    private val cueTypesQueue = arrayOfNulls<HapticCueType>(4)
    private val cueScaleQueue = FloatArray(4)
    private var queueSize: Int = 0

    // Предрасчитанные массивы таймингов для мягких fallback-волн без аллокаций в цикле
    private val softBreathTimings = longArrayOf(10L, 16L, 12L)
    private val softRescueTimings = longArrayOf(12L, 18L, 14L)
    private val softBreathAmps = IntArray(3)
    private val softRescueAmps = IntArray(3)

    private var prevBreathIsInhale: Boolean = true
    private var prevBilateralTurnArmed: Boolean = true
    private var prevCardioAboveThreshold: Boolean = false
    private var lastTouchPulseMs: Long = 0L
    private var lastBilateralPulseMs: Long = 0L
    private var lastCardioPulseMs: Long = 0L
    private var lastBreathPulseMs: Long = 0L

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && vibrator.hasVibrator()) {
            val supportFlags = vibrator.arePrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                VibrationEffect.Composition.PRIMITIVE_THUD,
                VibrationEffect.Composition.PRIMITIVE_SLOW_RISE
            )
            supportsLowTick = supportFlags[0]
            supportsThud = supportFlags[1]
            supportsSlowRise = supportFlags[2]
        } else {
            supportsLowTick = false
            supportsThud = false
            supportsSlowRise = false
        }
    }

    fun supportsHardwarePrimitives(): Boolean = supportsLowTick || supportsThud || supportsSlowRise

    fun reset() {
        prevBreathIsInhale = true
        prevBilateralTurnArmed = true
        prevCardioAboveThreshold = false
        queueSize = 0
        lastTouchPulseMs = 0L
        lastBilateralPulseMs = 0L
        lastCardioPulseMs = 0L
        lastBreathPulseMs = 0L
        vibrator.cancel()
    }

    /**
     * Диспетчеризация телесных сигналов ровно 1 раз за кадр 60.000 Hz.
     */
    fun dispatchFrameHaptics(
        state: FrameVisualState,
        touchSpeedNormalized: Float,
        palmWarmth: Float,
        thermalTier: ThermalGuardTier,
        nowElapsedMs: Long
    ) {
        if (!vibrator.hasVibrator() || comfortLevel == HapticComfortLevel.OFF) return
        if (isSystemHapticsDisabled()) return

        queueSize = 0
        val master = comfortLevel.masterGain
        val frameIntensity = state.hapticIntensity

        // 1. Переключение фазы дыхания (Вдох <-> Выдох)
        if (state.respirationWeight > 0.30f && frameIntensity > 0.05f) {
            if (state.breathIsInhale != prevBreathIsInhale) {
                val breathScale = (0.35f + 0.45f * frameIntensity) * master
                enqueueCue(HapticCueType.RESPIRATION_CREST_TRANSITION, breathScale)
                prevBreathIsInhale = state.breathIsInhale
            }
        } else {
            prevBreathIsInhale = state.breathIsInhale
        }

        // 2. Двусторонний краевой якорь BLS (левый/правый разворот сферы)
        val edgePulse = state.bilateralTurnEdgePulse
        if (edgePulse > 0.85f && prevBilateralTurnArmed && state.bilateralOrbVisibility > 0.15f) {
            val blsScale = (0.45f + 0.50f * frameIntensity) * master
            enqueueCue(HapticCueType.BILATERAL_EDGE_ANCHOR, blsScale)
            prevBilateralTurnArmed = false
        } else if (edgePulse < 0.20f) {
            prevBilateralTurnArmed = true
        }

        // 3. Кардио-визуальный «тёплый тук» (только при высокой когерентности)
        if (state.cardioBlendWeight > 0.30f && thermalTier != ThermalGuardTier.SEVERE_PROTECT) {
            val highNow = state.cardioPulseEnvelope > 0.82f
            if (highNow && !prevCardioAboveThreshold) {
                val cardioScale = (0.28f + 0.32f * state.cardioBlendWeight) * master
                enqueueCue(HapticCueType.CARDIO_GENTLE_LUB, cardioScale)
            }
            prevCardioAboveThreshold = highNow
        } else {
            prevCardioAboveThreshold = false
        }

        // 4. Тактильная рябь при скольжении пальца по воде
        if (state.touchEnergy > 0.40f && state.somaticAgencyWeight > 0.12f) {
            val minSpacingMs = if (thermalTier == ThermalGuardTier.NOMINAL) 55L else 115L
            if (nowElapsedMs - lastTouchPulseMs >= minSpacingMs && touchSpeedNormalized > 0.09f) {
                val touchScale = (0.22f + 0.44f * touchSpeedNormalized + 0.14f * palmWarmth) *
                    state.somaticAgencyWeight * master
                enqueueCue(HapticCueType.TOUCH_WATER_RIPPLE, touchScale)
            }
        }

        processHapticQueue(state, thermalTier, nowElapsedMs)
    }

    fun emitGroundingRescueConfirmation() {
        if (!vibrator.hasVibrator() || comfortLevel == HapticComfortLevel.OFF) return
        val scale = (0.55f * comfortLevel.masterGain).coerceIn(0.15f, 0.75f)
        triggerEffect(buildEffectForCue(HapticCueType.GROUNDING_RESCUE_PULSE, scale))
    }

    private fun enqueueCue(type: HapticCueType, scale: Float) {
        if (queueSize >= cueTypesQueue.size) return
        cueTypesQueue[queueSize] = type
        cueScaleQueue[queueSize] = scale.coerceIn(0.05f, 0.95f)
        queueSize++
    }

    private inline fun forEachQueuedCue(action: (index: Int, cue: HapticCueType, scale: Float) -> Unit) {
        for (i in 0 until queueSize) {
            val cue = cueTypesQueue[i] ?: continue
            action(i, cue, cueScaleQueue[i])
        }
    }

    /**
     * Диспетчер очереди с Kotlin 2.2 guard-условиями и non-local `continue`/`break`.
     */
    private fun processHapticQueue(
        state: FrameVisualState,
        thermalTier: ThermalGuardTier,
        nowElapsedMs: Long
    ) {
        if (queueSize == 0) return

        var dispatched = false

        forEachQueuedCue { _, cue, scale ->
            if (dispatched) break // Kotlin 2.2 non-local break

            when (cue) {
                HapticCueType.BILATERAL_EDGE_ANCHOR if (nowElapsedMs - lastBilateralPulseMs < 240L) -> {
                    continue
                }

                HapticCueType.RESPIRATION_CREST_TRANSITION if (nowElapsedMs - lastBreathPulseMs < 1500L) -> {
                    continue
                }

                HapticCueType.CARDIO_GENTLE_LUB if (nowElapsedMs - lastCardioPulseMs < 620L) -> {
                    continue
                }

                HapticCueType.TOUCH_WATER_RIPPLE if (
                    state.activeMacroPhase == MacroPhase.PHASE_1_SAFETY_AND_VEIL &&
                        state.modality == TherapeuticModality.HORIZON_STABILIZATION
                    ) -> {
                    continue
                }

                HapticCueType.CARDIO_GENTLE_LUB if (thermalTier == ThermalGuardTier.SEVERE_PROTECT) -> {
                    continue
                }

                else -> {
                    val effect = buildEffectForCue(cue, scale)
                    if (effect != null) {
                        triggerEffect(effect)
                        when (cue) {
                            HapticCueType.BILATERAL_EDGE_ANCHOR -> lastBilateralPulseMs = nowElapsedMs
                            HapticCueType.RESPIRATION_CREST_TRANSITION -> lastBreathPulseMs = nowElapsedMs
                            HapticCueType.CARDIO_GENTLE_LUB -> lastCardioPulseMs = nowElapsedMs
                            HapticCueType.TOUCH_WATER_RIPPLE -> lastTouchPulseMs = nowElapsedMs
                            HapticCueType.GROUNDING_RESCUE_PULSE -> Unit
                        }
                        dispatched = true
                    }
                }
            }
        }
    }

    private fun buildEffectForCue(cue: HapticCueType, scale: Float): VibrationEffect? {
        val clampedScale = scale.coerceIn(0.08f, 0.92f)

        // Персональная проверка доступности конкретных LRA-примитивов исключает пустую композицию
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val composed: VibrationEffect? = when (cue) {
                HapticCueType.RESPIRATION_CREST_TRANSITION -> when {
                    supportsSlowRise -> composeSingle(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE, clampedScale * 0.72f)
                    supportsLowTick -> composeSingle(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, clampedScale * 0.60f)
                    else -> null
                }

                HapticCueType.BILATERAL_EDGE_ANCHOR -> when {
                    supportsThud -> composeSingle(VibrationEffect.Composition.PRIMITIVE_THUD, clampedScale * 0.80f)
                    supportsLowTick -> composeSingle(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, clampedScale * 0.85f)
                    else -> null
                }

                HapticCueType.CARDIO_GENTLE_LUB -> if (supportsThud) {
                    composeSingle(VibrationEffect.Composition.PRIMITIVE_THUD, clampedScale * 0.45f)
                } else {
                    null
                }

                HapticCueType.TOUCH_WATER_RIPPLE -> if (supportsLowTick) {
                    composeSingle(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, clampedScale * 0.55f)
                } else {
                    null
                }

                HapticCueType.GROUNDING_RESCUE_PULSE -> when {
                    supportsSlowRise && supportsThud -> runCatching {
                        VibrationEffect.startComposition()
                            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE, clampedScale * 0.55f)
                            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, clampedScale * 0.65f, 45)
                            .compose()
                    }.getOrNull()

                    supportsThud -> composeSingle(VibrationEffect.Composition.PRIMITIVE_THUD, clampedScale * 0.65f)
                    else -> null
                }
            }
            if (composed != null) return composed
        }

        // Калиброванный мягкий волновой профиль с колоколообразным огибающим (без жёсткого стука)
        if (supportsAmplitude) {
            val peakAmp = (clampedScale * 175.0f).roundToInt().coerceIn(22, 200)
            val edgeAmp = (peakAmp * 0.38f).roundToInt().coerceIn(10, 90)
            return when (cue) {
                HapticCueType.RESPIRATION_CREST_TRANSITION -> {
                    softBreathAmps[0] = edgeAmp
                    softBreathAmps[1] = peakAmp
                    softBreathAmps[2] = edgeAmp
                    VibrationEffect.createWaveform(softBreathTimings, softBreathAmps, -1)
                }

                HapticCueType.GROUNDING_RESCUE_PULSE -> {
                    softRescueAmps[0] = edgeAmp
                    softRescueAmps[1] = (peakAmp * 1.1f).roundToInt().coerceAtMost(210)
                    softRescueAmps[2] = edgeAmp
                    VibrationEffect.createWaveform(softRescueTimings, softRescueAmps, -1)
                }

                HapticCueType.BILATERAL_EDGE_ANCHOR -> VibrationEffect.createOneShot(16L, peakAmp)
                HapticCueType.CARDIO_GENTLE_LUB -> VibrationEffect.createOneShot(14L, (peakAmp * 0.65f).roundToInt().coerceAtLeast(16))
                HapticCueType.TOUCH_WATER_RIPPLE -> VibrationEffect.createOneShot(9L, (peakAmp * 0.60f).roundToInt().coerceAtLeast(14))
            }
        }

        val fallbackMs = when (cue) {
            HapticCueType.RESPIRATION_CREST_TRANSITION -> 24L
            HapticCueType.BILATERAL_EDGE_ANCHOR -> 16L
            HapticCueType.CARDIO_GENTLE_LUB -> 14L
            HapticCueType.TOUCH_WATER_RIPPLE -> 9L
            HapticCueType.GROUNDING_RESCUE_PULSE -> 32L
        }
        return VibrationEffect.createOneShot(fallbackMs, VibrationEffect.DEFAULT_AMPLITUDE)
    }

    private fun composeSingle(primitiveId: Int, scale: Float): VibrationEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            VibrationEffect.startComposition()
                .addPrimitive(primitiveId, scale.coerceIn(0.05f, 1.0f))
                .compose()
        }.getOrNull()
    }

    private fun triggerEffect(effect: VibrationEffect?) {
        if (effect == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && mediaVibrationAttrs != null) {
            vibrator.vibrate(effect, mediaVibrationAttrs)
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, legacyAudioAttrs)
        }
    }

    private fun isSystemHapticsDisabled(): Boolean {
        return runCatching {
            val enabled = Settings.System.getInt(appContext.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
            enabled == 0
        }.getOrDefault(false)
    }

    companion object {
        private fun resolveVibrator(context: Context): Vibrator {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
        }
    }
}