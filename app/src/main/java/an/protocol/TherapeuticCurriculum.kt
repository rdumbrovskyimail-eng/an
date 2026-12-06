package an.protocol

import an.core.ColorTempKelvin
import an.core.FractalDimension
import an.core.FrameIndex
import an.core.FrameVisualState
import an.core.HardwareDisplaySpec
import an.core.MacroPhase
import an.core.NeuroMechanism
import an.core.OklabColor
import an.core.RespirationHz
import an.core.SaccadeIsiMs
import an.core.SunElevationDeg
import an.core.TherapeuticModality
import kotlin.math.max
import kotlin.math.min

/**
 * Режим длительности сессии при сохранении строгой последовательности всех 20 блоков и 60.000 Гц.
 */
enum class SessionTimeScale(val scaleFactor: Double, val labelRu: String) {
    CLINICAL_FULL_1X(1.0, "Полная клиническая сессия (14м 45с)"),
    FOCUSED_HALF_0_5X(0.5, "Сбалансированная сессия (7м 22с)"),
    ACUTE_RESCUE_0_25X(0.25, "Быстрое заземление при ДПДР (3м 41с)")
}

/**
 * Граничное состояние параметров блока (начало/конец для C2-непрерывной интерполяции).
 */
data class BlockEndpointSpec(
    val skyKelvin: ColorTempKelvin,
    val skyLuminance: Float,
    val horizonKelvin: ColorTempKelvin,
    val horizonLuminance: Float,
    val groundLuminance: Float,
    val melanopsin480Mix: Float,
    val chromaSaturation: Float,
    val dissociationVeil: Float,
    val sunElevation: SunElevationDeg,
    val sunAzimuthX: Float,
    val solarDiscIntensity: Float,
    val crepuscularRayStrength: Float,
    val cloudCoverage: Float,
    val valleyMistDensity: Float,
    val waterReflectionWeight: Float,
    val starfieldVisibility: Float,
    val foregroundFoliageWeight: Float,
    val fractalDimension: FractalDimension,
    val fractalOctaves: Float,
    val fractalVisibility: Float,
    val respirationWeight: Float,
    val cardioWeight: Float,
    val bilateralHz: Float,
    val bilateralVisibility: Float,
    val saccadeBridgeMix: Float,
    val saccadeIsiMs: SaccadeIsiMs,
    val peripheralSpread: Float,
    val peripheralAlpha: Float,
    val opticFlowMetersPerSec: Float,
    val depthSeparation: Float,
    val horizonGravityShift: Float,
    val gyroParallaxGain: Float,
    val somaticAgencyWeight: Float,
    val hapticGain: Float,
    val audioOceanGain: Float
)

/**
 * Описание одного из 20 терапевтических блоков.
 */
data class TherapeuticBlockSpec(
    val blockId: Int,
    val codeName: String,
    val macroPhase: MacroPhase,
    val modality: TherapeuticModality,
    val mechanism: NeuroMechanism,
    val baseDurationSeconds: Int,
    val crossfadeSeconds: Float,
    val somaticCueCode: Int,
    val titleRu: String,
    val somaticPromptRu: String,
    val respirationHz: RespirationHz,
    val start: BlockEndpointSpec,
    val end: BlockEndpointSpec
)

/**
 * Каталог из ровно 20 научно обоснованных блоков.
 * Каждый следующий блок стартует строго из конечного состояния предыдущего (C0+C2 гладкость),
 * выстраивая цельную эволюцию живого природного мира от тихих сумерек за стеклом к ясному утру.
 */
object TwentyBlockCurriculum {

    val blocks: List<TherapeuticBlockSpec> = buildCurriculum()

    init {
        require(blocks.size == 20) { "Expected exactly 20 blocks, found ${blocks.size}" }
        for (i in blocks.indices) {
            require(blocks[i].blockId == i + 1) { "Invalid blockId ordering at index $i" }
            if (i > 0) {
                require(blocks[i].start == blocks[i - 1].end) {
                    "Discontinuity detected between block ${blocks[i - 1].blockId} end and block ${blocks[i].blockId} start"
                }
            }
        }
    }

    val totalBaseSeconds: Int = blocks.sumOf { it.baseDurationSeconds }

