package io.focussound.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Identifiers for the seven procedural soundscape channels supported by [ProceduralSoundEngine].
 */
enum class SoundChannelId(
    val displayName: String,
    val shortDescription: String,
) {
    WHITE_NOISE("White Noise", "Flat-spectrum broadband masking"),
    PINK_NOISE("Pink Noise", "Balanced -3 dB/oct 1/f ambience"),
    BROWN_NOISE("Brown Noise", "Deep -6 dB/oct low-frequency warmth"),
    RAIN("Rain", "Filtered rainfall bed with stochastic droplets"),
    OCEAN_WAVES("Ocean Waves", "Slow LFO-modulated coastal surf"),
    CAMPFIRE("Campfire", "Warm ember rumble with sparse crackles"),
    BINAURAL_BEATS("Binaural Beats", "Stereo carrier + beat frequency entrainment"),
}

/**
 * Curated binaural beat frequency profiles.
 */
enum class BinauralProfile(
    val label: String,
    val carrierHz: Float,
    val beatHz: Float,
) {
    FOCUS_40HZ("40Hz Focus (Gamma)", 200f, 40f),
    ALPHA_10HZ("10Hz Calm (Alpha)", 200f, 10f),
    THETA_6HZ("6Hz Sleep (Theta)", 200f, 6f),
    DELTA_2HZ("2Hz Deep Sleep (Delta)", 180f, 2f),
}

/**
 * Stereo planar float buffer. Each array has at least [frameCount] samples.
 */
data class StereoBuffer(
    val left: FloatArray,
    val right: FloatArray,
    val frameCount: Int = left.size,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StereoBuffer) return false
        return frameCount == other.frameCount &&
            left.contentEquals(other.left) &&
            right.contentEquals(other.right)
    }

    override fun hashCode(): Int {
        var result = left.contentHashCode()
        result = 31 * result + right.contentHashCode()
        result = 31 * result + frameCount
        return result
    }
}

/**
 * Fast, deterministic, zero-allocation SplitMix64 PRNG for real-time audio threads.
 */
class DeterministicPrng(private val initialSeed: Long) {
    private var state: Long = initialSeed

    fun reset() {
        state = initialSeed
    }

    fun nextLong(): Long {
        state += -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94D049BB133111EB
        return z xor (z ushr 31)
    }

    /** Returns a float uniformly distributed in [0f, 1f). */
    fun nextFloatUnit(): Float {
        val bits = (nextLong() ushr 40).toInt()
        return bits * (1.0f / (1 shl 24).toFloat())
    }

    /** Returns a float uniformly distributed in [-1f, 1f]. */
    fun nextFloatBipolar(): Float = nextFloatUnit() * 2.0f - 1.0f
}

/**
 * Common interface for real-time procedural stereo generators.
 */
interface SoundGenerator {
    val channelId: SoundChannelId
    fun render(left: FloatArray, right: FloatArray, frameCount: Int)
    fun reset()
}

/**
 * Flat-spectrum decorrelated stereo white noise generator.
 */
class WhiteNoiseGenerator(
    seed: Long = 0x1111_0001L,
    private val gain: Float = 0.35f,
) : SoundGenerator {
    override val channelId: SoundChannelId = SoundChannelId.WHITE_NOISE

    private val prngLeft = DeterministicPrng(seed)
    private val prngRight = DeterministicPrng(seed xor 0x5A5A_A5A5_1234_5678L)

    override fun render(left: FloatArray, right: FloatArray, frameCount: Int) {
        for (i in 0 until frameCount) {
            left[i] = prngLeft.nextFloatBipolar() * gain
            right[i] = prngRight.nextFloatBipolar() * gain
        }
    }

    override fun reset() {
        prngLeft.reset()
        prngRight.reset()
    }
}

/**
 * Stereo 1/f pink noise using Paul Kellet's refined 7-stage IIR filter bank.
 */
