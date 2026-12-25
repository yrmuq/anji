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
- **Usage:** Playback approach combining randomized multi-sample selection, subtle pitch randomization, typing-speed velocity modulation, spatial stereo panning, and Bluetooth/headphone muting.

## Bundled Offline Dictionaries
- **Upstream:** [Helium314/aosp-dictionaries](https://codeberg.org/Helium314/aosp-dictionaries)
- **License:** CC BY 4.0 (source lists for `main_ru__experimental.dict` and `main_en_us__experimental.dict`, fetched at build time from the pinned commit in `dictionaries/manifest.json`).
