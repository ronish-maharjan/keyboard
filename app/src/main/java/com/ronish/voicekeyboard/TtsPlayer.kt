package com.ronish.voicekeyboard

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Sends text to the local pi-speech engine (/speak) and plays the returned WAV.
 */
class TtsPlayer(context: Context) {

    interface Listener {
        fun onSpeakingChanged(speaking: Boolean)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private var call: Call? = null
    private var player: MediaPlayer? = null
    private var tempFile: File? = null
    private var busy = false

    var listener: Listener? = null

    fun isBusy(): Boolean = busy

    fun speak(text: String) {
        mainHandler.post {
            stopInternal(notify = false)
            val token = Prefs.getToken(appContext)
            if (token.isBlank()) {
                listener?.onError("Voice token is not set. Open Voice Keyboard settings.")
                return@post
            }
            val url = try {
                Prefs.buildHttpBase(appContext) + "/speak"
            } catch (e: Exception) {
                listener?.onError("Invalid server URL: ${e.message}")
                return@post
            }
            val payload = try {
                JSONObject()
                    .put("text", text)
                    .put("engine", "supertonic")
                    .toString()
            } catch (_: Exception) {
                listener?.onError("Could not build speech request")
                return@post
            }
            val request = try {
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
            } catch (e: Exception) {
                listener?.onError("Invalid server URL: ${e.message}")
                return@post
            }

            busy = true
            listener?.onSpeakingChanged(true)

            val newCall = client.newCall(request)
            call = newCall
            newCall.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    mainHandler.post {
                        if (this@TtsPlayer.call !== call) return@post
                        finishWithError("Speech failed: ${e.message ?: "connection error"}")
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { resp ->
                            if (!resp.isSuccessful) {
                                val raw = resp.body?.string().orEmpty()
                                val msg = try {
                                    JSONObject(raw).optString("error")
                                } catch (_: Exception) {
                                    ""
                                }
                                throw IOException(
                                    "HTTP ${resp.code}" + if (msg.isNotBlank()) " — $msg" else ""
                                )
                            }
                            val bytes = resp.body?.bytes()
                                ?: throw IOException("Empty response")
                            if (bytes.isEmpty()) throw IOException("Empty audio")
                            val file = File(appContext.cacheDir, "tts_read.wav")
                            file.writeBytes(bytes)
                            file
                        }
                    }
                    mainHandler.post {
                        if (this@TtsPlayer.call !== call) {
                            result.getOrNull()?.delete()
                            return@post
                        }
                        result.onSuccess { file -> playFile(file) }
                            .onFailure { finishWithError("Speech failed: ${it.message}") }
                    }
                }
            })
        }
    }

    fun stop() {
        mainHandler.post { stopInternal(notify = true) }
    }

    fun destroy() {
        mainHandler.post { stopInternal(notify = false) }
        client.dispatcher.cancelAll()
    }

    private fun playFile(file: File) {
        tempFile = file
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setDataSource(file.absolutePath)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener {
                mainHandler.post { finish() }
            }
            mp.setOnErrorListener { _, _, _ ->
                mainHandler.post { finishWithError("Playback error") }
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            finishWithError("Playback failed: ${e.message}")
        }
    }

    private fun stopInternal(notify: Boolean) {
        val wasBusy = busy
        val activeCall = call
        call = null
        activeCall?.cancel()
        val mp = player
        player = null
        if (mp != null) {
            try {
                mp.stop()
            } catch (_: Exception) {
            }
            try {
                mp.release()
            } catch (_: Exception) {
            }
        }
        tempFile?.delete()
        tempFile = null
        busy = false
        if (notify && wasBusy) listener?.onSpeakingChanged(false)
    }

    private fun finish() {
        val mp = player
        player = null
        if (mp != null) {
            try {
                mp.release()
            } catch (_: Exception) {
            }
        }
        tempFile?.delete()
        tempFile = null
        call = null
        val wasBusy = busy
        busy = false
        if (wasBusy) listener?.onSpeakingChanged(false)
    }

    private fun finishWithError(message: String) {
        stopInternal(notify = false)
        listener?.onSpeakingChanged(false)
        listener?.onError(message)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
