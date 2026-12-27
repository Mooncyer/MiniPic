# MiniPic 技术说明

> 当前版本为 0.1.2（versionCode 12）。0.0.x 与早期 0.1.x 的测试和签名记录是历史基线。
> 项目根目录：当前工作区；Android 工程位于 `android/`

## 技术基线

| 项目 | 当前值 |
|---|---|
| 应用 / 包名 | MiniPic / 图库 / `mini.pic` |
| Kotlin / Java | Kotlin 1.9.20 / Java 17 |
| AGP / Gradle | 8.1.0 / 8.13（已固定 `distributionSha256Sum`） |
| compileSdk / targetSdk / minSdk | 35 / 35 / 23 |
| 主要设备 | OPPO Watch OWW211，Android 11，378×496 |
| UI | Android 原生 View、MiniUI 0.1.1、RecyclerView 1.3.2、ExifInterface 1.3.7 |
| Jetifier | 已关闭（`android.enableJetifier=false`） |
| ABI | armeabi-v7a、arm64-v8a、Universal APK |

## MiniUI 依赖

- [MiniUI 0.1.1 Maven 发布包](../../android/gradle/miniui-0.1.1-maven.zip) 来自 `Mooncyer/MiniUI` `v0.1.1` Release（包含 `LICENSE`），SHA-256 为 `e16d4ad607c2585a184ea2f777b8ebd97e8ec404712f08c4daddd73ed3e78dca`。
- `android/build.gradle` 在解压前流式校验该 SHA-256；校验失败直接中止构建，并仅从该本地仓库解析 `mini.ui`。
- MiniUI 0.1.1 在矩形屏上采用满宽 `0dp` 水平安全边距（圆屏仍保留安全留白），单选框指示器内缩 `12dp` 并居中按压热点；确认框带有 1dp 描边、安全容器与防双击守卫。
- 在 `android/` 中执行 `./gradlew -PminiPicIsolatedDebug=true assembleDebug connectedDebugAndroidTest`（Windows 用 `gradlew.bat`），可安装独立的 `mini.pic.uitest` 和 `mini.pic.uitest.test` 并运行回归。默认构建及 Release 保留 `mini.pic`。

## 源码结构

```text
android/app/src/main/
├── AndroidManifest.xml
├── java/mini/pic/
│   ├── MainActivity.kt         # 页面调度、导航、状态保存、权限、表冠与预取协调
│   ├── GalleryModel.kt         # Pic、GalleryScanner（深度限制与目录跳过）、排序与数学规则
│   ├── GalleryCache.kt         # album_cache.json 原子写入与读取校验
│   ├── AlbumFolders.kt         # 相册目录编辑与系统/顶级公共目录保护
│   ├── PhotoVisibility.kt      # 图片隐藏/公开原子占位重命名
│   ├── MediaOperations.kt      # 复制/移动/删除、文件名净化、私有目录拦截与 MediaScanner 同步
│   ├── ImageDecoding.kt        # 元数据/EXIF/采样/区域/封面/漫画解码与 OOM 处理
│   ├── PhotoView.kt            # 单图缩放平移与区域高精度叠加
│   ├── MangaView.kt            # 漫画连续纵向画布（可取消任务、GC 回收窗口、页码恢复）
│   ├── ZoomGestureHelper.kt    # 单图与漫画共用的双击滑动及双指缩放手势
│   ├── GestureFrameLayout.kt   # 边缘返回与右滑进入手势容器
│   ├── PhotoSwipe.kt           # 普通看图纵向越界翻页状态机
│   ├── DragFrame.kt            # 拖动位移按帧合并
│   ├── AppExecutors.kt         # 跨 Activity 重建保留的进程级文件 I/O 执行器
│   └── AppIntents.kt           # 检查更新 Releases 跳转 Intent
└── res/
    ├── raw/minipic_gallery_signature.png
    ├── mipmap-*/ic_launcher.png
    └── values*/{strings,styles}.xml

android/app/src/test/java/mini/pic/
├── AlbumFoldersTest.kt
├── GalleryModelTest.kt
├── MediaOperationsTest.kt
└── PhotoSwipeTest.kt

android/app/src/androidTest/java/mini/pic/
├── DragFrameTest.kt
├── GalleryCacheTest.kt
├── LocalizationTest.kt
├── PhotoVisibilityTest.kt
└── ViewerRegressionTest.kt
```

页面状态为 `ALBUMS`、`SETTINGS`、`VIEWER`、`ACTIONS`、`ALBUM_ACTIONS`、`PICK_ALBUM`、`SELECT_ALBUMS`，由 `MainActivity` 分发，并通过 `onSaveInstanceState` 在配置变更或主题切换重建时恢复当前页面与滚动位置。

## 数据与扫描

启动主图库时，异步读取 `album_cache.json`（原子写 `fsync` + `renameTo`，避免失败截断原缓存）并兼容 MediaStore 秒级时间戳校验，随后在单线程 `io` 执行器上扫描 `Environment.getExternalStorageDirectory()`。外部 `ACTION_VIEW` 入口直接显示图片，不触发全盘扫描。

`GalleryScanner` 按目录聚合 jpg/jpeg/png/webp/gif（`isSupportedImageName`），支持 `maxDepth = 32` 限制、符号链接环路去重，且关闭隐藏文件扫描时显式跳过 `Android/data` 与 `Android/obb`。`scanMediaStoreImages` 回退路径复用相同的扩展名过滤规则。

