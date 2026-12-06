package an.core

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Строгие value-классы домена без аллокаций в куче (zero-heap-overhead на 60.000 Гц).
 */
@JvmInline
value class FrameIndex(val value: Long) : Comparable<FrameIndex> {
    init {
        require(value >= 0L) { "FrameIndex must be non-negative: $value" }
    }

    operator fun plus(delta: Long): FrameIndex = FrameIndex(value + delta)
    operator fun minus(other: FrameIndex): Long = value - other.value
    override fun compareTo(other: FrameIndex): Int = value.compareTo(other.value)

    fun toSecondsAt60Hz(): Double = value.toDouble() / HardwareDisplaySpec.TARGET_FPS_DOUBLE
}

@JvmInline
value class NormalizedUnit(val value: Float) {
    fun clamped(): NormalizedUnit = NormalizedUnit(value.coerceIn(0f, 1f))
}

@JvmInline
value class FractalDimension(val value: Float) {
    /**
     * Согласно исследованиям Richard Taylor (Fractal Fluency), природный диапазон,
     * усиливающий лобные альфа-ритмы и снижающий физиологический стресс, лежит в [1.30, 1.50].
     * Для мягкого входа допускается [1.15, 1.52]; значения > 1.60 запрещены.
     */
    fun clampedClinical(): FractalDimension = FractalDimension(value.coerceIn(1.15f, 1.52f))

    /**
     * Показатель Хёрста H для 2D статистического фрактала (D = 2.0 - H -> затухание 2^(-H)).
     */
    fun toHurstExponent(): Float = (2.0f - clampedClinical().value).coerceIn(0.45f, 0.85f)
}

@JvmInline
value class ColorTempKelvin(val kelvin: Float) {
    fun clamped(): ColorTempKelvin = ColorTempKelvin(kelvin.coerceIn(1800f, 9500f))
}

@JvmInline
value class SunElevationDeg(val degrees: Float) {
    fun clamped(): SunElevationDeg = SunElevationDeg(degrees.coerceIn(-8.0f, 45.0f))
}

@JvmInline
value class RespirationHz(val hz: Float) {
    /**
     * Резонансная частота барорефлекса ~0.1 Гц (6 дых/мин).
     * Диапазон [0.066 Гц .. 0.20 Гц] (4..12 дых/мин) исключает гипервентиляцию.
     */
    fun clampedSafe(): RespirationHz = RespirationHz(hz.coerceIn(0.066f, 0.20f))
}

@JvmInline
value class SaccadeIsiMs(val millis: Float) {
    fun clampedSafe(): SaccadeIsiMs = SaccadeIsiMs(millis.coerceIn(650f, 1600f))
}

/**
 * Спецификация целевого устройства: Samsung Galaxy S23 Ultra (SM-S918B/U) @ 60.000 Гц.
 */
object HardwareDisplaySpec {
    const val TARGET_FPS_FLOAT: Float = 60.0f
    const val TARGET_FPS_DOUBLE: Double = 60.0
    const val FRAME_DURATION_NS: Long = 16_666_667L
    const val FRAME_DURATION_SEC: Float = 1.0f / 60.0f
    const val RESONANCE_CYCLE_FRAMES_01HZ: Int = 600 // ровно 10.000 сек при 60 Гц

    // Калиброванный линейный пол яркости OLED для исключения black-smear на LTPO AMOLED
    const val OLED_SAFE_LINEAR_BLACK_FLOOR: Float = 0.0032f
}

/**
 * Клинические предохранители (инварианты безопасности).
 * Исключают фотосенситивные триггеры, стробоскопические скачки и диссоциативное зависание взгляда.
 */
object ClinicalSafetyGuardrails {
    // Максимально допустимое изменение нормализованной яркости за 1 кадр (16.66 мс)
    const val MAX_LUMINANCE_DELTA_PER_FRAME: Float = 0.0080f

    // Потолок яркости в фазе острого входа (до рассеивания стеклянной вуали)
    const val MAX_INITIAL_LUMINANCE: Float = 0.78f

    // Минимальный обязательный угловой микро-дрейф поля (защита от Troxler fading при ДПДР)
    const val MIN_ANTI_TROXLER_DRIFT_RAD_PER_SEC: Float = 0.045f

    // Максимальная частота модуляции яркости <= 1.2 Гц
    const val MAX_SAFE_LUMINANCE_MOD_HZ: Float = 1.20f

