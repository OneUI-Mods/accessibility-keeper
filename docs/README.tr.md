# Accessibility Keeper

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | **Türkçe** | [Español](README.es.md)

Bir uygulamayı zorla durdurduğunuzda erişilebilirlik iznini ve kısayollarını koruyan bir Vector / Xposed modülüdür. Zorla durdurma işlemi uygulama sürecini her zamanki gibi sonlandırır.

## Özellikler

- Yalnızca sizin etkinleştirdiğiniz erişilebilirlik hizmetleri kapsanır. Bu özelliği uygulama bazında açıp kapatabilirsiniz (varsayılan olarak tümü açıktır).
- Zorla durdurma sonrasında ne olacağını seçebilirsiniz:
  - **Uygulama tekrar açılana kadar bekle** (varsayılan): Uygulamayı açtığınızda hizmet devam eder.
  - **Hemen yeniden bağlan**: Erişilebilirlik hizmetini anında yeniden başlatır.

## Gereksinimler

- Android 15–17 çalıştıran One UI’lı Samsung Galaxy (`arm64-v8a`).
- Android 15 (`minSdk = 35`) veya üzerini gerektirir ve Android 17’yi (`targetSdk = 37`) hedefler.
- Vector (libxposed API 102).

## Kullanım

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) veya [GitHub Releases](https://github.com/OneUI-Mods/accessibility-keeper/releases) üzerinden imzalı sürüm APK’sını yükleyin.
2. Vector’da Accessibility Keeper’ı etkinleştirin ve kapsamı **Sistem Çerçevesi** olarak ayarlayın.
3. Cihazı bir kez yeniden başlatın. Sonraki güncellemeler Vector’un sıcak yeniden yüklemesiyle uygulanır.
4. Accessibility Keeper’ı açın, zorla durdurma sonrası davranışı ve kapsanacak uygulamaları seçin.

## Sınırlamalar

- Yeniden başlatmanın ardından modül çalışmaya başlamadan önce gerçekleşen zorla durdurmalar kapsanmaz.
- Hizmet beklerken Ayarlar ekranı onu çalışmıyor olarak gösterebilir.

## Önyükleme döngüsü koruması

`SystemServerCrashGuard`, `system_server` 50 saniye boyunca kararlı şekilde çalıştığında başlatmayı tamamlanmış olarak işaretler. 600 saniyelik bir pencerede art arda 3 tamamlanmamış başlatma tespit ederse kanca kaydını otomatik olarak duraklatır.

Durumu uygulamadaki **Önyükleme döngüsü koruması** bölümünden kontrol edebilirsiniz. Bir sonraki yeniden başlatmada veya modül yeniden yüklendiğinde kancaları devam ettirmek için **Çökme korumasını sıfırla** seçeneğine dokunun. Modül güncellendiğinde veya bir işletim sistemi güncellemesi `Build.FINGERPRINT` değerini değiştirdiğinde de kancalar otomatik olarak devam eder.

## Desteklenen diller

Hem uygulama arayüzü hem de README **10 dili** destekler:

- Japonca, İngilizce, Korece, Basitleştirilmiş Çince, Geleneksel Çince, Rusça, Portekizce (Brezilya), Endonezce, Türkçe ve İspanyolca

Uygulama varsayılan olarak sistem dilini izler ve Android 13+ sistem Ayarları’ndaki **Uygulama dilleri** (`localeConfig`) özelliğini destekler.

## Görünüm

Material 3 açık ve koyu temalarını destekler. Duvar kağıdınıza göre dinamik renkler kullanmak için uygulamada **Material You** seçeneğini açın; varsayılan mavi temaya dönmek için kapatın.

## Başlangıç ve bellek kullanımı

- Normal başlangıçta modül, her özellik için kalıcı önbellekteki DexKit sonuçlarını yeniden kullanır; yalnızca sistem güncellemesinin çerçeve yapısını değiştirmesi veya modül güncellemesi gibi önbelleğin geçersiz olduğu durumlarda yeniden analiz yapar.
- Yayın APK’sı kod ve kaynakları küçültmek için R8 kullanır ve yalnızca `arm64-v8a` ABI’sini ile desteklenen 10 dili (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`) içerir. Bu sayede APK boyutu ve `system_server` içindeki DEX bellek kullanımı azaltılır.

## Lisans

Accessibility Keeper, [MIT License](../LICENSE) altında yayımlanmıştır. Uygulama içindeki **Açık kaynak lisansları** ekranından uygulama ve DexKit dahil bağımlılıklarının lisanslarını tam ekran okuyucuda arayabilir ve metni kopyalayabilirsiniz.

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
