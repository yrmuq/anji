# Module Map

- `.github/workflows/dev-draft.yml` — temporary repo-local GitHub Actions workflow that tests, builds, signs (via separated signing job), and updates the single `dev` draft APK release on `dev` pushes until Android CI is centralized in `yrmuq/.github`.
- `dictionaries/manifest.json` — pinned `Helium314/aosp-dictionaries` revision and bundled RU/EN `.dict` upstream paths tracked by `renovate.json` and fetched by Gradle `fetchBundledDictionaries`.
- `app/src/main/java/com/yrmuq/anji/core/errors/` — `AnjiErrorCode` and `AnjiException` aligned with `docs/errors.md`.
- `app/src/main/java/com/yrmuq/anji/core/layout/` — extensible `LanguagePack` contract, `RussianLanguagePack`, `EnglishLanguagePack`, `LanguageRegistry`, and key hitbox `LayoutGeometry`.
- `app/src/main/java/com/yrmuq/anji/core/dict/` — zero-allocation AOSP v2/v202 binary `.dict` reader (`AospBinaryDict`), plain/`.combined` wordlist parser (`TextWordlistDict`), and remote catalog (`DictionaryCatalog`).
- `app/src/main/java/com/yrmuq/anji/core/typing/` — `AdaptiveTouchProfile` (bounded per-key & global offset learning), `SpatialBeamDecoder` (coordinate-aware beam search with substitutions/transpositions/omissions/insertions and bigram context), and `NextWordPredictor`.
- `app/src/main/java/com/yrmuq/anji/core/personal/` — `PersonalDictionary` (anti-typo pending queue, autocorrect-undo promotion, blocklist, personal bigrams, versioned JSON export/import).
- `app/src/main/java/com/yrmuq/anji/core/gesture/` — `BackspaceSwipeController` (character-by-character swipe-left selection and release deletion).
- `app/src/main/java/com/yrmuq/anji/core/plugin/` — `KeyboardPlugin` contract and `DeepSeekPlugin` (OpenAI-compatible chat completions via OkHttp, prompt presets, selection-or-full-text targeting, sensitive-field guard).
- `app/src/main/java/com/yrmuq/anji/data/` — `AnjiPreferences` (versioned settings, personal dictionary, and touch profile persistence) and `DictionaryRepository` (bundled assets + downloaded/imported overrides).
- `app/src/main/java/com/yrmuq/anji/ime/` — `KeyboardCanvasView` (Canvas renderer, dynamic Enter icons, long-press alternates, backspace swipe/hold), `KeySoundEngine` (Akko Lavenders anti-fatigue audio engine), and `AnjiInputMethodService` (IME lifecycle, silent background autocorrect, `+ word` top-bar banner, flush-cursor undo, adjacent-word continuation, DeepSeek preset picker & undo).
- `app/src/main/java/com/yrmuq/anji/ui/` — `SettingsActivity` (5-section vertical navigation: General, Appearance, Sound & Vibration, Dictionaries, Plugins; localized RU/EN Material You settings).
- `app/src/main/assets/sounds/akko_lavenders/` and `THIRD_PARTY_NOTICES.md` — 10 GPL-3.0 Akko Lavenders switch samples sourced from Monkeytype / LeanType with attribution.
