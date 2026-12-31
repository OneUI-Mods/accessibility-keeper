# Accessibility Keeper

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | **Español**

Un módulo de Vector / Xposed que conserva el permiso de accesibilidad y los accesos directos de una aplicación cuando la detienes a la fuerza. La detención forzada sigue finalizando el proceso de la aplicación con normalidad.

## Funciones

- Solo se protegen los servicios de accesibilidad que hayas activado manualmente. Puedes activar o desactivar esta función por aplicación (activada para todas de forma predeterminada).
- Elige qué ocurre tras una detención forzada:
  - **Esperar hasta volver a abrir la aplicación** (predeterminado) reanuda el servicio cuando abres la app.
  - **Reconectar de inmediato** reinicia el servicio de accesibilidad al instante.

## Requisitos

- Samsung Galaxy con One UI en Android 15–17 (`arm64-v8a`).
- Requiere Android 15 (`minSdk = 35`) o posterior y tiene como destino Android 17 (`targetSdk = 37`).
- Vector (libxposed API 102).

## Uso

1. Instala el APK firmado desde [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) o [GitHub Releases](https://github.com/OneUI-Mods/accessibility-keeper/releases).
2. Activa Accessibility Keeper en Vector y configura el alcance en **Framework del sistema**.
3. Reinicia el dispositivo una vez. Vector aplicará las siguientes actualizaciones mediante recarga en caliente.
4. Abre Accessibility Keeper y elige qué sucede tras una detención forzada y qué aplicaciones proteger.

## Limitaciones

- Tras un reinicio, las detenciones forzadas ocurridas antes de que el módulo inicie no quedan cubiertas.
- Mientras el servicio espera, los Ajustes del sistema pueden mostrarlo como si no funcionara.

## Protección contra bucles de arranque

`SystemServerCrashGuard` marca el inicio como completado cuando `system_server` funciona de forma estable durante 50 segundos. Si detecta 3 inicios incompletos consecutivos dentro de una ventana de 600 segundos, pausa automáticamente el registro de hooks.

Puedes comprobar el estado en **Protección contra bucles de arranque** dentro de la app. Toca **Restablecer protección contra cierres** para reanudar los hooks la próxima vez que reinicies el dispositivo o recargues el módulo. Los hooks también se reanudan automáticamente al actualizar el módulo o cuando una actualización del sistema cambia `Build.FINGERPRINT`.

## Idiomas compatibles

Tanto la interfaz de la aplicación como el README admiten **10 idiomas**:

- Japonés, inglés, coreano, chino simplificado, chino tradicional, ruso, portugués (Brasil), indonesio, turco y español

De forma predeterminada sigue el idioma del sistema y es compatible con los ajustes de **Idiomas de las aplicaciones** de Android 13+ (`localeConfig`) en los Ajustes del sistema.

## Apariencia

Compatible con los temas claro y oscuro de Material 3. Activa **Material You** en la app para aplicar colores dinámicos según tu fondo de pantalla, o desactívalo para volver al tema azul predeterminado.

## Inicio y uso de memoria

- En inicios normales, el módulo reutiliza los resultados de DexKit de una caché persistente por función y solo repite el análisis cuando la caché deja de ser válida (por ejemplo, tras una actualización del sistema o del módulo).
- El APK de lanzamiento utiliza R8 para reducir código y recursos e incluye solo la ABI `arm64-v8a` y los 10 idiomas compatibles (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`), reduciendo el tamaño del APK y la memoria que ocupa el código DEX en `system_server`.

## Licencia

Accessibility Keeper se publica bajo la [MIT License](../LICENSE). Abre **Licencias de código abierto** en la app para buscar, consultar y copiar en pantalla completa las licencias de la app y sus dependencias, incluido DexKit.

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
