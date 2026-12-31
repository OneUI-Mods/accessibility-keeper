# Accessibility Keeper

[日本語](../README.md) | [English](../README.en.md) | **한국어** | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

앱을 강제 종료해도 접근성 권한과 바로가기를 유지하는 Vector / Xposed 모듈입니다. 앱 프로세스는 평소와 동일하게 종료됩니다.

## 주요 기능

- 사용자가 직접 활성화한 접근성 서비스만 대상입니다. 권한 유지 기능은 앱별로 켜고 끌 수 있으며 기본값은 전체 켜짐입니다.
- 강제 종료 후 동작을 선택할 수 있습니다.
  - **앱을 다시 열 때까지 대기**(기본값): 앱을 다시 실행할 때 서비스가 재개됩니다.
  - **즉시 다시 연결**: 접근성 서비스를 즉시 다시 시작합니다.

## 지원 환경

- Android 15~17 기반 Samsung Galaxy / One UI (`arm64-v8a`)
- Android 15(`minSdk = 35`) 이상이 필요하며 Android 17(`targetSdk = 37`)을 대상으로 합니다.
- Vector (libxposed API 102)

## 사용 방법

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 또는 [GitHub Releases](https://github.com/OneUI-Mods/accessibility-keeper/releases)에서 서명된 릴리스 APK를 설치합니다.
2. Vector에서 Accessibility Keeper를 활성화하고 적용 범위를 **시스템 프레임워크**로 설정합니다.
3. 최초 1회 기기를 재부팅합니다. 이후 업데이트는 Vector의 핫 리로드로 반영됩니다.
4. Accessibility Keeper를 열어 강제 종료 후 동작과 대상 앱을 선택합니다.

## 제한 사항

- 기기 재부팅 후 모듈이 동작하기 전에 강제 종료된 앱은 보호 대상에서 제외됩니다.
- 대기 중에는 설정 화면에 서비스가 작동하지 않는 것으로 표시될 수 있습니다.

## 부트루프 보호

`SystemServerCrashGuard`는 `system_server`가 부팅 후 50초 동안 안정적으로 동작하면 정상 부팅으로 간주합니다. 600초 이내에 3회 연속으로 정상 부팅이 완료되지 않으면 다음 부팅부터 후킹 등록을 자동으로 중지합니다.

앱의 **부트루프 보호**에서 상태를 확인할 수 있습니다. **보호 상태 재설정**을 탭하면 다음 재부팅 또는 모듈 리로드 시 후킹이 재개됩니다. 모듈이 업데이트되거나 OS 업데이트로 `Build.FINGERPRINT`가 변경되어도 자동으로 재개됩니다.

## 지원 언어

앱 UI와 README 모두 **10개 언어**를 지원합니다.

- 일본어, 영어, 한국어, 중국어 간체, 중국어 번체, 러시아어, 포르투갈어(브라질), 인도네시아어, 튀르키예어, 스페인어

기본값은 시스템 언어를 따르며 Android 13 이상 OS의 **앱별 언어** 설정(`localeConfig`)을 지원해 기기 설정에서 앱 표시 언어를 개별적으로 변경할 수 있습니다.

## 테마 및 외관

Material 3 라이트/다크 테마를 지원합니다. 앱에서 **Material You**를 켜면 배경화면 색상에 맞춘 다이내믹 컬러가 적용되며, 끄면 기본 블루 테마로 돌아갑니다.

## 시작 성능 및 메모리 사용량

- DexKit 분석 결과를 기능별로 영구 캐시에 저장해 일반 부팅 시 재사용합니다. 시스템 업데이트로 프레임워크 구조가 바뀌었거나 모듈을 업데이트한 경우 등 캐시를 재사용할 수 없을 때만 다시 분석합니다.
- 릴리스 APK는 R8으로 코드와 리소스를 축소하고 `arm64-v8a` ABI와 지원하는 10개 로캘(`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`)만 포함하여 APK 크기와 `system_server` 내 DEX 메모리 점유량을 줄였습니다.

## 라이선스

Accessibility Keeper는 [MIT License](../LICENSE)로 공개됩니다. 앱 내 **오픈소스 라이선스**에서 앱 본체와 DexKit 등 의존 라이브러리의 라이선스를 전체 화면 뷰어로 검색·복사할 수 있습니다.

## 개발 후원하기

이 프로젝트가 도움이 되었다면 [GitHub Sponsors](https://github.com/sponsors/ryuya0124)를 통해 개발을 후원해 주세요.

[![개발 후원하기](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
