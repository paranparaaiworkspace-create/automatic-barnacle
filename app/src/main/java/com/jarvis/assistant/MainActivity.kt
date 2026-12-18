package com.jarvis.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.biometric.BiometricManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private val CY = Color.parseColor("#4FD8FF")
    private val INK = Color.parseColor("#E4F6FF")
    private val DIM = Color.parseColor("#8FB6C6")
    private val PANEL = Color.parseColor("#0A1F2A")
    private lateinit var col: LinearLayout
    private lateinit var statusTv: TextView
    private lateinit var startBtn: Button
    private lateinit var voiceTv: TextView
    private lateinit var memTv: TextView
    private val saves = mutableListOf<() -> Unit>()

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#04121A")) }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18f), dp(24f), dp(18f), dp(60f)) }
        scroll.addView(col)
        setContentView(scroll)
        val needAuth = Prefs.b(this, "lockApp", true) && (Security.hasPin(this) ||
            BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS) &&
            Prefs.b(this, "setupDone", false)
        if (needAuth) {
            col.visibility = View.INVISIBLE
            Gate.confirm(this, "Unlock ${Prefs.name(this)}", "Settings are protected", null) { ok ->
                if (ok) { col.visibility = View.VISIBLE; build() } else finish()
            }
        } else build()
    }

    // ---------- UI helpers ----------
    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(6f), 0, dp(4f))
    }
    private fun header(s: String) = col.addView(text(s.uppercase(), 18f, CY, true).apply {
        letterSpacing = 0.08f; setPadding(0, dp(26f), 0, dp(6f))
    })
    private fun note(s: String) = col.addView(text(s, 13f, DIM))
    private fun bg(c: Int, stroke: Int = 0) = GradientDrawable().apply {
        cornerRadius = dp(12f).toFloat(); setColor(c); if (stroke != 0) setStroke(dp(1f), stroke)
    }
    private fun button(s: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 15f
        setTextColor(if (primary) Color.parseColor("#04121A") else INK)
        background = bg(if (primary) CY else PANEL, if (primary) 0 else Color.parseColor("#16394A"))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50f)).apply { topMargin = dp(8f) }
    }.also { col.addView(it) }
    private fun field(label: String, value: String, secret: Boolean = false, numeric: Boolean = false, onSave: (String) -> Unit): EditText {
        col.addView(text(label, 14f, DIM))
        val e = EditText(this).apply {
            setText(value); setTextColor(INK); setHintTextColor(DIM); textSize = 16f
            background = bg(PANEL, Color.parseColor("#16394A")); setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            inputType = when {
                secret && numeric -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else -> InputType.TYPE_CLASS_TEXT
            }
        }
        col.addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        saves.add { onSave(e.text.toString().trim()) }
        return e
    }
    private fun toggle(label: String, key: String, def: Boolean, onChange: (Boolean) -> Unit = {}) {
        val s = SwitchCompat(this).apply {
            text = label; setTextColor(INK); textSize = 15f; isChecked = Prefs.b(this@MainActivity, key, def)
            setPadding(0, dp(10f), 0, dp(10f))
            setOnCheckedChangeListener { _, v -> Prefs.putB(this@MainActivity, key, v); onChange(v) }
        }
        col.addView(s, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private fun spinner(label: String, labels: List<String>, values: List<String>, current: String, onPick: (String) -> Unit) {
        col.addView(text(label, 14f, DIM))
        val sp = Spinner(this).apply {
            adapter = object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, labels) {
                override fun getView(p: Int, v: View?, g: ViewGroup): View =
                    (super.getView(p, v, g) as TextView).apply { setTextColor(INK); textSize = 16f }
            }
            background = bg(PANEL, Color.parseColor("#16394A"))
            setSelection(values.indexOf(current).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onPick(values[pos])
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        col.addView(sp, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50f)))
    }
    private fun seek(label: String, min: Int, max: Int, cur: Int, fmt: (Int) -> String, onSet: (Int) -> Unit) {
        val t = text("$label: ${fmt(cur)}", 14f, DIM)
        col.addView(t)
        col.addView(SeekBar(this).apply {
            this.max = max - min; progress = cur - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { t.text = "$label: ${fmt(p + min)}"; onSet(p + min) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    // ---------- screen ----------
    private fun build() {
        col.removeAllViews(); saves.clear()
        col.addView(text(Prefs.name(this).uppercase(), 34f, CY, true).apply { letterSpacing = 0.1f; gravity = Gravity.START })
        statusTv = text("", 15f, INK); col.addView(statusTv)
        startBtn = button("", true) { toggleService() }
        button("Talk now") { startActivity(Intent(this, AssistantActivity::class.java)) }

        header("1 · Setup (do once)")
        note("Allow these so ${Prefs.name(this)} can hear the wake word and pop up when you call it. Tell it your contacts' numbers once: \"remember Amma's number is ...\".")
        button("Allow microphone and notifications") { askPermissions() }
        button("Allow full-screen pop-up (to wake on lock screen)") {
            try {
                if (Build.VERSION.SDK_INT >= 34) startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
                else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            } catch (_: Exception) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
        }
        button("Keep running in background (battery)") { askBattery() }
        button("Make it my phone's assistant (long-press home)") {
            try { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }

        header("2 · Name and wake word")
        field("Assistant name", Prefs.name(this)) { if (it.isNotEmpty()) Prefs.put(this, "name", it) }
        field("Wake word (say this to wake it)", Prefs.wake(this)) { if (it.isNotEmpty()) Prefs.put(this, "wake", it.lowercase()) }
        note("Use 2 or 3 clear words, like \"hey jarvis\", \"hey friday\" or \"okay computer\". Common English words wake most reliably.")

        header("3 · Voiceprint (my voice only)")
        voiceTv = text(voiceStatus(), 14f, INK); col.addView(voiceTv)
        button("Record my voice (3 times)", true) { enrol() }
        button("Test my voice") { testVoice() }
        toggle("Only wake for my voice", "voiceLock", false) { restartIfRunning() }
        seek("Strictness", 35, 85, (Prefs.f(this, "voiceMin", 0.55f) * 100).toInt(), { "$it%" }) { Prefs.putF(this, "voiceMin", it / 100f) }
        note("Higher strictness ignores more strangers but may miss you in noise. Test, then set it a little below your usual score.")

        header("4 · AI brains")
        spinner("Use", listOf("Auto (first that works)") + Brain.PROVIDERS.map { Brain.LABEL[it]!! },
            listOf("auto") + Brain.PROVIDERS, Prefs.s(this, "provider", "auto")) { Prefs.put(this, "provider", it) }
        note("Free keys: Gemini at aistudio.google.com/apikey, Groq at console.groq.com/keys. Paid: Claude at console.anthropic.com, ChatGPT at platform.openai.com. Keys stay encrypted on this phone.")
        for (p in Brain.PROVIDERS) {
            field("${Brain.LABEL[p]} key", Prefs.s(this, "key_$p"), secret = true) { Prefs.put(this, "key_$p", it) }
            field("${Brain.LABEL[p]} model", Prefs.s(this, "model_$p").ifBlank { Brain.DEFAULT_MODEL[p]!! }) {
                Prefs.put(this, "model_$p", if (it == Brain.DEFAULT_MODEL[p]) "" else it)
            }
        }

        header("5 · Language and voice")
        val langs = listOf("en-IN" to "English (India)", "te-IN" to "Telugu", "hi-IN" to "Hindi", "ta-IN" to "Tamil", "kn-IN" to "Kannada",
            "ml-IN" to "Malayalam", "mr-IN" to "Marathi", "bn-IN" to "Bengali", "gu-IN" to "Gujarati", "ur-IN" to "Urdu",
            "en-US" to "English (US)", "en-GB" to "English (UK)", "ar-SA" to "Arabic", "fr-FR" to "French", "es-ES" to "Spanish",
            "de-DE" to "German", "ja-JP" to "Japanese", "zh-CN" to "Chinese")
        spinner("I will speak in", langs.map { it.second }, langs.map { it.first }, Prefs.lang(this)) { Prefs.put(this, "lang", it) }
        note("You can also say \"switch to Telugu\" or \"translate everything into Hindi\" at any time.")
        seek("Speaking speed", 60, 150, (Prefs.f(this, "rate", 1f) * 100).toInt(), { "$it%" }) { Prefs.putF(this, "rate", it / 100f) }

        header("6 · Security")
        toggle("Fingerprint or face before calls and messages", "biometric", true)
        toggle("Locked phone: only safe commands", "lockLimits", true)
        toggle("Ask to unlock before opening these settings", "lockApp", true)
        button(if (Security.hasPin(this)) "Change app PIN" else "Set app PIN") { setPin() }
        button(if (Security.hasPhrase(this)) "Change secret passphrase" else "Set secret passphrase") { setPhrase() }
        note("Five wrong tries lock everything for 5 minutes, doubling each time.")

        header("7 · What I remember")
        memTv = text(memText(), 14f, INK); col.addView(memTv)
        button("Forget everything") {
            AlertDialog.Builder(this).setMessage("Delete everything ${Prefs.name(this)} remembers?")
                .setPositiveButton("Delete") { _, _ -> Prefs.saveMemory(this, emptyList()); memTv.text = memText() }
                .setNegativeButton("Cancel", null).show()
        }

        col.addView(View(this), LinearLayout.LayoutParams(1, dp(16f)))
        button("Save settings", true) {
            saves.forEach { it() }
            Prefs.putB(this, "setupDone", true)
            restartIfRunning()
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            build()
        }
        refresh()
        if (intent.getBooleanExtra("autostart", false) && Prefs.b(this, "enabled", false)) toggleService(forceOn = true)
    }

    private fun memText(): String {
        val m = Prefs.memory(this)
        return if (m.isEmpty()) "Nothing yet. Say \"remember that…\"." else m.joinToString("\n") { "• $it" }
    }

    private fun voiceStatus(): String {
        val has = Voiceprint.load(this) != null
        val last = WakeService.lastScore
        return (if (has) "Voice recorded." else "No voice recorded yet.") +
            (if (last >= 0) " Last wake match: ${(last * 100).toInt()}%." else "")
    }

    private fun refresh() {
        val on = WakeService.running
        statusTv.text = if (on) "Listening for \"${Prefs.wake(this)}\"" else "Sleeping. Tap below to start."
        startBtn.text = if (on) "Stop listening" else "Start listening"
    }

    override fun onResume() { super.onResume(); if (::statusTv.isInitialized) refresh() }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        ActivityCompat.requestPermissions(this, list.toTypedArray(), 5)
    }

    private fun askBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) { Toast.makeText(this, "Already allowed", Toast.LENGTH_SHORT).show(); return }
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        catch (_: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    private fun toggleService(forceOn: Boolean = false) {
        if (!granted(Manifest.permission.RECORD_AUDIO)) { askPermissions(); return }
        if (WakeService.running && !forceOn) {
            Prefs.putB(this, "enabled", false); WakeService.stop(this)
        } else {
            Prefs.putB(this, "enabled", true); WakeService.paused = false; WakeService.start(this)
        }
        statusTv.postDelayed({ refresh() }, 400)
    }

    private fun restartIfRunning() {
        if (WakeService.running) { WakeService.stop(this); statusTv.postDelayed({ WakeService.start(this); refresh() }, 800) }
    }

    // ---------- voiceprint ----------
    private fun withMic(prompt: String, count: Int, done: (List<Pair<String, FloatArray>>) -> Unit) {
        if (!granted(Manifest.permission.RECORD_AUDIO)) { askPermissions(); return }
        val wasOn = WakeService.running
        if (wasOn) WakeService.stop(this)
        val dlg = AlertDialog.Builder(this).setTitle("Voiceprint").setMessage("Loading voice engine…").setCancelable(false).create()
        val got = mutableListOf<Pair<String, FloatArray>>()
        var mic: MicListener? = null
        dlg.setButton(android.content.DialogInterface.BUTTON_NEGATIVE, "Cancel") { _, _ -> mic?.stop(); if (wasOn) WakeService.start(this) }
        dlg.show()
        Thread {
            try { VoiceModels.load(this) } catch (e: Exception) {
                runOnUiThread { dlg.setMessage("Voice engine failed: ${e.message}") }; return@Thread
            }
            runOnUiThread { dlg.setMessage("$prompt\n\n(1 of $count)") }
            mic = MicListener(onPartial = {}, onFinal = { t, v ->
                if (t.isNotBlank() && v != null && got.size < count) {
                    got.add(t to v)
                    runOnUiThread {
                        if (got.size < count) dlg.setMessage("$prompt\n\n(${got.size + 1} of $count)")
                        else {
                            dlg.dismiss()
                            Thread { mic?.stop() }.start()
                            if (wasOn) WakeService.start(this)
                            done(got)
                        }
                    }
                }
            }).also { it.start() }
        }.start()
    }

    private fun enrol() {
        val w = Prefs.wake(this)
        withMic("Say clearly, at normal volume:\n\"$w, this is my voice\"", 3) { samples ->
            Voiceprint.save(this, Voiceprint.average(samples.map { it.second }))
            voiceTv.text = voiceStatus()
            AlertDialog.Builder(this).setMessage("Voice recorded. Now tap \"Test my voice\" to see your match score, then switch on \"Only wake for my voice\".")
                .setPositiveButton("OK", null).show()
        }
    }

    private fun testVoice() {
        if (Voiceprint.load(this) == null) { Toast.makeText(this, "Record your voice first", Toast.LENGTH_SHORT).show(); return }
        withMic("Say \"${Prefs.wake(this)}, what's the time\"", 1) { s ->
            val score = Voiceprint.score(this, s.first().second)
            AlertDialog.Builder(this).setTitle("Match ${(score * 100).toInt()}%")
                .setMessage("Strictness is ${(Prefs.f(this, "voiceMin", 0.55f) * 100).toInt()}%. Ask someone else to test too: their score should be well below yours.")
                .setPositiveButton("OK", null).show()
        }
    }

    // ---------- PIN / passphrase ----------
    private fun setPin() {
        val a = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = "4 to 8 digits" }
        AlertDialog.Builder(this).setTitle("New app PIN").setView(a)
            .setPositiveButton("Next") { _, _ ->
                val p = a.text.toString()
                if (!Regex("^\\d{4,8}$").matches(p)) { Toast.makeText(this, "PIN must be 4 to 8 digits", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                val b2 = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = "Same PIN again" }
                AlertDialog.Builder(this).setTitle("Confirm PIN").setView(b2)
                    .setPositiveButton("Save") { _, _ ->
                        if (b2.text.toString() == p) { Security.setPin(this, p); Toast.makeText(this, "PIN saved", Toast.LENGTH_SHORT).show(); build() }
                        else Toast.makeText(this, "PINs did not match", Toast.LENGTH_SHORT).show()
                    }.setNegativeButton("Cancel", null).show()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun setPhrase() {
        val a = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; hint = "At least 3 words only you would say" }
        AlertDialog.Builder(this).setTitle("Secret passphrase")
            .setMessage("Used instead of the PIN when you can't type. Spoken words are checked, so keep it private.")
            .setView(a)
            .setPositiveButton("Save") { _, _ ->
                val p = Security.norm(a.text.toString())
                if (p.split(" ").size < 3) { Toast.makeText(this, "Use at least 3 words", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                Security.setPhrase(this, p); Toast.makeText(this, "Passphrase saved", Toast.LENGTH_SHORT).show(); build()
            }.setNeutralButton("Remove") { _, _ -> Security.setPhrase(this, ""); build() }
            .setNegativeButton("Cancel", null).show()
    }
}
