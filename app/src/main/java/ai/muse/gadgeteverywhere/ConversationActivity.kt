package ai.muse.gadgeteverywhere

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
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
        setContentView(scroll)
        ConversationSession.observe(observer)
        render()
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
