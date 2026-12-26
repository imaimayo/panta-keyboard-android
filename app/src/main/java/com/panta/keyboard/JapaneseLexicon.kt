package com.panta.keyboard

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * Offline Japanese lexicon + cost-driven Viterbi/DP clause segmenter + conjugation engine.
 *
 * Uses a curated high-priority core table available immediately at 0 ms, then asynchronously loads
 * the compiled Google Mozc OSS dictionary (`assets/ja_dict.gz`, BSD-3-Clause / IPAdic, ~85k
 * cost-ranked readings + ~4.8k verb/adjective stems) on a background daemon thread.
 */
object JapaneseLexicon {
    private enum class Cat { BOS, USER, CORE, NOUN, PROPER, SUFFIX, PREFIX, ADV, INTERJ, VERB, ADJ, PARTICLE, AUX, UNKNOWN }

    private class DictCand(val cost: Int, val cat: Char, val surface: String)

    private class VerbEntry(val tag: String, val cost: Int, val candStem: String, val core: Boolean)

    private class Inflection(val suffix: String, val isTeForm: Boolean = false)

    private class Edge(
        val start: Int,
        val end: Int,
        val reading: String,
        val surface: String,
        val cat: Cat,
        val cost: Int
    )

    private class DictSnapshot(
        val nouns: Map<String, List<DictCand>>,
        val verbs: Map<String, List<VerbEntry>>,
        val maxNounLen: Int,
        val maxVerbStemLen: Int
    )

    @Volatile
    private var loaded: DictSnapshot? = null

    @Volatile
    private var loading = false

    fun ensureLoadedAsync(context: Context) {
        if (loaded != null || loading) return
        loading = true
        val appCtx = context.applicationContext
        Thread({
            try {
                val nouns = HashMap<String, List<DictCand>>(90000)
                val verbs = HashMap<String, MutableList<VerbEntry>>(5200)
                var maxN = 1
                var maxV = 1
                appCtx.assets.open("ja_dict.gz").use { raw ->
                    GZIPInputStream(raw).use { gz ->
                        BufferedReader(InputStreamReader(gz, Charsets.UTF_8), 65536).use { br ->
                            var line = br.readLine()
                            while (line != null) {
                                val t1 = line.indexOf('\t')
                                if (t1 > 0) {
                                    when (line[0]) {
                                        'N' -> {
                                            val t2 = line.indexOf('\t', t1 + 1)
                                            if (t2 > t1 + 1) {
                                                val read = line.substring(t1 + 1, t2)
                                                val rawItems = line.substring(t2 + 1).split('|')
                                                val parsed = ArrayList<DictCand>(rawItems.size)
                                                for (it in rawItems) {
                                                    val c1 = it.indexOf(':')
                                                    val c2 = if (c1 > 0) it.indexOf(':', c1 + 1) else -1
                                                    if (c1 > 0 && c2 > c1 + 1) {
                                                        val cost = it.substring(0, c1).toIntOrNull() ?: 5000
                                                        val cat = it[c1 + 1]
                                                        val surf = it.substring(c2 + 1)
                                                        if (surf.isNotEmpty()) parsed.add(DictCand(cost, cat, surf))
                                                    }
                                                }
                                                if (read.isNotEmpty() && parsed.isNotEmpty()) {
                                                    nouns[read] = parsed
                                                    if (read.length > maxN) maxN = read.length
                                                }
                                            }
                                        }
                                        'V' -> {
                                            val t2 = line.indexOf('\t', t1 + 1)
                                            val t3 = if (t2 > 0) line.indexOf('\t', t2 + 1) else -1
                                            if (t2 > t1 + 1 && t3 > t2 + 1) {
                                                val stem = line.substring(t1 + 1, t2)
                                                val tag = line.substring(t2 + 1, t3)
                                                val rawItems = line.substring(t3 + 1).split('|')
                                                val list = verbs.getOrPut(stem) { ArrayList(3) }
                                                for (it in rawItems) {
                                                    val c1 = it.indexOf(':')
                                                    if (c1 > 0) {
                                                        val cost = it.substring(0, c1).toIntOrNull() ?: 4500
                                                        val cstem = it.substring(c1 + 1)
                                                        if (cstem.isNotEmpty()) list.add(VerbEntry(tag, cost, cstem, false))
                                                    }
                                                }
                                                if (stem.length > maxV) maxV = stem.length
                                            }
                                        }
                                    }
                                }
                                line = br.readLine()
                            }
                        }
                    }
                }
                loaded = DictSnapshot(nouns, verbs, maxN.coerceAtMost(14), maxV.coerceAtMost(10))
            } catch (_: Exception) {
                // Keep curated built-in lexicon if asset fails to load
            } finally {
                loading = false
            }
        }, "panta-dict-loader").apply {
            isDaemon = true
            start()
        }
    }

