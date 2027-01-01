# MiniPic 开发状态

当前版本为 **`0.2.2-Beta`（`versionCode 26`）**。
工程目录：仓库中的 `android/`。

## 项目定位

MiniPic 是面向 Android 手表、优先适配 OPPO Watch OWW211 的原生图库与漫画阅读器。原始需求基线见 [MiniPic_Elementary_Design.md](../requirements/MiniPic_Elementary_Design.md)；表冠输入调研见 [OPPOWatch_Crown.md](../hardware/OPPOWatch_Crown.md)。

## 版本记录

### 0.2.2-Beta

- **MiniUI `0.2.3-Beta` 精简同步与无 `androidx.*` 运行时依赖**：离线包升级至 `miniui-0.2.3-Beta-maven.zip`（SHA-256 `52186dd0c27c5a33afbd87ff5b6d5c8ee8aa96b98e7f6e61c7fe83c03fc8cb0c`）；移除 `androidx.recyclerview` 与 `androidx.exifinterface`（改用自研零依赖 `AlbumGridView.kt` 与 `ExifOrientation.kt`，并删除 `AlbumItemAnimator.kt`）；非 `app_name` 文案移至 `android/app/src/strings/` 构建期打包为 DEFLATE `assets/s.bin` 与 `S.kt`（通过 `Str.kt` 按语言读取）；自适应单色图标迁入 `drawable-v26/` 消除生成 PNG；移除冗余 ABI 分包，Release 命名统一为 `MiniPic-v<version>.apk`（如无必要，不再提供 ABI 分包；APK 文件命名应形如 `MiniPic-v0.2.0.apk`（无分包）或 `MiniPic-v0.2.0-armeabi-v7a.apk`（如有分包））；Release 启用激进 R8 优化并省略 `SourceFile,LineNumberTable`（保留 `mapping.txt`）。
- **MiniUI `0.2.2-Beta` 全栈升级与预见性返回桌面**（历史）：移除本地重复的 `MotionSwitchRow.kt`、`GestureFrameLayout.kt`、`values-v29/styles.xml` 与 `values-night-v29/styles.xml`；统一接入 `MiniSwipeBackLayout`、`MiniBackDispatcher`、`MiniHomeExit.finishWithoutTransition(this, removeTask = true)`、`MiniWindowBars`、`MiniDialogHost`、`MiniDialogSwipe`、`MiniScrollState`、`MiniThemeHelper`、`MiniMotionSwitchRow`、`MiniHaptics` 与 `MiniUiWindowTranslucent`/`Light`（移除 `android:screenOrientation="portrait"` 以兼容 API 26+）；换用新 XML 自适应应用图标。
- **存储权限分级重构与外部删除分类**：取消将 `MANAGE_EXTERNAL_STORAGE` 作为启动门槛，默认走 `READ_MEDIA_IMAGES` / `READ_MEDIA_VISUAL_USER_SELECTED` / `READ_EXTERNAL_STORAGE` + `MediaStore`（含 `_ID` 查询与复制流程 API 29+ 放开）；`MANAGE_EXTERNAL_STORAGE` 降级为设置页「存储」中的可选增强权限并提供手表无授权页时的 ADB 授权提示与复制入口；`MediaOperations` 分类处理 `MediaStore` 删除授权、`SAF` `deleteDocument()`、可写 `file://` 与只读 `FileProvider`（禁用删除/移动并提示原因）。
- **表冠清理、设置规范化与性能治理**：移除 `CrownMode.OPPO` 与查看器 `AXIS_HSCROLL` 回退，统一使用 `CrownDispatcher` 三模式；设置页改为渐进式披露二级结构并整合应用内语言切换与零网络 `ACTION_VIEW` 检查更新（无浏览器弹窗复制链接）；新增 `AppExecutors.submitWrite`、`MangaView` `24 MiB` 字节预算与 `trimMemory()`、`PhotoView.clearDetailBitmap()`、`GalleryCache.cleanupOrphanedTemp()` 及 `onStop()` / `onTrimMemory()` 回收。
- **文档统一**：重构 `README.md` 并新增 `README_EN.md`，修正翻页阈值、移入 Pictures 描述与测试计数。

### 0.2.1

- 切图刚性相对静止、占位页立即切换与并行解码、实时拖动悬停预览、漫画模式动态解码窗口、原地保留浏览位置与复制瞬时返回、图片重命名（支持前导 `.` 显隐联动）、相册置顶、6 态排序及全应用弹窗右滑返回。

### 0.2.0

- MiniUI `0.2.0-Beta` 与 AGP `9.5.3` / Kotlin `2.5.0` / Gradle `9.9.4` 升级、动效统一、深色模式系统适配、双击复位、`.nomedia` 过滤与漫画断点续读。

### 0.1.2 及更早基线

- 依赖 SHA-256 校验、文件与相册安全保护、模块拆分、表冠 `80` 阈值与 `0.75` 缩放系数及基础图库/漫画功能。

## 限制与后续事项

1. 实体表冠机械刻度手感仍以真机人工验收为准，ADB `input roll` 不等价。
2. 扫描在开启全盘访问时仍为递归遍历；标准权限模式下依赖 `MediaStore`。
