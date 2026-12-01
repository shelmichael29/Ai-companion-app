# Features

Status labels are explained in [README.md](README.md). Only the features under **Verified** have been confirmed on real hardware; everything under **Built** still needs the phone, adapter or car.

## Verified (✅ in `main`, automated tests, and checked on real hardware)
| Feature | Since | Verified on | Details |
|---|---|---|---|
| VIN scanner (CameraX + on-device ML Kit), guided Add Vehicle flow, NHTSA decode, model-level recall campaigns (never labeled VIN-confirmed); VIN sent by POST body | #41 | Galaxy S26 Ultra, build 0.7.1 (8), 2026-11-21, by the owner: VIN scanned from paper and from the 528i (windshield plate and door sticker), confirmed and saved; camera indicator turns off every time. Still to check: flashlight, camera permission prompts and the settings round trip, rotation, TalkBack, spoken guidance | `docs/VIN_SCANNER.md` |
| Recall accuracy: one recall service for scanned, typed, searched and manual cars and for Penelope; failures never read as "no recalls"; source and date checked on every result; model-level vs VIN-verified kept apart; eligibility explained, never decided (v0.7.1) | #45 | Galaxy S26 Ultra, build 0.7.1 (8), 2026-11-21, by the owner: recall results with source and date; airplane mode says it couldn't check (never "no recalls"); Penelope's recall answer. Still to check: Try again after a failure, a car added by Search or Manual, an old model year | `docs/VIN_SCANNER.md` §5 |

