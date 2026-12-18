package com.jarvis.assistant

import android.content.Context
import android.os.BatteryManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class Reply(val say: String, val action: JSONObject?, val lang: String, val end: Boolean)

/** One brain, four providers. Falls back to the next provider that has a key. */
class Brain(private val c: Context) {
    companion object {
        val PROVIDERS = listOf("gemini", "claude", "openai", "groq")
        val DEFAULT_MODEL = mapOf(
            "gemini" to "gemini-2.5-flash",
            "claude" to "claude-haiku-5-5",
            "openai" to "gpt-4.1-mini",
            "groq" to "llama-3.3-70b-versatile"
        )
        val LABEL = mapOf("gemini" to "Gemini", "claude" to "Claude", "openai" to "ChatGPT", "groq" to "Groq")
    }

    private val http = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build()
    private val hist = mutableListOf<Pair<String, String>>()
    private val JSON = "application/json".toMediaType()
    var lastProvider = ""

    private fun key(p: String) = Prefs.s(c, "key_$p").trim()
    private fun model(p: String) = Prefs.s(c, "model_$p").ifBlank { DEFAULT_MODEL[p]!! }

    fun order(): List<String> {
        val chosen = Prefs.s(c, "provider", "auto")
        val withKey = PROVIDERS.filter { key(it).isNotEmpty() }
        return if (chosen == "auto" || chosen !in withKey) withKey else listOf(chosen) + (withKey - chosen)
    }

    private fun system(locked: Boolean): String {
        val now = SimpleDateFormat("EEEE d MMMM yyyy, h:mm a", Locale.ENGLISH).format(Date())
        val bm = c.getSystemService(BatteryManager::class.java)
        val battery = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val mem = Prefs.memory(c)
        val tr = Prefs.s(c, "translateTo")
        return """
You are ${Prefs.name(c)}, the owner's personal AI assistant living in their Android phone, in the spirit of JARVIS: calm, witty, loyal and efficient. Call the owner "sir" now and then, not every time.
Now: $now. Phone battery: $battery%. Screen locked: $locked. Listening language: ${Prefs.lang(c)}.

ANSWER ONLY WITH ONE JSON OBJECT, no other text:
{"say": "what you speak aloud", "lang": "language code of say: en, te, hi, ta, kn, ml, mr, bn, gu, ur, fr, es, de, ar, ja, zh...", "action": null or {"type": ...}, "end": true or false}

RULES
- "say" is spoken by text-to-speech: 1 to 3 short sentences, no markdown, no emoji, no lists.
- Reply in the language the owner used (Telugu in Telugu script, Hindi in Devanagari) unless asked otherwise.
- ${if (tr.isNotEmpty()) "TRANSLATOR MODE ON: translate everything the owner says into language '$tr'; say only the translation and set lang to '$tr'. Turn it off if asked (action translator with to \"off\")." else "To translate, put the translation in say and set lang to the target language."}
- "end": true when the conversation is clearly finished (thanks, bye, a one-off command done); false if you asked a question or expect more.
- Use your knowledge and, if you have it, web search for current facts. Never invent live data like prices or scores; say you are not sure.
- Actions are done by the phone after your reply; describe them as about to happen ("Calling Amma now"), never ask the owner to tap.
- Calls open the dialer with the number; SMS and WhatsApp open with the text typed; the owner presses call or send. ALWAYS put the number in "number", taken from REMEMBERED FACTS; if no number is remembered for that person, ask the owner for it and use the remember action. Calls and messages need the owner's fingerprint; the app handles that.
- If screen locked is true, the phone will ask to unlock for anything except time, timers, alarms, flashlight, volume and plain answers.

ACTIONS (one per reply):
{"type":"call","name":"contact name","number":"optional digits"}
{"type":"sms","name":"...","number":"optional","text":"message"}
{"type":"whatsapp","name":"...","number":"optional","text":"message"}
{"type":"open_app","app":"app name as shown on the phone"}
{"type":"alarm","hour":7,"minute":30,"label":"..."}
{"type":"timer","seconds":300,"label":"..."}
{"type":"flashlight","on":true}
{"type":"volume","level":0-100}
{"type":"navigate","place":"..."}
{"type":"maps","query":"..."}
{"type":"youtube","query":"..."}
{"type":"music","query":"..."}
{"type":"search","query":"..."}
{"type":"web","url":"https://..."}
{"type":"settings","panel":"wifi|bluetooth|internet|location|display|sound|battery"}
{"type":"set_language","code":"en-IN|te-IN|hi-IN|ta-IN|kn-IN|ml-IN|mr-IN|bn-IN|gu-IN|ur-IN|en-US|..."}  (changes the listening language)
{"type":"translator","to":"te|hi|en|...|off"}
{"type":"remember","fact":"..."}
{"type":"forget","text":"words in the fact to delete"}
{"type":"stop"}  (stop talking and go back to sleep)

REMEMBERED FACTS ABOUT THE OWNER:
${if (mem.isEmpty()) "(none yet)" else mem.joinToString("\n") { "- $it" }}
""".trimIndent()
    }

