package com.ronish.voicekeyboard

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

class SpeechClient(
    context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(text: String)
        fun onInterim(text: String)
        fun onFinal(text: String)
        fun onRecordingChanged(recording: Boolean)
        fun onError(message: String)
    }

    private enum class State { IDLE, CONNECTING, RECORDING, STOPPING }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val silenceFrame: ByteString by lazy { ByteArray(16000).toByteString() }

    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var audioThread: Thread? = null
    @Volatile private var running = false
    @Volatile private var state = State.IDLE
    @Volatile private var speechActive = false
    @Volatile private var speechEnded = false
    @Volatile private var heardSound = false

    private val stopTimeoutRunnable = Runnable {
        if (state == State.STOPPING) {
            finishStop("Idle")
        }
    }

    fun isActive(): Boolean = state != State.IDLE

    fun start() {
        mainHandler.post {
            if (state != State.IDLE) return@post
            val token = Prefs.getToken(appContext)
            if (token.isBlank()) {
                listener.onError("Voice token is not set. Open Voice Keyboard settings.")
                return@post
            }

            val url = Prefs.buildWsUrl(appContext)
            val ident = UUID.randomUUID().toString().replace("-", "").take(8)
            val builder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")

            if (Prefs.getMode(appContext) == Prefs.MODE_ROOM) {
                builder
                    .header("X-Room", "p2-ime-$ident")
                    .header("X-Participant-Id", "ime-$ident")
                    .header("X-Participant-Name", "Keyboard")
                    .header("X-Participant-Role", "owner")
            }

            state = State.CONNECTING
            speechActive = false
            speechEnded = false
            heardSound = false
            listener.onStatus("Connecting")
            listener.onInterim("")

            val request = try {
                builder.build()
            } catch (e: Exception) {
                state = State.IDLE
                listener.onError("Invalid server URL: ${e.message}")
                return@post
            }
            val ws = try {
                client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    mainHandler.post {
                        if (this@SpeechClient.webSocket !== webSocket) {
                            webSocket.close(1000, "stale")
                            return@post
                        }
                        if (state == State.CONNECTING) {
                            state = State.RECORDING
                            listener.onRecordingChanged(true)
                            listener.onStatus("Listening")
                            startAudio(webSocket)
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    mainHandler.post {
                        if (this@SpeechClient.webSocket !== webSocket) return@post
                        handleServerEvent(text)
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    // Binary frames from the server (TTS / other mics) are ignored.
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    mainHandler.post {
                        if (this@SpeechClient.webSocket !== webSocket) return@post
                        if (state == State.STOPPING) {
                            finishStop("Idle")
                        } else if (state != State.IDLE) {
                            fail(reason.ifBlank { "Connection closed" })
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    mainHandler.post {
                        if (this@SpeechClient.webSocket !== webSocket) return@post
                        if (state == State.STOPPING) {
                            finishStop("Idle")
                        } else if (state != State.IDLE) {
                            val message = when (response?.code) {
                                401, 403 -> "Authentication failed — check voice token"
                                else -> t.message?.takeIf { it.isNotBlank() }
                                    ?.let { "Connection failed: $it" }
                                    ?: "Connection failed"
                            }
                            fail(message)
                        }
                    }
                }
                })
            } catch (e: Exception) {
                state = State.IDLE
                listener.onError("Could not connect: ${e.message}")
                return@post
            }
            webSocket = ws
        }
    }

    fun stop() {
        mainHandler.post {
            if (state != State.RECORDING) return@post
            state = State.STOPPING
            stopAudio()
            val ws = webSocket
            if (ws == null) {
                finishStop("Idle")
                return@post
            }
            val hadSpeech = speechActive || speechEnded
            val hadSound = heardSound
            if (!hadSpeech && !hadSound) {
                // Nothing was spoken: close immediately instead of waiting for a final.
                finishStop("Idle")
                return@post
            }
            listener.onStatus("Finishing")
            // Send 1 second of silence in two max-size frames so the VAD closes the utterance.
            ws.send(silenceFrame)
            ws.send(silenceFrame)
            val timeout = if (hadSpeech) 8000L else 6000L
            mainHandler.postDelayed(stopTimeoutRunnable, timeout)
        }
    }

    fun cancel() {
        mainHandler.post {
            if (state == State.IDLE && webSocket == null) return@post
            val ws = webSocket
            webSocket = null
            stopAudio()
            mainHandler.removeCallbacks(stopTimeoutRunnable)
            state = State.IDLE
            speechActive = false
            speechEnded = false
            heardSound = false
            ws?.close(1000, "cancel")
            listener.onRecordingChanged(false)
            listener.onInterim("")
            listener.onStatus("Idle")
        }
    }

    fun destroy() {
        cancel()
        client.dispatcher.cancelAll()
    }

    private fun handleServerEvent(text: String) {
        val event = try {
            JSONObject(text)
        } catch (_: Exception) {
            return
        }
        when (event.optString("type")) {
            "welcome", "ready" -> {
                if (state == State.RECORDING) listener.onStatus("Listening")
            }
            "speech_start" -> {
                speechActive = true
                speechEnded = false
                if (state == State.RECORDING) listener.onStatus("Listening")
            }
            "interim" -> {
                val t = event.optString("text")
                if (t.isNotBlank()) listener.onInterim(t)
            }
            "speech_end" -> {
                speechEnded = true
                if (state == State.RECORDING) listener.onStatus("Finishing")
            }
            "final" -> {
                val t = event.optString("text").trim()
                speechActive = false
                speechEnded = false
                heardSound = false
                listener.onInterim("")
                if (t.isNotEmpty()) listener.onFinal(t)
                if (state == State.STOPPING) {
                    finishStop("Idle")
                } else if (state == State.RECORDING) {
                    listener.onStatus("Listening")
                }
            }
            "error" -> {
                val msg = event.optString("message").ifBlank {
                    event.optString("code").ifBlank { "Server error" }
                }
                if (event.optString("code") == "mic_rate") {
                    listener.onError(msg)
                } else {
                    fail(msg)
                }
            }
            else -> {}
        }
    }

    private fun fail(message: String) {
        if (state == State.IDLE) return
        val ws = webSocket
        webSocket = null
        stopAudio()
        mainHandler.removeCallbacks(stopTimeoutRunnable)
        state = State.IDLE
        speechActive = false
        speechEnded = false
        heardSound = false
        ws?.close(1000, "error")
        listener.onRecordingChanged(false)
        listener.onInterim("")
        listener.onError(message)
        listener.onStatus("Idle")
    }

    private fun finishStop(status: String) {
        mainHandler.removeCallbacks(stopTimeoutRunnable)
        val ws = webSocket
        webSocket = null
        stopAudio()
        state = State.IDLE
        speechActive = false
        speechEnded = false
        heardSound = false
        ws?.close(1000, "done")
        listener.onRecordingChanged(false)
        listener.onInterim("")
        listener.onStatus(status)
    }

    @SuppressLint("MissingPermission")
    private fun startAudio(ws: WebSocket) {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            fail("Audio capture is not supported on this device")
            return
        }
        val bufSize = maxOf(minBuf, FRAME_BYTES * 4)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        } catch (e: Exception) {
            fail("Microphone error: ${e.message}")
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            fail("Microphone is not available")
            return
        }
        try {
            record.startRecording()
        } catch (e: Exception) {
            record.release()
            fail("Could not start microphone: ${e.message}")
            return
        }

        audioRecord = record
        running = true
        val thread = Thread {
            val buf = ByteArray(FRAME_BYTES)
            try {
                while (running) {
                    val n = record.read(buf, 0, buf.size)
                    if (n > 0) {
                        if (!heardSound && frameHasSound(buf, n)) heardSound = true
                        val data = if (n == buf.size) buf.copyOf() else buf.copyOf(n)
                        ws.send(data.toByteString())
                    } else if (n < 0) {
                        break
                    }
                }
            } catch (_: Exception) {
                // AudioRecord stopped or failed; the socket lifecycle handles cleanup.
            } finally {
                try {
                    record.stop()
                } catch (_: Exception) {
                }
                try {
                    record.release()
                } catch (_: Exception) {
                }
                if (audioRecord === record) audioRecord = null
            }
        }
        thread.name = "VoiceImeAudio"
        audioThread = thread
        thread.start()
    }

    private fun stopAudio() {
        running = false
        val record = audioRecord
        audioRecord = null
        try {
            record?.stop()
        } catch (_: Exception) {
        }
        audioThread = null
    }

    private fun frameHasSound(data: ByteArray, length: Int): Boolean {
        var i = 0
        while (i + 1 < length) {
            val sample = ((data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xFF)).toShort().toInt()
            if (sample > SOUND_THRESHOLD || sample < -SOUND_THRESHOLD) return true
            i += 2
        }
        return false
    }

    companion object {
        // 100 ms of 16 kHz mono PCM16 = 3200 bytes.
        private const val FRAME_BYTES = 3200
        private const val SOUND_THRESHOLD = 500
    }
}
