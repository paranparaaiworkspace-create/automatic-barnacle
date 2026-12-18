package com.jarvis.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Offline speech models (Vosk), copied once from the APK to app storage. */
object VoiceModels {
    @Volatile var model: Model? = null
    @Volatile var spk: SpeakerModel? = null

    fun load(c: Context) {
        if (model != null) return
        synchronized(this) {
            if (model != null) return
            val dir = File(c.filesDir, "vosk")
            val stamp = File(dir, ".ok" + BuildConfigLite.version(c))
            if (!stamp.exists()) {
                dir.deleteRecursively()
                val list = c.assets.open("files.txt").bufferedReader().readLines().filter { it.isNotBlank() }
                for (p in list) {
                    val out = File(dir, p.trim())
                    out.parentFile?.mkdirs()
                    c.assets.open(p.trim()).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                }
                stamp.writeText("ok")
            }
            spk = SpeakerModel(File(dir, "spk").absolutePath)
            model = Model(File(dir, "model").absolutePath)
        }
    }
}

object BuildConfigLite {
    fun version(c: Context): String = try {
        c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime.toString()
    } catch (_: Exception) { "0" }
}

/** Reads the microphone on its own thread and feeds Vosk. Results carry a voiceprint vector. */
class MicListener(
    private val onPartial: (String) -> Unit,
    private val onFinal: (String, FloatArray?) -> Unit
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        thread = Thread {
            val rate = 16000
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 8192))
            val model = VoiceModels.model
            if (model == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                running = false; rec.release(); return@Thread
            }
            val r = if (VoiceModels.spk != null) Recognizer(model, rate.toFloat(), VoiceModels.spk) else Recognizer(model, rate.toFloat())
            val buf = ShortArray(2048)
            try {
                rec.startRecording()
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    if (r.acceptWaveForm(buf, n)) {
                        val j = JSONObject(r.result)
                        onFinal(j.optString("text"), Voiceprint.parse(j))
                    } else {
                        onPartial(JSONObject(r.partialResult).optString("partial"))
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
                r.close()
            }
        }.also { it.isDaemon = true; it.start() }
    }

    fun stop() {
        running = false
        try { thread?.join(1500) } catch (_: Exception) {}
        thread = null
    }
}

/** Voiceprint: the owner's averaged speaker vector, compared by cosine similarity. */
object Voiceprint {
    fun parse(j: JSONObject): FloatArray? {
        val a = j.optJSONArray("spk") ?: return null
        if (j.optInt("spk_frames", 0) < 30) return null
        return FloatArray(a.length()) { a.getDouble(it).toFloat() }
    }

    fun normalize(v: FloatArray): FloatArray {
        val n = sqrt(v.fold(0f) { s, x -> s + x * x })
        return if (n == 0f) v else FloatArray(v.size) { v[it] / n }
    }

    fun average(list: List<FloatArray>): FloatArray {
        val size = list.first().size
        val out = FloatArray(size)
        list.forEach { v -> for (i in 0 until size) out[i] += normalize(v)[i] }
        return normalize(out)
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        val x = normalize(a); val y = normalize(b)
        var s = 0f
        for (i in x.indices) s += x[i] * y[i]
        return s
    }

    fun save(c: Context, v: FloatArray) = Prefs.put(c, "voiceprint", v.joinToString(","))
    fun load(c: Context): FloatArray? {
        val s = Prefs.s(c, "voiceprint")
        if (s.isEmpty()) return null
        return try { s.split(",").map { it.toFloat() }.toFloatArray() } catch (_: Exception) { null }
    }

    /** Returns similarity 0..1, or -1 when no vector could be taken from the audio. */
    fun score(c: Context, v: FloatArray?): Float {
        val owner = load(c) ?: return 1f
        if (v == null) return -1f
        return cosine(owner, v)
    }
}

/** Finds the wake phrase in recognized text, tolerating small recognition errors. */
object WakeMatch {
    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = min(min(d[j] + 1, d[j - 1] + 1), prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }

    private fun sim(a: String, b: String): Float {
        val m = max(a.length, b.length)
        return if (m == 0) 1f else 1f - lev(a, b).toFloat() / m
    }

    /** Index in words just after the wake phrase, or -1 if absent. */
    fun find(text: String, wake: String): Int {
        val words = Security.norm(text).split(" ").filter { it.isNotEmpty() }
        val w = Security.norm(wake).split(" ").filter { it.isNotEmpty() }
        if (w.isEmpty() || words.size < w.size) return -1
        val target = w.joinToString(" ")
        for (i in 0..words.size - w.size) {
            val win = words.subList(i, i + w.size).joinToString(" ")
            if (win == target || sim(win, target) >= 0.72f) return i + w.size
        }
        return -1
    }

    fun rest(text: String, wake: String): String {
        val words = Security.norm(text).split(" ").filter { it.isNotEmpty() }
        val i = find(text, wake)
        return if (i < 0 || i >= words.size) "" else words.drop(i).joinToString(" ")
    }
}
