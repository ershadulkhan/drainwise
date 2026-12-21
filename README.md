# Drainwise

A battery ledger and power-control app for Android 10 through Android 17+. It records exact
**screen-on time (SOT) from unplug to plug-in**, splits every discharge and charge into its own session,
answers range questions like *"how much SOT do I get from 80 % to 20 %?"*, ranks apps by drain, and can
freeze or restrict them through Shizuku, with guardrails and one-tap undo.

Calibrated first on the **Vivo X200 FE (Android 17, OriginOS 7)**; it detects what any phone exposes and
labels every number with where it came from. It never fills in a counter the phone does not provide.

| Badge | Meaning |
|---|---|
| **Exact via ADB/Shizuku** | Read as the shell user: sysfs files, `dumpsys batterystats` per-app mAh |
| **Exact via BatteryManager** | Public Android API (charge counter, current, temperature) |
| **Exact via system screen events** | `UsageStatsManager` SCREEN_INTERACTIVE / NON_INTERACTIVE timestamps |
| **Estimated via UsageStats** | Per-app share of drain by foreground time (no background visibility) |
| **Estimated from % × capacity** | mAh when the ROM hides the charge counter |
| **Estimated via app screen events** | SOT from Drainwise's own screen receiver until Usage access is granted (gaps if the app is killed) |
| **Needs permission** / **Not measured yet** | Waiting on a grant or on enough data, not blocked by the phone |
| **OEM-restricted** | The ROM blocks it. Shown as blocked, never guessed |

## Features

- **Strict session ledger.** Unplug opens a discharge session, plug-in closes it and opens a charge session.
  Duplicate broadcasts are ignored, so SOT from before a plug-in is never merged into the next discharge.
- **Per session:** SOT `HH:MM:SS`, screen-off time, elapsed time, `start% → end%`, Δ%, mAh (exact from the
  charge counter where readable), and % per SOT hour.
- **Range queries:** presets `80→70`, `80→20`, `100→80`, `100→0/1`, plus any custom range, over 7 days,
  30 days or all time. Charging with the screen on is reported separately.
- **Per-app drain:** this discharge (UsageStats foreground share) or since full charge (OS power model via
  Shizuku, foreground and background mAh). Each app gets a 0–100 efficiency score and a Low / Medium / High tier.
- **Spike alerts:** drain-rate checks every 15 min with separate screen-on / screen-off thresholds and a
  cooldown per app.
- **Power controls (Shizuku or ADB):** Freeze (`pm suspend`), Restrict background
  (`RUN_ANY_IN_BACKGROUND ignore`), Force stop. Risk tiers: *Safe user app*, *OriginOS/OEM core* (needs an
  extra confirmation), *Critical system* (blocked). Every freeze and restrict has Undo. Without Shizuku the
  app shows the exact `adb shell` command to copy.
- **Calibration:** learns whether the OEM reports current in µA or mA and which sign means discharge;
  normalises charge counters reported in mAh; learns real full-charge capacity from charge-counter swings ≥ 20 %.
- **Export:** ledger JSON, sessions CSV and a diagnostics JSON with no serial numbers or IDs.
- **Design:** Material 3 with Material You dynamic colour, light and dark themes, a large tabular `HH:MM:SS`
  hero, step graphs with 100 / 80 / 20 / 0 % guides, and haptics on selection and actions.

## Architecture

```
app/            Compose UI, MonitorService (FGS), receivers, WatchdogWorker, notifications
core/data/      Room ledger, BatteryReader, UsageSource, Shizuku, DeviceProbe, alerts, export
core/domain/    Pure Kotlin rules: session split, SOT math, ranges, scoring, risk tiers, calibration
```

```mermaid
flowchart LR
  BC[ACTION_BATTERY_CHANGED<br/>SCREEN_ON/OFF] --> MS[MonitorService]
  PR[POWER_CONNECTED/<br/>DISCONNECTED<br/>manifest receiver] --> LR[LedgerRepository]
  WW[WatchdogWorker<br/>15 min] --> LR
  MS --> LR
  LR -->|batched writes| DB[(Room ledger)]
  US[UsageStats screen events] --> LR
  DB --> UI[Compose screens]
  SZ[Shizuku shell] --> AD[AppDrain / PowerControl / DeviceProbe]
  AD --> UI
```

**Why it stays light on battery.** There are no wakelocks and no polling. The monitor only listens to
broadcasts the system sends anyway, writes a reading only when the % changes, and batches those writes
(5 readings per transaction). Screen-on time comes from the system's own usage events, so it is correct even
if the monitor was killed. Each reading is stamped with the SOT so far, which makes range queries one
subtraction and keeps them exact after the system's usage history expires. Plug and unplug use a
manifest receiver, so session boundaries survive OEM task killers. The 15-minute watchdog is a periodic
WorkManager job that Android batches and defers in Doze.

## Compatibility

| Android | API | Status |
|---|---|---|
| 10 | 29 | Minimum. Screen events, usage events, FGS all supported |
| 11–13 | 30–33 | Supported. 13 asks for the notification permission |
| 14 | 34 | `specialUse` foreground service; cycle count via `EXTRA_CYCLE_COUNT` where the OEM fills it |
| 15–16 | 35–36 | Target SDK 36. Edge-to-edge, background FGS start limits handled (watchdog falls back gracefully) |
| 17+ | 37+ | Tested on the Vivo X200 FE reference device (see below) |

