# Accessibility Keeper

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | **简体中文** | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

即使强行停止应用，也能保留其无障碍权限与快捷方式的 Vector / Xposed 模块。应用进程本身仍会照常终止。

## 功能特性

- 仅针对用户主动启用的无障碍服务，可按应用单独开关权限保留（默认全部开启）。
- 可选择强行停止后的恢复策略：
  - **等待下次打开应用**（默认）：再次打开应用时自动恢复服务。
  - **立即重新连接**：立即重新启动无障碍服务。

## 环境要求

- 运行 Android 15–17 的三星 Galaxy / One UI（`arm64-v8a`）。
- 安装需要 Android 15（`minSdk = 35`）及以上版本，目标为 Android 17（`targetSdk = 37`）。
- Vector（libxposed API 102）。

## 使用方法

1. 从 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/accessibility-keeper/releases) 安装已签名的发布版 APK。
2. 在 Vector 中启用 Accessibility Keeper，并将作用域设为 **系统框架**。
3. 仅需首次重启一次设备；后续更新通过 Vector 热重载即可生效。
4. 打开 Accessibility Keeper，选择强行停止后的行为与目标应用。

## 限制说明

- 设备重启后、模块开始工作前被强行停止的应用不在保护范围内。
- 服务处于等待状态时，系统设置页面可能会将其显示为“未运行”。

## 启动循环保护

`SystemServerCrashGuard` 在 `system_server` 启动后稳定运行满 50 秒时标记启动完成。若在 600 秒窗口内连续检测到 3 次未完成启动，将自动暂停 Hook 注册。

你可以在应用的 **启动循环保护** 中查看状态；点击 **重置崩溃保护** 可在下次重启或重新加载模块时恢复 Hook。更新模块或系统更新导致 `Build.FINGERPRINT` 变更时也会自动恢复。

## 支持语言

应用界面与 README 均支持 **10 种语言**：

- 日语、英语、韩语、简体中文、繁体中文、俄语、葡萄牙语（巴西）、印度尼西亚语、土耳其语、西班牙语

默认跟随系统语言，并支持 Android 13 及以上系统的**应用语言**设置（`localeConfig`），可在系统设置中单独切换应用显示语言。

## 外观

支持 Material 3 浅色与深色主题。在应用中开启 **Material You** 可随壁纸应用动态取色，关闭则恢复默认蓝色主题。

## 启动与内存占用

- 按功能将 DexKit 分析结果保存至持久化缓存并在常规启动时直接复用；仅在系统更新改变框架内部结构或模块更新导致缓存失效时重新分析。
- 发布版 APK 通过 R8 缩减代码与资源，仅保留 `arm64-v8a` ABI 和支持的 10 种语言资源（`en`、`ja`、`ko`、`zh-rCN`、`zh-rTW`、`ru`、`pt-rBR`、`in`、`tr`、`es`），有效降低 APK 体积与 `system_server` 中的 DEX 内存占用。

## 许可证

Accessibility Keeper 基于 [MIT License](../LICENSE) 发布。可在应用内的 **开源许可证** 页面使用统一全屏阅读器查看、搜索并复制应用本体及 DexKit 等依赖库的许可证全文。

## 支持开发

如果这个项目对你有帮助，欢迎通过 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的开发工作。

[![支持开发](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
