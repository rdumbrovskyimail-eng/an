package an.graphics

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.RequiresApi
import an.core.FrameVisualState
import an.core.HardwareDisplaySpec
import an.dynamics.BilateralTrailRingBuffer
import an.dynamics.SomatosensoryRipplePool
import an.timing.ThermalGuardTier
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Полноэкранная SurfaceView-площадка для Galaxy S23 Ultra (60.000 Hz) с нулевыми
 * аллокациями памяти в горячем рендер-цикле.
 *
 * Архитектура 2-слойного аппаратного рендеринга (API 33+):
 *  - `worldNode`: рисует фотореалистичный AGSL-ландшафт (атмосфера Рэлей+Ми+Шапюи, 4 слоя эродированных гор,
 *    озеро с Френелем/GGX/отражениями, AgX тонемаппинг) + предкэшированный blur-эффект вуали ДПДР;
 *  - `foregroundNode`: рисует кристально-резкий слой дыхания 0.1 Гц, кардио-ореола,
 *    ЭМДР-сферы с отражением на воде и дисперсивных водных колец.
 */
class TherapeuticSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : SurfaceView(context, attrs), SurfaceHolder.Callback2 {

    interface HostBridge {
        fun onSurfaceReadyFor60Hz(holder: SurfaceHolder, width: Int, height: Int)
        fun onSurfaceTornDown()
        fun onSurfaceNeedsImmediateRedraw()
        fun onPointerTouchDown(normX: Float, normY: Float)
        fun onPointerTouchMove(normX: Float, normY: Float)
        fun onPointerTouchUp()
    }

    var hostBridge: HostBridge? = null

    private var surfaceWidthPx: Int = 0
    private var surfaceHeightPx: Int = 0
    private var surfaceReadyNotified: Boolean = false
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID

