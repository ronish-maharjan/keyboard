package com.ronish.voicekeyboard

import android.Manifest
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

class VoiceImeService : InputMethodService(), SpeechClient.Listener {

    private var recordButton: Button? = null
    private var backspaceButton: Button? = null
    private var enterButton: Button? = null
    private var modeButton: Button? = null
    private var switchKeyboardButton: Button? = null
    private var statusText: TextView? = null
    private var interimText: TextView? = null
    private var pulseAnimator: ValueAnimator? = null
    private var speechClient: SpeechClient? = null
    private var isRecording = false

    override fun onCreate() {
        super.onCreate()
        speechClient = SpeechClient(this, this)
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard, null)
        recordButton = view.findViewById(R.id.recordButton)
        backspaceButton = view.findViewById(R.id.backspaceButton)
        enterButton = view.findViewById(R.id.enterButton)
        modeButton = view.findViewById(R.id.modeButton)
        switchKeyboardButton = view.findViewById(R.id.switchKeyboardButton)
        statusText = view.findViewById(R.id.statusText)
        interimText = view.findViewById(R.id.interimText)

        recordButton?.setOnClickListener { onRecordClicked() }
        backspaceButton?.setOnClickListener { onBackspace() }
        enterButton?.setOnClickListener { onEnter() }
        modeButton?.setOnClickListener { onModeClicked() }
        switchKeyboardButton?.setOnClickListener { switchKeyboard() }

        updateModeLabel()
        updateRecordingUi(false)
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        updateModeLabel()
        if (!isRecording) {
            statusText?.text = "Idle"
            interimText?.text = ""
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        speechClient?.cancel()
        updateRecordingUi(false)
        statusText?.text = "Idle"
        interimText?.text = ""
    }

    override fun onDestroy() {
        stopPulse()
        speechClient?.destroy()
        speechClient = null
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun onRecordClicked() {
        val client = speechClient ?: return
        if (client.isActive()) {
            client.stop()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showErrorAndOpenSetup("Microphone permission is not granted")
            return
        }
        if (Prefs.getToken(this).isBlank()) {
            showErrorAndOpenSetup("Voice token is not set")
            return
        }
        statusText?.text = "Connecting…"
        interimText?.text = ""
        client.start()
    }

    private fun showErrorAndOpenSetup(message: String) {
        statusText?.text = message
        Toast.makeText(this, "$message — opening settings", Toast.LENGTH_SHORT).show()
        try {
            startActivity(
                Intent(this, SetupActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }

    private fun updateModeLabel() {
        val room = Prefs.getMode(this) == Prefs.MODE_ROOM
        modeButton?.text = if (room) "Mode: Room (live)" else "Mode: Listen"
    }

    private fun onModeClicked() {
        if (isRecording) return
        val newMode = if (Prefs.getMode(this) == Prefs.MODE_ROOM) {
            Prefs.MODE_LISTEN
        } else {
            Prefs.MODE_ROOM
        }
        Prefs.setMode(this, newMode)
        updateModeLabel()
        statusText?.text = if (newMode == Prefs.MODE_ROOM) {
            "Mode: Room — live interim text"
        } else {
            "Mode: Listen — final text only"
        }
    }

    private fun onBackspace() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else if (!ic.deleteSurroundingText(1, 0)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
    }

    private fun onEnter() {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val imeOptions = info?.imeOptions ?: 0
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    private fun switchKeyboard() {
        try {
            val imm = getSystemService(InputMethodManager::class.java)
            imm.showInputMethodPicker()
        } catch (_: Exception) {
            Toast.makeText(this, "Could not open keyboard picker", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateRecordingUi(recording: Boolean) {
        isRecording = recording
        val btn = recordButton ?: return
        modeButton?.isEnabled = !recording
        modeButton?.alpha = if (recording) 0.5f else 1f
        if (recording) {
            btn.setBackgroundResource(R.drawable.bg_record_active)
            btn.text = "■"
            startPulse()
        } else {
            stopPulse()
            btn.alpha = 1f
            btn.scaleX = 1f
            btn.scaleY = 1f
            btn.setBackgroundResource(R.drawable.bg_record)
            btn.text = "🎤"
        }
    }

    private fun startPulse() {
        stopPulse()
        val btn = recordButton ?: return
        pulseAnimator = ValueAnimator.ofFloat(1f, 0.75f, 1f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                btn.alpha = v
                btn.scaleX = 0.95f + 0.05f * v
                btn.scaleY = 0.95f + 0.05f * v
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    private fun commitFinalText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        val ic = currentInputConnection ?: return
        ic.commitText("$text ", 1)
    }

    // SpeechClient.Listener (always called on the main thread)

    override fun onStatus(text: String) {
        statusText?.text = text
    }

    override fun onInterim(text: String) {
        interimText?.text = text
    }

    override fun onFinal(text: String) {
        interimText?.text = ""
        commitFinalText(text)
    }

    override fun onRecordingChanged(recording: Boolean) {
        updateRecordingUi(recording)
    }

    override fun onError(message: String) {
        interimText?.text = ""
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