| Skin | Detected by | Notes |
|---|---|---|
| OriginOS / Funtouch (Vivo, iQOO) | `ro.vivo.os.*` | Aggressive background killing: see OriginOS notes |
| HyperOS / MIUI (Xiaomi, Redmi, POCO) | `ro.mi.os.version.name`, `ro.miui.ui.version.name` | Enable Autostart and "No restrictions" battery saver |
| One UI (Samsung) | `ro.build.version.oneui` | Remove from "Sleeping apps" |
| ColorOS / realme UI / OxygenOS | `ro.build.version.oplusrom` | Allow background activity |
| Nothing OS, Pixel, others | manufacturer | Usually work with defaults |

## OriginOS 7 notes (Vivo X200 FE)

- Detected from `ro.vivo.os.build.display.id` (`OriginOS 7`) and the model code `V2503`. `ro.vivo.os.name`
  only says `vos`, so it is not used. The published 6,500 mAh battery spec is shown for comparison only.
- What this phone exposes (checked over ADB on Android 17, build PD2465CF 17.2.7.7):
  - `BatteryManager` charge counter: **yes**, in µAh (about 5,040 mAh at 80 %), so mAh is exact.
  - `/sys/class/power_supply/battery/*`: **blocked even for the shell user**, so Shizuku does not help here.
    Those rows stay *OEM-restricted*.
  - `dumpsys batterystats` power profile says `Capacity: 4000`, an OEM placeholder. Drainwise never uses it;
    capacity is learned from charge-counter swings.
  - Android 17 `batterystats` leaves out zero `fg:` / `bg:` parts (`UID u0a88: 0.0309 bg: 0.0309`). The parser
    handles both forms.
  - With the 80 % charge limit on, Android reports *Full* at 80 %. The ledger splits on plug state, not on
    *Full*, so this does not break sessions.
- Usage access over ADB needs the UID form: `adb shell appops set --uid app.drainwise GET_USAGE_STATS allow`.
  The package form returns success but changes nothing on OriginOS. On the phone, use Settings → Usage access.
- OriginOS kills background apps hard. For an unbroken ledger:
  Settings → Battery → Background power consumption → Drainwise → **Allow**; Apps → Drainwise →
  **Autostart on**; and lock Drainwise in Recents.
- Even if the monitor is killed, plug/unplug boundaries (manifest receiver) and SOT (system usage events)
  stay correct. Only the per-% graph resolution drops to the 15-minute watchdog.
- OriginOS drops third-party app lines from logcat at every level, so `scripts/verify.sh` checks the pulled
  database, not logs.
- Shizuku started through Wireless debugging stops after a reboot. Start it again from the Shizuku app.

## Shizuku setup (optional)

1. Install [Shizuku](https://shizuku.rikka.app/download/).
2. Start it: Wireless debugging (Android 11+, on the phone) or `adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh` from a computer.
3. In Drainwise, Device → Setup → Shizuku → **Fix**, and allow.

This unlocks per-app background mAh and Freeze / Restrict / Force stop without a computer. It also retries
sysfs reads as the shell user, which helps on ROMs that only block apps (not on OriginOS 7).

## Build

Requires JDK 17+ and the Android SDK (platform 36).

```bash
./gradlew :core:domain:test
```

```bash
./gradlew :app:assembleDebug :app:assembleRelease
```

Release signing reads `keystore.properties` (git-ignored; see `keystore.properties.example`) or the
`DRAINWISE_STORE_FILE / _STORE_PASSWORD / _KEY_ALIAS / _KEY_PASSWORD` environment variables. Without
them the release APK is built unsigned.

## ADB verification

`scripts/verify.sh` installs the debug APK, grants permissions over ADB, simulates a 100 % → 0 % discharge
with `dumpsys battery`, pulls the Room database and checks the session split and the SOT for `80→70`,
`80→20`, `100→80` and `100→1` against the expected values. Full runbook:
[docs/VERIFICATION.md](docs/VERIFICATION.md).

```bash
scripts/verify.sh 20
```

## Diagnostics guide

Device tab → **Diagnostics JSON** exports the device profile, every capability with its badge and, with
Shizuku, `dumpsys battery` and the `power_supply` listing. It contains no serial numbers, ANDROID_ID,
accounts or location. When reporting an OEM quirk, attach that file. See
[docs/DIAGNOSTICS.md](docs/DIAGNOSTICS.md).

## Screenshots

Version 1.0 on a Vivo X200 FE (OriginOS 7, Android 17). The 1.1 redesign looks different; new screenshots will follow.

| Now | Sessions | Ranges | Device |
|---|---|---|---|
| ![Now](docs/screenshots/01-now.jpg) | ![Sessions](docs/screenshots/02-sessions.jpg) | ![Ranges](docs/screenshots/03-ranges.jpg) | ![Device](docs/screenshots/04-device.jpg) |

To capture your own for a bug report, open the tab and run:

```bash
adb exec-out screencap -p > drainwise-now.png
```

Check the status bar and notifications for personal information before you share a screenshot.

## Safety

- Freezing or restricting system apps can break calls, notifications, sync or the launcher. Drainwise
  blocks critical packages (system UI, phone, settings, launcher, keyboard, Play services, Shizuku, itself)
  and asks for an explicit confirmation on OEM core apps. You use these controls at your own risk.
- Freeze uses `pm suspend`, which keeps app data and is fully reversible with `pm unsuspend`. If anything
  goes wrong and the app is unreachable, run `adb shell pm unsuspend <package>` from a computer.
- Per-app mAh from batterystats is the OS's own power model estimate, not a hardware meter.
- Nothing leaves the phone. The app has no internet permission.

## License

MIT © 2026 Md Ershadul Haque Khan
