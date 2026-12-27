# MiniPic 开发状态

当前版本为 **0.1.2（versionCode 12）**，升级至 MiniUI 0.1.1，完成 P0/P1/P2 安全、稳定性、解码性能与模块化改进，并补齐 P3 测试与维护文档。
工程目录：仓库中的 `android/`。

## 项目定位

MiniPic 是面向 Android 手表、优先适配 OPPO Watch OWW211 的原生图库。原始需求基线见 [MiniPic_Elementary_Design.md](../requirements/MiniPic_Elementary_Design.md)；表冠输入调研见 [OPPOWatch_Crown.md](../hardware/OPPOWatch_Crown.md)。

## 当前技术基线

- Kotlin 原生 Android View，单 Activity；使用 MiniUI 0.1.1 构建普通页面与对话框，非查看器页复用 `CrownDispatcher`。
- Kotlin 1.9.20、Java 17、AGP 8.1.0、Gradle 8.13（固定 `distributionSha256Sum`，关闭 Jetifier）。
- compileSdk 35、targetSdk 35、minSdk 23；RecyclerView 1.3.2、ExifInterface 1.3.7。
- 支持 armeabi-v7a、arm64-v8a 和 Universal APK。
- 源码入口 `android/app/src/main/java/mini/pic/MainActivity.kt`；已拆分出 `MediaOperations.kt`、`ImageDecoding.kt`、`GalleryCache.kt`、`PhotoView.kt`、`GestureFrameLayout.kt`、`ZoomGestureHelper.kt`、`AppExecutors.kt`、`AppIntents.kt`。

## 版本记录

### 0.1.2

- **依赖与供应链**：升级离线包至 `MiniUI 0.1.1`（含 `LICENSE`）并在构建期流式校验 SHA-256；Gradle Wrapper 固定 `distributionSha256Sum`；关闭 Jetifier；Release 打包缺签名默认中止。
- **P0 安全与数据保护**：外部 `content://` 文件名净化并防 API 23–28 路径遍历，拦截私有目录 `file://` 源，删除 `content://media/...` URI 严格限定外部图片集合；`AlbumFolders` 保护 `Android`（含 `data`/`obb`）及顶级公共目录；删除确认提前快照目标图片、防双击，并在 `onNewIntent`/切页/销毁时关闭弹窗。
- **P1 稳定性与体验**：浅色系统栏改用深色图标与 API 30+ `WindowInsetsController`；修正仅浏览权限下拒绝写权限的误提示；`newAlbum()` 异步创建并复用 `validAlbumFolderName`；统一使用 `Environment.getExternalStorageDirectory()`；补充 `onSaveInstanceState` 状态恢复与跨重建保留的 `AppExecutors.fileIo`；优化 `ImageDecoderHelper`、`MangaView`（可取消任务、收紧缓存、不执行同步 `recycle()`、恢复页码）及 `GalleryScanner`（深度限制、跳过 `Android/data` 与 `Android/obb`）。
- **P2 模块化与性能**：抽取 8 个独立 Kotlin 文件，`AlbumAdapter` 复用 `MiniMediaCard`，`coverCache` 改用 4 MiB `LruCache`，封面应用 EXIF 方向，API < 29 复制及文件删除回退触发 `MediaScannerConnection.scanFile`，非查看器页复用 `CrownDispatcher`。
- **CI 与测试**：扩展 `Android CI` 覆盖 `androidTest` 编译与无签名 R8 Release，新增 `Build Signed Release APK` 工作流（通过 GitHub Actions Secrets 签名、验证并上传审查 Artifact）；JVM 单测扩展至 **62 项**，Android instrumentation 测试用例扩展至 **37 项**；用户已在 OWW211 审查通过签名 `0.1.2` 构建。

### 0.1.1

- 两页共用拖动与过渡偏移；适屏或放大越界后按净距离判定，松手严格超过 20 dp 才翻页。
- 表冠按 80 阈值累计、逐张提交，普通看图与漫画缩放输入均乘 0.75。前后两张预览按实际视口控制解码后内存，修复部分适屏 WebP 的邻图无法跟手的问题。
- 51 项 JVM 测试、35 项 OWW211（Android 11）隔离包仪器测试通过。

### 0.1.0

- 新增长按相册编辑和图片隐藏／公开，设置页可打开 GitHub Releases 检查更新。
- 接入 MiniUI 0.1.0，修复返回相册后双列变单列；支持放大后从上下边缘越界 20 dp 切图。
- 47 项 JVM 测试和 OWW211 上 33 项隔离包仪器测试通过。

### 0.0.9 及更早基线

- `0.0.9`：中英文系统语言适配，39 项 JVM 与 18 项 OWW211 仪器测试通过。
- `0.0.8`：单图与漫画三类缩放锚点修正，39 项 JVM 与 16 项 OWW211 仪器测试通过。
- `0.0.7`：漫画连续阅读、GIF/WebP 生命周期、可配置表冠灵敏度（默认 40%，当时阈值为 100，已在 `0.1.1` 调整为 `80`）、`RecyclerView` 与流式 MediaStore 复制。

## 尚未完成及限制

1. 新增的 `DragFrameTest` 与 `GalleryCacheTest` 尚待下次连接 OWW211/模拟器时执行设备端运行验证。
2. 实体表冠机械刻度手感仍以真机人工验收为准，ADB `input roll` 不等价。
3. 扫描仍为递归全量遍历；缓存用于快速呈现与差异比较，尚非 SQLite/增量索引。
4. `MANAGE_EXTERNAL_STORAGE` 受 Google Play 政策严格限制，如未来面向商店发布需评估改为 MediaStore/用户授权方案。
5. 无 native `.so` 的 ABI 分包产物体积相同，可后续评估是否精简。
