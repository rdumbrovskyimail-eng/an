package an.timing

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Choreographer
import android.view.Display
import android.view.Surface
import android.view.Window
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import an.core.FrameIndex
import an.core.HardwareDisplaySpec
import kotlin.math.abs

/**
 * Статус теплового и частотного контура Galaxy S23 Ultra (Snapdragon 8 Gen 2 / LTPO 2.0).
 */
enum class DisplayLockStatus {
    LOCKED_NATIVE_60HZ,
    DECIMATED_FROM_120HZ,
    ARR_OVERRIDE_ACTIVE,
    UNVERIFIED_REFRESH_RATE
}

enum class ThermalGuardTier {
    NOMINAL,        // Все 5 октав фракталов + отражения + лучи
    WARM_THROTTLED, // Снижение октав с 5 до 4 без потери частоты 60.000 Гц
    SEVERE_PROTECT  // Снижение октав до 3 и упрощение постобработки, приоритет 60.000 Гц
}

/**
 * Без-GC кольцевой буфер телеметрии кадров на 240 слотов (ровно 4 секунды @ 60 Гц).
 */
class TimingTelemetryRingBuffer(private val capacity: Int = 240) {
    @PublishedApi internal val frameIntervalsNs = LongArray(capacity)
    @PublishedApi internal val validFlags = BooleanArray(capacity)
    @PublishedApi internal var writeCursor: Int = 0
    @PublishedApi internal var filledCount: Int = 0

    fun reset() {
        frameIntervalsNs.fill(0L)
        validFlags.fill(false)
        writeCursor = 0
        filledCount = 0
    }

    fun recordFrameInterval(intervalNs: Long) {
        frameIntervalsNs[writeCursor] = intervalNs
        validFlags[writeCursor] = intervalNs > 0L
        writeCursor = (writeCursor + 1) % capacity
        if (filledCount < capacity) filledCount++
    }

    /**
     * Обход строго от самого свежего кадра (age = 0) назад в историю.
     */
    inline fun forEachRecentSample(action: (ageIndex: Int, intervalNs: Long) -> Unit) {
        for (age in 0 until filledCount) {
            val slot = (writeCursor - 1 - age + capacity) % capacity
            if (!validFlags[slot]) continue
            action(age, frameIntervalsNs[slot])
        }
    }

    /**
     * Вычисление реальной частоты, среднего и максимального джиттера (в мс) и выпавших кадров (> 22 мс).
     */
    fun computeStats(maxSamplesToInspect: Int = capacity): FramePacingMetrics {
        var count = 0
        var sumNs = 0L
        var sumJitterNs = 0L
        var maxJitterNs = 0L
        var droppedCount = 0

        val limit = minOf(maxSamplesToInspect.coerceAtLeast(0), filledCount)
        for (ageIndex in 0 until limit) {
            val slot = (writeCursor - 1 - ageIndex + capacity) % capacity
            if (!validFlags[slot]) continue
            val intervalNs = frameIntervalsNs[slot]
            if (intervalNs > 100_000_000L) continue // Игнорируем паузу/сворачивание (>100мс)

            sumNs += intervalNs
            val jitter = abs(intervalNs - HardwareDisplaySpec.FRAME_DURATION_NS)
            sumJitterNs += jitter
            if (jitter > maxJitterNs) maxJitterNs = jitter
            if (intervalNs > 22_000_000L) droppedCount++
            count++
        }

        if (count == 0) {
            return FramePacingMetrics(
                measuredFps = HardwareDisplaySpec.TARGET_FPS_FLOAT,
                avgJitterMs = 0f,
                maxJitterMs = 0f,
                droppedFramesWindow = 0
            )
        }

        val avgNs = sumNs.toDouble() / count.toDouble()
        val measuredFps = (1_000_000_000.0 / avgNs).toFloat()
        return FramePacingMetrics(
            measuredFps = measuredFps,
            avgJitterMs = (sumJitterNs.toDouble() / count.toDouble() / 1_000_000.0).toFloat(),
            maxJitterMs = maxJitterNs / 1_000_000f,
            droppedFramesWindow = droppedCount
        )
    }
}

data class FramePacingMetrics(
    val measuredFps: Float,
    val avgJitterMs: Float,
    val maxJitterMs: Float,
    val droppedFramesWindow: Int
)

/**
 * Контроллер аппаратной фиксации ровно 60.000 Гц на Samsung Galaxy S23 Ultra (LTPO Dynamic AMOLED 2X).
 *
 * Решает две ключевые проблемы LTPO 1-120 Гц панелей:
 * 1) Самопроизвольное падение частоты до 24/10/1 Гц на медленных респираторных сценах;
 * 2) Скачок 60 Гц -> 120 Гц при касании экрана (Android FrameRate Touch Boost) и рваный 8.3/25 мс джиттер.
 *
 * Также избегает Binder IPC вызовов внутри горячего VSync-цикла за счёт listener-кэширования.
 */
