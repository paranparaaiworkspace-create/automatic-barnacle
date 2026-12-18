package com.jarvis.assistant

import android.Manifest
import android.app.KeyguardManager
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import android.text.InputType
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import org.json.JSONObject

/** Fingerprint/face, app PIN or spoken passphrase before sensitive things. */
object Gate {
    fun confirm(
        a: AppCompatActivity, title: String, detail: String,
        listenOnce: (((String) -> Unit) -> Unit)?, done: (Boolean) -> Unit
    ) {
        val wait = Security.lockedOutFor(a)
        if (wait > 0) {
            done(false); return
        }
        val useBio = Prefs.b(a, "biometric", true) &&
            BiometricManager.from(a).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        if (useBio) {
            val prompt = BiometricPrompt(a, ContextCompat.getMainExecutor(a), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) = done(true)
                override fun onAuthenticationError(code: Int, msg: CharSequence) {
                    if (code == BiometricPrompt.ERROR_NEGATIVE_BUTTON && (Security.hasPin(a) || Security.hasPhrase(a))) pinOrPhrase(a, title, listenOnce, done)
                    else done(false)
                }
            })
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title).setSubtitle(detail)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .setNegativeButtonText(if (Security.hasPin(a) || Security.hasPhrase(a)) "Use PIN or passphrase" else "Cancel")
                .build()
            prompt.authenticate(info)
        } else if (Security.hasPin(a) || Security.hasPhrase(a)) {
            pinOrPhrase(a, title, listenOnce, done)
        } else {
            done(true) // no protection set up yet
        }
    }

    fun pinOrPhrase(a: AppCompatActivity, title: String, listenOnce: (((String) -> Unit) -> Unit)?, done: (Boolean) -> Unit) {
        val input = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "App PIN"
        }
        val b = AlertDialog.Builder(a).setTitle(title)
            .setMessage(if (Security.hasPin(a)) "Enter your app PIN" else "Say your secret passphrase")
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> done(false) }
        if (Security.hasPin(a)) {
            b.setView(input).setPositiveButton("OK") { _, _ ->
                done(Security.checkPin(a, input.text.toString().trim()))
            }
        }
        if (Security.hasPhrase(a) && listenOnce != null) {
            b.setNeutralButton("Say passphrase") { _, _ ->
                listenOnce { said -> done(Security.checkPhrase(a, said)) }
            }
        }
        b.show()
    }
}

object Actions {
    private val SENSITIVE = setOf("call", "sms", "whatsapp")
    private val SAFE_WHEN_LOCKED = setOf("timer", "alarm", "flashlight", "volume", "set_language", "translator", "stop", "remember")

