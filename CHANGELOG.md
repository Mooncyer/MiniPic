# Changelog

MiniPic follows a lightweight release history. Detailed device and verification notes remain in [`docs/maintenance/DEVELOPMENT_STATUS.md`](docs/maintenance/DEVELOPMENT_STATUS.md).

## [0.1.1] - 2026-11-29

- 普通看图时，相邻图片跟随手指进入；放大后先平移，到上下边缘再净拖超过 20 dp 才切图，距离不足则回弹。
- 表冠切图阈值由 100 降为 80。相邻图片按视口预取，连续转动逐张切换；加载失败时保留原图。
- 普通看图与漫画的表冠缩放响应降至原先的 75%。全局灵敏度、滚动和触摸缩放不变。
- 修复部分适屏 WebP 的邻图预览因硬件位图行对齐超预算而被丢弃、拖动时无法跟手的问题。
- 51 项 JVM 测试和 OWW211 上 35 项隔离包仪器测试通过。三个 APK 均通过签名、版本和 SHA-256 校验。

## [0.1.0] - 2026-11-29

- 使用 MiniUI 0.1.0 重制相册、设置及照片操作界面，优化设置页转场，并修复返回相册后双列布局变单列的问题。
- 新增长按相册编辑、图片隐藏与公开，以及设置页的「检查更新」入口。
- 普通看图模式支持放大后从图片上下边缘切图。边缘额外拖动阈值为 20 dp，未达到阈值时松手平滑回弹。
- 47 项 JVM 测试和 OWW211 上 33 项隔离包仪器回归通过。

## [0.0.9] - 2026-11-22

### Added

- MiniPic follows Android’s language settings. The interface and launcher label support English and Simplified Chinese, with English as the default resource language.
- Localized gallery and settings screens, permission and file-operation messages, and the manga loading indicator.

### Fixed

- File actions and follow-up navigation are independent of translated labels and messages.

### Verification

- 39 JVM tests and 18 OWW211 instrumentation tests passed. Android Lint reported 0 errors and 15 warnings.
- The signed Universal APK upgraded 0.0.8 on OWW211. After changing the watch language from English to Simplified Chinese and back, MiniPic followed the system language.
- Universal, `armeabi-v7a`, and `arm64-v8a` APKs passed signature verification with the existing release certificate.

## [0.0.8] - 2026-10-24

### Changed

- Crown zoom in both single-image and manga modes anchors at the screen center; double-tap-and-slide zoom anchors at the second press, and pinch zoom anchors at the two-finger midpoint while following midpoint movement.

### Verification

- 39 JVM unit tests and 16 OWW211 instrumentation tests passed.
- Android Lint completed with 0 errors and 16 warnings; Debug, Release, and instrumentation APKs built successfully.
- Universal, `armeabi-v7a`, and `arm64-v8a` Release APKs passed `apksigner verify` with the long-term release certificate.

## [0.0.7] - 2026-10-01

### Added

- Continuous manga reading mode with natural numeric filename ordering and visible-page bitmap loading.
- GIF and animated WebP playback lifecycle handling in the image viewer.
- Android instrumentation regression coverage for OWW211/API 30.
- Configurable crown sensitivity from 10% to 200%, with a 40% default.
- GitHub-ready repository metadata, external signing configuration, and release verification documentation.

### Changed

- Ordinary image transitions now use a 150 ms vertical animation.
- Crown paging accumulates the sensitivity-scaled delta to a 100-unit threshold and immediately uses the same switching path as touch input.
- Gallery covers use `RecyclerView` and asynchronous decoding with bounded caching.
- File copy, move, and delete flows preserve the source image when a provider or permission operation fails.

### Verification

- 36 JVM unit tests passed.
- 12 OWW211 instrumentation tests passed.
- Android Lint completed with 0 errors and 16 warnings.
- Debug and signed Release APKs built successfully.
- Universal, `armeabi-v7a`, and `arm64-v8a` APKs passed `apksigner verify` with the long-term release certificate.

### Known limitations

- The primary validation target is OPPO Watch OWW211 on Android 11; other watch models need separate validation.
- Physical crown direction, detents, and feel still require manual acceptance.
- `MANAGE_EXTERNAL_STORAGE` has distribution restrictions, especially for Google Play.
