package com.ronish.voicekeyboard

import android.Manifest
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast

class VoiceImeService : InputMethodService(), SpeechClient.Listener {

    private var recordButton: ImageButton? = null
    private var readButton: ImageButton? = null
    private var backspaceButton: ImageButton? = null
    private var enterButton: ImageButton? = null
    private var switchKeyboardButton: ImageButton? = null
    private var modeButton: Button? = null
    private var statusText: TextView? = null
    private var pulseAnimator: ValueAnimator? = null
    private var speechClient: SpeechClient? = null
    private var isRecording = false
    private val repeatHandler = Handler(Looper.getMainLooper())
    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            deleteOnce()
            repeatHandler.postDelayed(this, BACKSPACE_REPEAT_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        speechClient = SpeechClient(this, this)
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard, null)
        recordButton = view.findViewById(R.id.recordButton)
        readButton = view.findViewById(R.id.readButton)
        backspaceButton = view.findViewById(R.id.backspaceButton)
        enterButton = view.findViewById(R.id.enterButton)
        switchKeyboardButton = view.findViewById(R.id.switchKeyboardButton)
        modeButton = view.findViewById(R.id.modeButton)
        statusText = view.findViewById(R.id.statusText)

        recordButton?.setOnClickListener { onRecordClicked() }
        readButton?.setOnClickListener { onReadClicked() }
        backspaceButton?.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.alpha = 0.55f
                    deleteOnce()
                    repeatHandler.removeCallbacks(backspaceRepeatRunnable)
                    repeatHandler.postDelayed(backspaceRepeatRunnable, BACKSPACE_INITIAL_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    v.alpha = 1f
                    repeatHandler.removeCallbacks(backspaceRepeatRunnable)
                    true
                }
                else -> false
            }
        }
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
        if (!isRecording) statusText?.text = "Idle"
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        stopBackspaceRepeat()
        speechClient?.cancel()
        updateRecordingUi(false)
        statusText?.text = "Idle"
    }

    override fun onDestroy() {
        stopPulse()
        stopBackspaceRepeat()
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
            showErrorAndOpenSetup("Microphone permission needed")
            return
        }
        if (Prefs.getToken(this).isBlank()) {
            showErrorAndOpenSetup("Voice token needed")
            return
        }
        statusText?.text = "Connecting"
        client.start()
    }

    private fun onReadClicked() {
        val service = ReadScreenService.instance
        if (service != null) {
            service.toggleOrStartSelection()
            return
        }
        Toast.makeText(
            this,
            "Enable Voice Keyboard in Accessibility settings to read the screen",
            Toast.LENGTH_LONG
        ).show()
        ReadScreenService.openAccessibilitySettings(this)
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
        modeButton?.text = if (Prefs.getMode(this) == Prefs.MODE_ROOM) "Room" else "Listen"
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
        statusText?.text = "Idle"
    }

    private fun deleteOnce() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else if (!ic.deleteSurroundingText(1, 0)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
    }

    private fun stopBackspaceRepeat() {
        repeatHandler.removeCallbacks(backspaceRepeatRunnable)
        backspaceButton?.let {
            it.alpha = 1f
            it.isPressed = false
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
        readButton?.isEnabled = !recording
        readButton?.alpha = if (recording) 0.5f else 1f
        if (recording) {
            btn.setBackgroundResource(R.drawable.bg_record_active)
            btn.setImageResource(R.drawable.ic_stop)
            btn.contentDescription = "Stop recording"
            startPulse()
        } else {
            stopPulse()
            btn.alpha = 1f
            btn.scaleX = 1f
            btn.scaleY = 1f
            btn.setBackgroundResource(R.drawable.bg_record)
            btn.setImageResource(R.drawable.ic_mic)
            btn.contentDescription = "Record"
        }
    }

    private fun startPulse() {
        stopPulse()
        val btn = recordButton ?: return
        pulseAnimator = ValueAnimator.ofFloat(1f, 0.82f, 1f).apply {
            duration = 1100L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                btn.alpha = v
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
        // Minimal UI: live interim text is intentionally not displayed.
    }

    override fun onFinal(text: String) {
        commitFinalText(text)
    }

    override fun onRecordingChanged(recording: Boolean) {
        updateRecordingUi(recording)
    }

    override fun onError(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val BACKSPACE_INITIAL_DELAY_MS = 400L
        private const val BACKSPACE_REPEAT_MS = 60L
    }
}
