# Changelog

## 0.14.0 (build 17)
- Honest diagnostics. A pending-code read (Mode 07) that times out or isn't answered is now shown as "Couldn't read", never as zero pending codes.
- Permanent codes (Mode 0A) are now actually read. The DIY health strip shows a number only when the read worked, otherwise "Not supported", "Couldn't read" or "Not read". Mode 0A is not sent on a known older (non-CAN) bus.
- The check-engine light on the DIY overview is what the car reports (Mode 01 PID 01), or "Not read". It is no longer guessed from code counts.
- New emissions readiness decoder (SAE J1979, spark and diesel) and a readiness section on the Diagnostics screen: complete, incomplete and not supported monitors, with generic wording. Mode 01 PID 41 (this drive cycle) is read only when the car lists it. Extras: Emissions readiness is now available.
- Everyday: "All clear" says so when some codes couldn't be read, and a fault that is both stored and permanent counts once.
- Database v3: nullable `pendingStatus` and `permanentStatus` on code reads (old reads stay unknown) and a `readiness_snapshots` table. Explicit migration, no data lost.
- Clear codes is unchanged: it still needs a fresh read where the stored codes (Mode 03) were answered.

## 0.13.0 (build 16)
- The app name now comes from a single place (`app_name` in `strings.xml`). The assistant's system prompt and the exported OBD-II log header take it as a parameter instead of hardcoding it. No visible change.
- Added `AppNameSingleSourceTest`, which fails if the app name is hardcoded anywhere in `src/main` outside `strings.xml`.
- Deferred: removing the unused Advanced dashboard code and the internal `ExplanationLevel.ADVANCED` value.

## 0.12.1 (build 15)
- Home polls a single connection heartbeat; old offline knowledge packs are cleaned up on reuse.
