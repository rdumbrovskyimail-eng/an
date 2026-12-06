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
 * Без-GC синтезатор терапевтического стерео-аудио в реальном времени (48 000 Гц, 16-бит PCM + TPDF дизеринг).
 *
 * Особенности версии `an`:
 * 1) Двухканальный декоррелированный розовый шум 1/f (Paul Kellet) с медленным дыхательным фильтром
 *    и несоизмеримой волновой огибающей прибоя (полностью исключает слышимые повторы);
 * 2) Гармонический ЭМДР-тон (174 Гц + 261 Гц + 87 Гц + деликатный краевой отклик 348 Гц)
 *    с постоянно-мощностным стерео-панорамированием (cos/sin);
 * 3) Кристально мягкий водный обертон при скольжении пальцем по глади в 5-й фазе;
 * 4) Настоящий 1-LSB TPDF-дизеринг (треугольное распределение) перед 16-битным квантованием.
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
    @Volatile private var targetDuckedByFocus: Float = 1.0f
    @Volatile private var isPausedBySession: Boolean = true

    @Volatile private var workerRunning: Boolean = false
    private var workerThread: Thread? = null
    @Volatile private var audioTrack: AudioTrack? = null
    private var focusRequest: AudioFocusRequest? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> targetDuckedByFocus = 1.0f
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> targetDuckedByFocus = 0.25f
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS -> targetDuckedByFocus = 0.0f
        }
    }

    /**
     * Обновляется ровно 60 раз в секунду из главного цикла после расчёта физики и осциллятора.
     */
    fun pushFrameState(state: FrameVisualState) {
        targetOceanGain = state.audioOceanGain.coerceIn(0f, 1f)
        targetBreathAperture = state.breathAperture.coerceIn(0f, 1f)
        targetBilateralPan = state.audioBilateralPan.coerceIn(-0.90f, 0.90f)
        targetBilateralVisibility = state.bilateralOrbVisibility.coerceIn(0f, 1f)
        targetEdgePulse = state.bilateralTurnEdgePulse.coerceIn(0f, 1f)
        targetTouchHarmonicGain = state.audioTouchHarmonicGain.coerceIn(0f, 1f)
        targetTouchPan = ((state.activeTouchX - 0.5f) * 1.6f).coerceIn(-0.85f, 0.85f)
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
        requestFocus()
        isPausedBySession = false
    }

    fun stopAndRelease() {
        isPausedBySession = true
        workerRunning = false
        // Мягко будим AudioTrack, чтобы блокирующий write() не держал поток на выходе
        audioTrack?.let { tr ->
            runCatching {
                tr.pause()
                tr.flush()
            }
        }
        workerThread?.join(150L)
        workerThread = null
        releaseAudioTrack()
        abandonFocus()
    }

    private inline fun fillStereoFrameChunk(
        samples: ShortArray,
        stereoFrames: Int,
        sampleSynth: (frameIdx: Int) -> Long
    ) {
        for (i in 0 until stereoFrames) {
            val packed = sampleSynth(i)
            val leftShort = (packed shr 16).toShort()
            val rightShort = (packed and 0xFFFFL).toShort()
            val outIdx = i shl 1
            samples[outIdx] = leftShort
            samples[outIdx + 1] = rightShort
        }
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
            .setTransferMode(AudioTrack.TRANSFER_MODE_STREAM)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }

        val track = runCatching { builder.build() }.getOrNull() ?: return
        audioTrack = track
        runCatching { track.play() }.onFailure {
            releaseAudioTrack()
            return
        }

        val pcmChunk = ShortArray(FRAMES_PER_CHUNK * 2)

        // Состояние двухканального IIR розового шума (Paul Kellet)
        var b0L = 0f; var b1L = 0f; var b2L = 0f; var b3L = 0f; var b4L = 0f; var b5L = 0f; var b6L = 0f
        var b0R = 0f; var b1R = 0f; var b2R = 0f; var b3R = 0f; var b4R = 0f; var b5R = 0f; var b6R = 0f
        var lpOceanL = 0f
        var lpOceanR = 0f

        // Фазы гармонического ЭМДР-тона и водного касания
        var phaseFund = 0.0
        var phaseFifth = 0.0
        var phaseSub = 0.0
        var phaseOctave = 0.0
        var phaseWaterA = 0.0
        var phaseWaterB = 0.0
        var phaseSurfSwell = 0.0

        val dtFund = 174.0 / sampleRate.toDouble()
        val dtFifth = 261.0 / sampleRate.toDouble()
        val dtSub = 87.0 / sampleRate.toDouble()
        val dtOctave = 348.0 / sampleRate.toDouble()
        val dtWaterA = 392.0 / sampleRate.toDouble()
        val dtWaterB = 523.25 / sampleRate.toDouble()
        val dtSurfSwell = 0.037 / sampleRate.toDouble() // Медленный ~27-секундный природный прилив

        var smoothMaster = 0f
        var smoothOcean = 0f
        var smoothBreath = 0f
        var smoothPan = 0f
        var smoothBlsVis = 0f
        var smoothEdge = 0f
        var smoothTouchHarm = 0f
        var smoothTouchPan = 0f
        val paramSmoothCoeff = 1.0f - exp((-2.0 * PI * 18.0 / sampleRate).toDouble()).toFloat()

        // Два независимых Xorshift32 PRNG для стерео и TPDF-дизеринга
        var rngStateL = 0x5A17C931
        var rngStateR = 0x2F84D1B7

        while (workerRunning) {
            val activeProfile = profile
            val desiredMaster = when (activeProfile) {
                AudioComfortProfile.MUTED -> 0.0f
                else if isPausedBySession -> 0.0f // Kotlin 2.2 guard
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

            val silentMode = desiredMaster < 0.0005f && smoothMaster < 0.0005f
            if (silentMode) {
                pcmChunk.fill(0)
                val written = track.write(pcmChunk, 0, pcmChunk.size, AudioTrack.WRITE_BLOCKING)
                if (written < 0) break
                continue
            }

            fillStereoFrameChunk(pcmChunk, FRAMES_PER_CHUNK) { _ ->
                if (!workerRunning) break // Kotlin 2.2 non-local break

                smoothMaster += (desiredMaster - smoothMaster) * paramSmoothCoeff
                smoothOcean += (desOcean - smoothOcean) * paramSmoothCoeff
                smoothBreath += (desBreath - smoothBreath) * paramSmoothCoeff
                smoothPan += (desPan - smoothPan) * paramSmoothCoeff
                smoothBlsVis += (desBlsVis - smoothBlsVis) * paramSmoothCoeff
                smoothEdge += (desEdge - smoothEdge) * paramSmoothCoeff
                smoothTouchHarm += (desTouchHarm - smoothTouchHarm) * paramSmoothCoeff
                smoothTouchPan += (desTouchPan - smoothTouchPan) * paramSmoothCoeff

                // 1. Декоррелированный белый шум (-1..+1) для левого и правого каналов
                rngStateL = rngStateL xor (rngStateL shl 13)
                rngStateL = rngStateL xor (rngStateL ushr 17)
                rngStateL = rngStateL xor (rngStateL shl 5)
                val wL = rngStateL.toFloat() * INV_INT32_MAX

                rngStateR = rngStateR xor (rngStateR shl 13)
                rngStateR = rngStateR xor (rngStateR ushr 17)
                rngStateR = rngStateR xor (rngStateR shl 5)
                val wR = rngStateR.toFloat() * INV_INT32_MAX

                // 2. Розовый шум 1/f (Paul Kellet) + дыхательный и природно-волновой LFO прибоя
                b0L = 0.99886f * b0L + wL * 0.0555179f
                b1L = 0.99332f * b1L + wL * 0.0750759f
                b2L = 0.96900f * b2L + wL * 0.1538520f
                b3L = 0.86650f * b3L + wL * 0.3104856f
                b4L = 0.55000f * b4L + wL * 0.5329522f
                b5L = -0.7616f * b5L - wL * 0.0168980f
                val pinkL = (b0L + b1L + b2L + b3L + b4L + b5L + b6L + wL * 0.5362f) * 0.085f
                b6L = wL * 0.115926f

                b0R = 0.99886f * b0R + wR * 0.0555179f
                b1R = 0.99332f * b1R + wR * 0.0750759f
                b2R = 0.96900f * b2R + wR * 0.1538520f
                b3R = 0.86650f * b3R + wR * 0.3104856f
                b4R = 0.55000f * b4R + wR * 0.5329522f
                b5R = -0.7616f * b5R - wR * 0.0168980f
                val pinkR = (b0R + b1R + b2R + b3R + b4R + b5R + b6R + wR * 0.5362f) * 0.085f
                b6R = wR * 0.115926f

                val oceanRawL = pinkL * 0.82f + pinkR * 0.18f
                val oceanRawR = pinkR * 0.82f + pinkL * 0.18f

                phaseSurfSwell = (phaseSurfSwell + dtSurfSwell) % 1.0
                val slowSwell = 0.5f + 0.5f * sin(2.0 * PI * phaseSurfSwell).toFloat()

                val cutoffHz = 290.0 + 460.0 * smoothBreath.toDouble() + 120.0 * slowSwell.toDouble()
                val lpAlpha = (1.0 - exp(-2.0 * PI * cutoffHz / sampleRate.toDouble())).toFloat()
                lpOceanL += (oceanRawL - lpOceanL) * lpAlpha
                lpOceanR += (oceanRawR - lpOceanR) * lpAlpha

                val surfLevel = smoothOcean * (0.64f + 0.28f * smoothBreath + 0.08f * slowSwell)

                // 3. Терапевтический двусторонний ЭМДР-тон (174 Гц + 261 Гц + 87 Гц)
                phaseFund = (phaseFund + dtFund) % 1.0
                phaseFifth = (phaseFifth + dtFifth) % 1.0
                phaseSub = (phaseSub + dtSub) % 1.0
                phaseOctave = (phaseOctave + dtOctave) % 1.0

                val toneSample = if (smoothBlsVis > 0.002f) {
                    val s1 = sin(2.0 * PI * phaseFund).toFloat()
                    val s2 = sin(2.0 * PI * phaseFifth).toFloat()
                    val sSub = sin(2.0 * PI * phaseSub).toFloat()
                    val sOct = sin(2.0 * PI * phaseOctave).toFloat()
                    val edgeBoost = 1.0f + 0.45f * smoothEdge
                    val octShimmer = 0.08f * smoothEdge * sOct
                    ((s1 * 0.60f + s2 * 0.22f + sSub * 0.16f + octShimmer) * 0.135f * smoothBlsVis * edgeBoost)
                } else {
                    0.0f
                }

                // 4. Кристаллический отклик касания водной глади в 5-й фазе
                phaseWaterA = (phaseWaterA + dtWaterA) % 1.0
                phaseWaterB = (phaseWaterB + dtWaterB) % 1.0
                val touchChime = if (smoothTouchHarm > 0.003f) {
                    val wA = sin(2.0 * PI * phaseWaterA).toFloat()
                    val wB = sin(2.0 * PI * phaseWaterB).toFloat()
                    (wA * 0.65f + wB * 0.35f) * 0.055f * smoothTouchHarm
                } else {
                    0.0f
                }

                // Постоянно-мощностное стерео-панорамирование
                val panAngle = ((smoothPan + 1.0f) * 0.25f * PI.toFloat()).coerceIn(0.0f, HALF_PI_F)
                val panGainL = cos(panAngle)
                val panGainR = sin(panAngle)

                val touchPanAngle = ((smoothTouchPan + 1.0f) * 0.25f * PI.toFloat()).coerceIn(0.0f, HALF_PI_F)
                val touchGainL = cos(touchPanAngle)
                val touchGainR = sin(touchPanAngle)

                val outL = tanh(
                    ((lpOceanL * surfLevel + toneSample * panGainL + touchChime * touchGainL) * smoothMaster).toDouble()
                ).toFloat()
                val outR = tanh(
                    ((lpOceanR * surfLevel + toneSample * panGainR + touchChime * touchGainR) * smoothMaster).toDouble()
                ).toFloat()

                // 5. Настоящий 1-LSB TPDF-дизеринг (треугольное распределение (wL - wR)*0.5 в [-1, +1] LSB)
                val tpdf = (wL - wR) * 0.5f
                val qL = (outL * 32766.0f + tpdf).roundToInt().coerceIn(-32767, 32767) and 0xFFFF
                val qR = (outR * 32766.0f - tpdf).roundToInt().coerceIn(-32767, 32767) and 0xFFFF
                (qL.toLong() shl 16) or qR.toLong()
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
        val track = audioTrack ?: return
        audioTrack = null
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
        private const val FRAMES_PER_CHUNK = 512 // ~10.67 мс на буфер
        private const val INV_INT32_MAX = 1.0f / 2147483648.0f
        private const val HALF_PI_F = (PI / 2.0).toFloat()
    }
}