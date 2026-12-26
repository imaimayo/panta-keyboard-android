package com.panta.keyboard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Segment(val read: String, var text: String)
data class UserWord(val word: String, val reading: String)
data class GhostSuggestion(
    val trigger: String,
    val full: String,
    val reading: String,
    val prefixReplace: Boolean = false
)

enum class KeyShapePreset(val label: String, val tilt: Float, val scale: Float) {
    STANDARD("標準", 0f, 1.0f),
    RIGHT("右手の親指", -5f, 0.94f),
    LEFT("左手の親指", 5f, 0.94f),
    SPLIT("両手の親指", 0f, 0.91f),
    SLANT("斜め", -8f, 0.95f),
    CUSTOM("自分の形", 0f, 1.0f);

    fun offsetDp(col: Int, row: Int): Pair<Float, Float> = when (this) {
        STANDARD, CUSTOM -> 0f to 0f
        RIGHT -> (6f + row * 2.5f) to ((3 - col) * 4.5f)
        LEFT -> (-6f - row * 2.5f) to (col * 4.5f)
        SPLIT -> (if (col < 2) -7f else 7f) to (kotlin.math.abs(col - 1.5f) * 3f)
        SLANT -> ((row - 1.5f) * 6f) to ((1.5f - col) * 4f)
    }
}

class PantaEngine(context: Context) {
    private val prefs = context.getSharedPreferences("panta_ime_prefs", Context.MODE_PRIVATE)

    val userWords = mutableListOf<UserWord>()

    private val baseDict: Map<String, List<String>> = mapOf(
        "こんにちは" to listOf("こんにちは", "今日は"),
        "こんばんは" to listOf("こんばんは", "今晩は"),
        "ありがとう" to listOf("ありがとう", "有難う"),
        "ございます" to listOf("ございます", "御座います"),
        "よろしく" to listOf("よろしく", "宜しく"),
        "おねがいします" to listOf("お願いします", "おねがいします"),
        "すみません" to listOf("すみません", "済みません"),
        "おはよう" to listOf("おはよう", "お早う"),
        "わかりました" to listOf("わかりました", "分かりました"),
        "できる" to listOf("できる", "出来る"),
        "できること" to listOf("できること", "出来ること"),
        "こと" to listOf("こと", "事"),
        "わたし" to listOf("私", "わたし", "ワタシ"),
        "あなた" to listOf("あなた", "貴方"),
        "きょう" to listOf("今日", "きょう", "京"),
        "あした" to listOf("明日", "あした"),
        "きのう" to listOf("昨日", "きのう"),
        "てんき" to listOf("天気", "転機"),
        "にほん" to listOf("日本", "二本"),
        "にほんご" to listOf("日本語"),
        "にゅうりょく" to listOf("入力"),
        "へんかん" to listOf("変換"),
        "きーぼーど" to listOf("キーボード"),
        "ぶんせつ" to listOf("文節"),
        "たんご" to listOf("単語"),
        "とうろく" to listOf("登録"),
        "ほぞん" to listOf("保存"),
        "さくじょ" to listOf("削除"),
        "せってい" to listOf("設定"),
        "こもれび" to listOf("木漏れ日", "こもれび"),
        "こーひー" to listOf("コーヒー", "珈琲"),
        "こもれびこーひー" to listOf("木漏れ日コーヒー", "木漏れ日珈琲"),
        "かぐや" to listOf("かぐや", "輝夜"),
        "めぞん" to listOf("めぞん", "メゾン"),
        "きっさてん" to listOf("喫茶店"),
        "たべました" to listOf("食べました"),
        "のみました" to listOf("飲みました"),
        "いきます" to listOf("行きます"),
        "みます" to listOf("見ます"),
        "します" to listOf("します"),
        "です" to listOf("です"),
        "ます" to listOf("ます"),
        "いい" to listOf("いい", "良い"),
        "すごい" to listOf("すごい", "凄い"),
        "は" to listOf("は"),
        "が" to listOf("が"),
        "を" to listOf("を"),
        "に" to listOf("に"),
        "で" to listOf("で"),
        "の" to listOf("の"),
        "と" to listOf("と"),
        "も" to listOf("も"),
        "ね" to listOf("ね"),
        "よ" to listOf("よ")
    )

