## What and why

<!-- What does this change, and which issue, discussion or report is it for? -->

## Testing (required, see CONTRIBUTING.md)

- [ ] Ran every screen this touches on an **Android TV emulator** (D-pad, OK, Back only): screenshot attached
- [ ] Ran it on a **phone emulator**: screenshot attached
- [ ] Tried the edge cases this code meets: empty group/list, list still loading, long playlist (`/big.m3u`), no network, held keys, Back
- [ ] Android 7 (API 24/25) checked, if this touches the player, dates or times
- [ ] Added a test for this change, including its empty or edge case
- [ ] `./gradlew :core:test :app:testDebugUnitTest` passes
- [ ] Instrumented tests run (list the classes): 
- [ ] Risky player, rendering or threading change? It's behind a setting that is off by default
- [ ] No new hosts, network calls, permissions, dependencies or build/CI changes (or explained below)

## Screenshots

<!-- TV and phone, taken with the fixture playlist. -->
