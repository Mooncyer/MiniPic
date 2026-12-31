# Changelog

MiniPic follows a lightweight release history. Detailed device and verification notes remain in [`docs/maintenance/DEVELOPMENT_STATUS.md`](docs/maintenance/DEVELOPMENT_STATUS.md).

## [0.2.1-Beta] - 2026-12-30

- 普通看图页切图刚性对齐：移除 `pageEntryBias` 引起的入场信箱图内部反向偏移，切换时上下两张图片（含放大/平移后的上一张原视觉状态）保持恒定间距与相对静止。
- 预解码命中率与流畅度优化：`neighborPreviewBytes()` 内存上限与预览窗口解码上限保持一致（按视口尺寸 `4 B/px`，上限 `8,000,000 px`）；`takeViewerPreview()` 复用 `cachedTimestampMatches()` 修复 MediaStore 秒级时间戳失配；API 28+ 预解码及预算内静态图前台解码统一为 sRGB 软件位图；API < 28 支持满适屏预览直接提升；切走当前图时直接零拷贝复用其不可变位图至邻图缓存；`viewerPrefetchIo` 优先级调整为 `THREAD_PRIORITY_DEFAULT + THREAD_PRIORITY_LESS_FAVORABLE` 避免被后台 cgroup 限流。
- 占位页立即切换与并行解码：触摸及表冠切向未解码完的图片时不再等待或回弹，直接播放动画切至占位页（若有低清预览/动图首帧则直接复用），解码完毕后立即渲染（支持动画途中与离场途中渲染）；`imageIo` 升级为 `2..4` 线程并行解码池，同时支持多张占位页并行解码并复用在途任务。
- 设置页与操作页实时拖动悬停预览：主页左滑进入设置页与看图页左滑进入操作页统一使用 `MiniDragFrame` 与 `pushHorizontal` 同源 Z 序/缓动/时长，拖动过程中实时跟手悬停预览；操作页新增预热缓存与原地标题/按钮差量更新，冷启动拖动时先挂载轻壳并在首帧填充按钮。
- 漫画模式动态解码窗口：将硬编码 `MANGA_BITMAP_KEEP_RADIUS = 2` 替换为按实际视口高度、缩放倍数和页面几何计算的动态加载/滞回保留窗口（同时保底小屏 `minRadius = 2`），解决长屏（≥16:9）、横图多格及缩小时底部留空与边界抖动问题。
- 文件操作体验优化（Part.2）：删除/移动/隐藏图片时不再退出当前相册，仅在相册清空时返回主页；新增纯函数 `applyPhotoMutation()` 与 `mangaOffsetAfterPageRemoval()`，操作成功后立即更新内存 `albums`、`coverPrefs`、`coverCache`、`mangaProgressPrefs` 并异步原子落盘 `album_cache.json`，同时标记 `albumsSelectionDirty` 以便返回主页时平滑 Diff 更新；保留跨 `ACTIONS` / `PICK_ALBUM` 的邻图预览缓存（普通看图首帧直出替代图），`MangaView.removePageAt()` 原地移除单页并平移已解码位图与滚动偏移；`MediaOperations.copy()` 返回目标 `Pic` 使复制与源删除失败可零重解码瞬时返回，并补充 `photoFileOpInProgress` 并发保护。
- 图片重命名：操作页「移动」与「旋转」之间新增「重命名」入口（复用 `PhotoVisibilityFiles` 原子 `O_EXCL` / `O_NOFOLLOW` 防覆盖重命名机制）；支持将图片重命名为以 `.` 开头的隐藏文件名或去除前导 `.` 公开，自动根据文件名前导 `.` 与「扫描隐藏文件」设置决定显隐（隐藏时原地切换至相邻图或仅在清空时退回相册，公开/普通重命名保持原图、缩放与漫画阅读进度），并同步提示「已重命名 / 已重命名并隐藏 / 已重命名并公开」。
- 相册标题底栏配色、置顶与排序：相册卡片标题底栏换用无描边高对比配色（深色 `#313E50` 白字，浅色 `#DCE4F0` 深字 `#141C26`）；相册操作页新增「置顶 / 取消置顶」（不受受保护目录限制，后置顶优先，双列行优先顺序 `1 2 / 3 4 / 5 6`），置顶卡片右上角显示强调色小圆点，重命名/删除时同步迁移置顶记录；设置页「外观」分类下新增「排序方式」入口，单层弹窗内提供两个点按即循环切换的 6 态控件（修改时间↓/↑、名称或文件名↑/↓、大小↓/↑），统一应用于主页/选册/选择器及普通看图，漫画模式始终按文件名自然排序。
- 排序摘要换行与全应用弹窗滑动返回：「排序方式」入口描述改为相册与图片两行分隔显示；排序方式弹窗移除「完成」按钮并将两个循环切换控件改用与相册标题底栏同源的无描边高对比底色（深色 `#313E50` 白字，浅色 `#DCE4F0` 深字 `#141C26`），解决原 `SECONDARY` 按钮与弹窗 `surface` 1.00:1 同色问题；新增 `attachDialogSwipeBack()` 并扩展 `GestureFrameLayout` 支持 `canDragRightFullScreen`（自动保护 `EditText` 与 `SeekBar`），为应用内全部弹窗接入跟手右滑返回手势。

