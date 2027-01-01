# MiniPic 技术说明

> 当前版本为 `0.2.2-Beta`（`versionCode 26`）。
> Android 工程位于 `android/`。

## 技术基线

| 项目 | 当前值 |
|---|---|
| 应用 / 包名 | MiniPic / 图库 / `mini.pic` |
| Kotlin / Java | Kotlin `2.5.0` / Java 17 |
| AGP / Gradle | `9.5.3` / `9.9.4`（已固定 `distributionSha256Sum`） |
| compileSdk / targetSdk / minSdk | 36 / 35 / 23 |
| 主要设备 | OPPO Watch OWW211，Android 11，378×496 |
| UI | Android 原生 View、MiniUI `0.2.3-Beta`、自研 `AlbumGridView` & `ExifOrientation`（零 `androidx.*` 运行时依赖） |
| 打包 | 单一 APK（如无必要，不再提供 ABI 分包；APK 文件命名应形如 `MiniPic-v0.2.0.apk`（无分包）或 `MiniPic-v0.2.0-armeabi-v7a.apk`（如有分包）） |

## MiniUI 依赖

- [MiniUI 0.2.3-Beta Maven 发布包](../../android/gradle/miniui-0.2.3-Beta-maven.zip) 来自 `Mooncyer/MiniUI`，SHA-256 为 `52186dd0c27c5a33afbd87ff5b6d5c8ee8aa96b98e7f6e61c7fe83c03fc8cb0c`。
- `android/build.gradle` 在解压前流式校验该 SHA-256；校验失败直接中止构建，并仅从该本地仓库解析 `mini.ui`。
- 非 `app_name` 字符串集中存放在 `android/app/src/strings/values(-zh)/strings.xml` 作为单一真源，由 Gradle `packStrings` 任务编译为 DEFLATE 压缩的 `assets/s.bin` 与 `S.kt`，经 `Str.kt` 按语言读取（`en` 默认，`zh` 覆写）。
- `ExifOrientation.kt` 替代 `androidx.exifinterface`（支持 JPEG APP1 / PNG `eXIf` / WebP `EXIF`）；`AlbumGridView.kt` 替代 `androidx.recyclerview`。
- `0.2.2-Beta` 迁入 `MiniSwipeBackLayout`、`MiniBackDispatcher`、`MiniHomeExit.finishWithoutTransition(this, removeTask = true)`、`MiniWindowBars`、`MiniDialogHost`、`MiniDialogSwipe`、`MiniScrollState`、`MiniThemeHelper`（`wrapLocaleContext` / `wrapWidgetContext`）、`MiniMotionSwitchRow`、`MiniHaptics` 与 `MiniUiWindowTranslucent`/`Light` 透明主题，移除仓库内重复的 `MotionSwitchRow.kt` 与 `GestureFrameLayout.kt`。
- 执行 `./gradlew -PminiPicIsolatedDebug=true assembleDebug connectedDebugAndroidTest` 可使用隔离包 `mini.pic.uitest` 运行回归，避免触碰正式数据。

## 存储与外部删除分类

- 默认扫描走标准媒体权限（`READ_MEDIA_IMAGES` / `READ_MEDIA_VISUAL_USER_SELECTED` / `READ_EXTERNAL_STORAGE`）+ `MediaStore`（查询 `_ID` 并支持 URI 回退）。
- `MANAGE_EXTERNAL_STORAGE` 降级为可选增强权限，仅在隐藏/`.nomedia` 扫描、空相册编辑与前导 `.` 原子改名等进阶场景按需提示开启，并提供 `adb shell appops set mini.pic MANAGE_EXTERNAL_STORAGE allow` 授权命令复制入口。
- `MediaOperations` 新增 `ExternalDeleteCapability` / `DeleteOutcome`：`MediaStore`（API 30+ `createDeleteRequest()` / API 29 `RecoverableSecurityException`）、`SAF`（`DocumentsContract.deleteDocument()`）、可写 `file://` 与只读 `FileProvider`（`ACTION_VIEW` 禁止删除和移动并明确显示原因）。

## 生命周期、缓存与表冠

- `AppExecutors.submitWrite` 维护 `activeWrites` 计数器承载全部持久化写入，防止重建误中断。
- `MangaView` 收紧至 `24 MiB` 字节预算并提供 `trimMemory(keepVisibleOnly)`；`PhotoView` 提供 `clearDetailBitmap()`；`GalleryCache.cleanupOrphanedTemp()` 清理孤立临时文件；`onStop()` / `onTrimMemory()` 及时回收非必要缓存与冷解码任务。
- `CrownDispatcher` 统一采用 `STANDARD` / `VERTICAL_WHEEL` / `ROTARY_ENCODER` 三模式，移除 `CrownMode.OPPO` 与查看器 `AXIS_HSCROLL` 回退。
- `PhotoSwipe` 纵向越界翻页阈值为 `(viewHeightPx * 0.20f).coerceIn(36dp, 64dp)`，轻甩速度 `320 dp/s`（最小距离 `10dp`），反向取消速度 `200 dp/s`。
- 移除 `android:screenOrientation="portrait"` 以兼容 API 26+ 透明窗口主题（预见性返回桌面）。

## 测试与权限

- 当前测试数量：**90 项 JVM 单元测试**（含 `ExifOrientationTest`）与 **61 项 Android instrumentation 测试**。
- Manifest 不声明 `INTERNET` 权限；「检查更新」走无网 `ACTION_VIEW` + `CATEGORY_BROWSABLE`。
- `proguard-rules.pro` 启用激进 R8 优化并省略 `SourceFile,LineNumberTable`（保留 `mapping.txt` 映射类/方法名）。
