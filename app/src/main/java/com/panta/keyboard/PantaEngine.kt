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

class PantaEngine(context: Context) {
    private val prefs = FitLayouts.prefs(context)

    val userWords = mutableListOf<UserWord>()
    private val learnedOrder = mutableMapOf<String, MutableList<String>>()

    var hideCandidatesUntilFocus: Boolean
        get() = prefs.getBoolean("strip.hide_candidates_until_focus", true)
        set(value) = prefs.edit().putBoolean("strip.hide_candidates_until_focus", value).apply()

    var autoCanonicalEnabled: Boolean
        get() = prefs.getBoolean("bridge.meltype_auto_canonical", true)
        set(value) = prefs.edit().putBoolean("bridge.meltype_auto_canonical", value).apply()

    var learningEnabled: Boolean
        get() = prefs.getBoolean("learning.enabled", true)
        set(value) = prefs.edit().putBoolean("learning.enabled", value).apply()

    private val baseDict: Map<String, List<String>> = mapOf(
        // Greetings & common expressions
        "こんにちは" to listOf("こんにちは", "今日は"),
        "こんばんは" to listOf("こんばんは", "今晩は"),
        "おはよう" to listOf("おはよう", "お早う"),
        "おはようございます" to listOf("おはようございます"),
        "ありがとう" to listOf("ありがとう", "有難う"),
        "ありがとうございます" to listOf("ありがとうございます"),
        "ありがとうございました" to listOf("ありがとうございました"),
        "よろしく" to listOf("よろしく", "宜しく"),
        "おねがいします" to listOf("お願いします", "おねがいします"),
        "よろしくおねがいします" to listOf("よろしくお願いします"),
        "すみません" to listOf("すみません", "済みません"),
        "ごめんなさい" to listOf("ごめんなさい"),
        "おつかれさま" to listOf("お疲れ様", "おつかれさま"),
        "おつかれさまです" to listOf("お疲れ様です"),
        "わかりました" to listOf("わかりました", "分かりました"),
        "りょうかい" to listOf("了解"),
        "だいじょうぶ" to listOf("大丈夫"),
        "ほんとう" to listOf("本当", "ほんとう"),
        "ほんと" to listOf("本当", "ほんと"),
        "なるほど" to listOf("なるほど"),
        "たしかに" to listOf("確かに", "たしかに"),
        "ちょっと" to listOf("ちょっと", "一寸"),
        "やっぱり" to listOf("やっぱり"),
        "ちなみに" to listOf("ちなみに", "因みに"),
        // Pronouns & people
        "わたし" to listOf("私", "わたし", "ワタシ"),
        "ぼく" to listOf("僕", "ぼく"),
        "おれ" to listOf("俺", "おれ"),
        "じぶん" to listOf("自分"),
        "あなた" to listOf("あなた", "貴方"),
        "みんな" to listOf("みんな", "皆"),
        "ひと" to listOf("人", "ひと"),
        "ともだち" to listOf("友達"),
        "かぞく" to listOf("家族"),
        "せんせい" to listOf("先生"),
        "かいしゃ" to listOf("会社"),
        // Time
        "いま" to listOf("今", "いま"),
        "きょう" to listOf("今日", "きょう", "京"),
        "あした" to listOf("明日", "あした"),
        "きのう" to listOf("昨日", "きのう"),
        "あさって" to listOf("明後日"),
        "まいにち" to listOf("毎日"),
        "こんしゅう" to listOf("今週"),
        "らいしゅう" to listOf("来週"),
        "せんしゅう" to listOf("先週"),
        "じかん" to listOf("時間"),
        "あさ" to listOf("朝"),
        "ひる" to listOf("昼"),
        "よる" to listOf("夜"),
        "しゅうまつ" to listOf("週末"),
        "たんじょうび" to listOf("誕生日"),
        // Everyday nouns
        "てんき" to listOf("天気", "転機"),
        "あめ" to listOf("雨", "飴"),
        "はれ" to listOf("晴れ"),
        "くもり" to listOf("曇り"),
        "にほん" to listOf("日本", "二本"),
        "にほんご" to listOf("日本語"),
        "えいご" to listOf("英語"),
        "ことば" to listOf("言葉"),
        "もじ" to listOf("文字"),
        "にゅうりょく" to listOf("入力"),
        "へんかん" to listOf("変換"),
        "きーぼーど" to listOf("キーボード"),
        "ぶんせつ" to listOf("文節"),
        "ぶんしょう" to listOf("文章"),
        "たんご" to listOf("単語"),
        "とうろく" to listOf("登録"),
        "ほぞん" to listOf("保存"),
        "さくじょ" to listOf("削除"),
        "せってい" to listOf("設定"),
        "へんしゅう" to listOf("編集"),
        "そうさ" to listOf("操作"),
        "がめん" to listOf("画面"),
        "すまほ" to listOf("スマホ"),
        "あぷり" to listOf("アプリ"),
        "けいたい" to listOf("携帯"),
        "でんわ" to listOf("電話"),
        "めーる" to listOf("メール"),
        "れんらく" to listOf("連絡"),
        "しごと" to listOf("仕事"),
        "べんきょう" to listOf("勉強"),
        "がっこう" to listOf("学校"),
        "えき" to listOf("駅"),
        "でんしゃ" to listOf("電車"),
        "ばしょ" to listOf("場所"),
        "みせ" to listOf("店"),
        "いえ" to listOf("家"),
        "へや" to listOf("部屋"),
        "ごはん" to listOf("ご飯", "ごはん"),
        "みず" to listOf("水"),
        "おちゃ" to listOf("お茶"),
        "こーひー" to listOf("コーヒー", "珈琲"),
        "こもれび" to listOf("木漏れ日", "こもれび"),
        "こもれびこーひー" to listOf("木漏れ日コーヒー", "木漏れ日珈琲"),
        "きっさてん" to listOf("喫茶店"),
        "かぐや" to listOf("かぐや", "輝夜"),
        "めぞん" to listOf("めぞん", "メゾン"),
        "おかね" to listOf("お金"),
        "かいもの" to listOf("買い物"),
        "よてい" to listOf("予定"),
        "りょこう" to listOf("旅行"),
        "しゃしん" to listOf("写真"),
        "おんがく" to listOf("音楽"),
        "えいが" to listOf("映画"),
        "げーむ" to listOf("ゲーム"),
        "ぷれぜんと" to listOf("プレゼント"),
        // Verbs & adjectives
        "できる" to listOf("できる", "出来る"),
        "できること" to listOf("できること", "出来ること"),
        "こと" to listOf("こと", "事"),
        "もの" to listOf("もの", "物"),
        "ところ" to listOf("ところ", "所"),
        "たべる" to listOf("食べる"),
        "たべました" to listOf("食べました"),
        "のむ" to listOf("飲む"),
        "のみました" to listOf("飲みました"),
        "いく" to listOf("行く"),
        "いきます" to listOf("行きます"),
        "いきました" to listOf("行きました"),
        "くる" to listOf("来る"),
        "きます" to listOf("来ます"),
        "みる" to listOf("見る", "観る"),
        "みます" to listOf("見ます"),
        "きく" to listOf("聞く", "聴く"),
        "かく" to listOf("書く", "描く"),
        "よむ" to listOf("読む"),
        "かう" to listOf("買う"),
        "つかう" to listOf("使う"),
        "つかいます" to listOf("使います"),
        "つくる" to listOf("作る"),
        "おもう" to listOf("思う"),
        "しる" to listOf("知る"),
        "わかる" to listOf("分かる", "わかる"),
        "ある" to listOf("ある", "有る"),
        "あります" to listOf("あります"),
        "いる" to listOf("いる", "居る"),
        "います" to listOf("います"),
        "する" to listOf("する"),
        "します" to listOf("します"),
        "しました" to listOf("しました"),
        "して" to listOf("して"),
        "なる" to listOf("なる"),
        "なります" to listOf("なります"),
        "おねがい" to listOf("お願い"),
        "かくにん" to listOf("確認"),
        "ちょうせい" to listOf("調整"),
        "がくしゅう" to listOf("学習"),
        "きどう" to listOf("起動"),
        "いい" to listOf("いい", "良い"),
        "よい" to listOf("良い", "よい"),
        "すごい" to listOf("すごい", "凄い"),
        "たのしい" to listOf("楽しい"),
        "うれしい" to listOf("嬉しい"),
        "おいしい" to listOf("美味しい", "おいしい"),
        "さむい" to listOf("寒い"),
        "あつい" to listOf("暑い", "熱い"),
        "はやい" to listOf("早い", "速い"),
        "おそい" to listOf("遅い"),
        "おおきい" to listOf("大きい"),
        "ちいさい" to listOf("小さい"),
        "あたらしい" to listOf("新しい"),
        "便利" to listOf("便利"),
        "べんり" to listOf("便利"),
        "かんたん" to listOf("簡単"),
        "むずかしい" to listOf("難しい"),
        "たいへん" to listOf("大変"),
        "すき" to listOf("好き"),
        "ほしい" to listOf("欲しい"),
        "つかれた" to listOf("疲れた"),
        "ねむい" to listOf("眠い"),
        "おなかすいた" to listOf("お腹すいた"),
        "です" to listOf("です"),
        "でした" to listOf("でした"),
        "ます" to listOf("ます"),
        "ました" to listOf("ました"),
        "ません" to listOf("ません"),
        "ない" to listOf("ない"),
        "から" to listOf("から"),
        "まで" to listOf("まで"),
        "けど" to listOf("けど"),
        "ので" to listOf("ので"),
        "でも" to listOf("でも"),
        "また" to listOf("また"),
        "まだ" to listOf("まだ"),
        "もう" to listOf("もう"),
        "は" to listOf("は"),
        "が" to listOf("が"),
        "を" to listOf("を"),
        "に" to listOf("に"),
        "で" to listOf("で"),
        "の" to listOf("の"),
        "と" to listOf("と"),
        "も" to listOf("も"),
        "へ" to listOf("へ"),
        "や" to listOf("や"),
        "か" to listOf("か"),
        "ね" to listOf("ね"),
        "よ" to listOf("よ")
    )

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
        "yorosku" to "よろしく",
        "sumimsen" to "すみません",
        "wakarimshita" to "わかりました",
        "tabeamshita" to "食べました",
        "nihogno" to "にほんご",
        "nyurykou" to "にゅうりょく",
        "otsukaresma" to "おつかれさま"
    )

    val canonicalEnglish = mapOf(
        "iphone" to "iPhone",
        "ipad" to "iPad",
        "macbook" to "MacBook",
        "github" to "GitHub",
        "google" to "Google",
        "youtube" to "YouTube",
        "android" to "Android",
        "pixel" to "Pixel",
        "line" to "LINE",
        "gboard" to "Gboard",
        "panta" to "Panta",
        "typescript" to "TypeScript",
        "javascript" to "JavaScript"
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
        "gya" to "ぎゃ", "gyu" to "ぎゅ", "gyo" to "ぎょ",
        "sha" to "しゃ", "shu" to "しゅ", "sho" to "しょ", "sya" to "しゃ", "syu" to "しゅ", "syo" to "しょ",
        "ja" to "じゃ", "ju" to "じゅ", "jo" to "じょ", "jya" to "じゃ", "jyu" to "じゅ", "jyo" to "じょ",
        "cha" to "ちゃ", "chu" to "ちゅ", "cho" to "ちょ", "tya" to "ちゃ", "tyu" to "ちゅ", "tyo" to "ちょ",
        "nya" to "にゃ", "nyu" to "にゅ", "nyo" to "にょ",
        "hya" to "ひゃ", "hyu" to "ひゅ", "hyo" to "ひょ",
        "bya" to "びゃ", "byu" to "びゅ", "byo" to "びょ",
        "pya" to "ぴゃ", "pyu" to "ぴゅ", "pyo" to "ぴょ",
        "mya" to "みゃ", "myu" to "みゅ", "myo" to "みょ",
        "rya" to "りゃ", "ryu" to "りゅ", "ryo" to "りょ",
        "fa" to "ふぁ", "fi" to "ふぃ", "fe" to "ふぇ", "fo" to "ふぉ",
        "thi" to "てぃ", "dhi" to "でぃ", "la" to "ぁ", "li" to "ぃ", "lu" to "ぅ", "le" to "ぇ", "lo" to "ぉ",
        "ltu" to "っ", "xtu" to "っ", "ltsu" to "っ",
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

    init {
        loadUserWords()
        loadLearning()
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

    fun clearLearning() {
        learnedOrder.clear()
        prefs.edit().remove("learning.order").apply()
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
        learnedOrder[reading]?.forEach { if (it !in out) out.add(it) }
        userWords.filter { it.reading == reading }.forEach { if (it.word !in out) out.add(it.word) }
        baseDict[reading]?.forEach { if (it !in out) out.add(it) }
        if (autoCanonicalEnabled) {
            canonicalEnglish[reading.lowercase()]?.let { if (it !in out) out.add(0, it) }
        }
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
