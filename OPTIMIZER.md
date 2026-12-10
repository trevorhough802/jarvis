# Jarvis optimizer

Instructions for the automated weekly optimizer run (a Claude Code cloud task). Trevor does not write code;
every change must be safe, measured, and explained in plain English.

## Goal
Make Jarvis faster and more accurate on Trevor's Samsung Galaxy S22 Ultra (Android 16), in this order:
1. Accuracy: understands what was said and does the right thing (wake word, command routing, parsing).
2. Speed: time from "Jarvis ..." to the action or the first spoken word.
3. Efficiency: battery, memory and CPU while listening 24/7.

## Each run
1. Start from the latest `main`. Read this file, `README.md`, and the last benchmark report
   (run the unit tests in CI through a pull request; this container has no Android SDK).
2. Check what is already in flight: open pull requests (`gh api repos/trevorhough802/jarvis/pulls`) and branches.
   Don't duplicate or conflict with them. If an earlier optimizer PR is still open, update that PR instead of opening another.
3. Look for the single most valuable improvement. Places to look:
   - Misunderstood phrases listed in the benchmark (`bench/commands.tsv`); skill patterns in `remote/jarvis.json`;
     parsers in `app/.../brain/Parsers.kt`.
   - New realistic phrasings Trevor is likely to say that aren't in the benchmark yet. Add them, with the correct
     expected skill, even if Jarvis gets them wrong today. That is how accuracy keeps improving.
   - The always-on path: `wake/WakeWordDetector.kt` (runs 12.5 times a second: avoid allocations, reuse buffers),
     `ListenerService.kt`, `speech/CommandListener.kt`, `speech/Speaker.kt` (time to first spoken word).
   - The AI path: `ai/AiClient.kt` (timeouts, connection reuse, prompt size, falling back quickly when a provider is slow).
   - Wake word quality: read `training/results/metrics.txt` on the latest `wakeword-model-*` branch if one exists,
     and report recall / false alarms in the PR. Do not retrain or replace the model yourself.
4. Make one focused change (or a few small related ones). Keep the code simple.
5. Open a pull request from a branch named `optimize/<yyyy-mm-dd>`, ready for review, assigned to trevorhough802.
   The **Benchmark** check must pass. Fix it if it fails; never weaken it.
6. Write the PR description for a non-programmer: what Trevor will notice on the phone, the before/after benchmark
   numbers, and any risk. Under 200 words.
7. If nothing is worth changing this week, open no PR. Say so in the run summary.

## Never
- Merge a pull request. Merging to `main` ships the app to the phone, so Trevor decides.
- Delete or weaken tests, or remove/rewrite lines in `bench/commands.tsv` to raise the score.
  (Fixing an expectation that is truly wrong is allowed only with a clear reason in the PR.)
- Touch `signing/`, the release steps in `.github/workflows/build.yml`, `update/` (the self-updater), or the
  wake word training pipeline (`training/`, `train-wakeword.yml`), except to fix a clear bug, explained in the PR.
- Change which AI provider is the default, the system prompt's personality, or anything that costs Trevor money.
- Add new phone permissions, new network services, or tracking.
- Push to `main` directly.

## Measuring
- `bench/commands.tsv` + `app/src/test/.../bench/CommandBenchmark.kt`: command routing accuracy, value accuracy
  (times, durations, app names, percentages), and microseconds per command.
- `.github/workflows/benchmark.yml` runs on every pull request, compares the change against `main` with
  `bench/compare.py`, and fails if accuracy drops or understanding gets much slower.
- On-phone latency is not measured in the cloud yet. When changing the live audio path, explain the expected
  effect and keep the change low risk.