    /**
     * Runs one action from the brain. Calls done(message) with an extra line to speak, or null.
     */
    fun run(a: AppCompatActivity, act: JSONObject, listenOnce: ((String) -> Unit) -> Unit, done: (String?) -> Unit) {
        val type = act.optString("type")
        val km = a.getSystemService(KeyguardManager::class.java)
        val locked = km.isKeyguardLocked
        val go = {
            if (type in SENSITIVE) {
                val who = act.optString("name").ifBlank { act.optString("number") }
                Gate.confirm(a, "Confirm ${type.uppercase()}", who, listenOnce) { ok ->
                    if (ok) done(exec(a, act)) else done("Not verified, so I stopped.")
                }
            } else done(exec(a, act))
        }
        if (locked && Prefs.b(a, "lockLimits", true) && type !in SAFE_WHEN_LOCKED) {
            km.requestDismissKeyguard(a, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { go() }
                override fun onDismissCancelled() { done("Please unlock your phone for that.") }
                override fun onDismissError() { done("Please unlock your phone for that.") }
            })
        } else go()
    }

    private fun has(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED

    fun findNumber(c: Context, name: String): Pair<String, String>? {
        if (name.isBlank() || !has(c, Manifest.permission.READ_CONTACTS)) return null
        val n = Security.norm(name)
        var best: Pair<String, String>? = null
        var bestScore = 0
        c.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )?.use { cur ->
            while (cur.moveToNext()) {
                val dn = cur.getString(0) ?: continue
                val d = Security.norm(dn)
                val score = when {
                    d == n -> 3
                    d.startsWith(n) || n.startsWith(d) -> 2
                    d.split(" ").any { it == n } || d.contains(n) -> 1
                    else -> 0
                }
                if (score > bestScore) { bestScore = score; best = dn to cur.getString(1) }
            }
        }
        return best
    }

    private fun number(c: Context, act: JSONObject): Pair<String, String>? {
        val num = act.optString("number").filter { it.isDigit() || it == '+' }
        if (num.length >= 5) return act.optString("name").ifBlank { num } to num
        return findNumber(c, act.optString("name"))
    }

    private fun start(a: AppCompatActivity, i: Intent): Boolean = try {
        a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }

    private fun url(a: AppCompatActivity, u: String) = start(a, Intent(Intent.ACTION_VIEW, Uri.parse(u)))
    private fun enc(s: String) = Uri.encode(s)

    private fun exec(a: AppCompatActivity, act: JSONObject): String? {
        when (act.optString("type")) {
            "call" -> {
                val (who, num) = number(a, act) ?: return "I couldn't find ${act.optString("name")} in your contacts."
                val i = Intent(if (has(a, Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:$num"))
                return if (start(a, i)) null else "I couldn't start the call to $who."
            }
            "sms" -> {
                val (who, num) = number(a, act) ?: return "I couldn't find ${act.optString("name")} in your contacts."
                val text = act.optString("text")
                if (has(a, Manifest.permission.SEND_SMS) && text.isNotBlank()) {
                    val sm = if (Build.VERSION.SDK_INT >= 31) a.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
                    sm.sendMultipartTextMessage(num, null, sm.divideMessage(text), null, null)
                    return "Message sent to $who."
                }
                start(a, Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$num")).putExtra("sms_body", text))
                return null
            }
            "whatsapp" -> {
                val (_, num0) = number(a, act) ?: return "I couldn't find ${act.optString("name")} in your contacts."
                var num = num0.filter { it.isDigit() }
                if (num.length == 10) num = "91$num"
                val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$num?text=${enc(act.optString("text"))}"))
                if (isInstalled(a, "com.whatsapp")) i.setPackage("com.whatsapp")
                start(a, i)
                return "WhatsApp is open with your message; press send."
            }
            "open_app" -> return openApp(a, act.optString("app"))
            "alarm" -> {
                val i = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, act.optInt("hour"))
                    .putExtra(AlarmClock.EXTRA_MINUTES, act.optInt("minute"))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, act.optString("label", "Jarvis"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                return if (start(a, i)) null else "Your clock app didn't accept the alarm."
            }
            "timer" -> {
                val i = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, act.optInt("seconds", 60))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, act.optString("label", "Timer"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                return if (start(a, i)) null else "Your clock app didn't accept the timer."
            }
            "flashlight" -> return try {
                val cm = a.getSystemService(CameraManager::class.java)
                val id = cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                cm.setTorchMode(id, act.optBoolean("on", true)); null
            } catch (_: Exception) { "I couldn't reach the flashlight." }
            "volume" -> {
                val am = a.getSystemService(AudioManager::class.java)
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, (act.optInt("level", 50).coerceIn(0, 100) * max) / 100, AudioManager.FLAG_SHOW_UI)
                return null
            }
            "navigate" -> {
                val p = act.optString("place")
                if (!start(a, Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${enc(p)}"))))
                    url(a, "https://www.google.com/maps/dir/?api=1&destination=${enc(p)}")
                return null
            }
            "maps" -> { url(a, "https://www.google.com/maps/search/?api=1&query=${enc(act.optString("query"))}"); return null }
            "youtube" -> {
                val q = act.optString("query")
                val i = Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", q)
                if (!start(a, i)) url(a, "https://www.youtube.com/results?search_query=${enc(q)}")
                return null
            }
            "music" -> { url(a, "https://music.youtube.com/search?q=${enc(act.optString("query"))}"); return null }
            "search" -> {
                val q = act.optString("query")
                if (!start(a, Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q)))
                    url(a, "https://www.google.com/search?q=${enc(q)}")
                return null
            }
            "web" -> {
                val u = act.optString("url")
                return if (u.startsWith("https://") && url(a, u)) null else "I can only open secure https links."
            }
            "settings" -> {
                val i = when (act.optString("panel")) {
                    "wifi" -> Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS)
                    "internet" -> Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS)
                    "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
                    "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
                    "battery" -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
                    else -> Intent(Settings.ACTION_SETTINGS)
                }
                start(a, i); return null
            }
            "set_language" -> {
                val code = act.optString("code")
                if (code.isNotBlank()) Prefs.put(a, "lang", code)
                return null
            }
            "translator" -> {
                val to = act.optString("to")
                Prefs.put(a, "translateTo", if (to == "off") "" else to)
                return null
            }
            "remember" -> {
                val f = act.optString("fact").trim()
                if (f.isNotEmpty()) Prefs.saveMemory(a, Prefs.memory(a) + f)
                return null
            }
            "forget" -> {
                val t = Security.norm(act.optString("text"))
                if (t.isNotEmpty()) Prefs.saveMemory(a, Prefs.memory(a).filterNot { Security.norm(it).contains(t) })
                return null
            }
        }
        return null
    }

    private fun isInstalled(c: Context, pkg: String) = try {
        c.packageManager.getPackageInfo(pkg, 0); true
    } catch (_: Exception) { false }

    private fun openApp(a: AppCompatActivity, name: String): String? {
        val pm = a.packageManager
        val want = Security.norm(name)
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val hit = apps.maxByOrNull { ri ->
            val l = Security.norm(ri.loadLabel(pm).toString())
            when { l == want -> 3; l.startsWith(want) || want.startsWith(l) -> 2; l.contains(want) -> 1; else -> 0 }
        }
        if (hit != null) {
            val l = Security.norm(hit.loadLabel(pm).toString())
            if (l == want || l.contains(want) || want.contains(l)) {
                val i = pm.getLaunchIntentForPackage(hit.activityInfo.packageName) ?: return "I couldn't open $name."
                start(a, i); return null
            }
        }
        url(a, "https://play.google.com/store/search?q=${enc(name)}&c=apps")
        return "$name isn't installed, so I opened the Play Store."
    }
}