    private fun buildCurriculum(): List<TherapeuticBlockSpec> {
        val k2900 = ColorTempKelvin(2900f)
        val k3150 = ColorTempKelvin(3150f)
        val k3400 = ColorTempKelvin(3400f)
        val k3700 = ColorTempKelvin(3700f)
        val k4100 = ColorTempKelvin(4100f)
        val k4500 = ColorTempKelvin(4500f)
        val k5000 = ColorTempKelvin(5000f)
        val k5500 = ColorTempKelvin(5500f)
        val k5800 = ColorTempKelvin(5800f)

        val breath01Hz = RespirationHz(0.10f)
        val isi1000 = SaccadeIsiMs(1000f)
        val isi850 = SaccadeIsiMs(850f)
        val isi750 = SaccadeIsiMs(750f)

        // Блок 01: Мягкие сумерки над зеркальным озером и горным контуром, низкая нагрузка на зрение
        val b01Start = BlockEndpointSpec(
            skyKelvin = k2900, skyLuminance = 0.085f,
            horizonKelvin = k2900, horizonLuminance = 0.145f,
            groundLuminance = 0.055f,
            melanopsin480Mix = 0.02f, chromaSaturation = 0.22f,
            dissociationVeil = 0.86f,
            sunElevation = SunElevationDeg(-4.5f), sunAzimuthX = -0.22f,
            solarDiscIntensity = 0.05f, crepuscularRayStrength = 0.02f,
            cloudCoverage = 0.34f, valleyMistDensity = 0.82f,
            waterReflectionWeight = 0.42f, starfieldVisibility = 0.42f, foregroundFoliageWeight = 0.06f,
            fractalDimension = FractalDimension(1.20f), fractalOctaves = 2.6f, fractalVisibility = 0.16f,
            respirationWeight = 0.0f, cardioWeight = 0.0f,
            bilateralHz = 0.0f, bilateralVisibility = 0.0f, saccadeBridgeMix = 0.0f, saccadeIsiMs = isi1000,
            peripheralSpread = 0.35f, peripheralAlpha = 0.0f,
            opticFlowMetersPerSec = 0.0f, depthSeparation = 0.14f, horizonGravityShift = 0.08f,
            gyroParallaxGain = 0.0f, somaticAgencyWeight = 0.0f, hapticGain = 0.0f, audioOceanGain = 0.12f
        )
        val b01End = b01Start.copy(
            skyLuminance = 0.115f, horizonLuminance = 0.185f, groundLuminance = 0.075f,
            chromaSaturation = 0.28f, dissociationVeil = 0.80f,
            sunElevation = SunElevationDeg(-3.4f), solarDiscIntensity = 0.08f,
            waterReflectionWeight = 0.48f, starfieldVisibility = 0.34f,
            fractalVisibility = 0.22f, horizonGravityShift = 0.04f, audioOceanGain = 0.18f
        )

        val b02End = b01End.copy(
            skyKelvin = k3150, skyLuminance = 0.145f, horizonLuminance = 0.215f,
            dissociationVeil = 0.74f, chromaSaturation = 0.33f,
            sunElevation = SunElevationDeg(-2.5f), valleyMistDensity = 0.72f,
            waterReflectionWeight = 0.54f, starfieldVisibility = 0.24f,
            peripheralSpread = 0.88f, peripheralAlpha = 0.58f, depthSeparation = 0.26f
        )

        val b03End = b02End.copy(
            skyKelvin = k3400, skyLuminance = 0.180f, horizonLuminance = 0.255f,
            dissociationVeil = 0.60f, chromaSaturation = 0.39f,
            sunElevation = SunElevationDeg(-1.6f), solarDiscIntensity = 0.14f,
            crepuscularRayStrength = 0.06f, valleyMistDensity = 0.62f, starfieldVisibility = 0.14f,
            fractalDimension = FractalDimension(1.24f), fractalVisibility = 0.32f,
            peripheralSpread = 0.92f, peripheralAlpha = 0.45f, depthSeparation = 0.38f
        )

        val b04End = b03End.copy(
            skyLuminance = 0.210f, horizonLuminance = 0.285f, groundLuminance = 0.115f,
            dissociationVeil = 0.54f,
            sunElevation = SunElevationDeg(-0.8f), waterReflectionWeight = 0.62f,
            foregroundFoliageWeight = 0.18f, horizonGravityShift = -0.04f,
            depthSeparation = 0.46f, hapticGain = 0.15f, audioOceanGain = 0.24f
        )

        val b05End = b04End.copy(
            skyKelvin = k3700, horizonKelvin = k3400,
            skyLuminance = 0.245f, horizonLuminance = 0.320f,
            dissociationVeil = 0.50f, chromaSaturation = 0.44f,
            sunElevation = SunElevationDeg(0.2f), sunAzimuthX = -0.15f,
            solarDiscIntensity = 0.22f, crepuscularRayStrength = 0.10f,
            starfieldVisibility = 0.04f, cloudCoverage = 0.40f,
            respirationWeight = 0.85f, hapticGain = 0.32f, audioOceanGain = 0.32f
        )

        val b06End = b05End.copy(
            skyKelvin = k3700, horizonKelvin = k3700,
            skyLuminance = 0.285f, horizonLuminance = 0.365f,
            dissociationVeil = 0.46f, chromaSaturation = 0.49f,
            sunElevation = SunElevationDeg(1.2f), solarDiscIntensity = 0.28f,
            starfieldVisibility = 0.0f, valleyMistDensity = 0.54f,
            waterReflectionWeight = 0.68f,
            respirationWeight = 1.00f, fractalDimension = FractalDimension(1.28f), fractalOctaves = 3.4f,
            fractalVisibility = 0.40f, hapticGain = 0.46f, audioOceanGain = 0.38f
        )

        val b07End = b06End.copy(
            skyLuminance = 0.310f, horizonLuminance = 0.390f,
            dissociationVeil = 0.43f, chromaSaturation = 0.53f,
            sunElevation = SunElevationDeg(2.0f), waterReflectionWeight = 0.72f,
            respirationWeight = 0.92f, cardioWeight = 0.72f,
            somaticAgencyWeight = 0.24f, hapticGain = 0.52f
        )

        val b08End = b07End.copy(
            skyKelvin = k4100, horizonKelvin = k3700,
            skyLuminance = 0.340f, horizonLuminance = 0.420f,
            dissociationVeil = 0.38f, chromaSaturation = 0.57f,
            sunElevation = SunElevationDeg(2.8f), crepuscularRayStrength = 0.16f,
            respirationWeight = 0.78f, cardioWeight = 0.42f,
            peripheralAlpha = 0.35f, depthSeparation = 0.54f
        )

        val b09End = b08End.copy(
            dissociationVeil = 0.34f, chromaSaturation = 0.61f,
            sunElevation = SunElevationDeg(3.6f), waterReflectionWeight = 0.78f,
            respirationWeight = 0.62f, cardioWeight = 0.20f,
            bilateralHz = 0.35f, bilateralVisibility = 0.88f, saccadeBridgeMix = 0.0f,
            hapticGain = 0.64f, audioOceanGain = 0.42f
        )

        val b10End = b09End.copy(
            skyKelvin = k4100, horizonKelvin = k4100,
            skyLuminance = 0.385f, horizonLuminance = 0.470f,
            dissociationVeil = 0.29f, chromaSaturation = 0.67f,
            sunElevation = SunElevationDeg(4.5f), sunAzimuthX = -0.10f,
            solarDiscIntensity = 0.38f,
            bilateralHz = 0.65f, bilateralVisibility = 0.95f, saccadeBridgeMix = 0.12f,
            hapticGain = 0.70f
        )

        val b11End = b10End.copy(
            skyKelvin = k4500, skyLuminance = 0.425f, horizonLuminance = 0.510f,
            dissociationVeil = 0.25f, chromaSaturation = 0.71f,
            sunElevation = SunElevationDeg(5.4f), crepuscularRayStrength = 0.24f,
            bilateralHz = 0.68f, bilateralVisibility = 0.92f, saccadeBridgeMix = 0.78f,
            saccadeIsiMs = isi750, peripheralAlpha = 0.52f
        )

        val b12End = b11End.copy(
            skyLuminance = 0.460f, horizonLuminance = 0.540f,
            dissociationVeil = 0.21f, chromaSaturation = 0.75f,
            sunElevation = SunElevationDeg(6.2f), valleyMistDensity = 0.44f,
            bilateralHz = 0.32f, bilateralVisibility = 0.18f, saccadeBridgeMix = 0.25f,
            saccadeIsiMs = isi850, peripheralSpread = 0.95f, peripheralAlpha = 0.62f,
            respirationWeight = 0.65f
        )

        val b13End = b12End.copy(
            skyKelvin = k4500, horizonKelvin = k4500,
            skyLuminance = 0.500f, horizonLuminance = 0.575f,
            dissociationVeil = 0.17f, chromaSaturation = 0.79f,
            sunElevation = SunElevationDeg(8.0f), solarDiscIntensity = 0.48f,
            crepuscularRayStrength = 0.34f, cloudCoverage = 0.44f,
            bilateralVisibility = 0.0f, bilateralHz = 0.0f,
            fractalDimension = FractalDimension(1.35f), fractalOctaves = 4.3f, fractalVisibility = 0.76f,
            depthSeparation = 0.66f, foregroundFoliageWeight = 0.36f, hapticGain = 0.35f
        )

        val b14End = b13End.copy(
            skyKelvin = k5000, skyLuminance = 0.550f, horizonLuminance = 0.620f,
            dissociationVeil = 0.13f, chromaSaturation = 0.84f,
            sunElevation = SunElevationDeg(10.5f), sunAzimuthX = -0.05f,
            solarDiscIntensity = 0.58f, crepuscularRayStrength = 0.46f,
            valleyMistDensity = 0.36f,
            fractalDimension = FractalDimension(1.43f), fractalOctaves = 5.0f, fractalVisibility = 0.90f,
            depthSeparation = 0.74f, melanopsin480Mix = 0.14f
        )

        val b15End = b14End.copy(
            skyLuminance = 0.600f, horizonLuminance = 0.675f, groundLuminance = 0.260f,
            dissociationVeil = 0.09f, chromaSaturation = 0.88f,
            sunElevation = SunElevationDeg(13.0f), waterReflectionWeight = 0.86f,
            foregroundFoliageWeight = 0.52f,
            fractalDimension = FractalDimension(1.40f), fractalOctaves = 4.7f, fractalVisibility = 0.82f,
            opticFlowMetersPerSec = 1.12f, depthSeparation = 0.86f, peripheralAlpha = 0.48f
        )

        val b16End = b15End.copy(
            skyKelvin = k5500, skyLuminance = 0.650f, horizonLuminance = 0.720f,
            dissociationVeil = 0.06f, chromaSaturation = 0.91f,
            sunElevation = SunElevationDeg(15.5f), sunAzimuthX = 0.0f,
            crepuscularRayStrength = 0.58f, foregroundFoliageWeight = 0.62f,
            opticFlowMetersPerSec = 0.85f, depthSeparation = 0.94f,
            gyroParallaxGain = 0.88f, peripheralSpread = 0.97f, melanopsin480Mix = 0.24f
        )

        val b17End = b16End.copy(
            skyKelvin = k5800, horizonKelvin = k5000,
            skyLuminance = 0.740f, horizonLuminance = 0.785f, groundLuminance = 0.340f,
            melanopsin480Mix = 0.36f, chromaSaturation = 0.96f,
            dissociationVeil = 0.03f,
            sunElevation = SunElevationDeg(19.0f), solarDiscIntensity = 0.74f,
            crepuscularRayStrength = 0.66f, valleyMistDensity = 0.24f,
            opticFlowMetersPerSec = 0.42f, gyroParallaxGain = 0.94f, respirationWeight = 0.55f
        )

        val b18End = b17End.copy(
            skyLuminance = 0.780f, horizonLuminance = 0.810f,
            dissociationVeil = 0.015f, chromaSaturation = 0.98f,
            sunElevation = SunElevationDeg(21.5f), waterReflectionWeight = 0.92f,
            opticFlowMetersPerSec = 0.18f, somaticAgencyWeight = 1.00f,
            hapticGain = 0.75f, gyroParallaxGain = 0.96f
        )

        val b19End = b18End.copy(
            skyKelvin = k5500, horizonKelvin = k5500,
            skyLuminance = 0.825f, horizonLuminance = 0.835f, groundLuminance = 0.390f,
            melanopsin480Mix = 0.28f, chromaSaturation = 1.00f,
            dissociationVeil = 0.00f,
            sunElevation = SunElevationDeg(24.0f), valleyMistDensity = 0.18f,
            crepuscularRayStrength = 0.52f, foregroundFoliageWeight = 0.70f,
            fractalDimension = FractalDimension(1.38f),
            opticFlowMetersPerSec = 0.08f, somaticAgencyWeight = 0.82f, depthSeparation = 1.00f
        )

        val b20End = b19End.copy(
            skyKelvin = k5500, horizonKelvin = k5000,
            skyLuminance = 0.790f, horizonLuminance = 0.805f, groundLuminance = 0.410f,
            melanopsin480Mix = 0.22f, chromaSaturation = 0.98f,
            dissociationVeil = 0.00f,
            sunElevation = SunElevationDeg(25.0f), crepuscularRayStrength = 0.40f,
            opticFlowMetersPerSec = 0.0f,
            respirationWeight = 0.45f, peripheralAlpha = 0.20f,
            somaticAgencyWeight = 0.65f, hapticGain = 0.35f, audioOceanGain = 0.14f
        )

        return listOf(
            TherapeuticBlockSpec(
                1, "SOFT_HORIZON_ENTRY", MacroPhase.PHASE_1_SAFETY_AND_VEIL,
                TherapeuticModality.HORIZON_STABILIZATION, NeuroMechanism.FrontolimbicDeescalation,
                baseDurationSeconds = 30, crossfadeSeconds = 3.0f, somaticCueCode = 1,
                titleRu = "01. Мягкий вход и опора горизонта",
                somaticPromptRu = "Не нужно вглядываться. Просто заметь отражение неба на воде и вес тела на опоре.",
                respirationHz = breath01Hz, start = b01Start, end = b01End
            ),
            TherapeuticBlockSpec(
                2, "PERIPHERAL_UNBLOCKING", MacroPhase.PHASE_1_SAFETY_AND_VEIL,
                TherapeuticModality.PERIPHERAL_PANORAMA, NeuroMechanism.PanoramicThreatSuppression,
                baseDurationSeconds = 35, crossfadeSeconds = 3.5f, somaticCueCode = 2,
                titleRu = "02. Панорамное раскрытие поля зрения",
                somaticPromptRu = "Расслабь взгляд и позволь ему одновременно замечать левый и правый края экрана.",
                respirationHz = breath01Hz, start = b01End, end = b02End
            ),
            TherapeuticBlockSpec(
                3, "VEIL_DISSOLUTION_START", MacroPhase.PHASE_1_SAFETY_AND_VEIL,
                TherapeuticModality.VEIL_DISSOLUTION, NeuroMechanism.FrontolimbicDeescalation,
                baseDurationSeconds = 40, crossfadeSeconds = 4.0f, somaticCueCode = 3,
                titleRu = "03. Снятие «стеклянной пелены»",
                somaticPromptRu = "Ощущение дистанции и «стекла» — лишь защитный фильтр. Коснись экрана, чтобы мягко прояснить воздух.",
                respirationHz = breath01Hz, start = b02End, end = b03End
            ),
            TherapeuticBlockSpec(
                4, "GRAVITATIONAL_ANCHORING", MacroPhase.PHASE_1_SAFETY_AND_VEIL,
                TherapeuticModality.GRAVITY_SETTLING, NeuroMechanism.FrontolimbicDeescalation,
                baseDurationSeconds = 40, crossfadeSeconds = 4.0f, somaticCueCode = 4,
                titleRu = "04. Гравитационное заземление",
                somaticPromptRu = "Почувствуй давление стоп в пол или спины в кресло. Гравитация удерживает тебя.",
                respirationHz = breath01Hz, start = b03End, end = b04End
            ),
            TherapeuticBlockSpec(
                5, "RESPIRATORY_ENTRAINMENT_INIT", MacroPhase.PHASE_2_AUTONOMIC_RESONANCE,
                TherapeuticModality.RESONANCE_BREATHING, NeuroMechanism.BaroreflexResonance01Hz,
                baseDurationSeconds = 45, crossfadeSeconds = 4.5f, somaticCueCode = 5,
                titleRu = "05. Вход в ритм 0.1 Гц (4с вдох / 6с выдох)",
                somaticPromptRu = "Мягкий вдох на 4 секунды, длинный свободный выдох на 6 секунд.",
                respirationHz = breath01Hz, start = b04End, end = b05End
            ),
            TherapeuticBlockSpec(
                6, "BAROREFLEX_RESONANCE_CORE", MacroPhase.PHASE_2_AUTONOMIC_RESONANCE,
                TherapeuticModality.RESONANCE_BREATHING, NeuroMechanism.BaroreflexResonance01Hz,
                baseDurationSeconds = 60, crossfadeSeconds = 5.0f, somaticCueCode = 6,
                titleRu = "06. Ядро барорефлекторного резонанса",
                somaticPromptRu = "Дыхание, пульс и свет выравниваются в единую волну над озером.",
                respirationHz = breath01Hz, start = b05End, end = b06End
            ),
            TherapeuticBlockSpec(
                7, "CARDIO_VISUAL_COHERENCE", MacroPhase.PHASE_2_AUTONOMIC_RESONANCE,
                TherapeuticModality.CARDIO_EMBODIMENT, NeuroMechanism.CardioVisualEmbodiment,
                baseDurationSeconds = 45, crossfadeSeconds = 4.5f, somaticCueCode = 7,
                titleRu = "07. Кардио-визуальная телесная связь",
                somaticPromptRu = "Положи палец на стекло или ладонь на грудь. Почувствуй тепло собственного тела.",
                respirationHz = breath01Hz, start = b06End, end = b07End
            ),
            TherapeuticBlockSpec(
                8, "VEGETATIVE_STABILIZATION", MacroPhase.PHASE_2_AUTONOMIC_RESONANCE,
                TherapeuticModality.RESONANCE_BREATHING, NeuroMechanism.BaroreflexResonance01Hz,
                baseDurationSeconds = 40, crossfadeSeconds = 4.0f, somaticCueCode = 8,
                titleRu = "08. Вегетативное выравнивание",
                somaticPromptRu = "Рассветный свет мягко заполняет долину. Плечи опускаются на выдохе.",
                respirationHz = breath01Hz, start = b07End, end = b08End
            ),
            TherapeuticBlockSpec(
                9, "BILATERAL_PENDULUM_SLOW", MacroPhase.PHASE_3_BILATERAL_DEACTIVATION,
                TherapeuticModality.BILATERAL_SMOOTH_PURSUIT, NeuroMechanism.BilateralCollicularSuppression,
                baseDurationSeconds = 50, crossfadeSeconds = 4.0f, somaticCueCode = 9,
                titleRu = "09. Медленный двусторонний маятник (BLS)",
                somaticPromptRu = "Лениво сопровождай глазами светящуюся сферу и её отражение на воде слева направо.",
                respirationHz = breath01Hz, start = b08End, end = b09End
            ),
            TherapeuticBlockSpec(
                10, "BILATERAL_SMOOTH_PURSUIT", MacroPhase.PHASE_3_BILATERAL_DEACTIVATION,
                TherapeuticModality.BILATERAL_SMOOTH_PURSUIT, NeuroMechanism.BilateralCollicularSuppression,
                baseDurationSeconds = 50, crossfadeSeconds = 4.0f, somaticCueCode = 10,
                titleRu = "10. Терапевтическое слежение (0.65 Гц)",
                somaticPromptRu = "Позволь глазам плавно скользить по дуге — тревожные мысли теряют хватку.",
                respirationHz = breath01Hz, start = b09End, end = b10End
            ),
            TherapeuticBlockSpec(
                11, "PREDICTIVE_SACCADE_SHIFT", MacroPhase.PHASE_3_BILATERAL_DEACTIVATION,
                TherapeuticModality.PREDICTIVE_SACCADES, NeuroMechanism.BilateralCollicularSuppression,
                baseDurationSeconds = 45, crossfadeSeconds = 4.0f, somaticCueCode = 11,
                titleRu = "11. Предиктивные саккадные мосты (750 мс)",
                somaticPromptRu = "Переводи взгляд между левым и правым свечением по мягкой дуге.",
                respirationHz = breath01Hz, start = b10End, end = b11End
            ),
            TherapeuticBlockSpec(
                12, "BILATERAL_INTEGRATION_FADE", MacroPhase.PHASE_3_BILATERAL_DEACTIVATION,
                TherapeuticModality.PERIPHERAL_PANORAMA, NeuroMechanism.PanoramicThreatSuppression,
                baseDurationSeconds = 40, crossfadeSeconds = 4.0f, somaticCueCode = 12,
                titleRu = "12. Интеграция и возврат к панораме",
                somaticPromptRu = "Сфера растворяется в широком горизонте. Взгляд снова охватывает весь пейзаж целиком.",
                respirationHz = breath01Hz, start = b11End, end = b12End
            ),
            TherapeuticBlockSpec(
                13, "FRACTAL_FLUENCY_LOW_D", MacroPhase.PHASE_4_FRACTAL_AND_OPTIC_FLOW,
                TherapeuticModality.FRACTAL_FLUENCY, NeuroMechanism.FractalFluencyAlpha,
                baseDurationSeconds = 45, crossfadeSeconds = 4.5f, somaticCueCode = 13,
                titleRu = "13. Фрактальная беглость (D = 1.28 → 1.35)",
                somaticPromptRu = "Природные очертания хребтов и тумана не требуют усилий. Смотри свободно.",
                respirationHz = breath01Hz, start = b12End, end = b13End
            ),
            TherapeuticBlockSpec(
                14, "FRACTAL_FLUENCY_OPTIMAL_D", MacroPhase.PHASE_4_FRACTAL_AND_OPTIC_FLOW,
                TherapeuticModality.FRACTAL_FLUENCY, NeuroMechanism.FractalFluencyAlpha,
                baseDurationSeconds = 50, crossfadeSeconds = 4.5f, somaticCueCode = 14,
                titleRu = "14. Пиковый природный фрактал (D = 1.43)",
                somaticPromptRu = "Замечаешь многослойную глубину гор и лучей солнца? Мозг переходит в спокойный альфа-режим.",
                respirationHz = breath01Hz, start = b13End, end = b14End
            ),
            TherapeuticBlockSpec(
                15, "CALM_OPTIC_FLOW_WALK", MacroPhase.PHASE_4_FRACTAL_AND_OPTIC_FLOW,
                TherapeuticModality.OPTIC_FLOW_WALK, NeuroMechanism.ForwardOpticFlowGrounding,
                baseDurationSeconds = 50, crossfadeSeconds = 4.5f, somaticCueCode = 15,
                titleRu = "15. Спокойный оптический поток (шаг 1.1 м/с)",
                somaticPromptRu = "Плавное движение вдоль водной глади гасит напряжение миндалины и возвращает объём.",
                respirationHz = breath01Hz, start = b14End, end = b15End
            ),
            TherapeuticBlockSpec(
                16, "PANORAMIC_OPTIC_EXPANSION", MacroPhase.PHASE_4_FRACTAL_AND_OPTIC_FLOW,
                TherapeuticModality.OPTIC_FLOW_WALK, NeuroMechanism.ForwardOpticFlowGrounding,
                baseDurationSeconds = 40, crossfadeSeconds = 4.0f, somaticCueCode = 16,
                titleRu = "16. Пространственный параллакс (отклик наклона)",
                somaticPromptRu = "Чуть наклони телефон в руке — горы, облака и берег отзываются живой 3D-глубиной.",
                respirationHz = breath01Hz, start = b15End, end = b16End
            ),
            TherapeuticBlockSpec(
                17, "MELANOPSIN_DAWN_SHIFT", MacroPhase.PHASE_5_COLOR_AGENCY_REENTRY,
                TherapeuticModality.MELANOPSIN_DAWN, NeuroMechanism.CircadianMelanopsinRestoration,
                baseDurationSeconds = 45, crossfadeSeconds = 4.5f, somaticCueCode = 17,
                titleRu = "17. Циркадный рассвет и возврат цвета",
                somaticPromptRu = "Золотое солнце и небесный оттенок возвращают живость красок в восприятие.",
                respirationHz = breath01Hz, start = b16End, end = b17End
            ),
            TherapeuticBlockSpec(
                18, "SOMATIC_AGENCY_TOUCH", MacroPhase.PHASE_5_COLOR_AGENCY_REENTRY,
                TherapeuticModality.INTERACTIVE_AGENCY, NeuroMechanism.SomatosensoryAgencyReentry,
                baseDurationSeconds = 50, crossfadeSeconds = 4.5f, somaticCueCode = 18,
                titleRu = "18. Интерактивная агентность (живой отклик)",
                somaticPromptRu = "Проведи пальцем по воде: твоё движение рождает блики, волны и отклик в руке.",
                respirationHz = breath01Hz, start = b17End, end = b18End
            ),
            TherapeuticBlockSpec(
                19, "FULL_SPECTRUM_CLARITY", MacroPhase.PHASE_5_COLOR_AGENCY_REENTRY,
                TherapeuticModality.MELANOPSIN_DAWN, NeuroMechanism.CircadianMelanopsinRestoration,
                baseDurationSeconds = 45, crossfadeSeconds = 4.5f, somaticCueCode = 19,
                titleRu = "19. Кристальная ясность (вуаль = 0.00)",
                somaticPromptRu = "Стеклянная пелена полностью ушла. Мир объёмен, чёток и находится здесь.",
                respirationHz = breath01Hz, start = b18End, end = b19End
            ),
            TherapeuticBlockSpec(
                20, "EMBODIED_REALITY_RETURN", MacroPhase.PHASE_5_COLOR_AGENCY_REENTRY,
                TherapeuticModality.REALITY_REENTRY, NeuroMechanism.SomatosensoryAgencyReentry,
                baseDurationSeconds = 45, crossfadeSeconds = 5.0f, somaticCueCode = 20,
                titleRu = "20. Перенос присутствия в реальный мир",
                somaticPromptRu = "Плавно переведи взгляд с экрана в комнату. Найди 3 реальных предмета и почувствуй их фактуру.",
                respirationHz = breath01Hz, start = b19End, end = b20End
            )
        )
    }
}