    private val PARTICLES_1 = setOf("は", "が", "を", "に", "で", "の", "と", "も", "へ", "や", "か", "ね", "よ", "わ", "さ", "な")
    private val PARTICLES_MULTI = setOf(
        "から", "まで", "より", "けど", "けれど", "けれども", "ので", "のに", "でも", "って",
        "には", "では", "とは", "にも", "とも", "への", "での", "との", "のは", "のが", "のを",
        "からは", "までは", "だけ", "ばかり", "ながら", "など", "かも", "かな", "よね", "だよ", "だね",
        "ずつ", "くらい", "ぐらい"
    )
    private val VALID_PARTICLE_PAIRS = setOf(
        "には", "では", "とは", "にも", "でも", "とも", "への", "での", "との", "のが", "のは",
        "のを", "のに", "ので", "かも", "かな", "よね", "やか", "かよ", "かね", "だと", "にも"
    )
    private val AUXILIARIES = setOf(
        "です", "でした", "でしょう", "ですね", "ですよ", "ですか", "でしたら", "なので",
        "ます", "ました", "ません", "ませんでした", "ましょう", "ますね", "ますよ", "ますか",
        "ない", "なかった", "なくて", "なければ", "じゃない", "ではない", "ではありません",
        "だった", "だろう", "だろうね", "たい", "たかった", "たくない", "て", "で", "た", "だ",
        "ている", "ていた", "ています", "ていました", "ていない", "ていません", "ておく", "てみる",
        "てくる", "ていく", "てください", "てる", "てた", "でいる", "でいた", "でます", "でください",
        "してほしい", "してください", "かもしれません", "かもしれない",
        "こと", "もの", "よう", "そう", "らしい", "みたい", "すぎる", "やすい", "にくい"
    )

