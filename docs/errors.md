# Anji Error Catalog

| Code | Meaning / Cause |
|---|---|
| `ANJI-E001` | Failed to parse binary `.dict` dictionary file (invalid magic, unsupported format version, or corrupted trie payload). |
| `ANJI-E002` | Failed to parse plain-text or `.combined` wordlist file during import. |
| `ANJI-E003` | Failed to download dictionary file from remote URL (network failure, HTTP error, or write error). |
| `ANJI-E004` | Failed to load or migrate personal dictionary storage; original storage file was preserved. |
| `ANJI-E005` | Failed to export or import personal dictionary backup file. |
| `ANJI-E006` | DeepSeek plugin triggered while incomplete (missing server URL, API key, model, or prompt preset). |
| `ANJI-E007` | DeepSeek plugin blocked because the active input field is a password or sensitive field. |
| `ANJI-E008` | DeepSeek server request failed due to network error or timeout. |
| `ANJI-E009` | DeepSeek server returned a non-success HTTP status code. |
| `ANJI-E010` | DeepSeek server returned an empty or invalid JSON response payload. |
| `ANJI-E011` | Failed to load or migrate keyboard preferences; original preferences were preserved. |
| `ANJI-E012` | Failed to load or persist adaptive touch-offset profile. |
