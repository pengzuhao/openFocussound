package io.focussound.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class ProceduralSoundEngineTest {

    @Test
    fun allSevenGeneratorsAreFiniteNonSilentAndDeterministic() {
        val engine = ProceduralSoundEngine(sampleRate = 44_100, masterSeed = 123456789L)
        val frameCount = 4096

        for (channel in SoundChannelId.entries) {
            val first = engine.renderChannel(channel, frameCount)
            var sumSqL = 0.0
            var sumSqR = 0.0
            var diffCount = 0

            for (i in 0 until frameCount) {
                val l = first.left[i]
                val r = first.right[i]
                assertTrue("$channel left sample $i must be finite", l.isFinite())
                assertTrue("$channel right sample $i must be finite", r.isFinite())
                assertTrue("$channel left sample $i out of sane range: $l", abs(l) < 4.0f)
                assertTrue("$channel right sample $i out of sane range: $r", abs(r) < 4.0f)
                sumSqL += l * l
                sumSqR += r * r
                if (abs(l - r) > 1e-6f) diffCount++
            }

            val rmsL = sqrt(sumSqL / frameCount)
            val rmsR = sqrt(sumSqR / frameCount)
            assertTrue("$channel left RMS should be non-silent, was $rmsL", rmsL > 0.01)
            assertTrue("$channel right RMS should be non-silent, was $rmsR", rmsR > 0.01)
            assertTrue("$channel stereo L/R should differ", diffCount > frameCount / 2)

            // Determinism check: resetting yields bit-identical output
            engine.generatorFor(channel).reset()
            val second = engine.renderChannel(channel, frameCount)
            assertArrayEquals("$channel left must be deterministic after reset", first.left, second.left, 0f)
            assertArrayEquals("$channel right must be deterministic after reset", first.right, second.right, 0f)
        }
    }

    @Test
    fun brownNoiseIsSmootherThanPinkWhichIsSmootherThanWhite() {
        val engine = ProceduralSoundEngine(sampleRate = 44_100, masterSeed = 42L)
        val frames = 16_384

        val white = engine.renderChannel(SoundChannelId.WHITE_NOISE, frames).left
        val pink = engine.renderChannel(SoundChannelId.PINK_NOISE, frames).left
        val brown = engine.renderChannel(SoundChannelId.BROWN_NOISE, frames).left

        val acWhite = lag1Autocorrelation(white)
        val acPink = lag1Autocorrelation(pink)
        val acBrown = lag1Autocorrelation(brown)

        // White noise lag-1 autocorrelation ~0, Pink moderately positive, Brown strongly positive (>0.95)
        assertTrue("White autocorrelation should be near zero, was $acWhite", abs(acWhite) < 0.08)
        assertTrue("Pink ($acPink) should be smoother than White ($acWhite)", acPink > acWhite + 0.35)
        assertTrue("Brown ($acBrown) should be smoother than Pink ($acPink)", acBrown > acPink + 0.10)
        assertTrue("Brown lag-1 autocorrelation should exceed 0.90, was $acBrown", acBrown > 0.90)
    }

    @Test
    fun binauralBeatsProduceExactLeftRightCarrierAndOffsetFrequencies() {
        val sampleRate = 44_100
        val generator = BinauralBeatsGenerator(
            sampleRate = sampleRate,
            initialCarrierHz = 200f,
            initialBeatHz = 40f,
            amplitude = 0.5f,
        )

        val frames = sampleRate // 1 full second
        val left = FloatArray(frames)
        val right = FloatArray(frames)
        generator.render(left, right, frames)

        val leftFreq = estimateFrequencyByZeroCrossings(left, sampleRate)
        val rightFreq = estimateFrequencyByZeroCrossings(right, sampleRate)

        assertEquals("Left channel should oscillate at 200 Hz", 200.0, leftFreq, 1.5)
        assertEquals("Right channel should oscillate at 240 Hz", 240.0, rightFreq, 1.5)

        // Verify phase difference grows by 40 Hz (at t = 1/160 s, phase diff = pi/2)
        val quarterBeatIndex = sampleRate / 160
        assertFalse("Left and right should diverge in phase", abs(left[quarterBeatIndex] - right[quarterBeatIndex]) < 0.05f)

        // Switch immediately to 200Hz / 206Hz (6Hz Sleep) and verify Goertzel energy
        generator.setFrequencies(carrierHz = 200f, beatHz = 6f, immediate = true)
        generator.reset()
        generator.render(left, right, frames)

        val magL200 = goertzelMagnitude(left, sampleRate, 200.0)
        val magL206 = goertzelMagnitude(left, sampleRate, 206.0)
        val magR200 = goertzelMagnitude(right, sampleRate, 200.0)
        val magR206 = goertzelMagnitude(right, sampleRate, 206.0)

        assertTrue("Left should peak at 200 Hz ($magL200 vs $magL206)", magL200 > magL206 * 20.0)
        assertTrue("Right should peak at 206 Hz ($magR206 vs $magR200)", magR206 > magR200 * 20.0)
    }

    @Test
    fun oceanWavesModulateEnergyOverSlowLfoCycle() {
        val sampleRate = 44_100
        val ocean = OceanWavesGenerator(seed = 99L, sampleRate = sampleRate)
        val windowFrames = sampleRate / 2 // 0.5s windows
        val rmsValues = mutableListOf<Double>()

        val bufL = FloatArray(windowFrames)
        val bufR = FloatArray(windowFrames)

        // Render 10 seconds (covers > 1 full ~9.1s wave cycle)
        repeat(20) {
            ocean.render(bufL, bufR, windowFrames)
            rmsValues.add(rms(bufL))
        }

        val minRms = rmsValues.min()
        val maxRms = rmsValues.max()
        assertTrue("Ocean waves should exhibit clear LFO swell modulation (max=$maxRms, min=$minRms)", maxRms > minRms * 1.6)
    }

    @Test
    fun rainAndCampfireContainTransientPeaksAboveSteadyRms() {
        val sampleRate = 44_100
        val frames = sampleRate * 2 // 2 seconds ensures many droplets & crackles

        val rain = RainGenerator(seed = 77L, sampleRate = sampleRate)
        val rainL = FloatArray(frames)
        val rainR = FloatArray(frames)
        rain.render(rainL, rainR, frames)

        val rainCrest = peak(rainL) / rms(rainL)
        assertTrue("Rain should have transient droplet crest factor > 3.5, was $rainCrest", rainCrest > 3.5)

        val fire = CampfireGenerator(seed = 88L, sampleRate = sampleRate)
        val fireL = FloatArray(frames)
        val fireR = FloatArray(frames)
        fire.render(fireL, fireR, frames)

        val fireCrest = peak(fireL) / rms(fireL)
        assertTrue("Campfire should have crackle transient crest factor > 3.5, was $fireCrest", fireCrest > 3.5)
    }

    private fun lag1Autocorrelation(samples: FloatArray): Double {
        var mean = 0.0
        for (s in samples) mean += s
        mean /= samples.size

        var num = 0.0
        var den = 0.0
        for (i in 0 until samples.size - 1) {
            val a = samples[i] - mean
            val b = samples[i + 1] - mean
            num += a * b
            den += a * a
        }
        return if (den == 0.0) 0.0 else num / den
    }

    private fun estimateFrequencyByZeroCrossings(samples: FloatArray, sampleRate: Int): Double {
        var risingCrossings = 0
        for (i in 1 until samples.size) {
            if (samples[i - 1] <= 0f && samples[i] > 0f) {
                risingCrossings++
            }
        }
        val durationSec = samples.size.toDouble() / sampleRate.toDouble()
        return risingCrossings / durationSec
    }

    private fun goertzelMagnitude(samples: FloatArray, sampleRate: Int, targetHz: Double): Double {
        val omega = 2.0 * PI * targetHz / sampleRate
        val coeff = 2.0 * cos(omega)
        var sPrev = 0.0
        var sPrev2 = 0.0
        for (x in samples) {
            val s = x + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }
        val real = sPrev - sPrev2 * cos(omega)
        val imag = sPrev2 * sin(omega)
        return sqrt(real * real + imag * imag) / samples.size
    }

    private fun rms(samples: FloatArray): Double {
        var sum = 0.0
        for (s in samples) sum += s * s
        return sqrt(sum / samples.size)
    }

    private fun peak(samples: FloatArray): Double {
        var p = 0.0
        for (s in samples) {
            val a = abs(s.toDouble())
            if (a > p) p = a
        }
        return p
    }
}
