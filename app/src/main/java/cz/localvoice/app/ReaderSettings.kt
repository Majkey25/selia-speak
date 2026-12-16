package cz.localvoice.app

import android.content.Context
import androidx.core.content.edit

/** Saving the reader is separate from changing dictation or accepting its accessibility disclosure. */
internal data class ReaderConfig(
    val enabled: Boolean = false,
    val language: String = "",
    val nativeVoice: String? = null,
    val packId: String? = null,
    val speaker: Int = 0,
    val speed: Float = 1f,
) {
    val hasVoice: Boolean
        get() = language.isNotBlank() && (nativeVoice != null) != (packId != null) &&
            (nativeVoice ?: packId).orEmpty().isNotBlank() && speaker >= 0
}

internal object ReaderSettings {
    const val PREFERENCES = "screen_reader"
    private const val CONSENT = "read_visible_text_v1"

    fun load(context: Context): ReaderConfig {
        val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val choice = ReaderConfig(
            language = prefs.getString("language", null).orEmpty(),
            nativeVoice = prefs.getString("native_voice", null),
            packId = prefs.getString("voice_pack", null),
            speaker = prefs.getInt("speaker", 0),
            speed = prefs.getFloat("speed", 1f).takeIf { it in 0.75f..1.5f } ?: 1f,
        )
        return choice.copy(enabled = choice.hasVoice && prefs.getBoolean(CONSENT, false))
    }

    fun save(context: Context, config: ReaderConfig) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit {
            putBoolean(CONSENT, config.enabled && config.hasVoice)
            putString("language", config.language)
            putString("native_voice", config.nativeVoice)
            putString("voice_pack", config.packId)
            putInt("speaker", config.speaker)
            putFloat("speed", config.speed)
        }
    }
}
