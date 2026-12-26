# Panta Keyboard (Android ネイティブ IME)

[nanbeimerco/Panta-Morphe](https://github.com/nanbeimerco/Panta-Morphe) の中核機能とデザイン（Material 3 Expressive UI・Lucide アイコン・液体ガラス・公式アプリアイコン）を単独 Android `InputMethodService` として移植した日本語・英語キーボードです。

## 主な機能（v3.5.4）

- **Google Mozc OSS バイナリ辞書（`PBD1`）+ コスト駆動 Viterbi DP（高速応答・高精度変換）**
  - 実運用の単語コスト値を持つ **Google Mozc OSS 辞書**（BSD-3-Clause / IPAdic・約 **12.7万読み / 17.2万候補**＋活用語幹 **4,670件**、`assets/ja_dict.gz` 約 1.6 MB）をフラット配列バイナリ形式（`PBD1`）で同梱
  - 品詞・活用形フィルタと単体ランキング最適化により、`太陽`/`空`/`海`/`山`/`花`/`星`/`雪`/`写真`/`カレー`/`晩ごはん`/`これ`/`それ`/`とても`/`かわいい` などの日常語が最初から自然な漢字順で変換されます
  - ゼロアロケーション二分探索＋先頭文字インデックス付き活用検索により、辞書ロードと毎打鍵の変換応答性を大幅に高速化（12キー `゛゜小` フリック時も文字 `小`/`゛`/`゜` を誤挿入せず濁点・小文字・半濁点へ正確に変換）
  - 入力直後から**先頭（前）の文節**の変換候補を自動表示し、候補をタップすると1文節ずつ確定して次の文節へ自動で進みます（設定から「文節を選ぶまで隠す」へ切替可能）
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
  - 12キーの `あa1` / `a1あ` キーは `かな` → `英フリ` → `数字` の順に切替。メール・URL・パスワード欄およびローマ字画面の言語キーもデフォルトで **`英フリ`（12キー英語フリック）** に切り替わります（QWERTY が必要な場合は上段タブの `ABC` から切替）
  - 入力確定前バーの文節調整矢印（`<` / `>` / 分割ボタン）は入力中ずっと固定位置に配置され、文節を切り替えてもボタンがズレません
  - `iphone` → `iPhone`、`github` → `GitHub` などの固有名詞表記補正と英単語タイポ補正に対応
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
- 同梱辞書 `app/src/main/assets/ja_dict.gz` は [google/mozc](https://github.com/google/mozc) のオープンソース辞書（BSD-3-Clause、Copyright Google Inc.）および NAIST `IPAdic`（Copyright 2000-2003 Nara Institute of Science and Technology）からコンパイルしています。
- Lucide Icons（ISC License）/ Liquid Glass shader reference（MIT License）。
