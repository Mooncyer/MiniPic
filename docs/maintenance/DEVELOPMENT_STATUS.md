# MiniPic 开发状态

当前版本为 **0.2.0（versionCode 17）**，升级至 MiniUI 0.2.0-Beta 与 AGP 9.5.3 / Gradle 9.9.4 / Kotlin 2.5.0 / compileSdk 36，完成深色模式系统适配、滑动惯性/冷邻图跟手优化、全路径水平推拉与实时边缘视差转场、全应用动画一致性统一（`MotionSwitchRow`、`AlbumItemAnimator`、曲线/时长与系统栏时机统一、`PhotoView`/`MangaView` 离屏保留与冷图/封面淡入）、API 33+ 预测性返回、主页设置入口、看图浮层工具栏、缩放双击复位、`.nomedia` 过滤与漫画断点续读。
工程目录：仓库中的 `android/`。

## 项目定位

MiniPic 是面向 Android 手表、优先适配 OPPO Watch OWW211 的原生图库。原始需求基线见 [MiniPic_Elementary_Design.md](../requirements/MiniPic_Elementary_Design.md)；表冠输入调研见 [OPPOWatch_Crown.md](../hardware/OPPOWatch_Crown.md)。

## 当前技术基线

- Kotlin 原生 Android View，单 Activity；使用 MiniUI 0.2.0-Beta（含 `MiniDragFrame`、`MiniTransitions`、`ui.radioGroup`、`ui.dialog`、`ui.textField`、`ui.scrollPage`、`ui.actionPage`、`ui.itemRow`、`ui.sectionHeader`）构建页面与对话框，开关控件统一采用受 `tokens.motion` 驱动的 `MotionSwitchRow`，相册网格采用 `AlbumItemAnimator`，非查看器页复用 `CrownDispatcher`。
- Kotlin 2.5.0（AGP 内置）、Java 17、AGP 9.5.3、Gradle 9.9.4（固定 `distributionSha256Sum`）。
- compileSdk 36、targetSdk 35、minSdk 23；RecyclerView 1.4.0、ExifInterface 1.4.2、AndroidX Test runner 1.7.0 / ext:junit 1.3.0。
- 支持 armeabi-v7a、arm64-v8a 和 Universal APK。
- 源码入口 `android/app/src/main/java/mini/pic/MainActivity.kt`；已拆分出 `MediaOperations.kt`、`ImageDecoding.kt`、`GalleryCache.kt`、`PhotoView.kt`、`MangaView.kt`、`MangaProgress.kt`、`GestureFrameLayout.kt`、`ZoomGestureHelper.kt`、`MotionSwitchRow.kt`、`AlbumItemAnimator.kt`、`AppExecutors.kt`、`AppIntents.kt`（原 `DragFrame.kt` 已由 MiniUI `MiniDragFrame` 替代）。

## 版本记录

### 0.2.0

