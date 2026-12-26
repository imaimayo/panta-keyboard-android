# AGENTS.md — Panta Keyboard Android

## Project Architecture
- **Standalone Android IME** (`minSdk = 26`, `targetSdk = 34`, Kotlin + Java, zero heavy external SDKs — only `androidx.core:core-ktx` and `androidx.appcompat`).
- **Offline Japanese Engine**:
  - `JapaneseLexicon.kt` loads `app/src/main/assets/ja_dict.gz` (compiled from `SKK-JISYO.ML`, GPL-2.0, via `scripts/build_dict.py`).
  - Core everyday nouns, modern katakana, greetings, and high-frequency verbs/adjectives take priority over raw SKK ordering.
  - Uses Viterbi/DP minimum-cost segmentation with category transition penalties so single-char particles (`は/が/を/に/で/の/と/も/へ/や/か`) never shatter unknown words or word starts.
  - Never revert to greedy left-to-right longest-prefix matching.
- **Gemini AI Integration (`GeminiStore.kt`, `GeminiClient.kt`)**:
  - Default model: `gemini-3.5-flash-lite` (selectable presets + custom model ID).
  - Gemini 3.5+ REST rules: do **NOT** send deprecated `temperature`, `top_p`, `top_k`, or `candidate_count`; use `generationConfig.thinkingConfig.thinkingLevel = "minimal"` for Gemini 3+/4+/Helium models; send API key via `x-goog-api-key` header (never URL query params).
  - Never hardcode or commit API keys; encrypt user-entered keys at rest via Android Keystore AES-GCM in `panta_gemini_secrets`.
  - Always guard against stale in-flight responses via generation counter + input snapshot match.
  - Always skip Gemini, learning, and auto-correction on password/PIN fields (`EditorInfo.inputType`).
- **Input Modes**:
  - `KANA_12` (Voronoi 12-key `FitBoardView`), `ROMAJI` (QWERTY romaji-to-kana), `EN` (direct English alphabet with Shift/double-tap Caps Lock), `NUM` (numbers + URL/email symbols), `EMOJI` (symbols).
  - `FitBoardView` key `15` (`あa1`) switches directly to `EN` (`ABC`) so users can immediately type lowercase/uppercase English letters.
- **UI & Icons**:
  - No emojis in UI chrome (`LucideIcon.java` 24x24 2px monoline icons, round cap/join, `2..22` safe zone).
  - Follow Material 3 Expressive components in `M3Views.java` and `Palette.java`.

## Dictionary Notes
- Recompile `app/src/main/assets/ja_dict.gz` with `python3 scripts/build_dict.py`.
- Keep SKK `u` verb candidates ahead of `w` candidates (e.g., `かu=買` before `かw=変/代`).
- Always check for duplicate keys in Kotlin `coreWords`/`coreVerbs` maps.
