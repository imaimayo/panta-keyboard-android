package com.panta.keyboard

import android.content.Context
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream

/**
 * Offline Japanese lexicon + cost-driven Viterbi/DP clause segmenter + conjugation engine.
 *
 * Loads the compiled Google Mozc OSS binary dictionary (`PBD1` format in `assets/ja_dict.gz`,
 * BSD-3-Clause / IPAdic: ~127k standalone-ranked readings + ~4.7k verb/adjective stems) into flat
 * primitive arrays + UTF-16 char pools for near-instant load and zero-allocation binary-search
 * lookups on every keystroke.
 */
object JapaneseLexicon {
    private enum class Cat { BOS, USER, CORE, NOUN, PROPER, SUFFIX, PREFIX, ADV, INTERJ, VERB, ADJ, PARTICLE, AUX, UNKNOWN }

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

    private val TAGS = arrayOf("I", "A", "IK", "k", "g", "s", "t", "n", "b", "m", "r", "u")

    private class DictSnapshot(
        val nCount: Int,
        val nKeyPool: CharArray,
        val nKeyOff: IntArray,
        val nCandStart: IntArray,
        val cSurfPool: CharArray,
        val cSurfOff: IntArray,
        val cCost: ShortArray,
        val cCat: ByteArray,
        val vCount: Int,
        val vKeyPool: CharArray,
        val vKeyOff: IntArray,
        val vEntryStart: IntArray,
        val veSurfPool: CharArray,
        val veSurfOff: IntArray,
        val veCost: ShortArray,
        val veTag: ByteArray,
        val maxNounLen: Int,
        val maxVerbStemLen: Int
    )

    @Volatile
    private var loaded: DictSnapshot? = null

    @Volatile
    private var loading = false

    private val loadedListeners = CopyOnWriteArrayList<() -> Unit>()

    fun isLoaded(): Boolean = loaded != null

    fun addOnLoadedListener(listener: () -> Unit) {
        if (!loadedListeners.contains(listener)) loadedListeners.add(listener)
        if (loaded != null) listener()
    }

    fun removeOnLoadedListener(listener: () -> Unit) {
        loadedListeners.remove(listener)
    }