class PinkNoiseGenerator(
    seed: Long = 0x2222_0002L,
    private val gain: Float = 0.11f,
) : SoundGenerator {
    override val channelId: SoundChannelId = SoundChannelId.PINK_NOISE

    private class PinkChannel(seed: Long) {
        val prng = DeterministicPrng(seed)
        var b0 = 0f
        var b1 = 0f
        var b2 = 0f
        var b3 = 0f
        var b4 = 0f
        var b5 = 0f
        var b6 = 0f

        fun nextSample(): Float {
            val white = prng.nextFloatBipolar()
            b0 = 0.99886f * b0 + white * 0.0555179f
            b1 = 0.99332f * b1 + white * 0.0750759f
            b2 = 0.96900f * b2 + white * 0.1538520f
            b3 = 0.86650f * b3 + white * 0.3104856f
            b4 = 0.55000f * b4 + white * 0.5329522f
            b5 = -0.7616f * b5 - white * 0.0168980f
            val pink = b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362f
            b6 = white * 0.115926f
            return pink
        }

        fun reset() {
            prng.reset()
            b0 = 0f
            b1 = 0f
            b2 = 0f
            b3 = 0f
            b4 = 0f
            b5 = 0f
            b6 = 0f
        }
    }

    private val chL = PinkChannel(seed)
    private val chR = PinkChannel(seed xor 0x3C3C_C3C3_9876_5432L)

    override fun render(left: FloatArray, right: FloatArray, frameCount: Int) {
        for (i in 0 until frameCount) {
            left[i] = chL.nextSample() * gain
            right[i] = chR.nextSample() * gain
        }
    }

    override fun reset() {
        chL.reset()
        chR.reset()
    }
}

/**
 * Stereo Brownian / Red noise (-6 dB/octave) via leaky integrator with gentle DC blocker.
 */
class BrownNoiseGenerator(
    seed: Long = 0x3333_0003L,
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    private val gain: Float = 0.65f,
) : SoundGenerator {
    init {
        require(sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE) { "Invalid sampleRate: $sampleRate" }
    }
    override val channelId: SoundChannelId = SoundChannelId.BROWN_NOISE

    private class BrownChannel(seed: Long, sampleRate: Int) {
        val prng = DeterministicPrng(seed)
        private val leak = 0.992f
        private val step = 0.075f * sqrt(44100f / sampleRate.toFloat())
        private val dcAlpha = 0.9985f

        var integrator = 0f
        var prevIn = 0f
        var prevOut = 0f

        fun nextSample(): Float {
            val white = prng.nextFloatBipolar()
            integrator = (integrator * leak + white * step).coerceIn(-1.5f, 1.5f)
            // One-pole DC blocker prevents sub-audible drift
            val hp = integrator - prevIn + dcAlpha * prevOut
            prevIn = integrator
            prevOut = hp
            return hp
        }

        fun reset() {
            prng.reset()
            integrator = 0f
            prevIn = 0f
            prevOut = 0f
        }
    }

    private val chL = BrownChannel(seed, sampleRate)
    private val chR = BrownChannel(seed xor 0x6F6F_F0F0_1357_2468L, sampleRate)

    override fun render(left: FloatArray, right: FloatArray, frameCount: Int) {
        for (i in 0 until frameCount) {
            left[i] = chL.nextSample() * gain
            right[i] = chR.nextSample() * gain
        }
    }

    override fun reset() {
        chL.reset()
        chR.reset()
    }
}

/**
 * Procedural rain synthesis combining a band-shaped pink noise rainfall bed with
 * stochastic exponentially decaying resonant droplet impulse envelopes.
 */