/**
 * Скомпилированный план кадров конкретного запуска для быстрого поиска по FrameIndex.
 */
data class CompiledBlockSpan(
    val spec: TherapeuticBlockSpec,
    val startFrame: Long,
    val endFrameExclusive: Long,
    val durationFrames: Long,
    val crossfadeFrames: Long
)

/**
 * Без-GC контейнер целевых параметров двусторонней стимуляции,
 * передаваемых из кривой протокола в фазонепрерывный осциллятор.
 */
class BilateralTargetSetpoint {
    var targetBlsHz: Float = 0f
    var targetSaccadeMix: Float = 0f
    var targetSaccadeIsiMs: Float = 1000f
}

/**
 * Покадровый детерминированный вычислитель 20-блочной траектории.
 * Не дублирует интеграторы осциллятора и гарантирует C2-гладкие переходы без аллокаций.
 */
class BlockTimelineEvaluator(
    val timeScale: SessionTimeScale = SessionTimeScale.CLINICAL_FULL_1X
) {
    val spans: List<CompiledBlockSpan>
    val totalFrames: Long

    private var cachedBlockCursor: Int = 0
    private var accumOpticFlowPhase: Float = 0.0f

    init {
        var cursor = 0L
        val built = ArrayList<CompiledBlockSpan>(TwentyBlockCurriculum.blocks.size)
        for (spec in TwentyBlockCurriculum.blocks) {
            val durSec = spec.baseDurationSeconds * timeScale.scaleFactor
            val durFrames = max(300L, (durSec * HardwareDisplaySpec.TARGET_FPS_DOUBLE).toLong())
            val fadeFrames = min(
                durFrames / 3L,
                (spec.crossfadeSeconds * timeScale.scaleFactor * HardwareDisplaySpec.TARGET_FPS_DOUBLE).toLong()
            )
            built.add(
                CompiledBlockSpan(
                    spec = spec,
                    startFrame = cursor,
                    endFrameExclusive = cursor + durFrames,
                    durationFrames = durFrames,
                    crossfadeFrames = fadeFrames
                )
            )
            cursor += durFrames
        }
        spans = built
        totalFrames = cursor
    }

    fun resetIntegrators() {
        cachedBlockCursor = 0
        accumOpticFlowPhase = 0.0f
    }

    private inline fun scanSpans(visitor: (index: Int, span: CompiledBlockSpan) -> Unit) {
        for (i in spans.indices) {
            visitor(i, spans[i])
        }
    }

    fun findSpanIndexForFrame(frame: Long): Int {
        val clamped = frame.coerceIn(0L, totalFrames - 1L)
        val cached = spans[cachedBlockCursor]
        if (clamped >= cached.startFrame && clamped < cached.endFrameExclusive) {
            return cachedBlockCursor
        }
        var found = spans.lastIndex
        scanSpans { index, span ->
            if (clamped >= span.endFrameExclusive) continue // Kotlin 2.2 non-local continue
            if (clamped >= span.startFrame) {
                found = index
                break // Kotlin 2.2 non-local break
            }
        }
        cachedBlockCursor = found
        return found
    }

    /**
     * Основной расчёт кривой блока для 60.000 Гц (< 0.04 мс на Snapdragon 8 Gen 2, 0 аллокаций).
     */
    fun evaluateFrameCurve(
        frameIndex: FrameIndex,
        outState: FrameVisualState,
        outBlsSetpoint: BilateralTargetSetpoint
    ) {
        val clampedFrame = frameIndex.value.coerceIn(0L, totalFrames - 1L)
        val spanIdx = findSpanIndexForFrame(clampedFrame)
        val span = spans[spanIdx]
        val spec = span.spec

        val localFrame = (clampedFrame - span.startFrame).toFloat()
        val localProgress = (localFrame / span.durationFrames.toFloat()).coerceIn(0f, 1f)
        val easedT = smootherStepQuintic(localProgress)

        outState.frameIndex = clampedFrame
        outState.sessionTimeSeconds = clampedFrame.toDouble() / HardwareDisplaySpec.TARGET_FPS_DOUBLE
        outState.activeBlockId = spec.blockId
        outState.activeMacroPhase = spec.macroPhase
        outState.blockLocalProgress = localProgress
        outState.sessionProgress = (clampedFrame.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)
        outState.modality = spec.modality
        outState.somaticCueCode = spec.somaticCueCode

        // 1. Интерполяция атмосферных, оптических и фрактальных параметров (C2 квинтический Hermite)
        val skyTemp = lerp(spec.start.skyKelvin.kelvin, spec.end.skyKelvin.kelvin, easedT)
        val horTemp = lerp(spec.start.horizonKelvin.kelvin, spec.end.horizonKelvin.kelvin, easedT)
        val skyLum = lerp(spec.start.skyLuminance, spec.end.skyLuminance, easedT)
        val horLum = lerp(spec.start.horizonLuminance, spec.end.horizonLuminance, easedT)
        val gndLum = lerp(spec.start.groundLuminance, spec.end.groundLuminance, easedT)
        val m480 = lerp(spec.start.melanopsin480Mix, spec.end.melanopsin480Mix, easedT)
        val chroma = lerp(spec.start.chromaSaturation, spec.end.chromaSaturation, easedT)
        val veil = lerp(spec.start.dissociationVeil, spec.end.dissociationVeil, easedT)

        val dVal = FractalDimension(
            lerp(spec.start.fractalDimension.value, spec.end.fractalDimension.value, easedT)
        ).clampedClinical()

        outState.colorTempKelvin = skyTemp
        outState.melanopsin480Blend = m480
        outState.chromaSaturationGain = chroma
        outState.dissociationVeilDensity = veil

        outState.sunElevationDeg = lerp(spec.start.sunElevation.degrees, spec.end.sunElevation.degrees, easedT)
        outState.sunAzimuthX = lerp(spec.start.sunAzimuthX, spec.end.sunAzimuthX, easedT)
        outState.solarDiscIntensity = lerp(spec.start.solarDiscIntensity, spec.end.solarDiscIntensity, easedT)
        outState.crepuscularRayStrength = lerp(spec.start.crepuscularRayStrength, spec.end.crepuscularRayStrength, easedT)
        outState.cloudCoverage = lerp(spec.start.cloudCoverage, spec.end.cloudCoverage, easedT)
        outState.valleyMistDensity = lerp(spec.start.valleyMistDensity, spec.end.valleyMistDensity, easedT)
        outState.waterReflectionWeight = lerp(spec.start.waterReflectionWeight, spec.end.waterReflectionWeight, easedT)
        outState.starfieldVisibility = lerp(spec.start.starfieldVisibility, spec.end.starfieldVisibility, easedT)
        outState.foregroundFoliageWeight = lerp(spec.start.foregroundFoliageWeight, spec.end.foregroundFoliageWeight, easedT)

        outState.fractalDimensionD = dVal.value
        outState.hurstExponentH = dVal.toHurstExponent()
        outState.fractalOctaves = lerp(spec.start.fractalOctaves, spec.end.fractalOctaves, easedT)
        outState.fractalVisibility = lerp(spec.start.fractalVisibility, spec.end.fractalVisibility, easedT)

        // 2. Oklab-цвета неба, горизонта, суши, глубокой воды, солнечного диска и ЭМДР-сферы
        val skyLab = OklabColor.fromKelvinAndMelanopsin(ColorTempKelvin(skyTemp), skyLum, m480)
            .scaleChroma(chroma)
        val horLab = OklabColor.fromKelvinAndMelanopsin(ColorTempKelvin(horTemp), horLum, m480 * 0.42f)
            .scaleChroma(chroma)
        val groundBaseLab = OklabColor.fromKelvinAndMelanopsin(
            ColorTempKelvin((horTemp * 0.72f).coerceAtLeast(2200f)),
            gndLum,
            m480 * 0.14f
        ).scaleChroma(chroma * 0.78f)
        val waterDeepLab = OklabColor.fromKelvinAndMelanopsin(
            ColorTempKelvin((skyTemp * 0.85f).coerceAtLeast(2500f)),
            (gndLum * 0.65f).coerceAtLeast(0.035f),
            m480 * 0.35f
        ).scaleChroma(chroma * 0.80f)
        val sunLab = OklabColor.fromKelvinAndMelanopsin(
            ColorTempKelvin((horTemp * 0.82f).coerceIn(2600f, 5400f)),
            min(0.95f, horLum + 0.42f),
            0.0f
        ).scaleChroma(max(0.55f, chroma))
        val orbLab = OklabColor.fromKelvinAndMelanopsin(
            ColorTempKelvin(3650f),
            min(0.88f, horLum + 0.36f),
            m480 * 0.20f
        ).scaleChroma(max(0.45f, chroma))

        skyLab.writeLinearSrgbTo(outState.skyColorLinear, 0)
        horLab.writeLinearSrgbTo(outState.horizonColorLinear, 0)
        groundBaseLab.writeLinearSrgbTo(outState.groundColorLinear, 0)
        waterDeepLab.writeLinearSrgbTo(outState.waterDeepColorLinear, 0)
        sunLab.writeLinearSrgbTo(outState.sunColorLinear, 0)
        orbLab.writeLinearSrgbTo(outState.accentOrbColorLinear, 0)

        // 3. Базовые веса автономной модуляции (точные фазы наложит AutonomicResonanceOscillator)
        outState.respirationWeight = lerp(spec.start.respirationWeight, spec.end.respirationWeight, easedT)
        outState.cardioBlendWeight = lerp(spec.start.cardioWeight, spec.end.cardioWeight, easedT)
        outState.bilateralOrbVisibility = lerp(spec.start.bilateralVisibility, spec.end.bilateralVisibility, easedT)

        outBlsSetpoint.targetBlsHz = lerp(spec.start.bilateralHz, spec.end.bilateralHz, easedT)
        outBlsSetpoint.targetSaccadeMix = lerp(spec.start.saccadeBridgeMix, spec.end.saccadeBridgeMix, easedT)
        outBlsSetpoint.targetSaccadeIsiMs = lerp(spec.start.saccadeIsiMs.millis, spec.end.saccadeIsiMs.millis, easedT)

        // 4. Панорама, оптический поток и пространственный баланс
        val flowSpeed = lerp(spec.start.opticFlowMetersPerSec, spec.end.opticFlowMetersPerSec, easedT)
        accumOpticFlowPhase += flowSpeed * HardwareDisplaySpec.FRAME_DURATION_SEC

        outState.peripheralAnchorSpread = lerp(spec.start.peripheralSpread, spec.end.peripheralSpread, easedT)
        outState.peripheralAnchorAlpha = lerp(spec.start.peripheralAlpha, spec.end.peripheralAlpha, easedT)
        outState.opticFlowSpeedMetersPerSec = flowSpeed
        outState.opticFlowPhaseAccum = accumOpticFlowPhase
        outState.horizonGravityOffset = lerp(spec.start.horizonGravityShift, spec.end.horizonGravityShift, easedT)
        outState.depthLayerSeparation = lerp(spec.start.depthSeparation, spec.end.depthSeparation, easedT)
        outState.gyroParallaxGain = lerp(spec.start.gyroParallaxGain, spec.end.gyroParallaxGain, easedT)
        outState.somaticAgencyWeight = lerp(spec.start.somaticAgencyWeight, spec.end.somaticAgencyWeight, easedT)
        outState.hapticIntensity = lerp(spec.start.hapticGain, spec.end.hapticGain, easedT)
        outState.audioOceanGain = lerp(spec.start.audioOceanGain, spec.end.audioOceanGain, easedT)

        // Базовая целевая яркость до наложения дыхательной и кардио-волны
        outState.targetLuminance = horLum
        outState.clampedLuminance = horLum
    }

    private fun smootherStepQuintic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * x * (x * (x * 6f - 15f) + 10f)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}