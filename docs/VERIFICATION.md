# Verification runbook

Repeatable laptop-to-phone checks. Raw output (serials, logs, the database) goes to
`verification-output/`, which is git-ignored. Do not commit it.

## 0. Prerequisites

- Phone: Developer options → USB debugging on; accept the computer's RSA key.
- Laptop: Android platform-tools (`adb`) and `sqlite3`.

```bash
adb devices -l
```

## 1. Build and unit tests

```bash
./gradlew :core:domain:test :app:assembleDebug
```

The domain tests cover the session split (including duplicate broadcasts), screen-on interval maths,
`80→70`, `80→20`, `100→80` and `100→1` range detection (including skipped levels and partial runs),
scoring, the batterystats parsers, current and charge-counter unit calibration, risk tiers, and
shell-injection rejection.

## 2. Automated simulation

```bash
scripts/verify.sh 20
```

What it does:

1. Prints model, Android version and OriginOS properties.
2. `adb install -r` the debug APK and prints the installed version.
3. Grants Usage access (`appops set --uid … GET_USAGE_STATS allow`; the package form is a silent no-op on OriginOS), notifications, Doze allowlist.
4. Wakes the screen and keeps it on (`svc power stayon true`).
5. Simulates: plugged at 100 % → `dumpsys battery unplug` → levels 90, 80, 75, 70, 50, 20, 10, 1, 0,
   20 s each → `set ac 1` (plug in) → `dumpsys battery reset`.
6. Saves `logcat -s Drainwise` and `dumpsys batterystats --charged <pkg>`.
7. Pulls `ledger.db` with `run-as` and prints the last three sessions and the range SOT.

Expected (STEP = 20 s, screen on the whole time):

| Range | Steps | Expected SOT |
|---|---|---|
| 80 → 70 | 2 | ~40 s |
| 80 → 20 | 4 | ~80 s |
| 100 → 80 | 2 | ~40 s |
| 100 → 1 | 8 | ~160 s |

Sessions: `CHARGE | DISCHARGE (100 → 0) | CHARGE`, with the discharge session closed at the plug-in.

`dumpsys battery reset` always runs at the end (also on Ctrl-C) so the phone reports real values again.

## 3. Manual checks on the phone

| Check | How | Pass |
|---|---|---|
| Strict split | Unplug, use 2 min, plug 1 min with the screen on, unplug | Sessions tab shows three sessions; the charge session's SOT is not in either discharge |
| Live hero | Now tab, watch 10 s | `HH:MM:SS` ticks each second without jitter (tabular digits) |
| Survives kill | `adb shell am kill app.drainwise.debug`, unplug, replug, reopen | Boundaries recorded (manifest receiver), SOT correct (system events) |
| Calibration | Unplugged, screen on ~5 min | Device → Current calibration shows units/sign; Now → Current shows mA |
| Alerts | Device → set screen-on threshold to 5 %/h, run a heavy game 30 min | One notification, then silence for the cooldown |
| Freeze / Undo | Apps → a user app → Freeze → Undo | `adb shell pm list packages --suspended` lists it, then not |
| Guardrails | Apps → System UI or the launcher | Actions are replaced by "Critical system app" |
| ADB fallback | Stop Shizuku, Apps → Freeze | Dialog shows `adb shell pm suspend --user 0 <pkg>` with Copy |

## 4. Useful commands

```bash
adb logcat -s Drainwise:*
```

```bash
adb shell dumpsys battery
```

```bash
adb shell dumpsys batterystats --charged app.drainwise.debug
```

```bash
adb shell pm list packages --suspended
```

```bash
adb shell dumpsys battery reset
```