## Built (🟢 in `main`, automated tests, not device-verified)
| Feature | Since | Details |
|---|---|---|
| Vehicle profiles, VIN decode (NHTSA), catalog (FuelEconomy.gov), offline cache | M2 | `docs/ARCHITECTURE.md` |
| Penelope continuous voice conversation; voice, rate and pitch settings | M3 | `docs/ARCHITECTURE.md` |
| Everyday / DIY explanations (Advanced retired as a selectable level in v0.9.0; stored Advanced migrates to DIY) | M3, Phase 1A | `docs/ADVANCED_FEATURES_INVENTORY.md` |
| DIY Overview (v0.11.0, merged #79): compact voice bar with expandable conversation, Bluetooth / Adapter / Vehicle ECU steps, health counts, Live Data strip, tabs Overview, Live Data, Diagnostics, Drive, More. Panel-level customization is ❓ Undecided (needs owner approval) | Phase 1C | `docs/PHASE1_UI.md` |
| DIY applies custom connection settings; trims, MAP, MAF and protocol/drivetrain details at DIY (v0.10.0, merged #75). Freeze frame is built in v0.15.0 (readiness monitors in v0.14.0) | Phase 1B | `docs/ADVANCED_FEATURES_INVENTORY.md` |
| Read-only Bluetooth Classic OBD-II: codes (modes 03/07), live data, history | M2–M4.1 | |
| Sensor catalog expansion (v0.16.0, UI Redesign P3, PR open): oil temperature, fuel pressure, fuel rail pressure, commanded equivalence ratio, narrowband and wideband O2 sensors (named by bank only from the car's layout), calculated air-fuel ratio (gasoline only, labelled calculated); slow sensors read every 4th round; live-data only, DIY level | UI Redesign P3 | `CHANGELOG.md`, `docs/DEVICE_TESTING.md` 0h |
| Honest diagnostics (v0.14.0, UI Redesign P1, PR open): pending (07) and permanent (0A) reads report Read / Unsupported / Failed and are never shown as zero when unknown; check-engine light and emissions readiness monitors read from Mode 01 PID 01 (PID 41 only if supported), decoded by `ReadinessDecoder`; readiness section on Diagnostics; Room v3 | UI Redesign P1 | `docs/CLEAR_CODES.md`, `CHANGELOG.md` |
| OBD connection settings by level; redacted traffic log; read-only console | M4.1 | |
| Penelope UI 2.0: orb, floating navigation, garage, results, user car photo | M4 | |
| Gemini answers via Firebase AI Logic + App Check, rule-based fallback | 5A | `docs/FIREBASE_SETUP.md` |
| Home layout per level (Easy / Customizable), Extras | A1 | |
| Everyday Driver dashboard; Midnight and Amethyst styles (v0.7.0) | A2 | |
| Quality gates, secret scan, Crashlytics (no user IDs) | Phase 6 | `docs/DEVELOPMENT_QUALITY_GATES.md` |
| Connection stages, protocol fallback, bounded recovery; Gemini reliability fixes | Phase 7 | `docs/CONNECTION_RECOVERY.md` |
| Adapter discovery, bounded connect, auto-reconnect, voice announcements | Bluetooth foundation | `docs/BLUETOOTH_CONNECTION.md` |
| Hands-free calls and texts (v0.17.0, branch `feature/handsfree-contacts-calls-sms`, no PR yet): call by name, answer/decline/hang up, new texts; Contacts, Phone and SMS permissions asked at first use; device-untested | Hands-free | `docs/HANDS_FREE.md`, `docs/DEVICE_TESTING.md` 0i |
| Hands-free foundation: routing, honest "not yet" replies, voice/audio diagnostics | H0 | `docs/HANDS_FREE.md` |
| Offline knowledge pack: 9,533 generic + 6,368 make-specific codes, 35,869 EPA vehicles, 20,128 recall campaigns, 8,432 crash ratings, 24 symptom guides | #40 | `docs/OFFLINE_KNOWLEDGE.md` |
| Claude Code model delegation agents (developer tooling, not an app feature) | #35 | `CLAUDE.md`, `.claude/agents/` |
| Phase 1 UI redesign: distinct Everyday / DIY / Advanced (black-and-grey) dashboards, per-level navigation, Drive placeholder, Live Data, More | #53 | `docs/PHASE1_UI.md` |
| Phase 2 Live Data workspace (DIY/Advanced): add, remove, reorder and resize gauges; analog, digital, numeric, line graph and status styles; units; named layouts per vehicle (max 8 sensors); All sensors list; demand-driven poller paused during Clear codes; Room v2 | #59 | `docs/PHASE2_LIVE_DATA.md` |
| Clear codes (Mode 04) for DIY and Advanced: confirmation gate, engine-off check, re-read and history note | #58 | `docs/CLEAR_CODES.md` |
| Drive (Phase 3): shared Drive screen on all levels. Media keys or session control and volume; read and reply to message notifications and call handoff (confirmed by voice or button); capability-only, all-unavailable car controls. No new permissions. Answering calls and calling by name deferred | #60 | `docs/HANDS_FREE.md`, `docs/IOS_DRIVE_NOTES.md` |

## In progress (🔵)
| Item | Where |
|---|---|
| ChatGPT memory import | waiting for the owner to provide it (`IMPORT_REVIEW.md`) |
| Phase 1D stabilization (v0.12.0): DIY nav touch-target fix; regression and visual QA tests; no new feature | Merged (#83, squash e63e3d0, 2026-11-26) (`docs/PHASE1D_STABILIZATION.md`) |

## Proposed (📋)
- **Hands-free:** background voice and car microphone (H5), navigation. (Media, reading and replying to messages and the call handoff are built in Drive.)
- **Dashboards:** DIY (A3). Advanced (A4) superseded by the two-level decision (2026-11-25).
- **Diagnostics:** freeze-frame, VIN via Mode 09, foreground service for long OBD sessions, mechanic handoff report, BMW/N52 knowledge pack, predictive maintenance.
- **Adapters:** BLE, Wi-Fi and USB.
- **Voice:** barge-in with echo cancellation, ElevenLabs voice, steering-wheel button activation.
- **Platform:** iOS app; `targetSdk` 37.

## Deferred (⏸) or experimental
- **BMW ENET tester:** experimental, lives in the separate `Enet-Development` repository. Not part of Penelope.
- **Clear trouble codes:** only ever as a separate, explicit, confirmed feature. Never automatic.
- **Vehicle simulation mode:** excluded from recent phases by the owner.
- **Becoming the phone's default dialer:** not planned (`docs/HANDS_FREE.md`).
| Assistant personalization: ten profiles (personality for Gemini replies + matching voice), each profile speaks with its own voice (no separate voice dropdown), an Online/Offline voice setting (default Offline), sanitized custom name, speed/pitch, reset; voice labels only claim a gender the phone reports; no pitch-faked genders | #72 | 🔧 Built and merged, not yet device-verified (v0.8.0 build 9; voice dropdown removed and Online/Offline voice setting added in #77) |
