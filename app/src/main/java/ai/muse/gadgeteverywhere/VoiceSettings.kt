package ai.muse.gadgeteverywhere

import android.content.Context

/**
 * Conversation mode's speaking voice, chosen on its screen and kept across restarts.
 * The defaults lean calm and adult: a little slower and a little lower than the engine's own.
 * Once the user moves a slider or picks a voice, their choice is what is read back.
 */
object VoiceSettings {
    const val DEFAULT_RATE = 0.92f
    const val DEFAULT_PITCH = 0.95f
    const val MIN_RATE = 0.70f
    const val MAX_RATE = 1.30f
    const val MIN_PITCH = 0.70f
    const val MAX_PITCH = 1.30f

    private fun prefs(context: Context) =
        context.getSharedPreferences("voice_settings", Context.MODE_PRIVATE)

    /** The chosen TTS voice's name, or null for the engine's default Japanese voice. */
    fun voiceName(context: Context): String? = prefs(context).getString("voice_name", null)

    fun rate(context: Context): Float =
        prefs(context).getFloat("rate", DEFAULT_RATE).coerceIn(MIN_RATE, MAX_RATE)

    fun pitch(context: Context): Float =
        prefs(context).getFloat("pitch", DEFAULT_PITCH).coerceIn(MIN_PITCH, MAX_PITCH)

    fun save(context: Context, voiceName: String?, rate: Float, pitch: Float) {
        prefs(context).edit()
            .putString("voice_name", voiceName)
            .putFloat("rate", rate.coerceIn(MIN_RATE, MAX_RATE))
            .putFloat("pitch", pitch.coerceIn(MIN_PITCH, MAX_PITCH))
            .apply()
    }
}
