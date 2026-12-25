package io.focussound.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Per-channel mixer configuration.
 */
data class TrackMixState(
    val channelId: SoundChannelId,
    val volume: Float = 0f,
    val muted: Boolean = false,
) {
    val effectiveVolume: Float
        get() = if (muted) 0f else sanitizeFinite(volume, 0f).coerceIn(0f, 1f)
}

/**
 * Shape used by [FadeEnvelope] during gain transitions.
 */
enum class FadeCurve {
    LINEAR,
    COSINE,
}

/**
 * Sample-accurate fade-in / fade-out gain envelope.
 * Used for click-free start/stop ramps and smooth sleep countdown fade-out curves.
 */
class FadeEnvelope(
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    initialGain: Float = 1f,
) {
    init {
        require(sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE) { "Invalid sampleRate: $sampleRate" }
    }

    @Volatile
    private var currentGain: Double = sanitizeFinite(initialGain, 1f).coerceIn(0f, 1f).toDouble()
    private var startGain: Double = currentGain
    private var targetGain: Double = currentGain
    private var totalSamples: Long = 0L
    private var elapsedSamples: Long = 0L
    private var curve: FadeCurve = FadeCurve.COSINE
    private var active: Boolean = false

    val gain: Float
        get() = currentGain.toFloat()

    val isActive: Boolean
        get() = active

    @Synchronized
    fun setImmediate(gain: Float) {
        val clamped = sanitizeFinite(gain, currentGain.toFloat()).coerceIn(0f, 1f).toDouble()
        currentGain = clamped
        startGain = clamped
        targetGain = clamped
        totalSamples = 0L
        elapsedSamples = 0L
        active = false
    }

    @Synchronized
    fun startFadeTo(
        target: Float,
        durationSeconds: Float,
        curve: FadeCurve = FadeCurve.COSINE,
    ) {
        val clampedTarget = sanitizeFinite(target, targetGain.toFloat()).coerceIn(0f, 1f).toDouble()
        if (!durationSeconds.isFinite() || durationSeconds <= 0f) {
            setImmediate(clampedTarget.toFloat())
            return
        }
        startGain = currentGain
        targetGain = clampedTarget
        val computedSamples = (durationSeconds.toDouble() * sampleRate).toLong()
        totalSamples = computedSamples.coerceAtLeast(1L)
        elapsedSamples = 0L
        this.curve = curve
        active = true
    }

    fun startFadeIn(durationSeconds: Float = 1.5f, curve: FadeCurve = FadeCurve.COSINE) {
        startFadeTo(target = 1f, durationSeconds = durationSeconds, curve = curve)
    }

    fun startFadeOut(durationSeconds: Float = 60f, curve: FadeCurve = FadeCurve.COSINE) {
        startFadeTo(target = 0f, durationSeconds = durationSeconds, curve = curve)
    }

    /**
     * Advances the envelope by one audio frame and returns the multiplier in [0f, 1f].
     */
    @Synchronized
    fun nextGain(): Float {
        return advanceSampleLocked()
    }

    /**
     * Fills [outGains] with [frameCount] sample-accurate gain multipliers under a single lock
     * acquisition per buffer instead of acquiring a monitor lock on every audio sample.
     */
    @Synchronized
    fun fillBlock(outGains: FloatArray, frameCount: Int) {
        if (!active || totalSamples <= 0L) {
            outGains.fill(currentGain.toFloat(), 0, frameCount)
            return
        }
        for (i in 0 until frameCount) {
            outGains[i] = advanceSampleLocked()
        }
    }

    private fun advanceSampleLocked(): Float {
        if (!active || totalSamples <= 0L) {
            return currentGain.toFloat()
        }
        elapsedSamples++
        val t = (elapsedSamples.toDouble() / totalSamples.toDouble()).coerceIn(0.0, 1.0)
        val shaped = when (curve) {
            FadeCurve.LINEAR -> t
            FadeCurve.COSINE -> 0.5 - 0.5 * cos(PI * t)
        }
        currentGain = startGain + (targetGain - startGain) * shaped
        if (elapsedSamples >= totalSamples) {
            currentGain = targetGain
            active = false
        }
        return currentGain.toFloat()
    }
}

/**
 * Multi-track ambient soundscape mixer with per-track volume & mute, smooth gain slewing,
 * fade-in/fade-out envelopes, `tanh` soft-clipping limiter, and interleaved stereo PCM-16 output.
 */
