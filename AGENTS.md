# AGENTS.md — Panta Keyboard Android

## Project Architecture
- **Standalone Android IME** (`minSdk = 26`, `targetSdk = 34`, Kotlin + Java, zero heavy external SDKs — only `androidx.core:core-ktx` and `androidx.appcompat`).
- **Offline Japanese Engine**:
  - `JapaneseLexicon.kt` loads `app/src/main/assets/ja_dict.gz` (`PBD1` flat little-endian binary format compiled from Google **Mozc OSS** dictionary, BSD-3-Clause / NAIST IPAdic, via `scripts/build_dict.py`: ~209.6k standalone-ranked readings, ~282.4k candidates, up to 20 homophones/reading, ~4.7k verb/adjective stems) into primitive arrays + UTF-16 `CharArray` pools with zero-allocation binary search, prefix predictive lookup (`lookupPrefixCandidates`), and an `onLoaded` callback (so `PantaInputMethodService` immediately re-segments once loaded).
  - `scripts/build_dict.py` strips un-standalone Mozc conjugation fragments (`未然形`/`ガル接続`/`文語`/`仮定形` etc.), ranks `名詞,一般` ahead of `非自立`/`固有名詞(人名/組織/地域)`/`連用形`/`感動詞`/`接尾`, and mildly favors kanji/katakana over raw hiragana so everyday nouns (`太陽`/`空`/`海`/`山`/`花`/`星`/`雪`/`写真`/`カレー`/`晩ごはん` etc.) surface first.
  - Core everyday nouns, demonstratives (`これ/それ/ここ/そこ/いつ/どう/そう/はい`), modern katakana, greetings, and irregular/high-frequency verbs (`くる`/`する`/`でる`) take priority over raw dictionary ordering.
  - Uses cost-driven Viterbi/DP minimum-cost segmentation (`segPen = 3800`) with first-character-indexed inflections and category transition penalties so single-char particles (`は/が/を/に/で/の/と/も/へ/や/か`) never shatter unknown words or word starts. Never call `lookupCandidates()` inside the DP loop.
  - Keep `Cat.UNKNOWN` segments in original hiragana during DP backtracking and never emit auto-generated katakana ahead of hiragana (otherwise mid-typed words turn into katakana while typing).
  - Never revert to greedy left-to-right longest-prefix matching, unranked SKK ordering, or text-parsed `HashMap` dict loading.
- **Gemini AI Integration (`GeminiStore.kt`, `GeminiClient.kt`)**:
  - Default model: `gemini-3.5-flash-lite` (selectable presets: `gemini-3.5-flash-lite`, `gemini-flash-lite-latest`, `gemini-3.6-flash`, plus custom model ID).
  - Gemini 3.5+ REST rules: do **NOT** send deprecated `temperature`, `top_p`, `top_k`, or `candidate_count`; use `generationConfig.thinkingConfig.thinkingLevel = "minimal"` for Gemini 3+/4+/Helium models; send API key via `x-goog-api-key` header (never URL query params).
  - Keep Gemini prompts and JSON schemas compact (`{c, s:[{r,t}]}` without `alts` — local `PBD1` supplies homophones), leave 2xx streams drained without `conn.disconnect()` for HTTP keep-alive socket reuse, and use `350 ms` auto-convert debounce.
  - Never hardcode or commit API keys; encrypt user-entered keys at rest via Android Keystore AES-GCM in `panta_gemini_secrets`.
  - Always guard against stale in-flight responses via generation counter + input snapshot match.
  - Always skip Gemini, learning, and auto-correction on password/PIN fields (`EditorInfo.inputType`).
- **Input Modes (Gboard-standard button positions & proportions)**:
  - `KANA_12` (Voronoi 12-key `FitBoardView`, default shape `標準` / `sample0`), `EN_12` (Voronoi 12-key English alphabet flick reusing user's calibrated key positions & flick angles, `FitShape.EN_ROWS`), `ROMAJI` / `EN` (Gboard 10-unit QWERTY: centered 9-key home row, Shift/BS `1.5`, bottom `?123 | , | lang | Space | . | Enter`), `NUM` (Gboard JP 5×4 12-key numpad `0.9/1.2/1.2/1.2/0.9`), `SYM_QWERTY` (Gboard QWERTY `?123` numbers+symbols), `EMOJI` (symbols).
  - `FitBoardView` key `15` (`あa1` / `a1あ`) cycles `KANA_12` → `EN_12` → `NUM` (`1あa` returns to `KANA_12`).
  - `FitBoardView` key `9` (`FitShape.SMALL`) in kana mode MUST route tap (`-100` cycle), left (`-103` dakuten), up (`-104` small kana), right (`-105` handakuten), and ignore down — never fall through to `FitShape.ROWS[9]` literals (`小`/`゛`/`゜`/`　`).
  - Alphabet input defaults to `EN_12` (12-key English flick) for email/URL/password fields (`onStartInputView`) and the `ROMAJI` language switch key; `EN` (QWERTY) remains accessible via `ABC`.
  - In `stripCard`, keep `shrinkBtn` (`<`), `extendBtn` (`>`), `splitBtn`, and `aiBtn` in fixed slots while composing (`View.INVISIBLE` / `alpha = 0.28f` when unavailable — never `View.GONE` per segment).
  - When composing without an explicit segment selection, default candidate display to the **front** segment (`segments[0]`, subtly tinted in `bunsetsuRow`), and tapping a candidate chip for index `0` commits that segment immediately and advances to the next segment (`commitFrontSegment`). Use `expandCandBtn` (`CHEVRON_DOWN`/`CHEVRON_UP`) on `candidateBar` to toggle the multi-row `candDrawer` grid over `boardHost`.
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