class RainGenerator(
    seed: Long = 0x4444_0004L,
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
) : SoundGenerator {
    init {
        require(sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE) { "Invalid sampleRate: $sampleRate" }
    }
    override val channelId: SoundChannelId = SoundChannelId.RAIN

    private class DropletVoice {
        var active = false
        var amplitude = 0f
        var decay = 0.995f
        var phase = 0f
        var phaseInc = 0f
        var panL = 0.7f
        var panR = 0.7f
    }

    private val bedPink = PinkNoiseGenerator(seed xor 0x1020_3040L, gain = 0.085f)
    private val prng = DeterministicPrng(seed xor 0x7777_8888L)
    private val droplets = Array(8) { DropletVoice() }

    // Band-shaping filters for steady rain hiss (HPF ~350Hz, LPF ~4800Hz)
    private val hpAlpha = exp(-2.0 * PI * 350.0 / sampleRate).toFloat()
    private val lpAlpha = (1.0 - exp(-2.0 * PI * 4800.0 / sampleRate)).toFloat()

    private var prevInL = 0f
    private var prevHpL = 0f
    private var lpL = 0f
    private var prevInR = 0f
    private var prevHpR = 0f
    private var lpR = 0f

    // Average ~18 droplets per second across stereo field
    private val dropletSpawnProb = 18.0f / sampleRate.toFloat()

    private var tmpL = FloatArray(0)
    private var tmpR = FloatArray(0)

    override fun render(left: FloatArray, right: FloatArray, frameCount: Int) {
        if (tmpL.size < frameCount) {
            tmpL = FloatArray(frameCount)
            tmpR = FloatArray(frameCount)
        }
        bedPink.render(tmpL, tmpR, frameCount)

        for (i in 0 until frameCount) {
            val rawL = tmpL[i]
            val rawR = tmpR[i]

            // High-pass remove mud, low-pass smooth harsh ultra-highs
            val hpL = hpAlpha * (prevHpL + rawL - prevInL)
            prevInL = rawL
            prevHpL = hpL
            lpL += lpAlpha * (hpL - lpL)

            val hpR = hpAlpha * (prevHpR + rawR - prevInR)
            prevInR = rawR
            prevHpR = hpR
            lpR += lpAlpha * (hpR - lpR)

            // Stochastic droplet trigger
            if (prng.nextFloatUnit() < dropletSpawnProb) {
                spawnDroplet()
            }

            var dropL = 0f
            var dropR = 0f
            for (v in droplets) {
                if (!v.active) continue
                val s = sin(v.phase.toDouble()).toFloat() * v.amplitude
                dropL += s * v.panL
                dropR += s * v.panR
                v.phase += v.phaseInc
                if (v.phase > TWO_PI_F) v.phase -= TWO_PI_F
                v.amplitude *= v.decay
                if (v.amplitude < 0.0005f) {
                    v.active = false
                }
            }

            left[i] = lpL * 0.85f + dropL
            right[i] = lpR * 0.85f + dropR
        }
    }

    private fun spawnDroplet() {
        val voice = droplets.firstOrNull { !it.active } ?: return
        val freqHz = 1100f + prng.nextFloatUnit() * 3400f
        val decayMs = 12f + prng.nextFloatUnit() * 36f
        val pan = prng.nextFloatUnit() // 0 = left, 1 = right
        voice.active = true
        voice.amplitude = 0.08f + prng.nextFloatUnit() * 0.16f
        voice.decay = exp(-1.0 / (sampleRate * (decayMs / 1000.0))).toFloat()
        voice.phase = 0f
        voice.phaseInc = (TWO_PI * freqHz / sampleRate).toFloat()
        voice.panL = cos(pan * HALF_PI).toFloat()
        voice.panR = sin(pan * HALF_PI).toFloat()
    }

    override fun reset() {
        bedPink.reset()
        prng.reset()
        prevInL = 0f
        prevHpL = 0f
        lpL = 0f
        prevInR = 0f
        prevHpR = 0f
        lpR = 0f
        for (v in droplets) {
            v.active = false
            v.amplitude = 0f
            v.phase = 0f
        }
    }
}

/**
 * Procedural ocean waves: dual slow LFOs modulate both amplitude and low-pass filter cutoff
 * of a layered surf noise bed, with slight stereo phase offset for wide coastal movement.
 */
