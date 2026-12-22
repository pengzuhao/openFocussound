package io.focussound.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class SoundscapeMixerTest {

    @Test
    fun softLimiterStrictlyBoundsExtremeAndNonFiniteSamples() {
        assertEquals(0f, SoundscapeMixer.softLimit(Float.NaN), 0f)
        assertEquals(0f, SoundscapeMixer.softLimit(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, SoundscapeMixer.softLimit(Float.NEGATIVE_INFINITY), 0f)

        val extremePos = SoundscapeMixer.softLimit(10_000f, drive = 2.0f)
        val extremeNeg = SoundscapeMixer.softLimit(-10_000f, drive = 2.0f)
        assertTrue(extremePos.isFinite() && extremePos in -1.0f..1.0f)
        assertTrue(extremeNeg.isFinite() && extremeNeg in -1.0f..1.0f)
        assertTrue("Positive extreme should soft-clip near 1.0", extremePos > 0.99f)
        assertTrue("Negative extreme should soft-clip near -1.0", extremeNeg < -0.99f)

        // All 7 tracks at maximum gain + hot limiter drive must remain strictly in [-1, 1]
        val mixer = SoundscapeMixer(
            engine = ProceduralSoundEngine(sampleRate = 44_100, masterSeed = 101L),
            limiterDrive = 2.5f,
        )
        SoundChannelId.entries.forEach { mixer.setTrackVolume(it, 1.0f, immediate = true) }
        mixer.setMasterVolume(1.0f, immediate = true)

        val rendered = mixer.renderStereoFloat(8192)
        for (i in 0 until rendered.frameCount) {
            val l = rendered.left[i]
            val r = rendered.right[i]
            assertTrue("Left[$i] must be finite and in [-1, 1], was $l", l.isFinite() && l in -1.0f..1.0f)
            assertTrue("Right[$i] must be finite and in [-1, 1], was $r", r.isFinite() && r in -1.0f..1.0f)
        }
    }

    @Test
    fun muteAndZeroVolumeProduceExactSilence() {
        val mixer = SoundscapeMixer(ProceduralSoundEngine(masterSeed = 7L))
        mixer.setTrackVolume(SoundChannelId.WHITE_NOISE, 0.8f, immediate = true)
        mixer.setTrackMuted(SoundChannelId.WHITE_NOISE, true, immediate = true)

        val silent = mixer.renderStereoFloat(1024)
        for (i in 0 until silent.frameCount) {
            assertEquals(0f, silent.left[i], 0f)
            assertEquals(0f, silent.right[i], 0f)
        }
        assertEquals(0, mixer.activeChannelCount())
    }

    @Test
    fun fadeOutEnvelopeMonotonicallyAttenuatesToSilence() {
        val sampleRate = 1000
        val mixer = SoundscapeMixer(
            engine = ProceduralSoundEngine(sampleRate = sampleRate, masterSeed = 55L),
            sampleRate = sampleRate,
        )
        mixer.setTrackVolume(SoundChannelId.BINAURAL_BEATS, 0.9f, immediate = true)
        mixer.setMasterVolume(1.0f, immediate = true)
        mixer.fadeEnvelope.setImmediate(1.0f)
        mixer.fadeEnvelope.startFadeOut(durationSeconds = 1.0f, curve = FadeCurve.COSINE)

        val firstQuarter = mixer.renderStereoFloat(250)
        val secondQuarter = mixer.renderStereoFloat(250)
        val thirdQuarter = mixer.renderStereoFloat(250)
        val finalQuarter = mixer.renderStereoFloat(250)
        val afterFade = mixer.renderStereoFloat(250)

        val rms1 = rms(firstQuarter.left)
        val rms2 = rms(secondQuarter.left)
        val rms3 = rms(thirdQuarter.left)
        val rms4 = rms(finalQuarter.left)
        val rmsAfter = rms(afterFade.left)

        assertTrue("Fade-out must decay: $rms1 > $rms2 > $rms3 > $rms4", rms1 > rms2 && rms2 > rms3 && rms3 > rms4)
        assertEquals("Post-fade output must be silent", 0.0, rmsAfter, 1e-6)
        assertEquals(0f, mixer.fadeEnvelope.gain, 1e-6f)
    }

    @Test
    fun pcm16InterleavedConversionProducesValidStereoFrames() {
        assertEquals(Short.MAX_VALUE, SoundscapeMixer.floatToPcm16(1.0f))
        assertEquals((-32767).toShort(), SoundscapeMixer.floatToPcm16(-1.0f))
        assertEquals(0.toShort(), SoundscapeMixer.floatToPcm16(0.0f))
        assertEquals(0.toShort(), SoundscapeMixer.floatToPcm16(Float.NaN))

        val mixer = SoundscapeMixer(ProceduralSoundEngine(masterSeed = 2026L))
        mixer.applyPreset(ScenePresetStore.BUILT_IN_PRESETS.first(), immediate = true)

        val frames = 512
        val pcm = mixer.renderPcm16Interleaved(frames)
        assertEquals(frames * 2, pcm.size)

        var nonZeroLeft = 0
        var nonZeroRight = 0
        for (i in 0 until frames) {
            val l = pcm[i * 2]
            val r = pcm[i * 2 + 1]
            if (l.toInt() != 0) nonZeroLeft++
            if (r.toInt() != 0) nonZeroRight++
        }
        assertTrue("Interleaved left samples should be active", nonZeroLeft > frames / 2)
        assertTrue("Interleaved right samples should be active", nonZeroRight > frames / 2)
        assertTrue("Last peak meter should be positive", mixer.lastPeakLevel > 0.01f)
    }

    private fun rms(samples: FloatArray): Double {
        var sum = 0.0
        for (s in samples) sum += abs(s) * abs(s)
        return sqrt(sum / samples.size)
    }
}