主页使用 `RecyclerView + GridLayoutManager + DiffUtil`，`AlbumAdapter.Holder` 复用单个 `MiniMediaCard`；封面采用独立线程池和 4 MiB 字节上限的 `LruCache`，并应用 EXIF 方向，相册编辑后同步清理旧路径缓存。

## 图片查看、文件安全与交互

- **单图与区域解码**：静态图预览限制在约屏幕尺寸；放大超过阈值后通过 `BitmapRegionDecoder`（API 31+ 新接口）按原图坐标带 25% overscan 解码约 4MP tile。`PhotoView` 不再在切换时同步 `recycle()` tile，避免渲染线程竞态。
- **表冠交互**：非查看器滚动页复用 MiniUI 0.1.1 的 `CrownDispatcher(CrownMode.OPPO, ...)`；查看器保留 `CrownPageAccumulator`（阈值 `80`，最大积压 3 步）与 `0.75` 缩放系数。
- **普通单图切图与预取**：仅在相邻图加载成功后提交 `viewerIndex`；放大越界净拖超过 `20 dp` 松手翻页，过渡约 `150 ms`。前后各预取一张（API 28+ 软件位图），预算上限 `min(视口像素 × 4 B, 768 KiB)`。
- **漫画模式**：`MangaView` 按自然数字顺序连续拼接；`requestMetrics` 和 `requestBitmap` 均为可取消 `Future`，缓存窗口收紧至当前页前后各 2 页，不执行同步 `recycle()`，从操作页返回时恢复当前页码。`ImageDecoderHelper.decodeMangaBitmap` 合并尺寸/EXIF 读取并跳过 `orientation !in 2..8` 的无谓拷贝，显式捕获 `OutOfMemoryError`。
- **文件与相册安全**：
  - `MediaOperations` 对外部 `content://` 文件名执行 `sanitizeTransferFileName`（剥离路径、过滤控制字符、`.nomedia` 与签名文件名），API < 29 写入前校验 `isWithinDirectory`，拒绝指向应用私有目录的 `file://` URI。
  - `mediaStoreDelete` 仅在严格匹配 `content://media/external/images/media/<id>` 时重建外部图片 URI，防止跨集合误删；API < 29 复制与 `file.delete()` 回退均触发 `MediaScannerConnection.scanFile`。
  - `AlbumFolders` 保护 `Android`（含 `data`/`obb`）及顶级公共目录（`DCIM`、`Pictures`、`Download` 等）不被误删改，其下属子目录仍可编辑。
  - 删除确认弹窗提前快照目标 `Pic`，所有对话框按钮防双击，`onNewIntent` / 切页 / `onDestroy` 清理活动弹窗与挂起状态。
  - 文件复制/移动/删除运行于 `AppExecutors.fileIo`，避免主题切换 `recreate()` 中断操作；新建相册在后台线程执行并使用 `validAlbumFolderName`。
- **系统栏与权限**：API 30+ 使用 `WindowInsetsController`，浅色主题使用深色系统栏图标；“仅浏览”用户在写权限被拒返回时不误报读取权限缺失。

## 权限

Manifest 声明 `READ_MEDIA_IMAGES`、限制到旧系统的 `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` 和 `MANAGE_EXTERNAL_STORAGE`。Android 11+ 首选所有文件访问，同时保留 MediaStore 只读回退路径。

`MANAGE_EXTERNAL_STORAGE` 有显著分发限制（尤其是 Google Play），若未来上架商店需另行设计以 MediaStore / 用户授权为主的方案。

## 测试、构建与 CI

- GitHub Actions [`Android CI`](../../.github/workflows/android.yml) 运行 `wrapper-validation`、`testDebugUnitTest`、`lintDebug`、`assembleDebug`、`assembleDebugAndroidTest` 与 `assembleRelease -PallowUnsignedRelease=true`。
- GitHub Actions [`Build Signed Release APK`](../../.github/workflows/build-release-apk.yml) 使用仓库 Secrets 签名、执行 `apksigner` / `aapt2` 校验并生成 `SHA256SUMS.txt` 上传审查 Artifact。
- `android/app/build.gradle` 在无签名配置且未显式传入 `-PallowUnsignedRelease=true` 时会拒绝 Release 打包。
- 当前测试数量：**62 项 JVM 单元测试**（`AlbumFoldersTest` 6、`GalleryModelTest` 45、`MediaOperationsTest` 5、`PhotoSwipeTest` 6）与 **37 项 Android instrumentation 测试**（`DragFrameTest` 1、`GalleryCacheTest` 1、`LocalizationTest` 2、`PhotoVisibilityTest` 4、`ViewerRegressionTest` 29）。
- 设备回归需在专用测试设备或模拟器执行 `./gradlew connectedDebugAndroidTest`（或隔离包 `-PminiPicIsolatedDebug=true`）。

## 尚需验收与后续工程工作

1. 在 OWW211 上实际运行新增的 `DragFrameTest` 和 `GalleryCacheTest` instrumentation 测试。
2. 根据真实全盘扫描数据评估是否需要 SQLite / 增量索引。
3. 手动验证长章节漫画的 GC、稳态帧时与峰值内存，以及多用户/非默认存储路径行为。
4. 视需要评估是否继续将过渡动画/预取逻辑从 `MainActivity.kt` 中抽离，以及简化无 `.so` 的 ABI 分包。