    private fun readIntLE(dis: DataInputStream): Int {
        val b0 = dis.readUnsignedByte()
        val b1 = dis.readUnsignedByte()
        val b2 = dis.readUnsignedByte()
        val b3 = dis.readUnsignedByte()
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun buildOffsets(lens: ByteArray, count: Int): IntArray {
        val off = IntArray(count + 1)
        var acc = 0
        for (i in 0 until count) {
            acc += lens[i].toInt() and 0xFF
            off[i + 1] = acc
        }
        return off
    }

    private fun readShortArrayLE(dis: DataInputStream, count: Int): ShortArray {
        val bytes = ByteArray(count * 2)
        dis.readFully(bytes)
        val out = ShortArray(count)
        var p = 0
        for (i in 0 until count) {
            val lo = bytes[p].toInt() and 0xFF
            val hi = bytes[p + 1].toInt() and 0xFF
            out[i] = (lo or (hi shl 8)).toShort()
            p += 2
        }
        return out
    }

    private fun readUtf8CharPool(dis: DataInputStream): CharArray {
        val byteLen = readIntLE(dis)
        val bytes = ByteArray(byteLen)
        dis.readFully(bytes)
        return String(bytes, Charsets.UTF_8).toCharArray()
    }

    fun ensureLoadedAsync(context: Context) {
        if (loaded != null || loading) return
        loading = true
        val appCtx = context.applicationContext
        Thread({
            try {
                appCtx.assets.open("ja_dict.gz").use { raw ->
                    GZIPInputStream(raw, 65536).use { gz ->
                        DataInputStream(BufferedInputStream(gz, 65536)).use { dis ->
                            val magic = ByteArray(4)
                            dis.readFully(magic)
                            if (magic[0] != 'P'.code.toByte() || magic[1] != 'B'.code.toByte() ||
                                magic[2] != 'D'.code.toByte() || magic[3] != '1'.code.toByte()
                            ) {
                                return@Thread
                            }
                            val nCount = readIntLE(dis)
                            val totalCands = readIntLE(dis)
                            val vCount = readIntLE(dis)
                            val totalVEntries = readIntLE(dis)
                            val maxNounLen = dis.readUnsignedByte().coerceIn(1, 14)
                            val maxVerbStemLen = dis.readUnsignedByte().coerceIn(1, 10)

                            val nKeyPool = readUtf8CharPool(dis)
                            val nKeyLens = ByteArray(nCount)
                            dis.readFully(nKeyLens)
                            val nCandCounts = ByteArray(nCount)
                            dis.readFully(nCandCounts)

                            val cSurfPool = readUtf8CharPool(dis)
                            val cSurfLens = ByteArray(totalCands)
                            dis.readFully(cSurfLens)
                            val cCost = readShortArrayLE(dis, totalCands)
                            val cCat = ByteArray(totalCands)
                            dis.readFully(cCat)

                            val vKeyPool = readUtf8CharPool(dis)
                            val vKeyLens = ByteArray(vCount)
                            dis.readFully(vKeyLens)
                            val vEntryCounts = ByteArray(vCount)
                            dis.readFully(vEntryCounts)

                            val veSurfPool = readUtf8CharPool(dis)
                            val veSurfLens = ByteArray(totalVEntries)
                            dis.readFully(veSurfLens)
                            val veCost = readShortArrayLE(dis, totalVEntries)
                            val veTag = ByteArray(totalVEntries)
                            dis.readFully(veTag)

                            loaded = DictSnapshot(
                                nCount = nCount,
                                nKeyPool = nKeyPool,
                                nKeyOff = buildOffsets(nKeyLens, nCount),
                                nCandStart = buildOffsets(nCandCounts, nCount),
                                cSurfPool = cSurfPool,
                                cSurfOff = buildOffsets(cSurfLens, totalCands),
                                cCost = cCost,
                                cCat = cCat,
                                vCount = vCount,
                                vKeyPool = vKeyPool,
                                vKeyOff = buildOffsets(vKeyLens, vCount),
                                vEntryStart = buildOffsets(vEntryCounts, vCount),
                                veSurfPool = veSurfPool,
                                veSurfOff = buildOffsets(veSurfLens, totalVEntries),
                                veCost = veCost,
                                veTag = veTag,
                                maxNounLen = maxNounLen,
                                maxVerbStemLen = maxVerbStemLen
                            )
                        }
                    }
                }
                if (loaded != null) {
                    for (l in loadedListeners) {
                        runCatching { l() }
                    }
                }
            } catch (_: Exception) {
                // Keep curated built-in lexicon if asset fails to load
            } finally {
                loading = false
            }
        }, "panta-dict-loader").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    /** Zero-allocation binary search directly over UTF-16 char pool. */
    private fun findKeyIndex(
        pool: CharArray,
        keyOff: IntArray,
        count: Int,
        query: String,
        qStart: Int,
        qLen: Int
    ): Int {
        var lo = 0
        var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val off = keyOff[mid]
            val kLen = keyOff[mid + 1] - off
            val minLen = if (kLen < qLen) kLen else qLen
            var cmp = 0
            var j = 0
            while (j < minLen) {
                val c1 = pool[off + j]
                val c2 = query[qStart + j]
                if (c1 != c2) {
                    cmp = c1.code - c2.code
                    break
                }
                j++
            }
            if (cmp == 0) cmp = kLen - qLen
            if (cmp < 0) lo = mid + 1
            else if (cmp > 0) hi = mid - 1
            else return mid
        }
        return -1
    }

    private fun hasNoun(snap: DictSnapshot?, word: String): Boolean {
        if (snap == null || word.isEmpty()) return false
        return findKeyIndex(snap.nKeyPool, snap.nKeyOff, snap.nCount, word, 0, word.length) >= 0
    }

    private fun poolSlice(pool: CharArray, offArr: IntArray, idx: Int): String {
        val start = offArr[idx]
        return String(pool, start, offArr[idx + 1] - start)
    }

    private val PARTICLES_1 = setOf("は", "が", "を", "に", "で", "の", "と", "も", "へ", "や", "か", "ね", "よ", "わ", "さ", "な")
    private val PARTICLES_MULTI = setOf(
        "から", "まで", "より", "けど", "けれど", "けれども", "ので", "のに", "でも", "って",
        "には", "では", "とは", "にも", "とも", "への", "での", "との", "のは", "のが", "のを",
        "からは", "までは", "だけ", "ばかり", "ながら", "など", "かも", "かな", "よね", "だよ", "だね",
        "ずつ", "くらい", "ぐらい", "だけど", "なのに", "だから", "だけどね"
    )
    private val VALID_PARTICLE_PAIRS = setOf(
        "には", "では", "とは", "にも", "でも", "とも", "への", "での", "との", "のが", "のは",
        "のを", "のに", "ので", "かも", "かな", "よね", "やか", "かよ", "かね", "だと"
    )
    private val AUXILIARIES = setOf(
        "です", "でした", "でしょう", "ですね", "ですよ", "ですか", "でしたら", "なので",
        "ます", "ました", "ません", "ませんでした", "ましょう", "ますね", "ますよ", "ますか",
        "ない", "なかった", "なくて", "なければ", "じゃない", "ではない", "ではありません",
        "だった", "だろう", "だろうね", "たい", "たかった", "たくない", "て", "で", "た", "だ",
        "ている", "ていた", "ています", "ていました", "ていない", "ていません", "ておく", "てみる",
        "てくる", "てきた", "てきて", "てこない", "てこなかった", "ていく", "ていった", "てください",
        "てる", "てた", "でいる", "でいた", "でます", "でください", "てしまう", "てしまった",
        "してほしい", "してください", "かもしれません", "かもしれない",
        "こと", "もの", "よう", "そう", "らしい", "みたい", "すぎる", "やすい", "にくい", "んだけど", "んです"
    )

    // Curated high-priority overrides (instant at 0 ms before dict finishes loading & fixes known Mozc quirks)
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
        // Everyday nouns & nature words (fixing Mozc homophone/fragment quirks)
        "ちゅう" to listOf("中", "注", "昼", "虫", "宙"),
        "みち" to listOf("道", "未知", "路"),
        "くに" to listOf("国", "邦"),
        "ほん" to listOf("本", "ほん"),
        "てんき" to listOf("天気", "転機", "転記"),
        "あめ" to listOf("雨", "飴"),
        "はれ" to listOf("晴れ"),
        "くもり" to listOf("曇り"),
        "ゆき" to listOf("雪", "行き", "ゆき"),
        "そら" to listOf("空", "そら"),
        "うみ" to listOf("海", "生み", "うみ"),
        "やま" to listOf("山", "やま"),
        "はな" to listOf("花", "鼻", "華"),
        "ほし" to listOf("星", "ほし"),
        "たいよう" to listOf("太陽", "大洋"),
        "とり" to listOf("鳥", "取り", "撮り", "鶏"),
        "あい" to listOf("愛", "合い", "会い"),
        "ことば" to listOf("言葉"),
        "もじ" to listOf("文字"),
        "にゅうりょく" to listOf("入力"),
        "へんかん" to listOf("変換", "返還"),
        "おうとうせい" to listOf("応答性"),
        "かんじ" to listOf("感じ", "漢字", "幹事"),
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
        "ばんごはん" to listOf("晩ごはん", "晩ご飯"),
        "ひるごはん" to listOf("昼ごはん", "昼ご飯"),
        "あさごはん" to listOf("朝ごはん", "朝ご飯"),
        "みず" to listOf("水"),
        "おちゃ" to listOf("お茶"),
        "こーひー" to listOf("コーヒー", "珈琲"),
        "らーめん" to listOf("ラーメン"),
        "かれー" to listOf("カレー"),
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
        "つかれた" to listOf("疲れた", "つかれた"),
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
        "くる" to listOf("来る", "くる"),
        "きた" to listOf("来た", "北"),
        "きて" to listOf("来て"),
        "きます" to listOf("来ます"),
        "きました" to listOf("来ました"),
        "こない" to listOf("こない", "来ない"),
        "こなかった" to listOf("こなかった", "来なかった"),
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
        "で" to listOf(VerbEntry("I", 1000, "出", true)),
        "いれ" to listOf(VerbEntry("I", 1200, "入れ", true)),
        "い" to listOf(VerbEntry("IK", 900, "行", true)),
        "き" to listOf(VerbEntry("k", 1300, "聞", true), VerbEntry("K_KI", 1250, "来", true)),
        "こ" to listOf(VerbEntry("K_KO", 1250, "来", true)),
        "く" to listOf(VerbEntry("K_KU", 1250, "来", true)),
        "かえ" to listOf(VerbEntry("r", 1600, "帰", true), VerbEntry("I", 1900, "変え", true)),
        "はし" to listOf(VerbEntry("r", 1700, "走", true)),
        "の" to listOf(VerbEntry("r", 1600, "乗", true), VerbEntry("m", 1600, "飲", true)),
        "か" to listOf(VerbEntry("u", 1400, "買", true), VerbEntry("k", 1400, "書", true)),
        "よ" to listOf(VerbEntry("m", 1500, "読", true)),
        "あそ" to listOf(VerbEntry("b", 1800, "遊", true)),
        "つか" to listOf(VerbEntry("I", 1600, "疲れ", true), VerbEntry("u", 1500, "使", true)),
        "おいし" to listOf(VerbEntry("A", 1200, "美味し", true)),
        "あたらし" to listOf(VerbEntry("A", 950, "新し", true))
    )

