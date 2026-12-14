# Jarvis

An always-on voice assistant for Android. Say "Jarvis" anywhere in a sentence and give a command.

- `app/` - the Android app (Kotlin).
- `remote/jarvis.json` - skills and settings. Changing this file updates every phone within about a minute, no reinstall.
- `.github/workflows/` - every push builds, signs and publishes a new app version, then pings phones to update.
- `signing/jarvis.jks.enc` - the app signing key, encrypted with the `JARVIS_SIGNING_PASSWORD` repository secret.

## Skills

Each skill in `remote/jarvis.json` has `patterns` (regular expressions; the first skill that matches wins, so order matters), an `action`, optional `params`, a `category` and a `tier` (`common`, `less_common`, `rare`). A pattern can mark the part of the command it acts on with a named group `(?<q>...)`; that text fills `{input}` in params. `{text}` is the whole command and `{now}` is the current date and time.

| Action | What it does | Params |
| --- | --- | --- |
| `say` | Speaks a line | `text`, or `texts` to pick one at random |
| `ask_ai` | Asks the AI with a focused prompt | `prompt` |
| `open_url` | Opens a link or app link (YouTube, Maps, Spotify...) | `url`, `fallback_url`, `reply` |
| `intent` | Opens an Android screen or app feature (settings, camera, notes, calendar) | `action`, `data`, `type`, `package`, `extras`, `fallback_action`, `reply` |
| `alarm` / `timer` | Sets an alarm or timer | `label` / `seconds` (default length) |
| `media` | Play, pause, next, previous | `key` |
| `ringer` | Do Not Disturb, silent, vibrate, normal | `mode` |
| `battery`, `random`, `time`, `date`, `weather`, `flashlight`, `volume`, `open_app`, `switch_model`, `list_skills`, `whats_new`, `stop` | Built in | none |

`tests/skill_routing.json` lists sample commands and the skill each should reach. `python3 tests/check_skills.py` checks them; CI runs it on every change.
- `bench/` - speed and accuracy benchmark for understanding commands. Every pull request is scored against `main`.
- `OPTIMIZER.md` - rules for the daily automated improver, which opens improvements as pull requests and files new-feature ideas as `proposal` issues.
