# Third-Party Notices

Anji is licensed under the GNU General Public License v3.0 (`LICENSE`).
It incorporates or adapts the following open-source components under compatible licenses:

## Akko Lavenders Keypress Audio Pack
- **Upstream:** [LeanBitLab/LeanType-SoundPacks](https://github.com/LeanBitLab/LeanType-SoundPacks) (sourced from [monkeytypegame/monkeytype](https://github.com/monkeytypegame/monkeytype))
- **License:** GNU General Public License v3.0 (GPL-3.0)
- **Usage:** 10 recorded mechanical switch audio samples (`app/src/main/assets/sounds/akko_lavenders/keypress_default_1.ogg` through `keypress_default_10.ogg`).

## Anti-Fatigue Keypress Audio Playback Design
- **Reference:** [LeanBitLab/LeanType](https://github.com/LeanBitLab/LeanType) (`CustomSoundManager.kt`)
- **License:** GNU General Public License v3.0 (GPL-3.0)
- **Usage:** Playback approach combining randomized multi-sample selection, subtle pitch randomization, typing-speed velocity modulation, and spatial stereo panning.

## Bundled Offline Dictionaries
- **Upstream:** [Helium314/aosp-dictionaries](https://codeberg.org/Helium314/aosp-dictionaries)
- **License:** CC BY 4.0 (source lists for `main_ru__experimental.dict` and `main_en_us__experimental.dict`, fetched at build time from the pinned commit in `dictionaries/manifest.json`).

## Russian usage labels

The [Russian Wiktionary contributors](https://ru.wiktionary.org/) provide the source entries. Each entry's history lists its authors. [Kaikki](https://kaikki.org/ruwiktionary/rawdata.html) extracts the data with Wiktextract. Anji filters the Russian meanings and inflections, removes stress marks and excludes spellings with modern uses. The [resulting list](app/src/main/resources/ru-archaic.txt.gz) is distributed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). Its first line records the extraction date and SHA-256 of the source dump.

## Offline emoji panel
- [JEmoji and JEmoji Languages](https://github.com/felldo/JEmoji) provide the catalog and localized search data under [Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0).
- [AndroidX Emoji2](https://github.com/androidx/androidx/tree/androidx-main/emoji2) renders emoji under [Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0).
- [Noto Color Emoji](https://github.com/googlefonts/noto-emoji), copyright 2022 Google Inc., is bundled under the SIL Open Font License 1.1. The APK includes `LICENSE_OFL` and `LICENSE_UNICODE`.
