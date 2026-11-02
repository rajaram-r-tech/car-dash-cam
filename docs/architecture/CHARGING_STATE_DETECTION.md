# Charging State Detection Architecture (P09)

## 1. Overview and Design Objectives

In an automotive dashcam, automatic recording initiation and shutdown are tied to the vehicle's ignition and power state. When the driver starts the car, the 12V auxiliary/cigarette adapter or USB port supplies power to the smartphone mount, signalling the app to evaluate and initiate recording. Conversely, when the engine shuts off, power cut-off triggers a controlled termination after a safety grace period.

To achieve robust detection across thousands of Android devices and OEM power profiles, the charging detection layer must:
1. Distinguish between actual external power supply and battery percentage level changes.
2. Provide both event-driven reactive updates and synchronous queries for lifecycle reconciliation.
3. Be immune to duplicate, delayed, or out-of-order platform broadcasts.
4. Consume minimal CPU and battery without polling loops.
5. Remain strictly decoupled from camera capture, media muxers, and UI layers.

---

## 2. Android Battery APIs and Event Mechanics

```mermaid
graph TD
    System[Android OS Battery Service] -->|Sticky Broadcast| BatteryChanged[Intent.ACTION_BATTERY_CHANGED]
    System -->|Dynamic Broadcast| PowerConnected[Intent.ACTION_POWER_CONNECTED]
    System -->|Dynamic Broadcast| PowerDisconnected[Intent.ACTION_POWER_DISCONNECTED]
    
    subgraph AndroidChargingStateDetector
        Receiver[BroadcastReceiver] -->|Triggers On Receive| QueryAuthoritative[queryCurrentStatus]
        BatteryChanged -.->|Queried Synchronously| QueryAuthoritative
        QueryAuthoritative -->|Inspects EXTRA_PLUGGED| StateFlow[_chargingStatus StateFlow]
    end
    
    StateFlow -->|Emits ChargingStatus| Coordinator[AutoRecordingCoordinator]
```

### Evaluated System Broadcasts
1. **`Intent.ACTION_POWER_CONNECTED`**: Dispatched by the Android system when external power is physically coupled to the device.
2. **`Intent.ACTION_POWER_DISCONNECTED`**: Dispatched when external power is physically uncoupled.
3. **`Intent.ACTION_BATTERY_CHANGED`**: A system-managed **sticky broadcast**. It contains real-time extras describing charger type, battery voltage, temperature, and charging health.

### Synchronous Query vs. Historical Broadcasts
Relying exclusively on asynchronous broadcasts creates race conditions during cold app startup, activity recreation, or process restart: if the broadcast was dispatched before the receiver was registered, the app would miss the power state.

`AndroidChargingStateDetector` solves this by synchronously inspecting the sticky battery intent upon startup and whenever an event occurs:
```kotlin
val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
val batteryIntent = context.registerReceiver(null, filter)
val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
val isConnected = plugged > 0
```
Passing `null` as the receiver to `registerReceiver` synchronously returns the current sticky `Intent` without registering an active receiver or creating resource leaks.

### Power Source Classification
`BatteryManager.EXTRA_PLUGGED` provides the exact power source:
- `BatteryManager.BATTERY_PLUGGED_AC` → `PowerSource.AC`
- `BatteryManager.BATTERY_PLUGGED_USB` → `PowerSource.USB`
- `BatteryManager.BATTERY_PLUGGED_WIRELESS` → `PowerSource.WIRELESS`
- `plugged > 0` (Dock or proprietary charger) → `PowerSource.OTHER`
- `plugged <= 0` → `PowerSource.NONE` (`isConnected = false`)

---

## 3. Platform Limitations and Background Execution

1. **Broadcast Delivery under Background Execution (Android 8.0+ / API 26+)**:
   - `Intent.ACTION_POWER_CONNECTED` and `Intent.ACTION_POWER_DISCONNECTED` are on the platform's broadcast exemption list, but manifest-declared implicit broadcast receivers are discouraged or restricted on modern Android.
   - `AndroidChargingStateDetector` registers its receiver dynamically via context while the application or service is active.
   - On Android 13+ (API 33+), receivers are registered with `Context.RECEIVER_NOT_EXPORTED` to prevent cross-app intent spoofing.
2. **Physical Flapping & Bumpy Drives**:
   - Vehicle 12V cigarette lighter sockets or worn USB cables frequently suffer from intermittent electrical contact when driving over bumps.
   - The detector filters rapid disconnect/reconnect cycles by immediately re-reading the authoritative sticky battery state, preventing erratic state jitter.
