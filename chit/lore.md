## Required Behavior

- Keep Russian and English prediction dictionaries strictly separated by active layout; never add cross-layout auto-conversion on mobile touch input.
- Keep backspace swipe-left deletion strictly character-by-character so users can predictably select exact lengths before releasing.
- Revert an autocorrection on Backspace only when the cursor is flush against the corrected word (if a space/separator trails the word, the first Backspace removes only the separator and the second Backspace reverts the word).
- Absorb contiguous adjacent word characters left of the cursor up to the first space when resuming typing after partial deletion so suggestions and autocorrection always see the whole word.
- Never suggest or autocorrect to multi-word candidates containing whitespace when Space was not pressed, keep all suggestions and corrections strictly within a `-2..+2` character length window of the typed word, prioritize physically adjacent keyboard neighbors over distant higher-frequency substitutions, and keep the gap beneath Row-3 keys resolving to letters rather than Space.
- Keep the top bar free of word-suggestion slots: show only the centered `+ word` dictionary-save banner after a 1-second typing pause (while pausing on an unknown composing word, right after committing an unknown word with Space, or after reverting an unknown word on Backspace), DeepSeek Undo chip, swipe-delete counter, left settings button, and right DeepSeek button; autocorrection runs silently in the background.
- Auto-capitalize at the start of an empty text field and after sentence-ending punctuation with space (`. `, `! `, `? `, or newline), whether reached by typing or by deleting characters back to that position.
- Keep key-press enlarged character popups disabled/removed; retain only long-press secondary-character strips.
- Keep the DeepSeek plugin button hidden and execution blocked in password or sensitive fields, and hide it whenever disabled or missing server URL, API key, model, or prompt presets; run immediately for a single preset and show an inline picker for multiple presets.
- Keep personal dictionary learning manual-only by default (explicit one-tap `+ word` or settings); never auto-save on Backspace autocorrect revert, and when optional strict auto-learning is enabled require 4 confirmed uses while rejecting fragments (<3 chars) and 1-edit typos of common base-dictionary words.

## External Compatibility Constraints

- Keep the permanent Android signing keys unchanged so in-place upgrades preserve user data and personal dictionaries (`anji-dev` SHA-256 `d042c18c811b9da2bec2858382d51202e1274f2b43f3ec2a92315d17f292d222`, `anji-release` SHA-256 `7f122d4a963cf134f31a0361f86148c3b2f9555ce0caead96e72923a539fce71`).
- Keep bundled `.dict` assets out of Git history and fetch them at build time from the exact pinned `Helium314/aosp-dictionaries` revision in `dictionaries/manifest.json` so Renovate updates them cleanly without bloating the repository.