    // Curated high-priority overrides (guaranteed instant at 0 ms & fix Mozc cost-0 quirks)
    val coreWords: Map<String, List<String>> = mapOf(
        // Greetings & common phrases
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
        "おねがい" to listOf("お願い"),
        // Pronouns, demonstratives & everyday kana-first words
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
        "なまえ" to listOf("名前"),
        "これ" to listOf("これ", "コレ", "之"),
        "それ" to listOf("それ", "ソレ", "其れ"),
        "あれ" to listOf("あれ", "アレ"),
        "どれ" to listOf("どれ", "ドレ"),
        "ここ" to listOf("ここ", "ココ", "此処"),
        "そこ" to listOf("そこ", "ソコ", "其処"),
        "あそこ" to listOf("あそこ"),
        "どこ" to listOf("どこ", "何処"),
        "いつ" to listOf("いつ", "何時"),
        "なぜ" to listOf("なぜ", "何故"),
        "どう" to listOf("どう"),
        "そう" to listOf("そう"),
        "はい" to listOf("はい", "ハイ"),
        "いいえ" to listOf("いいえ"),
        "とても" to listOf("とても"),
        "いつも" to listOf("いつも", "何時も"),
        "もっと" to listOf("もっと"),
        "ずっと" to listOf("ずっと"),
        "すごく" to listOf("すごく", "凄く"),
        "なかでも" to listOf("中でも", "なかでも"),
        // Time & places
        "いま" to listOf("今", "いま"),
        "きょう" to listOf("今日", "きょう", "京"),
        "あした" to listOf("明日", "あした"),
        "きのう" to listOf("昨日", "機能", "きのう"),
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
        "とうきょう" to listOf("東京"),
        "おおさか" to listOf("大阪"),
        "きょうと" to listOf("京都"),
        "よこはま" to listOf("横浜"),
        "なごや" to listOf("名古屋"),
        "ふくおか" to listOf("福岡"),
        "さっぽろ" to listOf("札幌"),
        "にほん" to listOf("日本", "二本"),
        "にほんご" to listOf("日本語"),
        "えいご" to listOf("英語"),
        // High-frequency everyday nouns (fixing Mozc slang/homophone quirks)
        "ちゅう" to listOf("中", "注", "昼", "虫", "宙"),
        "みち" to listOf("道", "未知", "路"),
        "くに" to listOf("国", "邦"),
        "ほん" to listOf("本", "ほん"),
        "てんき" to listOf("天気", "転機", "転記"),
        "あめ" to listOf("雨", "飴"),
        "はれ" to listOf("晴れ"),
        "くもり" to listOf("曇り"),
        "ことば" to listOf("言葉"),
        "もじ" to listOf("文字"),
        "にゅうりょく" to listOf("入力"),
        "へんかん" to listOf("変換", "返還"),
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
        "ぱそこん" to listOf("パソコン"),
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
        "とけい" to listOf("時計"),
        "みせ" to listOf("店"),
        "いえ" to listOf("家"),
        "へや" to listOf("部屋"),
        "ねこ" to listOf("猫"),
        "いぬ" to listOf("犬"),
        "ごはん" to listOf("ご飯", "ごはん"),
        "みず" to listOf("水"),
        "おちゃ" to listOf("お茶"),
        "こーひー" to listOf("コーヒー", "珈琲"),
        "らーめん" to listOf("ラーメン"),
        "かふぇ" to listOf("カフェ"),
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
        "てすと" to listOf("テスト"),
        "ぱんた" to listOf("Panta", "パンタ"),
        "じぇみに" to listOf("Gemini", "ジェミニ"),
        "べんり" to listOf("便利"),
        "かんたん" to listOf("簡単"),
        "たいへん" to listOf("大変"),
        "すき" to listOf("好き"),
        "きらい" to listOf("嫌い"),
        "かくにん" to listOf("確認"),
        "ちょうせい" to listOf("調整"),
        "がくしゅう" to listOf("学習"),
        "きどう" to listOf("起動"),
        "いみ" to listOf("意味"),
        "りゆう" to listOf("理由"),
        "もんだい" to listOf("問題"),
        "かいけつ" to listOf("解決"),
        "ていせい" to listOf("訂正"),
        "しゅうせい" to listOf("修正"),
        "かいぜん" to listOf("改善"),
        "いち" to listOf("位置", "一"),
        "うちまちがい" to listOf("打ち間違い"),
        "あるふぁべっと" to listOf("アルファベット"),
        "かたかな" to listOf("カタカナ", "片仮名"),
        "ひらがな" to listOf("ひらがな", "平仮名"),
        "ふりっく" to listOf("フリック"),
        "ぼたん" to listOf("ボタン"),
        "たなか" to listOf("田中"),
        "あと" to listOf("あと", "後", "跡"),
        "よく" to listOf("よく", "良く"),
        "いい" to listOf("いい", "良い"),
        "よい" to listOf("良い", "よい"),
        "よかった" to listOf("よかった", "良かった"),
        "よくない" to listOf("よくない", "良くない"),
        "おいしい" to listOf("美味しい", "おいしい"),
        "おいしかった" to listOf("美味しかった", "おいしかった"),
        "おいしくない" to listOf("美味しくない"),
        "おいしく" to listOf("美味しく"),
        "あたらしい" to listOf("新しい"),
        "かわいい" to listOf("かわいい", "可愛い"),
        "やばい" to listOf("やばい", "ヤバい", "ヤバイ"),
        "まじ" to listOf("マジ", "まじ", "本気"),
        "できる" to listOf("できる", "出来る"),
        "できた" to listOf("できた", "出来た"),
        "できない" to listOf("できない", "出来ない"),
        "できます" to listOf("できます", "出来ます"),
        "できること" to listOf("できること", "出来ること"),
        "する" to listOf("する"),
        "した" to listOf("した", "下"),
        "して" to listOf("して"),
        "します" to listOf("します"),
        "しました" to listOf("しました"),
        "しない" to listOf("しない"),
        "しません" to listOf("しません"),
        "したい" to listOf("したい"),
        "しよう" to listOf("しよう"),
        "です" to listOf("です"),
        "でした" to listOf("でした"),
        "ですね" to listOf("ですね"),
        "ます" to listOf("ます"),
        "ました" to listOf("ました"),
        "いく" to listOf("行く", "いく"),
        "いった" to listOf("行った", "言った"),
        "いって" to listOf("行って", "言って"),
        "くる" to listOf("来る"),
        "きた" to listOf("来た"),
        "きて" to listOf("来て"),
        "きます" to listOf("来ます"),
        "きました" to listOf("来ました"),
        "かえる" to listOf("帰る", "変える", "替える", "換える"),
        "ふる" to listOf("降る", "振る", "古"),
        "ある" to listOf("ある", "有る"),
        "いる" to listOf("いる", "居る"),
        "なる" to listOf("なる"),
        "ところ" to listOf("ところ", "所"),
        "また" to listOf("また"),
        "まだ" to listOf("まだ"),
        "もう" to listOf("もう")
    )

