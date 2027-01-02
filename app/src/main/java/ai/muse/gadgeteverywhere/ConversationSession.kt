package ai.muse.gadgeteverywhere

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Conversation mode: one tap to start, then ordinary conversation with Muse herself.
 *
 * The loop is listen -> send the utterance as a voice note ([ChatClient.sendVoice], the same route
 * as the chat page's voice notes and a gadget's push-to-talk, so the reply is Muse's own, a few
 * seconds later) -> read the reply aloud clause by clause as it streams in ([NativeMedia.speakQueued])
 * -> listen again. The microphone is closed while Muse thinks and while she speaks, so she never
 * hears herself; barge-in is left for later. She only ever speaks in reply to an utterance sent
 * from here: a reply that arrives while listening is not read aloud.
 *
 * Held outside any Activity, like [CallSession], so the screen can go off in a pocket: the gadget
 * service carries the microphone foreground type for the length of the conversation
 * ([GadgetService.conversationActive]) and a partial wake lock keeps the loop running. Ending is
 * explicit: the button on the screen, or the notification's End action.
 *
 * Audio goes to a Bluetooth headset when one is connected (ordinary earbuds with a microphone):
 * communication mode plus [AudioManager.setCommunicationDevice] on Android 12 and later, the SCO
 * calls before that. Without a headset the phone's own microphone and speaker are used.
 */
object ConversationSession {
    enum class State { IDLE, LISTENING, THINKING, SPEAKING }

    /** How often the recorder's level is fed to the endpoint detector. */
    private const val POLL_MS = 100L
    /** While nobody speaks, the recording is thrown away and restarted this often, so an utterance keeps only a short lead-in. */
    private const val IDLE_RESTART_MS = 10_000L
    /** A recording shorter than this is not sent, whatever the detector said. */
    private const val MIN_WAV_BYTES = 8_000
    /** After the send result, how long a streamed reply may still finish before its remainder is spoken as it stands. */
    private const val STREAM_GRACE_MS = 3_000L
    /** No reply at all by now: give up on the turn and listen again. The send itself waits 120 s. */
    private const val THINKING_TIMEOUT_MS = 130_000L
    /** A Bluetooth headset needs a moment to open its microphone channel before recording hears it. */
    private const val SCO_SETTLE_MS = 700L
    /** Longest wait for the last clause to finish after the reply is whole, before listening anyway. */
    private const val SPEAKING_WATCHDOG_MS = 90_000L
    /** The wake lock's ceiling, so a forgotten conversation cannot hold the phone awake for ever. */
    private const val WAKE_LOCK_MS = 4 * 60 * 60 * 1000L

    private val main = Handler(Looper.getMainLooper())
    private val observers = CopyOnWriteArrayList<() -> Unit>()
    /** Opening and closing the live subscription may block; it happens here, one at a time. */
    private val live = Executors.newSingleThreadExecutor()
    private val app get() = GadgetApplication.app

    @Volatile var state: State = State.IDLE; private set
    /** The last reply, whole so far: the screen's subtitles. */
    @Volatile var subtitle: String = ""; private set
    /** A fixed sentence for the screen (an error, or which microphone is in use); never reply text. */
    @Volatile var note: String = ""; private set
    /** Between the start tap and Hey Muse letting go of the microphone. */
    @Volatile private var starting = false
    val active: Boolean get() = state != State.IDLE || starting

    // All below are main-thread only.
    private var generation = 0
    private var recorder: VoiceNoteRecorder? = null
    private val detector = EndpointDetector()
    private var subscription: ChatSubscription? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var routedBluetooth = false
    private var previousMode = AudioManager.MODE_NORMAL

    // One turn: an utterance sent, its reply streaming and being spoken.
    private var turnActive = false
    private var resultReceived = false
    private var streamSettled = false
    private var pendingClauses = 0
    private val replyParts = LinkedHashMap<String, String>()
    private val spokenUpTo = HashMap<String, Int>()
    private val doneIds = HashSet<String>()

