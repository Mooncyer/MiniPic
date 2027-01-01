# MiniPic

[![Android CI](https://github.com/Mooncyer/MiniPic/actions/workflows/android.yml/badge.svg)](https://github.com/Mooncyer/MiniPic/actions/workflows/android.yml)
[![License: AGPL-3.0-only](https://img.shields.io/badge/License-AGPL--3.0--only-blue.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Mooncyer/MiniPic?display_name=tag)](https://github.com/Mooncyer/MiniPic/releases)

MiniPic（中文名：图库）是一款专为 Android 智能手表设计的原生图库与漫画阅读器，基于 [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI) 全栈框架构建，优先适配 OPPO Watch OWW211，支持本地图片浏览、缩放、长图漫画模式、表冠滚动/缩放及中英文界面。

[English README](README_EN.md) · [技术说明](docs/maintenance/TECHNICAL.md) · [开发状态](docs/maintenance/DEVELOPMENT_STATUS.md) · [发布说明](docs/maintenance/RELEASING.md)

## 核心特性

- **标准权限默认启动与分级存储**：优先使用 `READ_MEDIA_IMAGES`（Android 13+）/ `READ_MEDIA_VISUAL_USER_SELECTED`（Android 14+）/ `READ_EXTERNAL_STORAGE`（Android 12 及以下）+ `MediaStore` 完成常规图库扫描与浏览；`MANAGE_EXTERNAL_STORAGE` 降级为仅在隐藏/`.nomedia` 扫描、空相册编辑与前导 `.` 原子改名等进阶场景按需开启的可选增强权限，并提供无授权页手表所需的 ADB 授权提示与一键复制。
- **图库、相册与外部打开删除分类**：支持 JPG/JPEG/PNG/WebP/GIF、相册置顶、6 态排序、长按重命名/隐藏/移入 Pictures/删除与外部 `ACTION_VIEW` 查看；按 `MediaStore`（API 30+ `createDeleteRequest()` / API 29 `RecoverableSecurityException`）、`SAF`（`DocumentsContract.deleteDocument()`）、可写 `file://` 与只读 `FileProvider`（禁用删除与移动并提示原因）分类处理。
- **单图查看与连续漫画模式**：EXIF 方向校正、高倍率区域解码、并行预解码与占位页立即切换；纵向越界翻页阈值按 `(height * 0.20f).coerceIn(36dp, 64dp)` 判定，支持轻甩（`320 dp/s`）与反向取消；漫画模式按自然数字顺序连续拼接，带 `24 MiB` 动态位图预算与断点续读。
- **手表全栈框架与预见性返回桌面**：统一迁入 `MiniSwipeBackLayout`、`MiniBackDispatcher`、`MiniHomeExit`（退出移除空任务）、`MiniWindowBars`、`MiniDialogHost`、`MiniDialogSwipe`、`MiniScrollState`、`MiniThemeHelper`、`MiniMotionSwitchRow`、`MiniHaptics` 与透明窗口主题（移除固定竖屏锁以兼容 API 26+ 透明预览）；换用新 XML 自适应应用图标。
- **表冠适配与渐进式设置页**：移除已废弃的 `CrownMode.OPPO` 与查看器 `AXIS_HSCROLL` 回退，复用 `MiniUI 0.2.3-Beta` 的 `CrownDispatcher`（`STANDARD` / `VERTICAL_WHEEL` / `ROTARY_ENCODER`）；设置页重构为二级渐进式披露结构，整合应用内语言切换、存储权限说明与零网络 `ACTION_VIEW` 检查更新（无浏览器弹窗复制链接）。
- **性能与生命周期治理**：持久化文件写入收口至进程级 `AppExecutors.submitWrite`；补充 `onStop()` 与 `onTrimMemory()` 及时回收非必要详情/漫画缓存与冷解码任务；主动退出清理空任务栈。

## 下载与安装

请前往 [GitHub Releases](https://github.com/Mooncyer/MiniPic/releases/latest) 下载正式签名安装包与 `SHA256SUMS.txt`（如无必要，不再提供 ABI 分包；APK 文件命名应形如 `MiniPic-v0.2.0.apk`（无分包）或 `MiniPic-v0.2.0-armeabi-v7a.apk`（如有分包））：

```bash
sha256sum -c SHA256SUMS.txt
adb install -r MiniPic-v0.2.2-Beta.apk
```

若需要在无系统授权页面的手表上启用可选全盘访问增强功能（隐藏/`.nomedia` 目录扫描、原始目录编辑与前导 `.` 改名），可通过 ADB 授予：

```bash
adb shell appops set mini.pic MANAGE_EXTERNAL_STORAGE allow
```

## 权限与隐私

- **零联网**：不申请 `INTERNET` 权限，无账号、无广告、无遥测；「检查更新」仅通过系统浏览器打开 Releases 地址。
- **常规浏览无需所有文件访问权限**：默认通过系统标准媒体读取权限 + `MediaStore` 浏览与查看图片。
- `MANAGE_EXTERNAL_STORAGE` 仅为可选增强权限，无该权限时仍可正常进入并完成核心浏览/查看/复制流程。

## 技术栈与环境要求

| 项目 | 配置 |
| --- | --- |
| Application ID | `mini.pic` |
| 版本 | `0.2.2-Beta`（`versionCode=26`） |
| UI 框架 | [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI)（本地 Maven ZIP + SHA-256 校验） |
| 最低 / 目标 / 编译 SDK | API 23 / API 35 / API 36 |
| 打包 | 单一 APK（无 ABI 分包，无 `.so`） |
| 工具链 | Kotlin `2.5.0`、AGP `9.5.3`、Gradle `9.9.4`、JDK 17+ |
| 运行时依赖 | 零 `androidx.*`（自研 `AlbumGridView`、`ExifOrientation`） |

## 从源码构建

`android/gradle/miniui-0.2.3-Beta-maven.zip` 已内置 `MiniUI 0.2.3-Beta` 并在解压前流式校验 SHA-256：

```bash
cd android
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Windows PowerShell 可用 `gradlew.bat` 替代 `./gradlew`。签名 Release 构建与环境变量说明见[发布说明](docs/maintenance/RELEASING.md)（`MINIPIC_KEYSTORE_PROPERTIES` 指向仓库外配置文件，严禁将签名文件路径或口令提交到仓库）。

## 目录结构

| 目录 | 用途 |
| --- | --- |
| [`android/app/src/main/`](android/app/src/main/) | Kotlin 原生 View 源码、Manifest、资源与 XML 自适应图标 |
| [`android/app/src/strings/`](android/app/src/strings/) | 双语界面文案源（构建期压缩为 `assets/s.bin`） |
| [`android/app/src/test/`](android/app/src/test/) | 90 项 JVM 单元测试 |
| [`android/app/src/androidTest/`](android/app/src/androidTest/) | 61 项 Android instrumentation 回归测试 |
| [`android/gradle/`](android/gradle/) | 固定版本的 `miniui-0.2.3-Beta-maven.zip` |
| [`docs/`](docs/) | 需求、技术说明、开发状态、发布流程与表冠资料 |

## 许可证

采用 [GNU Affero 通用公共许可证第 3 版](LICENSE)（`AGPL-3.0-only`）。界面框架采用 [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI)（`AGPL-3.0-only`）。
