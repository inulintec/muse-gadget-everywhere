package ai.muse.gadgeteverywhere

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import ai.muse.gadgeteverywhere.Ui.dp

/**
 * Conversation mode's screen: one large button to start and end, the state, and Muse's last reply
 * as large subtitles. The conversation itself lives in [ConversationSession], so leaving this
 * screen (or the screen going off in a pocket) does not end it; the notification's End does.
 */
class ConversationActivity : Activity() {
    private lateinit var stateLabel: TextView
    private lateinit var subtitleLabel: TextView
    private lateinit var noteLabel: TextView
    private lateinit var toggle: Button
    private lateinit var voicePicker: Spinner
    private lateinit var voiceNote: TextView
    private lateinit var rateLabel: TextView
    private lateinit var pitchLabel: TextView
    private lateinit var rateSlider: SeekBar
    private lateinit var pitchSlider: SeekBar
    /** Spinner entries: the first is the engine default (null), the rest are voice names. */
    private var voiceNames: List<String?> = listOf(null)
    private var loadingVoices = false
    private val observer: () -> Unit = { render() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val (scroll, content) = Ui.screenFrame(this)
        content.addView(Ui.twoToneTitle(this, getString(R.string.conversation_title), "", 28f))
        content.addView(Ui.bodyText(this, 15f).apply {
            text = getString(R.string.conversation_help)
            setTextColor(getColor(R.color.ink_dim))
            setPadding(0, dp(6), 0, dp(12))
        })
        stateLabel = Ui.bodyText(this, 22f).apply { tag = "conversation_state" }
        content.addView(stateLabel)
        subtitleLabel = Ui.bodyText(this, 26f).apply {
            tag = "conversation_subtitle"
            setPadding(0, dp(16), 0, dp(16))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(subtitleLabel)
        noteLabel = Ui.bodyText(this, 14f).apply {
            tag = "conversation_note"
            setTextColor(getColor(R.color.ink_dim))
        }
        content.addView(noteLabel)
        toggle = Ui.primaryButton(this, getString(R.string.conversation_start)).apply {
            tag = "conversation_toggle"
            minHeight = dp(72)
            textSize = 20f
            setOnClickListener { if (ConversationSession.active) ConversationSession.end() else startWithPermissions() }
        }
        content.addView(toggle)
        content.addView(Ui.sectionTitle(this, getString(R.string.conversation_voice_title)))
        voicePicker = Spinner(this).apply {
            tag = "conversation_voice_picker"
            layoutParams = ViewGroup.LayoutParams(-1, -2)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    if (!loadingVoices) saveVoiceSettings()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        content.addView(voicePicker)
        voiceNote = Ui.bodyText(this, 14f).apply {
            tag = "conversation_voice_note"
            setTextColor(getColor(R.color.ink_dim))
        }
        content.addView(voiceNote)
        rateLabel = Ui.bodyText(this, 15f)
        content.addView(rateLabel)
        rateSlider = slider("conversation_rate_slider", VoiceSettings.rate(this),
            VoiceSettings.MIN_RATE, VoiceSettings.MAX_RATE) { showVoiceValues(); saveVoiceSettings() }
        content.addView(rateSlider)
        pitchLabel = Ui.bodyText(this, 15f)
        content.addView(pitchLabel)
        pitchSlider = slider("conversation_pitch_slider", VoiceSettings.pitch(this),
            VoiceSettings.MIN_PITCH, VoiceSettings.MAX_PITCH) { showVoiceValues(); saveVoiceSettings() }
        content.addView(pitchSlider)
        content.addView(Ui.secondaryButton(this, getString(R.string.conversation_voice_preview)).apply {
            tag = "conversation_voice_preview"
            setOnClickListener { previewVoice() }
        })
        showVoiceValues()
        setContentView(scroll)
        ConversationSession.observe(observer)
        render()
    }

    override fun onResume() {
        super.onResume()
        loadVoices()
    }

    /** The engine lives in the gadget service, so the voice list appears once it is connected. */
    private fun loadVoices() {
        val names = DeviceBridge.current?.media?.japaneseVoiceNames().orEmpty()
        voiceNames = listOf<String?>(null) + names
        val labels = listOf(getString(R.string.conversation_voice_default)) + names
        loadingVoices = true
        voicePicker.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val chosen = voiceNames.indexOf(VoiceSettings.voiceName(this))
        voicePicker.setSelection(if (chosen >= 0) chosen else 0)
        loadingVoices = false
        voiceNote.text = if (names.isEmpty()) getString(R.string.conversation_voice_unavailable) else ""
    }

    private fun slider(tagName: String, value: Float, lo: Float, hi: Float, onChange: () -> Unit): SeekBar =
        SeekBar(this).apply {
            tag = tagName
            max = ((hi - lo) * 100).toInt()
            progress = ((value - lo) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) { if (fromUser) onChange() }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }

    private fun sliderValue(slider: SeekBar, min: Float): Float = min + slider.progress / 100f

    private fun showVoiceValues() {
        rateLabel.text = getString(R.string.conversation_voice_rate,
            "%.2f".format(sliderValue(rateSlider, VoiceSettings.MIN_RATE)))
        pitchLabel.text = getString(R.string.conversation_voice_pitch,
            "%.2f".format(sliderValue(pitchSlider, VoiceSettings.MIN_PITCH)))
    }

    private fun saveVoiceSettings() {
        VoiceSettings.save(this,
            voiceNames.getOrNull(voicePicker.selectedItemPosition),
            sliderValue(rateSlider, VoiceSettings.MIN_RATE),
            sliderValue(pitchSlider, VoiceSettings.MIN_PITCH))
    }

    private fun previewVoice() {
        saveVoiceSettings()
        val spoken = DeviceBridge.current?.media?.speakPreview(
            getString(R.string.conversation_voice_preview_text),
            voiceNames.getOrNull(voicePicker.selectedItemPosition),
            sliderValue(rateSlider, VoiceSettings.MIN_RATE),
            sliderValue(pitchSlider, VoiceSettings.MIN_PITCH),
        ) ?: false
        if (!spoken) voiceNote.text = getString(R.string.conversation_voice_unavailable)
    }

    override fun onDestroy() {
        ConversationSession.unobserve(observer)
        super.onDestroy()
    }

    /**
     * The microphone is required; Bluetooth connect (Android 12+) only lets the conversation find
     * the headset's microphone, so refusing it still starts, on the phone's own microphone.
     */
    private fun startWithPermissions() {
        val missing = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (missing.isEmpty()) ConversationSession.start()
        else requestPermissions(missing.toTypedArray(), REQUEST_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return
        val mic = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
        if (mic < 0 || grantResults.getOrNull(mic) == PackageManager.PERMISSION_GRANTED) {
            ConversationSession.start()
        } else {
            noteLabel.text = getString(R.string.chat_voice_permission)
        }
    }

    private fun render() {
        val session = ConversationSession
        stateLabel.text = getString(when (session.state) {
            ConversationSession.State.IDLE -> R.string.conversation_idle
            ConversationSession.State.LISTENING -> R.string.conversation_listening
            ConversationSession.State.THINKING -> R.string.conversation_thinking
            ConversationSession.State.SPEAKING -> R.string.conversation_speaking
        })
        subtitleLabel.text = session.subtitle
        noteLabel.text = session.note
        toggle.text = getString(if (session.active) R.string.conversation_end else R.string.conversation_start)
        // The subtitles stay readable while it runs; the conversation itself also continues screen-off.
        if (session.active) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    companion object {
        private const val REQUEST_PERMISSIONS = 71
    }
}