    fun observe(listener: () -> Unit) { observers.add(listener) }
    fun unobserve(listener: () -> Unit) { observers.remove(listener) }
    private fun changed() { observers.forEach { it() } }

    /**
     * Start, if the microphone permission is already granted (the screen asks). Refuses, with a
     * note for the screen, while a call runs or the gadget service is not connected: the reply
     * stream and the speech engine both live in the service.
     */
    fun start() {
        if (active) return
        if (CallSession.isActive()) { note = app.getString(R.string.conversation_call_busy); changed(); return }
        if (DeviceBridge.current == null) { note = app.getString(R.string.conversation_needs_service); changed(); return }
        val gen = ++generation
        starting = true
        note = ""
        WakeWord.pause(WakeWord.CONVERSATION) { free ->
            if (gen != generation) return@pause   // ended while Hey Muse was letting go
            if (!free) {
                starting = false
                WakeWord.resume(WakeWord.CONVERSATION)
                note = app.getString(R.string.chat_voice_mic_failed); changed(); return@pause
            }
            begin(gen)
        }
        changed()
    }

    private fun begin(gen: Int) {
        starting = false
        GadgetService.conversationActive(true)
        wakeLock = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "musegadget:conversation")
            .apply { setReferenceCounted(false); acquire(WAKE_LOCK_MS) }
        routedBluetooth = routeBluetooth()
        note = app.getString(if (routedBluetooth) R.string.conversation_bluetooth_mic else R.string.conversation_phone_mic)
        subscribe(gen)
        // Give a Bluetooth microphone channel a moment to open before the first recording.
        if (routedBluetooth) main.postDelayed({ if (gen == generation) listen(gen) }, SCO_SETTLE_MS) else listen(gen)
        changed()
    }

    /** End the conversation: microphone closed, speech stopped, audio routing and Hey Muse restored. */
    fun end() {
        generation++
        starting = false
        main.removeCallbacks(poll)
        main.removeCallbacks(streamGrace)
        main.removeCallbacks(thinkingTimeout)
        main.removeCallbacks(speakingWatchdog)
        recorder?.cancel(); recorder = null
        DeviceBridge.current?.media?.stopSpeech()
        val sub = subscription; subscription = null
        if (sub != null) live.execute { sub.close() }
        restoreAudio()
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
        GadgetService.conversationActive(false)
        WakeWord.resume(WakeWord.CONVERSATION)
        turnActive = false; pendingClauses = 0
        state = State.IDLE
        changed()
    }

    // ---- Listening ----

    private val poll = object : Runnable {
        override fun run() {
            val r = recorder ?: return
            val gen = generation
            when (detector.feed(r.level(), SystemClock.elapsedRealtime())) {
                EndpointDetector.Event.UTTERANCE_ENDED -> { finishUtterance(gen); return }
                EndpointDetector.Event.NOISE_DISCARDED -> { restartRecorder(gen); return }
                else -> {}
            }
            if (!detector.speaking && r.elapsedMs >= IDLE_RESTART_MS) { restartRecorder(gen); return }
            main.postDelayed(this, POLL_MS)
        }
    }

    private fun listen(gen: Int) {
        if (gen != generation) return
        state = State.LISTENING
        detector.reset()
        val r = VoiceNoteRecorder(app)
        r.onLimit = { main.post { if (gen == generation && recorder === r) finishUtterance(gen) } }
        r.onEnded = {
            main.post {
                if (gen != generation || recorder !== r) return@post
                // The microphone died: send what was said, if anything, else say so and stop.
                if (detector.speaking) finishUtterance(gen)
                else { note = app.getString(R.string.chat_voice_mic_stopped); end() }
            }
        }
        if (!r.start()) {
            note = app.getString(R.string.chat_voice_mic_failed)
            end(); return
        }
        recorder = r
        main.removeCallbacks(poll)
        main.postDelayed(poll, POLL_MS)
        changed()
    }

    /** Throw the current recording away and listen on: idle silence, or a noise burst. */
    private fun restartRecorder(gen: Int) {
        recorder?.cancel(); recorder = null
        listen(gen)
    }

    private fun finishUtterance(gen: Int) {
        val r = recorder ?: return
        recorder = null
        main.removeCallbacks(poll)
        val wav = r.stop()
        if (wav == null || wav.size < MIN_WAV_BYTES) { listen(gen); return }
        state = State.THINKING
        turnActive = true; resultReceived = false; streamSettled = false; pendingClauses = 0
        replyParts.clear(); spokenUpTo.clear(); doneIds.clear()
        subtitle = ""
        subscription?.sending()   // our own message must not come back as one from elsewhere
        ChatClient.sendVoice(app, wav) { result -> if (gen == generation) onSendResult(gen, result) }
        main.removeCallbacks(thinkingTimeout)
        main.postDelayed(thinkingTimeout, THINKING_TIMEOUT_MS)
        changed()
    }

    private val thinkingTimeout = Runnable {
        if (!turnActive) return@Runnable
        note = app.getString(R.string.conversation_no_reply)
        turnActive = false
        listen(generation)
    }

    // ---- The reply: streamed clauses, spoken in order ----

    private fun subscribe(gen: Int) {
        val listener = object : ChatListener {
            override fun onUser(text: String) {}
            override fun onReply(messageId: String, text: String, done: Boolean) {
                main.post { if (gen == generation) replyArrived(gen, messageId, text, done) }
            }
            override fun onEnded(text: String) {
                // The stream ended; the send result still carries the reply, so the turn goes on without it.
                main.post { if (gen == generation) { subscription = null; settleStream(gen) } }
            }
        }
        live.execute {
            val sub = try { ChatClient.PythonSubscriber.subscribe(listener) } catch (_: Throwable) { null }
            main.post {
                if (gen != generation) { if (sub != null) live.execute { sub.close() } }
                else subscription = sub
            }
        }
    }

    private fun replyArrived(gen: Int, id: String, text: String, done: Boolean) {
        if (!turnActive || text.isBlank()) return   // not an answer to us: never spoken unprompted
        replyParts[id] = text
        subtitle = replyParts.values.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")
        val from = spokenUpTo[id] ?: 0
        val (clauses, next) = ClauseSplitter.completeClauses(text, from)
        spokenUpTo[id] = next
        clauses.forEach { speakClause(gen, it) }
        if (done) {
            doneIds.add(id)
            flushRemainder(gen, id)
            if (doneIds.containsAll(replyParts.keys)) settleStream(gen)
        }
        changed()
    }

    private fun flushRemainder(gen: Int, id: String) {
        val text = replyParts[id] ?: return
        val rest = ClauseSplitter.remainder(text, spokenUpTo[id] ?: 0)
        spokenUpTo[id] = text.length
        if (rest.isNotEmpty()) speakClause(gen, rest)
    }

    /** The streamed reply is whole (or will not grow): speak what is left of it, once. */
    private fun settleStream(gen: Int) {
        if (streamSettled) return
        streamSettled = true
        main.removeCallbacks(streamGrace)
        replyParts.keys.toList().forEach { flushRemainder(gen, it) }
        maybeResume(gen)
    }

    private val streamGrace = Runnable { settleStream(generation) }

    private fun onSendResult(gen: Int, result: JSONObject) {
        if (!turnActive) return
        resultReceived = true
        main.removeCallbacks(thinkingTimeout)
        subscription?.sent(if (result.optBoolean("ok")) result.toString() else null)
        if (!result.optBoolean("ok")) {
            note = app.getString(
                R.string.chat_failed,
                ErrorText.safe(app, result.optString("error", app.getString(R.string.err_no_detail))),
            )
            streamSettled = true
            maybeResume(gen)
            changed(); return
        }
        if (replyParts.isEmpty()) {
            // Nothing streamed (no subscription, or it ended): the result's reply is the whole answer.
            val text = ChatClient.replyText(result)
            if (text.isNotBlank()) {
                subtitle = text
                val (clauses, next) = ClauseSplitter.completeClauses(text, 0)
                clauses.forEach { speakClause(gen, it) }
                val rest = ClauseSplitter.remainder(text, next)
                if (rest.isNotEmpty()) speakClause(gen, rest)
            } else subtitle = app.getString(R.string.chat_no_reply)
            streamSettled = true
            maybeResume(gen)
        } else if (!streamSettled) {
            // The stream is still filling the reply in; give it a moment, then speak the rest as it stands.
            main.removeCallbacks(streamGrace)
            main.postDelayed(streamGrace, STREAM_GRACE_MS)
        }
        changed()
    }

    private fun speakClause(gen: Int, clause: String) {
        val spoken = ClauseSplitter.cleanForSpeech(clause)
        if (spoken.isEmpty()) return
        val media = DeviceBridge.current?.media
        pendingClauses++
        state = State.SPEAKING
        val queued = media?.speakQueued(spoken, Locale.getDefault().toLanguageTag(), ClauseSplitter.pauseAfterMs(clause)) {
            if (gen == generation) { pendingClauses--; maybeResume(gen); changed() }
        } ?: false
        if (!queued) {
            // No speech engine: the subtitles carry the reply, and the turn does not wait for a voice.
            pendingClauses--
            note = app.getString(R.string.conversation_no_speech)
        }
    }

    /** The turn is over once the result is in, the reply is whole, and the last clause has been spoken. */
    private fun maybeResume(gen: Int) {
        if (!turnActive || !resultReceived || !streamSettled) return
        if (pendingClauses > 0) {
            // A clause whose end never comes (the engine died quietly) must not hold the conversation.
            main.removeCallbacks(speakingWatchdog)
            main.postDelayed(speakingWatchdog, SPEAKING_WATCHDOG_MS)
            return
        }
        main.removeCallbacks(speakingWatchdog)
        turnActive = false
        listen(gen)
    }

    private val speakingWatchdog = Runnable {
        if (!turnActive) return@Runnable
        pendingClauses = 0
        maybeResume(generation)
    }

    // ---- Bluetooth headset routing ----

    private fun audioManager() = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /**
     * Send capture and playback to a connected Bluetooth headset, if there is one. True when routed.
     * Needs BLUETOOTH_CONNECT on Android 12+ for the device list; without it this quietly does not route.
     */
    private fun routeBluetooth(): Boolean {
        val audio = audioManager()
        previousMode = audio.mode
        return try {
            if (Build.VERSION.SDK_INT >= 31) {
                val headset = audio.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                } ?: return false
                audio.mode = AudioManager.MODE_IN_COMMUNICATION
                if (audio.setCommunicationDevice(headset)) true
                else { audio.mode = previousMode; false }
            } else {
                @Suppress("DEPRECATION")
                if (!audio.isBluetoothScoAvailableOffCall) return false
                audio.mode = AudioManager.MODE_IN_COMMUNICATION
                @Suppress("DEPRECATION")
                audio.startBluetoothSco()
                @Suppress("DEPRECATION")
                audio.isBluetoothScoOn = true
                true
            }
        } catch (_: Exception) {
            try { audio.mode = previousMode } catch (_: Exception) {}
            false
        }
    }

    private fun restoreAudio() {
        if (!routedBluetooth) return
        routedBluetooth = false
        val audio = audioManager()
        try {
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice()
            else {
                @Suppress("DEPRECATION")
                audio.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                audio.stopBluetoothSco()
            }
            audio.mode = previousMode
        } catch (_: Exception) {}
    }
}
