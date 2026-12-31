# Accessibility Keeper

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | **繁體中文** | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

即使強制停止應用程式，也能保留其無障礙權限與捷徑的 Vector / Xposed 模組。應用程式程序本身仍會照常結束。

## 功能特色

- 僅涵蓋使用者自行啟用的無障礙服務，可針對個別應用程式開啟或關閉權限保留（預設全部開啟）。
- 可選擇強制停止後的動作：
  - **等到下次開啟應用程式**（預設）：再次開啟該應用程式時恢復服務。
  - **立即重新連線**：立刻重新啟動無障礙服務。

## 相容環境

- 執行 Android 15–17 的 Samsung Galaxy / One UI（`arm64-v8a`）。
- 安裝需要 Android 15（`minSdk = 35`）以上版本，目標為 Android 17（`targetSdk = 37`）。
- Vector（libxposed API 102）。

## 使用方式

1. 從 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/accessibility-keeper/releases) 安裝已簽章的發行版 APK。
2. 在 Vector 中啟用 Accessibility Keeper，並將作用域設為 **系統框架**。
3. 僅首次需要重新啟動裝置；之後更新會透過 Vector 熱重載自動套用。
4. 開啟 Accessibility Keeper，選擇強制停止後的行為與目標應用程式。

## 限制

- 裝置重新開機後、模組啟動前即被強制停止的應用程式不受涵蓋。
- 服務處於等待狀態時，系統設定畫面可能會顯示為「無法運作」。

## 開機循環保護

`SystemServerCrashGuard` 在 `system_server` 啟動後穩定運作滿 50 秒時判定啟動完成。若在 600 秒內連續偵測到 3 次未完成啟動，會自動暫停 Hook 註冊。

可在應用程式的 **開機循環保護** 檢視狀態；點擊 **重設崩潰保護** 可於下次重新啟動裝置或重新載入模組時恢復 Hook。更新模組或系統更新使 `Build.FINGERPRINT` 變更時也會自動恢復。

## 支援語言

應用程式介面與 README 均支援 **10 種語言**：

- 日語、英語、韓語、簡體中文、繁體中文、俄語、葡萄牙語（巴西）、印尼語、土耳其語、西班牙語

預設跟隨系統語言，並支援 Android 13 以上系統的**應用程式語言**設定（`localeConfig`），可在系統設定中個別切換應用程式顯示語言。

## 外觀

支援 Material 3 淺色與深色主題。在應用程式內開啟 **Material You** 可依桌布套用動態配色，關閉則恢復預設藍色主題。

## 啟動與記憶體使用量

- 依功能將 DexKit 分析結果儲存至持久化快取，於一般啟動時直接重用；僅在系統更新改變框架內部結構或更新模組導致快取失效時才重新分析。
- 發行版 APK 以 R8 縮減程式碼與資源，僅保留 `arm64-v8a` ABI 與支援的 10 種語言資源（`en`、`ja`、`ko`、`zh-rCN`、`zh-rTW`、`ru`、`pt-rBR`、`in`、`tr`、`es`），縮減 APK 體積與 `system_server` 中 DEX 所占用的記憶體。

## 授權

Accessibility Keeper 依 [MIT License](../LICENSE) 釋出。可在應用程式內的 **開放原始碼授權** 透過全螢幕檢視器搜尋與複製應用程式本體及 DexKit 等相依函式庫的授權全文。

## 支持開發

如果這個專案對你有幫助，歡迎透過 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的開發工作。

[![支持開發](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
