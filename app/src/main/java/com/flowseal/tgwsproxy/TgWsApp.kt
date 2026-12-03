package com.flowseal.tgwsproxy

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

class TgWsApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences(ProxyService.PREFS_NAME, MODE_PRIVATE)
        applyThemeMode(prefs.getString(ProxyService.KEY_THEME, "auto").orEmpty())
    }

    companion object {
        fun applyThemeMode(mode: String) {
            val nightMode = when (mode) {
                "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            AppCompatDelegate.setDefaultNightMode(nightMode)
        }
    }
}
