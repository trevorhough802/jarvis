# Jarvis

An always-on voice assistant for Android. Say "Jarvis" anywhere in a sentence and give a command.

- `app/` - the Android app (Kotlin).
- `remote/jarvis.json` - skills and settings. Changing this file updates every phone within about a minute, no reinstall.
- `.github/workflows/` - every push builds, signs and publishes a new app version, then pings phones to update.
- `signing/jarvis.jks.enc` - the app signing key, encrypted with the `JARVIS_SIGNING_PASSWORD` repository secret.
- `bench/` - speed and accuracy benchmark for understanding commands. Every pull request is scored against `main`.
- `OPTIMIZER.md` - rules for the weekly automated optimizer, which proposes improvements as pull requests.
