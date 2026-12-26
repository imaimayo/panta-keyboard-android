package com.panta.keyboard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Segment(val read: String, var text: String, val alts: List<String> = emptyList())
data class UserWord(val word: String, val reading: String)
data class GhostSuggestion(
    val trigger: String,
    val full: String,
    val reading: String,
    val prefixReplace: Boolean = false
)

class PantaEngine(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = FitLayouts.prefs(context)

    val userWords = mutableListOf<UserWord>()
    private val learnedOrder = mutableMapOf<String, MutableList<String>>()

    var hideCandidatesUntilFocus: Boolean
        get() = prefs.getBoolean("strip.hide_candidates_until_focus", false)
        set(value) = prefs.edit().putBoolean("strip.hide_candidates_until_focus", value).apply()

    var autoCanonicalEnabled: Boolean
        get() = prefs.getBoolean("bridge.meltype_auto_canonical", true)
        set(value) = prefs.edit().putBoolean("bridge.meltype_auto_canonical", value).apply()

    var learningEnabled: Boolean
        get() = prefs.getBoolean("learning.enabled", true)
        set(value) = prefs.edit().putBoolean("learning.enabled", value).apply()

    private val predictions = listOf(
        GhostSuggestion("たんじょうび", "誕生日プレゼント", "たんじょうびぷれぜんと"),
        GhostSuggestion("かぐや", "かぐや様は告らせたい〜天才たちの恋愛頭脳戦〜", "かぐやさまはこくらせたいてんさいたちのれんあいずのうせん"),
        GhostSuggestion("かぐや", "かぐや姫", "かぐやひめ"),
        GhostSuggestion("めぞんい", "めぞん一刻", "めぞんいっこく", prefixReplace = true),
        GhostSuggestion("きっさて", "喫茶店", "きっさてん"),
        GhostSuggestion("ありがとう", "ありがとうございます", "ありがとうございます"),
        GhostSuggestion("ありがとう", "ありがとうございました", "ありがとうございました"),
        GhostSuggestion("よろしく", "よろしくお願いします", "よろしくおねがいします"),
        GhostSuggestion("おつかれ", "お疲れ様です", "おつかれさまです"),
        GhostSuggestion("こんにちは", "こんにちは！いい天気ですね", "こんにちは"),
        GhostSuggestion("こもれび", "木漏れ日コーヒー", "こもれびこーひー"),
        GhostSuggestion("にほんご", "日本語入力", "にほんごにゅうりょく"),
        GhostSuggestion("きーぼ", "キーボード", "きーぼーど"),
        GhostSuggestion("ぶんせ", "文節編集バー", "ぶんせつへんしゅうばー"),
        GhostSuggestion("おねが", "お願いします", "おねがいします")
    )

    val romajiTypoMap = mapOf(
        "dekirkoto" to "できること",
        "arigtao" to "ありがとう",
        "arigato" to "ありがとう",
        "konnithiha" to "こんにちは",
        "konnichiwa" to "こんにちは",
        "konbanwa" to "こんばんは",
        "yorosku" to "よろしく",
        "sumimsen" to "すみません",
        "wakarimshita" to "わかりました",
        "tabeamshita" to "たべました",
        "nihogno" to "にほんご",
        "nyurykou" to "にゅうりょく",
        "otsukaresma" to "おつかれさま",
        "onegaishimsu" to "おねがいします",
        "daijyoubu" to "だいじょうぶ",
        "hontouni" to "ほんとうに",
        "toukyou" to "とうきょう",
        "gomenansai" to "ごめんなさい",
        "ohayougozaimsu" to "おはようございます"
    )

    val englishTypoMap = mapOf(
        "teh" to "the",
        "adn" to "and",
        "recieve" to "receive",
        "seperate" to "separate",
        "definately" to "definitely",
        "occured" to "occurred",
        "untill" to "until",
        "thier" to "their",
        "waht" to "what",
        "taht" to "that",
        "githbu" to "GitHub",
        "goolge" to "Google",
        "yuotube" to "YouTube",
        "ipohne" to "iPhone",
        "andorid" to "Android"
    )

    val canonicalEnglish = mapOf(
        "iphone" to "iPhone",
        "ipad" to "iPad",
        "macbook" to "MacBook",
        "macos" to "macOS",
        "ios" to "iOS",
        "github" to "GitHub",
        "google" to "Google",
        "gemini" to "Gemini",
        "youtube" to "YouTube",
        "android" to "Android",
        "pixel" to "Pixel",
        "line" to "LINE",
        "gboard" to "Gboard",
        "panta" to "Panta",
        "typescript" to "TypeScript",
        "javascript" to "JavaScript",
        "kotlin" to "Kotlin",
        "openai" to "OpenAI",
        "wifi" to "Wi-Fi"
    )

    val romajiTable = mapOf(
        "a" to "あ", "i" to "い", "u" to "う", "e" to "え", "o" to "お",
        "ka" to "か", "ki" to "き", "ku" to "く", "ke" to "け", "ko" to "こ",
        "sa" to "さ", "si" to "し", "shi" to "し", "su" to "す", "se" to "せ", "so" to "そ",
        "ta" to "た", "ti" to "ち", "chi" to "ち", "tu" to "つ", "tsu" to "つ", "te" to "て", "to" to "と",
        "na" to "な", "ni" to "に", "nu" to "ぬ", "ne" to "ね", "no" to "の",
        "ha" to "は", "hi" to "ひ", "hu" to "ふ", "fu" to "ふ", "he" to "へ", "ho" to "ほ",
        "ma" to "ま", "mi" to "み", "mu" to "む", "me" to "め", "mo" to "も",
        "ya" to "や", "yu" to "ゆ", "yo" to "よ",
        "ra" to "ら", "ri" to "り", "ru" to "る", "re" to "れ", "ro" to "ろ",
        "wa" to "わ", "wo" to "を", "nn" to "ん", "xn" to "ん",
        "ga" to "が", "gi" to "ぎ", "gu" to "ぐ", "ge" to "げ", "go" to "ご",
        "za" to "ざ", "zi" to "じ", "ji" to "じ", "zu" to "ず", "ze" to "ぜ", "zo" to "ぞ",
        "da" to "だ", "di" to "ぢ", "du" to "づ", "de" to "で", "do" to "ど",
        "ba" to "ば", "bi" to "び", "bu" to "ぶ", "be" to "べ", "bo" to "ぼ",
        "pa" to "ぱ", "pi" to "ぴ", "pu" to "ぷ", "pe" to "ぺ", "po" to "ぽ",
        "kya" to "きゃ", "kyi" to "きぃ", "kyu" to "きゅ", "kye" to "きぇ", "kyo" to "きょ",
        "gya" to "ぎゃ", "gyu" to "ぎゅ", "gyo" to "ぎょ",
        "sha" to "しゃ", "shu" to "しゅ", "sho" to "しょ", "she" to "しぇ",
        "sya" to "しゃ", "syu" to "しゅ", "syo" to "しょ", "sye" to "しぇ",
        "ja" to "じゃ", "ju" to "じゅ", "jo" to "じょ", "je" to "じぇ",
        "jya" to "じゃ", "jyu" to "じゅ", "jyo" to "じょ", "zya" to "じゃ", "zyu" to "じゅ", "zyo" to "じょ",
        "cha" to "ちゃ", "chu" to "ちゅ", "cho" to "ちょ", "che" to "ちぇ",
        "tya" to "ちゃ", "tyu" to "ちゅ", "tyo" to "ちょ", "tye" to "ちぇ",
        "cya" to "ちゃ", "cyu" to "ちゅ", "cyo" to "ちょ",
        "nya" to "にゃ", "nyu" to "にゅ", "nyo" to "にょ",
        "hya" to "ひゃ", "hyu" to "ひゅ", "hyo" to "ひょ",
        "bya" to "びゃ", "byu" to "びゅ", "byo" to "びょ",
        "pya" to "ぴゃ", "pyu" to "ぴゅ", "pyo" to "ぴょ",
        "mya" to "みゃ", "myu" to "みゅ", "myo" to "みょ",
        "rya" to "りゃ", "ryu" to "りゅ", "ryo" to "りょ",
        "fa" to "ふぁ", "fi" to "ふぃ", "fe" to "ふぇ", "fo" to "ふぉ",
        "va" to "ゔぁ", "vi" to "ゔぃ", "vu" to "ゔ", "ve" to "ゔぇ", "vo" to "ゔぉ",
        "wi" to "うぃ", "we" to "うぇ", "who" to "うぉ",
        "thi" to "てぃ", "dhi" to "でぃ", "thu" to "てゅ", "dhu" to "でゅ",
        "la" to "ぁ", "li" to "ぃ", "lu" to "ぅ", "le" to "ぇ", "lo" to "ぉ",
        "xa" to "ぁ", "xi" to "ぃ", "xu" to "ぅ", "xe" to "ぇ", "xo" to "ぉ",
        "lya" to "ゃ", "lyu" to "ゅ", "lyo" to "ょ", "xya" to "ゃ", "xyu" to "ゅ", "xyo" to "ょ",
        "ltu" to "っ", "xtu" to "っ", "ltsu" to "っ", "xtsu" to "っ",
        "-" to "ー", "," to "、", "." to "。", "!" to "！", "?" to "？"
    )

    val dakutenMap = mapOf(
        "か" to "が", "が" to "か", "き" to "ぎ", "ぎ" to "き", "く" to "ぐ", "ぐ" to "く", "け" to "げ", "げ" to "け", "こ" to "ご", "ご" to "こ",
        "さ" to "ざ", "ざ" to "さ", "し" to "じ", "じ" to "し", "す" to "ず", "ず" to "す", "せ" to "ぜ", "ぜ" to "せ", "そ" to "ぞ", "ぞ" to "そ",
        "た" to "だ", "だ" to "た", "ち" to "ぢ", "ぢ" to "ち", "つ" to "っ", "っ" to "づ", "づ" to "つ", "て" to "で", "で" to "て", "と" to "ど", "ど" to "と",
        "は" to "ば", "ば" to "ぱ", "ぱ" to "は", "ひ" to "び", "び" to "ぴ", "ぴ" to "ひ", "ふ" to "ぶ", "ぶ" to "ぷ", "ぷ" to "ふ", "へ" to "べ", "べ" to "ぺ", "ぺ" to "へ", "ほ" to "ぼ", "ぼ" to "ぽ", "ぽ" to "ほ",
        "あ" to "ぁ", "ぁ" to "あ", "い" to "ぃ", "ぃ" to "い", "う" to "ぅ", "ぅ" to "う", "え" to "ぇ", "ぇ" to "え", "お" to "ぉ", "ぉ" to "お",
        "や" to "ゃ", "ゃ" to "や", "ゆ" to "ゅ", "ゅ" to "ゆ", "よ" to "ょ", "ょ" to "よ",
        "わ" to "ゎ", "ゎ" to "わ"
    )

    val dakutenOnlyMap = mapOf(
        "か" to "が", "が" to "か", "き" to "ぎ", "ぎ" to "き", "く" to "ぐ", "ぐ" to "く", "け" to "げ", "げ" to "け", "こ" to "ご", "ご" to "こ",
        "さ" to "ざ", "ざ" to "さ", "し" to "じ", "じ" to "し", "す" to "ず", "ず" to "す", "せ" to "ぜ", "ぜ" to "せ", "そ" to "ぞ", "ぞ" to "そ",
        "た" to "だ", "だ" to "た", "ち" to "ぢ", "ぢ" to "ち", "つ" to "づ", "っ" to "づ", "づ" to "つ", "て" to "で", "で" to "て", "と" to "ど", "ど" to "と",
        "は" to "ば", "ば" to "は", "ぱ" to "ば", "ひ" to "び", "び" to "ひ", "ぴ" to "び", "ふ" to "ぶ", "ぶ" to "ふ", "ぷ" to "ぶ", "へ" to "べ", "べ" to "へ", "ぺ" to "べ", "ほ" to "ぼ", "ぼ" to "ほ", "ぽ" to "ぼ",
        "う" to "ゔ", "ゔ" to "う"
    )

    val smallOnlyMap = mapOf(
        "あ" to "ぁ", "ぁ" to "あ", "い" to "ぃ", "ぃ" to "い", "う" to "ぅ", "ぅ" to "う", "え" to "ぇ", "ぇ" to "え", "お" to "ぉ", "ぉ" to "お",
        "や" to "ゃ", "ゃ" to "や", "ゆ" to "ゅ", "ゅ" to "ゆ", "よ" to "ょ", "ょ" to "よ",
        "つ" to "っ", "っ" to "つ", "づ" to "っ", "わ" to "ゎ", "ゎ" to "わ",
        "か" to "ヵ", "ヵ" to "か", "け" to "ヶ", "ヶ" to "け"
    )

    val handakutenOnlyMap = mapOf(
        "は" to "ぱ", "ば" to "ぱ", "ぱ" to "は",
        "ひ" to "ぴ", "び" to "ぴ", "ぴ" to "ひ",
        "ふ" to "ぷ", "ぶ" to "ぷ", "ぷ" to "ふ",
        "へ" to "ぺ", "べ" to "ぺ", "ぺ" to "へ",
        "ほ" to "ぽ", "ぼ" to "ぽ", "ぽ" to "ほ"
    )

    init {
        loadUserWords()
        loadLearning()
        JapaneseLexicon.ensureLoadedAsync(context)
    }

    fun isGhostEnabled(): Boolean = prefs.getBoolean("strip.completion", true)
    fun setGhostEnabled(enabled: Boolean) = prefs.edit().putBoolean("strip.completion", enabled).apply()

    fun isTypoAutoFixEnabled(): Boolean = prefs.getBoolean("typo_autofix_enabled", true)
    fun setTypoAutoFixEnabled(enabled: Boolean) = prefs.edit().putBoolean("typo_autofix_enabled", enabled).apply()

    fun addUserWord(word: String, reading: String) {
        userWords.removeAll { it.word == word && it.reading == reading }
        userWords.add(0, UserWord(word, reading))
        saveUserWords()
    }

    fun removeUserWord(index: Int) {
        if (index in userWords.indices) {
            userWords.removeAt(index)
            saveUserWords()
        }
    }

    fun recordChoice(reading: String, chosen: String) {
        if (!learningEnabled || reading.isEmpty() || chosen.isEmpty()) return
        val list = learnedOrder.getOrPut(reading) { mutableListOf() }
        list.remove(chosen)
        list.add(0, chosen)
        if (list.size > 10) list.removeAt(list.lastIndex)
        saveLearning()
    }

    fun learnedCount(): Int = learnedOrder.size

    fun clearLearning() {
        learnedOrder.clear()
        prefs.edit().remove("learning.order").apply()
        HabitLearner.reset(appContext)
    }

    fun stripTrailingParticle(word: String, read: String): Triple<String, String, String> {
        val parts = listOf("を", "は", "が", "に", "で", "の", "と", "も")
        for (p in parts) {
            if (word.length > 1 && word.endsWith(p) && read.length > 1 && read.endsWith(p)) {
                return Triple(word.dropLast(1), read.dropLast(1), p)
            }
        }
        return Triple(word, read, "")
    }

    fun shortenSubtitle(full: String): String {
        val idx = full.indexOfAny(charArrayOf('〜', '：', ':', '（', '('))
        return if (idx > 0) full.substring(0, idx) else full
    }

    data class CandEntry(val text: String, val read: String, val isPrefix: Boolean = false)

    fun getRichCandidates(
        reading: String,
        extraAlts: List<String> = emptyList(),
        includePrefix: Boolean = true,
        maxExact: Int = 24,
        maxPrefix: Int = 18
    ): List<CandEntry> {
        val exact = getCandidates(reading, extraAlts)
        val kata = if (reading.length >= 2) JapaneseLexicon.hiraganaToKatakana(reading) else ""
        val exactMain = exact.filter { it != reading && it != kata }.take(maxExact)
        val fallbacks = buildList {
            if (reading.isNotEmpty()) add(reading)
            if (kata.isNotEmpty() && kata != reading) add(kata)
        }
        val preds = if (includePrefix && reading.isNotEmpty()) {
            JapaneseLexicon.lookupPrefixCandidates(reading, maxPrefix)
        } else {
            emptyList()
        }

        val out = ArrayList<CandEntry>(exactMain.size + preds.size + fallbacks.size)
        val seen = HashSet<String>(64)

        // Gboard-style interleaving: top 4 exact kanji -> top 4 compound predictions -> remaining homophones -> remaining predictions -> kana fallbacks
        for (s in exactMain.take(4)) {
            if (seen.add(s)) out.add(CandEntry(s, reading, false))
        }
        for ((pr, ps) in preds.take(4)) {
            if (seen.add(ps)) out.add(CandEntry(ps, pr, true))
        }
        for (s in exactMain.drop(4)) {
            if (seen.add(s)) out.add(CandEntry(s, reading, false))
        }
        for ((pr, ps) in preds.drop(4)) {
            if (seen.add(ps)) out.add(CandEntry(ps, pr, true))
        }
        for (fb in fallbacks) {
            if (seen.add(fb)) out.add(CandEntry(fb, reading, false))
        }
        return out
    }

    fun getCandidates(reading: String, extraAlts: List<String> = emptyList()): List<String> {
        val out = mutableListOf<String>()
        learnedOrder[reading]?.forEach { if (it !in out) out.add(it) }
        userWords.filter { it.reading == reading }.forEach { if (it.word !in out) out.add(it.word) }
        extraAlts.forEach { if (it.isNotEmpty() && it !in out) out.add(it) }
        JapaneseLexicon.lookupCandidates(reading).forEach { if (it !in out) out.add(it) }
        if (autoCanonicalEnabled) {
            canonicalEnglish[reading.lowercase()]?.let { if (it !in out) out.add(0, it) }
        }
        if (reading !in out) out.add(reading)
        if (reading.length >= 2) {
            val kata = JapaneseLexicon.hiraganaToKatakana(reading)
            if (kata != reading && kata.isNotEmpty() && kata !in out) out.add(kata)
        }
        return out
    }

    fun canonicalizeEnglish(word: String): String {
        if (!autoCanonicalEnabled) return word
        return canonicalEnglish[word.lowercase()] ?: word
    }

    fun suggestEnglishFix(word: String): String? {
        if (word.length < 2) return null
        val lower = word.lowercase()
        englishTypoMap[lower]?.let { return it }
        if (autoCanonicalEnabled) {
            val canon = canonicalEnglish[lower]
            if (canon != null && canon != word) return canon
        }
        return null
    }

    fun suggestKanaTypo(kana: String): String? {
        return JapaneseLexicon.suggestKanaTypo(kana)
    }

    fun isUserWord(reading: String, word: String): Boolean {
        return userWords.any { it.reading == reading && it.word == word }
    }

    fun segment(kana: String): MutableList<Segment> {
        if (kana.isEmpty()) return mutableListOf()
        val uMap = LinkedHashMap<String, String>()
        for (uw in userWords) {
            uMap.putIfAbsent(uw.reading, uw.word)
        }
        val learnedTop = if (learnedOrder.isEmpty()) emptyMap() else {
            val m = HashMap<String, String>(learnedOrder.size)
            for ((k, v) in learnedOrder) if (v.isNotEmpty()) m[k] = v[0]
            m
        }
        val canon = if (autoCanonicalEnabled) canonicalEnglish else emptyMap()
        return JapaneseLexicon.segment(kana, uMap, learnedTop, canon)
    }

    fun findGhosts(kana: String): List<GhostSuggestion> {
        if (kana.isEmpty()) return emptyList()
        val out = mutableListOf<GhostSuggestion>()
        if (learningEnabled) {
            out.addAll(HabitLearner.suggestFollowUps(appContext, kana))
        }
        predictions.filter { kana.endsWith(it.trigger) }.forEach { p ->
            if (out.none { it.full == p.full }) out.add(p)
        }
        return out.take(4)
    }

    /** Consumes romaji buffer converting double consonants (tt->っt), n before consonant (->ん), and syllables. */
    fun consumeRomaji(currentBuf: String): Pair<String, String> {
        var buf = currentBuf
        val out = StringBuilder()
        while (buf.isNotEmpty()) {
            val lower = buf.lowercase()
            // Double consonant -> っ (except nn)
            if (lower.length >= 2 && lower[0] == lower[1] && lower[0] in "bcdfghjklmpqrstvwxyz" && lower[0] != 'n') {
                out.append("っ")
                buf = buf.substring(1)
                continue
            }
            // 'n' before non-vowel non-y non-n
            if (lower.length >= 2 && lower[0] == 'n' && lower[1] !in "aiueony") {
                out.append("ん")
                buf = buf.substring(1)
                continue
            }
            var matched = false
            for (len in listOf(4, 3, 2, 1)) {
                if (lower.length >= len) {
                    val head = lower.substring(0, len)
                    val kana = romajiTable[head]
                    if (kana != null) {
                        out.append(kana)
                        buf = buf.substring(len)
                        matched = true
                        break
                    }
                }
            }
            if (!matched) break
        }
        return out.toString() to buf
    }

    private fun loadUserWords() {
        val raw = prefs.getString("user_words", "[]") ?: "[]"
        userWords.clear()
        val arr = JSONArray(raw)
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            userWords.add(UserWord(obj.getString("w"), obj.getString("r")))
        }
    }

    private fun saveUserWords() {
        val arr = JSONArray()
        userWords.forEach {
            arr.put(JSONObject().put("w", it.word).put("r", it.reading))
        }
        prefs.edit().putString("user_words", arr.toString()).apply()
    }

    private fun loadLearning() {
        val raw = prefs.getString("learning.order", "{}") ?: "{}"
        learnedOrder.clear()
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { key ->
                val arr = obj.getJSONArray(key)
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) list.add(arr.getString(i))
                learnedOrder[key] = list
            }
        }
    }

    private fun saveLearning() {
        val obj = JSONObject()
        learnedOrder.forEach { (k, v) ->
            val arr = JSONArray()
            v.forEach { arr.put(it) }
            obj.put(k, arr)
        }
        prefs.edit().putString("learning.order", obj.toString()).apply()
    }
}
