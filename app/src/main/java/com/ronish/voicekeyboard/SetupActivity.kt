package com.ronish.voicekeyboard

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class SetupActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var endpointText: TextView
    private lateinit var serverUrlInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var silenceInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)

        statusText = findViewById(R.id.setupStatus)
        endpointText = findViewById(R.id.endpointText)
        serverUrlInput = findViewById(R.id.serverUrlInput)
        tokenInput = findViewById(R.id.tokenInput)
        silenceInput = findViewById(R.id.silenceInput)

        serverUrlInput.setText(Prefs.getServerBase(this))
        tokenInput.setText(Prefs.getToken(this))
        silenceInput.setText(Prefs.getSilence(this))
        updateEndpointPreview()

        findViewById<Button>(R.id.grantMicButton).setOnClickListener {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Microphone permission already granted", Toast.LENGTH_SHORT).show()
            } else {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            }
        }

        findViewById<Button>(R.id.enableKeyboardButton).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open keyboard settings", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.enableAccessibilityButton).setOnClickListener {
            if (ReadScreenService.isEnabled(this)) {
                Toast.makeText(this, "Screen reading is already enabled", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Select Voice Keyboard under Accessibility", Toast.LENGTH_LONG).show()
                ReadScreenService.openAccessibilitySettings(this)
            }
        }

        findViewById<Button>(R.id.switchKeyboardButton).setOnClickListener {
            try {
                val imm = getSystemService(InputMethodManager::class.java)
                imm.showInputMethodPicker()
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open keyboard picker", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.saveButton).setOnClickListener { saveSettings() }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            Toast.makeText(
                this,
                if (granted) "Microphone permission granted" else "Microphone permission denied",
                Toast.LENGTH_SHORT
            ).show()
            updateStatus()
        }
    }

    private fun updateStatus() {
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val imm = getSystemService(InputMethodManager::class.java)
        val imeOk = imm.enabledInputMethodList.any { it.packageName == packageName }
        val accessibilityOk = ReadScreenService.isEnabled(this)
        val mode = if (Prefs.getMode(this) == Prefs.MODE_ROOM) "Room (live interim)" else "Listen"
        statusText.text = buildString {
            append("Microphone permission: ")
            append(if (micOk) "granted ✓" else "not granted ✗")
            append("\nKeyboard enabled: ")
            append(if (imeOk) "yes ✓" else "not yet — tap Enable keyboard")
            append("\nScreen reading (accessibility): ")
            append(if (accessibilityOk) "enabled ✓" else "not enabled ✗")
            append("\nMode: ")
            append(mode)
        }
    }

    private fun updateEndpointPreview() {
        val url = try {
            Prefs.buildWsUrl(this)
        } catch (_: Exception) {
            Prefs.DEFAULT_SERVER_BASE + "/room"
        }
        endpointText.text = "Endpoint: $url"
    }

    private fun saveSettings() {
        val url = serverUrlInput.text.toString().trim()
        if (url.isBlank()) {
            Toast.makeText(this, "Server URL cannot be empty", Toast.LENGTH_SHORT).show()
            return
        }
        val token = tokenInput.text.toString().trim()
        if (token.isBlank()) {
            Toast.makeText(this, "Voice token cannot be empty", Toast.LENGTH_SHORT).show()
            return
        }
        val silence = (silenceInput.text.toString().trim().toFloatOrNull() ?: 0.8f)
            .coerceIn(0.3f, 2.0f)
        Prefs.setServerBase(this, url)
        Prefs.setToken(this, token)
        Prefs.setSilence(this, silence.toString())
        silenceInput.setText(silence.toString())
        updateEndpointPreview()
        updateStatus()
        Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_MIC = 1001
    }
}
