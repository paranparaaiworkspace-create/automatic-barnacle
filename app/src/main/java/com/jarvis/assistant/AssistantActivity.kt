package com.jarvis.assistant

import android.Manifest
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.min

/** The animated reactor orb. */
class OrbView(c: Context) : View(c) {
    enum class S { IDLE, LISTEN, THINK, SPEAK }
    var state = S.IDLE
        set(v) { field = v; invalidate() }
    private var t = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val f = Paint(Paint.ANTI_ALIAS_FLAG)
    private val anim = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 6000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = min(width, height) / 2f * 0.92f
        val cyan = when (state) { S.LISTEN -> Color.parseColor("#FF5A6E"); S.THINK -> Color.parseColor("#FFD25A"); else -> Color.parseColor("#4FD8FF") }
        val speed = when (state) { S.THINK -> 4f; S.LISTEN -> 2f; else -> 1f }
        val pulse = if (state == S.SPEAK || state == S.LISTEN) (1f + 0.06f * kotlin.math.sin(Math.toRadians((t * 12).toDouble())).toFloat()) else 1f
        p.color = cyan
        p.alpha = 90; p.strokeWidth = r * 0.012f
        cv.drawCircle(cx, cy, r, p)
        p.alpha = 220; p.strokeWidth = r * 0.06f
        val o = RectF(cx - r * 0.82f, cy - r * 0.82f, cx + r * 0.82f, cy + r * 0.82f)
        for (i in 0 until 4) cv.drawArc(o, t * speed + i * 90f, 58f, false, p)
        p.strokeWidth = r * 0.03f; p.alpha = 200
        val m = RectF(cx - r * 0.62f, cy - r * 0.62f, cx + r * 0.62f, cy + r * 0.62f)
        for (i in 0 until 6) cv.drawArc(m, -t * speed * 1.6f + i * 60f, 34f, false, p)
        f.color = cyan; f.alpha = 70
        cv.drawCircle(cx, cy, r * 0.42f * pulse, f)
        f.alpha = 255; f.color = Color.WHITE
        cv.drawCircle(cx, cy, r * 0.12f * pulse, f)
        p.alpha = 255; p.strokeWidth = r * 0.03f
        cv.drawCircle(cx, cy, r * 0.3f * pulse, p)
    }
}

class AssistantActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    companion object { @Volatile var open = false }
    private lateinit var orb: OrbView
    private lateinit var status: TextView
    private lateinit var heard: TextView
    private lateinit var reply: TextView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var sr: SpeechRecognizer? = null
    private lateinit var brain: Brain
    private val ui = Handler(Looper.getMainLooper())
    private var turns = 0
    private var pendingCmd: String? = null
    private var onceCallback: ((String) -> Unit)? = null

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WakeService.paused = true
        open = true
        try { getSystemService(android.app.NotificationManager::class.java).cancel(9) } catch (_: Exception) {}
        brain = Brain(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#04121A")); setPadding(dp(20f).toInt(), dp(40f).toInt(), dp(20f).toInt(), dp(24f).toInt())
        }
        val title = TextView(this).apply {
            text = Prefs.name(this@AssistantActivity).uppercase(); setTextColor(Color.parseColor("#4FD8FF"))
            textSize = 28f; typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); letterSpacing = 0.12f
        }
        orb = OrbView(this)
        val size = (resources.displayMetrics.widthPixels * 0.72f).toInt()
        status = tv(15f, "#8FB6C6"); heard = tv(18f, "#E4F6FF"); reply = tv(20f, "#4FD8FF")
        root.addView(title)
        root.addView(orb, LinearLayout.LayoutParams(size, size).apply { topMargin = dp(16f).toInt() })
        root.addView(status); root.addView(heard); root.addView(reply)
        setContentView(root)
        orb.setOnClickListener {
            tts?.stop()
            if (orb.state == OrbView.S.LISTEN) sr?.stopListening() else listen()
        }
        root.setOnLongClickListener { finish(); true }

        tts = TextToSpeech(this, this)
        val score = intent.getFloatExtra("score", -2f)
        if (intent.getBooleanExtra("fromWake", false) && score >= 0f && score < 1f) status.text = "Voice match ${(score * 100).toInt()}%"
        pendingCmd = intent.getStringExtra("cmd")?.takeIf { it.isNotBlank() }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            reply.text = "Open the Jarvis app and allow the microphone first."
            return
        }
        sr = SpeechRecognizer.createSpeechRecognizer(this)
    }

    private fun tv(size: Float, color: String) = TextView(this).apply {
        textSize = size; setTextColor(Color.parseColor(color)); gravity = Gravity.CENTER
        setPadding(0, dp(10f).toInt(), 0, 0)
    }

    override fun onInit(st: Int) {
        ttsReady = st == TextToSpeech.SUCCESS
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { ui.post { afterSpeak(id) } }
            @Deprecated("old") override fun onError(id: String?) { ui.post { afterSpeak(id) } }
        })
        val cmd = pendingCmd
        if (cmd != null) handle(cmd) else listen()
    }

    private var endAfter = false

    private fun listen() {
        val r = sr ?: return
        orb.state = OrbView.S.LISTEN
        status.text = "Listening…"
        heard.text = ""
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.lang(this))
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { status.text = "…" }
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onPartialResults(p: Bundle?) {
                p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { heard.text = it }
            }
            override fun onResults(p: Bundle?) {
                val text = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                val once = onceCallback
                if (once != null) { onceCallback = null; orb.state = OrbView.S.IDLE; once(text); return }
                if (text.isBlank()) quiet() else handle(text)
            }
            override fun onError(e: Int) {
                val once = onceCallback
                if (once != null) { onceCallback = null; once(""); return }
                quiet()
            }
        })
        r.startListening(i)
    }

    private fun listenOnce(cb: (String) -> Unit) {
        onceCallback = cb
        listen()
        status.text = "Say your passphrase…"
    }

    private fun quiet() {
        orb.state = OrbView.S.IDLE
        if (turns == 0) { status.text = "I didn't catch that. Tap the orb to try again." ; ui.postDelayed({ if (orb.state == OrbView.S.IDLE) finish() }, 7000) }
        else finish()
    }

    private fun handle(text: String) {
        heard.text = text
        orb.state = OrbView.S.THINK
        status.text = "Thinking…"
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        Thread {
            val r = brain.ask(text, locked)
            ui.post { respond(r) }
        }.start()
    }

    private fun respond(r: Reply) {
        reply.text = r.say
        status.text = Brain.LABEL[brain.lastProvider] ?: ""
        val act = r.action
        if (act != null && act.optString("type") == "stop") { speak(r.say, r.lang); endAfter = true; return }
        endAfter = r.end || (act?.optString("type") ?: "") in setOf("call", "sms", "whatsapp", "navigate", "open_app", "youtube", "music", "web", "maps", "search", "settings")
        if (act == null) { speak(r.say, r.lang); return }
        actionPending = true
        speak(r.say, r.lang)
        Actions.run(this, act, ::listenOnce) { extra ->
            actionPending = false
            if (extra != null) { reply.text = extra; speak(extra, "en", "extra") }
            else if (tts?.isSpeaking != true) afterSpeak("main")
        }
    }

    private var actionPending = false

    private fun speak(text: String, lang: String, id: String = "main") {
        val t = tts
        if (t == null || !ttsReady) { afterSpeak(id); return }
        val loc = when (lang.take(2)) {
            "en" -> Locale("en", "IN"); "te" -> Locale("te", "IN"); "hi" -> Locale("hi", "IN")
            "ta" -> Locale("ta", "IN"); "kn" -> Locale("kn", "IN"); "ml" -> Locale("ml", "IN")
            "mr" -> Locale("mr", "IN"); "bn" -> Locale("bn", "IN"); "gu" -> Locale("gu", "IN"); "ur" -> Locale("ur", "IN")
            else -> Locale.forLanguageTag(lang)
        }
        if (t.isLanguageAvailable(loc) >= TextToSpeech.LANG_AVAILABLE) t.language = loc
        t.setSpeechRate(Prefs.f(this, "rate", 1f))
        orb.state = OrbView.S.SPEAK
        t.speak(text, if (id == "main") TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
    }

    private fun afterSpeak(id: String?) {
        if (actionPending || onceCallback != null) return
        if (tts?.isSpeaking == true) return
        orb.state = OrbView.S.IDLE
        if (endAfter || isFinishing) { ui.postDelayed({ finish() }, 600); return }
        turns++
        if (turns < 6) listen() else finish()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        tts?.stop(); turns = 0; endAfter = false
        val cmd = i.getStringExtra("cmd")
        if (!cmd.isNullOrBlank()) handle(cmd) else listen()
    }

    override fun onDestroy() {
        sr?.destroy(); sr = null
        tts?.shutdown(); tts = null
        WakeService.paused = false
        open = false
        super.onDestroy()
    }
}
