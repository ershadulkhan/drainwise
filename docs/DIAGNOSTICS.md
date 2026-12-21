# Diagnostics guide

Device tab → **Diagnostics JSON** writes a file you can attach to an issue.

## What is in it

- `device`: manufacturer, model, market name, Android version and API level, skin and skin version,
  whether it matched the Vivo X200 FE reference profile.
- `capabilities`: each battery counter, its value, its confidence badge and a note:
  charge counter, current now, energy counter, cycle count, sysfs design / full capacity, screen-on source,
  per-app drain source, learned capacity.
- `shell` (only with Shizuku): `dumpsys battery`, the `/sys/class/power_supply/battery` listing, and whether
  Drainwise is on the Doze allowlist.

## What is never in it

Serial numbers, IMEI, ANDROID_ID, accounts, phone numbers, location, app usage lists. The ledger export
(JSON/CSV) contains only your battery sessions and readings.

## Reading the badges

- **OEM-restricted** on *Charge counter*: the ROM hides `BATTERY_PROPERTY_CHARGE_COUNTER`; mAh falls back
  to % × capacity (badge: *Estimated from % × capacity*).
- **OEM-restricted** on sysfs rows without Shizuku: normal on most phones since Android 10 (SELinux). With
  Shizuku the app tries again as the shell user; if it is still blocked, the ROM blocks the shell too.
- *Current now* says *calibrating*: keep the phone unplugged with the screen on for a few minutes so the app
  can learn the OEM's units (µA or mA) and sign.

## Reporting an OEM quirk

Include the diagnostics JSON, the output of `adb shell dumpsys battery`, and what you expected to see.
