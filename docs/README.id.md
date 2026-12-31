# Accessibility Keeper

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | **Bahasa Indonesia** | [Türkçe](README.tr.md) | [Español](README.es.md)

Modul Vector / Xposed yang mempertahankan izin aksesibilitas dan pintasan aplikasi saat Anda memaksa berhenti aplikasi tersebut. Proses aplikasi tetap berhenti seperti biasa.

## Fitur

- Hanya layanan aksesibilitas yang Anda aktifkan sendiri yang ditangani. Anda dapat menyalakan atau mematikan fitur ini untuk tiap aplikasi (aktif untuk semua secara default).
- Pilih perilaku setelah paksa berhenti:
  - **Tunggu hingga aplikasi dibuka kembali** (default) melanjutkan layanan saat Anda membuka aplikasi.
  - **Hubungkan ulang segera** langsung memulai ulang layanan aksesibilitas.

## Persyaratan

- Samsung Galaxy dengan One UI pada Android 15–17 (`arm64-v8a`).
- Memerlukan Android 15 (`minSdk = 35`) atau lebih baru dan menargetkan Android 17 (`targetSdk = 37`).
- Vector (libxposed API 102).

## Cara penggunaan

1. Pasang APK rilis bertanda tangan dari [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) atau [GitHub Releases](https://github.com/OneUI-Mods/accessibility-keeper/releases).
2. Aktifkan Accessibility Keeper di Vector dan atur cakupannya ke **Kerangka Sistem (System Framework)**.
3. Mulai ulang perangkat satu kali. Pembaruan berikutnya diterapkan melalui muat ulang panas (hot reload) Vector.
4. Buka Accessibility Keeper lalu pilih perilaku setelah paksa berhenti dan aplikasi yang ingin dilindungi.

## Batasan

- Setelah mulai ulang perangkat, paksa berhenti yang terjadi sebelum modul mulai berjalan tidak tercakup.
- Saat layanan dalam status menunggu, Pengaturan sistem mungkin menampilkannya sebagai tidak berfungsi.

## Perlindungan bootloop

`SystemServerCrashGuard` menandai startup selesai setelah `system_server` berjalan stabil selama 50 detik. Jika terdeteksi 3 startup tak lengkap berturut-turut dalam jendela 600 detik, pendaftaran hook dijeda secara otomatis.

Anda dapat memeriksa statusnya di **Perlindungan bootloop** dalam aplikasi. Ketuk **Atur ulang perlindungan crash** untuk melanjutkan hook pada mulai ulang perangkat atau muat ulang modul berikutnya. Hook juga aktif kembali otomatis ketika modul diperbarui atau pembaruan OS mengubah `Build.FINGERPRINT`.

## Bahasa yang didukung

UI aplikasi dan README mendukung **10 bahasa**:

- Jepang, Inggris, Korea, Tionghoa Sederhana, Tionghoa Tradisional, Rusia, Portugis (Brasil), Indonesia, Turki, dan Spanyol

Secara default aplikasi mengikuti bahasa sistem dan mendukung pengaturan **Bahasa aplikasi** per-aplikasi pada Android 13+ (`localeConfig`) melalui Pengaturan sistem.

## Tampilan

Mendukung tema terang dan gelap Material 3. Aktifkan **Material You** di aplikasi untuk warna dinamis mengikuti wallpaper, atau matikan untuk kembali ke tema biru standar.

## Startup dan penggunaan memori

- Pada startup normal, modul memakai ulang hasil DexKit dari cache permanen untuk tiap fitur dan hanya menganalisis ulang saat cache tidak lagi valid, seperti setelah pembaruan sistem atau pembaruan modul.
- APK rilis memakai R8 untuk mengecilkan kode dan sumber daya serta hanya menyertakan ABI `arm64-v8a` dan 10 bahasa yang didukung (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`), sehingga memperkecil ukuran APK dan penggunaan memori DEX di `system_server`.

## Lisensi

Accessibility Keeper dirilis di bawah [MIT License](../LICENSE). Buka **Lisensi sumber terbuka** di aplikasi untuk mencari, melihat, dan menyalin lisensi aplikasi beserta dependensinya termasuk DexKit dalam tampilan layar penuh.

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
