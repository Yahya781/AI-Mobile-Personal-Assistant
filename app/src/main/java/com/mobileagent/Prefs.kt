package com.mobileagent

import android.content.Context

/** Small settings shared by the app screen and the floating bubble. */
object Prefs {
    val LANGUAGES = listOf("English" to "en-US", "اردو (Urdu)" to "ur-PK")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("agent", Context.MODE_PRIVATE)

    fun languageIndex(ctx: Context) = prefs(ctx).getInt("lang", 0).coerceIn(0, LANGUAGES.lastIndex)

    fun setLanguageIndex(ctx: Context, i: Int) = prefs(ctx).edit().putInt("lang", i).apply()

    /** Switches to the next language and returns its display name. */
    fun cycleLanguage(ctx: Context): String {
        val next = (languageIndex(ctx) + 1) % LANGUAGES.size
        setLanguageIndex(ctx, next)
        return LANGUAGES[next].first
    }

    fun languageTag(ctx: Context) = LANGUAGES[languageIndex(ctx)].second

    fun wakeWordEnabled(ctx: Context) = prefs(ctx).getBoolean("wake_word", true)

    fun setWakeWordEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("wake_word", on).apply()
}
