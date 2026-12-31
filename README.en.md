# Accessibility Keeper

[日本語](README.md) | **English** | [한국어](docs/README.ko.md) | [简体中文](docs/README.zh-CN.md) | [繁體中文](docs/README.zh-TW.md) | [Русский](docs/README.ru.md) | [Português (Brasil)](docs/README.pt-BR.md) | [Bahasa Indonesia](docs/README.id.md) | [Türkçe](docs/README.tr.md) | [Español](docs/README.es.md)

A Vector / Xposed module that keeps an app’s accessibility permission and shortcuts when you force stop it. The force stop still ends the app’s process as usual.

## Features

- Only accessibility services you’ve enabled are covered. You can turn this feature on or off for each app. It’s on for all apps by default.
- Choose what happens after a force stop.
  - **Wait until the app is opened again** (default) resumes the service when you open the app.
  - **Reconnect right away** restarts the accessibility service immediately.

## Requirements

- Samsung Galaxy running One UI on Android 15–17 (`arm64-v8a`).
- Requires Android 15 (`minSdk = 35`) or later and targets Android 17 (`targetSdk = 37`).
- Vector (libxposed API 102).

## Usage

1. Install the signed release APK from [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) or [GitHub Releases](https://github.com/OneUI-Mods/accessibility-keeper/releases).
2. Enable Accessibility Keeper in Vector and set the scope to **System Framework**.
3. Restart the device once. Vector applies subsequent updates through hot reload.
4. Open Accessibility Keeper and choose what happens after a force stop and which apps to cover.

## Limitations

- After a reboot, force stops that occur before the module starts are not covered.
- While the service is waiting, Settings may show it as not working.

## Bootloop protection

`SystemServerCrashGuard` marks startup as complete once `system_server` has run reliably for 50 seconds. If it detects 3 consecutive incomplete startups in a 600-second window, it automatically pauses hook registration.

You can check the status under **Bootloop protection** in the app. Tap **Reset crash protection** to resume hooks the next time you restart the device or reload the module. Hooks also resume automatically when you update the module or an OS update changes `Build.FINGERPRINT`.

## Supported languages

Both the app UI and README support **10 languages**:

- Japanese, English, Korean, Simplified Chinese, Traditional Chinese, Russian, Portuguese (Brazil), Indonesian, Turkish, and Spanish

The app follows your system language by default and supports Android 13+ per-app language settings (`localeConfig`) in system Settings.

## Appearance

The app supports Material 3 light and dark themes. Turn on **Material You** in the app to use dynamic colors based on your wallpaper. Turn it off to restore the default blue theme.

## Startup and memory use

- On normal startup, the module reuses DexKit results from a persistent cache for each feature. It repeats the analysis only when those results are no longer valid, such as when a system update changes the framework structure or you update the module.
- The release APK uses R8 to shrink code and resources and includes only the `arm64-v8a` ABI and the 10 supported locales (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`). This reduces the APK size and the memory occupied by DEX code in `system_server`.

## License

Accessibility Keeper is released under the [MIT License](LICENSE). Open **Open-source licenses** in the app to view licenses for the app and its dependencies, including DexKit, in the same full-screen reader. You can search the list and copy the license text.

## Support development

If this project helps you, consider supporting my work on [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Support development](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
