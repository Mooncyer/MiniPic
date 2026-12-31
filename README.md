# MiniPic

[![Android CI](https://github.com/Mooncyer/MiniPic/actions/workflows/android.yml/badge.svg)](https://github.com/Mooncyer/MiniPic/actions/workflows/android.yml)
[![License: AGPL v3](https://img.shields.io/badge/License-AGPL--v3-blue.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Mooncyer/MiniPic?display_name=tag)](https://github.com/Mooncyer/MiniPic/releases)

MiniPic 是一款面向 Android 智能手表的原生图库与漫画阅读器，优先适配 OPPO Watch OWW211。它面向小尺寸屏幕重新组织图片浏览、缩放、文件管理和长图阅读体验，并支持使用手表表冠进行滚动和缩放。

MiniPic 的源码仓库为 [github.com/Mooncyer/MiniPic](https://github.com/Mooncyer/MiniPic)。

MiniPic is a native Android gallery and comic reader designed for smartwatches, with OPPO Watch OWW211 as the primary target device.

## 项目概览

| 项目 | 内容 |
| --- | --- |
| 应用名称 | MiniPic / 图库 |
| Application ID | `mini.pic` |
| 版本 | `0.2.1` / `versionCode 25` |
| 界面语言 | 跟随 Android 系统语言，支持简体中文和英文，默认资源为英文 |
| 主要设备 | OPPO Watch OWW211，Android 11，378 × 496 |
| 最低系统 | Android API 23 |
| 编译 / 目标 SDK | 36 / 35 |
| 技术栈 | Kotlin 2.5.0、Android View、MiniUI 0.2.0-Beta、RecyclerView 1.4.0、ExifInterface 1.4.2 |
| 构建工具 | Gradle Wrapper 9.9.4、Android Gradle Plugin 9.5.3 |
| 支持 ABI | `armeabi-v7a`、`arm64-v8a`、Universal |
| 许可证 | [GNU AGPL-3.0](LICENSE) |

0.2.1 带来刚性相对静止切图、占位页立即切换与并行解码、设置/操作页实时悬停预览、漫画模式动态解码窗口、删除/移动/隐藏原地保留浏览位置与复制瞬时返回、图片重命名（支持前导 `.` 显隐联动）、无描边高对比相册标题底栏、相册置顶、6 态相册/图片排序以及全应用弹窗右滑返回。历史安装包与更新说明见 [GitHub Releases](https://github.com/Mooncyer/MiniPic/releases)。

## 功能

### 图库

- 扫描设备本地图片并按目录聚合为相册。
- 支持 JPG、JPEG、PNG、WebP 和 GIF。
- 支持缓存、隐藏目录、隐藏图片、主页相册筛选、相册置顶（后置顶在前，双列行优先）以及按修改时间、名称或大小升/降序排列。长按相册可置顶/取消置顶、重命名、隐藏或公开、重置封面、移出相册或删除。
- 使用 RecyclerView 和异步封面解码，减少图库页面的首屏负担。
- 支持通过 Android `image/*` 外部打开方式查看图片。

### 单图查看

- 支持缩放、平移和连续切换图片；表冠以屏幕中心、双击后滑动以第二次触点、双指缩放以两指中点作为缩放锚点。
- 处理 EXIF 方向，避免旋转照片显示方向错误。
- 高倍率查看时按当前视口解码图片区域，降低大图一次性加载的内存压力。
- 支持复制、移动、重命名（支持前导 `.` 自动切换显隐）、删除、临时旋转、设置封面以及隐藏或公开图片；删除、移动、隐藏时原地保留当前相册浏览位置，复制后零重解码瞬时返回。适屏时相邻图随手指滑入；放大时优先平移，到达上下边缘后才开始切图拖动。松手时净拖距离超过 20 dp 翻一张，否则回弹；首尾不循环。
- 查看器按实际视口预取前后各一张并支持并行解码与占位页立即切换，切图全程两图保持刚性相对静止，动画图只预取首帧，成为当前图片后播放；失败不会跳过坏图。
- 表冠换算后累计到 80 即请求翻页。快速滚动也逐张显示，不跨过仍在加载的图片。普通看图与漫画的表冠缩放响应为原先的 75%，触摸缩放和其他滚动不变。

### 漫画模式

- 按自然数字顺序排列文件名，例如 `1、2、10`，不会按字典序变成 `1、10、2`。
- 将相册内图片按屏幕宽度纵向连续拼接，适合阅读连续漫画页面。
- 支持触摸拖动、惯性滚动和缩放；表冠以屏幕中心、双击滑动以第二次按压点、双指缩放以双指中点作为锚点。
- 只异步加载当前视口及附近页面，并回收远离视口的 Bitmap。
- 可设置表冠用于漫画缩放，或关闭缩放后用于滚动漫画内容。

### 手表交互

- 相册主页标题可点击退出应用。
- 表冠灵敏度可配置为 10%–200%，默认 40%；普通页面、单图查看和漫画模式共用该设置。
- 漫画模式可选择表冠缩放或滚动内容。

### 品牌图标

- 应用图标来源于用户修改后的 `design/branding/icon.png`，源图保持不变。
- 已生成真正的 PNG launcher 图标：`mipmap-mdpi` 48×48、`mipmap-hdpi` 72×72、`mipmap-xhdpi` 96×96、`mipmap-xxhdpi` 144×144、`mipmap-xxxhdpi` 192×192。


## 界面参考

仓库中保留了早期的相册界面设计参考：

![MiniPic 相册界面设计参考](design/reference/相册界面UI设计稿.png)

实际界面和交互以当前源码及设备构建结果为准。

## 快速开始

### 环境要求

- JDK 17
- Android SDK Platform 36
- 可用的 Android SDK Build Tools
- Windows、macOS 或 Linux 均可使用仓库中的 Gradle Wrapper

### 获取源码

```bash
git clone https://github.com/Mooncyer/MiniPic
cd MiniPic/android
```

### 构建 Debug APK

Windows PowerShell：

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

macOS / Linux：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Debug APK 输出目录：

```text
android/app/build/outputs/apk/debug/
```

安装到已连接的 Android 设备：

```bash
adb install -r app/build/outputs/apk/debug/app-universal-debug.apk
```

首次构建前，请确保 `JAVA_HOME` 指向 JDK 17，并且 Android SDK 已正确配置。也可以通过 Android Studio 打开 `android/` 目录进行构建。

推送或提交 Pull Request 后，GitHub Actions `Android CI` 会自动运行 Gradle Wrapper 校验、JVM 单元测试、Android Lint、Debug / `androidTest` 编译以及无签名 R8 Release 构建检查；签名 Release APK 可通过 `Build Signed Release APK` 工作流或按 [`docs/maintenance/RELEASING.md`](docs/maintenance/RELEASING.md) 本地构建。需要实体设备的 instrumentation 测试仍按 [`CONTRIBUTING.md`](CONTRIBUTING.md) 和维护文档手动运行。

## Release 构建与签名

Release 构建不应把 keystore、密码或真实签名配置提交到 Git。没有签名配置时，Gradle 仍可以生成本地 Release 构建，但交付前必须使用 `apksigner` 检查 APK 是否由正确的发布证书签名。

创建仓库外的 `keystore.properties`，内容格式如下：

```properties
storeFile=/absolute/path/to/minipic-release.jks
storePassword=YOUR_KEYSTORE_PASSWORD
keyAlias=minipic-release
keyPassword=YOUR_KEY_PASSWORD
```

Windows PowerShell 示例：

```powershell
$env:MINIPIC_KEYSTORE_PROPERTIES = 'D:\secure\minipic\keystore.properties'
.\gradlew.bat clean testDebugUnitTest lintDebug assembleRelease
```

macOS / Linux 示例：

```bash
export MINIPIC_KEYSTORE_PROPERTIES="$HOME/.config/minipic/keystore.properties"
./gradlew clean testDebugUnitTest lintDebug assembleRelease
```

可参考仓库中的配置模板 [`keystore.properties.example`](keystore.properties.example) 和发布说明 [`docs/maintenance/RELEASING.md`](docs/maintenance/RELEASING.md)。真实 keystore、密码和属性文件必须保存在仓库外，并加入本机的 Git 忽略规则。

Release APK 输出目录：

```text
android/app/build/outputs/apk/release/
```

构建 ABI 分包时会生成：

- `app-universal-release.apk`
- `app-armeabi-v7a-release.apk`
- `app-arm64-v8a-release.apk`

当前应用及依赖没有 native `.so`，因此不同 ABI 包的体积可能相同；ABI 分包主要用于兼容性和分发选择。

## 权限与隐私

MiniPic 以设备本地图片为核心，不需要账号，也没有网络服务依赖。应用当前未声明 Internet 权限。

图库扫描和文件操作会根据 Android 版本申请相应的本地存储权限：

- Android 13 及以上使用图片读取权限。
- 较旧系统使用 `READ_EXTERNAL_STORAGE` 等兼容权限。
- Android 11 及以上支持 `MANAGE_EXTERNAL_STORAGE`，并保留 MediaStore 只读回退路径。

`MANAGE_EXTERNAL_STORAGE` 受到 Google Play 严格限制。如果未来面向 Google Play 发布，需要重新评估为 MediaStore 和用户明确授权为主的存储方案。

## 已知限制

- 当前主要在 OPPO Watch OWW211（Android 11，378 × 496）上开发和验收，其他手表需要单独测试。
- ADB 的 `input roll` 不能完全模拟实体表冠的方向、刻度和连续滚动手感。
- 长篇漫画、高倍率图片和大量相册可能带来更高的内存和解码压力。
- 权限拒绝、URI 写入授权、删除确认等流程仍应在目标设备上进行端到端验证。
- 当前版本尚未发布到 Google Play 或其他应用商店。

## 项目结构

```text
android/                         Android 工程和活跃源码
├── app/src/main/java/mini/pic/
│   ├── MainActivity.kt          页面调度、权限、导航、状态保存与表冠协调
│   ├── GalleryModel.kt          扫描（深度与目录跳过）、排序、路径和数学规则
│   ├── GalleryCache.kt          相册缓存原子读写
│   ├── AlbumFolders.kt          相册目录编辑与系统/公共目录保护
│   ├── PhotoVisibility.kt       图片隐藏/公开原子占位重命名
│   ├── MediaOperations.kt       复制/移动/删除、文件名净化与 URI 校验
│   ├── ImageDecoding.kt         元数据、EXIF、采样、区域、封面与漫画解码
│   ├── PhotoView.kt             单图缩放平移与区域高精度叠加
│   ├── MangaView.kt             漫画连续阅读画布
│   ├── ZoomGestureHelper.kt     共用的双击滑动与双指缩放手势
│   ├── GestureFrameLayout.kt    边缘手势容器
│   ├── PhotoSwipe.kt            纵向越界翻页与速度判定状态机
│   ├── MangaProgress.kt         漫画按相册断点续读持久化与迁移
│   ├── MotionSwitchRow.kt       受动效令牌驱动的统一开关控件
│   ├── AlbumItemAnimator.kt     对齐动效令牌的相册网格动画
│   ├── AppExecutors.kt          跨重建保留的文件 I/O 执行器
│   └── AppIntents.kt            检查更新跳转 Intent
├── app/src/test/                71 项 JVM 单元测试
└── app/src/androidTest/         51 项设备 instrumentation 回归测试

docs/                            需求、技术、维护和硬件文档
design/                          设计源、参考图和品牌素材
archive/                         历史快照、设备记录和测试素材
```

更多资料：

- [开发状态](docs/maintenance/DEVELOPMENT_STATUS.md)
- [技术说明](docs/maintenance/TECHNICAL.md)
- [发布与签名流程](docs/maintenance/RELEASING.md)
- [需求基线](docs/requirements/MiniPic_Elementary_Design.md)
- [OPPO Watch 表冠调研](docs/hardware/OPPOWatch_Crown.md)

## 许可证

MiniPic 的代码和仓库文档按 [GNU Affero General Public License v3.0](LICENSE) 发布。发布或修改应用时请同时遵守 AGPL-3.0 的源代码提供和许可证通知要求。Android Gradle Plugin、Kotlin、Material Components、RecyclerView 和 ExifInterface 等第三方依赖仍受各自许可证约束。

## 参与开发

欢迎通过 GitHub Issues 反馈设备兼容性、图片格式、权限流程和交互问题。提交问题时请尽量附上：

- 手表型号和 Android 版本。
- MiniPic 版本号。
- 复现步骤和预期行为。
- 不涉及隐私的日志或截图。

提交 Pull Request 前，建议至少运行：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```
