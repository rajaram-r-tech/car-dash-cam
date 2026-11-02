# Automatic Recording and Charging Detection Test Report (P09)

## 1. Test Execution Summary

- **Date**: 2026-11-02
- **Module**: `P09 — Charging Detection and Automatic Recording`
- **Gradle Command**: `.\gradlew.bat assembleDebug testDebugUnitTest`
- **Unit Test Status**: **PASSED** (104 of 104 tests passed across 14 test suites, 0 failures, 0 errors, 0 skipped).
- **Physical Device Validation**: **VERIFIED** on Micromax IN 1b (Android 10 / API 29).

---

## 2. Unit Test Matrix (`AutoRecordingPolicyTest`)

Tests utilize deterministic virtual time (`TestGracePeriodScheduler`) to execute 30-second grace periods and time advancements in milliseconds without real-time thread sleeping:

| Test Case | Description & Prompt Requirement | Verification Method | Result |
| :--- | :--- | :--- | :--- |
| `powerConnection_startsRecording_whenEnabledAndPermitted` | Req 1: Power connection starts recording when enabled and permitted. | Emits connected event; verifies start call with `RecordingTrigger.POWER_CONNECTED` and state transition to `Recording`. | **PASSED** |
| `powerConnection_doesNotDuplicateActiveSession` | Req 2: Power connection does not duplicate an active session. | Emits multiple connect events while recording; verifies only 1 session start. | **PASSED** |
| `powerDisconnection_startsGracePeriod` | Req 3: Power disconnection starts the grace period. | Emits disconnect event; verifies grace period becomes active with 30s remaining and recording is not halted. | **PASSED** |
| `reconnection_cancelsPendingStop` | Req 4: Reconnection cancels the pending stop. | Connects power before grace period expiry; verifies task cancelled and recording continues. | **PASSED** |
| `gracePeriodExpiry_stopsRecording_whenPowerRemainsDisconnected` | Req 5: Grace-period expiry stops recording when power remains disconnected. | Advances virtual scheduler past grace period; verifies stop call with `StopReason.POWER_DISCONNECTED`. | **PASSED** |
| `staleTimer_cannotStopNewerSession` | Req 6: A stale timer cannot stop a newer session. | Manually replaces session before old timer fires; verifies old timer detects session mismatch and aborts. | **PASSED** |
| `autoRecordingDisabled_preventsAutomaticStarts` | Req 7: Auto-recording disabled prevents automatic starts. | Sets preference to false; connects power; verifies 0 start calls and `AutoRecordingDisabled` reason. | **PASSED** |
| `manualStop_doesNotTriggerImmediateRestart_untilPowerCycle` | Req 8: Manual stop does not trigger an immediate restart. | User commands manual stop while plugged in; verifies manual override suppresses auto-restart until power cycles. | **PASSED** |
| `duplicateOrOutOfOrderEvents_areHandledSafely` | Req 9: Duplicate or out-of-order events are handled safely. | Fires rapid consecutive connect events; verifies debouncing and clean state resolution. | **PASSED** |
| `startupBlocked_byPlatformRestrictions_reportedAccurately` | Req 10: Startup blocked by platform restrictions is reported accurately. | Simulates background app state and missing CAMERA permission; verifies accurate blocked reason. | **PASSED** |
| `processRecreation_reconcilesLatestPowerState` | Req 11: Process recreation reconciles the latest power state. | Starts coordinator with phone already plugged in; verifies immediate reconciliation and auto-start. | **PASSED** |
| `recordingFailure_doesNotCreateUncontrolledRetryLoop` | Req 12: Recording failure does not create an uncontrolled retry loop. | Injects engine failure; verifies `EngineInErrorState` recorded without endless retry loops. | **PASSED** |
| `zeroGracePeriod_stopsImmediatelyOnDisconnect` | Verifies immediate termination when grace period is configured to 0 seconds. | Sets grace period to 0; disconnects power; verifies immediate stop without scheduling delays. | **PASSED** |

### Complete Repository Test Suite Results
```
Total Test Suites: 14
Total Tests: 104
Passed: 104
Failed: 0
Errors: 0
Skipped: 0
Build Time: ~29s
```

---

## 3. Physical Device Validation (Micromax IN 1b)

Physical testing was performed on live hardware over ADB:
- **Device Model**: Micromax IN 1b (Model E7533)
- **OS Version**: Android 10 (API 29)
- **Battery Service State**: `USB powered: true`, `status: 2 (BATTERY_STATUS_CHARGING)`

### Verified Scenarios on Hardware
1. **Cold Launch with Power Connected**:
   - Launched `com.cardashcam.app.debug/com.cardashcam.app.MainActivity`.
   - App synchronously queried `BatteryManager.EXTRA_PLUGGED` via sticky intent.
   - Initialized `AutoRecordingCoordinator`, detected `USB`, and automatically triggered recording:
     - HUD displayed: `SESSION: 3f48c847...`, `SEG #0`, `⚡ USB`, `● REC`.
     - Output confirmed active in `/sdcard/screen_p09_recording.png`.
2. **Disconnect Grace Period**:
   - Simulated power disconnect via ADB: `adb shell dumpsys battery unplug`.
   - UI immediately updated to show `🔋 Battery • ⏱️ Grace 30s` (yellow warning badge).
   - Video capture and preview continued streaming without dropping frames or cutting off the file (`/sdcard/screen_p09_unplugged.png`).
3. **Power Reconnection during Grace Period**:
   - Restored power via ADB: `adb shell dumpsys battery reset`.
   - Grace period timer immediately cancelled, HUD badge restored to `⚡ USB`, and recording continued seamlessly (`/sdcard/screen_p09_reconnected.png`).
4. **Manual Stop Override**:
   - Tapped "Stop" button while power remained connected.
   - Recording halted cleanly (`Segment #0 finalized`).
   - HUD badge displayed `⚡ USB • 🛑 Manual Stop` (red indicator).
   - Auto-recording was suppressed, confirming the manual stop override semantics (`/sdcard/screen_p09_manual_stop.png`).

---

## 4. Platform Limitations and Unverified Background Startup

- **Background Startup Limitation**:
  - While-in-use camera restrictions on Android 11+ (API 30+) and `ForegroundServiceStartNotAllowedException` on Android 12+ (API 31+) mean that an external power connection broadcast **cannot** legally start camera capture if the application has no visible window.
  - On physical Android 10 hardware, camera capture starts when the UI is visible or in the foreground service. Automatic unattended camera startup when the device screen is off and app is backgrounded is intentionally prevented to conform to Android security architecture.