class OceanWavesGenerator(
    seed: Long = 0x5555_0005L,
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
) : SoundGenerator {
    init {
        require(sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE) { "Invalid sampleRate: $sampleRate" }
    }
    override val channelId: SoundChannelId = SoundChannelId.OCEAN_WAVES

    private val surfPink = PinkNoiseGenerator(seed xor 0x1A2B_3C4DL, gain = 0.12f)
    private val deepBrown = BrownNoiseGenerator(seed xor 0x4D3C_2B1AL, sampleRate = sampleRate, gain = 0.45f)

    private var primaryLfoPhase = 0.0
    private var secondaryLfoPhase = 1.1

    private val primaryLfoInc = TWO_PI * 0.11 / sampleRate // ~9.1s per wave swell
    private val secondaryLfoInc = TWO_PI * 0.043 / sampleRate // ~23.2s slow tide variation
    private val stereoLagRad = 0.35 // subtle left-to-right shoreline sweep

    private var lpStateL = 0f
    private var lpStateR = 0f

    private var pinkL = FloatArray(0)
    private var pinkR = FloatArray(0)
    private var brownL = FloatArray(0)
    private var brownR = FloatArray(0)

    override fun render(left: FloatArray, right: FloatArray, frameCount: Int) {
        if (pinkL.size < frameCount) {
            pinkL = FloatArray(frameCount)
            pinkR = FloatArray(frameCount)
            brownL = FloatArray(frameCount)
            brownR = FloatArray(frameCount)
        }
        surfPink.render(pinkL, pinkR, frameCount)
        deepBrown.render(brownL, brownR, frameCount)

        // Slow LFOs (~0.11 Hz and ~0.043 Hz) change imperceptibly over 32 samples (~0.7ms);
        // updating trigonometric/exp coefficients at control rate eliminates ~97% of per-sample transcendentals.
        var shapedL = 0.5f
        var shapedR = 0.5f
        var alphaL = 0.1f
        var alphaR = 0.1f
        val controlStride = 32

        for (i in 0 until frameCount) {
            if ((i and (controlStride - 1)) == 0) {
                val tideMod = 0.75 + 0.25 * sin(secondaryLfoPhase)

                val swellL = 0.5 + 0.5 * sin(primaryLfoPhase)
                val shapedLD = (0.18 + 0.82 * swellL * swellL) * tideMod
                val swellR = 0.5 + 0.5 * sin(primaryLfoPhase - stereoLagRad)
                val shapedRD = (0.18 + 0.82 * swellR * swellR) * tideMod

                val cutoffL = 220.0 + 1980.0 * shapedLD
                val cutoffR = 220.0 + 1980.0 * shapedRD
                alphaL = (1.0 - exp(-TWO_PI * cutoffL / sampleRate)).toFloat()
                alphaR = (1.0 - exp(-TWO_PI * cutoffR / sampleRate)).toFloat()
                shapedL = shapedLD.toFloat()
                shapedR = shapedRD.toFloat()
            }

            val surfInL = pinkL[i] * shapedL
            val surfInR = pinkR[i] * shapedR

            lpStateL += alphaL * (surfInL - lpStateL)
            lpStateR += alphaR * (surfInR - lpStateR)

            left[i] = lpStateL * 0.9f + brownL[i] * (0.25f + 0.35f * shapedL)
            right[i] = lpStateR * 0.9f + brownR[i] * (0.25f + 0.35f * shapedR)

            primaryLfoPhase += primaryLfoInc
            if (primaryLfoPhase >= TWO_PI) primaryLfoPhase -= TWO_PI
            secondaryLfoPhase += secondaryLfoInc
            if (secondaryLfoPhase >= TWO_PI) secondaryLfoPhase -= TWO_PI
        }
    }

    override fun reset() {
        surfPink.reset()
        deepBrown.reset()
        primaryLfoPhase = 0.0
        secondaryLfoPhase = 1.1
        lpStateL = 0f
        lpStateR = 0f
    }
}

/**
 * Procedural campfire synthesis: warm low-pass brown noise ember bed layered with
 * sparse high-passed transient crackle impulses and short resonant wood pops.
 */
