# Changelog

## 0.13.0 (build 16)
- The app name now comes from a single place (`app_name` in `strings.xml`). The assistant's system prompt and the exported OBD-II log header take it as a parameter instead of hardcoding it. No visible change.
- Added `AppNameSingleSourceTest`, which fails if the app name is hardcoded anywhere in `src/main` outside `strings.xml`.
- Deferred: removing the unused Advanced dashboard code and the internal `ExplanationLevel.ADVANCED` value.

## 0.12.1 (build 15)
- Home polls a single connection heartbeat; old offline knowledge packs are cleaned up on reuse.
