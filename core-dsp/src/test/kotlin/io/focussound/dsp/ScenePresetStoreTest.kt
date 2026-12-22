package io.focussound.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenePresetStoreTest {

    @Test
    fun builtInPresetsIncludeRequiredSoundscapes() {
        val store = ScenePresetStore()
        val names = store.builtInPresets().map { it.name }

        assertTrue(names.contains("Deep Code"))
        assertTrue(names.contains("Rainy Cabin"))
        assertTrue(names.contains("Ocean Night"))
        assertTrue(names.contains("40Hz Flow"))

        for (preset in store.builtInPresets()) {
            assertTrue("${preset.name} must have active tracks", preset.trackVolumes.isNotEmpty())
            assertTrue(preset.binauralCarrierHz in 60f..800f)
            assertTrue(preset.binauralBeatHz in 0.5f..60f)
        }
    }

    @Test
    fun customPresetsRoundTripThroughJsonCleanly() {
        val store = ScenePresetStore()
        val saved = store.saveCustomPreset(
            name = "Late \"Night\" Study",
            description = "Rain + Campfire\nWarm Focus",
            trackVolumes = mapOf(
                SoundChannelId.RAIN to 0.62f,
                SoundChannelId.CAMPFIRE to 0.44f,
                SoundChannelId.BINAURAL_BEATS to 0.25f,
            ),
            binauralCarrierHz = 210f,
            binauralBeatHz = 10f,
        )

        val json = store.toJson()
        val restoredStore = ScenePresetStore()
        restoredStore.loadCustomPresetsFromJson(json)

        assertEquals(1, restoredStore.customPresets().size)
        val restored = restoredStore.findById(saved.id)
        assertNotNull(restored)
        assertEquals(saved.name, restored!!.name)
        assertEquals(saved.description, restored.description)
        assertEquals(saved.binauralCarrierHz, restored.binauralCarrierHz, 1e-4f)
        assertEquals(saved.binauralBeatHz, restored.binauralBeatHz, 1e-4f)
        assertEquals(saved.trackVolumes.size, restored.trackVolumes.size)
        for ((ch, vol) in saved.trackVolumes) {
            assertEquals(vol, restored.trackVolumes[ch] ?: -1f, 1e-4f)
        }

        assertTrue(restoredStore.deleteCustomPreset(saved.id))
        assertTrue(restoredStore.customPresets().isEmpty())
    }

    @Test
    fun sessionHistoryRoundTripsThroughJsonCleanly() {
        val sessions = listOf(
            FocusSessionRecord("s1", 1_700_000_000_000L, 1_700_001_500_000L, TimerPhase.WORK, 25, "Deep Code"),
            FocusSessionRecord("s2", 1_700_010_000_000L, 1_700_011_800_000L, TimerPhase.SLEEP, 30, "Ocean Night"),
        )

        val json = ScenePresetStore.serializeSessions(sessions)
        val decoded = ScenePresetStore.deserializeSessions(json)

        assertEquals(sessions, decoded)
    }
}
