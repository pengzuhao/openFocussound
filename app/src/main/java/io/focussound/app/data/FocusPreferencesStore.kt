package io.focussound.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.focussound.dsp.FocusSessionRecord
import io.focussound.dsp.ScenePresetStore
import io.focussound.dsp.SoundscapePreset

interface FocusPersistence {
    fun loadCustomPresets(): List<SoundscapePreset>
    fun saveCustomPresets(presets: List<SoundscapePreset>)
    fun loadSessionHistory(): List<FocusSessionRecord>
    fun saveSessionHistory(sessions: List<FocusSessionRecord>)
}

class InMemoryFocusPersistence : FocusPersistence {
    private var presetsJson: String = "[]"
    private var sessionsJson: String = "[]"

    override fun loadCustomPresets(): List<SoundscapePreset> = ScenePresetStore.deserializePresets(presetsJson)
    override fun saveCustomPresets(presets: List<SoundscapePreset>) {
        presetsJson = ScenePresetStore.serializePresets(presets)
    }

    override fun loadSessionHistory(): List<FocusSessionRecord> = ScenePresetStore.deserializeSessions(sessionsJson)
    override fun saveSessionHistory(sessions: List<FocusSessionRecord>) {
        sessionsJson = ScenePresetStore.serializeSessions(sessions)
    }
}

class SharedPrefsFocusPersistence(context: Context) : FocusPersistence {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("focussound_prefs", Context.MODE_PRIVATE)

    override fun loadCustomPresets(): List<SoundscapePreset> {
        val raw = prefs.getString(KEY_CUSTOM_PRESETS, "[]") ?: "[]"
        return runCatching { ScenePresetStore.deserializePresets(raw) }.getOrDefault(emptyList())
    }

    override fun saveCustomPresets(presets: List<SoundscapePreset>) {
        prefs.edit { putString(KEY_CUSTOM_PRESETS, ScenePresetStore.serializePresets(presets)) }
    }

    override fun loadSessionHistory(): List<FocusSessionRecord> {
        val raw = prefs.getString(KEY_SESSION_HISTORY, "[]") ?: "[]"
        return runCatching { ScenePresetStore.deserializeSessions(raw) }.getOrDefault(emptyList())
    }

    override fun saveSessionHistory(sessions: List<FocusSessionRecord>) {
        prefs.edit { putString(KEY_SESSION_HISTORY, ScenePresetStore.serializeSessions(sessions)) }
    }

    companion object {
        private const val KEY_CUSTOM_PRESETS = "custom_presets_json"
        private const val KEY_SESSION_HISTORY = "session_history_json"
    }
}