## [0.2.0] - 2026-12-30

- 升级 MiniUI 至 `0.2.0-Beta`（继续固定离线包 SHA-256 校验），并升级 AGP `9.5.3` / Gradle `9.9.4` / Kotlin `2.5.0` / `compileSdk 36`、RecyclerView `1.4.0` 与 ExifInterface `1.4.2`；迁移至 `MiniDragFrame`、`MiniTransitions` 与新版页面/弹窗组件。
- 外观与深色模式：设置页新增「跟随系统」（默认深色），改用 `ui.radioGroup()` 单选组控件；完善 Day/Night 主题资源并向系统声明已适配深色模式（API 29+ 禁用强制反色，API 31+ 同步 `UiModeManager.setApplicationNightMode()`），切换主题时平滑淡入淡出。
- 滑动与转场手感：单图切换和边缘手势补充速度轻甩与反向取消判定，放大平移支持惯性滚动，邻图预览未解码完成时拖动仍保持跟手；右滑手势扩展为全屏可触发（看图与漫画页受右边缘贴边门控）。全路径页面跳转统一采用水平推拉与实时左边缘拖拽视差，并接入 API 33+ 预测性返回。
- 动画一致性：统一开关控件为受动效令牌驱动的 `MotionSwitchRow`，并修复离开设置页再返回后因 `isLaidOut` 被清除导致开关瞬跳的问题；新增 `AlbumItemAnimator`，统一顶栏浮层、边缘取消回弹、冷图首帧与封面加载的时长与曲线，延迟系统栏切换至转场结束；修复 `PhotoView`/`MangaView` 在离屏时清空缓存导致操作页返回失效的问题。
- 设置入口与交互体验：主页右上角新增设置按钮并将退出限定在标题文字本身；子页面补齐返回按钮与上下文标题，操作页将「删除」后置至底部；权限拒绝态与筛选空态增加引导按钮，设置页按分组整理并补充 `.nomedia` 说明，弹窗改为无描边样式并支持原位校验。看图与漫画页新增单击切换的极简顶部浮层工具栏。
- 缩放双击复位、`.nomedia` 过滤与漫画断点续读：纯双击平滑复位至 `1f` 并居中归零；关闭「扫描隐藏文件」时本地扫描与缓存加载跳过含 `.nomedia` 文件的目录及子目录；新增 `MangaProgress` 按相册保存与恢复页码及滚动偏移，并在相册或图片变更时同步迁移或清理。
- CI 与测试：扩展 `Build Signed Release APK` 支持 `*-beta` / `*-Beta` 自动构建；71 项 JVM 单元测试、Android Lint、Debug / `androidTest` 编译（51 项仪器测试）与签名 Release APK 校验均通过，`0.2.0-Beta` 已完成实机审查（`connectedDebugAndroidTest` 待后续设备回归）。

## [0.1.2] - 2026-12-26

- 升级 MiniUI 至 `0.1.1`（离线包增加 `LICENSE` 与构建期 SHA-256 强制校验，跟随矩形屏满宽布局与单选框 `12dp` 内缩，并复用 `CrownDispatcher` 处理非查看器页表冠滚动）；Gradle Wrapper 固定 `distributionSha256Sum`，关闭无用的 Jetifier。
- 文件与相册安全加固：净化外部 `content://` 文件名并阻止 API 23–28 路径遍历，拦截应用私有目录 `file://` 源，删除外部 MediaStore URI 时精确校验外部图片集合路径；保护 `Android`（含 `data`/`obb`）及顶级公共目录（`DCIM`、`Pictures`、`Download` 等）不被误删改；删除确认框提前快照目标图片并防双击。
- 稳定性与体验修复：浅色模式系统栏改用深色图标与 API 30+ `WindowInsetsController`；修正仅浏览权限用户在拒绝写权限后的错误提示；新建相册改用后台线程与完整名称校验，并统一使用 `Environment.getExternalStorageDirectory()`；支持 `onSaveInstanceState`（切换主题后停留在设置页），并将文件复制/移动/删除迁移至进程级执行器。
- 解码、漫画与缓存优化：从 `MainActivity.kt` 拆出 `MediaOperations`、`ImageDecoding`、`GalleryCache`、`PhotoView`、`GestureFrameLayout`、`ZoomGestureHelper`、`AppExecutors` 与 `AppIntents`；减少漫画解码流打开次数、封面应用 EXIF 方向、收紧漫画缓存并取消离屏任务、从操作页返回漫画保留页码；`AlbumAdapter` 复用 `MiniMediaCard`，`coverCache` 改为 4 MiB `LruCache`，`GalleryScanner` 限制递归深度并跳过 `Android/data` 与 `Android/obb`。
- CI 与测试：扩展 `Android CI` 覆盖 `androidTest` 编译与无签名 R8 Release 构建，新增 `Build Signed Release APK` 工作流（通过 GitHub Actions Secrets 签名并校验 APK 与校验和）；补齐 62 项 JVM 单元测试与 37 项 Android instrumentation 测试用例。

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