    // Максимальная безопасная скорость оптического потока (исключает вестибулярный дискомфорт)
    const val MAX_OPTIC_FLOW_METERS_PER_SEC: Float = 1.45f
}

/**
 * Нейробиологические механизмы, на которые опираются блоки протокола.
 */
sealed interface NeuroMechanism {
    val evidenceSummary: String

    data object FrontolimbicDeescalation : NeuroMechanism {
        override val evidenceSummary: String =
            "Снижение префронтального гиперторможения амигдалы и островка (Sierra & Berrios, 1998)"
    }

    data object PanoramicThreatSuppression : NeuroMechanism {
        override val evidenceSummary: String =
            "Расширение внимания от фовеального туннеля к периферии, гашение цепи угрозы"
    }

    data object BaroreflexResonance01Hz : NeuroMechanism {
        override val evidenceSummary: String =
            "Резонанс барорефлекса 0.1 Гц (4с вдох / 6с выдох), рост HRV и вагусной регуляции"
    }

    data object CardioVisualEmbodiment : NeuroMechanism {
        override val evidenceSummary: String =
            "Кардио-визуальная когерентность и соматосенсорный отклик островка (Heydrich & Blanke, 2018)"
    }

    data object BilateralCollicularSuppression : NeuroMechanism {
        override val evidenceSummary: String =
            "EMDR BLS / саккады: активация верхнего двухолмия и таламуса, торможение BLA амигдалы"
    }

    data object FractalFluencyAlpha : NeuroMechanism {
        override val evidenceSummary: String =
            "Природные статистические фракталы D=1.30..1.45 (Taylor): усиление лобного альфа-ритма"
    }

    data object ForwardOpticFlowGrounding : NeuroMechanism {
        override val evidenceSummary: String =
            "Прямой оптический поток со скоростью шага + вестибуло-зрительное пространственное якорение"
    }

    data object CircadianMelanopsinRestoration : NeuroMechanism {
        override val evidenceSummary: String =
            "Восстановление аффективной окраски в Oklab и меланопсиновый баланс 480 нм -> 5500K"
    }

    data object SomatosensoryAgencyReentry : NeuroMechanism {
        override val evidenceSummary: String =
            "Прямое касание с откликом 16.66 мс и мягкий перенос внимания в физическую среду"
    }
}

enum class TherapeuticModality {
    HORIZON_STABILIZATION,
    PERIPHERAL_PANORAMA,
    VEIL_DISSOLUTION,
    GRAVITY_SETTLING,
    RESONANCE_BREATHING,
    CARDIO_EMBODIMENT,
    BILATERAL_SMOOTH_PURSUIT,
    PREDICTIVE_SACCADES,
    FRACTAL_FLUENCY,
    OPTIC_FLOW_WALK,
    MELANOPSIN_DAWN,
    INTERACTIVE_AGENCY,
    REALITY_REENTRY
}

/**
 * 5 макро-ступеней выхода из дереализации и депрессивного торможения.
 */
enum class MacroPhase(val index: Int, val titleRu: String) {
    PHASE_1_SAFETY_AND_VEIL(1, "Безопасность и снятие стеклянной вуали"),
    PHASE_2_AUTONOMIC_RESONANCE(2, "Резонанс барорефлекса 0.1 Гц и телесная опора"),
    PHASE_3_BILATERAL_DEACTIVATION(3, "Двусторонняя стимуляция и гашение амигдалы"),
    PHASE_4_FRACTAL_AND_OPTIC_FLOW(4, "Фрактальная беглость и пространственный поток"),
    PHASE_5_COLOR_AGENCY_REENTRY(5, "Возврат цвета, агентности и реальности")
}

sealed interface SafetyValidationOutcome {
    data object Nominal : SafetyValidationOutcome
    data class ClampedWarning(val reason: String, val clampedLuminanceDelta: Float) : SafetyValidationOutcome
    data class EmergencyDampened(val trigger: String) : SafetyValidationOutcome
}

/**
 * Без-GC счётчик и журнал клинических срабатываний предохранителей (телеметрия безопасности).
 */
class SafetyAuditTracker {
    var totalEvaluatedFrames: Long = 0L
        private set
    var clampedWarningCount: Long = 0L
        private set
    var emergencyDampenedCount: Long = 0L
        private set
    var peakObservedLuminanceDelta: Float = 0f
        private set

    fun reset() {
        totalEvaluatedFrames = 0L
        clampedWarningCount = 0L
        emergencyDampenedCount = 0L
        peakObservedLuminanceDelta = 0f
    }

