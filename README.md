# Panta Keyboard (Android ネイティブ IME)

[nanbeimerco/Panta-Morphe](https://github.com/nanbeimerco/Panta-Morphe) の中核機能とデザイン（Material 3 Expressive UI・Lucide アイコン・液体ガラス・公式アプリアイコン）を単独 Android `InputMethodService` として移植した完全オフライン（`INTERNET` 権限なし）日本語キーボードです。

## 実装済み機能（v3.0.0）
- **12キーの形を指に合わせる（メイン機能）**
  - `FitShape.java` 準拠の **Voronoi セル成長アルゴリズム** による有機的なキー形状（傾き・角丸・隙間・ピル型端キー）
  - **自分の指で測る（59回）**: タップとフリックを実際のキーボード上で計測し、各キーの位置・傾き・**フリック4方向の向き癖（`k.a[0..3]`）** を個別に学習
  - **タップだけで測る（12回）**: 行の並びから傾きを自動推定
  - 計測中の M3 Expressive バブルガイド、エラー時の揺れ＆触覚フィードバック、12キー進捗バー、点線グリッド切替、文字表示切替、曲線フリック矢印、完了時のクッキー型バッジ＆Voronoi 成長アニメーション、試し書き欄
  - **ドラッグで微調整**: 周囲のキーが自動でよけて潰れない衝突回避アルゴリズム（`FitShape.settle()`）と滑らかな追従アニメーション、キー別の **傾き（-45°〜+45°）**・**大きさ（40%〜220%）** スライダー、60手 Undo、見本から編集時の自動コピー保存
  - 見本5種（標準 / 右手の親指 / 左手の親指 / 両手の親指 / 斜め）＋自分の形の2分割ラジオ行
- **液体ガラス（Liquid Glass）**
  - Panta-Morphe 同梱の壁紙5種（柑橘・青海波・夜の街・花・夕焼け）＋端末からの「画像を追加」
  - Android 13+ では **AGSL 屈折シェーダー**（色のにじみ・縁の光・押したときの光）で各 Voronoi キーまでリアルタイム屈折描画
  - ガラスの種類（クリア / ハイブリッド / すりガラス）、文字色（自動 / 黒 / 白）、アクセントカラー、詳細スライダー調整
- **Material 3 Expressive UI & Lucide アイコン**
  - ダイナミックカラー（`Palette`）、スクロール連動大タイトル、押下で角丸が変わるグループ行＆ピルボタン、エッジトゥエッジ表示
  - `LucideIcon` ベクター描画、`panta_ic_adaptive` アプリアイコン
- **文節編集バー＆ライブ変換**
  - 分離型角丸バー、区切り線タップで結合、分割ボタン、ゴースト補完（タップで確定・長押しで最大4件一覧）
  - 文節選択で右ボタンが `CHECK` → `BOOK_PLUS` に変化し、その場で単語・読みを登録（末尾の助詞を自動除外）
  - 変換候補の学習履歴を端末内に保存（次回から優先表示）
- **入力モード切替**: `12キー` / `QWERTY ローマ字（促音・撥音・拗音・打ち間違い自動補正・固有名詞大文字化）` / `数字` / `記号（☺記）`

> **注記**: Mozkey / Zenz / Sumire のネイティブ推論ライブラリ（`libmozkey.so` / `zenz.gguf` / `libsumire.so`）は Gboard 本体の内部クラス（`MozcJni`）に結合して動作する設計のため、本単独 IME では端末内の変換辞書・学習履歴・ローマ字補正エンジンで動作しています。

## デフォルトキーボード設定手順
1. [Releases](https://github.com/imaimayo/panta-keyboard-android/releases/latest) から最新の APK をインストール
2. **Panta Keyboard** アプリを開き、画面上部の手順をタップ：
   - **「1. キーボードを有効にする」** → `Panta Keyboard（日本語）` をオン
   - **「2. デフォルトキーボードに切り替える」** → `Panta Keyboard（日本語）` を選択
3. **「12キーの形」** → **「自分の指で測る（59回）」** を開いて、あなたの指のクセを学習させてください。

## クレジット・ライセンス
- 本プロジェクトは [nanbeimerco/Panta-Morphe](https://github.com/nanbeimerco/Panta-Morphe)（GPL-3.0）の `FitShape`・`FitLayouts`・`FitActivity`・`FitKeyboard`・`Glass`・`LucideIcon`・`Edge`・壁紙・アイコン資産を参考に移植しています。
- Lucide Icons（ISC License）/ Liquid Glass shader reference（MIT License）。