    private val coreVerbs: Map<String, List<VerbEntry>> = mapOf(
        "たべ" to listOf(VerbEntry("I", 1200, "食べ", true)),
        "み" to listOf(VerbEntry("I", 1200, "見", true)),
        "い" to listOf(VerbEntry("IK", 900, "行", true)),
        "き" to listOf(VerbEntry("k", 1300, "聞", true)),
        "かえ" to listOf(VerbEntry("r", 1600, "帰", true), VerbEntry("I", 1900, "変え", true)),
        "はし" to listOf(VerbEntry("r", 1700, "走", true)),
        "の" to listOf(VerbEntry("r", 1600, "乗", true), VerbEntry("m", 1600, "飲", true)),
        "か" to listOf(VerbEntry("u", 1400, "買", true), VerbEntry("k", 1400, "書", true)),
        "よ" to listOf(VerbEntry("m", 1500, "読", true)),
        "あそ" to listOf(VerbEntry("b", 1800, "遊", true)),
        "おいし" to listOf(VerbEntry("A", 1200, "美味し", true)),
        "あたらし" to listOf(VerbEntry("A", 950, "新し", true))
    )

    private val INFLECTIONS: Map<String, List<Inflection>> = buildInflections()

    private fun buildInflections(): Map<String, List<Inflection>> {
        fun godan(a: String, i: String, u: String, e: String, o: String, te: String, ta: String): List<Inflection> {
            return listOf(
                u, i + "に", a + "ない", a + "なかった", a + "なく", a + "れる", a + "れた", a + "せる", a + "せた",
                i + "ます", i + "ました", i + "ません", i + "ませんでした", i + "ましょう",
                i + "たい", i + "たかった", i + "たくない", i + "たく", i + "ながら", i + "やすい", i + "にくい",
                e, e + "ば", e + "る", e + "ます", e + "ない", o + "う",
                te, ta, te + "いる", te + "いた", te + "います", te + "いました", te + "いない", te + "てる", te + "てた", te + "ください"
            ).distinct().sortedByDescending { it.length }.map { Inflection(it, it == te) }
        }

        val ichidan = listOf(
            "る", "に", "た", "て", "ない", "なかった", "なく", "ず",
            "ます", "ました", "ません", "ませんでした", "ましょう",
            "たい", "たかった", "たくない", "たく", "よう", "れば", "ろ", "よ",
            "られる", "られた", "られない", "させる", "させた", "させない",
            "ている", "ていた", "ています", "ていました", "ていない", "てる", "てた", "てください",
            "ながら", "やすい", "にくい", "すぎる", "すぎた"
        ).sortedByDescending { it.length }.map { Inflection(it, it == "て") }

        val adj = listOf(
            "い", "く", "くて", "くない", "くなかった", "くなく", "かった", "ければ", "さ", "そう", "すぎる", "すぎた"
        ).sortedByDescending { it.length }.map { Inflection(it) }

        return mapOf(
            "I" to ichidan,
            "A" to adj,
            "IK" to godan("か", "き", "く", "け", "こ", "って", "った"),
            "k" to godan("か", "き", "く", "け", "こ", "いて", "いた"),
            "g" to godan("が", "ぎ", "ぐ", "げ", "ご", "いで", "いだ"),
            "s" to godan("さ", "し", "す", "せ", "そ", "して", "した"),
            "t" to godan("た", "ち", "つ", "て", "と", "って", "った"),
            "n" to godan("な", "に", "ぬ", "ね", "の", "んで", "んだ"),
            "b" to godan("ば", "び", "ぶ", "べ", "ぼ", "んで", "んだ"),
            "m" to godan("ま", "み", "む", "め", "も", "んで", "んだ"),
            "r" to godan("ら", "り", "る", "れ", "ろ", "って", "った"),
            "u" to godan("わ", "い", "う", "え", "お", "って", "った")
        )
    }