    fun record(outcome: SafetyValidationOutcome, rawLuminanceDelta: Float) {
        totalEvaluatedFrames++
        val absDelta = abs(rawLuminanceDelta)
        if (absDelta > peakObservedLuminanceDelta) {
            peakObservedLuminanceDelta = absDelta
        }
        when (outcome) {
            SafetyValidationOutcome.Nominal -> Unit
            is SafetyValidationOutcome.ClampedWarning -> clampedWarningCount++
            is SafetyValidationOutcome.EmergencyDampened -> emergencyDampenedCount++
        }
    }
}

/**
 * Перцептивно-равномерное цветовое пространство Oklab (Björn Ottosson) с гамут-сохраняющей
 * компрессией цветности в линейный sRGB (Rec.709 linear) без сдвига оттенков на рассвете.
 */
data class OklabColor(val l: Float, val a: Float, val b: Float) {

    fun lerp(target: OklabColor, t: Float): OklabColor {
        val k = t.coerceIn(0f, 1f)
        return OklabColor(
            l = l + (target.l - l) * k,
            a = a + (target.a - a) * k,
            b = b + (target.b - b) * k
        )
    }

    fun scaleChroma(factor: Float): OklabColor =
        OklabColor(l = l, a = a * factor, b = b * factor)

    /**
     * Запись в линейный sRGB (Rec.709 linear) с гамут-сохраняющей проекцией к нейтральной оси l^3
     * и гарантированным OLED-полом против black-smear на матрице S23 Ultra.
     */
    fun writeLinearSrgbTo(out: FloatArray, offset: Int) {
        val l_ = l + 0.39633778f * a + 0.21580376f * b
        val m_ = l - 0.10556135f * a - 0.06385417f * b
        val s_ = l - 0.08948418f * a - 1.29148555f * b

        val l3 = l_ * l_ * l_
        val m3 = m_ * m_ * m_
        val s3 = s_ * s_ * s_

        var r = +4.07674166f * l3 - 3.30771159f * m3 + 0.23096993f * s3
        var g = -1.26843800f * l3 + 2.60975740f * m3 - 0.34131940f * s3
        var bCh = -0.00419609f * l3 - 0.70341861f * m3 + 1.70761470f * s3

        val floor = HardwareDisplaySpec.OLED_SAFE_LINEAR_BLACK_FLOOR
        val minCh = min(r, min(g, bCh))
        val maxCh = max(r, max(g, bCh))

        if (minCh < floor || maxCh > 1.0f) {
            val grayY = (l * l * l).coerceIn(floor, 1.0f)
            var chromaKeep = 1.0f

            chromaKeep = adjustScaleForChannel(r, grayY, floor, chromaKeep)
            chromaKeep = adjustScaleForChannel(g, grayY, floor, chromaKeep)
            chromaKeep = adjustScaleForChannel(bCh, grayY, floor, chromaKeep)

            r = grayY + (r - grayY) * chromaKeep
            g = grayY + (g - grayY) * chromaKeep
            bCh = grayY + (bCh - grayY) * chromaKeep
        }

        out[offset] = max(floor, min(1.0f, r))
        out[offset + 1] = max(floor, min(1.0f, g))
        out[offset + 2] = max(floor, min(1.0f, bCh))
    }

    private fun adjustScaleForChannel(
        channel: Float,
        grayY: Float,
        floor: Float,
        currentScale: Float
    ): Float {
        var scale = currentScale
        if (channel < floor) {
            val denom = grayY - channel
            val candidate = if (denom > 1e-6f) ((grayY - floor) / denom).coerceIn(0f, 1f) else 0f
            if (candidate < scale) scale = candidate
        }
        if (channel > 1.0f) {
            val denom = channel - grayY
            val candidate = if (denom > 1e-6f) ((1.0f - grayY) / denom).coerceIn(0f, 1f) else 0f
            if (candidate < scale) scale = candidate
        }
        return scale
    }

