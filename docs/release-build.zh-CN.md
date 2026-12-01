# 发布构建与签名

当前发布版本：`0.1.0`，versionCode `5`，正式包名 `com.spektra.latent`。调试构建仍使用 `com.spektra.latent.dev`。两个包的数据独立，不自动迁移。

## 构建

使用 JDK 17 和仓库指定的 Android SDK、NDK、CMake。先按照 [小菲运行环境说明](filin-ubuntu.zh-CN.md)生成 `build/filin-runtime`；默认 APK 包含 ARM64 手机和 x86_64 的 Ubuntu/DSH 运行环境。

```powershell
.\gradlew.bat :app:assembleRelease --console=plain
```

配置签名后，输出 `app/build/outputs/apk/release/app-release.apk`。没有私有签名配置时仍可构建，但输出为未签名 APK，不能直接安装。`-PfilinWithoutRuntime=true` 构建不包含内置助手；分架构参数见运行环境说明。

## 私有签名配置

默认读取用户目录中的 `.android/spektramat-release/signing.properties`，或通过环境变量 `SPEKTRAMAT_SIGNING_PROPERTIES` 指定配置文件的绝对路径。配置内容如下，路径使用正斜杠：

```properties
storeFile=C:/private/spektramat-release.p12
storePassword=YOUR_PRIVATE_STORE_PASSWORD
keyAlias=spektramat
keyPassword=YOUR_PRIVATE_KEY_PASSWORD
```

配置与密钥必须保存在仓库外。首次建立正式签名后，后续发布继续使用同一密钥。应独立安全备份配置和密钥；遗失后无法为已安装的正式包提供兼容的覆盖更新。不要将私钥、密码或配置上传 Git 或发布附件。

## 本次合并范围

- 将 App 拆分为壳、摄影核心、插件 API、MCP 和智能体模块，包含示例插件。
- 小菲通过本机 Ubuntu/PRoot 中的 DSH 运行，支持后台任务、服务商配置、技能、Markdown 对话与全局像素悬浮形象。
- 支持 LUT 型号的片边、片门和日期后背，并保留 120 无齿孔等画幅约束。
- 支持简体中文、繁体中文、英文，默认跟随系统，其他系统语言回退英文，设置中可手动切换。
- 包含当前开发分支中的日期后背、项目交互及整卷观片改进。

发布包使用独立正式签名，版本由 `0.1.0-preview.4` 升为 `0.1.0`。已有调试预览版不支持直接覆盖为正式包。