    private val predictions = listOf(
        GhostSuggestion("かぐや", "かぐや様は告らせたい〜天才たちの恋愛頭脳戦〜", "かぐやさまはこくらせたいてんさいたちのれんあいずのうせん"),
        GhostSuggestion("かぐや", "かぐや姫", "かぐやひめ"),
        GhostSuggestion("めぞんい", "めぞん一刻", "めぞんいっこく", prefixReplace = true),
        GhostSuggestion("きっさて", "喫茶店", "きっさてん"),
        GhostSuggestion("ありがとう", "ありがとうございます", "ありがとうございます"),
        GhostSuggestion("ありがとう", "ありがとうございました", "ありがとうございました"),
        GhostSuggestion("よろしく", "よろしくお願いします", "よろしくおねがいします"),
        GhostSuggestion("こんにちは", "こんにちは！いい天気ですね", "こんにちは"),
        GhostSuggestion("こもれび", "木漏れ日コーヒー", "こもれびこーひー"),
        GhostSuggestion("にほんご", "日本語入力", "にほんごにゅうりょく"),
        GhostSuggestion("きーぼ", "キーボード", "きーぼーど"),
        GhostSuggestion("ぶんせ", "文節編集バー", "ぶんせつへんしゅうばー")
    )

    val romajiTypoMap = mapOf(
        "dekirkoto" to "できること",
        "arigtao" to "ありがとう",
        "arigato" to "ありがとう",
        "konnithiha" to "こんにちは",
        "konnichiwa" to "こんにちは",
        "yorosku" to "よろしく",
        "sumimsen" to "すみません",
        "wakarimshita" to "わかりました",
        "tabeamshita" to "食べました",
        "nihogno" to "にほんご",
        "nyurykou" to "にゅうりょく"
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
        "wa" to "わ", "wo" to "を", "nn" to "ん",
        "ga" to "が", "gi" to "ぎ", "gu" to "ぐ", "ge" to "げ", "go" to "ご",
        "za" to "ざ", "zi" to "じ", "ji" to "じ", "zu" to "ず", "ze" to "ぜ", "zo" to "ぞ",
        "da" to "だ", "di" to "ぢ", "du" to "づ", "de" to "で", "do" to "ど",
        "ba" to "ば", "bi" to "び", "bu" to "ぶ", "be" to "べ", "bo" to "ぼ",
        "pa" to "ぱ", "pi" to "ぴ", "pu" to "ぷ", "pe" to "ぺ", "po" to "ぽ",
        "kya" to "きゃ", "kyu" to "きゅ", "kyo" to "きょ",
        "sha" to "しゃ", "shu" to "しゅ", "sho" to "しょ",
        "cha" to "ちゃ", "chu" to "ちゅ", "cho" to "ちょ",
        "nya" to "にゃ", "nyu" to "にゅ", "nyo" to "にょ",
        "hya" to "ひゃ", "hyu" to "ひゅ", "hyo" to "ひょ",
        "mya" to "みゃ", "myu" to "みゅ", "myo" to "みょ",
        "rya" to "りゃ", "ryu" to "りゅ", "ryo" to "りょ",
        "-" to "ー", "," to "、", "." to "。", "!" to "！", "?" to "？"
    )

