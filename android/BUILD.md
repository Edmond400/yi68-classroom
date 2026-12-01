# 艺68 Android｜构建与签名

客户端在 Android 工程目录独立构建，不需 D1、R2、Worker 或站点管理员凭据。网站开源基线为
[fc9f79b](https://github.com/Edmond400/yi68-classroom/commit/fc9f79bcb06a6a3af7838eb18aae5ef554c70f48)。
线上业务仍从 https://thuart68.cn 加载。测试不会把合成数据写入线上系统。

## 环境

- 完整 JDK 17（需要编译器；仅有 Java 运行时不够）。
- Android SDK 平台 36、Build Tools 36.0.0；设备验收另装 Platform Tools。
- Gradle Wrapper 8.13、Android Gradle Plugin 8.13.2、Kotlin 2.2.21；依赖固定在 Gradle 文件。
- 首次运行要能连接官方 Gradle、Google Maven、Maven Central；请用已接受适用许可的 Android SDK。
- 脚本读取 ANDROID_SDK_ROOT 或 ANDROID_HOME。Windows 在 PowerShell 中运行。

## 构建测试 APK

在源代码包的 android 目录：

    bash scripts/build-apk.sh debug

Windows：

    .\scripts\build-apk.ps1 debug

命令包含 Kotlin 单元测试、Android Lint、APK 编译和 apksigner 校验，产物在 dist/。
测试版应用名「艺68测试版」，应用 ID cn.thuart68.app.debug。
测试环境另可运行 node tests/save-stream.test.mjs（Node.js 24、unzip；使用同包内的 lib/album-export.ts 开源基线）。
分支 CI 的模拟器入口为 scripts/ci-emulator.sh，要求 Linux、KVM 和 Android 15 Google APIs x86_64 镜像。
生产接口的 CI 检查仅做只读 HTTP 请求，不提交表单、照片或评论。

## 正式发布与升级

正式应用 ID 是 cn.thuart68.app，正式 APK 必须为非 debuggable 并使用项目独立且可持续保管的密钥。
如果已经装过这个正式包，必须沿用原证书；没有原证书不要用新密钥签同包名。
首次正式签名由持有人在受控环境建立专用密钥，并完成私密、加密的持久备份；密钥库与口令分开保管。
不要把私钥、密码、Android 构建缓存或真实业务数据提交到 Git、CI 日志、普通交付包或聊天记录。

以下变量由本地私密环境注入：YI68_KEYSTORE（完整路径）、YI68_STORE_PASSWORD、YI68_KEY_ALIAS、YI68_KEY_PASSWORD。
四个变量都就绪后运行：

    bash scripts/build-apk.sh release

Windows：

    .\scripts\build-apk.ps1 release

未设密钥的 assembleRelease 仅是编译检查，产物是未签名 APK，不可作为正式安装包。脚本的 release 模式会拒绝缺少签名的构建。
正式更新同时保持包名和密钥不变；递增 app/build.gradle.kts 的默认 versionCode 并更新 versionName。
yi68TestVersionCode 只用于隔离的覆盖安装测试，发正式包不传这个 Gradle 参数。
验证覆盖安装用两个同签名、不同 versionCode 的包执行 adb install -r，并实测登录/网站设置，不使用卸载重装。
CI 的调试密钥可随构建环境变化：独立 CI 产出的两个同包名测试 APK 不一定能互相覆盖。
