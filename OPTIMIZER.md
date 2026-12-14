# Jarvis hourly improver

Instructions for the automated hourly improvement run (a Claude Code cloud task, once every hour).
It replaced the weekly optimizer on 2026-12-14 and became hourly (from daily) the same day. Trevor does not write code; every change must be safe, measured,
and explained in plain English.

## Improvement or new feature?
- **Improvement: build it.** Anything that makes something Jarvis already does work better: bug fixes, crashes,
  misunderstood phrases, speed, battery, memory, reliability (reconnects, retries, offline queue), clearer spoken
  replies, UI polish and accessibility, better error messages, code health that removes real risk.
  Trevor does not need to have noticed or asked for it.
- **New feature: propose it, don't build it.** A new skill or capability, a new screen or setting, a new permission,
  a new external service or integration, anything that costs money, or anything that changes how Jarvis behaves in a
  way Trevor would notice as "new". Write it up as a proposal (see below).
- When unsure, treat it as a new feature.

## Goal
Make Jarvis better on Trevor's Samsung Galaxy S22 Ultra (Android 16), in this order:
1. Correctness: bugs, crashes, things that silently fail.
2. Accuracy: understands what was said and does the right thing (wake word, command routing, parsing).
3. Speed: time from "Jarvis ..." to the action or the first spoken word.
4. Efficiency: battery, memory and CPU while listening 24/7.
5. Polish: reliability, clearer replies, UI and UX details.

## Each run
1. Start from the latest `main`. Read this file, `README.md`, and the last benchmark report
   (run the unit tests in CI through a pull request; this container has no Android SDK).
2. Check what is already in flight: open pull requests (`gh api repos/trevorhough802/jarvis/pulls`) and branches.
   Don't duplicate or conflict with them, and don't edit files another open PR changes.
   If an earlier improver PR (branch `optimize/*`) has a failing check or conflicts with `main`, fix that first.
   If 3 or more improver PRs are open and unmerged, open no new PR this run: keep the open ones passing and up to date
   with `main`, and say in the summary that they are waiting for Trevor. If they are all passing and up to date,
   stop early with a one-line summary; don't go looking for work.
   If an `optimize/*` branch was pushed in the last hour with no PR yet, an earlier run may still be working:
   leave it alone.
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
   - Bugs: crashes, races, leaks, missing error handling; loose ends in recently merged PRs.
   - UX: screens, spoken replies and error messages. Use the design system in `ui/Design.kt` and `Hud.kt`,
     not raw Material components.
4. Make one focused change (or a few small related ones). Keep the code simple. Add or extend a unit test that
   proves it. When changing skills, bump the `version` in `remote/jarvis.json`.
5. Open a pull request from a branch named `optimize/<yyyy-mm-dd-hh>` (hour in America/New_York), ready for review, assigned to trevorhough802.
   The **Benchmark** check must pass. Fix it if it fails; never weaken it.
6. Write the PR description for a non-programmer: what Trevor will notice on the phone, the before/after benchmark
   numbers, and any risk. Under 200 words.
7. If nothing is worth changing this run, open no PR. Say so in the run summary.

## Feature proposals
- At most one new proposal per day (check whether a `proposal` issue was already opened in the last 24 hours),
  only for a genuinely useful idea. Don't repeat one: check GitHub issues
  labelled `proposal`, open and closed (closed means Trevor said no, or it was built).
- File it as a GitHub issue labelled `proposal`, titled "Proposal: ..." in plain words, with: what Jarvis would do,
  an example of Trevor saying it, why it helps, rough effort (small / medium / large), and any cost, permission or risk.
  Under 150 words, no code.
- Repeat it in two or three sentences in the run summary so Trevor sees it in the notification.
- Never build a proposal until Trevor says yes in the project.

## Never
- Build a new feature without Trevor's yes.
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