    // ---------- Candidate Lookup ----------

    fun lookupCandidates(reading: String): List<String> {
        val out = ArrayList<String>()
        coreWords[reading]?.forEach { if (it !in out) out.add(it) }
        lookupInflectedCandidates(reading, true).forEach { if (it !in out) out.add(it) }
        val snap = loaded
        if (snap != null) {
            snap.nouns[reading]?.forEach { if (it.surface !in out) out.add(it.surface) }
            lookupInflectedCandidates(reading, false).forEach { if (it !in out) out.add(it) }
        }
        return out
    }

    private fun lookupInflectedCandidates(word: String, useCore: Boolean): List<String> {
        if (word.length < 2) return emptyList()
        val out = ArrayList<String>()
        val source = if (useCore) coreVerbs else (loaded?.verbs ?: return emptyList())
        val maxStem = if (useCore) 6 else (loaded?.maxVerbStemLen ?: 6)
        val upper = (word.length - 1).coerceAtMost(maxStem)
        for (len in upper downTo 1) {
            val stem = word.substring(0, len)
            val entries = source[stem] ?: continue
            val rest = word.substring(len)
            for (e in entries) {
                val infls = INFLECTIONS[e.tag] ?: continue
                if (infls.any { it.suffix == rest }) {
                    val surface = e.candStem + rest
                    if (surface !in out) out.add(surface)
                }
            }
        }
        return out
    }

    // ---------- Cost-Driven Viterbi / DP Segmentation ----------

