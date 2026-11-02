# Foreground Recording Service Architecture (P08)

## 1. Overview and Purpose

In an automotive dashcam application, recording must continue uninterrupted when the user switches apps, returns to the home screen, or locks/turns off the device display. Under Android platform power-management and background execution restrictions, background camera capture is strictly forbidden unless coordinated through a dedicated Android **Foreground Service** configured with the appropriate foreground service type.

`RecordingForegroundService` is the single Android framework component responsible for holding the active recording session in the foreground, displaying persistent system notifications, binding process lifetime to the ongoing capture, and safely coordinating session termination.

---

## 2. Component Ownership and Architecture

```mermaid
graph TD
    UI[MainActivity / EngineDemoScreen] -->|startService Intent| FGS[RecordingForegroundService]
    Notification[System Notification Bar] -->|Stop Action PendingIntent| FGS
    
    subgraph Service Ownership Boundary
        FGS -->|Manages Lifecycle| Engine[ProductionRecordingEngine]
        FGS -->|Maintains Channel & Alerts| NotifMgr[DashCamNotificationManager]
    end
    
    subgraph Engine Domain & Hardware
        Engine -->|Coordinates Capture| Pipeline[CameraX / Mock CapturePipeline]
        Engine -->|Rotates Segments| Rotator[SegmentRotator]
        Engine -->|Stores & Prunes| Storage[LocalStorageSubsystem]
    end
    
    Engine -.->|StateFlow updates| FGS
    FGS -.->|Updates Notification| NotifMgr
    FGS -.->|serviceState StateFlow| UI
```

### Strict Ownership Boundaries
1. **Single Camera Owner**: The Android framework allows only one active camera client at any time. `RecordingForegroundService` delegates camera ownership strictly to `ProductionRecordingEngine`, ensuring no competing capture sessions exist.
2. **Thin Service Lifecycle Layer**: `RecordingForegroundService` contains no camera codec logic, rotation policies, or file muxer commands. All business logic and domain state transitions remain isolated in `ProductionRecordingEngine` and the state machine.
3. **Synchronization**: The service collects `engine.state` via Kotlin coroutines within its `lifecycleScope` and synchronously mirrors state into `serviceState` and `DashCamNotificationManager`.

---

## 3. Service Lifecycle and Transitions

`RecordingForegroundService` extends `androidx.lifecycle.LifecycleService` to provide structured coroutine lifecycles and lifecycle-aware state handling.

### Command Actions
- `ACTION_START`: Initiates a new recording session if the service is currently idle. If already recording, the duplicate start request is logged and safely ignored without restarting or dropping frames.
- `ACTION_STOP`: Finalizes active recording, stops foreground mode, dismisses ongoing notifications, and calls `stopSelf()`.
- `ACTION_ROTATE`: Manually requests segment rotation on the active engine.

```mermaid
sequenceDiagram
    autonumber
    actor User as User / Activity
    participant FGS as RecordingForegroundService
    participant Notif as DashCamNotificationManager
    participant Engine as ProductionRecordingEngine

    User->>FGS: ContextCompat.startForegroundService(ACTION_START)
    activate FGS
    FGS->>Notif: createInitialNotification()
    FGS->>FGS: startForeground(NOTIFICATION_ID, notif, TYPE_CAMERA)
    FGS->>Engine: startRecording(config)
    Engine-->>FGS: StateFlow.emit(RecordingState.Recording)
    FGS->>Notif: updateNotification(Recording)
    
    Note over FGS,Engine: Recording continuous in background / screen off
    
    User->>FGS: sendStopIntent() or Notification Stop Action
    FGS->>Engine: stopRecording(USER_REQUESTED)
    Engine-->>FGS: StateFlow.emit(RecordingState.Idle)
    FGS->>FGS: stopForeground(STOP_FOREGROUND_REMOVE)
    FGS->>FGS: stopSelf()
    deactivate FGS
```

---

## 4. Manifest Declaration and Permissions

### Manifest Entry
In `app/src/main/AndroidManifest.xml`:
```xml
<!-- Foreground Service Permissions -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CAMERA" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<application ...>
    <service
        android:name=".service.RecordingForegroundService"
        android:exported="false"
        android:foregroundServiceType="camera" />
</application>
```

### Target SDK Compliance (API 34 / Android 14)
1. **`FOREGROUND_SERVICE_CAMERA`**: Android 14 requires specifying the concrete service type. Starting a foreground service of type `camera` without declaring `android:foregroundServiceType="camera"` in the manifest and passing `ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA` to `startForeground()` results in a fatal `MissingForegroundServiceTypeException`.
2. **`POST_NOTIFICATIONS`**: Android 13+ (API 33+) requires runtime permission to display notifications. On earlier Android versions (API 29–32), notifications are enabled upon app installation.
3. **`android:exported="false"`**: Protects the service from arbitrary external intent invocation by malicious third-party applications on the device.

---

## 5. Notification Architecture and State Truthfulness

The notification is managed by `DashCamNotificationManager`:

- **Channel ID**: `dashcam_recording_channel_v2`
- **Importance**: `NotificationManager.IMPORTANCE_DEFAULT` (ensuring prominent visibility on Android 10+ lockscreens and notification shade, rather than minimized in silent tray).
- **Ongoing Flag**: Set to `true` while capturing, preventing accidental user dismissal while the camera is active.
- **Content Intent**: Deep-links back to `MainActivity` with `FLAG_ACTIVITY_SINGLE_TOP`.
- **Stop Action**: `PendingIntent.getService` triggering `ACTION_STOP` directly from the notification tray.

### Dynamic Truthful Notification States
The notification text dynamically and truthfully mirrors the underlying `RecordingState`:
- **`Recording`**: `"Recording active • Session <short-id> • Segment #<seq>"`
- **`RotatingSegment`**: `"Rotating segment #<seq>..."`
- **`Preparing`**: `"Initializing camera and encoder..."`
- **`Stopping`**: `"Finalizing active segment..."`
- **`Error`**: `"Recording stopped: <error description>"`

The notification never reports active recording if the underlying encoder or camera pipeline has encountered a fatal error.

---

## 6. Interruptions, Recents Swiping, and Recovery

### Swipe-to-Dismiss in Recents (`onTaskRemoved`)
When a user swipes the application away from the Android Recent Tasks list:
1. Android invokes `Service.onTaskRemoved(rootIntent)`.
2. `RecordingForegroundService` intercepts this callback:
   - Launches a supervised coroutine on `lifecycleScope`.
   - Issues `engine.stopRecording(StopReason.USER_REQUESTED)` to flush the video muxer and write the trailing MP4 `moov` atom.
   - Invokes `stopForeground(STOP_FOREGROUND_REMOVE)` and `stopSelf()`.
3. This guarantees that swiping the app does not orphan an open MP4 file handle or corrupt the active segment.

### Stale Callbacks and Re-entrancy
- All service commands (`ACTION_START`, `ACTION_STOP`, `ACTION_ROTATE`) verify the active session UUID against incoming requests.
- Asynchronous errors emitted by the camera subsystem after the service has initiated shutdown cannot trigger a secondary crash or overwrite a clean `Idle` termination state.
