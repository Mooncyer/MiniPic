# MiniPic 发布与签名流程

当前发布目标为 **0.2.2-Beta（versionCode 26，分支 `0.2.2-Beta`）**。下方旧版本的产物及覆盖安装记录仅作历史参考。

## 打包与命名规范

如无必要，不再提供 ABI 分包；APK 文件命名应形如 `MiniPic-v0.2.0.apk`（无分包）或 `MiniPic-v0.2.0-armeabi-v7a.apk`（如有分包）。

MiniPic 为纯 Kotlin/Android 原生项目，不包含 native `.so`，已关闭冗余 `splits.abi`，仅产出单一 Release APK（不附加 `-release` 后缀）。

## 仓库外签名配置（本地）

项目已有长期发布签名；真实 keystore 与属性文件必须保存在仓库外的安全目录。通过环境变量 `MINIPIC_KEYSTORE_PROPERTIES` 指向外部 `keystore.properties`（未设置时 Gradle 默认查找相对路径 `../../../MiniPic-signing/keystore.properties`）。

仓库根目录的 `keystore.properties.example` 仅为占位模板。`storeFile` 建议使用 keystore 的绝对路径；Windows 属性值建议用 `/` 路径分隔符。

```properties
storeFile=/absolute/path/to/minipic-release.jks
storePassword=YOUR_KEYSTORE_PASSWORD
keyAlias=minipic-release
keyPassword=YOUR_KEY_PASSWORD
```

不要提交真实密钥库（如 `.jks`、`.p12`）、密码或属性文件，也不要在文件名中存放明文密码或别名。

## GitHub Actions 签名构建

仓库已提供 [`Build Signed Release APK`](../../.github/workflows/build-release-apk.yml) 工作流（支持 `*-beta`、`*-Beta`、`release/**` 分支推送与 `workflow_dispatch` 手动触发），需提前配置以下 4 个加密 Secrets：

- `MINIPIC_KEYSTORE_BASE64`：发布 `.p12`/`.jks` 文件的 Base64 内容
- `MINIPIC_STORE_PASSWORD`：密钥库密码
- `MINIPIC_KEY_ALIAS`：私钥别名
- `MINIPIC_KEY_PASSWORD`：私钥密码

工作流在 `$RUNNER_TEMP` 中安全转义生成临时 `keystore.properties`，执行 `clean testDebugUnitTest lintDebug assembleDebugAndroidTest assembleRelease`，运行 `apksigner` / `aapt2` 校验并生成 `SHA256SUMS.txt` 后上传 Artifact，并在 `if: always()` 中清理临时签名文件。

## 本地构建签名包

在 JDK 17 与 Android SDK 36 环境下进入 `android/`：

```powershell
$env:MINIPIC_KEYSTORE_PROPERTIES = Join-Path $env:USERPROFILE '.config\minipic\keystore.properties'
cd android
.\gradlew.bat clean testDebugUnitTest lintDebug assembleDebugAndroidTest assembleRelease
```

```bash
export MINIPIC_KEYSTORE_PROPERTIES="$HOME/.config/minipic/keystore.properties"
cd android
./gradlew clean testDebugUnitTest lintDebug assembleDebugAndroidTest assembleRelease
```

未配置签名时，Gradle 默认会拒绝 Release 打包；仅在 CI 无签名验证等场景下显式传入 `-PallowUnsignedRelease=true`。

输出目录为 `android/app/build/outputs/apk/release/`：

- `app-release.apk`

当前没有 native `.so`，已禁用 ABI 分包，仅生成单个 Release 包。

## 验证签名与版本

```bash
"$ANDROID_SDK_ROOT/build-tools/36.0.0/apksigner" verify --verbose --print-certs \
  android/app/build/outputs/apk/release/app-release.apk
```

确认 `applicationId` 为 `mini.pic`、`versionCode` 为 `26`、`versionName` 为 `0.2.2-Beta`，并核对发布证书 SHA-256（证书指纹仅在受保护的发布记录中比对，不写入仓库文档）。

## 密钥维护

- 独立备份 keystore 与密码，至少保存两份离线副本。
- 更新必须继续使用同一长期发布证书，否则 Android 会拒绝覆盖安装。
- 不在 Gradle 文件、代码、日志、文件名或公开文档中写入密码。

## GitHub Release 清单

发布 GitHub Release（如 `0.2.2-Beta`）时附加以下文件（如无必要，不再提供 ABI 分包；APK 文件命名应形如 `MiniPic-v0.2.0.apk`（无分包）或 `MiniPic-v0.2.0-armeabi-v7a.apk`（如有分包））：

- `MiniPic-v<version>.apk`（若未来确有必要启用分包，则形如 `MiniPic-v<version>-armeabi-v7a.apk`）
- `SHA256SUMS.txt`
- `RELEASE_NOTES.md`

上传前再次确认 APK 的 `applicationId`、版本号、签名方案（v1/v2）和 SHA-256；不要上传 keystore、签名 properties、Gradle `build/` 目录或个人数据。