    fun segment(
        kana: String,
        userWords: Map<String, String>,
        topCandidateFn: (String) -> String
    ): MutableList<Segment> {
        if (kana.isEmpty()) return mutableListOf()
        val n = kana.length
        val snap = loaded
        val maxLen = (snap?.maxNounLen ?: 14).coerceAtMost(n)
        val maxVerbStem = (snap?.maxVerbStemLen ?: 10).coerceAtMost(n)
        val segPen = 3800

        val edgesAt = Array(n) { ArrayList<Edge>(10) }
        for (i in 0 until n) {
            val remain = n - i
            // 1. User words (highest priority)
            for ((read, word) in userWords) {
                if (read.isNotEmpty() && read.length <= remain && kana.startsWith(read, i)) {
                    edgesAt[i].add(Edge(i, i + read.length, read, word, Cat.USER, segPen - 1200 - read.length * 360))
                }
            }
            // 2. Core words, particles, auxiliaries, and Mozc cost-ranked entries
            val hi = remain.coerceAtMost(maxLen)
            for (len in 1..hi) {
                val sub = kana.substring(i, i + len)
                coreWords[sub]?.let { list ->
                    val cost = segPen - 200 - len * 300
                    edgesAt[i].add(Edge(i, i + len, sub, topCandidateFn(sub).ifEmpty { list.first() }, Cat.CORE, cost))
                }
                if (len == 1 && sub in PARTICLES_1) {
                    edgesAt[i].add(Edge(i, i + 1, sub, sub, Cat.PARTICLE, segPen + 950))
                } else if (len >= 2 && sub in PARTICLES_MULTI) {
                    edgesAt[i].add(Edge(i, i + len, sub, sub, Cat.PARTICLE, segPen + 700 - len * 240))
                }
                if (sub in AUXILIARIES) {
                    edgesAt[i].add(Edge(i, i + len, sub, sub, Cat.AUX, segPen + 50 - len * 280))
                }
                if (snap != null) {
                    snap.nouns[sub]?.firstOrNull()?.let { c0 ->
                        val cat = mapCat(c0.cat)
                        var extra = 0
                        if (len == 1 && cat != Cat.PARTICLE && cat != Cat.AUX) extra += 1900
                        else if (cat == Cat.PROPER) extra += 1200
                        else if (cat == Cat.VERB && len <= 2) extra += 1400
                        else if (cat == Cat.SUFFIX && len == 1) extra += 1600
                        edgesAt[i].add(Edge(i, i + len, sub, c0.surface, cat, segPen + c0.cost + extra - len * 240))
                    }
                }
            }

            // 3. Conjugated verbs & adjectives (core + Mozc-derived stems with real costs)
            val vHi = (remain - 1).coerceAtMost(maxVerbStem)
            if (vHi >= 1) {
                for (stemLen in 1..vHi) {
                    val stem = kana.substring(i, i + stemLen)
                    val cEntries = coreVerbs[stem]
                    val sEntries = snap?.verbs?.get(stem)
                    if (cEntries == null && sEntries == null) continue
                    val tailStart = i + stemLen
                    val checkEntries = if (cEntries != null && sEntries != null) cEntries + sEntries else (cEntries ?: sEntries!!)
                    for (e in checkEntries) {
                        val infls = INFLECTIONS[e.tag] ?: continue
                        for (infl in infls) {
                            val end = tailStart + infl.suffix.length
                            if (end <= n && kana.startsWith(infl.suffix, tailStart)) {
                                val read = kana.substring(i, end)
                                val surface = e.candStem + infl.suffix
                                val cat = if (e.tag == "A") Cat.ADJ else Cat.VERB
                                val cost = segPen + e.cost - read.length * 280 - (if (e.core) 200 else 0)
                                edgesAt[i].add(Edge(i, end, read, surface, cat, cost))
                                break
                            }
                        }
                    }
                }
            }

            // 4. Contiguous UNKNOWN chunk fallback (always kept in original hiragana)
            val uHi = remain.coerceAtMost(10)
            for (len in 1..uHi) {
                val sub = kana.substring(i, i + len)
                edgesAt[i].add(Edge(i, i + len, sub, sub, Cat.UNKNOWN, segPen + 7800 + len * 1600))
            }
        }

        val cats = Cat.values()
        val numCats = cats.size
        val INF = 1_000_000_000
        val dp = Array(n + 1) { IntArray(numCats) { INF } }
        val prevPos = Array(n + 1) { IntArray(numCats) { -1 } }
        val prevCat = Array(n + 1) { IntArray(numCats) { -1 } }
        val prevEdge = Array(n + 1) { arrayOfNulls<Edge>(numCats) }

        dp[0][Cat.BOS.ordinal] = 0

        for (i in 0 until n) {
            for (pc in 0 until numCats) {
                val curCost = dp[i][pc]
                if (curCost >= INF) continue
                val pCat = cats[pc]
                for (edge in edgesAt[i]) {
                    val ec = edge.cat.ordinal
                    val total = curCost + edge.cost + transitionCost(pCat, edge, kana)
                    if (total < dp[edge.end][ec]) {
                        dp[edge.end][ec] = total
                        prevPos[edge.end][ec] = i
                        prevCat[edge.end][ec] = pc
                        prevEdge[edge.end][ec] = edge
                    }
                }
            }
        }

        var bestC = 0
        var bestScore = INF
        for (c in 0 until numCats) {
            if (dp[n][c] < bestScore) {
                bestScore = dp[n][c]
                bestC = c
            }
        }

        val rawSegs = ArrayList<Segment>()
        var pos = n
        var catIdx = bestC
        while (pos > 0 && prevEdge[pos][catIdx] != null) {
            val e = prevEdge[pos][catIdx]!!
            // Never run katakana/dict fallback on UNKNOWN edges; keep original hiragana!
            val chosen = if (e.cat == Cat.USER || e.cat == Cat.PARTICLE || e.cat == Cat.AUX || e.cat == Cat.VERB || e.cat == Cat.ADJ || e.cat == Cat.UNKNOWN) {
                e.surface
            } else {
                topCandidateFn(e.reading).ifEmpty { e.surface }
            }
            rawSegs.add(Segment(e.reading, chosen))
            val pp = prevPos[pos][catIdx]
            val pc = prevCat[pos][catIdx]
            pos = pp
            catIdx = pc
        }
        rawSegs.reverse()

        // Merge any adjacent unknown hiragana fragments cleanly
        val merged = mutableListOf<Segment>()
        for (seg in rawSegs) {
            val isUnk = seg.text == seg.read &&
                seg.read !in PARTICLES_1 && seg.read !in PARTICLES_MULTI &&
                seg.read !in AUXILIARIES && seg.read !in coreWords &&
                (loaded?.nouns?.containsKey(seg.read) != true)
            if (merged.isNotEmpty() && isUnk) {
                val prev = merged.last()
                val prevIsUnk = prev.text == prev.read &&
                    prev.read !in PARTICLES_1 && prev.read !in PARTICLES_MULTI &&
                    prev.read !in AUXILIARIES && prev.read !in coreWords &&
                    (loaded?.nouns?.containsKey(prev.read) != true)
                if (prevIsUnk) {
                    val combined = prev.read + seg.read
                    merged[merged.lastIndex] = Segment(combined, combined)
                    continue
                }
            }
            merged.add(seg)
        }
        return merged
    }

