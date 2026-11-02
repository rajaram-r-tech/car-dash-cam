# Automatic Recording Policy Architecture (P09)

## 1. Overview and Core Policy Rules

`AutoRecordingCoordinator` coordinates the automated recording lifecycle based on charging status, user preferences, safety grace periods, and Android platform execution permissions.

```mermaid
stateDiagram-v2
    [*] --> Idle: Cold Start / Initial State
    
    Idle --> EvaluatingStart: Power Connected & Auto-Record Enabled
    
    state EvaluatingStart {
        [*] --> CheckPermissions
        CheckPermissions --> Blocked: Prohibited (Background / No Permission / Manual Override)
        CheckPermissions --> Permitted: Allowed (Foreground + Camera Granted)
    }
    
    Blocked --> Idle: Record Blocked Reason & Notify UI
    Permitted --> Recording: StartCommand(trigger = POWER_CONNECTED)
    
    state Recording {
        [*] --> ActiveCapture
    }
    
    Recording --> GracePeriod: Power Disconnected
    
    state GracePeriod {
        [*] --> TimerRunning30s
        TimerRunning30s --> Cancelled: Power Reconnected
        TimerRunning30s --> Expired: Timer Reaches 0s
    }
    
    Cancelled --> Recording: Resume Normal Capture
    Expired --> Stopping: StopCommand(reason = POWER_DISCONNECTED)
    
    Recording --> Idle: User Manual Stop (Sets Manual Override)
    Stopping --> Idle: Finalize Segment & Flush MP4
```

---

## 2. Policy State Transitions and Invariants

### 1. Power Connection (Auto-Start)
- **Condition**: External power connects (`isConnected == true`) and `isAutoRecordingEnabled == true`.
- **Duplicate Prevention**: If recording is already in `Recording`, `Preparing`, or `RotatingSegment`, the connect event is safely ignored without creating competing sessions or dropping frames.
- **Manual Override Check**: If the user previously tapped "Stop" during the active power session, auto-start is blocked until a physical disconnect/reconnect power cycle occurs.
- **Platform Capability Verification**: `CameraStartPermissionChecker` checks if camera startup is legally permitted at this moment. If permitted, `recordingController.startRecording(RecordingTrigger.POWER_CONNECTED, ...)` is invoked.

### 2. Disconnect Grace Period
- **Default Duration**: 30 seconds (configurable via `AutoRecordingPreferences.disconnectGracePeriodSeconds`).
- **Rationale**: When driving, momentary power interruptions (e.g. car engine crank, start-stop battery cycling, or bumpy 12V socket contact) must not abort ongoing dashcam recording.
- **Cancellation**: If power reconnects while the grace timer is running, the timer is immediately cancelled, and the ongoing recording continues seamlessly.
- **Controlled Stop on Expiry**: If the grace period elapses without power restoration, the coordinator issues `recordingController.stopRecording(StopReason.POWER_DISCONNECTED)`.
- **Stale Timer Protection**: The scheduled grace task records the active session ID. If the session changed or completed before the timer fires, the stale task aborts safely.

### 3. User Manual Stop Override Semantics
- **The Problem**: If a driver manually stops recording while the car is still running (power continuously connected), a naive automation policy would immediately re-detect power and start recording again, frustrating the user.
- **The Solution**: When the user explicitly commands a stop (via UI button or notification action), the policy sets `isManualStopOverrideActive = true`.
- **Resumption Semantics**: Automatic recording remains suppressed until:
  1. External power is disconnected and subsequently reconnected (the start of a new trip/drive).
  2. The user explicitly presses the "Start" button in the UI.
  3. The user toggles the "Auto-Record on Power" preference.

### 4. Engine Error Handling & Anti-Looping Invariant
- If camera capture fails due to hardware disconnection or sensor contention, the engine emits `RecordingState.Error`.
- `AutoRecordingCoordinator` catches this error, records `lastBlockedReason = BlockedStartReason.EngineInErrorState(...)`, and **does not enter a retry loop**. It requires user acknowledgment or a power cycle before re-evaluating.

---

## 3. Android Background Execution Restrictions

### Power Detection vs. Camera Startup Permission
Detecting a battery broadcast **does not** grant an application permission to launch camera recording from the background:

| Platform Level | Rule & Enforcement | Coordinator Behavior |
| :--- | :--- | :--- |
| **Android 11+ (API 30+)** | **While-in-Use Camera**: The Camera HAL mutes frame delivery to background apps without an active foreground UI window at start. | If app is in background, `BlockedStartReason.AppInBackground` is set; camera startup is withheld. |
| **Android 12+ (API 31+)** | **FGS Background Start Ban**: `ForegroundServiceStartNotAllowedException` thrown if service is started from background without exemption. | FGS launch is avoided from arbitrary background battery receiver. |
| **Android 14+ (API 34+)** | **Strict Service Type**: Manifest and runtime must supply `FOREGROUND_SERVICE_TYPE_CAMERA`. | Handled by P08 service layer. |

### Prohibited Workarounds Avoided
In accordance with `docs/PROJECT_RULES.md`:
- We do **not** use accessibility services or background activity launches to force camera capture.
- We do **not** use wake-locks to force screens on without user action.
- When power connects while the app is backgrounded, the coordinator marks `AppInBackground` and allows the application layer to post an actionable notification (e.g., *"Car power connected. Open CarDashCam to start recording"*).

---

## 4. Persisted User Preferences

Managed by `AutoRecordingPreferences` and implemented via `SharedPreferencesAutoRecordingPreferences`:
1. `key_auto_recording_enabled`: Boolean (default: `true`).
2. `key_grace_period_seconds`: Integer (default: `30`, range: `0` to `300`).
3. `key_manual_stop_override`: Boolean (persisted state surviving configuration changes).
