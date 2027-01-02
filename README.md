<div align="center">

<img src="assets/logo.webp" alt="Anji" width="160">

# anji [暗字]

![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue)](LICENSE)

</div>

---

> [!NOTE]
> Anji is in active development. Some features may change. To discard learned touch offsets, choose **Typing → Reset adaptation**. This leaves your personal dictionary intact.

---

Anji is a Russian and English keyboard for Android. It uses the Android input method framework and a custom Kotlin keyboard view to correct near misses using the location of each tap. Typing, autocorrection and your personal dictionary work offline.

<table align="center"><tr><td align="center"><img src="assets/screenshot-dark.webp" alt="Dark Theme"><br>Dark Theme</td><td align="center"><img src="assets/screenshot-light.webp" alt="Light Theme"><br>Light Theme</td></tr></table>

---

## Features

- Each layout has its own bundled dictionary. You can save personal words up to 48 characters long. Corrections use nearby keys, word frequency and preceding text.
- Russian autocorrection can replace an archaic word with a common spelling one key away, such as `посему` → `почему`. Save an archaic spelling in My Dictionary to keep it.
- Saved words use the same typo correction as common words. Their weight grows with use. Anji also learns where you tap. Fields marked private by the app disable learning and recent emoji tracking.
- Word replacements expand a single shortcut on Space. Autocorrection skips address fields, recognizable addresses, short all-caps abbreviations and words longer than 48 characters.
- Light, dark and system themes support optional Material You colors. Sound and vibration have separate controls.
- The optional DeepSeek plugin sends the selection to your configured server when you run a prompt. **With no selection it sends the entire field.** It is unavailable in password fields and other fields Anji identifies as sensitive. Anji needs a complete, readable field of up to 65,536 characters both before and after the edit. The server must confirm a complete answer. If you edit the field while waiting, place the cursor where you want the answer and tap **Insert result**. Switching fields discards the pending result.
- Settings checks GitHub for newer public releases. A gray dash means the check is pending or unavailable.

---

<details>
<summary><h2>Controls &amp; Shortcuts</h2></summary>

| Input | Action |
|---|---|
| Tap the globe | Switch layout and dictionary. |
| Hold the globe | Open the emoji panel. Tap a category or swipe across the grid. Tap `ABC` or `АБВ` to return. |
| Tap the magnifying glass | Search emoji in English or Russian. Tap a result to insert it or press Enter to see all matches. |
| Press Backspace after an emoji | Delete the whole emoji, including joined characters, flags and skin tones. |
| Hold a letter and slide | Choose an alternate character. |
| Tap `+ word` after a short pause | Save an unfamiliar word. |
| Swipe left from Backspace | Select characters one by one. Release to delete. |
| Press Backspace after a correction | Remove the trailing separator first, then press again to restore the typed word. |
| Type a replacement trigger and press Space | Insert the configured text with no trailing space. Backspace immediately restores the trigger. |
| Tap the chevron | Access settings, configured prompts, Select All and Copy. |
| Tap the clipboard | Paste from the system clipboard. |

The first emoji tab keeps your 30 most recent choices on this device. When it is empty, the panel opens on Smileys. Password fields and apps that disable personalized learning leave the list unchanged. Search text stays inside the panel.

Configure replacements under **Typing → Word replacements**. A trigger must stand alone with no text selected. Matching ignores case and runs before autocorrection. Explicit shortcuts also work in email and web address fields. To use a duplicate or multi-word shortcut from an older backup, edit it into a unique single token.

Under **Plugins**, enter your server, API key and model, then add a prompt preset. A single preset runs immediately. With several presets, you choose one each time.

On Android 17 or later, use **Local network** below **Prompt presets** to connect to a local server. Tap the switch to request access. To revoke access, tap the switch again and change the permission in Android settings. If Android stops showing the permission prompt, the switch opens those settings directly. Public servers still work without this permission.

</details>

---

## Installation & Usage

### Release Scheme

Stable releases are requested manually. After the first release, eligible dependency and security fixes can ship on Fridays at 17:00 UTC. Development builds are kept in a private draft.

### Android APK

1. On Android 8.0 or later, download the APK from the [latest stable release](https://github.com/yrmuq/anji/releases/latest) or [all releases](https://github.com/yrmuq/anji/releases).
2. Open the APK and install it. If prompted, allow your browser or file manager to install apps from this source.
3. Open Anji, tap **Connect** and enable Anji Keyboard in Android settings. Select it from the system keyboard picker.

Install updates over the existing app to preserve settings and saved words. **Anji** and **Anji dev** install side by side and keep separate data. The development keyboard appears as **Anji Keyboard dev**.

### Transferring data

Under **Data → Export**, select word replacements, your personal dictionary, plugin settings, app settings, touch adaptation, learned word pairs or recent emoji. Save the selected sections in one JSON file (up to 8 MiB). **Plugin settings include the DeepSeek API key in plain text.** Keep the file private or deselect that section.

**Learned word pairs** can include text you typed without adding it to your dictionary. The option starts unchecked when exporting. Clear these pairs in **My Dictionary** without deleting your saved words. When importing older Data backups, Anji separates word pairs from the dictionary so you can leave them out. Each language keeps up to 2,048 starting words with up to 24 continuations each. Anji shows how many pairs exceed the limits before you import them.

Personal words from older backups stay in the list even when they exceed the correction limits. Anji uses up to 160,000 letters across both languages for personal corrections. At this limit, remove some entries before adding new ones.

In the destination app, choose **Data → Import** and open the file. Anji lists the available sections and flags any it cannot read. Each selected section replaces its existing data, even when the imported list is empty. Unselected sections stay unchanged. If an import is interrupted, Anji restores the previous data on restart. Both apps need the **Data** section to exchange backups. Dictionary-only files from the original **My Dictionary** screen are unsupported.

---

## License & Attribution

Anji is distributed under [GPL-3.0](LICENSE). See [third-party notices](THIRD_PARTY_NOTICES.md) for sources and licensing details.

| Component | Upstream | License | Integration Details |
|---|---|---|---|
| AOSP dictionaries | [Helium314/aosp-dictionaries](https://codeberg.org/Helium314/aosp-dictionaries) | `CC-BY-4.0` | Russian and US English word lists bundled with the APK. |
| Russian usage labels | [Russian Wiktionary contributors](https://ru.wiktionary.org/) via [Kaikki](https://kaikki.org/ruwiktionary/rawdata.html) | `CC-BY-SA-4.0` | Offline list of archaic Russian spellings and inflections. |
| Akko Lavenders | [LeanBitLab/LeanType-SoundPacks](https://github.com/LeanBitLab/LeanType-SoundPacks) via [monkeytypegame/monkeytype](https://github.com/monkeytypegame/monkeytype) | `GPL-3.0` | Ten keypress recordings. |
| Sound playback | [LeanBitLab/LeanType](https://github.com/LeanBitLab/LeanType) | `GPL-3.0` | Adapted variation of sample, pitch, volume and stereo position. |
| JEmoji | [felldo/JEmoji](https://github.com/felldo/JEmoji) | `Apache-2.0` | Emoji catalog and Russian and English search data. |
| AndroidX Emoji2 | [androidx/androidx](https://github.com/androidx/androidx) | `Apache-2.0` | Offline emoji rendering in the keyboard. |
| Noto Color Emoji | [googlefonts/noto-emoji](https://github.com/googlefonts/noto-emoji) | `OFL-1.1` | Bundled font for emoji missing from Android. |