    private fun mapCat(ch: Char): Cat = when (ch) {
        'P' -> Cat.PARTICLE
        'X' -> Cat.AUX
        'D' -> Cat.ADV
        'V' -> Cat.VERB
        'A' -> Cat.ADJ
        'E' -> Cat.PROPER
        'S' -> Cat.SUFFIX
        'F' -> Cat.PREFIX
        'I' -> Cat.INTERJ
        else -> Cat.NOUN
    }

    private fun transitionCost(prev: Cat, next: Edge, full: String): Int {
        var bonus = 0
        when (next.cat) {
            Cat.PARTICLE -> {
                if (next.reading.length == 1) {
                    if (prev == Cat.BOS || prev == Cat.UNKNOWN) bonus += 2800
                    else if (prev == Cat.PARTICLE) {
                        val pChar = if (next.start > 0) full.substring(next.start - 1, next.end) else ""
                        if (pChar !in VALID_PARTICLE_PAIRS) bonus += 2200
                    } else if (prev == Cat.CORE || prev == Cat.NOUN || prev == Cat.PROPER || prev == Cat.SUFFIX || prev == Cat.AUX) {
                        bonus -= 900
                    }
                }
            }
            Cat.AUX -> {
                if (prev == Cat.BOS || prev == Cat.UNKNOWN) bonus += 2600
            }
            Cat.UNKNOWN -> {
                if (prev == Cat.UNKNOWN) bonus += 2200
            }
            Cat.SUFFIX -> {
                if (prev == Cat.BOS) bonus += 1600
            }
            Cat.PREFIX -> {
                if (next.end == full.length) bonus += 2400
            }
            else -> {}
        }
        return bonus
    }