class CampfireGenerator(
    seed: Long = 0x6666_0006L,
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
) : SoundGenerator {
    init {
        require(sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE) { "Invalid sampleRate: $sampleRate" }
    }
    override val channelId: SoundChannelId = SoundChannelId.CAMPFIRE

    private class CrackleVoice {
        var active = false
        var env = 0f
        var decay = 0.985f
        var panL = 0.7f
        var panR = 0.7f
        var tonalPhase = 0f
        var tonalInc = 0f
        var tonalMix = 0.3f
    }

    private val rumbleBrown = BrownNoiseGenerator(seed xor 0x5151_6262L, sampleRate = sampleRate, gain = 0.75f)
    private val prng = DeterministicPrng(seed xor 0x99AA_BBCCL)
    private val voices = Array(6) { CrackleVoice() }

    // Warm hearth rumble LPF (~160 Hz)
    private val rumbleAlpha = (1.0 - exp(-TWO_PI * 160.0 / sampleRate)).toFloat()
    private var rumbleL = 0f
    private var rumbleR = 0f

    // Flame flicker LFO (~0.7 Hz subtle warmth modulation)
    private var flickerPhase = 0.0
    private val flickerInc = TWO_PI * 0.7 / sampleRate

    // Average ~11 crackles per second
    private val crackleProb = 11.0f / sampleRate.toFloat()

    // High-pass state for crisp crackle transients
    private var cracklePrevNoise = 0f

    private var tmpL = FloatArray(0)
    private var tmpR = FloatArray(0)

    override fun render(left: FloatArray, right: FloatArray, frameCount: Int) {
        if (tmpL.size < frameCount) {
            tmpL = FloatArray(frameCount)
            tmpR = FloatArray(frameCount)
        }
        rumbleBrown.render(tmpL, tmpR, frameCount)

        for (i in 0 until frameCount) {
            rumbleL += rumbleAlpha * (tmpL[i] - rumbleL)
            rumbleR += rumbleAlpha * (tmpR[i] - rumbleR)

            val flicker = (0.82 + 0.18 * sin(flickerPhase)).toFloat()
            flickerPhase += flickerInc
            if (flickerPhase >= TWO_PI) flickerPhase -= TWO_PI

            if (prng.nextFloatUnit() < crackleProb) {
                spawnCrackle()
            }

            val rawSpark = prng.nextFloatBipolar()
            val crispSpark = rawSpark - cracklePrevNoise * 0.85f
            cracklePrevNoise = rawSpark

            var crackleL = 0f
            var crackleR = 0f
            for (v in voices) {
                if (!v.active) continue
                val tonal = sin(v.tonalPhase.toDouble()).toFloat()
                val sample = ((1f - v.tonalMix) * crispSpark + v.tonalMix * tonal) * v.env
                crackleL += sample * v.panL
                crackleR += sample * v.panR

                v.tonalPhase += v.tonalInc
                if (v.tonalPhase > TWO_PI_F) v.tonalPhase -= TWO_PI_F
                v.env *= v.decay
                if (v.env < 0.0008f) {
                    v.active = false
                }
            }

            left[i] = rumbleL * flicker + crackleL
            right[i] = rumbleR * flicker + crackleR
        }
    }

    private fun spawnCrackle() {
        val v = voices.firstOrNull { !it.active } ?: return
        val isWoodPop = prng.nextFloatUnit() < 0.25f
        val decayMs = if (isWoodPop) 8f + prng.nextFloatUnit() * 14f else 1.5f + prng.nextFloatUnit() * 5.5f
        val pan = 0.15f + prng.nextFloatUnit() * 0.7f
        v.active = true
        v.env = if (isWoodPop) 0.28f + prng.nextFloatUnit() * 0.22f else 0.15f + prng.nextFloatUnit() * 0.25f
        v.decay = exp(-1.0 / (sampleRate * (decayMs / 1000.0))).toFloat()
        v.panL = cos(pan * HALF_PI).toFloat()
        v.panR = sin(pan * HALF_PI).toFloat()
        val freq = if (isWoodPop) 650f + prng.nextFloatUnit() * 900f else 2200f + prng.nextFloatUnit() * 3200f
        v.tonalPhase = 0f
        v.tonalInc = (TWO_PI * freq / sampleRate).toFloat()
        v.tonalMix = if (isWoodPop) 0.55f else 0.15f
    }

    override fun reset() {
        rumbleBrown.reset()
        prng.reset()
        rumbleL = 0f
        rumbleR = 0f
        flickerPhase = 0.0
        cracklePrevNoise = 0f
        for (v in voices) {
            v.active = false
            v.env = 0f
            v.tonalPhase = 0f
        }
    }
}

/**
 * Stereo binaural beat sine generator.
 * Left channel oscillates at [carrierHz] and right channel oscillates at [carrierHz] + [beatHz].
 * Supports click-free frequency slewing when tuning carrier or beat frequency live.
 */
