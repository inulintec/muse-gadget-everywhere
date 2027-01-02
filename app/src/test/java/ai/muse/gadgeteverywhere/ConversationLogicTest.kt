package ai.muse.gadgeteverywhere

import ai.muse.gadgeteverywhere.EndpointDetector.Event
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationLogicTest {

    /** Feed [level] every 100 ms from [fromMs] to [toMs] inclusive; the events seen, in order. */
    private fun feed(detector: EndpointDetector, level: Float, fromMs: Long, toMs: Long): List<Event> {
        val events = mutableListOf<Event>()
        var t = fromMs
        while (t <= toMs) {
            val event = detector.feed(level, t)
            if (event != Event.NONE) events.add(event)
            t += 100
        }
        return events
    }

    @Test fun silenceNeverStarts() {
        val detector = EndpointDetector()
        assertEquals(emptyList<Event>(), feed(detector, 0.005f, 0, 5_000))
    }

    @Test fun speechThenSilenceEnds() {
        val detector = EndpointDetector()
        assertEquals(listOf(Event.SPEECH_STARTED), feed(detector, 0.1f, 0, 1_000))
        // 1.1 s of quiet is not enough; the next 100 ms ends it.
        assertEquals(emptyList<Event>(), feed(detector, 0.0f, 1_100, 2_100))
        assertEquals(listOf(Event.UTTERANCE_ENDED), feed(detector, 0.0f, 2_200, 2_200))
    }

    @Test fun shortBurstIsNoise() {
        val detector = EndpointDetector()
        assertEquals(listOf(Event.SPEECH_STARTED), feed(detector, 0.2f, 0, 200))
        assertEquals(listOf(Event.NOISE_DISCARDED), feed(detector, 0.0f, 300, 1_500))
    }

    @Test fun fadingVoiceContinuesBelowStartThreshold() {
        val detector = EndpointDetector()
        feed(detector, 0.1f, 0, 500)
        // Between the end and start thresholds: still speech, so the silence clock does not run.
        assertEquals(emptyList<Event>(), feed(detector, 0.02f, 600, 3_000))
        assertEquals(listOf(Event.UTTERANCE_ENDED), feed(detector, 0.0f, 3_100, 4_300))
    }

    @Test fun pauseInsideSpeechDoesNotEnd() {
        val detector = EndpointDetector()
        feed(detector, 0.1f, 0, 500)
        assertEquals(emptyList<Event>(), feed(detector, 0.0f, 600, 1_400))
        assertEquals(emptyList<Event>(), feed(detector, 0.1f, 1_500, 2_000))
        assertEquals(listOf(Event.UTTERANCE_ENDED), feed(detector, 0.0f, 2_100, 3_300))
    }

    @Test fun longSpeechIsCapped() {
        val detector = EndpointDetector()
        val events = feed(detector, 0.1f, 0, 60_000)
        assertEquals(listOf(Event.SPEECH_STARTED, Event.UTTERANCE_ENDED), events)
    }

    @Test fun clausesSplitAtSentenceEnds() {
        val (clauses, next) = ClauseSplitter.completeClauses("はい、聞こえています。今日はいい天気ですね。まだ途中", 0)
        assertEquals(listOf("はい、聞こえています。", "今日はいい天気ですね。"), clauses)
        assertEquals("まだ途中", ClauseSplitter.remainder("はい、聞こえています。今日はいい天気ですね。まだ途中", next))
    }

    @Test fun longClauseSplitsAtCommaShortOneDoesNot() {
        val text = "あのですね、これは少し長い前置きのあとで、続きが来ます。"
        val (clauses, _) = ClauseSplitter.completeClauses(text, 0)
        assertEquals(listOf("あのですね、これは少し長い前置きのあとで、", "続きが来ます。"), clauses)
    }

    @Test fun streamingOffsetsDoNotRepeat() {
        val first = "はい。"
        val (one, next) = ClauseSplitter.completeClauses(first, 0)
        assertEquals(listOf("はい。"), one)
        val grown = "はい。次の文です。途中"
        val (two, _) = ClauseSplitter.completeClauses(grown, next)
        assertEquals(listOf("次の文です。"), two)
    }

    @Test fun pauseAfterClauseFollowsPunctuation() {
        assertEquals(250L, ClauseSplitter.pauseAfterMs("はい、聞こえています。"))
        assertEquals(250L, ClauseSplitter.pauseAfterMs("本当ですか？"))
        assertEquals(120L, ClauseSplitter.pauseAfterMs("あのですね、これは少し長い前置きのあとで、"))
        assertEquals(0L, ClauseSplitter.pauseAfterMs("まだ途中"))
        assertEquals(0L, ClauseSplitter.pauseAfterMs(""))
    }

    @Test fun cleanForSpeechDropsMarkdown() {
        assertEquals(
            "詳しくは こちら を見てくださいね。",
            ClauseSplitter.cleanForSpeech("詳しくは **[こちら](https://example.com)** を見てくださいね。"),
        )
    }
}
