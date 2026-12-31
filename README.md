# Accessibility Keeper

**日本語** | [English](README.en.md) | [한국어](docs/README.ko.md) | [简体中文](docs/README.zh-CN.md) | [繁體中文](docs/README.zh-TW.md) | [Русский](docs/README.ru.md) | [Português (Brasil)](docs/README.pt-BR.md) | [Bahasa Indonesia](docs/README.id.md) | [Türkçe](docs/README.tr.md) | [Español](docs/README.es.md)

アプリを強制終了しても、ユーザー補助の許可とショートカットを保持する Vector / Xposed モジュールです。アプリのプロセスは通常どおり終了します。

## できること

- 自分で有効にしたユーザー補助サービスだけが対象です。許可の保持はアプリごとにオン・オフを切り替えられます。初期設定ではすべてオンです。
- 強制終了したあとの動作を選べます。
  - **次にアプリを開くまで待つ**（初期設定）を選ぶと、アプリを開いたときにサービスが再開します。
  - **すぐに再接続する** を選ぶと、ユーザー補助サービスがすぐに起動し直します。

## 対応環境

- Android 15〜17 の Galaxy / One UI（`arm64-v8a`）
- インストールには Android 15（`minSdk = 35`）以降が必要です。ターゲットは Android 17（`targetSdk = 37`）です。
- Vector（libxposed API 102）

## 使い方

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) または [GitHub Releases](https://github.com/OneUI-Mods/accessibility-keeper/releases) から署名済みのリリース APK をインストールします。
2. Vector で Accessibility Keeper を有効にします。対象スコープは「システムフレームワーク」です。
3. 初回だけ端末を再起動します。以後は Vector のホット更新で反映されます。
4. Accessibility Keeper を開き、強制終了したあとの動作と対象アプリを選びます。

## 制限

- 端末の再起動後、モジュールが動作を始める前に強制終了したアプリは対象外です。
- 待機中は、設定画面でサービスが「動作していません」と表示されることがあります。

## ブートループ保護

`SystemServerCrashGuard` は、`system_server` が起動後 50 秒間安定して動作すると、起動完了と判定します。600 秒以内に 3 回連続で起動が完了しなかった場合は、フックの登録を自動的に停止します。

アプリの「ブートループ保護」で状態を確認できます。「保護状態をリセット」を押すと、次の端末再起動またはモジュールのリロード時にフックが再開します。モジュールを更新した場合や、OS 更新で `Build.FINGERPRINT` が変わった場合も、自動的に再開します。

## 対応言語

アプリ UI と README は以下の **全 10 言語** に対応しています。

- 日本語、English、한국어、简体中文、繁體中文、Русский、Português (Brasil)、Bahasa Indonesia、Türkçe、Español

初期設定ではシステムの言語に従います。Android 13 以降の OS 設定（**アプリごとの言語** / `localeConfig`）に対応しており、端末の設定からアプリの表示言語を個別に切り替えられます。

## 外観

Material 3 のライトテーマとダークテーマに対応しています。アプリで「Material You」をオンにすると壁紙に合わせたダイナミックカラーが適用され、オフにすると標準のブルーテーマに戻ります。

## 起動とメモリ使用量

- DexKit の解析結果を機能ごとに保存し、通常の起動時は永続キャッシュを使います。システム更新で内部構造が変わった場合やモジュールの更新時など、キャッシュを再利用できないときだけ再解析します。
- リリース APK は R8 でコードとリソースを縮小し、対応 ABI を `arm64-v8a`、言語リソースを対応する 10 言語（`en`、`ja`、`ko`、`zh-rCN`、`zh-rTW`、`ru`、`pt-rBR`、`in`、`tr`、`es`）に絞っています。これにより、APK のサイズと `system_server` 内で DEX が占めるメモリを削減しています。

## ライセンス

Accessibility Keeper は [MIT License](LICENSE) で公開しています。アプリ内の「オープンソースライセンス」では、アプリ本体と DexKit などの依存ライブラリのライセンスを共通の全画面表示で確認できます。一覧の検索とライセンス本文のコピーに対応しています。

## 開発を応援する

このプロジェクトが役に立ったら、[GitHub Sponsors](https://github.com/sponsors/ryuya0124) で開発を応援していただけるとうれしいです。

[![開発を応援する](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
