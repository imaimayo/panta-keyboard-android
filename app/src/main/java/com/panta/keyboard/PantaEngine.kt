package com.panta.keyboard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Segment(val read: String, var text: String)
data class UserWord(val word: String, val reading: String)
data class GhostSuggestion(val trigger: String, val full: String, val reading: String)

enum class KeyShapePreset(val label: String, val tilt: Float, val scale: Float) {
    STANDARD("標準", 0f, 1.0f),
    RIGHT("右手の親指", -5f, 0.95f),
    LEFT("左手の親指", 5f, 0.95f),
    SPLIT("両手の親指", 0f, 0.92f),
    SLANT("斜め", -8f, 0.96f),
    CUSTOM("自分の形", 0f, 1.0f)
}

class PantaEngine(context: Context) {
    private val prefs = context.getSharedPreferences("panta_ime_prefs", Context.MODE_PRIVATE)

    val userWords = mutableListOf<UserWord>()

    private val baseDict: Map<String, List<String>> = mapOf(
        "こんにちは" to listOf("こんにちは", "今日は"),
        "ありがとう" to listOf("ありがとう", "有難う"),
        "よろしく" to listOf("よろしく", "宜しく"),
        "すみません" to listOf("すみません", "済みません"),
        "おはよう" to listOf("おはよう", "お早う"),
        "わかりました" to listOf("わかりました", "分かりました"),
        "できる" to listOf("できる", "出来る"),
        "できること" to listOf("できること", "出来ること"),
        "わたし" to listOf("私", "わたし"),
        "きょう" to listOf("今日", "きょう"),
        "あした" to listOf("明日", "あした"),
        "てんき" to listOf("天気", "転機"),
        "にほんご" to listOf("日本語"),
        "にゅうりょく" to listOf("入力"),
        "きーぼーど" to listOf("キーボード"),
        "ぶんせつ" to listOf("文節"),
        "たんご" to listOf("単語"),
        "とうろく" to listOf("登録"),
        "こもれび" to listOf("木漏れ日", "こもれび"),
        "こーひー" to listOf("コーヒー", "珈琲"),
        "かぐや" to listOf("かぐや", "輝夜"),
        "きっさてん" to listOf("喫茶店"),
        "たべました" to listOf("食べました")
    )

    private val predictions = listOf(
        GhostSuggestion("かぐや", "かぐや様は告らせたい", "かぐやさまはこくらせたい"),
        GhostSuggestion("めぞんい", "めぞん一刻", "めぞんいっこく"),
        GhostSuggestion("きっさて", "喫茶店", "きっさてん"),
        GhostSuggestion("ありがとう", "ありがとうございます", "ありがとうございます"),
        GhostSuggestion("よろしく", "よろしくお願いします", "よろしくおねがいします"),
        GhostSuggestion("こもれび", "木漏れ日コーヒー", "こもれびこーひー"),
        GhostSuggestion("にほんご", "日本語入力", "にほんごにゅうりょく")
    )

    val romajiTypoMap = mapOf(
        "dekirkoto" to "できること",
        "arigtao" to "ありがとう",
        "konnithiha" to "こんにちは",
        "yorosku" to "よろしく",
        "sumimsen" to "すみません",
        "wakarimshita" to "わかりました",
        "tabeamshita" to "食べました"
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
        "-" to "ー", "," to "、", "." to "。", "!" to "！", "?" to "？"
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

    fun getCandidates(reading: String): List<String> {
        val out = mutableListOf<String>()
        userWords.filter { it.reading == reading }.forEach { if (it.word !in out) out.add(it.word) }
        baseDict[reading]?.forEach { if (it !in out) out.add(it) }
        if (reading !in out) out.add(reading)
        return out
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

    fun findGhost(kana: String): GhostSuggestion? {
        if (kana.isEmpty()) return null
        return predictions.firstOrNull { kana.endsWith(it.trigger) }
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
