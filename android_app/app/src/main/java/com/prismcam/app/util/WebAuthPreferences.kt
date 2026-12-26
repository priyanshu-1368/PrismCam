package com.prismcam.app.util

import android.content.Context
import java.security.SecureRandom

/**
 * Dedicated persistence for Web Control Server authentication PIN.
 * Uses SecureRandom 6-digit PINs by default and synchronous commit().
 */
object WebAuthPreferences {
    private const val PREFS_NAME = "prismcam_web_auth"
    private const val KEY_PIN = "web_access_pin"
    private val random = SecureRandom()

    fun getOrCreatePin(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_PIN, null)?.trim()
        if (!existing.isNullOrEmpty() && existing.length >= 4) return existing
        val generated = generatePin()
        savePin(context, generated)
        return generated
    }

    fun generatePin(): String = String.format("%06d", random.nextInt(1_000_000))

    fun savePin(context: Context, pin: String): Boolean {
        val clean = pin.trim()
        if (clean.length !in 4..16) return false
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.edit().putString(KEY_PIN, clean).commit()
    }

    fun regeneratePin(context: Context): String {
        val fresh = generatePin()
        savePin(context, fresh)
        return fresh
    }
}
