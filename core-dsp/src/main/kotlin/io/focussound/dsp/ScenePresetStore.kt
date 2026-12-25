package io.focussound.dsp

/**
 * Named ambient soundscape preset containing per-channel volume levels and binaural tuning.
 */
data class SoundscapePreset(
    val id: String,
    val name: String,
    val description: String,
    val isBuiltIn: Boolean = false,
    val trackVolumes: Map<SoundChannelId, Float>,
    val binauralCarrierHz: Float = BinauralProfile.FOCUS_40HZ.carrierHz,
    val binauralBeatHz: Float = BinauralProfile.FOCUS_40HZ.beatHz,
)

/**
 * Manages built-in and custom soundscape presets plus zero-dependency JSON persistence
 * for both presets and [FocusSessionRecord] history.
 */
class ScenePresetStore(
    initialCustomPresets: List<SoundscapePreset> = emptyList(),
) {
    private val customPresets = initialCustomPresets.filterNot { it.isBuiltIn }.toMutableList()

    fun allPresets(): List<SoundscapePreset> = BUILT_IN_PRESETS + customPresets

    fun builtInPresets(): List<SoundscapePreset> = BUILT_IN_PRESETS

    fun customPresets(): List<SoundscapePreset> = customPresets.toList()

    fun findById(id: String): SoundscapePreset? = allPresets().firstOrNull { it.id == id }

    fun findByName(name: String): SoundscapePreset? =
        allPresets().firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun saveCustomPreset(
        name: String,
        description: String,
        trackVolumes: Map<SoundChannelId, Float>,
        binauralCarrierHz: Float,
        binauralBeatHz: Float,
        id: String? = null,
    ): SoundscapePreset {
        val trimmedName = name.trim().ifEmpty { "Custom Mix ${customPresets.size + 1}" }
        val presetId = id ?: "custom-${trimmedName.lowercase().replace(Regex("[^a-z0-9]+"), "-")}-${customPresets.size + 1}"
        val sanitizedVolumes = trackVolumes
            .mapValues { (_, v) -> sanitizeFinite(v, 0f).coerceIn(0f, 1f) }
            .filterValues { it > 0.001f }

        val preset = SoundscapePreset(
            id = presetId,
            name = trimmedName,
            description = description.trim().ifEmpty { "Custom procedural soundscape" },
            isBuiltIn = false,
            trackVolumes = sanitizedVolumes,
            binauralCarrierHz = sanitizeFinite(binauralCarrierHz, 200f).coerceIn(60f, 800f),
            binauralBeatHz = sanitizeFinite(binauralBeatHz, 40f).coerceIn(0.5f, 60f),
        )

        val existingIdx = customPresets.indexOfFirst { it.id == presetId }
        if (existingIdx >= 0) {
            customPresets[existingIdx] = preset
        } else {
            customPresets.add(preset)
        }
        return preset
    }

    fun deleteCustomPreset(id: String): Boolean = customPresets.removeAll { it.id == id }

    fun toJson(): String = serializePresets(customPresets)

    fun loadCustomPresetsFromJson(json: String) {
        val parsed = deserializePresets(json).filterNot { it.isBuiltIn }
        customPresets.clear()
        customPresets.addAll(parsed)
    }

    companion object {
        val BUILT_IN_PRESETS: List<SoundscapePreset> = listOf(
            SoundscapePreset(
                id = "builtin-deep-code",
                name = "Deep Code",
                description = "Warm brown noise, subtle rain, and 40Hz Gamma binaural focus",
                isBuiltIn = true,
                trackVolumes = mapOf(
                    SoundChannelId.BROWN_NOISE to 0.65f,
                    SoundChannelId.RAIN to 0.28f,
                    SoundChannelId.BINAURAL_BEATS to 0.22f,
                ),
                binauralCarrierHz = 200f,
                binauralBeatHz = 40f,
            ),
            SoundscapePreset(
                id = "builtin-rainy-cabin",
                name = "Rainy Cabin",
                description = "Steady rainfall outside with a crackling hearth campfire",
                isBuiltIn = true,
                trackVolumes = mapOf(
                    SoundChannelId.RAIN to 0.72f,
                    SoundChannelId.CAMPFIRE to 0.58f,
                    SoundChannelId.BROWN_NOISE to 0.20f,
                ),
                binauralCarrierHz = 200f,
                binauralBeatHz = 10f,
            ),
            SoundscapePreset(
                id = "builtin-ocean-night",
                name = "Ocean Night",
                description = "Rolling coastal surf with soft pink noise and 6Hz Theta sleep beats",
                isBuiltIn = true,
                trackVolumes = mapOf(
                    SoundChannelId.OCEAN_WAVES to 0.78f,
                    SoundChannelId.PINK_NOISE to 0.22f,
                    SoundChannelId.BINAURAL_BEATS to 0.20f,
                ),
                binauralCarrierHz = 200f,
                binauralBeatHz = 6f,
            ),
            SoundscapePreset(
                id = "builtin-40hz-flow",
                name = "40Hz Flow",
                description = "Clean 1/f pink noise masking paired with 200Hz/240Hz Gamma focus beats",
                isBuiltIn = true,
                trackVolumes = mapOf(
                    SoundChannelId.PINK_NOISE to 0.52f,
                    SoundChannelId.BINAURAL_BEATS to 0.38f,
                ),
                binauralCarrierHz = 200f,
                binauralBeatHz = 40f,
            ),
        )

        fun serializePresets(presets: List<SoundscapePreset>): String {
            val sb = StringBuilder()
            sb.append('[')
            presets.forEachIndexed { index, preset ->
                if (index > 0) sb.append(',')
                sb.append('{')
                sb.append("\"id\":").append(quote(preset.id)).append(',')
                sb.append("\"name\":").append(quote(preset.name)).append(',')
                sb.append("\"description\":").append(quote(preset.description)).append(',')
                sb.append("\"isBuiltIn\":").append(preset.isBuiltIn).append(',')
                sb.append("\"binauralCarrierHz\":").append(sanitizeFinite(preset.binauralCarrierHz, 200f)).append(',')
                sb.append("\"binauralBeatHz\":").append(sanitizeFinite(preset.binauralBeatHz, 40f)).append(',')
                sb.append("\"trackVolumes\":{")
                val entries = preset.trackVolumes.entries.toList()
                entries.forEachIndexed { vIdx, (channel, vol) ->
                    if (vIdx > 0) sb.append(',')
                    sb.append(quote(channel.name)).append(':').append(sanitizeFinite(vol, 0f).coerceIn(0f, 1f))
                }
                sb.append("}}")
            }
            sb.append(']')
            return sb.toString()
        }

        fun deserializePresets(json: String): List<SoundscapePreset> {
            val trimmed = json.trim()
            if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
            val root = SimpleJsonParser(trimmed).parseValue() as? List<*> ?: return emptyList()
            return root.mapNotNull { item ->
                val obj = item as? Map<*, *> ?: return@mapNotNull null
                val id = obj["id"] as? String ?: return@mapNotNull null
                val name = obj["name"] as? String ?: return@mapNotNull null
                val description = obj["description"] as? String ?: ""
                val isBuiltIn = obj["isBuiltIn"] as? Boolean ?: false
                val carrier = (obj["binauralCarrierHz"] as? Number)?.toFloat() ?: 200f
                val beat = (obj["binauralBeatHz"] as? Number)?.toFloat() ?: 40f
                val rawVolumes = obj["trackVolumes"] as? Map<*, *> ?: emptyMap<String, Any>()
                val volumes = mutableMapOf<SoundChannelId, Float>()
                for ((k, v) in rawVolumes) {
                    val keyName = k as? String ?: continue
                    val channel = SoundChannelId.entries.firstOrNull { it.name == keyName } ?: continue
                    val vol = (v as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: continue
                    volumes[channel] = vol
                }
                SoundscapePreset(
                    id = id,
                    name = name,
                    description = description,
                    isBuiltIn = isBuiltIn,
                    trackVolumes = volumes,
                    binauralCarrierHz = carrier.coerceIn(60f, 800f),
                    binauralBeatHz = beat.coerceIn(0.5f, 60f),
                )
            }
        }

        fun serializeSessions(sessions: List<FocusSessionRecord>): String {
            val sb = StringBuilder()
            sb.append('[')
            sessions.forEachIndexed { index, session ->
                if (index > 0) sb.append(',')
                sb.append('{')
                sb.append("\"id\":").append(quote(session.id)).append(',')
                sb.append("\"startedAtEpochMs\":").append(session.startedAtEpochMs).append(',')
                sb.append("\"completedAtEpochMs\":").append(session.completedAtEpochMs).append(',')
                sb.append("\"phase\":").append(quote(session.phase.name)).append(',')
                sb.append("\"durationMinutes\":").append(session.durationMinutes).append(',')
                sb.append("\"presetName\":").append(quote(session.presetName))
                sb.append('}')
            }
            sb.append(']')
            return sb.toString()
        }

        fun deserializeSessions(json: String): List<FocusSessionRecord> {
            val trimmed = json.trim()
            if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
            val root = SimpleJsonParser(trimmed).parseValue() as? List<*> ?: return emptyList()
            return root.mapNotNull { item ->
                val obj = item as? Map<*, *> ?: return@mapNotNull null
                val id = obj["id"] as? String ?: return@mapNotNull null
                val started = (obj["startedAtEpochMs"] as? Number)?.toLong() ?: return@mapNotNull null
                val completed = (obj["completedAtEpochMs"] as? Number)?.toLong() ?: return@mapNotNull null
                val phaseName = obj["phase"] as? String ?: return@mapNotNull null
                val phase = TimerPhase.entries.firstOrNull { it.name == phaseName } ?: return@mapNotNull null
                val durationMinutes = (obj["durationMinutes"] as? Number)?.toInt() ?: return@mapNotNull null
                val presetName = obj["presetName"] as? String ?: "Deep Code"
                FocusSessionRecord(
                    id = id,
                    startedAtEpochMs = started,
                    completedAtEpochMs = completed,
                    phase = phase,
                    durationMinutes = durationMinutes,
                    presetName = presetName,
                )
            }
        }

        private fun quote(value: String): String {
            val sb = StringBuilder(value.length + 2)
            sb.append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> {
                        if (ch.code < 0x20) {
                            sb.append("\\u%04x".format(ch.code))
                        } else {
                            sb.append(ch)
                        }
                    }
                }
            }
            sb.append('"')
            return sb.toString()
        }
    }
}

