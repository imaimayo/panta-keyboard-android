package com.panta.keyboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight Gemini REST client (zero external SDK dependencies).
 *
 * Uses Gemini 3.5+ compatible payloads (no deprecated temperature/top_p/top_k/candidate_count),
 * `thinkingConfig.thinkingLevel = "minimal"` for Gemini 3.x models, structured JSON output,
 * request generation cancellation, and a tiny in-memory LRU cache to minimize latency & tokens.
 */
object GeminiClient {
    data class ConvertResult(
        val corrected: Boolean,
        val correctedInput: String,
        val segments: List<Segment>
    )

    data class EnglishResult(
        val corrected: Boolean,
        val text: String,
        val alts: List<String>
    )

    private const val CONNECT_TIMEOUT_MS = 4500
    private const val READ_TIMEOUT_MS = 8500
    private const val MAX_CACHE = 64

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "panta-gemini-worker").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val seq = AtomicLong(0)

    private val jaCache = object : LinkedHashMap<String, ConvertResult>(MAX_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ConvertResult>?): Boolean =
            size > MAX_CACHE
    }

    private const val JA_SYSTEM_PROMPT =
        "You are a fast, accurate Japanese IME converter and typo corrector. " +
        "Input is hiragana or romaji typed by a user on a 12-key flick or QWERTY keyboard, plus optional preceding context. " +
        "Fix obvious typos (flick direction slips, missing/extra dakuten or small kana, dropped vowels, transposed romaji keys). " +
        "Segment into natural Japanese bunsetsu clauses without breaking words at particles. " +
        "Convert each clause into the most natural kanji/kana/katakana/English form fitting the context. " +
        "Keep every segments[].read in clean hiragana (or lowercase romaji/English only for English words) so concatenating segments[].read equals the typo-fixed reading. " +
        "Provide 0-3 useful alternative surface candidates in alts for non-particle clauses. " +
        "If no typo was fixed, set corrected=false; if a typo was fixed, set corrected=true."

    private const val EN_SYSTEM_PROMPT =
        "You are a fast English typing typo corrector for a mobile keyboard. " +
        "Fix spelling mistakes, transposed letters, and standard brand casing (e.g. iphone -> iPhone, github -> GitHub). " +
        "Return corrected=true only if the output differs from the input. Keep wording faithful; do not rewrite tone."

    fun cancelPending() {
        seq.incrementAndGet()
    }

    fun convertJapanese(
        context: Context,
        input: String,
        beforeCursor: String,
        onResult: (ConvertResult?) -> Unit,
        onError: ((String) -> Unit)? = null
    ): Long {
        val cleanInput = input.trim()
        val id = seq.incrementAndGet()
        if (cleanInput.isEmpty() || !GeminiStore.isReady(context)) {
            mainHandler.post { onResult(null) }
            return id
        }
        val key = GeminiStore.getApiKey(context)
        val model = GeminiStore.model(context)
        val ctxTail = beforeCursor.takeLast(32)
        val cacheKey = "$model|$ctxTail|$cleanInput"
        synchronized(jaCache) { jaCache[cacheKey] }?.let { cached ->
            mainHandler.post { if (seq.get() == id) onResult(cached) }
            return id
        }

        executor.execute {
            if (seq.get() != id) return@execute
            try {
                val prompt = if (ctxTail.isNotEmpty()) {
                    "context_before: $ctxTail\ninput: $cleanInput"
                } else {
                    "input: $cleanInput"
                }
                val schema = JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", JSONObject()
                        .put("corrected", JSONObject().put("type", "BOOLEAN"))
                        .put("segments", JSONObject()
                            .put("type", "ARRAY")
                            .put("items", JSONObject()
                                .put("type", "OBJECT")
                                .put("properties", JSONObject()
                                    .put("read", JSONObject().put("type", "STRING"))
                                    .put("text", JSONObject().put("type", "STRING"))
                                    .put("alts", JSONObject()
                                        .put("type", "ARRAY")
                                        .put("items", JSONObject().put("type", "STRING"))
                                    )
                                )
                                .put("required", JSONArray().put("read").put("text"))
                            )
                        )
                    )
                    .put("required", JSONArray().put("corrected").put("segments"))

                val rawText = callGenerateContent(key, model, JA_SYSTEM_PROMPT, prompt, schema)
                if (seq.get() != id) return@execute
                val parsed = parseJapaneseResult(rawText, cleanInput)
                if (parsed != null) {
                    synchronized(jaCache) { jaCache[cacheKey] = parsed }
                }
                mainHandler.post { if (seq.get() == id) onResult(parsed) }
            } catch (e: Exception) {
                if (seq.get() == id) {
                    val msg = conciseError(e)
                    mainHandler.post { onError?.invoke(msg) ?: onResult(null) }
                }
            }
        }
        return id
    }

    fun correctEnglish(
        context: Context,
        wordOrText: String,
        onResult: (EnglishResult?) -> Unit,
        onError: ((String) -> Unit)? = null
    ): Long {
        val clean = wordOrText.trim()
        val id = seq.incrementAndGet()
        if (clean.length < 2 || !GeminiStore.isReady(context)) {
            mainHandler.post { onResult(null) }
            return id
        }
        val key = GeminiStore.getApiKey(context)
        val model = GeminiStore.model(context)

        executor.execute {
            if (seq.get() != id) return@execute
            try {
                val schema = JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", JSONObject()
                        .put("corrected", JSONObject().put("type", "BOOLEAN"))
                        .put("text", JSONObject().put("type", "STRING"))
                        .put("alts", JSONObject()
                            .put("type", "ARRAY")
                            .put("items", JSONObject().put("type", "STRING"))
                        )
                    )
                    .put("required", JSONArray().put("corrected").put("text"))

                val rawText = callGenerateContent(key, model, EN_SYSTEM_PROMPT, "input: $clean", schema)
                if (seq.get() != id) return@execute
                val json = JSONObject(rawText)
                val outText = json.optString("text", clean).trim().ifEmpty { clean }
                val altsArr = json.optJSONArray("alts")
                val alts = mutableListOf<String>()
                if (altsArr != null) {
                    for (i in 0 until altsArr.length().coerceAtMost(4)) {
                        val a = altsArr.optString(i).trim()
                        if (a.isNotEmpty() && a != outText && a !in alts) alts.add(a)
                    }
                }
                val result = EnglishResult(outText != clean, outText, alts)
                mainHandler.post { if (seq.get() == id) onResult(result) }
            } catch (e: Exception) {
                if (seq.get() == id) {
                    val msg = conciseError(e)
                    mainHandler.post { onError?.invoke(msg) ?: onResult(null) }
                }
            }
        }
        return id
    }

    fun testConnection(apiKey: String, model: String, callback: (Boolean, String) -> Unit) {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim().ifEmpty { GeminiStore.DEFAULT_MODEL }
        if (cleanKey.isEmpty()) {
            mainHandler.post { callback(false, "API キーが入力されていません") }
            return
        }
        executor.execute {
            try {
                val schema = JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", JSONObject().put("ok", JSONObject().put("type", "BOOLEAN")))
                    .put("required", JSONArray().put("ok"))
                callGenerateContent(cleanKey, cleanModel, "Return {\"ok\":true}.", "ping", schema)
                mainHandler.post { callback(true, "接続成功（$cleanModel）") }
            } catch (e: Exception) {
                val msg = conciseError(e)
                mainHandler.post { callback(false, msg) }
            }
        }
    }

    private fun parseJapaneseResult(rawText: String, originalInput: String): ConvertResult? {
        val json = JSONObject(rawText)
        val arr = json.optJSONArray("segments") ?: return null
        val segs = mutableListOf<Segment>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val read = obj.optString("read").trim()
            val text = obj.optString("text").trim()
            if (read.isEmpty() || text.isEmpty()) continue
            val altsArr = obj.optJSONArray("alts")
            val alts = mutableListOf<String>()
            if (altsArr != null) {
                for (j in 0 until altsArr.length().coerceAtMost(4)) {
                    val a = altsArr.optString(j).trim()
                    if (a.isNotEmpty() && a != text && a !in alts) alts.add(a)
                }
            }
            segs.add(Segment(read, text, alts))
        }
        if (segs.isEmpty()) return null
        val joinedRead = segs.joinToString("") { it.read }
        val corrected = json.optBoolean("corrected", false) || joinedRead != originalInput
        return ConvertResult(corrected, joinedRead, segs)
    }

    private fun callGenerateContent(
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        schema: JSONObject
    ): String {
        val encodedModel = URLEncoder.encode(model, "UTF-8")
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$encodedModel:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        try {
            val genCfg = JSONObject()
                .put("responseMimeType", "application/json")
                .put("responseSchema", schema)
            if (model.startsWith("gemini-3") || model.startsWith("gemini-4") || model.startsWith("gemini-helium")) {
                genCfg.put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
            }
            val payload = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                .put("contents", JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                ))
                .put("generationConfig", genCfg)

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { br -> br.readText() } } ?: ""
            if (code !in 200..299) {
                throw RuntimeException("HTTP $code")
            }
            val resp = JSONObject(body)
            val candidates = resp.optJSONArray("candidates") ?: throw RuntimeException("応答が空です")
            val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: throw RuntimeException("応答形式エラー")
            val parts = content.optJSONArray("parts") ?: throw RuntimeException("応答本文なし")
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                val txt = p.optString("text")
                if (txt.isNotEmpty() && !p.optBoolean("thought", false)) return txt
            }
            throw RuntimeException("テキスト応答なし")
        } finally {
            conn.disconnect()
        }
    }

    private fun conciseError(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("HTTP 400") -> "リクエストエラー（モデル名を確認）"
            m.contains("HTTP 401") || m.contains("HTTP 403") -> "API キーが無効です"
            m.contains("HTTP 404") -> "指定モデルが見つかりません"
            m.contains("HTTP 429") -> "利用制限に達しました（少し待ってください）"
            m.contains("HTTP 5") -> "Gemini サーバーが一時的に混雑しています"
            else -> "通信できませんでした"
        }
    }
}