class SoundscapeMixer(
    val engine: ProceduralSoundEngine = ProceduralSoundEngine(),
    val sampleRate: Int = engine.sampleRate,
    val limiterDrive: Float = 1.0f,
) {
    private val lock = Any()
    private val channels = SoundChannelId.entries

    private val targetVolumes = FloatArray(channels.size)
    private val mutedFlags = BooleanArray(channels.size)
    private val smoothedVolumes = FloatArray(channels.size)

    @Volatile
    private var targetMasterVolume: Float = 0.85f
    private var smoothedMasterVolume: Float = 0.85f

    @Volatile
    private var externalSleepGain: Float = 1.0f
    private var smoothedSleepGain: Float = 1.0f

    @Volatile
    private var externalDuckingGain: Float = 1.0f
    private var smoothedDuckingGain: Float = 1.0f

    val fadeEnvelope = FadeEnvelope(sampleRate = sampleRate, initialGain = 1.0f)

    // ~15ms parameter smoothing eliminates audible zipper artifacts while dragging sliders
    private val smoothingAlpha = (1.0 - exp(-1.0 / (sampleRate * 0.015))).toFloat()

    // Reusable scratch buffers to keep audio rendering allocation-free after warmup
    private var channelLeftScratch = FloatArray(0)
    private var channelRightScratch = FloatArray(0)
    private var mixLeftScratch = FloatArray(0)
    private var mixRightScratch = FloatArray(0)
    private var fadeGainScratch = FloatArray(0)

    private val safeLimiterDrive: Float = sanitizeFinite(limiterDrive, 1.0f).coerceIn(0.1f, 10.0f)

    init {
        require(sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE) { "Invalid sampleRate: $sampleRate" }
    }

    @Volatile
    var lastPeakLevel: Float = 0f
        private set

    fun setTrackVolume(channelId: SoundChannelId, volume: Float, immediate: Boolean = false) {
        if (!volume.isFinite()) return
        synchronized(lock) {
            val idx = channelId.ordinal
            val clamped = volume.coerceIn(0f, 1f)
            targetVolumes[idx] = clamped
            if (immediate) {
                smoothedVolumes[idx] = if (mutedFlags[idx]) 0f else clamped
            }
        }
    }

    fun setTrackMuted(channelId: SoundChannelId, muted: Boolean, immediate: Boolean = false) {
        synchronized(lock) {
            val idx = channelId.ordinal
            mutedFlags[idx] = muted
            if (immediate) {
                smoothedVolumes[idx] = if (muted) 0f else targetVolumes[idx]
            }
        }
    }

    fun setMasterVolume(volume: Float, immediate: Boolean = false) {
        if (!volume.isFinite()) return
        synchronized(lock) {
            val clamped = volume.coerceIn(0f, 1f)
            targetMasterVolume = clamped
            if (immediate) {
                smoothedMasterVolume = clamped
            }
        }
    }

    fun setSleepGainMultiplier(gain: Float, immediate: Boolean = false) {
        if (!gain.isFinite()) return
        synchronized(lock) {
            val clamped = gain.coerceIn(0f, 1f)
            externalSleepGain = clamped
            if (immediate) {
                smoothedSleepGain = clamped
            }
        }
    }

    fun setDuckingGainMultiplier(gain: Float, immediate: Boolean = false) {
        if (!gain.isFinite()) return
        synchronized(lock) {
            val clamped = gain.coerceIn(0f, 1f)
            externalDuckingGain = clamped
            if (immediate) {
                smoothedDuckingGain = clamped
            }
        }
    }

    fun duckingGainMultiplier(): Float = externalDuckingGain

    fun setBinauralFrequencies(carrierHz: Float, beatHz: Float, immediate: Boolean = false) {
        synchronized(lock) {
            engine.setBinauralFrequencies(carrierHz = carrierHz, beatHz = beatHz, immediate = immediate)
        }
    }

    fun applyPreset(preset: SoundscapePreset, immediate: Boolean = false) {
        synchronized(lock) {
            for (ch in channels) {
                val vol = sanitizeFinite(preset.trackVolumes[ch] ?: 0f, 0f).coerceIn(0f, 1f)
                val idx = ch.ordinal
                targetVolumes[idx] = vol
                mutedFlags[idx] = false
                if (immediate) {
                    smoothedVolumes[idx] = vol
                }
            }
            engine.setBinauralFrequencies(
                carrierHz = preset.binauralCarrierHz,
                beatHz = preset.binauralBeatHz,
                immediate = immediate,
            )
        }
    }

    fun snapshotTrackStates(): List<TrackMixState> = synchronized(lock) {
        channels.map { ch ->
            TrackMixState(
                channelId = ch,
                volume = targetVolumes[ch.ordinal],
                muted = mutedFlags[ch.ordinal],
            )
        }
    }

    fun activeChannelCount(): Int = synchronized(lock) {
        channels.count { ch ->
            val idx = ch.ordinal
            !mutedFlags[idx] && targetVolumes[idx] > 0.001f
        }
    }

    /**
     * Renders [frameCount] stereo float frames strictly bounded inside [-1.0f, 1.0f].
     */
    fun renderStereoFloat(frameCount: Int): StereoBuffer {
        require(frameCount >= 0) { "frameCount must be non-negative" }
        val outLeft = FloatArray(frameCount)
        val outRight = FloatArray(frameCount)
        if (frameCount > 0) {
            renderInto(outLeft, outRight, frameCount)
        }
        return StereoBuffer(outLeft, outRight, frameCount)
    }

    /**
     * Renders [frameCount] stereo frames directly into an interleaved 16-bit signed PCM array
     * of length `frameCount * 2` (`[L0, R0, L1, R1, ...]`) ready for Android `AudioTrack`.
     */
    fun renderPcm16Interleaved(frameCount: Int, destination: ShortArray? = null): ShortArray {
        require(frameCount >= 0) { "frameCount must be non-negative" }
        val requiredLength = frameCount * 2
        val pcm = if (destination != null && destination.size >= requiredLength) {
            destination
        } else {
            ShortArray(requiredLength)
        }
        if (frameCount == 0) return pcm

        synchronized(lock) {
            ensureScratchCapacity(frameCount)
            renderIntoLocked(mixLeftScratch, mixRightScratch, frameCount)
            var outIdx = 0
            for (i in 0 until frameCount) {
                pcm[outIdx++] = floatToPcm16(mixLeftScratch[i])
                pcm[outIdx++] = floatToPcm16(mixRightScratch[i])
            }
        }
        return pcm
    }

    fun renderInto(outLeft: FloatArray, outRight: FloatArray, frameCount: Int) {
        synchronized(lock) {
            ensureScratchCapacity(frameCount)
            renderIntoLocked(outLeft, outRight, frameCount)
        }
    }

    private fun ensureScratchCapacity(frameCount: Int) {
        if (channelLeftScratch.size < frameCount) {
            channelLeftScratch = FloatArray(frameCount)
            channelRightScratch = FloatArray(frameCount)
            mixLeftScratch = FloatArray(frameCount)
            mixRightScratch = FloatArray(frameCount)
            fadeGainScratch = FloatArray(frameCount)
        }
    }

    private fun renderIntoLocked(outLeft: FloatArray, outRight: FloatArray, frameCount: Int) {
        outLeft.fill(0f, 0, frameCount)
        outRight.fill(0f, 0, frameCount)

        for (ch in channels) {
            val idx = ch.ordinal
            val targetGain = if (mutedFlags[idx]) 0f else targetVolumes[idx]
            if (targetGain <= 0.0001f && smoothedVolumes[idx] <= 0.0001f) {
                smoothedVolumes[idx] = 0f
                continue
            }

            engine.generatorFor(ch).render(channelLeftScratch, channelRightScratch, frameCount)

            var g = smoothedVolumes[idx]
            for (i in 0 until frameCount) {
                g += smoothingAlpha * (targetGain - g)
                outLeft[i] += channelLeftScratch[i] * g
                outRight[i] += channelRightScratch[i] * g
            }
            smoothedVolumes[idx] = g
        }

        fadeEnvelope.fillBlock(fadeGainScratch, frameCount)

        var peak = 0f
        var master = smoothedMasterVolume
        var sleepG = smoothedSleepGain
        var duckG = smoothedDuckingGain
        val targetMaster = targetMasterVolume
        val targetSleep = externalSleepGain
        val targetDuck = externalDuckingGain

        for (i in 0 until frameCount) {
            master += smoothingAlpha * (targetMaster - master)
            sleepG += smoothingAlpha * (targetSleep - sleepG)
            duckG += smoothingAlpha * (targetDuck - duckG)
            val totalGain = master * sleepG * duckG * fadeGainScratch[i]

            val limitedL = softLimit(outLeft[i] * totalGain, safeLimiterDrive)
            val limitedR = softLimit(outRight[i] * totalGain, safeLimiterDrive)
            outLeft[i] = limitedL
            outRight[i] = limitedR

            val absL = abs(limitedL)
            val absR = abs(limitedR)
            if (absL > peak) peak = absL
            if (absR > peak) peak = absR
        }

        smoothedMasterVolume = master
        smoothedSleepGain = sleepG
        smoothedDuckingGain = duckG
        lastPeakLevel = peak
    }

    companion object {
        /**
         * `tanh` soft-clipping limiter with NaN/Infinity guard.
         * Output is mathematically guaranteed to be finite and strictly within [-1.0f, 1.0f].
         */
        fun softLimit(sample: Float, drive: Float = 1.0f): Float {
            if (!sample.isFinite() || !drive.isFinite()) return 0f
            val limited = tanh((sample * drive).toDouble()).toFloat()
            return if (limited.isFinite()) limited.coerceIn(-1.0f, 1.0f) else 0f
        }

        /**
         * Converts a normalized float sample in [-1.0f, 1.0f] to signed 16-bit PCM.
         */
        fun floatToPcm16(sample: Float): Short {
            val safe = if (sample.isFinite()) sample.coerceIn(-1.0f, 1.0f) else 0f
            val scaled = (safe * 32767.0f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            return scaled.toShort()
        }
    }
}