/**
 * Minimal, standards-compliant recursive-descent JSON parser so `:core-dsp` stays 100% pure Kotlin
 * with zero third-party runtime dependencies.
 */
internal class SimpleJsonParser(private val input: String) {
    private var pos = 0
    private var depth = 0

    fun parseValue(): Any? {
        skipWhitespace()
        if (pos >= input.length) return null
        return when (input[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't', 'f' -> parseBoolean()
            'n' -> parseNull()
            else -> parseNumber()
        }
    }

    private fun parseObject(): Map<String, Any?> {
        if (++depth > MAX_DEPTH) throw IllegalArgumentException("JSON nesting exceeds max depth ($MAX_DEPTH)")
        try {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (pos < input.length) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at position $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON object")
        } finally {
            depth--
        }
    }

    private fun parseArray(): List<Any?> {
        if (++depth > MAX_DEPTH) throw IllegalArgumentException("JSON nesting exceeds max depth ($MAX_DEPTH)")
        try {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (pos < input.length) {
                list.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at position $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON array")
        } finally {
            depth--
        }
    }

    private fun parseString(): String {
        expect('"')
        val sb = StringBuilder()
        while (pos < input.length) {
            val ch = input[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= input.length) throw IllegalArgumentException("Unterminated escape sequence")
                    when (val esc = input[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > input.length) {
                                throw IllegalArgumentException("Truncated unicode escape at position $pos")
                            }
                            val hex = input.substring(pos, pos + 4)
                            sb.append(hex.toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape \\$esc")
                    }
                }
                else -> sb.append(ch)
            }
        }
        throw IllegalArgumentException("Unterminated JSON string")
    }

    private fun parseBoolean(): Boolean {
        return if (input.startsWith("true", pos)) {
            pos += 4
            true
        } else if (input.startsWith("false", pos)) {
            pos += 5
            false
        } else {
            throw IllegalArgumentException("Invalid boolean at position $pos")
        }
    }

    private fun parseNull(): Any? {
        if (input.startsWith("null", pos)) {
            pos += 4
            return null
        }
        throw IllegalArgumentException("Invalid null token at position $pos")
    }

    private fun parseNumber(): Number {
        val start = pos
        if (peek() == '-') pos++
        while (pos < input.length && input[pos].isDigit()) pos++
        var isFloat = false
        if (peek() == '.') {
            isFloat = true
            pos++
            while (pos < input.length && input[pos].isDigit()) pos++
        }
        if (peek() == 'e' || peek() == 'E') {
            isFloat = true
            pos++
            if (peek() == '+' || peek() == '-') pos++
            while (pos < input.length && input[pos].isDigit()) pos++
        }
        val token = input.substring(start, pos)
        return try {
            if (isFloat) {
                token.toDouble()
            } else {
                token.toLong()
            }
        } catch (ex: NumberFormatException) {
            throw IllegalArgumentException("Invalid JSON number '$token' at position $start", ex)
        }
    }

    companion object {
        private const val MAX_DEPTH = 64
    }

    private fun skipWhitespace() {
        while (pos < input.length && input[pos].isWhitespace()) {
            pos++
        }
    }

    private fun peek(): Char? = if (pos < input.length) input[pos] else null

    private fun expect(expected: Char) {
        if (pos >= input.length || input[pos] != expected) {
            throw IllegalArgumentException("Expected '$expected' at position $pos")
        }
        pos++
    }
}