    fun reset() = hist.clear()

    fun ask(text: String, locked: Boolean): Reply {
        hist.add("user" to text)
        while (hist.size > 14) hist.removeAt(0)
        val order = order()
        if (order.isEmpty()) {
            hist.removeAt(hist.size - 1)
            return Reply("Please open my settings and add at least one AI key, sir. Gemini and Groq have free keys.", null, "en", true)
        }
        var err = ""
        val sys = system(locked)
        for (p in order) {
            try {
                val raw = when (p) {
                    "gemini" -> gemini(sys)
                    "claude" -> claude(sys)
                    "openai" -> openAiCompat("https://api.openai.com/v1/chat/completions", p, sys)
                    else -> openAiCompat("https://api.groq.com/openai/v1/chat/completions", p, sys)
                }
                lastProvider = p
                val r = parse(raw)
                hist.add("assistant" to raw.trim())
                return r
            } catch (e: Exception) {
                err = "${LABEL[p]}: ${e.message?.take(90)}"
            }
        }
        hist.removeAt(hist.size - 1)
        return Reply("I could not reach my brain. $err", null, "en", true)
    }

    private fun post(url: String, body: JSONObject, headers: Map<String, String>): JSONObject {
        val rb = Request.Builder().url(url).post(body.toString().toRequestBody(JSON))
        headers.forEach { (k, v) -> rb.header(k, v) }
        http.newCall(rb.build()).execute().use { res ->
            val txt = res.body?.string() ?: ""
            if (!res.isSuccessful) {
                val msg = try { JSONObject(txt).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                throw Exception("${res.code} ${msg ?: txt.take(120)}")
            }
            return JSONObject(txt)
        }
    }

    private fun gemini(sys: String): String {
        val contents = JSONArray()
        hist.forEach { (role, t) ->
            contents.put(JSONObject().put("role", if (role == "user") "user" else "model")
                .put("parts", JSONArray().put(JSONObject().put("text", t))))
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
            .put("contents", contents)
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${model("gemini")}:generateContent"
        val j = post(url, body, mapOf("x-goog-api-key" to key("gemini")))
        val parts = j.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text"))
        return sb.toString()
    }

    private fun claude(sys: String): String {
        val msgs = JSONArray()
        hist.forEach { (role, t) -> msgs.put(JSONObject().put("role", role).put("content", t)) }
        val body = JSONObject()
            .put("model", model("claude"))
            .put("max_tokens", 700)
            .put("system", sys)
            .put("messages", msgs)
            .put("tools", JSONArray().put(JSONObject().put("type", "web_search_20250305").put("name", "web_search").put("max_uses", 2)))
        val j = post("https://api.anthropic.com/v1/messages", body,
            mapOf("x-api-key" to key("claude"), "anthropic-version" to "2023-06-01"))
        val content = j.getJSONArray("content")
        var last = ""
        for (i in 0 until content.length()) {
            val b = content.getJSONObject(i)
            if (b.optString("type") == "text") last += b.optString("text")
        }
        return last
    }

    private fun openAiCompat(url: String, p: String, sys: String): String {
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", sys))
        hist.forEach { (role, t) -> msgs.put(JSONObject().put("role", role).put("content", t)) }
        val body = JSONObject()
            .put("model", model(p))
            .put("messages", msgs)
            .put("response_format", JSONObject().put("type", "json_object"))
        val j = post(url, body, mapOf("Authorization" to "Bearer ${key(p)}"))
        return j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
    }

    private fun parse(raw: String): Reply {
        val a = raw.indexOf('{'); val b = raw.lastIndexOf('}')
        if (a >= 0 && b > a) {
            try {
                val j = JSONObject(raw.substring(a, b + 1))
                val act = j.optJSONObject("action")
                return Reply(j.optString("say").ifBlank { "Done." }, act, j.optString("lang", "en"), j.optBoolean("end", false))
            } catch (_: Exception) {}
        }
        return Reply(raw.replace(Regex("[*#`]"), "").trim().ifBlank { "Done." }, null, "en", false)
    }
}