    companion object {
        fun fromLinearSrgb(r: Float, g: Float, b: Float): OklabColor {
            val l = 0.41222147f * r + 0.53633254f * g + 0.05144599f * b
            val m = 0.21190350f * r + 0.68069955f * g + 0.10739696f * b
            val s = 0.08830246f * r + 0.28171884f * g + 0.62997870f * b

            val lRoot = cbrt(max(0f, l))
            val mRoot = cbrt(max(0f, m))
            val sRoot = cbrt(max(0f, s))

            return OklabColor(
                l = 0.21045426f * lRoot + 0.79361779f * mRoot - 0.00407205f * sRoot,
                a = 1.97799850f * lRoot - 2.42859221f * mRoot + 0.45059371f * sRoot,
                b = 0.02590404f * lRoot + 0.78277177f * mRoot - 0.80867577f * sRoot
            )
        }

        /**
         * Конвертация цветовой температуры Кельвина (Tanner Helland -> linear sRGB -> Oklab)
         * с циркадным вкладом 480 нм для активации пути ipRGC -> PHb.
         */
        fun fromKelvinAndMelanopsin(
            temp: ColorTempKelvin,
            luminance: Float,
            melanopsin480Mix: Float
        ): OklabColor {
            val t = temp.clamped().kelvin / 100.0f
            val rSrgb: Float
            val gSrgb: Float
            val bSrgb: Float

            if (t <= 66f) {
                rSrgb = 255f
                gSrgb = (99.4708025861f * ln(t.toDouble()) - 161.1195681661f).toFloat().coerceIn(0f, 255f)
                bSrgb = if (t <= 19f) {
                    0f
                } else {
                    (138.5177312231f * ln((t - 10f).toDouble()) - 305.0447927307f).toFloat().coerceIn(0f, 255f)
                }
            } else {
                rSrgb = (329.698727446f * (t - 60f).toDouble().pow(-0.1332047592)).toFloat().coerceIn(0f, 255f)
                gSrgb = (288.1221695283f * (t - 60f).toDouble().pow(-0.0755148492)).toFloat().coerceIn(0f, 255f)
                bSrgb = 255f
            }

            fun srgbToLinear(c255: Float): Float {
                val c = c255 / 255.0f
                return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
            }

            val rLin = srgbToLinear(rSrgb)
            val gLin = srgbToLinear(gSrgb)
            val bLin = srgbToLinear(bSrgb)

            // Пик чувствительности меланопсина ~480 нм (лазурно-небесный циан в линейном Rec.709)
            val mMix = melanopsin480Mix.coerceIn(0f, 0.58f)
            val lum = luminance.coerceIn(0.01f, 1.0f)
            val rFinal = (rLin * (1f - mMix) + 0.10f * mMix) * lum
            val gFinal = (gLin * (1f - mMix) + 0.57f * mMix) * lum
            val bFinal = (bLin * (1f - mMix) + 0.96f * mMix) * lum

            return fromLinearSrgb(rFinal, gFinal, bFinal)
        }
    }
}

/**
 * Единый мутабельный снимок состояния кадра (Zero-GC Hot-Path Buffer).
 * Заполняется ровно раз за кадр 60.000 Hz и передаётся в AGSL-шейдеры, LRA-хаптик и DSP-аудио.
 */
class FrameVisualState {
    var frameIndex: Long = 0L
    var sessionTimeSeconds: Double = 0.0
    var activeBlockId: Int = 1 // 1..20
    var activeMacroPhase: MacroPhase = MacroPhase.PHASE_1_SAFETY_AND_VEIL
    var blockLocalProgress: Float = 0f
    var sessionProgress: Float = 0f
    var modality: TherapeuticModality = TherapeuticModality.HORIZON_STABILIZATION

    // Линейные RGB-цвета (r, g, b), предрасчитанные в Oklab
    val skyColorLinear: FloatArray = FloatArray(3)
    val horizonColorLinear: FloatArray = FloatArray(3)
    val groundColorLinear: FloatArray = FloatArray(3)
    val accentOrbColorLinear: FloatArray = FloatArray(3)
    val sunColorLinear: FloatArray = FloatArray(3)
    val waterDeepColorLinear: FloatArray = FloatArray(3)

    // Параметры атмосферы, солнца, облаков и озёрного отражения
    var targetLuminance: Float = 0.14f
    var clampedLuminance: Float = 0.14f
    var dissociationVeilDensity: Float = 0.86f
    var chromaSaturationGain: Float = 0.22f
    var colorTempKelvin: Float = 2900f
    var melanopsin480Blend: Float = 0.02f

    var sunElevationDeg: Float = -4.5f
    var sunAzimuthX: Float = -0.18f
    var solarDiscIntensity: Float = 0.08f
    var crepuscularRayStrength: Float = 0.04f
    var cloudCoverage: Float = 0.36f
    var valleyMistDensity: Float = 0.78f
    var waterReflectionWeight: Float = 0.40f
    var starfieldVisibility: Float = 0.42f
    var foregroundFoliageWeight: Float = 0.08f

