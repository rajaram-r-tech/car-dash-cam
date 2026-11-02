# Project Foundation & Build Configuration

## Document Information
- **Document Version:** 1.0
- **Module:** P02 — Android Project Foundation and Build Configuration
- **Status:** Approved Baseline Established
- **Author:** Senior Android Build Engineer & Kotlin Architect

---

## 1. Project Structure Overview

The project is structured as a clean, single-module Android application foundation (`:app`) with disciplined package boundaries:

```
c:\Users\rajar\Documents\DashCam\
├── .gitignore                                 # Git ignore patterns for Android/Gradle/IDE
├── build.gradle.kts                           # Top-level build file
├── settings.gradle.kts                        # Plugin & dependency repositories, root project name
├── gradle.properties                          # JVM memory, parallel build, AndroidX, configuration cache
├── gradlew                                    # Unix Gradle wrapper script
├── gradlew.bat                                # Windows Gradle wrapper batch script
├── local.properties.example                   # SDK path configuration template
├── gradle\
│   ├── libs.versions.toml                     # Centralized Version Catalog
│   └── wrapper\
│       ├── gradle-wrapper.properties          # Gradle 8.9 distribution URL
│       └── gradle-wrapper.jar                 # Gradle Wrapper launcher binary
├── app\
│   ├── build.gradle.kts                       # Application build script (AGP 8.7.3, Kotlin 2.0.21, Compose)
│   ├── proguard-rules.pro                     # Proguard/R8 rules preserving Compose metadata
│   └── src\
│       ├── main\
│       │   ├── AndroidManifest.xml            # Minimal foundation manifest (Zero premature permissions)
│       │   ├── res\
│       │   │   ├── drawable\                  # Vector launcher background and foreground icons
│       │   │   ├── mipmap-anydpi-v26\         # Adaptive launcher icon references
│       │   │   ├── values\
│       │   │   │   ├── strings.xml            # Accessible UI string resources
│       │   │   │   ├── colors.xml             # High-contrast driver color palette
│       │   │   │   └── themes.xml             # Material theme definition
│       │   │   └── xml\
│       │   │       └── data_extraction_rules.xml # Zero cloud backup / offline rules
│       │   └── kotlin\com\cardashcam\app\
│       │       ├── MainActivity.kt            # Edge-to-edge entry point activity
│       │       ├── core\
│       │       │   ├── Constants.kt           # Centralized configuration and thresholds
│       │       │   └── Result.kt              # AppResult and AppError sealed domain contracts
│       │       └── ui\
│       │           ├── FoundationScreen.kt    # Glanceable driver foundation Compose screen
│       │           └── theme\
│       │               ├── Color.kt           # Compose color definitions
│       │               ├── Theme.kt           # CarDashCamTheme with status bar integration
│       │               └── Type.kt            # Accessible Material 3 typography
│       ├── test\kotlin\com\cardashcam\app\
│       │   └── FoundationUnitTest.kt          # Unit test validating constants and result contracts
│       └── androidTest\kotlin\com\cardashcam\app\
│           └── FoundationInstrumentedTest.kt  # Compose smoke test verifying UI launch
└── docs\
    └── architecture\
        ├── PROJECT_FOUNDATION.md              # (This document)
        └── BUILD_VALIDATION.md                # Build execution results and environment audit
```

---

## 2. Toolchain and Version Specifications

| Tool / Dependency | Selected Version | Rationale |
|:---|:---|:---|
| **Android Gradle Plugin (AGP)** | `8.7.3` | Stable release supporting Android 15 (API 35), Java 17 toolchain, and Gradle 8.9+. |
| **Gradle** | `8.9` | Optimal compatibility with AGP 8.7.x, configuration caching, and Java 17/21 daemons. |
| **Kotlin** | `2.0.21` | Modern K2 compiler with unified Compose compiler plugin. |
| **Compose Compiler Plugin** | `org.jetbrains.kotlin.plugin.compose` | Built into Kotlin 2.0+; eliminates external Compose compiler version mismatches. |
| **Compose BOM** | `2024.11.00` | Coordinated, mutually compatible Compose UI and Material 3 library dependencies. |
| **Compile SDK (`compileSdk`)** | `35` (Android 15) | Required for modern Android platform APIs, foreground service declarations, and MediaStore. |
| **Target SDK (`targetSdk`)** | `35` (Android 15) | Ensures compatibility with current Google Play requirements and Android platform policies. |
| **Minimum SDK (`minSdk`)** | `29` (Android 10) | Approved provisional baseline; provides Scoped Storage, MediaStore, and thermal status listeners. |
| **Java Toolchain Target** | `Java 17` | Standard enterprise target for Android development. |
| **Application ID / Namespace** | `com.cardashcam.app` | Neutral, centralized application identifier. |

---

## 3. Dependency Inventory & Rationale

All dependencies are defined in `gradle/libs.versions.toml` and referenced via type-safe accessors in `app/build.gradle.kts`:

| Dependency Group | Artifact Name | Purpose in Foundation |
|:---|:---|:---|
| `androidx.core` | `core-ktx:1.15.0` | Kotlin extensions for Android framework classes. |
| `androidx.lifecycle` | `lifecycle-runtime-ktx:2.8.7` | Coroutine scope integration with Android component lifecycles. |
| `androidx.activity` | `activity-compose:1.9.3` | Integration between ComponentActivity and Jetpack Compose (`setContent`). |
| `androidx.compose.ui` | `ui`, `ui-graphics`, `ui-tooling-preview` | Core declarative rendering pipeline and preview tooling. |
| `androidx.compose.material3` | `material3` | Material 3 components (Scaffold, Card, Text) with high-contrast driver theming. |
| `junit` | `junit:4.13.2` | Core JVM unit testing framework. |
| `androidx.test.ext` | `junit:1.2.1` | AndroidX test runners for instrumentation testing. |
| `androidx.test.espresso` | `espresso-core:3.6.1` | Low-level event synchronization for UI instrumentation tests. |
| `androidx.compose.ui` | `ui-test-junit4` | Compose rule for testing composables in instrumentation tests. |

> [!NOTE]
> **Disciplined Dependency Policy:**
> Per Step 7, no CameraX, MediaCodec wrappers, Room, DataStore, or Dependency Injection frameworks were added in this foundation step. They will be introduced incrementally in their respective functional modules (P03, P04, P06).

---

## 4. Standard Build, Test, and Verification Commands

The following commands represent the canonical verification entry points for local developers and CI environments:

```bash
# 1. Assemble debug APK
./gradlew assembleDebug

# 2. Run unit tests
./gradlew testDebugUnitTest

# 3. Run Android Lint static analysis
./gradlew lintDebug

# 4. Comprehensive verification (build, unit test, and lint check)
./gradlew check

# 5. Run connected instrumentation tests (requires connected device or running emulator)
./gradlew connectedDebugAndroidTest
```
*(On Windows cmd/powershell, replace `./gradlew` with `gradlew.bat`)*

---

## 5. Security, Permissions, and Manifest Integrity

- **No Network Permission:** The `INTERNET` permission is strictly omitted. The app cannot make outbound network connections.
- **No Premature Permissions:** No `CAMERA`, `RECORD_AUDIO`, `ACCESS_FINE_LOCATION`, `POST_NOTIFICATIONS`, or `FOREGROUND_SERVICE` permissions are declared in the foundation manifest. Each will be introduced in the specific module where its runtime prompt and usage are implemented.
- **Data Extraction & Backup Rules:** Backup is explicitly disabled via `android:allowBackup="false"` and `res/xml/data_extraction_rules.xml` to prevent unauthorized extraction of local video recordings or diagnostic logs.
