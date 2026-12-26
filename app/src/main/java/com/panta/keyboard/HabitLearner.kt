package com.panta.keyboard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot

/**
 * On-device continuous habit learner that quietly adapts to the user's everyday typing:
 * - 12-key thumb tap position drift (dx/dy per key, clamped & confirm-gated)
 * - 12-key flick angle bias (da per key & direction, clamped & confirm-gated)
 * - Personal typo corrections (learned when Gemini/auto-fix or manual retype is committed)
 * - Suppressed corrections (learned when the user taps "戻す" so Panta stops repeating them)
 * - Frequent next-word phrase pairs (for personalized ghost completions)
 *
 * All data stays strictly on-device in `panta_habits` SharedPreferences.
 * Password/PIN fields and calibration sessions are always excluded.
 * Disk writes are batched to keep typing lag-free and battery-friendly.
 */
object HabitLearner {
    private const val PREFS = "panta_habits"
    private const val KEY_DATA = "habits_v1"

    private const val MAX_POS_DRIFT = 10f      // FitShape units
    private const val MAX_ANGLE_DRIFT = 22f    // degrees
    private const val MAX_OUTLIER_POS = 26f    // ignore wild misses
    private const val MAX_OUTLIER_ANGLE = 42f  // ignore wrong-direction flicks
    private const val MAX_TYPOS = 80
    private const val MAX_SUPPRESSED = 60
    private const val MAX_BIGRAMS = 60
    private const val SAVE_EVERY = 15

    private data class PendingTouch(
        val key: Int,
        val dir: Int,
        val dx: Float,
        val dy: Float,
        val angleDelta: Float,
        val hasAngle: Boolean
    )

    private var loaded = false
    private var dirty = false
    private var pendingSaves = 0

    // Per-key 12-key offsets (keys 0..11)
    private val dx = FloatArray(FitShape.KANA)
    private val dy = FloatArray(FitShape.KANA)
    private val da = Array(FitShape.KANA) { FloatArray(4) }
    private val tapCount = IntArray(FitShape.KANA)
    private val flickCount = Array(FitShape.KANA) { IntArray(4) }

    // Personal typo dictionary & suppressed unwanted corrections
    private val learnedTypos = LinkedHashMap<String, String>()
    private val suppressedTypos = LinkedHashSet<String>()

    // Personalized bigram counts: prevWord -> (nextWord -> count)
    private val bigrams = LinkedHashMap<String, LinkedHashMap<String, Int>>()

    // Last touch waiting for confirmation (discarded on backspace/undo)
    private var pendingTouch: PendingTouch? = null

    fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        val raw = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DATA, "") ?: ""
        if (raw.isEmpty()) return
        runCatching {
            val o = JSONObject(raw)
            o.optJSONArray("dx")?.let { a -> for (i in 0 until FitShape.KANA.coerceAtMost(a.length())) dx[i] = a.optDouble(i, 0.0).toFloat() }
            o.optJSONArray("dy")?.let { a -> for (i in 0 until FitShape.KANA.coerceAtMost(a.length())) dy[i] = a.optDouble(i, 0.0).toFloat() }
            o.optJSONArray("tc")?.let { a -> for (i in 0 until FitShape.KANA.coerceAtMost(a.length())) tapCount[i] = a.optInt(i, 0) }
            o.optJSONArray("da")?.let { outer ->
                for (i in 0 until FitShape.KANA.coerceAtMost(outer.length())) {
                    val inner = outer.optJSONArray(i) ?: continue
                    for (d in 0 until 4.coerceAtMost(inner.length())) da[i][d] = inner.optDouble(d, 0.0).toFloat()
                }
            }
            o.optJSONArray("fc")?.let { outer ->
                for (i in 0 until FitShape.KANA.coerceAtMost(outer.length())) {
                    val inner = outer.optJSONArray(i) ?: continue
                    for (d in 0 until 4.coerceAtMost(inner.length())) flickCount[i][d] = inner.optInt(d, 0)
                }
            }
            o.optJSONObject("typos")?.let { t ->
                t.keys().forEach { k ->
                    val v = t.optString(k)
                    if (k.isNotEmpty() && v.isNotEmpty()) learnedTypos[k] = v
                }
            }
            o.optJSONArray("sup")?.let { s ->
                for (i in 0 until s.length()) {
                    val k = s.optString(i)
                    if (k.isNotEmpty()) suppressedTypos.add(k)
                }
            }
            o.optJSONObject("bg")?.let { b ->
                b.keys().forEach { prev ->
                    val inner = b.optJSONObject(prev) ?: return@forEach
                    val map = LinkedHashMap<String, Int>()
                    inner.keys().forEach { next -> map[next] = inner.optInt(next, 1) }
                    if (map.isNotEmpty()) bigrams[prev] = map
                }
            }
        }
    }

    // ---------- 12-key touch & flick drift ----------

    /**
     * Stages a touch/flick sample from normal typing.
     * It is only applied once the user continues typing (not cancelled by backspace/undo).
     */
    fun stageTouch(
        ctx: Context,
        enabled: Boolean,
        key: Int,
        dir: Int,
        tapOffsetX: Float,
        tapOffsetY: Float,
        measuredFlickAngle: Float,
        baseFlickAngle: Float,
        hasFlickAngle: Boolean
    ) {
        if (!enabled || key !in 0 until FitShape.KANA) return
        ensureLoaded(ctx)
        // Confirm the previous touch sample because the user proceeded without deleting it
        confirmPending(ctx)

        val dist = hypot(tapOffsetX, tapOffsetY)
        if (dist > MAX_OUTLIER_POS) return

        var angleDelta = 0f
        var validAngle = false
        if (hasFlickAngle && dir in 0..3) {
            val d = FitShape.norm((measuredFlickAngle - baseFlickAngle).toDouble())
            if (abs(d) <= MAX_OUTLIER_ANGLE) {
                angleDelta = d
                validAngle = true
            }
        }
        pendingTouch = PendingTouch(key, dir, tapOffsetX, tapOffsetY, angleDelta, validAngle)
    }

    /** Discards the most recent staged touch because the user hit backspace or undo. */
    fun discardPending() {
        pendingTouch = null
    }

    /** Confirms the staged touch (e.g. on space/enter/commit). */
    fun confirmPending(ctx: Context) {
        val p = pendingTouch ?: return
        pendingTouch = null
        ensureLoaded(ctx)

        val k = p.key
        val tc = tapCount[k]
        val posAlpha = if (tc < 8) 0.08f else 0.035f
        // p.dx / p.dy are residuals relative to the already-shifted active key center
        dx[k] = clamp(dx[k] + p.dx * posAlpha, -MAX_POS_DRIFT, MAX_POS_DRIFT)
        dy[k] = clamp(dy[k] + p.dy * posAlpha, -MAX_POS_DRIFT, MAX_POS_DRIFT)
        tapCount[k] = tc + 1

        if (p.hasAngle && p.dir in 0..3) {
            val fc = flickCount[k][p.dir]
            val angAlpha = if (fc < 6) 0.12f else 0.05f
            da[k][p.dir] = clamp(da[k][p.dir] + p.angleDelta * angAlpha, -MAX_ANGLE_DRIFT, MAX_ANGLE_DRIFT)
            flickCount[k][p.dir] = fc + 1
        }

        dirty = true
        pendingSaves++
        if (pendingSaves >= SAVE_EVERY) flush(ctx)
    }

    /**
     * Learned gentle position offset X (0 if fewer than 3 confirmed samples).
     * The saved base layout in FitLayouts is never mutated.
     */
    fun tapOffsetX(ctx: Context, key: Int): Float {
        if (key !in 0 until FitShape.KANA) return 0f
        ensureLoaded(ctx)
        return if (tapCount[key] >= 3) dx[key] else 0f
    }

    /** Learned gentle position offset Y (0 if fewer than 3 confirmed samples). */
    fun tapOffsetY(ctx: Context, key: Int): Float {
        if (key !in 0 until FitShape.KANA) return 0f
        ensureLoaded(ctx)
        return if (tapCount[key] >= 3) dy[key] else 0f
    }

    /** Learned flick angle offset in degrees (0 if fewer than 2 confirmed samples). */
    fun flickOffsetDeg(ctx: Context, key: Int, dir: Int): Float {
        if (key !in 0 until FitShape.KANA || dir !in 0..3) return 0f
        ensureLoaded(ctx)
        return if (flickCount[key][dir] >= 2) da[key][dir] else 0f
    }

    // ---------- Typo & suppression learning ----------

    fun lookupTypo(ctx: Context, input: String): String? {
        if (input.length < 2) return null
        ensureLoaded(ctx)
        if (input in suppressedTypos) return null
        return learnedTypos[input]
    }

    fun isSuppressed(ctx: Context, input: String): Boolean {
        if (input.isEmpty()) return false
        ensureLoaded(ctx)
        return input in suppressedTypos
    }

    fun recordTypoFix(ctx: Context, enabled: Boolean, wrong: String, right: String) {
        if (!enabled) return
        val w = wrong.trim()
        val r = right.trim()
        if (w.length !in 2..16 || r.isEmpty() || w == r) return
        ensureLoaded(ctx)
        if (w in suppressedTypos) return
        learnedTypos.remove(w)
        learnedTypos[w] = r
        while (learnedTypos.size > MAX_TYPOS) {
            val firstKey = learnedTypos.keys.firstOrNull() ?: break
            learnedTypos.remove(firstKey)
        }
        dirty = true
    }

    fun suppressTypo(ctx: Context, wrong: String) {
        val w = wrong.trim()
        if (w.isEmpty()) return
        ensureLoaded(ctx)
        learnedTypos.remove(w)
        suppressedTypos.add(w)
        while (suppressedTypos.size > MAX_SUPPRESSED) {
            val first = suppressedTypos.firstOrNull() ?: break
            suppressedTypos.remove(first)
        }
        dirty = true
    }

    // ---------- Personalized phrase / bigram learning ----------

    fun recordPhrase(ctx: Context, enabled: Boolean, prev: String, next: String) {
        if (!enabled) return
        val p = prev.trim()
        val n = next.trim()
        if (p.length !in 2..12 || n.length !in 1..12 || p == n) return
        ensureLoaded(ctx)
        val inner = bigrams.getOrPut(p) { LinkedHashMap() }
        inner[n] = (inner[n] ?: 0) + 1
        while (inner.size > 6) {
            val minKey = inner.minByOrNull { it.value }?.key ?: break
            inner.remove(minKey)
        }
        while (bigrams.size > MAX_BIGRAMS) {
            val firstKey = bigrams.keys.firstOrNull() ?: break
            bigrams.remove(firstKey)
        }
        dirty = true
    }

    fun suggestFollowUps(ctx: Context, kana: String): List<GhostSuggestion> {
        if (kana.length < 2) return emptyList()
        ensureLoaded(ctx)
        val results = mutableListOf<GhostSuggestion>()
        for ((trigger, nextMap) in bigrams) {
            if (kana.endsWith(trigger)) {
                nextMap.entries.sortedByDescending { it.value }.take(2).forEach { (next, count) ->
                    if (count >= 2) {
                        results.add(GhostSuggestion(trigger, trigger + next, trigger + next))
                    }
                }
            }
        }
        return results.take(2)
    }

    // ---------- Stats, persistence & reset ----------

    data class Stats(
        val totalTaps: Int,
        val totalFlicks: Int,
        val typoCount: Int,
        val phraseCount: Int
    ) {
        val hasAny: Boolean get() = totalTaps > 0 || totalFlicks > 0 || typoCount > 0 || phraseCount > 0
    }

    fun stats(ctx: Context): Stats {
        ensureLoaded(ctx)
        var t = 0
        var f = 0
        for (i in 0 until FitShape.KANA) {
            t += tapCount[i]
            for (d in 0 until 4) f += flickCount[i][d]
        }
        return Stats(t, f, learnedTypos.size, bigrams.size)
    }

    fun flush(ctx: Context) {
        if (!dirty) return
        dirty = false
        pendingSaves = 0
        runCatching {
            val o = JSONObject()
            val dxArr = JSONArray()
            val dyArr = JSONArray()
            val tcArr = JSONArray()
            val daArr = JSONArray()
            val fcArr = JSONArray()
            for (i in 0 until FitShape.KANA) {
                dxArr.put(tenth(dx[i]))
                dyArr.put(tenth(dy[i]))
                tcArr.put(tapCount[i])
                val dai = JSONArray()
                val fci = JSONArray()
                for (d in 0 until 4) {
                    dai.put(tenth(da[i][d]))
                    fci.put(flickCount[i][d])
                }
                daArr.put(dai)
                fcArr.put(fci)
            }
            o.put("dx", dxArr).put("dy", dyArr).put("tc", tcArr).put("da", daArr).put("fc", fcArr)

            val typoObj = JSONObject()
            learnedTypos.forEach { (k, v) -> typoObj.put(k, v) }
            o.put("typos", typoObj)

            val supArr = JSONArray()
            suppressedTypos.forEach { supArr.put(it) }
            o.put("sup", supArr)

            val bgObj = JSONObject()
            bigrams.forEach { (prev, nexts) ->
                val inner = JSONObject()
                nexts.forEach { (n, c) -> inner.put(n, c) }
                bgObj.put(prev, inner)
            }
            o.put("bg", bgObj)

            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_DATA, o.toString()).apply()
        }
    }

    fun reset(ctx: Context) {
        pendingTouch = null
        dirty = false
        pendingSaves = 0
        for (i in 0 until FitShape.KANA) {
            dx[i] = 0f
            dy[i] = 0f
            tapCount[i] = 0
            for (d in 0 until 4) {
                da[i][d] = 0f
                flickCount[i][d] = 0
            }
        }
        learnedTypos.clear()
        suppressedTypos.clear()
        bigrams.clear()
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_DATA).apply()
    }

    private fun clamp(v: Float, lo: Float, hi: Float): Float = v.coerceIn(lo, hi)
    private fun tenth(v: Float): Double = Math.round(v * 10.0) / 10.0
}
