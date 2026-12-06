package an.session

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.SurfaceHolder
import androidx.lifecycle.AndroidViewModel
import an.audio.AudioComfortProfile
import an.audio.BilateralAcousticEngine
import an.core.FrameIndex
import an.core.FrameVisualState
import an.core.HardwareDisplaySpec
import an.core.MacroPhase
import an.core.RespirationHz
import an.core.SafetyAuditTracker
import an.dynamics.AutonomicCalibrationProfile
import an.dynamics.AutonomicResonanceOscillator
import an.dynamics.GroundingRescueState
import an.dynamics.SomaticSpringField
import an.graphics.TherapeuticSurfaceView
import an.haptics.HapticComfortLevel
import an.haptics.S23UltraHapticBridge
import an.protocol.BilateralTargetSetpoint
import an.protocol.BlockTimelineEvaluator
import an.protocol.SessionTimeScale
import an.protocol.TwentyBlockCurriculum
import an.timing.DisplayLockStatus
import an.timing.S23Ultra60HzPacer
import an.timing.ThermalGuardTier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Неизменяемый снимок для Compose-интерфейса (обновляется раз в 6 кадров = 10 Гц,
 * чтобы рекомпозиция Compose не нагружала поток рендера 60.000 Hz).
 */
data class SessionUiSnapshot(
    val activeBlockId: Int = 1,
    val macroPhase: MacroPhase = MacroPhase.PHASE_1_SAFETY_AND_VEIL,
    val blockTitleRu: String = TwentyBlockCurriculum.blocks.first().titleRu,
    val somaticPromptRu: String = TwentyBlockCurriculum.blocks.first().somaticPromptRu,
    val sessionProgress: Float = 0f,
    val veilDensity: Float = 0.84f,
    val fractalDimensionD: Float = 1.18f,
    val sunElevationDeg: Float = -4.5f,
    val breathIsInhale: Boolean = true,
    val showBreathCue: Boolean = false,
    val isPaused: Boolean = false,
    val isCompleted: Boolean = false,
    val rescueState: GroundingRescueState = GroundingRescueState.INACTIVE,
    val timeScale: SessionTimeScale = SessionTimeScale.CLINICAL_FULL_1X,
    val hapticLevel: HapticComfortLevel = HapticComfortLevel.DELICATE,
    val audioProfile: AudioComfortProfile = AudioComfortProfile.FULL_BILATERAL_IMMERSION,
    val respirationBpm: Float = 6.0f,
    val displayLockStatus: DisplayLockStatus = DisplayLockStatus.UNVERIFIED_REFRESH_RATE,
    val thermalTier: ThermalGuardTier = ThermalGuardTier.NOMINAL,
    val measuredFps: Float = 60.0f,
    val avgJitterMs: Float = 0f,
    val maxJitterMs: Float = 0f,
    val safetyClampedCount: Long = 0L,
    val supportsLraPrimitives: Boolean = false,
    val formattedElapsed: String = "00:00",
    val formattedTotal: String = "14:45"
)

/**
 * Главный детерминированный оркестратор движка `an`.
 *
 * Связывает 60.000 Гц VSync-пейсер (S23Ultra60HzPacer) со строго однопроходной покадровой логикой,
 * фазонепрерывными осцилляторами, гироскопически-сенсорным полем, X-axis LRA-хаптиком,
 * пространственным стерео-аудио 1/f и аппаратным AGSL-рендерером без аллокаций в горячем цикле.
 */
