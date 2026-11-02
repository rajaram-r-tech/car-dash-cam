# Settings and Configuration (P13)

## 1. Overview and Architecture

The Settings and Configuration module provides a dedicated user settings screen and centralized local preference persistence for the Android Dashcam application. Settings allow users to configure video recording quality, segment rotation duration, loop recording retention quotas, power-triggered automatic recording, and optional audio capture.

All settings are stored locally on the device using Android's persistent preferences. No backend, cloud sync, account, analytics, or network connection is required.

```
+--------------------------------------------------------------+
|                         SettingsScreen                       |
|   (Video & Quality | Storage & Retention | Power Automation) |
+--------------------------------------------------------------+
                                |
                                v
+--------------------------------------------------------------+
|                      SettingsStateHolder                     |
|           (Validates bounds, formats UI telemetry)           |
+--------------------------------------------------------------+
                                |
                                v
+--------------------------------------------------------------+
|             SharedPreferencesSettingsRepository              |
|        - Reactive StateFlow<DashCamSettings>                 |
|        - Implements AutoRecordingPreferences                 |
|        - Atomic, validated, sanitized persistence            |
+--------------------------------------------------------------+
          |                      |                     |
          v                      v                     v
+------------------+   +-------------------+   +--------------------+
| RecordingEngine  |   | AutoRecording-    |   | LoopRecording-     |
| (Resolution, FPS,|   | Coordinator       |   | Manager            |
| Duration, Audio) |   | (Power, Grace Sec)|   | (Loop on/off, Quota|
+------------------+   +-------------------+   +--------------------+
```

---

## 2. Available Settings, Defaults, and Lifecycles

| Setting | Default | Supported Options | Lifecycle / Effective Point |
|---|---|---|---|
| **Resolution** | `1080p FHD` (1920x1080) | `1080p FHD`, `720p HD` | Next recording session or segment rotation boundary |
| **Frame Rate** | `30 FPS` | `24 FPS`, `30 FPS`, `60 FPS` | Next recording session (hardware codec constraint) |
| **Segment Duration** | `3 minutes` (180s) | `1m`, `3m`, `5m`, `10m` | Next segment rotation boundary |
| **Audio Recording** | `Disabled` (`false`) | `Enabled`, `Disabled` | Next recording session or segment boundary (subject to `RECORD_AUDIO` permission) |
| **Loop Recording** | `Enabled` (`true`) | `Enabled`, `Disabled` | Immediately. When disabled, FIFO automatic deletion is suspended |
| **Storage Quota** | `10 GB` | `5 GB`, `10 GB`, `20 GB`, `50 GB` | Immediately affects retention headroom calculation |
| **Auto-Recording** | `Enabled` (`true`) | `Enabled`, `Disabled` | Immediately checked by `AutoRecordingCoordinator` on power connection |
| **Disconnect Stop Delay** | `30 seconds` | `0s (Immediate)`, `15s`, `30s`, `60s` | Active grace period timer on charger disconnect |

---

## 3. Application Timing: Immediate vs. Deferred

1. **Applied Immediately:**
   - **Auto-Recording Enabled/Disabled:** Instantly enables or inhibits automatic recording start upon power events.
   - **Disconnect Stop Delay:** Immediately updates the grace period countdown used when external power is removed.
   - **Loop Recording Toggle:** Immediately suspends or resumes FIFO loop cleanup in `LoopRecordingManager`.
   - **Storage Quota:** Immediately updates the storage threshold against which current managed footage is evaluated.

2. **Applied at Next Segment or Recording Session:**
   - **Video Resolution & Frame Rate:** CameraX hardware capture sessions and MediaCodec encoders are locked to surface dimensions during active writing. Reconfiguration occurs safely at segment boundaries or upon starting a new session.
   - **Segment Duration:** Applied to the countdown timer for the subsequent segment rotation.
   - **Audio Recording:** Applied when the next video segment is initialized and prepared with MediaMuxer.

---

## 4. Hardware and Android Platform Compatibility

### 4.1 Camera and Quality Fallbacks
- Not all Android devices support 1080p @ 60 FPS or front/back dual streams.
- `CameraXCapturePipeline` utilizes `QualitySelector.fromOrderedList` with `FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)`. If 1080p is unavailable on low-end hardware, CameraX automatically falls back to 720p or SD rather than crashing.

### 4.2 Audio Permission Safety
- Audio capture requires the runtime `android.permission.RECORD_AUDIO`.
- If the user enables audio in Settings without granting microphone permissions, the app displays a runtime permission request.
- If denied, the recording engine safely falls back to video-only capture without throwing exceptions or corrupting video recordings.

### 4.3 Android Background and Power Restrictions
- Automatic recording on charger connection is governed by Android OS camera background restrictions.
- In Android 11+, background services cannot open the camera unless the application is in the foreground, holds a visible activity, or qualifies for device-specific exemptions. The UI explicitly alerts the user to these platform constraints.

---

## 5. Storage and Retention Interaction

- **Preservation Invariant:** Changing settings **never** deletes existing recordings.
- **Protection Priority:** User-configured storage rules **never** override protected footage.
- **Loop Recording Disablement:**
  - When loop recording is turned **OFF**, `LoopRecordingManager` stops automatic deletion of old clips.
  - If storage runs out while loop recording is disabled, recording halts with `AppError.StorageFull` rather than deleting any existing recordings.

---

## 6. Deferred Settings and Rationales

- **Cloud Backup / Auto-Upload:** Deferred permanently. Strict offline privacy architecture; no network calls or cloud accounts permitted.
- **Sensor / Accelerometer Crash Sensitivity:** Deferred per project constraints prohibiting uncalibrated heuristic crash detection.
- **Custom Bitrate Adjustment:** Deferred; CameraX Quality profiles automatically optimize bitrates for device hardware encoders.
