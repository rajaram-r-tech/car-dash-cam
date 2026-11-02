# Android Background Execution and Camera Restrictions (P08)

## 1. Overview of Platform Constraints

Capturing audio and video on modern Android systems is subject to stringent operating system privacy safeguards and battery management policies. An offline dashcam application must operate continuously while navigating between apps or when the device display is switched off, but it must strictly conform to Android platform rules regarding foreground services and camera hardware access.

---

## 2. Evolution of Platform Restrictions (API 28 to API 34+)

| Android Version | API Level | Key Platform Constraint & Privacy Enforcement | Impact on Dashcam Architecture |
| :--- | :--- | :--- | :--- |
| **Android 9** (Pie) | API 28 | **Camera Background Muting**: Camera service cuts off frame delivery to background apps without a foreground service. | Service must call `startForeground()` to maintain active camera frames. |
| **Android 10** (Q) | API 29 | **Foreground Service Types Introduced**: Camera and microphone access bound to foreground service lifecycle. | `android:foregroundServiceType="camera"` introduced. |
| **Android 11** (R) | API 30 | **While-In-Use Camera Restrictions**: Background apps cannot acquire camera access even if holding `CAMERA` permission unless a foreground service was started while the app was in the foreground. | App cannot start camera capture from arbitrary background execution. |
| **Android 12** (S) | API 31 | **Foreground Service Launch Restrictions**: Applications cannot start foreground services from the background, throwing `ForegroundServiceStartNotAllowedException`. | Recording start must be triggered while the app is in the visible foreground (activity visible or user action). |
| **Android 13** (T) | API 32/33 | **Notification Runtime Permission**: `POST_NOTIFICATIONS` is a runtime permission. Inability to post notifications does not halt the service, but user cannot see controls unless granted. | App requests `POST_NOTIFICATIONS` upfront before initiating recording. |
| **Android 14** (U) | API 34 | **Strict Foreground Service Types**: `FOREGROUND_SERVICE_CAMERA` permission required in manifest, and `startForeground()` must pass `FOREGROUND_SERVICE_TYPE_CAMERA`. | Runtime exception `MissingForegroundServiceTypeException` if omitted. |

---

## 3. While-In-Use Camera Permission Rules

Under Android 11+ (API 30+) and Android 12+ (API 31+):

1. **Foreground Acquisition Requirement**:
   An application can only start capturing camera frames if:
   - The application has an `Activity` in the `RESUMED` or `STARTED` state, OR
   - The application starts a foreground service of type `camera` **while** the application has an active visible window.
2. **Loss of Capability if Started in Background**:
   If an application attempts to call `startForegroundService()` from the background (e.g., from a broadcast receiver without an active UI or without an exemption), the platform throws `ForegroundServiceStartNotAllowedException`. Furthermore, even if the service starts, the Camera HAL treats the app as backgrounded and refuses camera device access with `CameraAccessException.CAMERA_DISABLED` or error callbacks.
3. **Continuation in Background**:
   Once camera capture is legitimately started while the app is in the foreground and a type-`camera` foreground service is active:
   - The user can press the Home button.
   - The user can switch to another app (e.g., Google Maps, Waze).
   - The device display can be turned off.
   - **Capture will continue uninterrupted** because the platform honors the ongoing foreground service session.

---

## 4. Policy Compliance and Anti-Patterns Avoided

To ensure stability, security, and Play Store compliance, the application adheres to strict architectural rules:

- **No Hidden APIs or Reflection**: We do not use internal Android framework calls or bypasses.
- **No Accessibility Service Abuse**: Accessibility services are strictly intended for users with disabilities; using them to maintain background camera recording violates Android security models and is prohibited.
- **No Uncontrolled Restart Loops**: If camera capture fails or the camera hardware is disconnected, the service transitions to `RecordingState.Error`, stops foreground execution, and releases hardware locks. It does not enter infinite restart loops.
- **No Deceptive Notification Practices**: The ongoing notification displays accurate, real-time status and provides a visible, direct user action to stop recording.

---

## 5. Device-Specific & OEM Nuances

During testing on physical hardware (e.g. Micromax IN 1b, Android 10 / API 29):
1. **Aggressive OEM Task Killers**: Some OEM variants (e.g. MediaTek DuraSpeed, Xiaomi MIUI, Samsung OneUI) enforce aggressive battery killers that terminate background services unless the app is added to the "Battery Optimization Ignore" list.
2. **Notification Importance Thresholds**: Notifications assigned `IMPORTANCE_LOW` are placed into a minimized silent drawer on lockscreens and pull-down menus. To maintain driver visibility and stop-control accessibility, `DashCamNotificationManager` utilizes `IMPORTANCE_DEFAULT`.
3. **Camera HAL Preemption**: If a higher-priority application (e.g., cellular Phone app or native Emergency SOS Camera) requests the camera device, the platform may preempt the dashcam. The dashcam's `ProductionRecordingEngine` detects this via the CameraX error callback, finalizes the active segment, and transitions cleanly to `RecordingState.Error`.