class Thera60SessionController(application: Application) :
    AndroidViewModel(application),
    TherapeuticSurfaceView.HostBridge {

    private var timelineEvaluator = BlockTimelineEvaluator(SessionTimeScale.CLINICAL_FULL_1X)
    private val oscillator = AutonomicResonanceOscillator(AutonomicCalibrationProfile())
    private val springField = SomaticSpringField(application)
    private val hapticBridge = S23UltraHapticBridge(application, HapticComfortLevel.DELICATE)
    private val acousticEngine = BilateralAcousticEngine(application, AudioComfortProfile.FULL_BILATERAL_IMMERSION)
    private val safetyAuditTracker = SafetyAuditTracker()

    // Единые Zero-GC буферы состояния кадра
    private val frameState = FrameVisualState()
    private val blsSetpoint = BilateralTargetSetpoint()

    private val pacer = S23Ultra60HzPacer(application) { frameIdx, vsyncNanos, thermalTier ->
        onFixed60HzTick(frameIdx, vsyncNanos, thermalTier)
    }

    private var attachedSurfaceView: TherapeuticSurfaceView? = null
    private var isSurfaceReady: Boolean = false
    private var currentFrameCursor: Long = 0L
    private var visualTimeCounterFrames: Long = 0L
    private var isSessionPaused: Boolean = false
    private var isSessionCompleted: Boolean = false
    private var prevFinalClampedLuminance: Float = TwentyBlockCurriculum.blocks.first().start.horizonLuminance
    private var lastReportedBlockId: Int = -1

    // Кэш форматированных таймеров (исключает лишнюю работу 10 раз/сек)
    private var cachedElapsedSec: Int = -1
    private var cachedElapsedStr: String = "00:00"
    private var cachedTotalSec: Int = -1
    private var cachedTotalStr: String = "14:45"

    private val _uiState = MutableStateFlow(createSnapshot(ThermalGuardTier.NOMINAL))
    val uiState: StateFlow<SessionUiSnapshot> = _uiState.asStateFlow()

    fun bindActivityDisplayLock(activity: Activity) {
        pacer.bindWindowTo60Hz(activity)
    }

    fun attachSurfaceView(view: TherapeuticSurfaceView) {
        attachedSurfaceView = view
        view.hostBridge = this
    }

    fun onActivityResume() {
        springField.startSensors()
        if (!isSessionPaused && isSurfaceReady) {
            pacer.start(currentFrameCursor)
            acousticEngine.resumeEngine()
        }
    }

    fun onActivityPause() {
        pacer.pause()
        springField.stopSensors()
        acousticEngine.pauseEngine()
        hapticBridge.reset()
    }

    override fun onSurfaceReadyFor60Hz(holder: SurfaceHolder, width: Int, height: Int) {
        isSurfaceReady = true
        pacer.bindSurfaceTo60Hz(holder.surface)
        springField.startSensors()

        // Мгновенный рендер стартового кадра до запуска VSync без сдвига фаз осцилляторов
        evaluateAndRenderSingleFrame(
            frameIdx = FrameIndex(currentFrameCursor),
            vsyncNanos = System.nanoTime(),
            thermalTier = pacer.currentThermalTier,
            advanceDynamics = false,
            dispatchOutputs = false
        )

        if (!isSessionPaused) {
            pacer.start(currentFrameCursor)
            acousticEngine.startEngine()
        }
    }

    override fun onSurfaceTornDown() {
        isSurfaceReady = false
        pacer.pause()
        acousticEngine.pauseEngine()
        hapticBridge.reset()
    }

    override fun onSurfaceNeedsImmediateRedraw() {
        if (!isSurfaceReady) return
        evaluateAndRenderSingleFrame(
            frameIdx = FrameIndex(currentFrameCursor),
            vsyncNanos = System.nanoTime(),
            thermalTier = pacer.currentThermalTier,
            advanceDynamics = false,
            dispatchOutputs = false
        )
    }

    override fun onPointerTouchDown(normX: Float, normY: Float) {
        springField.onTouchDown(normX, normY)
    }

    override fun onPointerTouchMove(normX: Float, normY: Float) {
        springField.onTouchMove(normX, normY)
    }

    override fun onPointerTouchUp() {
        springField.onTouchUp()
    }

    fun togglePause() {
        if (isSessionCompleted) return
        isSessionPaused = !isSessionPaused
        if (isSessionPaused) {
            pacer.pause()
            acousticEngine.pauseEngine()
            hapticBridge.reset()
        } else if (isSurfaceReady) {
            pacer.start(currentFrameCursor)
            acousticEngine.resumeEngine()
        }
        publishUiSnapshotNow(pacer.currentThermalTier)
    }

    fun toggleGroundingRescue() {
        if (oscillator.rescueState == GroundingRescueState.INACTIVE) {
            oscillator.triggerGroundingRescue()
            hapticBridge.emitGroundingRescueConfirmation()
            if (isSessionPaused) {
                isSessionPaused = false
                if (isSurfaceReady) {
                    pacer.start(currentFrameCursor)
                    acousticEngine.resumeEngine()
                }
            }
        } else {
            oscillator.releaseGroundingRescue()
        }
        publishUiSnapshotNow(pacer.currentThermalTier)
    }

    fun setTimeScale(scale: SessionTimeScale) {
        val ratio = (currentFrameCursor.toDouble() / timelineEvaluator.totalFrames.toDouble()).coerceIn(0.0, 1.0)
        timelineEvaluator = BlockTimelineEvaluator(scale)
        currentFrameCursor = (ratio * (timelineEvaluator.totalFrames - 1)).toLong()
        isSessionCompleted = false
        pacer.seekToFrame(currentFrameCursor)
        if (isSurfaceReady && isSessionPaused) {
            evaluateAndRenderSingleFrame(
                frameIdx = FrameIndex(currentFrameCursor),
                vsyncNanos = System.nanoTime(),
                thermalTier = pacer.currentThermalTier,
                advanceDynamics = false,
                dispatchOutputs = false
            )
        }
        publishUiSnapshotNow(pacer.currentThermalTier)
    }

    fun seekToBlock(blockId: Int) {
        val idx = (blockId - 1).coerceIn(0, timelineEvaluator.spans.lastIndex)
        currentFrameCursor = timelineEvaluator.spans[idx].startFrame
        isSessionCompleted = false
        lastReportedBlockId = -1
        oscillator.trailBuffer.reset()
        hapticBridge.reset()
        pacer.seekToFrame(currentFrameCursor)

        if (isSurfaceReady) {
            evaluateAndRenderSingleFrame(
                frameIdx = FrameIndex(currentFrameCursor),
                vsyncNanos = System.nanoTime(),
                thermalTier = pacer.currentThermalTier,
                advanceDynamics = false,
                dispatchOutputs = false
            )
        }

        if (isSessionPaused) {
            isSessionPaused = false
            if (isSurfaceReady) {
                pacer.start(currentFrameCursor)
                acousticEngine.resumeEngine()
            }
        }
        publishUiSnapshotNow(pacer.currentThermalTier)
    }

    fun restartSession() {
        timelineEvaluator.resetIntegrators()
        oscillator.reset()
        springField.reset()
        hapticBridge.reset()
        safetyAuditTracker.reset()
        currentFrameCursor = 0L
        visualTimeCounterFrames = 0L
        prevFinalClampedLuminance = TwentyBlockCurriculum.blocks.first().start.horizonLuminance
        lastReportedBlockId = -1
        isSessionCompleted = false
        isSessionPaused = false
        pacer.seekToFrame(0L)
        if (isSurfaceReady) {
            evaluateAndRenderSingleFrame(
                frameIdx = FrameIndex(0L),
                vsyncNanos = System.nanoTime(),
                thermalTier = pacer.currentThermalTier,
                advanceDynamics = false,
                dispatchOutputs = false
            )
            pacer.start(0L)
            acousticEngine.startEngine()
        }
        publishUiSnapshotNow(pacer.currentThermalTier)
    }

    fun setHapticComfortLevel(level: HapticComfortLevel) {
        hapticBridge.comfortLevel = level
        if (level == HapticComfortLevel.OFF) hapticBridge.reset()
        publishUiSnapshotNow(pacer.currentThermalTier)
    }

    fun setAudioProfile(profile: AudioComfortProfile) {
        acousticEngine.profile = profile
        publishUiSnapshotNow(pacer.currentThermalTier)
    }

    fun setRespirationBpm(bpm: Float) {
        val clampedBpm = bpm.coerceIn(4.5f, 7.0f)
        oscillator.calibration = oscillator.calibration.copy(
            targetRespirationHz = RespirationHz(clampedBpm / 60.0f)
        )
        publishUiSnapshotNow(pacer.currentThermalTier)
    }

    fun recalibratePostureBaseline() {
        springField.recalibratePostureBaseline()
    }

    /**
     * Главная точка входа ровно 60.000 раз в секунду (VSync-синхронно).
     */
    private fun onFixed60HzTick(
        frameIdx: FrameIndex,
        vsyncNanos: Long,
        thermalTier: ThermalGuardTier
    ) {
        if (isSessionPaused) return

        visualTimeCounterFrames++

        val lastAllowedFrame = timelineEvaluator.totalFrames - 1L
        var justCompleted = false
        val clampedIdx = if (frameIdx.value >= lastAllowedFrame) {
            if (!isSessionCompleted) {
                isSessionCompleted = true
                justCompleted = true
            }
            FrameIndex(lastAllowedFrame)
        } else {
            frameIdx
        }

        currentFrameCursor = clampedIdx.value

        evaluateAndRenderSingleFrame(
            frameIdx = clampedIdx,
            vsyncNanos = vsyncNanos,
            thermalTier = thermalTier,
            advanceDynamics = true,
            dispatchOutputs = true
        )

        val blockChanged = frameState.activeBlockId != lastReportedBlockId
        if (blockChanged || justCompleted || (visualTimeCounterFrames % 6L == 0L)) {
            lastReportedBlockId = frameState.activeBlockId
            publishUiSnapshotNow(thermalTier)
        }
    }

    /**
     * Чистый однопроходный расчёт кадра 60.000 Hz (0 аллокаций в куче).
     */
    private fun evaluateAndRenderSingleFrame(
        frameIdx: FrameIndex,
        vsyncNanos: Long,
        thermalTier: ThermalGuardTier,
        advanceDynamics: Boolean,
        dispatchOutputs: Boolean
    ) {
        // 1. Расчёт кривой текущего из 20 блоков (заполняет базовые цвета, атмосферу и blsSetpoint)
        timelineEvaluator.evaluateFrameCurve(
            frameIndex = frameIdx,
            outState = frameState,
            outBlsSetpoint = blsSetpoint
        )

        // Монотонное время визуальной среды: озеро, облака и свет продолжают жить даже после 20-го блока
        frameState.sessionTimeSeconds =
            visualTimeCounterFrames.toDouble() / HardwareDisplaySpec.TARGET_FPS_DOUBLE

        // 2. Шаг сенсомоторного поля (гироскоп, анти-Трокслер дрейф, 2D-пружина, 10 волн)
        if (advanceDynamics) {
            springField.stepFrame60Hz(frameState)
        }

        // 3. Фазонепрерывные осцилляторы: дыхание 0.1 Гц, кардио-волна, ЭМДР BLS, оптический поток и Rescue
        oscillator.refineFrameDynamics(
            targetBlsHz = blsSetpoint.targetBlsHz,
            targetSaccadeMix = blsSetpoint.targetSaccadeMix,
            targetSaccadeIsiMs = blsSetpoint.targetSaccadeIsiMs,
            state = frameState,
            advanceTime = advanceDynamics
        )

        // 4. Финальный клинический клампинг dL/dt и запись статистики предохранителя
        frameState.validateAndClampClinicalSafety(
            previousLuminance = prevFinalClampedLuminance,
            auditTracker = if (advanceDynamics) safetyAuditTracker else null
        )
        if (advanceDynamics) {
            prevFinalClampedLuminance = frameState.clampedLuminance
        }

        // 5. Аппаратный рендер на Adreno 740 + синхронные тактильные и акустические выходы
        attachedSurfaceView?.renderFrame60Hz(
            state = frameState,
            trailBuffer = oscillator.trailBuffer,
            ripplePool = springField.ripplePool,
            antiTroxlerDriftX = springField.antiTroxlerDriftX,
            antiTroxlerDriftY = springField.antiTroxlerDriftY,
            palmWarmth = springField.palmGroundingWarmth,
            thermalTier = thermalTier,
            vsyncNanos = vsyncNanos,
            waitForPresent = false
        )

        if (dispatchOutputs) {
            acousticEngine.pushFrameState(frameState)
            hapticBridge.dispatchFrameHaptics(
                state = frameState,
                touchSpeedNormalized = springField.touchSpeedNormalized,
                palmWarmth = springField.palmGroundingWarmth,
                thermalTier = thermalTier,
                nowElapsedMs = SystemClock.elapsedRealtime()
            )
        }
    }

    private fun publishUiSnapshotNow(thermalTier: ThermalGuardTier) {
        _uiState.value = createSnapshot(thermalTier)
    }

    private fun createSnapshot(thermalTier: ThermalGuardTier): SessionUiSnapshot {
        val blockIdx = (frameState.activeBlockId - 1).coerceIn(0, TwentyBlockCurriculum.blocks.lastIndex)
        val blockSpec = TwentyBlockCurriculum.blocks[blockIdx]
        val metrics = pacer.snapshotMetrics()
        val elapsedSec = (currentFrameCursor / HardwareDisplaySpec.TARGET_FPS_DOUBLE).roundToInt()
        val totalSec = (timelineEvaluator.totalFrames / HardwareDisplaySpec.TARGET_FPS_DOUBLE).roundToInt()
        val breathFocus = oscillator.recommendedRespirationFocusHint(frameState)

        if (elapsedSec != cachedElapsedSec) {
            cachedElapsedSec = elapsedSec
            cachedElapsedStr = formatMmSs(elapsedSec)
        }
        if (totalSec != cachedTotalSec) {
            cachedTotalSec = totalSec
            cachedTotalStr = formatMmSs(totalSec)
        }

        return SessionUiSnapshot(
            activeBlockId = blockSpec.blockId,
            macroPhase = blockSpec.macroPhase,
            blockTitleRu = blockSpec.titleRu,
            somaticPromptRu = blockSpec.somaticPromptRu,
            sessionProgress = frameState.sessionProgress,
            veilDensity = frameState.dissociationVeilDensity,
            fractalDimensionD = frameState.fractalDimensionD,
            sunElevationDeg = frameState.sunElevationDeg,
            breathIsInhale = frameState.breathIsInhale,
            showBreathCue = breathFocus > 0.35f,
            isPaused = isSessionPaused,
            isCompleted = isSessionCompleted,
            rescueState = oscillator.rescueState,
            timeScale = timelineEvaluator.timeScale,
            hapticLevel = hapticBridge.comfortLevel,
            audioProfile = acousticEngine.profile,
            respirationBpm = oscillator.calibration.targetRespirationHz.hz * 60.0f,
            displayLockStatus = pacer.lockStatus,
            thermalTier = thermalTier,
            measuredFps = metrics.measuredFps,
            avgJitterMs = metrics.avgJitterMs,
            maxJitterMs = metrics.maxJitterMs,
            safetyClampedCount = safetyAuditTracker.clampedWarningCount + safetyAuditTracker.emergencyDampenedCount,
            supportsLraPrimitives = hapticBridge.supportsHardwarePrimitives(),
            formattedElapsed = cachedElapsedStr,
            formattedTotal = cachedTotalStr
        )
    }

    override fun onCleared() {
        super.onCleared()
        pacer.release()
        springField.stopSensors()
        hapticBridge.reset()
        acousticEngine.stopAndRelease()
        attachedSurfaceView?.releaseRenderer()
        attachedSurfaceView = null
        isSurfaceReady = false
    }

    private fun formatMmSs(totalSeconds: Int): String {
        val m = (totalSeconds / 60).coerceAtLeast(0)
        val s = (totalSeconds % 60).coerceAtLeast(0)
        return "%02d:%02d".format(m, s)
    }
}