    // ---------- Offline Smart Typo Correction ----------

    private val FLICK_GROUPS = listOf(
        "あいうえお", "かきくけこ", "さしすせそ", "たちつてと", "なにぬねの",
        "はひふへほ", "まみむめも", "やゆよ", "らりるれろ", "わをんー"
    )
    private val DAKUTEN_EQUIV = mapOf(
        'か' to 'が', 'が' to 'か', 'き' to 'ぎ', 'ぎ' to 'き', 'く' to 'ぐ', 'ぐ' to 'く',
        'け' to 'げ', 'げ' to 'け', 'こ' to 'ご', 'ご' to 'こ', 'さ' to 'ざ', 'ざ' to 'さ',
        'し' to 'じ', 'じ' to 'し', 'す' to 'ず', 'ず' to 'す', 'せ' to 'ぜ', 'ぜ' to 'せ',
        'そ' to 'ぞ', 'ぞ' to 'そ', 'た' to 'だ', 'だ' to 'た', 'ち' to 'ぢ', 'ぢ' to 'ち',
        'つ' to 'づ', 'づ' to 'つ', 'て' to 'で', 'で' to 'て', 'と' to 'ど', 'ど' to 'と',
        'は' to 'ば', 'ば' to 'は', 'ひ' to 'び', 'び' to 'ひ', 'ふ' to 'ぶ', 'ぶ' to 'ふ',
        'へ' to 'べ', 'べ' to 'へ', 'ほ' to 'ぼ', 'ぼ' to 'ほ', 'ぱ' to 'は', 'ぴ' to 'ひ',
        'ぷ' to 'ふ', 'ぺ' to 'へ', 'ぽ' to 'ほ', 'っ' to 'つ', 'ゃ' to 'や', 'ゅ' to 'ゆ', 'ょ' to 'よ'
    )

    fun suggestKanaTypo(kana: String): String? {
        if (kana.length < 3 || kana in coreWords || loaded?.nouns?.containsKey(kana) == true) return null
        val n = kana.length
        for (i in 0 until n) {
            val ch = kana[i]
            DAKUTEN_EQUIV[ch]?.let { alt ->
                val cand = kana.substring(0, i) + alt + kana.substring(i + 1)
                if (cand in coreWords) return cand
            }
            val group = FLICK_GROUPS.firstOrNull { ch in it }
            if (group != null) {
                for (alt in group) {
                    if (alt == ch) continue
                    val cand = kana.substring(0, i) + alt + kana.substring(i + 1)
                    if (cand in coreWords) return cand
                }
            }
        }
        return null
    }

    fun hiraganaToKatakana(src: String): String {
        val sb = StringBuilder(src.length)
        for (ch in src) {
            if (ch in '\u3041'..'\u3096') sb.append((ch.code + 0x60).toChar())
            else sb.append(ch)
        }
        return sb.toString()
    }
}