class BinauralBeatsGenerator(
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    initialCarrierHz: Float = BinauralProfile.FOCUS_40HZ.carrierHz,
    initialBeatHz: Float = BinauralProfile.FOCUS_40HZ.beatHz,
    amplitude: Float = 0.32f,
) : SoundGenerator {
    init {
        require(sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE) { "Invalid sampleRate: $sampleRate" }
    }
    override val channelId: SoundChannelId = SoundChannelId.BINAURAL_BEATS

    private val safeAmplitude: Float = sanitizeFinite(amplitude, 0.32f).coerceIn(0f, 1f)

    @Volatile
    private var targetCarrierHz: Float = sanitizeFinite(initialCarrierHz, BinauralProfile.FOCUS_40HZ.carrierHz).coerceIn(60f, 800f)

    @Volatile
    private var targetBeatHz: Float = sanitizeFinite(initialBeatHz, BinauralProfile.FOCUS_40HZ.beatHz).coerceIn(0.5f, 60f)

    private var currentCarrierHz: Double = targetCarrierHz.toDouble()
    private var currentBeatHz: Double = targetBeatHz.toDouble()
    private var phaseLeft: Double = 0.0
    private var phaseRight: Double = 0.0

    // ~25ms exponential frequency slew to prevent clicks when switching profiles
    private val slewAlpha = 1.0 - exp(-1.0 / (sampleRate * 0.025))

    val carrierHz: Float
        get() = targetCarrierHz

    val beatHz: Float
        get() = targetBeatHz

    fun setFrequencies(carrierHz: Float, beatHz: Float, immediate: Boolean = false) {
        val clampedCarrier = sanitizeFinite(carrierHz, targetCarrierHz).coerceIn(60f, 800f)
        val clampedBeat = sanitizeFinite(beatHz, targetBeatHz).coerceIn(0.5f, 60f)
        targetCarrierHz = clampedCarrier
        targetBeatHz = clampedBeat
        if (immediate) {
            currentCarrierHz = clampedCarrier.toDouble()
            currentBeatHz = clampedBeat.toDouble()
        }
    }

    override fun render(left: FloatArray, right: FloatArray, frameCount: Int) {
        val tCarrier = targetCarrierHz.toDouble()
        val tBeat = targetBeatHz.toDouble()
        val invSampleRate = TWO_PI / sampleRate.toDouble()

        for (i in 0 until frameCount) {
            currentCarrierHz += slewAlpha * (tCarrier - currentCarrierHz)
            currentBeatHz += slewAlpha * (tBeat - currentBeatHz)

            left[i] = (sin(phaseLeft) * safeAmplitude).toFloat()
            right[i] = (sin(phaseRight) * safeAmplitude).toFloat()

            phaseLeft += currentCarrierHz * invSampleRate
            while (phaseLeft >= TWO_PI) phaseLeft -= TWO_PI

            phaseRight += (currentCarrierHz + currentBeatHz) * invSampleRate
            while (phaseRight >= TWO_PI) phaseRight -= TWO_PI
        }
    }

    override fun reset() {
        phaseLeft = 0.0
        phaseRight = 0.0
        currentCarrierHz = targetCarrierHz.toDouble()
        currentBeatHz = targetBeatHz.toDouble()
    }
}

/**
 * Coordinates all seven procedural sound generators with deterministic seeding.
 */
class ProceduralSoundEngine(
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val masterSeed: Long = 0xF0C0_5500_2026L,
) {
    val binauralGenerator = BinauralBeatsGenerator(
        sampleRate = sampleRate,
        initialCarrierHz = BinauralProfile.FOCUS_40HZ.carrierHz,
        initialBeatHz = BinauralProfile.FOCUS_40HZ.beatHz,
    )

    private val generators: Map<SoundChannelId, SoundGenerator> = mapOf(
        SoundChannelId.WHITE_NOISE to WhiteNoiseGenerator(masterSeed xor 0x01L),
        SoundChannelId.PINK_NOISE to PinkNoiseGenerator(masterSeed xor 0x02L),
        SoundChannelId.BROWN_NOISE to BrownNoiseGenerator(masterSeed xor 0x03L, sampleRate = sampleRate),
        SoundChannelId.RAIN to RainGenerator(masterSeed xor 0x04L, sampleRate = sampleRate),
        SoundChannelId.OCEAN_WAVES to OceanWavesGenerator(masterSeed xor 0x05L, sampleRate = sampleRate),
        SoundChannelId.CAMPFIRE to CampfireGenerator(masterSeed xor 0x06L, sampleRate = sampleRate),
        SoundChannelId.BINAURAL_BEATS to binauralGenerator,
    )

    fun generatorFor(channelId: SoundChannelId): SoundGenerator =
        generators[channelId] ?: error("Missing generator for $channelId")

    fun setBinauralFrequencies(carrierHz: Float, beatHz: Float, immediate: Boolean = false) {
        binauralGenerator.setFrequencies(carrierHz, beatHz, immediate)
    }

    fun renderChannel(channelId: SoundChannelId, frameCount: Int): StereoBuffer {
        require(frameCount >= 0) { "frameCount must be non-negative" }
        val left = FloatArray(frameCount)
        val right = FloatArray(frameCount)
        if (frameCount > 0) {
            generatorFor(channelId).render(left, right, frameCount)
        }
        return StereoBuffer(left, right, frameCount)
    }

    fun resetAll() {
        generators.values.forEach { it.reset() }
    }
}

const val DEFAULT_SAMPLE_RATE = 44_100
internal const val MIN_SAMPLE_RATE = 100
internal const val MAX_SAMPLE_RATE = 384_000
internal const val TWO_PI = 2.0 * PI
internal const val TWO_PI_F = (2.0 * PI).toFloat()
internal const val HALF_PI = PI * 0.5

internal fun sanitizeFinite(value: Float, fallback: Float): Float =
    if (value.isFinite()) value else fallback