- **MiniUI 与工具链升级**：离线包升级至 `MiniUI 0.2.0-Beta`（SHA-256 校验，修复 `popHorizontal()`/`swapContent()` 的 `exitEasing` 误用与打断 Z 序问题）；升级 AGP `9.5.3`（内置 Kotlin `2.5.0`）、Gradle `9.9.4`、`compileSdk 36`、RecyclerView `1.4.0`、ExifInterface `1.4.2` 及 CI SDK 36 / Actions 最新版本；迁移至 `MiniDragFrame`、`MiniTransitions`、`ui.radioGroup()`、`ui.dialog()`、`ui.textField()`、`ui.scrollPage()`、`ui.actionPage()`、`ui.itemRow()` 与 `ui.sectionHeader()`。
- **全应用动画一致性统一**：新增 `MotionSwitchRow.kt`（由 `tokens.motion.stateFadeMs` 与 `standardEasing` 驱动滑块位移与 `ArgbEvaluator` 颜色过渡，保留 `Switch` 无障碍语义，消除不同页面及 ROM 上的瞬跳差异），并改用 `trackView.width > 0 && trackView.height > 0` 替代 `isLaidOut`，避免 `cachedSettingsPage` 离屏分离（AOSP 清除 `PFLAG3_IS_LAID_OUT`）再挂载后开关失去动画而瞬跳；`SELECT_ALBUMS` 开关延迟 `replaceAlbumsGrid()` 至返回 `ALBUMS` 时执行，`rebuildAlbumSelection()` / `rebuildAlbumPicker()` 与 `ACTIONS` 可见性刷新改为原地差量更新；移除 `prewarmSettingsPage()` 的离线 `measure()`/`layout()`；修复 `PhotoView`/`MangaView` 在 `VIEWER → ACTIONS` 离屏时清空位图与回调导致复用失效的 Bug（新增 `preserveStateOnDetach`、`release()` 与 `resumeLoads()`）；双击复位改用 `enterEasing` + 比例时长；顶栏浮层淡入/淡出统一为 `standardEasing`，边缘取消回弹改为单 `ValueAnimator` + `standardEasing` 同步驱动两层；新增 `AlbumItemAnimator.kt` 对齐 `stateFadeMs` + `standardEasing` 并消除空态重复刷新；延迟沉浸系统栏切换至推拉转场结束；补充冷图首帧与冷封面（`TransitionDrawable`）轻量淡入、`viewerOverlayIcon()` 焦点描边与主题 `recreate()` 淡入淡出过渡。
- **深色模式系统适配**：外观模式重写为 `ThemeMode`（`DARK` / `LIGHT` / `SYSTEM`，默认深色），设置页采用标准 `ui.radioGroup()` 控件；拆分 Day/Night `AppTheme` 资源对并在 API 29+ 声明 `android:forceDarkAllowed="false"`，API 31+ 同步 `UiModeManager.setApplicationNightMode()`。
- **滑动手感、转场与手势优化**：`animateViewerOffset()`、`bounceViewerDrag()` 与 `animateSlideOutToRight()` 改用起步更快的 `tokens.motion.enterEasing` 并移除硬编码时长，修复 `animateSlideOutToRight()` 空视图漏调回调；`PhotoView`/`MangaView` 注入宿主 `tokens.motion`；全路径页面跳转统一接入 `pushHorizontal()`/`popHorizontal()` 与实时左边缘拖拽视差；修复从首页空态进入 `SELECT_ALBUMS` 返回误跳 `SETTINGS` 的问题；接入 API 33+ `OnBackInvokedCallback` 预测性返回；`displayPhotoDrag()` 保持冷邻图跟手，`PhotoSwipe`/`GestureFrameLayout` 支持速度轻甩与反向取消，`PhotoView` 支持 `OverScroller` 惯性平移，右滑手势升级为全屏可触发（看图/漫画页受 `isAtRightEdge()` 门控）。
- **设置入口与 UX 改进**：主页右上角新增 `ic_settings` 设置按钮，并将退出点击限定在标题文字本身；子页面补齐 `ic_back` 返回按钮与上下文标题；操作页将危险「删除」按钮后置至底部；权限拒绝态与主页筛选空态增加引导按钮；设置页按分组展示并补充 `.nomedia` 说明；新增无描边输入校验弹窗（原位 `input.error` 提示）；看图/漫画页新增单击切换的极简顶部浮层工具栏（返回、页码与更多操作）。
- **缩放双击复位**：`ZoomGestureHelper` 通过 `touchSlop` 区分纯双击与双击上下滑动缩放，`PhotoView` 与 `MangaView` 均支持纯双击平滑对数插值复位至 `1f` 并居中归零偏移。
- **`.nomedia` 过滤**：`GalleryScanner` 递归扫描与 `GalleryCache` 加载在关闭「扫描隐藏文件」时跳过含 `.nomedia` 文件的目录及子树（大小写不敏感，不影响同名目录），开启时照常扫描。
- **漫画断点续读**：新增 `MangaProgress.kt` 按相册持久化 `(pagePath, pageIndex, pageOffsetRatio)`，翻页、滚动停止、暂停、退出与重建时保存，打开时自动恢复，并在相册重命名/移动/删除与单图隐藏/公开时同步迁移或清理。
- **CI 与测试**：`build-release-apk.yml` 支持 `*-beta` / `*-Beta` 自动签名构建；新增 `MangaProgressTest` 与 `.nomedia`、速度/边缘滑动、冷邻图跟手、双击复位、设置入口、浮层、实时视差取消、`SELECT_ALBUMS` 返回源页、`ACTIONS → VIEWER` 状态与位图保留、`MotionSwitchRow` 原地更新、离屏重挂仍保持动画与延迟刷新、`AlbumItemAnimator` 参数及空视图回调保护测试；JVM 单元测试 **71 项**，`androidTest` **51 项**已编译通过；`0.2.0-Beta`（`versionCode 16`）已完成实机审查（`connectedDebugAndroidTest` 待后续设备回归）。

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
