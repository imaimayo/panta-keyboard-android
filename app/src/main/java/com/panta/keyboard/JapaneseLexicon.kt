package com.panta.keyboard

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * Offline Japanese lexicon + Viterbi/DP minimum-cost clause segmenter + conjugation engine.
 *
 * Uses a small high-priority core table available immediately at 0 ms, then asynchronously loads
 * the compiled SKK-JISYO.ML asset (`assets/ja_dict.gz`, GPL-2.0, ~45k entries) in the background.
 */
object JapaneseLexicon {
    private enum class Cat { BOS, USER, CORE, SKK_NOUN, VERB, ADJ, PARTICLE, AUX, UNKNOWN }

    private class VerbEntry(val tag: String, val cands: List<String>, val core: Boolean)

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
        val nouns: Map<String, List<String>>,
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
                val nouns = HashMap<String, List<String>>(44000)
                val verbs = HashMap<String, MutableList<VerbEntry>>(4500)
                var maxN = 1
                var maxV = 1
                appCtx.assets.open("ja_dict.gz").use { raw ->
                    GZIPInputStream(raw).use { gz ->
                        BufferedReader(InputStreamReader(gz, Charsets.UTF_8), 32768).use { br ->
                            var line = br.readLine()
                            while (line != null) {
                                val t1 = line.indexOf('\t')
                                if (t1 > 0) {
                                    when (line[0]) {
                                        'N' -> {
                                            val t2 = line.indexOf('\t', t1 + 1)
                                            if (t2 > t1 + 1) {
                                                val read = line.substring(t1 + 1, t2)
                                                val cands = line.substring(t2 + 1).split('|')
                                                if (read.isNotEmpty() && cands.isNotEmpty()) {
                                                    nouns[read] = cands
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
                                                val cands = line.substring(t3 + 1).split('|')
                                                if (stem.isNotEmpty() && cands.isNotEmpty()) {
                                                    verbs.getOrPut(stem) { ArrayList(2) }
                                                        .add(VerbEntry(tag, cands, false))
                                                    if (stem.length > maxV) maxV = stem.length
                                                }
                                            }
                                        }
                                    }
                                }
                                line = br.readLine()
                            }
                        }
                    }
                }
                loaded = DictSnapshot(nouns, verbs, maxN.coerceAtMost(20), maxV.coerceAtMost(12))
            } catch (_: Exception) {
                // Keep core built-in lexicon if asset fails to load
            } finally {
                loading = false
            }
        }, "panta-dict-loader").apply {
            isDaemon = true
            start()
        }
    }

    // ---------- Curated high-priority everyday lexicon ----------

    private val PARTICLES_1 = setOf("は", "が", "を", "に", "で", "の", "と", "も", "へ", "や", "か", "ね", "よ", "わ", "さ", "な")
    private val PARTICLES_MULTI = setOf(
        "から", "まで", "より", "けど", "けれど", "けれども", "ので", "のに", "でも", "って",
        "には", "では", "とは", "にも", "とも", "への", "での", "との", "のは", "のが", "のを",
        "からは", "までは", "だけ", "ばかり", "ながら", "など", "かも", "かな", "よね", "だよ", "だね"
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
        "こと", "もの", "よう", "そう", "らしい", "みたい", "かも", "すぎる", "やすい", "にくい"
    )

    val coreWords: Map<String, List<String>> = mapOf(
        // Greetings & common phrases (modern defaults win over archaic SKK ordering)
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
        "なまえ" to listOf("名前"),
        // Time & places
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
        // Everyday & modern katakana/tech nouns
        "てんき" to listOf("天気", "転機", "転記"),
        "あめ" to listOf("雨", "飴"),
        "はれ" to listOf("晴れ"),
        "くもり" to listOf("曇り"),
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
        "ほん" to listOf("本"),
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
        "うちまちがい" to listOf("打ち間違い"),
        "あるふぁべっと" to listOf("アルファベット"),
        // Common fixed verb/adj forms
        "いい" to listOf("いい", "良い"),
        "よい" to listOf("良い", "よい"),
        "よかった" to listOf("よかった", "良かった"),
        "よくない" to listOf("よくない", "良くない"),
        "できる" to listOf("できる", "出来る"),
        "できた" to listOf("できた", "出来た"),
        "できない" to listOf("できない", "出来ない"),
        "できます" to listOf("できます", "出来ます"),
        "できますか" to listOf("できますか", "出来ますか"),
        "できること" to listOf("できること", "出来ること"),
        "する" to listOf("する"),
        "した" to listOf("した"),
        "して" to listOf("して"),
        "します" to listOf("します"),
        "しました" to listOf("しました"),
        "しない" to listOf("しない"),
        "しません" to listOf("しません"),
        "したい" to listOf("したい"),
        "したかった" to listOf("したかった"),
        "しよう" to listOf("しよう"),
        "くる" to listOf("来る"),
        "きた" to listOf("来た"),
        "きて" to listOf("来て"),
        "きます" to listOf("来ます"),
        "きました" to listOf("来ました"),
        "こない" to listOf("来ない"),
        "きたい" to listOf("来たい"),
        "ある" to listOf("ある", "有る"),
        "あった" to listOf("あった"),
        "あります" to listOf("あります"),
        "ありました" to listOf("ありました"),
        "いる" to listOf("いる", "居る"),
        "いた" to listOf("いた"),
        "います" to listOf("います"),
        "いました" to listOf("いました"),
        "なる" to listOf("なる"),
        "なった" to listOf("なった"),
        "なって" to listOf("なって"),
        "なります" to listOf("なります"),
        "なりました" to listOf("なりました"),
        "いって" to listOf("行って", "言って"),
        "いった" to listOf("行った", "言った"),
        "おいしい" to listOf("美味しい", "おいしい"),
        "おいしかった" to listOf("美味しかった", "おいしかった"),
        "おいしくない" to listOf("美味しくない"),
        "おいしく" to listOf("美味しく"),
        "ところ" to listOf("ところ", "所"),
        "また" to listOf("また"),
        "まだ" to listOf("まだ"),
        "もう" to listOf("もう"),
        "よく" to listOf("よく", "良く"),
        "たなか" to listOf("田中"),
        "あと" to listOf("あと", "後", "跡"),
        "かたかな" to listOf("カタカナ", "片仮名"),
        "ひらがな" to listOf("ひらがな", "平仮名"),
        "ふりっく" to listOf("フリック")
    )

    private val coreVerbs: Map<String, List<VerbEntry>> = mapOf(
        "たべ" to listOf(VerbEntry("I", listOf("食べ"), true)),
        "み" to listOf(VerbEntry("I", listOf("見", "観", "視", "診"), true)),
        "い" to listOf(VerbEntry("IK", listOf("行"), true), VerbEntry("I", listOf("居"), true)),
        "き" to listOf(VerbEntry("k", listOf("聞", "聴", "効"), true), VerbEntry("I", listOf("着"), true)),
        "ね" to listOf(VerbEntry("I", listOf("寝"), true)),
        "で" to listOf(VerbEntry("I", listOf("出"), true)),
        "でき" to listOf(VerbEntry("I", listOf("出来"), true)),
        "おき" to listOf(VerbEntry("I", listOf("起"), true)),
        "おり" to listOf(VerbEntry("I", listOf("降", "下"), true)),
        "かり" to listOf(VerbEntry("I", listOf("借"), true)),
        "たり" to listOf(VerbEntry("I", listOf("足"), true)),
        "おち" to listOf(VerbEntry("I", listOf("落"), true)),
        "おぼえ" to listOf(VerbEntry("I", listOf("覚"), true)),
        "おしえ" to listOf(VerbEntry("I", listOf("教"), true)),
        "こたえ" to listOf(VerbEntry("I", listOf("答"), true)),
        "かんがえ" to listOf(VerbEntry("I", listOf("考"), true)),
        "しらべ" to listOf(VerbEntry("I", listOf("調"), true)),
        "ならべ" to listOf(VerbEntry("I", listOf("並"), true)),
        "はじめ" to listOf(VerbEntry("I", listOf("始"), true)),
        "わすれ" to listOf(VerbEntry("I", listOf("忘"), true)),
        "あつめ" to listOf(VerbEntry("I", listOf("集"), true)),
        "きめ" to listOf(VerbEntry("I", listOf("決"), true)),
        "みせ" to listOf(VerbEntry("I", listOf("見"), true)),
        "いれ" to listOf(VerbEntry("I", listOf("入"), true)),
        "あけ" to listOf(VerbEntry("I", listOf("開"), true)),
        "しめ" to listOf(VerbEntry("I", listOf("閉"), true)),
        "つけ" to listOf(VerbEntry("I", listOf("付", "点"), true)),
        "かけ" to listOf(VerbEntry("I", listOf("掛", "駆"), true)),
        "あげ" to listOf(VerbEntry("I", listOf("上", "挙"), true)),
        "くれ" to listOf(VerbEntry("I", listOf("呉"), true)),
        "つたえ" to listOf(VerbEntry("I", listOf("伝え"), true)),
        "かえ" to listOf(
            VerbEntry("r", listOf("帰", "返", "還"), true),
            VerbEntry("I", listOf("変", "替", "換", "代"), true),
            VerbEntry("s", listOf("返", "帰"), true)
        ),
        "はし" to listOf(VerbEntry("r", listOf("走"), true)),
        "の" to listOf(VerbEntry("r", listOf("乗", "載"), true), VerbEntry("m", listOf("飲", "呑"), true)),
        "つく" to listOf(VerbEntry("r", listOf("作", "造", "創"), true)),
        "わか" to listOf(VerbEntry("r", listOf("分", "解"), true)),
        "おわ" to listOf(VerbEntry("r", listOf("終"), true)),
        "はじま" to listOf(VerbEntry("r", listOf("始"), true)),
        "と" to listOf(VerbEntry("r", listOf("撮", "取", "採"), true)),
        "すわ" to listOf(VerbEntry("r", listOf("座"), true)),
        "ねむ" to listOf(VerbEntry("r", listOf("眠"), true), VerbEntry("A", listOf("眠"), true)),
        "か" to listOf(
            VerbEntry("u", listOf("買", "飼"), true),
            VerbEntry("k", listOf("書", "描"), true),
            VerbEntry("s", listOf("貸"), true),
            VerbEntry("t", listOf("勝"), true)
        ),
        "つか" to listOf(VerbEntry("u", listOf("使"), true)),
        "あら" to listOf(VerbEntry("u", listOf("洗"), true)),
        "わら" to listOf(VerbEntry("u", listOf("笑"), true)),
        "あ" to listOf(VerbEntry("u", listOf("会", "合"), true), VerbEntry("r", listOf("有", "在"), true)),
        "よ" to listOf(VerbEntry("m", listOf("読"), true), VerbEntry("b", listOf("呼"), true), VerbEntry("A", listOf("良"), true)),
        "す" to listOf(VerbEntry("m", listOf("住", "済"), true), VerbEntry("k", listOf("好"), true)),
        "やす" to listOf(VerbEntry("m", listOf("休"), true), VerbEntry("A", listOf("安"), true)),
        "たの" to listOf(VerbEntry("m", listOf("頼"), true)),
        "し" to listOf(VerbEntry("n", listOf("死"), true), VerbEntry("r", listOf("知"), true)),
        "あそ" to listOf(VerbEntry("b", listOf("遊"), true)),
        "えら" to listOf(VerbEntry("b", listOf("選"), true)),
        "はな" to listOf(VerbEntry("s", listOf("話", "離"), true)),
        "だ" to listOf(VerbEntry("s", listOf("出"), true)),
        "なお" to listOf(VerbEntry("s", listOf("直", "治"), true)),
        "さが" to listOf(VerbEntry("s", listOf("探", "捜"), true)),
        "ま" to listOf(VerbEntry("t", listOf("待"), true)),
        "も" to listOf(VerbEntry("t", listOf("持"), true)),
        "た" to listOf(VerbEntry("t", listOf("立"), true)),
        "う" to listOf(VerbEntry("t", listOf("打", "撃"), true)),
        "およ" to listOf(VerbEntry("g", listOf("泳"), true)),
        "あたらし" to listOf(VerbEntry("A", listOf("新し"), true)),
        "たのし" to listOf(VerbEntry("A", listOf("楽し"), true)),
        "うれし" to listOf(VerbEntry("A", listOf("嬉し"), true)),
        "さむ" to listOf(VerbEntry("A", listOf("寒"), true)),
        "あつ" to listOf(VerbEntry("A", listOf("暑", "熱"), true)),
        "はや" to listOf(VerbEntry("A", listOf("早", "速"), true)),
        "おそ" to listOf(VerbEntry("A", listOf("遅"), true)),
        "おおき" to listOf(VerbEntry("A", listOf("大き"), true)),
        "ちいさ" to listOf(VerbEntry("A", listOf("小さ"), true)),
        "たか" to listOf(VerbEntry("A", listOf("高"), true)),
        "すご" to listOf(VerbEntry("A", listOf("凄"), true)),
        "むずかし" to listOf(VerbEntry("A", listOf("難し"), true)),
        "やさし" to listOf(VerbEntry("A", listOf("優し", "易し"), true)),
        "おも" to listOf(VerbEntry("A", listOf("重"), true), VerbEntry("u", listOf("思"), true)),
        "かる" to listOf(VerbEntry("A", listOf("軽"), true)),
        "なが" to listOf(VerbEntry("A", listOf("長"), true)),
        "みじか" to listOf(VerbEntry("A", listOf("短"), true)),
        "あかる" to listOf(VerbEntry("A", listOf("明"), true)),
        "くら" to listOf(VerbEntry("A", listOf("暗"), true)),
        "ひろ" to listOf(VerbEntry("A", listOf("広"), true)),
        "せま" to listOf(VerbEntry("A", listOf("狭"), true)),
        "つよ" to listOf(VerbEntry("A", listOf("強"), true)),
        "よわ" to listOf(VerbEntry("A", listOf("弱"), true)),
        "いそがし" to listOf(VerbEntry("A", listOf("忙し"), true)),
        "ほし" to listOf(VerbEntry("A", listOf("欲し"), true)),
        "いた" to listOf(VerbEntry("A", listOf("痛"), true)),
        "わる" to listOf(VerbEntry("A", listOf("悪"), true)),
        "しろ" to listOf(VerbEntry("A", listOf("白"), true)),
        "くろ" to listOf(VerbEntry("A", listOf("黒"), true)),
        "あか" to listOf(VerbEntry("A", listOf("赤"), true)),
        "あお" to listOf(VerbEntry("A", listOf("青"), true)),
        "ちか" to listOf(VerbEntry("A", listOf("近"), true)),
        "とお" to listOf(VerbEntry("A", listOf("遠"), true)),
        "ふる" to listOf(VerbEntry("A", listOf("古"), true))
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
            "IK" to godan("か", "き", "く", "け", "こ", "って", "った"), // 行く irregular
            "k" to godan("か", "き", "く", "け", "こ", "いて", "いた"),
            "g" to godan("が", "ぎ", "ぐ", "げ", "ご", "いで", "いだ"),
            "s" to godan("さ", "し", "す", "せ", "そ", "して", "した"),
            "t" to godan("た", "ち", "つ", "て", "と", "って", "った"),
            "n" to godan("な", "に", "ぬ", "ね", "の", "んで", "んだ"),
            "b" to godan("ば", "び", "ぶ", "べ", "ぼ", "んで", "んだ"),
            "m" to godan("ま", "み", "む", "め", "も", "んで", "んだ"),
            "r" to godan("ら", "り", "る", "れ", "ろ", "って", "った"),
            "u" to godan("わ", "い", "う", "え", "お", "って", "った"),
            "z" to listOf("じる", "じた", "じて", "じない", "じます", "じました", "ずる", "じた", "じて", "ずれば")
                .sortedByDescending { it.length }.map { Inflection(it) }
        )
    }

    // ---------- Candidate Lookup ----------

    fun lookupCandidates(reading: String): List<String> {
        val out = ArrayList<String>()
        coreWords[reading]?.forEach { if (it !in out) out.add(it) }
        lookupInflectedCandidates(reading, true).forEach { if (it !in out) out.add(it) }
        val snap = loaded
        if (snap != null) {
            snap.nouns[reading]?.forEach { if (it !in out) out.add(it) }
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
                    for (c in e.cands) {
                        val surface = combineStemAndSuffix(c, rest)
                        if (surface !in out) out.add(surface)
                    }
                }
            }
        }
        return out
    }

    private fun combineStemAndSuffix(candStem: String, suffix: String): String {
        return candStem + suffix
    }

    // ---------- Viterbi / DP Minimum-Cost Segmentation ----------

    fun segment(
        kana: String,
        userWords: Map<String, String>,
        topCandidateFn: (String) -> String
    ): MutableList<Segment> {
        if (kana.isEmpty()) return mutableListOf()
        val n = kana.length
        val snap = loaded
        val maxLen = (snap?.maxNounLen ?: 16).coerceAtMost(n)
        val maxVerbStem = (snap?.maxVerbStemLen ?: 8).coerceAtMost(n)

        // Build outgoing edges for each start position
        val edgesAt = Array(n) { ArrayList<Edge>(8) }
        for (i in 0 until n) {
            val remain = n - i
            // 1. User words (strongest priority)
            for ((read, word) in userWords) {
                if (read.isNotEmpty() && read.length <= remain && kana.startsWith(read, i)) {
                    edgesAt[i].add(Edge(i, i + read.length, read, word, Cat.USER, 80 - read.length * 160))
                }
            }
            // 2. Core words & multi-char particles & auxiliaries
            val hi = remain.coerceAtMost(maxLen)
            for (len in 1..hi) {
                val sub = kana.substring(i, i + len)
                coreWords[sub]?.let { list ->
                    val cost = if (len == 1) 620 else (260 - len * 190)
                    edgesAt[i].add(Edge(i, i + len, sub, topCandidateFn(sub).ifEmpty { list.first() }, Cat.CORE, cost))
                }
                if (len == 1 && sub in PARTICLES_1) {
                    edgesAt[i].add(Edge(i, i + 1, sub, sub, Cat.PARTICLE, 160))
                } else if (len >= 2 && sub in PARTICLES_MULTI) {
                    edgesAt[i].add(Edge(i, i + len, sub, sub, Cat.PARTICLE, 140 - len * 90))
                }
                if (len >= 1 && sub in AUXILIARIES) {
                    edgesAt[i].add(Edge(i, i + len, sub, sub, Cat.AUX, 160 - len * 115))
                }
                // 3. SKK nouns/compounds/katakana
                if (snap != null) {
                    snap.nouns[sub]?.let { list ->
                        val cost = if (len == 1) 1120 else (780 - len * 155)
                        edgesAt[i].add(Edge(i, i + len, sub, topCandidateFn(sub).ifEmpty { list.first() }, Cat.SKK_NOUN, cost))
                    }
                }
            }

            // 4. Conjugated verbs & adjectives (core + SKK okuri-ari)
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
                                val surface = combineStemAndSuffix(e.cands.first(), infl.suffix)
                                val cat = if (e.tag == "A") Cat.ADJ else Cat.VERB
                                val base = if (e.core) 300 else 580
                                // Favor cohesive full inflections and longer verb stems (e.g. かえ+る=帰る over か+える=買える)
                                val cost = base - read.length * 210 - stemLen * 95
                                edgesAt[i].add(Edge(i, end, read, surface, cat, cost))
                                break // longest matching inflection per stem/tag
                            }
                        }
                    }
                }
            }

            // 5. Contiguous UNKNOWN chunk fallback (prefer grouping unknown kana together instead of shattering)
            val uHi = remain.coerceAtMost(10)
            for (len in 1..uHi) {
                val sub = kana.substring(i, i + len)
                edgesAt[i].add(Edge(i, i + len, sub, sub, Cat.UNKNOWN, 980 + len * 220))
            }
        }

        // DP state: best cost arriving at position `pos` with previous category `cat`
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
                    val trans = transitionCost(pCat, edge, kana)
                    val total = curCost + edge.cost + trans
                    if (total < dp[edge.end][ec]) {
                        dp[edge.end][ec] = total
                        prevPos[edge.end][ec] = i
                        prevCat[edge.end][ec] = pc
                        prevEdge[edge.end][ec] = edge
                    }
                }
            }
        }

        // Backtrack minimum-cost path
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

        // Post-pass: merge consecutive unknown kana fragments if DP still left any adjacent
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

    private fun transitionCost(prev: Cat, next: Edge, full: String): Int {
        var bonus = 0
        when (next.cat) {
            Cat.PARTICLE -> {
                if (next.reading.length == 1) {
                    // Prevent 1-char particles from shattering the start of a word (はしる, とけい, ねこ)
                    if (prev == Cat.BOS || prev == Cat.UNKNOWN) bonus += 820
                    else if (prev == Cat.PARTICLE) {
                        val pChar = if (next.start > 0) full.substring(next.start - 1, next.end) else ""
                        if (pChar !in VALID_PARTICLE_PAIRS) bonus += 620
                    } else if (prev == Cat.CORE || prev == Cat.SKK_NOUN || prev == Cat.AUX) {
                        bonus -= 190
                    } else if (prev == Cat.VERB || prev == Cat.ADJ) {
                        // Only sentence-final/conjunctive particles naturally attach after verbs/adjs
                        if (next.reading !in setOf("か", "ね", "よ", "わ", "と", "の", "が", "に", "で", "を", "は", "も")) {
                            bonus += 420
                        }
                    }
                }
            }
            Cat.AUX -> {
                if (prev == Cat.BOS || prev == Cat.UNKNOWN) bonus += 580
            }
            Cat.UNKNOWN -> {
                // Penalize starting a new unknown fragment so adjacent unknowns merge cleanly
                if (prev == Cat.UNKNOWN) bonus += 460
            }
            Cat.SKK_NOUN -> {
                if (next.reading.length == 1 && prev == Cat.UNKNOWN) bonus += 380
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

    /**
     * Suggests a single-typo correction for a kana string (12-key flick direction slip,
     * dakuten/handakuten omission, or small-kana slip) using the high-priority core lexicon.
     */
    fun suggestKanaTypo(kana: String): String? {
        if (kana.length < 3 || kana in coreWords || loaded?.nouns?.containsKey(kana) == true) return null
        val n = kana.length
        for (i in 0 until n) {
            val ch = kana[i]
            // 1. Dakuten / handakuten / small-kana slip
            DAKUTEN_EQUIV[ch]?.let { alt ->
                val cand = kana.substring(0, i) + alt + kana.substring(i + 1)
                if (cand in coreWords) return cand
            }
            // 2. Same 12-key row flick slip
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
