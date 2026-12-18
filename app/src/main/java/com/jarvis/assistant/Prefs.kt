package com.jarvis.assistant

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** All settings and secrets, stored encrypted with a key kept in the Android Keystore. */
object Prefs {
    @Volatile private var sp: SharedPreferences? = null

    fun get(c: Context): SharedPreferences {
        sp?.let { return it }
        synchronized(this) {
            sp?.let { return it }
            val key = MasterKey.Builder(c.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            val p = EncryptedSharedPreferences.create(
                c.applicationContext, "jarvis_secure", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            sp = p
            return p
        }
    }

    fun s(c: Context, k: String, d: String = ""): String = get(c).getString(k, d) ?: d
    fun put(c: Context, k: String, v: String) = get(c).edit().putString(k, v).apply()
    fun b(c: Context, k: String, d: Boolean): Boolean = get(c).getBoolean(k, d)
    fun putB(c: Context, k: String, v: Boolean) = get(c).edit().putBoolean(k, v).apply()
    fun f(c: Context, k: String, d: Float): Float = get(c).getFloat(k, d)
    fun putF(c: Context, k: String, v: Float) = get(c).edit().putFloat(k, v).apply()
    fun l(c: Context, k: String, d: Long): Long = get(c).getLong(k, d)
    fun putL(c: Context, k: String, v: Long) = get(c).edit().putLong(k, v).apply()

    // Common settings
    fun wake(c: Context) = s(c, "wake", "hey jarvis")
    fun name(c: Context) = s(c, "name", "Jarvis")
    fun lang(c: Context) = s(c, "lang", "en-IN")

    fun memory(c: Context): MutableList<String> {
        val out = mutableListOf<String>()
        try {
            val a = JSONArray(s(c, "memory", "[]"))
            for (i in 0 until a.length()) out.add(a.getString(i))
        } catch (_: Exception) {}
        return out
    }

    fun saveMemory(c: Context, list: List<String>) {
        val a = JSONArray()
        list.takeLast(200).forEach { a.put(it) }
        put(c, "memory", a.toString())
    }
}

/** PIN, spoken passphrase and lockout. Only salted PBKDF2 hashes are stored. */
object Security {
    private fun salt(c: Context): ByteArray {
        var s = Prefs.s(c, "salt")
        if (s.isEmpty()) {
            val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
            s = b.joinToString("") { "%02x".format(it) }
            Prefs.put(c, "salt", s)
        }
        return s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    fun hash(c: Context, secret: String): String {
        val spec = PBEKeySpec(secret.toCharArray(), salt(c), 40000, 256)
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return k.joinToString("") { "%02x".format(it) }
    }

    fun norm(t: String): String =
        t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    fun hasPin(c: Context) = Prefs.s(c, "pin").isNotEmpty()
    fun hasPhrase(c: Context) = Prefs.s(c, "phrase").isNotEmpty()
    fun setPin(c: Context, pin: String) = Prefs.put(c, "pin", hash(c, pin))
    fun setPhrase(c: Context, p: String) = Prefs.put(c, "phrase", if (p.isBlank()) "" else hash(c, norm(p)))

    fun lockedOutFor(c: Context): Long {
        val until = Prefs.l(c, "until", 0L)
        return (until - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    private fun result(c: Context, ok: Boolean): Boolean {
        if (ok) {
            Prefs.putL(c, "fails", 0); Prefs.putL(c, "until", 0)
        } else {
            val f = Prefs.l(c, "fails", 0) + 1
            Prefs.putL(c, "fails", f)
            if (f >= 5) {
                val mins = 5L shl (f - 5).toInt().coerceAtMost(5)
                Prefs.putL(c, "until", System.currentTimeMillis() + mins * 60_000)
            }
        }
        return ok
    }

    fun checkPin(c: Context, pin: String): Boolean {
        if (lockedOutFor(c) > 0) return false
        return result(c, hasPin(c) && hash(c, pin) == Prefs.s(c, "pin"))
    }

    fun checkPhrase(c: Context, said: String): Boolean {
        if (lockedOutFor(c) > 0) return false
        val n = norm(said)
        if (n.isEmpty() || !hasPhrase(c)) return false
        return result(c, hash(c, n) == Prefs.s(c, "phrase"))
    }

    fun triesLeft(c: Context) = (5 - Prefs.l(c, "fails", 0)).coerceAtLeast(0)
}
