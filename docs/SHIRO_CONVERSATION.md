# Conversation mode (this fork)

A dedicated conversation screen, added for one person's phone (a Pixel 6 with ordinary Bluetooth
earbuds): tap Start once, then talk normally. Each utterance is sent as a voice note through the
same route as the chat page's voice notes, so the reply comes from Muse herself — her usual
personality and memory, a few seconds later — and is read aloud clause by clause as it streams in.
This deliberately avoids the realtime voice-call route, whose fast front model can drift from her
usual character. A pause of a few seconds before the reply is accepted; there is no fast
backchannel.

## How it works

- Entry: Chat page → "Conversation with Muse" (`ConversationActivity`).
- The loop lives in `ConversationSession`, outside the Activity: listen → detect end of speech
  (`EndpointDetector`, constants at the top of `ConversationLogic.kt`) → `ChatClient.sendVoice` →
  streamed reply clauses spoken via `NativeMedia.speakQueued` → listen again.
- The microphone is closed while Muse thinks and speaks, so she never hears herself. Barge-in is
  not implemented yet. Speech during thinking/speaking is not captured.
- She only speaks in reply to an utterance sent from this screen. Replies arriving while
  listening are not read aloud.
- Bluetooth headset: communication mode + `setCommunicationDevice` (Android 12+), SCO calls on
  older versions. Without a headset, or without the Bluetooth permission, the phone's own
  microphone is used. The screen says which.
- Screen off: the gadget service carries the microphone foreground-service type for the length of
  the conversation, with a notification that can end it, and a partial wake lock (4 h ceiling)
  keeps the loop running in a pocket. The gadget service must be running and connected to start.
- Hey Muse is paused for the whole conversation and restored at the end.

## Not yet verified

- Compilation and unit tests run in GitHub Actions (`.github/workflows/build.yml`), not locally.
- Bluetooth microphone routing and audio quality on the actual earbuds.
- Endpoint thresholds against street noise; a very short utterance (under ~0.4 s of speech) is
  treated as noise.
- Device TTS voice quality for Japanese; this is the phone's speech engine, not Muse's call voice.

Build trigger: Actions enabled on the fork 2026-12-31.

## Voice settings (v2, 2027-01-02)

On-device test succeeded: Muse herself replies, quickly. The device TTS voice sounded flat,
like old reading software, so the conversation screen gained voice settings: pick from the
engine's Japanese voices, speed and pitch sliders (defaults 0.92 / 0.95, a little slower and
lower), and a try-it button. Settings persist in SharedPreferences. Clauses now rest after
punctuation: 250 ms of silence after a sentence end, 120 ms after a comma clause.
