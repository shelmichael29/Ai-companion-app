# Changelog

## 0.17.0 (build 21)
- Hands-free calls and texts, with the Contacts, Phone and SMS permissions the owner approved on 2026-12-01. Each permission is requested only when its feature is first used, after a plain-language rationale, never at startup. If you refuse, Penelope says "I can't do that without permission to ..." and Drive shows an Open settings button.
- **Call by name.** "Call Mom" matches the spoken name against your contact names (`READ_CONTACTS`). One match: "Call Mom, mobile?", and she calls only after a clear yes. Several matches or numbers: she asks which one. No match: she says so. The call is placed with `ACTION_CALL` (`CALL_PHONE`); if that is refused she opens the dialer instead, as before, and says so. Saying a number and the contact picker still open the dialer.
- **Answer, decline and hang up.** "Answer", "decline" and "hang up" (`ANSWER_PHONE_CALLS`, `TelecomManager`). The ringing state comes from `READ_PHONE_STATE`. No confirmation is needed to end a call (nothing is done to someone else). Drive shows Answer, Decline and Hang up buttons while a call rings or runs. She announces only "Incoming call", never a number or name.
- **Voice and calls.** A running voice conversation pauses when a call rings or connects, and resumes when it ends, unless the app was in the background (the microphone never turns back on out of sight).
- **Send a new text.** "Text Mom I'm on my way": she reads the recipient and the whole message back and sends it (`SmsManager`, `SEND_SMS`) only after a clear yes, then says it was sent or failed. Long messages are split with `divideMessage`. Replying to a message notification is unchanged.
- Names, numbers and message text are never logged, saved, sent to Gemini or put in crash reports; every new type prints `redacted`.
- The manifest declares telephony as optional (`required="false"`), so tablets can still install.
- Google Play restricts the SMS permissions; see `docs/project-memory/DECISIONS.md`.

## 0.16.0 (build 20)
- Sensor catalog expansion. Live Data can now show, at DIY level, the engine oil temperature (PID 0x5C), fuel pressure (0x0A), fuel rail pressure (0x22, 0x23, 0x59), the commanded equivalence ratio (0x44), and the oxygen sensors: narrowband voltage (0x14-0x1B), wideband equivalence ratio with sensor voltage (0x24-0x2B) or current (0x34-0x3B). Only sensors the car lists as supported are ever requested; the rest say "Not reported".
- Oxygen sensors are named "bank 1 sensor 2" and so on only when the car says which are fitted (PID 0x1D, else 0x13). Otherwise they keep the generic "O2 sensor n". A location is never guessed.
- Calculated air-fuel ratio, labelled "calculated": equivalence ratio times 14.7, for gasoline vehicles only, from a wideband sensor the car reports. The commanded air-fuel ratio comes only from 0x44. No command is sent for a calculated value.
- Slow-changing sensors (coolant, intake air and oil temperature) are read every 4th poll round, so the fast ones update more often. With a long poll interval the cadence is scaled down so a slow sensor is never shown as stale just because of it. Home's connection heartbeat still reads every round.
- New units: lambda and air-fuel ratio; volts under 2 V show two decimals (O2 sensors swing 0.1-0.9 V).
- The new sensors are live-data only: freeze frame (Mode 02) requests are unchanged, and the Home list and default gauges are unchanged. Spoken answers: oil temperature is spoken like coolant temperature; other new readings as a plain value and unit.
- All requests are single-PID read-only Mode 01.

## 0.15.1 (build 19), 2026-12-01
- The personality formerly named Janay-Latrice is now **Jasmine Carter** (shown name and how she introduces herself). Her voice, personality and your saved choice are unchanged.

## 0.15.0 (build 18)
- Freeze frame. After a code read the app asks the car for its freeze frame (SAE J1979 Mode 02, frame 0): which code stored it, which readings it holds, and their values. Read-only, best effort, on the same link as the code read. A failure never changes the code read or Clear codes.
- The "Freeze frame" link appears only on the trouble-code row of the code the car says stored the frame, and only for the latest read. A frame from an older read, or for a different code, is never shown.
- New Freeze frame screen: reading name, value and unit (using the units you chose for Live data), "Captured when the code was stored". Readings the car didn't report say "Not reported", never 0.
- If several control units answer the freeze-frame request, the app keeps the code but shows no values ("Several control units answered, so these values can't be matched to this code safely"), because with headers off their answers can't be told apart. Readings never asked for after a missing answer say "Not read".
- Only readings the car lists as stored in the frame and the app can decode are requested. Cars without freeze frames (negative answer, "?" or no data) simply show no link.
- Database v4: new `freeze_frames` table (removed together with the code read it belongs to). Explicit migration, no data lost.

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