    private val INFLECTIONS: Map<String, List<Inflection>> = buildInflections()
    private val INFLECTIONS_BY_CHAR: Map<String, Map<Char, List<Inflection>>> =
        INFLECTIONS.mapValues { (_, list) ->
            list.groupBy { it.suffix[0] }
        }

    private fun buildInflections(): Map<String, List<Inflection>> {
        fun godan(a: String, i: String, u: String, e: String, o: String, te: String, ta: String): List<Inflection> {
            return listOf(
                u, i + "に", a + "ない", a + "なかった", a + "なく", a + "れる", a + "れた", a + "せる", a + "せた",
                i + "ます", i + "ました", i + "ません", i + "ませんでした", i + "ましょう",
                i + "たい", i + "たかった", i + "たくない", i + "たく", i + "ながら", i + "やすい", i + "にくい",
                e, e + "ば", e + "る", e + "ます", e + "ない", o + "う",
                te, ta,
                te + "いる", te + "いた", te + "います", te + "いました", te + "いない",
                te + "くる", te + "きた", te + "きて", te + "こない", te + "こなかった",
                te + "いく", te + "いった", te + "しまう", te + "しまった",
                te + "てる", te + "てた", te + "ください"
            ).distinct().sortedByDescending { it.length }.map { Inflection(it, it == te) }
        }

        val ichidan = listOf(
            "る", "に", "た", "て", "ない", "なかった", "なく", "ず",
            "ます", "ました", "ません", "ませんでした", "ましょう",
            "たい", "たかった", "たくない", "たく", "よう", "れば", "ろ", "よ",
            "られる", "られた", "られない", "させる", "させた", "させない",
            "ている", "ていた", "ています", "ていました", "ていない",
            "てくる", "てきた", "てきて", "てこない", "てこなかった",
            "ていく", "ていった", "てしまう", "てしまった",
            "てる", "てた", "てください",
            "ながら", "やすい", "にくい", "すぎる", "すぎた"
        ).sortedByDescending { it.length }.map { Inflection(it, it == "て") }

        val adj = listOf(
            "い", "く", "くて", "くない", "くなかった", "くなく", "かった", "ければ", "さ", "そう", "すぎる", "すぎた"
        ).sortedByDescending { it.length }.map { Inflection(it) }

        val kKo = listOf("ない", "なかった", "なく", "られる", "られた", "られない", "させる", "よう", "い")
            .sortedByDescending { it.length }.map { Inflection(it) }
        val kKi = listOf("た", "て", "ます", "ました", "ません", "ませんでした", "ましょう", "たい", "てる", "てた", "てください")
            .sortedByDescending { it.length }.map { Inflection(it, it == "て") }
        val kKu = listOf("る", "れば").sortedByDescending { it.length }.map { Inflection(it) }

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
            "u" to godan("わ", "い", "う", "え", "お", "って", "った"),
            "K_KO" to kKo,
            "K_KI" to kKi,
            "K_KU" to kKu
        )
    }

    // ---------- Candidate Lookup ----------

    fun lookupCandidates(reading: String): List<String> {
        val out = ArrayList<String>(24)
        coreWords[reading]?.forEach { if (it !in out) out.add(it) }
        lookupInflectedCandidates(reading, true, out)
        val snap = loaded
        if (snap != null) {
            val idx = findKeyIndex(snap.nKeyPool, snap.nKeyOff, snap.nCount, reading, 0, reading.length)
            if (idx >= 0) {
                val cs = snap.nCandStart[idx]
                val ce = snap.nCandStart[idx + 1]
                for (ci in cs until ce) {
                    val surf = poolSlice(snap.cSurfPool, snap.cSurfOff, ci)
                    if (surf !in out) out.add(surf)
                }
            }
            lookupInflectedCandidates(reading, false, out)
        }
        return out
    }

    private fun findLowerBound(pool: CharArray, keyOff: IntArray, count: Int, prefix: String): Int {
        val pLen = prefix.length
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val off = keyOff[mid]
            val kLen = keyOff[mid + 1] - off
            val minLen = if (kLen < pLen) kLen else pLen
            var cmp = 0
            var j = 0
            while (j < minLen) {
                val c1 = pool[off + j]
                val c2 = prefix[j]
                if (c1 != c2) {
                    cmp = c1.code - c2.code
                    break
                }
                j++
            }
            if (cmp == 0) cmp = kLen - pLen
            if (cmp < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun hasPrefixAt(pool: CharArray, off: Int, kLen: Int, prefix: String): Boolean {
        val pLen = prefix.length
        if (kLen < pLen) return false
        for (j in 0 until pLen) {
            if (pool[off + j] != prefix[j]) return false
        }
        return true
    }

    /** Fast prefix predictive lookup returning (fullReading, kanjiSurface) pairs ranked by cost & length. */
    fun lookupPrefixCandidates(prefix: String, limit: Int = 20): List<Pair<String, String>> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        val pLen = prefix.length
        val maxKeyLen = pLen + 7

        class Scored(val score: Int, val read: String, val surf: String)
        val scored = ArrayList<Scored>(48)

        // Core everyday words (available instantly at 0 ms)
        for ((r, list) in coreWords) {
            if (r.length > pLen && r.length <= maxKeyLen && r.startsWith(prefix)) {
                val top = list.first()
                if (top != r) {
                    scored.add(Scored(800 + (r.length - pLen) * 180, r, top))
                }
            }
        }

        // Mozc PBD1 binary-search prefix scan (capped at 450 consecutive keys -> <0.2 ms)
        val snap = loaded
        if (snap != null) {
            var idx = findLowerBound(snap.nKeyPool, snap.nKeyOff, snap.nCount, prefix)
            val endIdx = (idx + 450).coerceAtMost(snap.nCount)
            while (idx < endIdx) {
                val off = snap.nKeyOff[idx]
                val kLen = snap.nKeyOff[idx + 1] - off
                if (!hasPrefixAt(snap.nKeyPool, off, kLen, prefix)) break
                if (kLen > pLen && kLen <= maxKeyLen) {
                    val ci = snap.nCandStart[idx]
                    val catCh = snap.cCat[ci].toInt().toChar()
                    val rcost = snap.cCost[ci].toInt()
                    if (rcost <= 6000 && catCh != 'E' && catCh != 'F' && catCh != 'S' && catCh != 'I') {
                        val read = String(snap.nKeyPool, off, kLen)
                        val surf = poolSlice(snap.cSurfPool, snap.cSurfOff, ci)
                        if (surf != read) {
                            scored.add(Scored(rcost + (kLen - pLen) * 200, read, surf))
                        }
                    }
                }
                idx++
            }
        }

        if (scored.isEmpty()) return emptyList()
        scored.sortBy { it.score }
        val out = ArrayList<Pair<String, String>>(limit)
        val seen = HashSet<String>(limit * 2)
        for (item in scored) {
            if (seen.add(item.surf)) {
                out.add(item.read to item.surf)
                if (out.size >= limit) break
            }
        }
        return out
    }

    private fun lookupInflectedCandidates(word: String, useCore: Boolean, out: ArrayList<String>) {
        val wLen = word.length
        if (wLen < 2) return
        val snap = loaded
        if (!useCore && snap == null) return
        val maxStem = if (useCore) 6 else snap!!.maxVerbStemLen
        val upper = (wLen - 1).coerceAtMost(maxStem)
        for (len in upper downTo 1) {
            val restChar = word[len]
            val restLen = wLen - len
            if (useCore) {
                val stem = word.substring(0, len)
                val entries = coreVerbs[stem] ?: continue
                for (e in entries) {
                    val infls = INFLECTIONS_BY_CHAR[e.tag]?.get(restChar) ?: continue
                    if (matchesExactSuffix(infls, word, len, restLen)) {
                        val surface = e.candStem + word.substring(len)
                        if (surface !in out) out.add(surface)
                    }
                }
            } else {
                val vIdx = findKeyIndex(snap!!.vKeyPool, snap.vKeyOff, snap.vCount, word, 0, len)
                if (vIdx < 0) continue
                val es = snap.vEntryStart[vIdx]
                val ee = snap.vEntryStart[vIdx + 1]
                for (ei in es until ee) {
                    val tag = TAGS[snap.veTag[ei].toInt() and 0xFF]
                    val infls = INFLECTIONS_BY_CHAR[tag]?.get(restChar) ?: continue
                    if (matchesExactSuffix(infls, word, len, restLen)) {
                        val cstem = poolSlice(snap.veSurfPool, snap.veSurfOff, ei)
                        val surface = cstem + word.substring(len)
                        if (surface !in out) out.add(surface)
                    }
                }
            }
        }
    }

    private fun matchesExactSuffix(infls: List<Inflection>, word: String, start: Int, len: Int): Boolean {
        for (k in infls.indices) {
            val s = infls[k].suffix
            if (s.length == len && word.regionMatches(start, s, 0, len)) return true
        }
        return false
    }

    // ---------- Cost-Driven Viterbi / DP Segmentation ----------

    fun segment(
        kana: String,
        userWords: Map<String, String>,
        learnedTop: Map<String, String> = emptyMap(),
        canonicalTop: Map<String, String> = emptyMap()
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
            if (userWords.isNotEmpty()) {
                for ((read, word) in userWords) {
                    if (read.isNotEmpty() && read.length <= remain && kana.startsWith(read, i)) {
                        edgesAt[i].add(Edge(i, i + read.length, read, word, Cat.USER, segPen - 1200 - read.length * 360))
                    }
                }
            }
            // 2. Core words, particles, auxiliaries, and Mozc standalone-ranked entries
            val hi = remain.coerceAtMost(maxLen)
            for (len in 1..hi) {
                var sub: String? = null
                fun subStr(): String {
                    val s = sub ?: kana.substring(i, i + len)
                    sub = s
                    return s
                }
                if (coreWords.containsKey(subStr())) {
                    val s = subStr()
                    val list = coreWords[s]!!
                    val top = learnedTop[s] ?: userWords[s] ?: canonicalTop[s.lowercase()] ?: list.first()
                    edgesAt[i].add(Edge(i, i + len, s, top, Cat.CORE, segPen - 200 - len * 300))
                }
                if (len == 1) {
                    val s = subStr()
                    if (s in PARTICLES_1) {
                        edgesAt[i].add(Edge(i, i + 1, s, s, Cat.PARTICLE, segPen + 950))
                    }
                } else {
                    val s = subStr()
                    if (s in PARTICLES_MULTI) {
                        edgesAt[i].add(Edge(i, i + len, s, s, Cat.PARTICLE, segPen + 700 - len * 240))
                    }
                }
                val sAux = subStr()
                if (sAux in AUXILIARIES) {
                    edgesAt[i].add(Edge(i, i + len, sAux, sAux, Cat.AUX, segPen + 50 - len * 280))
                }
                if (snap != null) {
                    val idx = findKeyIndex(snap.nKeyPool, snap.nKeyOff, snap.nCount, kana, i, len)
                    if (idx >= 0) {
                        val ci = snap.nCandStart[idx]
                        val cat = mapCat(snap.cCat[ci].toInt().toChar())
                        val rcost = snap.cCost[ci].toInt()
                        var extra = 0
                        if (len == 1 && cat != Cat.PARTICLE && cat != Cat.AUX) extra += 1900
                        else if (cat == Cat.PROPER) extra += 1200
                        else if (cat == Cat.VERB && len <= 2) extra += 1400
                        else if (cat == Cat.SUFFIX && len == 1) extra += 1600
                        val surf = poolSlice(snap.cSurfPool, snap.cSurfOff, ci)
                        edgesAt[i].add(Edge(i, i + len, sAux, surf, cat, segPen + rcost + extra - len * 240))
                    }
                }
            }

            // 3. Conjugated verbs & adjectives (core + Mozc-derived stems, first-char indexed!)
            val vHi = (remain - 1).coerceAtMost(maxVerbStem)
            if (vHi >= 1) {
                for (stemLen in 1..vHi) {
                    val tailStart = i + stemLen
                    val nextChar = kana[tailStart]
                    val stem = kana.substring(i, tailStart)
                    val cEntries = coreVerbs[stem]
                    if (cEntries != null) {
                        for (e in cEntries) {
                            val infls = INFLECTIONS_BY_CHAR[e.tag]?.get(nextChar) ?: continue
                            for (infl in infls) {
                                val suf = infl.suffix
                                val end = tailStart + suf.length
                                if (end <= n && kana.regionMatches(tailStart, suf, 0, suf.length)) {
                                    val read = kana.substring(i, end)
                                    val surface = e.candStem + suf
                                    val cat = if (e.tag == "A") Cat.ADJ else Cat.VERB
                                    val cost = segPen + e.cost - read.length * 280 - 200
                                    edgesAt[i].add(Edge(i, end, read, surface, cat, cost))
                                    break
                                }
                            }
                        }
                    }
                    if (snap != null) {
                        val vIdx = findKeyIndex(snap.vKeyPool, snap.vKeyOff, snap.vCount, kana, i, stemLen)
                        if (vIdx >= 0) {
                            val es = snap.vEntryStart[vIdx]
                            val ee = snap.vEntryStart[vIdx + 1]
                            for (ei in es until ee) {
                                val tag = TAGS[snap.veTag[ei].toInt() and 0xFF]
                                val infls = INFLECTIONS_BY_CHAR[tag]?.get(nextChar) ?: continue
                                for (infl in infls) {
                                    val suf = infl.suffix
                                    val end = tailStart + suf.length
                                    if (end <= n && kana.regionMatches(tailStart, suf, 0, suf.length)) {
                                        val read = kana.substring(i, end)
                                        val cstem = poolSlice(snap.veSurfPool, snap.veSurfOff, ei)
                                        val cat = if (tag == "A") Cat.ADJ else Cat.VERB
                                        val cost = segPen + snap.veCost[ei].toInt() - read.length * 280
                                        edgesAt[i].add(Edge(i, end, read, cstem + suf, cat, cost))
                                        break
                                    }
                                }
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
            val edges = edgesAt[i]
            val eSize = edges.size
            for (pc in 0 until numCats) {
                val curCost = dp[i][pc]
                if (curCost >= INF) continue
                val pCat = cats[pc]
                for (ei in 0 until eSize) {
                    val edge = edges[ei]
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
            val chosen = when (e.cat) {
                Cat.USER, Cat.PARTICLE, Cat.AUX, Cat.UNKNOWN -> e.surface
                Cat.VERB, Cat.ADJ -> learnedTop[e.reading] ?: e.surface
                else -> learnedTop[e.reading] ?: userWords[e.reading] ?: canonicalTop[e.reading.lowercase()] ?: e.surface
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
                seg.read !in AUXILIARIES && !coreWords.containsKey(seg.read) &&
                !hasNoun(snap, seg.read)
            if (merged.isNotEmpty() && isUnk) {
                val prev = merged.last()
                val prevIsUnk = prev.text == prev.read &&
                    prev.read !in PARTICLES_1 && prev.read !in PARTICLES_MULTI &&
                    prev.read !in AUXILIARIES && !coreWords.containsKey(prev.read) &&
                    !hasNoun(snap, prev.read)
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
                else if (prev == Cat.NOUN || prev == Cat.CORE) bonus -= 400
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
        if (kana.length < 3 || coreWords.containsKey(kana) || hasNoun(loaded, kana)) return null
        val n = kana.length
        for (i in 0 until n) {
            val ch = kana[i]
            DAKUTEN_EQUIV[ch]?.let { alt ->
                val cand = kana.substring(0, i) + alt + kana.substring(i + 1)
                if (coreWords.containsKey(cand)) return cand
            }
            val group = FLICK_GROUPS.firstOrNull { ch in it }
            if (group != null) {
                for (alt in group) {
                    if (alt == ch) continue
                    val cand = kana.substring(0, i) + alt + kana.substring(i + 1)
                    if (coreWords.containsKey(cand)) return cand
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