    // Фрактальная беглость (Taylor)
    var fractalDimensionD: Float = 1.20f
    var hurstExponentH: Float = 0.80f
    var fractalOctaves: Float = 2.5f
    var fractalVisibility: Float = 0.14f

    // Резонансное дыхание 0.1 Гц + кардио-визуальная огибающая
    var breathPhase01: Float = 0f
    var breathAperture: Float = 0f
    var breathIsInhale: Boolean = true
    var respirationWeight: Float = 0f
    var cardioPulseEnvelope: Float = 0f
    var cardioBlendWeight: Float = 0f

    // Двусторонняя стимуляция (BLS) и предиктивные саккады
    var bilateralX: Float = 0f
    var bilateralY: Float = 0f
    var bilateralVelocity: Float = 0f
    var bilateralOrbVisibility: Float = 0f
    var bilateralTurnEdgePulse: Float = 0f
    var saccadeBridgeMix: Float = 0f

    // Панорама, оптический поток и пространственный параллакс
    var peripheralAnchorSpread: Float = 0.35f
    var peripheralAnchorAlpha: Float = 0.0f
    var opticFlowSpeedMetersPerSec: Float = 0.0f
    var opticFlowPhaseAccum: Float = 0.0f
    var horizonGravityOffset: Float = 0.08f
    var depthLayerSeparation: Float = 0.12f
    var antiTroxlerMicroDriftPhase: Float = 0.0f

    // Гироскопический микро-параллакс
    var gyroParallaxX: Float = 0.0f
    var gyroParallaxY: Float = 0.0f
    var gyroParallaxGain: Float = 0.0f

    // Соматосенсорный отклик касания + тактильно-акустическое сопряжение
    var activeTouchX: Float = 0.5f
    var activeTouchY: Float = 0.5f
    var touchEnergy: Float = 0.0f
    var somaticAgencyWeight: Float = 0.0f
    var hapticIntensity: Float = 0.0f
    var audioOceanGain: Float = 0.12f
    var audioBilateralPan: Float = 0.0f
    var audioTouchHarmonicGain: Float = 0.0f

    var somaticCueCode: Int = 1

    /**
     * Валидация кадра клиническим предохранителем (с Kotlin 2.2 guard-условиями в `when`).
     */
    fun validateAndClampClinicalSafety(
        previousLuminance: Float,
        auditTracker: SafetyAuditTracker? = null
    ): SafetyValidationOutcome {
        val rawTarget = if (dissociationVeilDensity > 0.65f) {
            targetLuminance.coerceIn(0.06f, ClinicalSafetyGuardrails.MAX_INITIAL_LUMINANCE)
        } else {
            targetLuminance.coerceIn(0.06f, 0.94f)
        }

        val delta = rawTarget - previousLuminance
        val maxDelta = ClinicalSafetyGuardrails.MAX_LUMINANCE_DELTA_PER_FRAME

        val outcome = when (modality) {
            TherapeuticModality.BILATERAL_SMOOTH_PURSUIT,
            TherapeuticModality.PREDICTIVE_SACCADES if abs(delta) > maxDelta -> {
                clampedLuminance = previousLuminance + maxDelta * if (delta >= 0f) 1f else -1f
                SafetyValidationOutcome.ClampedWarning(
                    reason = "BLS luminance slew clamped against saccadic flicker",
                    clampedLuminanceDelta = clampedLuminance - previousLuminance
                )
            }

            TherapeuticModality.OPTIC_FLOW_WALK
                if opticFlowSpeedMetersPerSec > ClinicalSafetyGuardrails.MAX_OPTIC_FLOW_METERS_PER_SEC -> {
                opticFlowSpeedMetersPerSec = ClinicalSafetyGuardrails.MAX_OPTIC_FLOW_METERS_PER_SEC
                clampedLuminance = rawTarget
                SafetyValidationOutcome.EmergencyDampened("Optic flow speed capped at 1.45 m/s")
            }

            else if abs(delta) > maxDelta -> {
                clampedLuminance = previousLuminance + maxDelta * if (delta >= 0f) 1f else -1f
                SafetyValidationOutcome.ClampedWarning(
                    reason = "Global dL/dt safety ramp applied",
                    clampedLuminanceDelta = clampedLuminance - previousLuminance
                )
            }

            else -> {
                clampedLuminance = rawTarget
                SafetyValidationOutcome.Nominal
            }
        }

        auditTracker?.record(outcome, delta)
        return outcome
    }
}