class S23Ultra60HzPacer(
    context: Context,
    private val onFixed60HzFrame: (frameIndex: FrameIndex, vsyncNanos: Long, thermalTier: ThermalGuardTier) -> Unit
) : Choreographer.FrameCallback {

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val choreographer: Choreographer = Choreographer.getInstance()
    private val powerManager: PowerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val displayManager: DisplayManager? = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val telemetryBuffer = TimingTelemetryRingBuffer()

    var lockStatus: DisplayLockStatus = DisplayLockStatus.UNVERIFIED_REFRESH_RATE
        private set

    var detectedPanelHz: Float = 60.0f
        private set

    @Volatile
    var currentThermalTier: ThermalGuardTier = ThermalGuardTier.NOMINAL
        private set

    private var isRunning: Boolean = false
    private var listenersRegistered: Boolean = false
    private var logicalFrameCounter: Long = 0L
    private var lastRawVsyncNs: Long = 0L
    private var lastPresentedVsyncNs: Long = 0L
    private var accumulatorNs: Long = 0L

    private val thermalListener: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        createThermalListener()
    } else {
        null
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                refreshPanelRateEstimate()
            }
        }
    }

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            currentThermalTier = mapThermalStatus(powerManager.currentThermalStatus)
        }
        registerSystemMonitors()
    }

    /**
     * Запрашивает у Window и DisplayMode физический режим ровно 60 Гц при сохранении нативного разрешения
     * (1440x3088 QHD+ или 1080x2316 FHD+ на Galaxy S23 Ultra).
     */
    @MainThread
    fun bindWindowTo60Hz(activity: Activity) {
        val window: Window = activity.window
        val display: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay
        }

        // Отключаем Adaptive Refresh Rate power-saving throttling и touch boost (Android 15+ API 35+),
        // чтобы медленная дыхательная сцена не падала до 24 Гц, а касание не срывало панель в 120 Гц.
        if (Build.VERSION.SDK_INT >= 35) {
            window.isFrameRatePowerSavingsBalanced = false
            window.setFrameRateBoostOnTouchEnabled(false)
        }

        if (display != null) {
            val activeMode = display.mode
            val targetMode = selectExact60HzModePreservingResolution(display, activeMode)
            if (targetMode != null) {
                val attrs = window.attributes
                attrs.preferredDisplayModeId = targetMode.modeId
                window.attributes = attrs
                detectedPanelHz = targetMode.refreshRate
                lockStatus = DisplayLockStatus.LOCKED_NATIVE_60HZ
            } else {
                detectedPanelHz = activeMode.refreshRate
                lockStatus = evaluateLockStatus(detectedPanelHz)
            }
        }
    }

    /**
     * Жесткая фиксация частоты самого SurfaceView (API 30+/31+).
     */
    @MainThread
    fun bindSurfaceTo60Hz(surface: Surface) {
        if (!surface.isValid) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            surface.setFrameRate(
                HardwareDisplaySpec.TARGET_FPS_FLOAT,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                Surface.CHANGE_FRAME_RATE_ALWAYS
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            surface.setFrameRate(
                HardwareDisplaySpec.TARGET_FPS_FLOAT,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
            )
        }
        if (Build.VERSION.SDK_INT >= 35 && lockStatus != DisplayLockStatus.DECIMATED_FROM_120HZ) {
            lockStatus = DisplayLockStatus.ARR_OVERRIDE_ACTIVE
        }
    }

    fun start(startAtFrame: Long = 0L) {
        registerSystemMonitors()
        if (isRunning) return
        logicalFrameCounter = startAtFrame
        lastRawVsyncNs = 0L
        lastPresentedVsyncNs = 0L
        accumulatorNs = HardwareDisplaySpec.FRAME_DURATION_NS // немедленный первый кадр
        isRunning = true
        refreshPanelRateEstimate()
        choreographer.postFrameCallback(this)
    }

    fun pause() {
        isRunning = false
        choreographer.removeFrameCallback(this)
    }

    fun release() {
        pause()
        unregisterSystemMonitors()
        telemetryBuffer.reset()
    }

    fun seekToFrame(targetFrame: Long) {
        logicalFrameCounter = targetFrame.coerceAtLeast(0L)
    }

    fun snapshotMetrics(): FramePacingMetrics = telemetryBuffer.computeStats()

    override fun doFrame(frameTimeNanos: Long) {
        if (!isRunning) return

        if (lastRawVsyncNs == 0L) {
            lastRawVsyncNs = frameTimeNanos
            lastPresentedVsyncNs = frameTimeNanos
            emitSingleFixedFrame(frameTimeNanos)
            choreographer.postFrameCallback(this)
            return
        }

        val rawDeltaNs = (frameTimeNanos - lastRawVsyncNs).coerceIn(0L, 100_000_000L)
        lastRawVsyncNs = frameTimeNanos

        // Адаптивное отслеживание фактического VSync периода (60 Гц vs 120 Гц touch-override)
        if (rawDeltaNs in 7_000_000L..9_500_000L) {
            detectedPanelHz = 120.0f
            lockStatus = DisplayLockStatus.DECIMATED_FROM_120HZ
        } else if (rawDeltaNs in 15_000_000L..18_500_000L) {
            detectedPanelHz = 60.0f
            if (lockStatus == DisplayLockStatus.DECIMATED_FROM_120HZ) {
                lockStatus = DisplayLockStatus.LOCKED_NATIVE_60HZ
            }
        }

        // Фазовый аккумулятор PLL: стабильно захватывает 60 Гц VSync (+/- 1.5 мс джиттер)
        // и ровно прореживает 120 Гц пополам (8.33 мс + 8.33 мс = 16.66 мс).
        accumulatorNs += rawDeltaNs
        val presentationThresholdNs = 14_500_000L

        if (accumulatorNs >= presentationThresholdNs) {
            val presentedInterval = frameTimeNanos - lastPresentedVsyncNs
            if (presentedInterval > 0L) {
                telemetryBuffer.recordFrameInterval(presentedInterval)
            }
            lastPresentedVsyncNs = frameTimeNanos

            // Вычитаем ровно 16.666 мс; при редком фризе ограничиваем догон 1 шагом,
            // исключая визуальные прыжки дыхания и ЭМДР-сферы.
            accumulatorNs = (accumulatorNs - HardwareDisplaySpec.FRAME_DURATION_NS)
                .coerceIn(0L, HardwareDisplaySpec.FRAME_DURATION_NS)

            emitSingleFixedFrame(frameTimeNanos)
        }

        choreographer.postFrameCallback(this)
    }

    private fun emitSingleFixedFrame(vsyncNanos: Long) {
        onFixed60HzFrame(FrameIndex(logicalFrameCounter), vsyncNanos, currentThermalTier)
        logicalFrameCounter++
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createThermalListener(): Any =
        PowerManager.OnThermalStatusChangedListener { status ->
            currentThermalTier = mapThermalStatus(status)
        }

    private fun registerSystemMonitors() {
        if (listenersRegistered) return
        listenersRegistered = true
        displayManager?.registerDisplayListener(displayListener, mainHandler)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            registerThermalStatusQ()
        }
    }

    private fun unregisterSystemMonitors() {
        if (!listenersRegistered) return
        listenersRegistered = false
        displayManager?.unregisterDisplayListener(displayListener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            unregisterThermalStatusQ()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun registerThermalStatusQ() {
        val listener = thermalListener as? PowerManager.OnThermalStatusChangedListener ?: return
        runCatching { powerManager.addThermalStatusListener(listener) }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun unregisterThermalStatusQ() {
        val listener = thermalListener as? PowerManager.OnThermalStatusChangedListener ?: return
        runCatching { powerManager.removeThermalStatusListener(listener) }
    }

    private fun refreshPanelRateEstimate() {
        val dm = displayManager ?: return
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        detectedPanelHz = display.mode.refreshRate
        if (lockStatus != DisplayLockStatus.DECIMATED_FROM_120HZ) {
            lockStatus = evaluateLockStatus(detectedPanelHz)
        }
    }

    private fun selectExact60HzModePreservingResolution(
        display: Display,
        activeMode: Display.Mode
    ): Display.Mode? {
        val targetW = activeMode.physicalWidth
        val targetH = activeMode.physicalHeight
        var bestMode: Display.Mode? = null
        var bestDiff = Float.MAX_VALUE

        for (mode in display.supportedModes) {
            if (mode.physicalWidth != targetW || mode.physicalHeight != targetH) continue
            val diff = abs(mode.refreshRate - HardwareDisplaySpec.TARGET_FPS_FLOAT)
            if (diff < 0.25f && diff < bestDiff) {
                bestDiff = diff
                bestMode = mode
            }
        }
        return bestMode
    }

    private fun evaluateLockStatus(refreshHz: Float): DisplayLockStatus = when (refreshHz) {
        in 59.5f..60.5f -> DisplayLockStatus.LOCKED_NATIVE_60HZ
        in 118.0f..122.0f -> DisplayLockStatus.DECIMATED_FROM_120HZ
        else -> DisplayLockStatus.UNVERIFIED_REFRESH_RATE
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mapThermalStatus(status: Int): ThermalGuardTier = when (status) {
        PowerManager.THERMAL_STATUS_NONE,
        PowerManager.THERMAL_STATUS_LIGHT -> ThermalGuardTier.NOMINAL
        PowerManager.THERMAL_STATUS_MODERATE -> ThermalGuardTier.WARM_THROTTLED
        else -> ThermalGuardTier.SEVERE_PROTECT
    }
}