    private val rendererImpl: FrameRendererBackend = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Api33HardwareAgslBackend()
    } else {
        LegacyCanvasFallbackBackend()
    }

    init {
        setZOrderOnTop(false)
        keepScreenOn = true
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val frame = holder.surfaceFrame
        val w = frame.width()
        val h = frame.height()
        surfaceWidthPx = w.coerceAtLeast(1)
        surfaceHeightPx = h.coerceAtLeast(1)
        surfaceReadyNotified = false
        rendererImpl.attachSurface(holder, surfaceWidthPx, surfaceHeightPx)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        surfaceWidthPx = width
        surfaceHeightPx = height
        rendererImpl.resize(width, height)

        if (!surfaceReadyNotified) {
            surfaceReadyNotified = true
            hostBridge?.onSurfaceReadyFor60Hz(holder, width, height)
        } else {
            hostBridge?.onSurfaceNeedsImmediateRedraw()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReadyNotified = false
        hostBridge?.onSurfaceTornDown()
        rendererImpl.detachSurface()
    }

    override fun surfaceRedrawNeeded(holder: SurfaceHolder) {
        if (!surfaceReadyNotified) return
        hostBridge?.onSurfaceNeedsImmediateRedraw()
    }

    fun renderFrame60Hz(
        state: FrameVisualState,
        trailBuffer: BilateralTrailRingBuffer,
        ripplePool: SomatosensoryRipplePool,
        antiTroxlerDriftX: Float,
        antiTroxlerDriftY: Float,
        palmWarmth: Float,
        thermalTier: ThermalGuardTier,
        vsyncNanos: Long,
        waitForPresent: Boolean = false
    ) {
        rendererImpl.renderFrame(
            state = state,
            trailBuffer = trailBuffer,
            ripplePool = ripplePool,
            antiTroxlerDriftX = antiTroxlerDriftX,
            antiTroxlerDriftY = antiTroxlerDriftY,
            palmWarmth = palmWarmth,
            thermalTier = thermalTier,
            vsyncNanos = vsyncNanos,
            waitForPresent = waitForPresent
        )
    }

    fun releaseRenderer() {
        surfaceReadyNotified = false
        rendererImpl.destroy()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bridge = hostBridge ?: return super.onTouchEvent(event)
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                bridge.onPointerTouchDown(event.x / w, event.y / h)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                activePointerId = event.getPointerId(idx)
                bridge.onPointerTouchDown(event.getX(idx) / w, event.getY(idx) / h)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx >= 0) {
                    bridge.onPointerTouchMove(event.getX(idx) / w, event.getY(idx) / h)
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val liftedIdx = event.actionIndex
                if (event.getPointerId(liftedIdx) == activePointerId) {
                    val remainingIdx = if (liftedIdx == 0) 1 else 0
                    if (remainingIdx < event.pointerCount) {
                        activePointerId = event.getPointerId(remainingIdx)
                        bridge.onPointerTouchMove(event.getX(remainingIdx) / w, event.getY(remainingIdx) / h)
                    } else {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        bridge.onPointerTouchUp()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                bridge.onPointerTouchUp()
                performClick()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                bridge.onPointerTouchUp()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private interface FrameRendererBackend {
        fun attachSurface(holder: SurfaceHolder, width: Int, height: Int)
        fun resize(width: Int, height: Int)
        fun detachSurface()
        fun destroy()
        fun renderFrame(
            state: FrameVisualState,
            trailBuffer: BilateralTrailRingBuffer,
            ripplePool: SomatosensoryRipplePool,
            antiTroxlerDriftX: Float,
            antiTroxlerDriftY: Float,
            palmWarmth: Float,
            thermalTier: ThermalGuardTier,
            vsyncNanos: Long,
            waitForPresent: Boolean
        )
    }

    /**
     * Аппаратный бэкенд уровня Galaxy S23 Ultra (API 33+):
     * HardwareRenderer + RenderNode + AGSL RuntimeShader + предкэшированные Blur RenderEffect.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class Api33HardwareAgslBackend : FrameRendererBackend {

        private val hardwareRenderer = HardwareRenderer().apply {
            isOpaque = true
            setName("An_Thera60_Adreno740")
        }

        private val rootNode = RenderNode("TheraRoot").apply {
            setClipToBounds(true)
            setForceDarkAllowed(false)
        }
        private val worldNode = RenderNode("TheraWorld").apply {
            setClipToBounds(true)
            setForceDarkAllowed(false)
        }
        private val foregroundNode = RenderNode("TheraForeground").apply {
            setClipToBounds(true)
            setForceDarkAllowed(false)
        }

        private val worldShader = RuntimeShader(AgslWorldLandscapeShaders.WORLD_LANDSCAPE_AGSL)
        private val foregroundShader = RuntimeShader(AgslSomaticForegroundShaders.FOREGROUND_SOMATIC_AGSL)

        private val worldPaint = Paint().apply {
            shader = worldShader
            isAntiAlias = false
            isDither = false
        }
        private val foregroundPaint = Paint().apply {
            shader = foregroundShader
            isAntiAlias = false
            isDither = false
        }

        // Предкэшированные на старте ступени оптического размытия (0.5px .. 20.0px) — 0 GC в цикле
        private val cachedBlurEffects: Array<RenderEffect> = Array(40) { idx ->
            val radiusPx = (idx + 1) * 0.5f
            RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
        }
        private var lastAppliedBlurBucket: Int = -1

        private val trailUniformBuffer = FloatArray(AgslSomaticForegroundShaders.TRAIL_CAPACITY * 4)
        private val rippleUniformBuffer = FloatArray(AgslSomaticForegroundShaders.RIPPLE_CAPACITY * 4)

        private var holderRef: SurfaceHolder? = null
        private var widthPx: Int = 1
        private var heightPx: Int = 1
        private var hasSurface: Boolean = false

        init {
            hardwareRenderer.setContentRoot(rootNode)
        }

        override fun attachSurface(holder: SurfaceHolder, width: Int, height: Int) {
            if (!holder.surface.isValid) return
            holderRef = holder
            widthPx = width.coerceAtLeast(1)
            heightPx = height.coerceAtLeast(1)
            updateNodeBounds(widthPx, heightPx)
            hardwareRenderer.setSurface(holder.surface)
            hardwareRenderer.start()
            hasSurface = true
        }

        override fun resize(width: Int, height: Int) {
            widthPx = width.coerceAtLeast(1)
            heightPx = height.coerceAtLeast(1)
            updateNodeBounds(widthPx, heightPx)
        }

        override fun detachSurface() {
            hasSurface = false
            holderRef = null
            hardwareRenderer.stop()
            hardwareRenderer.setSurface(null)
        }

        override fun destroy() {
            hasSurface = false
            holderRef = null
            hardwareRenderer.stop()
            hardwareRenderer.destroy()
        }

        private fun updateNodeBounds(w: Int, h: Int) {
            rootNode.setPosition(0, 0, w, h)
            worldNode.setPosition(0, 0, w, h)
            foregroundNode.setPosition(0, 0, w, h)
        }

        override fun renderFrame(
            state: FrameVisualState,
            trailBuffer: BilateralTrailRingBuffer,
            ripplePool: SomatosensoryRipplePool,
            antiTroxlerDriftX: Float,
            antiTroxlerDriftY: Float,
            palmWarmth: Float,
            thermalTier: ThermalGuardTier,
            vsyncNanos: Long,
            waitForPresent: Boolean
        ) {
            if (!hasSurface || widthPx <= 1 || heightPx <= 1) return
            val activeSurface = holderRef?.surface
            if (activeSurface == null || !activeSurface.isValid) return

            val wF = widthPx.toFloat()
            val hF = heightPx.toFloat()
            val timeF = state.sessionTimeSeconds.toFloat()

            packTrailBufferZeroGc(trailBuffer)
            packRippleBufferZeroGc(ripplePool)

            // 1. Uniform-ы мира (Pass 1)
            val octaveCap = thermalOctaveCap(thermalTier, state.fractalOctaves)
            val rayScale = when (thermalTier) {
                ThermalGuardTier.NOMINAL -> 1.0f
                ThermalGuardTier.WARM_THROTTLED -> 0.78f
                ThermalGuardTier.SEVERE_PROTECT -> 0.35f
            }

            worldShader.setFloatUniform("uResolution", wF, hF)
            worldShader.setFloatUniform("uTimeSec", timeF)
            worldShader.setFloatUniform(
                "uSkyColorLin",
                state.skyColorLinear[0],
                state.skyColorLinear[1],
                state.skyColorLinear[2]
            )
            worldShader.setFloatUniform(
                "uHorizonColorLin",
                state.horizonColorLinear[0],
                state.horizonColorLinear[1],
                state.horizonColorLinear[2]
            )
            worldShader.setFloatUniform(
                "uGroundColorLin",
                state.groundColorLinear[0],
                state.groundColorLinear[1],
                state.groundColorLinear[2]
            )
            worldShader.setFloatUniform(
                "uSunColorLin",
                state.sunColorLinear[0],
                state.sunColorLinear[1],
                state.sunColorLinear[2]
            )
            worldShader.setFloatUniform(
                "uWaterDeepColorLin",
                state.waterDeepColorLinear[0],
                state.waterDeepColorLinear[1],
                state.waterDeepColorLinear[2]
            )
            worldShader.setFloatUniform("uLuminanceScalar", state.clampedLuminance)

            worldShader.setFloatUniform("uSunElevationDeg", state.sunElevationDeg)
            worldShader.setFloatUniform("uSunAzimuthX", state.sunAzimuthX)
            worldShader.setFloatUniform("uSolarDiscIntensity", state.solarDiscIntensity)
            worldShader.setFloatUniform("uCrepuscularRayStrength", state.crepuscularRayStrength * rayScale)
            worldShader.setFloatUniform("uCloudCoverage", state.cloudCoverage)
            worldShader.setFloatUniform("uValleyMistDensity", state.valleyMistDensity)
            worldShader.setFloatUniform("uWaterReflectionWeight", state.waterReflectionWeight)
            worldShader.setFloatUniform("uStarfieldVis", state.starfieldVisibility)
            worldShader.setFloatUniform("uFoliageWeight", state.foregroundFoliageWeight)

            worldShader.setFloatUniform("uHurstH", state.hurstExponentH)
            worldShader.setFloatUniform("uFractalOctaves", octaveCap)
            worldShader.setFloatUniform("uFractalVis", state.fractalVisibility)
            worldShader.setFloatUniform("uVeilDensity", state.dissociationVeilDensity)

            worldShader.setFloatUniform("uOpticFlowPhase", state.opticFlowPhaseAccum)
            worldShader.setFloatUniform("uOpticFlowSpeed", state.opticFlowSpeedMetersPerSec)
            worldShader.setFloatUniform("uDepthSep", state.depthLayerSeparation)
            worldShader.setFloatUniform("uGravityShift", state.horizonGravityOffset)

            worldShader.setFloatUniform("uAntiTroxlerDrift", antiTroxlerDriftX, antiTroxlerDriftY)
            worldShader.setFloatUniform("uGyroParallax", state.gyroParallaxX, state.gyroParallaxY)

            worldShader.setFloatUniform("uBreathAperture", state.breathAperture)
            worldShader.setFloatUniform("uTouchPos", state.activeTouchX, state.activeTouchY)
            worldShader.setFloatUniform("uTouchEnergy", state.touchEnergy)
            worldShader.setFloatUniform("uBlackFloor", HardwareDisplaySpec.OLED_SAFE_LINEAR_BLACK_FLOOR)
            worldShader.setFloatUniform("uRipples", rippleUniformBuffer)

            // 2. Аппаратное разрешение-независимое размытие вуали ДПДР
            applyCachedVeilBlur(state.dissociationVeilDensity, thermalTier)

            // 3. Uniform-ы переднего соматического слоя (Pass 2)
            foregroundShader.setFloatUniform("uResolution", wF, hF)
            foregroundShader.setFloatUniform("uTimeSec", timeF)
            foregroundShader.setFloatUniform(
                "uHorizonColorLin",
                state.horizonColorLinear[0],
                state.horizonColorLinear[1],
                state.horizonColorLinear[2]
            )
            foregroundShader.setFloatUniform(
                "uAccentOrbColorLin",
                state.accentOrbColorLinear[0],
                state.accentOrbColorLinear[1],
                state.accentOrbColorLinear[2]
            )
            foregroundShader.setFloatUniform(
                "uSunColorLin",
                state.sunColorLinear[0],
                state.sunColorLinear[1],
                state.sunColorLinear[2]
            )
            foregroundShader.setFloatUniform("uGravityShift", state.horizonGravityOffset)
            foregroundShader.setFloatUniform("uBreathAperture", state.breathAperture)
            foregroundShader.setFloatUniform("uRespWeight", state.respirationWeight)
            foregroundShader.setFloatUniform("uCardioPulse", state.cardioPulseEnvelope)
            foregroundShader.setFloatUniform("uCardioWeight", state.cardioBlendWeight)
            foregroundShader.setFloatUniform("uPeripheralSpread", state.peripheralAnchorSpread)
            foregroundShader.setFloatUniform("uPeripheralAlpha", state.peripheralAnchorAlpha)
            foregroundShader.setFloatUniform("uBilateralPos", state.bilateralX, state.bilateralY)
            foregroundShader.setFloatUniform("uBilateralVis", state.bilateralOrbVisibility)
            foregroundShader.setFloatUniform("uBilateralTurnPulse", state.bilateralTurnEdgePulse)
            foregroundShader.setFloatUniform("uSaccadeMix", state.saccadeBridgeMix)
            foregroundShader.setFloatUniform("uWaterReflectionWeight", state.waterReflectionWeight)
            foregroundShader.setFloatUniform("uTrailPoints", trailUniformBuffer)
            foregroundShader.setFloatUniform("uRipples", rippleUniformBuffer)
            foregroundShader.setFloatUniform("uTouchPos", state.activeTouchX, state.activeTouchY)
            foregroundShader.setFloatUniform("uTouchEnergy", state.touchEnergy)
            foregroundShader.setFloatUniform("uPalmWarmth", palmWarmth)
            foregroundShader.setFloatUniform("uSomaticAgency", state.somaticAgencyWeight)

            // 4. Запись RenderNodes и точная отправка на GPU к метке VSync
            val worldCanvas = worldNode.beginRecording(widthPx, heightPx)
            worldCanvas.drawRect(0f, 0f, wF, hF, worldPaint)
            worldNode.endRecording()

            val fgCanvas = foregroundNode.beginRecording(widthPx, heightPx)
            fgCanvas.drawRect(0f, 0f, wF, hF, foregroundPaint)
            foregroundNode.endRecording()

            val rootCanvas = rootNode.beginRecording(widthPx, heightPx)
            rootCanvas.drawRenderNode(worldNode)
            rootCanvas.drawRenderNode(foregroundNode)
            rootNode.endRecording()

            hardwareRenderer.createRenderRequest()
                .setVsyncTime(vsyncNanos)
                .setWaitForPresent(waitForPresent)
                .syncAndDraw()
        }

        private fun thermalOctaveCap(tier: ThermalGuardTier, requested: Float): Float = when (tier) {
            ThermalGuardTier.NOMINAL -> min(requested, 5.0f)
            ThermalGuardTier.WARM_THROTTLED if requested > 4.0f -> 4.0f
            ThermalGuardTier.SEVERE_PROTECT if requested > 3.0f -> 3.0f
            else -> requested
        }

        private fun applyCachedVeilBlur(veilDensity: Float, thermalTier: ThermalGuardTier) {
            val targetPx = if (veilDensity <= 0.025f) {
                0.0f
            } else {
                val resScale = (min(widthPx, heightPx).toFloat() / 1080.0f).coerceIn(0.75f, 1.48f)
                val maxBasePx = if (thermalTier == ThermalGuardTier.SEVERE_PROTECT) 6.5f else 13.0f
                (veilDensity * veilDensity * maxBasePx * resScale).coerceIn(0f, 20.0f)
            }

            val bucket = if (targetPx < 0.45f) {
                -1
            } else {
                ((targetPx / 0.5f).roundToInt() - 1).coerceIn(0, cachedBlurEffects.lastIndex)
            }
            if (bucket == lastAppliedBlurBucket) return

            lastAppliedBlurBucket = bucket
            if (bucket < 0) {
                worldNode.setRenderEffect(null)
            } else {
                worldNode.setRenderEffect(cachedBlurEffects[bucket])
            }
        }

        private fun packTrailBufferZeroGc(trailBuffer: BilateralTrailRingBuffer) {
            trailUniformBuffer.fill(0f)
            trailBuffer.forEachFromNewest { ageIndex, x, y, decayAlpha ->
                if (ageIndex < AgslSomaticForegroundShaders.TRAIL_CAPACITY) {
                    val base = ageIndex * 4
                    trailUniformBuffer[base] = x
                    trailUniformBuffer[base + 1] = y
                    trailUniformBuffer[base + 2] = decayAlpha
                    trailUniformBuffer[base + 3] = 0f
                }
            }
        }

        private fun packRippleBufferZeroGc(ripplePool: SomatosensoryRipplePool) {
            rippleUniformBuffer.fill(0f)
            ripplePool.forEachWave { slot, x, y, radiusProgress, alpha ->
                if (slot < AgslSomaticForegroundShaders.RIPPLE_CAPACITY) {
                    val base = slot * 4
                    rippleUniformBuffer[base] = x
                    rippleUniformBuffer[base + 1] = y
                    rippleUniformBuffer[base + 2] = radiusProgress
                    rippleUniformBuffer[base + 3] = alpha
                }
            }
        }
    }

    /**
     * Улучшенный резервный 2D-рендерер для Android 7.0–12 (API 24..32):
     * небо, солнце, 2 слоя горных хребтов с туманом, отражение в озере, дыхательная волна,
     * шлейф ЭМДР-сферы, тепло ладони и водные кольца.
     */
    private class LegacyCanvasFallbackBackend : FrameRendererBackend {
        private var holderRef: SurfaceHolder? = null
        private var widthPx: Int = 1
        private var heightPx: Int = 1

        private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val mountainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val mountainPath = Path()
        private val skyColors = IntArray(4)
        private val skyStops = floatArrayOf(0f, 0.48f, 0.54f, 1.0f)

        override fun attachSurface(holder: SurfaceHolder, width: Int, height: Int) {
            holderRef = holder
            widthPx = width.coerceAtLeast(1)
            heightPx = height.coerceAtLeast(1)
        }

        override fun resize(width: Int, height: Int) {
            widthPx = width.coerceAtLeast(1)
            heightPx = height.coerceAtLeast(1)
        }

        override fun detachSurface() {
            holderRef = null
        }

        override fun destroy() {
            holderRef = null
        }

        override fun renderFrame(
            state: FrameVisualState,
            trailBuffer: BilateralTrailRingBuffer,
            ripplePool: SomatosensoryRipplePool,
            antiTroxlerDriftX: Float,
            antiTroxlerDriftY: Float,
            palmWarmth: Float,
            thermalTier: ThermalGuardTier,
            vsyncNanos: Long,
            waitForPresent: Boolean
        ) {
            val h = holderRef ?: return
            if (!h.surface.isValid || widthPx <= 1 || heightPx <= 1) return

            val canvas: Canvas = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                h.lockHardwareCanvas()
            } else {
                h.lockCanvas()
            }) ?: return

            try {
                val wF = widthPx.toFloat()
                val hF = heightPx.toFloat()
                val minDim = min(wF, hF)
                val cx = wF * 0.5f

                val skyColor = linearToColorInt(state.skyColorLinear)
                val horColor = linearToColorInt(state.horizonColorLinear)
                val gndColor = linearToColorInt(state.groundColorLinear)
                val waterColor = linearToColorInt(state.waterDeepColorLinear)
                val sunColor = linearToColorInt(state.sunColorLinear)
                val orbColor = linearToColorInt(state.accentOrbColorLinear)

                val horizonY = hF * (0.5f - state.horizonGravityOffset - antiTroxlerDriftY * 0.2f)
                val horNorm = (horizonY / hF).coerceIn(0.20f, 0.80f)

                skyColors[0] = skyColor
                skyColors[1] = horColor
                skyColors[2] = horColor
                skyColors[3] = waterColor
                skyStops[1] = (horNorm - 0.03f).coerceAtLeast(0.05f)
                skyStops[2] = (horNorm + 0.03f).coerceAtMost(0.95f)

                skyPaint.shader = LinearGradient(0f, 0f, 0f, hF, skyColors, skyStops, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, wF, hF, skyPaint)

                // Солнечный ореол над горизонтом
                if (state.solarDiscIntensity > 0.03f) {
                    val sx = cx + state.sunAzimuthX * wF * 0.45f
                    val sy = horizonY - (state.sunElevationDeg / 45f) * hF * 0.55f
                    val sr = minDim * (0.18f + 0.22f * state.solarDiscIntensity)
                    orbPaint.shader = RadialGradient(
                        sx, sy, sr.coerceAtLeast(12f),
                        sunColor, Color.TRANSPARENT, Shader.TileMode.CLAMP
                    )
                    orbPaint.alpha = (state.solarDiscIntensity * 210f).roundToInt().coerceIn(0, 235)
                    canvas.drawCircle(sx, sy, sr, orbPaint)
                    orbPaint.shader = null
                }

                // 2 параллакс-слоя гор вдоль горизонта
                if (state.fractalVisibility > 0.05f) {
                    drawRidge(canvas, wF, hF, horizonY, 0.085f, 1.0f, state.gyroParallaxX * 2.4f, horColor, (state.fractalVisibility * 145f).roundToInt())
                    drawRidge(canvas, wF, hF, horizonY, 0.055f, 1.65f, state.gyroParallaxX * 4.5f, gndColor, (state.fractalVisibility * 225f).roundToInt())
                }

                // Дыхательная мембрана 0.1 Гц
                if (state.respirationWeight > 0.03f) {
                    val r = minDim * (0.12f + 0.25f * state.breathAperture)
                    orbPaint.shader = RadialGradient(
                        cx, horizonY, r.coerceAtLeast(8f),
                        horColor, Color.TRANSPARENT, Shader.TileMode.CLAMP
                    )
                    orbPaint.alpha = (state.respirationWeight * 165f).roundToInt().coerceIn(0, 255)
                    canvas.drawCircle(cx, horizonY, r, orbPaint)
                    orbPaint.shader = null
                }

                // Двусторонняя ЭМДР-сфера, шлейф и её отражение на воде
                if (state.bilateralOrbVisibility > 0.05f) {
                    val spanX = wF * 0.41f
                    trailBuffer.forEachFromNewest { ageIndex, x, y, decayAlpha ->
                        val tx = cx + x * spanX
                        val ty = horizonY - y * hF * 0.45f - minDim * 0.048f
                        val tr = minDim * (0.032f - ageIndex * 0.0012f).coerceAtLeast(0.010f)
                        orbPaint.color = orbColor
                        orbPaint.alpha = (decayAlpha * state.bilateralOrbVisibility * 95f).roundToInt().coerceIn(0, 120)
                        canvas.drawCircle(tx, ty, tr, orbPaint)
                    }

                    val bx = cx + state.bilateralX * spanX
                    val by = horizonY - state.bilateralY * hF * 0.45f - minDim * 0.048f
                    val orbR = minDim * 0.040f

                    orbPaint.color = orbColor
                    orbPaint.alpha = (state.bilateralOrbVisibility * 240f).roundToInt().coerceIn(0, 255)
                    canvas.drawCircle(bx, by, orbR, orbPaint)

                    // Отражение на водной глади
                    orbPaint.alpha = (state.bilateralOrbVisibility * state.waterReflectionWeight * 85f)
                        .roundToInt().coerceIn(0, 140)
                    canvas.drawCircle(bx, horizonY + minDim * 0.075f, orbR * 1.15f, orbPaint)
                }

                // Тепло ладони/пальца и водные кольца
                if (state.touchEnergy > 0.02f || palmWarmth > 0.02f) {
                    val tx = state.activeTouchX * wF
                    val ty = state.activeTouchY * hF
                    val tr = minDim * (0.08f + 0.09f * palmWarmth)
                    orbPaint.shader = RadialGradient(
                        tx, ty, tr.coerceAtLeast(10f),
                        orbColor, Color.TRANSPARENT, Shader.TileMode.CLAMP
                    )
                    orbPaint.alpha = ((state.touchEnergy * 90f + palmWarmth * 110f) * (0.4f + 0.6f * state.somaticAgencyWeight))
                        .roundToInt().coerceIn(0, 200)
                    canvas.drawCircle(tx, ty, tr, orbPaint)
                    orbPaint.shader = null
                }

                ringPaint.color = horColor
                ringPaint.strokeWidth = minDim * 0.006f
                ripplePool.forEachWave { _, x, y, progress, alpha ->
                    ringPaint.alpha = (alpha * 210f).roundToInt().coerceIn(0, 255)
                    canvas.drawCircle(x * wF, y * hF, progress * minDim * 0.48f, ringPaint)
                }
            } finally {
                h.unlockCanvasAndPost(canvas)
            }
        }

        private fun drawRidge(
            canvas: Canvas,
            wF: Float,
            hF: Float,
            horizonY: Float,
            heightScale: Float,
            freqScale: Float,
            phaseShift: Float,
            color: Int,
            alpha: Int
        ) {
            mountainPath.reset()
            mountainPath.moveTo(0f, horizonY)
            val steps = 28
            for (i in 0..steps) {
                val u = i.toFloat() / steps.toFloat()
                val ridge = (sin(u * 9.5f * freqScale + phaseShift) * 0.52f +
                    cos(u * 21.0f * freqScale - phaseShift * 0.7f) * 0.28f +
                    sin(u * 37.0f * freqScale) * 0.12f) * hF * heightScale
                mountainPath.lineTo(u * wF, horizonY - abs(ridge))
            }
            mountainPath.lineTo(wF, horizonY + 2f)
            mountainPath.close()
            mountainPaint.color = color
            mountainPaint.alpha = alpha.coerceIn(0, 255)
            canvas.drawPath(mountainPath, mountainPaint)
        }

        private fun linearToColorInt(lin: FloatArray): Int {
            fun comp(v: Float): Int {
                val c = v.coerceIn(0f, 1f)
                val s = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.toDouble().pow(1.0 / 2.4).toFloat() - 0.055f
                return (s * 255f).roundToInt().coerceIn(8, 255)
            }
            return Color.rgb(comp(lin[0]), comp(lin[1]), comp(lin[2]))
        }
    }
}