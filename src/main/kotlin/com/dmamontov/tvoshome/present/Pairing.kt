// Ported to Kotlin and modified by dmamontov for tvOS Home.
package com.dmamontov.tvoshome.present

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID

/**
 * Browser pairing (port of PairingManager.kt): a 6-digit PIN shown on the TV is exchanged once
 * for a bearer token the browser keeps. The PIN changes each time tvOS Home process starts.
 */
class Pairing(c: Context) {
    private val prefs: SharedPreferences
    val pin: String

    init {
        prefs = c.getApplicationContext().getSharedPreferences("present_pairing", Context.MODE_PRIVATE)
        pin = String.format(Locale.US, "%06d", SecureRandom().nextInt(1000000))
    }

    /**
     * Returns a new token when the PIN matches, else null. Each paired browser keeps its own token
     * (phones, laptops...), up to the last 20; pairing one no longer signs out the others.
     */
    fun pair(candidate: String?): String? {
        if (candidate == null || candidate.trim({ it <= ' ' }) != pin) return null
        val token = UUID.randomUUID().toString() + UUID.randomUUID().toString()
        val list = tokens()
        list.add(token)
        while (list.size > MAX_BROWSERS) list.removeAt(0)
        prefs.edit().putString("admin_tokens", list.joinToString(",")).remove("admin_token").apply()
        return token
    }

    /** Paired tokens, oldest first (the single token kept by earlier versions is carried over). */
    private fun tokens(): MutableList<String> {
        val list = java.util.ArrayList<String>()
        val saved = prefs.getString("admin_tokens", "")
        for (t in saved!!.split((",").toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()) if (!t.isEmpty()) list.add(t)
        val legacy = prefs.getString("admin_token", null)
        if (legacy != null && !list.contains(legacy)) list.add(0, legacy)
        return list
    }

    fun valid(token: String?): Boolean {
        if (token == null || token.isEmpty()) return false
        var ok = false
        // Constant-time comparison against every paired browser (AuthTokens.kt).
        for (expected in tokens()) ok = ok or MessageDigest.isEqual(token.toByteArray(), expected.toByteArray())
        return ok
    }

    companion object {

        const val MAX_BROWSERS: Int = 20
    }
}
