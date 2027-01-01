# MiniPic

[![Android CI](https://github.com/Mooncyer/MiniPic/actions/workflows/android.yml/badge.svg)](https://github.com/Mooncyer/MiniPic/actions/workflows/android.yml)
[![License: AGPL-3.0-only](https://img.shields.io/badge/License-AGPL--3.0--only-blue.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Mooncyer/MiniPic?display_name=tag)](https://github.com/Mooncyer/MiniPic/releases)

MiniPic is a native gallery and comic reader built for Android smartwatches using the [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI) full-stack framework, primarily targeting OPPO Watch OWW211. It supports local image browsing, zooming, continuous manga reading, rotary crown scrolling/zooming, and English/Chinese localization.

[中文 README](README.md) · [Technical Notes](docs/maintenance/TECHNICAL.md) · [Development Status](docs/maintenance/DEVELOPMENT_STATUS.md) · [Releasing](docs/maintenance/RELEASING.md)

## Highlights

- **Standard-Permission Startup & Tiered Storage**: Uses `READ_MEDIA_IMAGES` (API 33+) / `READ_MEDIA_VISUAL_USER_SELECTED` (API 34+) / `READ_EXTERNAL_STORAGE` (API ≤32) + `MediaStore` for regular gallery scanning and browsing. `MANAGE_EXTERNAL_STORAGE` is demoted to a strictly optional enhancement for hidden/`.nomedia` scanning, empty album edits, and dotfile atomic renames, with an explicit UI tip and copyable ADB command for watches missing the system permission screen.
- **Gallery, Albums & External Delete Classification**: Supports JPG/JPEG/PNG/WebP/GIF, pinned albums, 6-state sorting, long-press rename/hide/move to Pictures/delete, and `ACTION_VIEW` viewing. External deletions classify `MediaStore` (API 30+ `createDeleteRequest()` / API 29 `RecoverableSecurityException`), `SAF` (`DocumentsContract.deleteDocument()`), writable `file://`, and read-only `FileProvider` (disabling delete and move with a clear reason).
- **Single-Image Viewer & Continuous Manga Mode**: EXIF orientation handling, tiled region decoding, parallel prefetch with immediate placeholder switching, vertical page-swipe threshold `(height * 0.20f).coerceIn(36dp, 64dp)` with `320 dp/s` fling and reverse cancellation, and natural-ordered manga mode with a `24 MiB` bitmap budget and resume progress.
- **Watch Full-Stack & Predictive Back to Home**: Adopts `MiniSwipeBackLayout`, `MiniBackDispatcher`, `MiniHomeExit` (`removeTask = true`), `MiniWindowBars`, `MiniDialogHost`, `MiniDialogSwipe`, `MiniScrollState`, `MiniThemeHelper`, `MiniMotionSwitchRow`, `MiniHaptics`, translucent window themes (dropping fixed portrait orientation for API 26+ compatibility), and new XML adaptive launcher icons.
- **Crown Dispatch & Progressive Settings**: Drops removed `CrownMode.OPPO` and viewer `AXIS_HSCROLL` fallback, adopting `MiniUI 0.2.3-Beta` `CrownDispatcher` (`STANDARD` / `VERTICAL_WHEEL` / `ROTARY_ENCODER`). Reorganizes Settings into progressive subpages with in-app language switching, storage guidance, and zero-network `ACTION_VIEW` update checking.
- **Performance & Lifecycle Governance**: Routes durable file writes through process-scoped `AppExecutors.submitWrite`, trims non-essential detail/manga caches and pending cold decodes in `onStop()` / `onTrimMemory()`, and removes empty tasks on explicit exit.

## Download & Install

Download the signed APK and `SHA256SUMS.txt` from [GitHub Releases](https://github.com/Mooncyer/MiniPic/releases/latest) (no ABI splits are published unless necessary; APKs are named like `MiniPic-v0.2.0.apk`, or `MiniPic-v0.2.0-armeabi-v7a.apk` if split):

```bash
sha256sum -c SHA256SUMS.txt
adb install -r MiniPic-v0.2.2-Beta.apk
```

To grant optional all-files access on watches lacking a system permission page (for hidden/`.nomedia` scanning, raw folder edits, and dotfile renames):

```bash
adb shell appops set mini.pic MANAGE_EXTERNAL_STORAGE allow
```

## Permissions & Privacy

- **Zero network**: Requests no `INTERNET` permission, no accounts, no ads, and no telemetry. "Check for updates" opens the Releases URL in the system browser.
- **No all-files requirement for core flows**: Standard media permissions + `MediaStore` cover browsing, viewing, and copying.
- `MANAGE_EXTERNAL_STORAGE` is strictly optional for advanced folder/visibility operations.

## Stack & Requirements

| Item | Value |
| --- | --- |
| Application ID | `mini.pic` |
| Version | `0.2.2-Beta` (`versionCode=26`) |
| UI Framework | [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI) (vendored Maven ZIP + SHA-256 verified) |
| Min / Target / Compile SDK | API 23 / API 35 / API 36 |
| Packaging | Single APK (no ABI split, no native `.so`) |
| Toolchain | Kotlin `2.5.0`, AGP `9.5.3`, Gradle `9.9.4`, JDK 17+ |
| Runtime Dependencies | Zero `androidx.*` (custom `AlbumGridView`, `ExifOrientation`) |

## Build From Source

`android/gradle/miniui-0.2.3-Beta-maven.zip` bundles `MiniUI 0.2.3-Beta` and Gradle verifies its SHA-256 before extraction:

```bash
cd android
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Use `gradlew.bat` on Windows PowerShell. See [Releasing](docs/maintenance/RELEASING.md) for signed Release builds via `MINIPIC_KEYSTORE_PROPERTIES`.

## Repository Layout

| Path | Purpose |
| --- | --- |
| [`android/app/src/main/`](android/app/src/main/) | Native Kotlin View source, Manifest, resources, and XML adaptive icons |
| [`android/app/src/strings/`](android/app/src/strings/) | Bilingual UI string source (compiled into deflated `assets/s.bin`) |
| [`android/app/src/test/`](android/app/src/test/) | 90 JVM unit tests |
| [`android/app/src/androidTest/`](android/app/src/androidTest/) | 61 Android instrumentation regression tests |
| [`android/gradle/`](android/gradle/) | Pinned `miniui-0.2.3-Beta-maven.zip` |
| [`docs/`](docs/) | Requirements, technical notes, development status, release process, and crown notes |

## License

Licensed under [GNU Affero General Public License v3.0](LICENSE) (`AGPL-3.0-only`). Built on [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI) (`AGPL-3.0-only`).
