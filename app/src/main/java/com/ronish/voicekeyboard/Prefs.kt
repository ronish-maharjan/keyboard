package com.ronish.voicekeyboard

import android.content.Context

object Prefs {
    private const val NAME = "voice_keyboard_prefs"
    private const val KEY_SERVER_BASE = "server_base"
    private const val KEY_TOKEN = "token"
    private const val KEY_MODE = "mode"
    private const val KEY_SILENCE = "silence"

    const val MODE_ROOM = "room"
    const val MODE_LISTEN = "listen"

    const val DEFAULT_SERVER_BASE = "ws://127.0.0.1:8000"
    const val DEFAULT_SILENCE = "0.8"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getServerBase(context: Context): String =
        prefs(context).getString(KEY_SERVER_BASE, DEFAULT_SERVER_BASE) ?: DEFAULT_SERVER_BASE

    fun setServerBase(context: Context, value: String) {
        prefs(context).edit().putString(KEY_SERVER_BASE, value.trim()).apply()
    }

    fun getToken(context: Context): String =
        prefs(context).getString(KEY_TOKEN, "") ?: ""

    fun setToken(context: Context, value: String) {
        prefs(context).edit().putString(KEY_TOKEN, value.trim()).apply()
    }

    fun getMode(context: Context): String =
        prefs(context).getString(KEY_MODE, MODE_ROOM) ?: MODE_ROOM

    fun setMode(context: Context, value: String) {
        prefs(context).edit().putString(KEY_MODE, value).apply()
    }

    fun getSilence(context: Context): String =
        prefs(context).getString(KEY_SILENCE, DEFAULT_SILENCE) ?: DEFAULT_SILENCE

    fun setSilence(context: Context, value: String) {
        prefs(context).edit().putString(KEY_SILENCE, value.trim()).apply()
    }

    fun buildHttpBase(context: Context): String {
        var base = getServerBase(context).trim().trimEnd('/')
        if (base.startsWith("ws://")) {
            base = "http://" + base.removePrefix("ws://")
        } else if (base.startsWith("wss://")) {
            base = "https://" + base.removePrefix("wss://")
        }
        if (base.endsWith("/listen")) {
            base = base.removeSuffix("/listen")
        } else if (base.endsWith("/room")) {
            base = base.removeSuffix("/room")
        }
        return base
    }

    fun buildWsUrl(context: Context): String {
        var base = getServerBase(context).trim().trimEnd('/')
        if (base.startsWith("http://")) {
            base = "ws://" + base.removePrefix("http://")
        } else if (base.startsWith("https://")) {
            base = "wss://" + base.removePrefix("https://")
        }
        if (base.endsWith("/listen")) {
            base = base.removeSuffix("/listen")
        } else if (base.endsWith("/room")) {
            base = base.removeSuffix("/room")
        }
        val path = if (getMode(context) == MODE_LISTEN) "/listen" else "/room"
        val silence = getSilence(context).toFloatOrNull()?.coerceIn(0.3f, 2.0f) ?: 0.8f
        return "$base$path?silence=$silence"
    }
}