    val dakutenMap = mapOf(
        "か" to "が", "が" to "か", "き" to "ぎ", "ぎ" to "き", "く" to "ぐ", "ぐ" to "く", "け" to "げ", "げ" to "け", "こ" to "ご", "ご" to "こ",
        "さ" to "ざ", "ざ" to "さ", "し" to "じ", "じ" to "し", "す" to "ず", "ず" to "す", "せ" to "ぜ", "ぜ" to "せ", "そ" to "ぞ", "ぞ" to "そ",
        "た" to "だ", "だ" to "た", "ち" to "ぢ", "ぢ" to "ち", "つ" to "っ", "っ" to "づ", "づ" to "つ", "て" to "で", "で" to "て", "と" to "ど", "ど" to "と",
        "は" to "ば", "ば" to "ぱ", "ぱ" to "は", "ひ" to "び", "び" to "ぴ", "ぴ" to "ひ", "ふ" to "ぶ", "ぶ" to "ぷ", "ぷ" to "ふ", "へ" to "べ", "べ" to "ぺ", "ぺ" to "へ", "ほ" to "ぼ", "ぼ" to "ぽ", "ぽ" to "ほ",
        "あ" to "ぁ", "ぁ" to "あ", "い" to "ぃ", "ぃ" to "い", "う" to "ぅ", "ぅ" to "う", "え" to "ぇ", "ぇ" to "え", "お" to "ぉ", "ぉ" to "お",
        "や" to "ゃ", "ゃ" to "や", "ゆ" to "ゅ", "ゅ" to "ゆ", "よ" to "ょ", "ょ" to "よ"
    )

    init {
        loadUserWords()
    }

    fun getPreset(): KeyShapePreset {
        val name = prefs.getString("shape_preset", KeyShapePreset.STANDARD.name)
        return runCatching { KeyShapePreset.valueOf(name ?: "") }.getOrDefault(KeyShapePreset.STANDARD)
    }

    fun setPreset(preset: KeyShapePreset) {
        prefs.edit().putString("shape_preset", preset.name).apply()
    }

    fun getTilt(): Float = prefs.getFloat("shape_tilt", getPreset().tilt)
    fun setTilt(tilt: Float) = prefs.edit().putFloat("shape_tilt", tilt).apply()

    fun getScale(): Float = prefs.getFloat("shape_scale", getPreset().scale)
    fun setScale(scale: Float) = prefs.edit().putFloat("shape_scale", scale).apply()

    fun isShapeEnabled(): Boolean = prefs.getBoolean("shape_enabled", true)
    fun setShapeEnabled(enabled: Boolean) = prefs.edit().putBoolean("shape_enabled", enabled).apply()

    fun isGhostEnabled(): Boolean = prefs.getBoolean("ghost_enabled", true)
    fun setGhostEnabled(enabled: Boolean) = prefs.edit().putBoolean("ghost_enabled", enabled).apply()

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

    fun getCandidates(reading: String): List<String> {
        val out = mutableListOf<String>()
        userWords.filter { it.reading == reading }.forEach { if (it.word !in out) out.add(it.word) }
        baseDict[reading]?.forEach { if (it !in out) out.add(it) }
        if (reading !in out) out.add(reading)
        return out
    }

    fun isUserWord(reading: String, word: String): Boolean {
        return userWords.any { it.reading == reading && it.word == word }
    }

    fun segment(kana: String): MutableList<Segment> {
        val result = mutableListOf<Segment>()
        if (kana.isEmpty()) return result
        val allKeys = (userWords.map { it.reading } + baseDict.keys).distinct().sortedByDescending { it.length }
        var i = 0
        while (i < kana.length) {
            val matched = allKeys.firstOrNull { it.isNotEmpty() && kana.startsWith(it, i) }
            if (matched != null) {
                result.add(Segment(matched, getCandidates(matched).first()))
                i += matched.length
            } else {
                var j = i + 1
                while (j < kana.length && allKeys.none { it.isNotEmpty() && kana.startsWith(it, j) }) j++
                val chunk = kana.substring(i, j)
                result.add(Segment(chunk, chunk))
                i = j
            }
        }
        return result
    }

    fun findGhosts(kana: String): List<GhostSuggestion> {
        if (kana.isEmpty()) return emptyList()
        return predictions.filter { kana.endsWith(it.trigger) }.take(4)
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
}
