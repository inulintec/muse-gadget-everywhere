package ai.muse.gadgeteverywhere

/**
 * The pure parts of conversation mode: deciding when an utterance has ended from microphone
 * levels, and cutting a streaming reply into clauses for speech. No Android here, so both are
 * unit-tested directly. The tunables live at the top; street noise is the thing to tune against.
 */

/**
 * Fed the recorder's level (RMS, 0..1) about every 100 ms. Speech starts when the level crosses
 * [startThreshold]; the utterance ends after [silenceMs] below [endThreshold]. A burst shorter
 * than [minSpeechMs] is noise and is discarded. [maxSpeechMs] caps one utterance so a noisy
 * street cannot hold the microphone for ever.
 */
class EndpointDetector(
    private val startThreshold: Float = START_THRESHOLD,
    private val endThreshold: Float = END_THRESHOLD,
    private val silenceMs: Long = SILENCE_MS,
    private val minSpeechMs: Long = MIN_SPEECH_MS,
    private val maxSpeechMs: Long = MAX_SPEECH_MS,
) {
    enum class Event { NONE, SPEECH_STARTED, UTTERANCE_ENDED, NOISE_DISCARDED }

    private var speechStartMs = -1L
    private var lastLoudMs = -1L

    val speaking: Boolean get() = speechStartMs >= 0

    fun reset() { speechStartMs = -1L; lastLoudMs = -1L }

    fun feed(level: Float, nowMs: Long): Event {
        if (!speaking) {
            if (level < startThreshold) return Event.NONE
            speechStartMs = nowMs; lastLoudMs = nowMs
            return Event.SPEECH_STARTED
        }
        if (level >= endThreshold) lastLoudMs = nowMs
        if (nowMs - speechStartMs >= maxSpeechMs) { reset(); return Event.UTTERANCE_ENDED }
        if (nowMs - lastLoudMs < silenceMs) return Event.NONE
        val speechMs = lastLoudMs - speechStartMs
        reset()
        return if (speechMs >= minSpeechMs) Event.UTTERANCE_ENDED else Event.NOISE_DISCARDED
    }

    companion object {
        /** RMS level that counts as speech starting. Ordinary speech near a headset mic is well above this. */
        const val START_THRESHOLD = 0.025f
        /** RMS level that still counts as speech continuing; lower than the start, so a fading voice is not cut. */
        const val END_THRESHOLD = 0.015f
        /** Quiet needed after speech before the utterance is sent. */
        const val SILENCE_MS = 1_200L
        /** Shorter bursts than this are treated as noise, not speech. */
        const val MIN_SPEECH_MS = 400L
        /** Longest single utterance; the recorder itself also stops at its own limit. */
        const val MAX_SPEECH_MS = 55_000L
    }
}

/** Cutting reply text into speakable clauses as it streams in. */
object ClauseSplitter {
    private val hardBreaks = setOf('。', '！', '？', '!', '?', '\n')
    /** A comma only ends a clause once the clause is at least this long, so speech does not stutter. */
    private const val COMMA_MIN_CHARS = 12
    /** A clause longer than this is cut even without punctuation, so speech starts and TTS limits hold. */
    private const val MAX_CLAUSE_CHARS = 180

    /**
     * The complete clauses in [text] starting at [from], and the offset just past them. The tail
     * after the last boundary is left for later text (or [remainder] when the reply is done).
     */
    fun completeClauses(text: String, from: Int): Pair<List<String>, Int> {
        val clauses = mutableListOf<String>()
        var start = from
        var i = from
        while (i < text.length) {
            val c = text[i]
            val boundary = c in hardBreaks || (c == '、' && i - start >= COMMA_MIN_CHARS)
            if (boundary || i - start >= MAX_CLAUSE_CHARS) {
                val clause = text.substring(start, i + 1).trim()
                if (clause.isNotEmpty()) clauses.add(clause)
                start = i + 1
            }
            i++
        }
        return clauses to start
    }

    /** What is left of [text] after [from], as one last clause; empty when nothing is left. */
    fun remainder(text: String, from: Int): String =
        if (from >= text.length) "" else text.substring(from).trim()

    /**
     * The breath after a clause: a sentence's end rests longer than a comma's, so the reading
     * does not run flat from clause to clause. Anything else (a cut-off long clause, the tail
     * of a reply) gets no added silence.
     */
    fun pauseAfterMs(clause: String): Long = when (clause.trimEnd().lastOrNull()) {
        '。', '！', '？', '!', '?' -> SENTENCE_PAUSE_MS
        '、', '，', ',' -> COMMA_PAUSE_MS
        else -> 0L
    }

    const val SENTENCE_PAUSE_MS = 250L
    const val COMMA_PAUSE_MS = 120L

    /** Reply text as speech: markdown marks and link targets would be read aloud, so they go. */
    fun cleanForSpeech(text: String): String = text
        .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
        .replace(Regex("""[*_`#>]"""), "")
        .replace(Regex("""\s+"""), " ")
        .trim()
}
