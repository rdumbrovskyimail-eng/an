package an.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import an.core.FrameVisualState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

enum class AudioComfortProfile(val masterGain: Float, val labelRu: String) {
    MUTED(0.0f, "Без звука"),
    SOFT_OCEAN_ONLY(0.55f, "Только тёплый океан (1/f)"),
    FULL_BILATERAL_IMMERSION(0.82f, "Океан + двусторонний тон (рекоменд. в наушниках)")
}

/**
 * Без-GC пространственный синтезатор терапевтического стерео-аудио в реальном времени
 * (48 000 Гц, 16-бит PCM + TPDF дизеринг):
 *  - Розовый шум 1/f с 2-каскадным тёплым фильтром прибоя, синхронизированным с дыханием 0.1 Гц;
 *  - Бинауральное панорамирование ЭМДР-тона и водных откликов: ILD + дробная ITD-задержка (~0.65 мс)
 *    + мягкое затенение головы (head-shadow LPF) на противоположном ухе (Sudre et al., 2024);
 *  - Чистые натуральные гармоники от F3 (174 Гц) без диссонансов;
 *  - Плавный безщелчковый fade-in / fade-out и сон AudioTrack в режиме паузы.
 */
class BilateralAcousticEngine(
    context: Context,
    @Volatile var profile: AudioComfortProfile = AudioComfortProfile.FULL_BILATERAL_IMMERSION
) {
    private val appContext: Context = context.applicationContext
    private val audioManager: AudioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Volatile private var targetOceanGain: Float = 0.12f
    @Volatile private var targetBreathAperture: Float = 0.0f
    @Volatile private var targetBilateralPan: Float = 0.0f
    @Volatile private var targetBilateralVisibility: Float = 0.0f
    @Volatile private var targetEdgePulse: Float = 0.0f
    @Volatile private var targetTouchHarmonicGain: Float = 0.0f
    @Volatile private var targetTouchPan: Float = 0.0f
    @Volatile private var targetTouchPitchNorm: Float = 0.5f
    @Volatile private var targetDuckedByFocus: Float = 1.0f
    @Volatile private var isPausedBySession: Boolean = true

    @Volatile private var workerRunning: Boolean = false
    private var workerThread: Thread? = null
    private val trackLock = Any()
    private var audioTrack: AudioTrack? = null
    private var focusRequest: AudioFocusRequest? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> targetDuckedByFocus = 1.0f
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> targetDuckedByFocus = 0.25f
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS -> targetDuckedByFocus = 0.0f
        }
    }

    fun pushFrameState(state: FrameVisualState) {
        targetOceanGain = state.audioOceanGain.coerceIn(0f, 1f)
        targetBreathAperture = state.breathAperture.coerceIn(0f, 1f)
        targetBilateralPan = state.audioBilateralPan.coerceIn(-0.90f, 0.90f)
        targetBilateralVisibility = state.bilateralOrbVisibility.coerceIn(0f, 1f)
        targetEdgePulse = state.bilateralTurnEdgePulse.coerceIn(0f, 1f)
        targetTouchHarmonicGain = state.audioTouchHarmonicGain.coerceIn(0f, 1f)
        targetTouchPan = ((state.activeTouchX - 0.5f) * 1.65f).coerceIn(-0.88f, 0.88f)
        targetTouchPitchNorm = (1.0f - state.activeTouchY).coerceIn(0f, 1f)
    }

    fun startEngine() {
        if (workerRunning) {
            isPausedBySession = false
            return
        }
        requestFocus()
        isPausedBySession = false
        workerRunning = true
        val thread = Thread(::audioSynthesisLoop, "An_Thera60_AudioDSP")
        workerThread = thread
        thread.start()
    }

    fun pauseEngine() {
        isPausedBySession = true
    }

    fun resumeEngine() {
        if (!workerRunning) {
            startEngine()
            return
        }
        requestFocus()
        isPausedBySession = false
    }

    fun stopAndRelease() {
        isPausedBySession = true
        workerRunning = false
        val activeTrack = synchronized(trackLock) { audioTrack }
        activeTrack?.let { tr ->
            runCatching {
                tr.pause()
                tr.flush()
            }
        }
        workerThread?.interrupt()
        workerThread?.join(200L)
        workerThread = null
        releaseAudioTrack()
        abandonFocus()
    }

    private fun readFractionalDelay(ring: FloatArray, writeIdx: Int, delaySamples: Float): Float {
        val d = delaySamples.coerceIn(1.0f, MAX_DELAY_LIMIT)
        val intDelay = d.toInt()
        val frac = d - intDelay.toFloat()
        val idxA = (writeIdx - intDelay) and DELAY_MASK
        val idxB = (writeIdx - intDelay - 1) and DELAY_MASK
        return ring[idxA] * (1.0f - frac) + ring[idxB] * frac
    }

    private fun audioSynthesisLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)

        val sampleRate = SAMPLE_RATE_HZ
        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val targetBytes = max(minBufBytes, FRAMES_PER_CHUNK * 4 * 2)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()

        val builder = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(targetBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }

        val track = runCatching { builder.build() }.getOrNull()
        if (track == null) {
            workerRunning = false
            abandonFocus()
            return
        }

        synchronized(trackLock) {
            audioTrack = track
        }

        val playStarted = runCatching { track.play() }.isSuccess
        if (!playStarted) {
            workerRunning = false
            releaseAudioTrack()
            abandonFocus()
            return
        }

        var isTrackActivelyPlaying = true
        val pcmChunk = ShortArray(FRAMES_PER_CHUNK * 2)

        // Предвыделенные кольцевые буферы ITD-задержки (64 сэмпла, 0 аллокаций в цикле)
        val orbDelayRing = FloatArray(DELAY_RING_SIZE)
        val touchDelayRing = FloatArray(DELAY_RING_SIZE)
        var delayWriteIdx = 0

        // Состояния 1/f фильтров Пауля Келлетта (левый/правый некоррелированный океан)
        var b0L = 0f; var b1L = 0f; var b2L = 0f; var b3L = 0f; var b4L = 0f; var b5L = 0f; var b6L = 0f
        var b0R = 0f; var b1R = 0f; var b2R = 0f; var b3R = 0f; var b4R = 0f; var b5R = 0f; var b6R = 0f

        // 2-каскадные фильтры прибоя + мягкий DC-блокер (~28 Гц)
        var lpOcean1L = 0f; var lpOcean2L = 0f
        var lpOcean1R = 0f; var lpOcean2R = 0f
        var dcPrevInL = 0f; var dcPrevOutL = 0f
        var dcPrevInR = 0f; var dcPrevOutR = 0f

        // Контралатеральные head-shadow LPF состояния для ЭМДР-сферы
        var headShadowL = 0f
        var headShadowR = 0f

        // Фазы осцилляторов чистого натурального строя (корень F3 = 174 Гц)
        var phaseFund = 0.0
        var phaseFifth = 0.0
        var phaseSub = 0.0
        var phaseOctave = 0.0
        var phaseNinth = 0.0
        var phaseWaterA = 0.0
        var phaseWaterB = 0.0
        var phaseWaterC = 0.0
        var phaseSurfSwellA = 0.0
        var phaseSurfSwellB = 0.0

        val dtFund = 174.0 / sampleRate.toDouble()
        val dtFifth = 261.0 / sampleRate.toDouble()   // 174 * 3/2
        val dtSub = 87.0 / sampleRate.toDouble()      // 174 / 2
        val dtOctave = 348.0 / sampleRate.toDouble()  // 174 * 2
        val dtNinth = 391.5 / sampleRate.toDouble()   // 174 * 9/4 (тёплая нона при развороте)
        val dtWaterBaseA = 391.5 / sampleRate.toDouble()
        val dtWaterBaseB = 522.0 / sampleRate.toDouble() // 174 * 3
        val dtWaterBaseC = 696.0 / sampleRate.toDouble() // 174 * 4
        val dtSurfSwellA = 0.037 / sampleRate.toDouble()
        val dtSurfSwellB = 0.061 / sampleRate.toDouble()

        var smoothMaster = 0f
        var smoothOcean = 0f
        var smoothBreath = 0f
        var smoothPan = 0f
        var smoothBlsVis = 0f
        var smoothEdgeEnv = 0f
        var smoothTouchHarm = 0f
        var smoothTouchPan = 0f
        var smoothTouchPitch = 0.5f

        val paramSmoothCoeff = 1.0f - exp((-2.0 * PI * 16.0 / sampleRate).toDouble()).toFloat()
        val edgeAttackCoeff = 1.0f - exp((-2.0 * PI * 28.0 / sampleRate).toDouble()).toFloat()
        val edgeDecayCoeff = 1.0f - exp((-2.0 * PI * 2.8 / sampleRate).toDouble()).toFloat()
        val dcCoeff = 1.0f - (2.0 * PI * 28.0 / sampleRate.toDouble()).toFloat()

        var rngStateL = 0x5A17C931
        var rngStateR = 0x2F84D1B7

        while (workerRunning) {
            val activeProfile = profile
            val desiredMaster = when {
                activeProfile == AudioComfortProfile.MUTED -> 0.0f
                isPausedBySession -> 0.0f
                else -> activeProfile.masterGain * targetDuckedByFocus
            }

            val desOcean = targetOceanGain
            val desBreath = targetBreathAperture
            val desPan = targetBilateralPan
            val desBlsVis = if (activeProfile == AudioComfortProfile.FULL_BILATERAL_IMMERSION) {
                targetBilateralVisibility
            } else {
                0.0f
            }
            val desEdge = targetEdgePulse
            val desTouchHarm = if (activeProfile == AudioComfortProfile.MUTED) 0f else targetTouchHarmonicGain
            val desTouchPan = targetTouchPan
            val desTouchPitch = targetTouchPitchNorm

            // Энергоэффективный безщелчковый сон AudioTrack после полного затухания fade-out
            val silentMode = desiredMaster < 0.0004f && smoothMaster < 0.0004f
            if (silentMode) {
                if (isTrackActivelyPlaying) {
                    runCatching {
                        track.pause()
                        track.flush()
                    }
                    isTrackActivelyPlaying = false
                    smoothMaster = 0f
                }
                try {
                    Thread.sleep(16L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            if (!isTrackActivelyPlaying) {
                val resumedOk = runCatching { track.play() }.isSuccess
                if (!resumedOk) break
                isTrackActivelyPlaying = true
            }

            for (i in 0 until FRAMES_PER_CHUNK) {
                smoothMaster += (desiredMaster - smoothMaster) * paramSmoothCoeff
                smoothOcean += (desOcean - smoothOcean) * paramSmoothCoeff
                smoothBreath += (desBreath - smoothBreath) * paramSmoothCoeff
                smoothPan += (desPan - smoothPan) * paramSmoothCoeff
                smoothBlsVis += (desBlsVis - smoothBlsVis) * paramSmoothCoeff
                smoothTouchHarm += (desTouchHarm - smoothTouchHarm) * paramSmoothCoeff
                smoothTouchPan += (desTouchPan - smoothTouchPan) * paramSmoothCoeff
                smoothTouchPitch += (desTouchPitch - smoothTouchPitch) * paramSmoothCoeff

                // Асимметричная огибающая акустического якоря на разворотах (мягкая атака + протяжённый колокольный хвост)
                val edgeCoeff = if (desEdge > smoothEdgeEnv) edgeAttackCoeff else edgeDecayCoeff
                smoothEdgeEnv += (desEdge - smoothEdgeEnv) * edgeCoeff

                // 1. Двухканальный генератор розового шума 1/f (Xorshift32 + фильтр Келлетта)
                rngStateL = rngStateL xor (rngStateL shl 13)
                rngStateL = rngStateL xor (rngStateL ushr 17)
                rngStateL = rngStateL xor (rngStateL shl 5)
                val wL = rngStateL.toFloat() * INV_INT32_MAX

                rngStateR = rngStateR xor (rngStateR shl 13)
                rngStateR = rngStateR xor (rngStateR ushr 17)
                rngStateR = rngStateR xor (rngStateR shl 5)
                val wR = rngStateR.toFloat() * INV_INT32_MAX

                b0L = 0.99886f * b0L + wL * 0.0555179f
                b1L = 0.99332f * b1L + wL * 0.0750759f
                b2L = 0.96900f * b2L + wL * 0.1538520f
                b3L = 0.86650f * b3L + wL * 0.3104856f
                b4L = 0.55000f * b4L + wL * 0.5329522f
                b5L = -0.7616f * b5L - wL * 0.0168980f
                val pinkL = (b0L + b1L + b2L + b3L + b4L + b5L + b6L + wL * 0.5362f) * 0.088f
                b6L = wL * 0.115926f

                b0R = 0.99886f * b0R + wR * 0.0555179f
                b1R = 0.99332f * b1R + wR * 0.0750759f
                b2R = 0.96900f * b2R + wR * 0.1538520f
                b3R = 0.86650f * b3R + wR * 0.3104856f
                b4R = 0.55000f * b4R + wR * 0.5329522f
                b5R = -0.7616f * b5R - wR * 0.0168980f
                val pinkR = (b0R + b1R + b2R + b3R + b4R + b5R + b6R + wR * 0.5362f) * 0.088f
                b6R = wR * 0.115926f

                // Пространственное перекрестное смешение прибоя
                val oceanRawL = pinkL * 0.80f + pinkR * 0.20f
                val oceanRawR = pinkR * 0.80f + pinkL * 0.20f

                // 2. Двухволновой прибой + 2-полюсный тёплый фильтр нижних частот, ведомый дыханием 0.1 Гц
                phaseSurfSwellA = (phaseSurfSwellA + dtSurfSwellA) % 1.0
                phaseSurfSwellB = (phaseSurfSwellB + dtSurfSwellB) % 1.0
                val swellA = 0.5f + 0.5f * sin(TWO_PI_D * phaseSurfSwellA).toFloat()
                val swellB = 0.5f + 0.5f * cos(TWO_PI_D * phaseSurfSwellB).toFloat()
                val naturalSwell = swellA * 0.65f + swellB * 0.35f

                val cutoffHz = 240.0 + 440.0 * smoothBreath.toDouble() + 140.0 * naturalSwell.toDouble()
                val lpAlpha = (1.0 - exp(-TWO_PI_D * cutoffHz / sampleRate.toDouble())).toFloat()

                lpOcean1L += (oceanRawL - lpOcean1L) * lpAlpha
                lpOcean2L += (lpOcean1L - lpOcean2L) * lpAlpha
                lpOcean1R += (oceanRawR - lpOcean1R) * lpAlpha
                lpOcean2R += (lpOcean1R - lpOcean2R) * lpAlpha

                // Лёгкий пространственный перекат волны (лево <-> право) и удаление sub-DC
                val surfPanWave = 0.08f * sin(TWO_PI_D * phaseSurfSwellA).toFloat()
                val surfGainL = smoothOcean * (0.66f + 0.26f * smoothBreath + 0.10f * naturalSwell) * (1.0f - surfPanWave)
                val surfGainR = smoothOcean * (0.66f + 0.26f * smoothBreath + 0.10f * naturalSwell) * (1.0f + surfPanWave)

                val surfPreL = lpOcean2L * surfGainL
                val surfPreR = lpOcean2R * surfGainR
                val surfCleanL = surfPreL - dcPrevInL + dcCoeff * dcPrevOutL
                dcPrevInL = surfPreL; dcPrevOutL = surfCleanL
                val surfCleanR = surfPreR - dcPrevInR + dcCoeff * dcPrevOutR
                dcPrevInR = surfPreR; dcPrevOutR = surfCleanR

                // 3. ЭМДР двусторонний гармонический тон (F3 натуральный строй) + бинауральный ITD + head-shadow
                phaseFund = (phaseFund + dtFund) % 1.0
                phaseFifth = (phaseFifth + dtFifth) % 1.0
                phaseSub = (phaseSub + dtSub) % 1.0
                phaseOctave = (phaseOctave + dtOctave) % 1.0
                phaseNinth = (phaseNinth + dtNinth) % 1.0

                val monoOrbTone = if (smoothBlsVis > 0.002f) {
                    val s1 = sin(TWO_PI_D * phaseFund).toFloat()
                    val s2 = sin(TWO_PI_D * phaseFifth).toFloat()
                    val sSub = sin(TWO_PI_D * phaseSub).toFloat()
                    val sOct = sin(TWO_PI_D * phaseOctave).toFloat()
                    val sNinth = sin(TWO_PI_D * phaseNinth).toFloat()

                    val edgeBoost = 1.0f + 0.42f * smoothEdgeEnv
                    val bellShimmer = (0.06f * sOct + 0.05f * sNinth) * smoothEdgeEnv
                    (s1 * 0.56f + s2 * 0.24f + sSub * 0.14f + bellShimmer) * 0.135f * smoothBlsVis * edgeBoost
                } else {
                    0.0f
                }

                orbDelayRing[delayWriteIdx] = monoOrbTone

                // Межушная временная задержка (ITD): ~31 сэмпл (0.646 мс) при крайнем отклонении
                val itdShift = smoothPan * MAX_ITD_SAMPLES
                val delayL = if (itdShift > 0f) 1.0f + itdShift else 1.0f
                val delayR = if (itdShift < 0f) 1.0f - itdShift else 1.0f

                val orbDelayedL = readFractionalDelay(orbDelayRing, delayWriteIdx, delayL)
                val orbDelayedR = readFractionalDelay(orbDelayRing, delayWriteIdx, delayR)

                // Дифракционное затенение головы (head-shadow LPF) на противоположном ухе
                val shadowAmtL = max(0f, smoothPan)
                val shadowAmtR = max(0f, -smoothPan)
                val shadowCutL = 2400.0 - shadowAmtL.toDouble() * 1750.0
                val shadowCutR = 2400.0 - shadowAmtR.toDouble() * 1750.0
                val shadowAlphaL = (1.0 - exp(-TWO_PI_D * shadowCutL / sampleRate.toDouble())).toFloat()
                val shadowAlphaR = (1.0 - exp(-TWO_PI_D * shadowCutR / sampleRate.toDouble())).toFloat()

                headShadowL += (orbDelayedL - headShadowL) * shadowAlphaL
                headShadowR += (orbDelayedR - headShadowR) * shadowAlphaR
                val orbShapedL = orbDelayedL * (1.0f - shadowAmtL * 0.65f) + headShadowL * (shadowAmtL * 0.65f)
                val orbShapedR = orbDelayedR * (1.0f - shadowAmtR * 0.65f) + headShadowR * (shadowAmtR * 0.65f)

                val panAngle = ((smoothPan + 1.0f) * 0.25f * PI.toFloat()).coerceIn(0.0f, HALF_PI_F)
                val panGainL = cos(panAngle)
                val panGainR = sin(panAngle)

                // 4. Интерактивный водный отклик касания (пентатоническая гармония F + ITD)
                val pitchMod = 0.92 + 0.16 * smoothTouchPitch.toDouble()
                phaseWaterA = (phaseWaterA + dtWaterBaseA * pitchMod) % 1.0
                phaseWaterB = (phaseWaterB + dtWaterBaseB * pitchMod) % 1.0
                phaseWaterC = (phaseWaterC + dtWaterBaseC * pitchMod) % 1.0

                val monoTouchTone = if (smoothTouchHarm > 0.002f) {
                    val wA = sin(TWO_PI_D * phaseWaterA).toFloat()
                    val wB = sin(TWO_PI_D * phaseWaterB).toFloat()
                    val wC = sin(TWO_PI_D * phaseWaterC).toFloat()
                    (wA * 0.56f + wB * 0.30f + wC * 0.14f) * 0.058f * smoothTouchHarm
                } else {
                    0.0f
                }

                touchDelayRing[delayWriteIdx] = monoTouchTone
                val touchItd = smoothTouchPan * (MAX_ITD_SAMPLES * 0.85f)
                val touchDelL = if (touchItd > 0f) 1.0f + touchItd else 1.0f
                val touchDelR = if (touchItd < 0f) 1.0f - touchItd else 1.0f

                val touchSampleL = readFractionalDelay(touchDelayRing, delayWriteIdx, touchDelL)
                val touchSampleR = readFractionalDelay(touchDelayRing, delayWriteIdx, touchDelR)

                val touchPanAngle = ((smoothTouchPan + 1.0f) * 0.25f * PI.toFloat()).coerceIn(0.0f, HALF_PI_F)
                val touchGainL = cos(touchPanAngle)
                val touchGainR = sin(touchPanAngle)

                delayWriteIdx = (delayWriteIdx + 1) and DELAY_MASK

                // 5. Мягкий аналоговый сатуратор (tanh) + треугольный дизеринг (TPDF)
                val outL = tanh(
                    ((surfCleanL + orbShapedL * panGainL + touchSampleL * touchGainL) * smoothMaster).toDouble()
                ).toFloat()
                val outR = tanh(
                    ((surfCleanR + orbShapedR * panGainR + touchSampleR * touchGainR) * smoothMaster).toDouble()
                ).toFloat()

                val tpdf = (wL - wR) * 0.5f
                val qL = (outL * 32766.0f + tpdf).roundToInt().coerceIn(-32767, 32767).toShort()
                val qR = (outR * 32766.0f - tpdf).roundToInt().coerceIn(-32767, 32767).toShort()
                val outIdx = i shl 1
                pcmChunk[outIdx] = qL
                pcmChunk[outIdx + 1] = qR
            }

            if (!workerRunning) break
            val res = track.write(pcmChunk, 0, pcmChunk.size, AudioTrack.WRITE_BLOCKING)
            if (res < 0) break
        }

        releaseAudioTrack()
    }

    private fun requestFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusListener)
        }
    }

    private fun releaseAudioTrack() {
        val track = synchronized(trackLock) {
            val current = audioTrack
            audioTrack = null
            current
        } ?: return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
            }
            track.stop()
            track.release()
        }
    }

    companion object {
        private const val SAMPLE_RATE_HZ = 48_000
        private const val FRAMES_PER_CHUNK = 512
        private const val DELAY_RING_SIZE = 64
        private const val DELAY_MASK = DELAY_RING_SIZE - 1
        private const val MAX_ITD_SAMPLES = 31.0f // ~0.646 мс @ 48 кГц
        private const val MAX_DELAY_LIMIT = (DELAY_RING_SIZE - 2).toFloat()
        private const val INV_INT32_MAX = 1.0f / 2147483648.0f
        private const val TWO_PI_D = 2.0 * PI
        private const val HALF_PI_F = (PI / 2.0).toFloat()
    }
}