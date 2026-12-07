# AudFrame 本地开发环境与构建指南 (ENV_SETUP.md)

## 1. 环境要求
- **JDK**：Eclipse Temurin JDK 17+（推荐 17）
- **Android SDK**：`platforms;android-35`、`build-tools;35.0.0`、`platform-tools`
- **Gradle**：使用仓库自带 Gradle Wrapper（`.\gradlew.bat` / `./gradlew`），无需手工预装全局 Gradle

## 2. Windows 环境变量检查
在本机 PowerShell 中执行以下检查，确保全部正常输出：
```powershell
java -version
echo $env:ANDROID_HOME
```
本机标准 Android SDK 路径为：
```text
%LOCALAPPDATA%\Android\Sdk
```
`local.properties`（已加入 `.gitignore`，不入库）应包含：
```properties
sdk.dir=C\:\\Users\\<YourUser>\\AppData\\Local\\Android\\Sdk
```

## 3. 常用验证命令（开发与 Coding Agent 门禁）
```powershell
# 1. 秒级纯 JVM 核心算法与 AI 协议单元测试（无需 Android 设备）
.\gradlew.bat :core-domain:test :core-ai:test

# 2. 全工程单元测试 + Debug APK 构建
.\gradlew.bat testDebugUnitTest assembleDebug

# 3. 安装 Debug 包到已连接的真机（需开启 USB 调试）
.\gradlew.bat installDebug
```

## 4. 常见问题排查
- **首次构建慢**：Gradle 首次拉取依赖需要稳定的网络（国内如遇超时可在 `~/.gradle/init.gradle.kts` 配置镜像源）。
- **Android SDK 许可证未接受**：执行 `sdkmanager --licenses` 并全部输入 `y`。
- **零费用调试**：在 App 设置页或 `AppContainer` 默认开启 `Offline Fixture` 模式，无需填入付费 API Key 即可跑通完整多模态流水线。
