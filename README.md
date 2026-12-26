# Panta Keyboard (Android ネイティブ IME)

[nanbeimerco/Panta-Morphe](https://github.com/nanbeimerco/Panta-Morphe) の中核機能とデザイン（Material 3 Expressive UI・Lucide アイコン・液体ガラス・公式アプリアイコン）を単独 Android `InputMethodService` として移植した日本語・英語キーボードです。

## 主な機能（v3.4.0）

- **Google 標準キーボード（Gboard）準拠のボタン配置**
  - **12キー（かな / 英フリ）**: 初期形状を「標準」（ストレート格子）に設定し、左右列（`元に戻す / ◀ / 記号 / あa1` と `⌫ / ▶ / 変換・空白 / 改行`）および比率を Gboard 準拠で統一（`⌫` はモノラインアイコン）
  - **QWERTY（`ABC` / `ロマ字`）**: 2段目中央寄せ9キー（`a..l`）、`Shift`/`⌫` 幅 `1.5`、下段 `?123 | , | 言語 | Space | . | 改行` の標準10ユニット配列
  - **数字・記号**: 12キーからは Gboard 日本語準拠の `5×4` テンキー、QWERTY の `?123` からは10列の数字・記号配列を表示
- **使っている間の自動学習（オンデバイス・`HabitLearner`）**
  - 普段の入力で確定された 12キーの押し位置・フリック角度癖を少しずつ微調整（`Backspace` / `元に戻す` したミス入力は自動除外。手動計測した元の形は壊さず上乗せ）
  - Gemini や自動補正で採用した打ち間違いパターンを記憶し、次回は通信なし 0 ms で即補正。`戻す` を押した補正は抑止して繰り返しません
  - よく続けて打つ文節をゴースト補完で優先表示。設定画面の「学習の進み具合」で確認・一括リセット可能（パスワード欄は常に除外）
- **Gemini AI 打ち間違い訂正・文脈変換（オプトイン）**
  - `gemini-3.5-flash-lite`（デフォルト / `gemini-3.6-flash`・カスタムモデル ID 対応）の REST API と構造化 JSON 出力で、**12キーのフリック誤り・QWERTY ローマ字・英単語の打ち間違い訂正**と、文脈に応じた**自然な文節分割・漢字変換**を実行
  - API キーは **Android Keystore（AES-GCM）** で端末内に暗号化保存（`接続テスト` ボタン付き）。キー未設定・オフ時は外部通信なしで動作
  - **パスワード / PIN 欄は自動検知して AI 送信・学習・自動補正から除外**
  - 変換バー右の **AI ボタン（星アイコン）** で即時実行、または入力が一息ついたタイミングで自動実行（ワンタップ `戻す` で元の入力を即復元）
- **英語アルファベット入力（12キー フリック `英フリ` ＋ QWERTY `ABC`）**
  - `かな` / `英フリ` / `ABC` / `ロマ字` を上段モードタブからワンタップ切替
  - **`英フリ`（12キー英語フリック）**: 自分の指に合わせた Voronoi キー配置・フリック角度癖をそのまま英語入力（`@#/&_` / `abc` / `def` / `ghi` / `jkl` / `mno` / `pqrs` / `tuv` / `wxyz` / `a/A` / `'-:"_` / `.,?!…`）でも使用可能
  - `a/A` キーは入力中タップで直前文字の大小切替、空欄タップまたは上フリックで `Shift` / `Caps Lock` 切替
  - 12キーの `あa1` / `a1あ` キーは `かな` → `英フリ` → `数字` の順に切替。メール・URL・パスワード欄では自動で `ABC`（QWERTY）モードへ切替
  - `iphone` → `iPhone`、`github` → `GitHub` などの固有名詞表記補正と英単語タイポ補正に対応
- **高精度オフライン文節分割・漢字変換（Viterbi DP + SKK-JISYO.ML）**
  - `SKK-JISYO.ML`（約 4.5 万語：名詞・複合語・カタカナ語・活用語幹、`assets/ja_dict.gz` 約 415 KB）を同梱
  - 従来の貪欲最長一致を **Viterbi / DP 最小コスト文節分割 + 五段・一段・形容詞の活用展開** に刷新し、助詞の1文字で単語が途中でちぎれる問題を解消
  - 入力中の未確定語・未知語はひらがなを維持し、カタカナは変換候補として選択可能
  - 選択中文節の **1文字境界調整ボタン（`<` / `>`）**、分割ボタン、区切り線タップ結合に対応
- **12キーの形を指に合わせる（Voronoi セル）**
  - 59回タップ＆フリック計測 / 12回タップ計測 / ドラッグ微調整・衝突回避・傾き/大きさスライダー・60手 Undo
- **液体ガラス（Liquid Glass）**
  - 公式壁紙5種＋画像追加、Android 13+ AGSL 屈折シェーダー
- **Material 3 Expressive UI & Lucide アイコン**
  - 絵文字ゼロのモノライン Lucide アイコン、動的カラー、グループ行アニメーション

## セットアップ手順
1. [Releases](https://github.com/imaimayo/panta-keyboard-android/releases/latest) から最新の APK をインストール
2. **Panta Keyboard** アプリを開き、画面上部の手順をタップ：
   - **「1. キーボードを有効にする」** → `Panta Keyboard（日本語）` をオン
   - **「2. デフォルトキーボードに切り替える」** → `Panta Keyboard（日本語）` を選択
3. （任意）**「Gemini AI」** セクションで Google AI Studio の API キーを入力し、**「接続テスト」** を実行すると、Gemini による打ち間違い訂正・文脈変換が有効になります。
4. **「12キーの形」** → **「自分の指で測る（59回）」** を開いて、あなたの指のクセを学習させてください。

## 辞書再生成（開発者向け）
```bash
python3 scripts/build_dict.py
```

## クレジット・ライセンス
- 本プロジェクトは [nanbeimerco/Panta-Morphe](https://github.com/nanbeimerco/Panta-Morphe)（GPL-3.0）の `FitShape`・`FitLayouts`・`FitActivity`・`FitKeyboard`・`Glass`・`LucideIcon`・`Edge`・壁紙・アイコン資産を参考に移植しています。
- 同梱辞書 `app/src/main/assets/ja_dict.gz` は [skk-dev/dict](https://github.com/skk-dev/dict) の `SKK-JISYO.ML`（GPL-2.0）からコンパイルしています。
- Lucide Icons（ISC License）/ Liquid Glass shader reference（MIT License）。
