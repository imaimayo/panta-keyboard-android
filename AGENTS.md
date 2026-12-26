# AGENTS.md — Panta Keyboard Android

## Project Architecture
- **Standalone Android IME** (`minSdk = 26`, `targetSdk = 34`, Kotlin + Java, zero heavy external SDKs — only `androidx.core:core-ktx` and `androidx.appcompat`).
- **Offline Japanese Engine**:
  - `JapaneseLexicon.kt` loads `app/src/main/assets/ja_dict.gz` (compiled from Google **Mozc OSS** dictionary, BSD-3-Clause / NAIST IPAdic, via `scripts/build_dict.py`: ~85k cost-ranked readings + ~4.8k verb/adjective stems).
  - Core everyday nouns, demonstratives (`これ/それ/ここ/そこ/いつ/どう/そう/はい`), modern katakana, greetings, and high-frequency verbs/adjectives take priority over raw dictionary ordering (fixing slang/homophone quirks like `ちゅう=厨` or `みち=満ち`).
  - Uses cost-driven Viterbi/DP minimum-cost segmentation (`segPen = 3800`) with category transition penalties so single-char particles (`は/が/を/に/で/の/と/も/へ/や/か`) never shatter unknown words or word starts.
  - Keep `Cat.UNKNOWN` segments in original hiragana during DP backtracking and never emit auto-generated katakana ahead of hiragana (otherwise mid-typed words turn into katakana while typing).
  - Never revert to greedy left-to-right longest-prefix matching or unranked SKK ordering.
- **Gemini AI Integration (`GeminiStore.kt`, `GeminiClient.kt`)**:
  - Default model: `gemini-3.5-flash-lite` (selectable presets + custom model ID).
  - Gemini 3.5+ REST rules: do **NOT** send deprecated `temperature`, `top_p`, `top_k`, or `candidate_count`; use `generationConfig.thinkingConfig.thinkingLevel = "minimal"` for Gemini 3+/4+/Helium models; send API key via `x-goog-api-key` header (never URL query params).
  - Never hardcode or commit API keys; encrypt user-entered keys at rest via Android Keystore AES-GCM in `panta_gemini_secrets`.
  - Always guard against stale in-flight responses via generation counter + input snapshot match.
  - Always skip Gemini, learning, and auto-correction on password/PIN fields (`EditorInfo.inputType`).
- **Input Modes (Gboard-standard button positions & proportions)**:
  - `KANA_12` (Voronoi 12-key `FitBoardView`, default shape `標準` / `sample0`), `EN_12` (Voronoi 12-key English alphabet flick reusing user's calibrated key positions & flick angles, `FitShape.EN_ROWS`), `ROMAJI` / `EN` (Gboard 10-unit QWERTY: centered 9-key home row, Shift/BS `1.5`, bottom `?123 | , | lang | Space | . | Enter`), `NUM` (Gboard JP 5×4 12-key numpad `0.9/1.2/1.2/1.2/0.9`), `SYM_QWERTY` (Gboard QWERTY `?123` numbers+symbols), `EMOJI` (symbols).
  - `FitBoardView` key `15` (`あa1` / `a1あ`) cycles `KANA_12` → `EN_12` → `NUM` (`1あa` returns to `KANA_12`).
  - Alphabet input defaults to `EN_12` (12-key English flick) for email/URL/password fields (`onStartInputView`) and the `ROMAJI` language switch key; `EN` (QWERTY) remains accessible via `ABC`.
  - In `stripCard`, keep `shrinkBtn` (`<`), `extendBtn` (`>`), `splitBtn`, and `aiBtn` in fixed slots while composing (`View.INVISIBLE` / `alpha = 0.28f` when unavailable — never `View.GONE` per segment).
  - `EN_12` key `9` (`a/A`) toggles the last character's case while composing (or Shift when empty), and flick UP toggles Shift/Caps anytime.
- **Continuous On-Device Learning (`HabitLearner.kt`)**:
  - Stores clamped additive offsets (`dx/dy` ±10 units, `da` ±22°) in `panta_habits` without mutating the user's saved `FitLayouts` shape.
  - Uses residual EMA updates and confirm-gating (a staged touch is confirmed only when typing continues or commits; Backspace/Undo/Cancel discards it).
  - Records accepted Gemini/offline typo fixes for 0 ms offline reuse, suppresses rules when the user taps `戻す`, and records frequent segment-reading bigrams for personalized ghost suggestions.
  - Always disabled on password/PIN fields and calibration sessions (`FitBridge.host() != null`); disk writes are batched.
- **UI & Icons**:
  - No emojis in UI chrome (`LucideIcon.java` 24x24 2px monoline icons, round cap/join, `2..22` safe zone).
  - Follow Material 3 Expressive components in `M3Views.java` and `Palette.java`.

## Dictionary Notes
- Recompile `app/src/main/assets/ja_dict.gz` with `python3 scripts/build_dict.py`.
- Keep SKK `u` verb candidates ahead of `w` candidates (e.g., `かu=買` before `かw=変/代`).
- Always check for duplicate keys in Kotlin `coreWords`/`coreVerbs` maps.
