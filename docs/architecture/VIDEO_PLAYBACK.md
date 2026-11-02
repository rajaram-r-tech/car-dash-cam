# Architecture Document: Video Playback Subsystem (P11)

## 1. Overview & Playback Strategy

The Video Playback subsystem provides an integrated, offline playback experience for dashcam video segments. It is built to operate reliably on automotive phone mounts and handle varying screen sizes and orientations.

### Architectural Decision: Native Android `MediaPlayer` with `SurfaceView`
- **Zero Third-Party Overhead**: Uses Android's built-in `android.media.MediaPlayer` and `SurfaceView`. Requires zero external binary dependencies, minimizing APK footprint and avoiding native library conflicts.
- **Hardware Decoding**: `SurfaceView` renders directly to a dedicated compositor surface, bypassing the View hierarchy and minimizing GPU composition overhead.
- **Streaming Execution**: Media is read incrementally from the local filesystem path via file descriptor; the video is **never** buffered entirely into memory.
- **Recording Pipeline Independence**: Playback runs in a separate process/pipeline from the CameraX recording engine. Playback actions (start, pause, seek, stop) have zero impact on background dashcam recording.

---

## 2. Playback Lifecycle & State Machine

The playback lifecycle is managed by [VideoPlayerStateHolder](file:///c:/Users/rajar/Documents/DashCam/app/src/main/kotlin/com/cardashcam/app/ui/player/VideoPlayerStateHolder.kt) and rendered by [VideoPlayerScreen](file:///c:/Users/rajar/Documents/DashCam/app/src/main/kotlin/com/cardashcam/app/ui/player/VideoPlayerScreen.kt):

```
       +-----------------------+
       |     Initializing      |  (File existence & length verification)
       +-----------+-----------+
                   |
                   v
       +-----------------------+
       |    PreparingAsync     |  (SurfaceHolder attached & setDisplay)
       +-----------+-----------+
                   |
       +-----------+-----------+
       |                       |
       v                       v
+--------------+       +---------------+
| Prepared/Play|       | Error/Corrupt |  (File unreadable, 0-byte, corrupt)
+------+-------+       +---------------+
       |                       |
       +-----------+           v
       |           |   [Show Error Banner]
       v           v
+--------------+ +-------------+
|   Playing    | |   Paused    |  <---> [Seek Slider Scrubbing]
+------+-------+ +------+------+
       |                |
       +--------+-------+
                |
                v
       +----------------+
       |   Completed    |  (Auto-stop progress ticker, rewind on replay)
       +----------------+
```

---

## 3. UI Controls and Scrubber Mechanics

### 3.1 Glanceable Controls
- **Immersive Overlay**: Tapping anywhere on the video player surface toggles HUD visibility with smooth alpha transitions (`fadeIn`/`fadeOut`).
- **Center Action Button**: Large 72dp semi-transparent circle button with play/pause icons.
- **Top Bar**: Displays back navigation (←) and segment filename with resolution metadata.
- **Bottom Scrubber**:
  - Current elapsed position (`mm:ss`, cyan monospace font).
  - Total segment duration (`mm:ss`, slate monospace font).
  - Material 3 `Slider` enabling frame-accurate scrubbing across the clip.

### 3.2 Progress Ticker
- A dedicated coroutine ticker samples `mediaPlayer.currentPosition` every 250ms while `isPlaying == true`.
- When seeking, the player invokes `seekTo(positionMs.toInt())` and updates `currentPositionMs` synchronously.
- When reaching clip completion, `setOnCompletionListener` sets `isPlaying = false`, resets progress ticker, and positions current time to `durationMs`. Re-pressing Play seeks back to `0` and starts playback smoothly.

---

## 4. Error Handling and Resource Reclamation

### 4.1 Missing or Corrupt Media Handling
- Prior to player initialization, `File.exists()` and `File.length() > 0` are evaluated.
- If the file was deleted externally or is corrupt, `setOnErrorListener` intercepts error codes `what` and `extra`, cancels ticker jobs, and displays an actionable card:
  *"Playback failed. File may be corrupted or format is unsupported."*
- A "Back to Library" CTA allows safe exit without application crashes.

### 4.2 Lifecycle Resource Cleanup
- `VideoPlayerScreen` wraps the state holder in a `DisposableEffect`:
  ```kotlin
  DisposableEffect(stateHolder) {
      onDispose {
          stateHolder.release()
      }
  }
  ```
- `release()` halts progress polling, stops playback, resets the `MediaPlayer`, releases underlying hardware codecs, and nullifies the instance.
- Leaving the screen (via back button, Android system back, or navigation) immediately releases all player resources.
