# Accessibility Keeper

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | **Português (Brasil)** | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

Um módulo Vector / Xposed que preserva a permissão de acessibilidade e os atalhos de um aplicativo quando você força a parada dele. O processo do aplicativo ainda é encerrado normalmente.

## Recursos

- Apenas serviços de acessibilidade ativados por você são protegidos. É possível ativar ou desativar a proteção para cada app individualmente (ativada para todos por padrão).
- Escolha o comportamento após a parada forçada:
  - **Aguardar até o app ser aberto novamente** (padrão) retoma o serviço quando você abre o app.
  - **Reconectar imediatamente** reinicia o serviço de acessibilidade na hora.

## Requisitos

- Samsung Galaxy com One UI no Android 15–17 (`arm64-v8a`).
- Requer Android 15 (`minSdk = 35`) ou superior e tem como destino o Android 17 (`targetSdk = 37`).
- Vector (libxposed API 102).

## Como usar

1. Instale o APK de lançamento assinado pelo [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) ou pelo [GitHub Releases](https://github.com/OneUI-Mods/accessibility-keeper/releases).
2. Ative o Accessibility Keeper no Vector e defina o escopo como **Framework do sistema**.
3. Reinicie o dispositivo uma vez. Atualizações posteriores são aplicadas via recarregamento a quente do Vector.
4. Abra o Accessibility Keeper e escolha o comportamento após a parada forçada e os apps protegidos.

## Limitações

- Após uma reinicialização, paradas forçadas ocorridas antes de o módulo iniciar não são cobertas.
- Enquanto o serviço estiver aguardando, as Configurações podem exibi-lo como não funcionando.

## Proteção contra bootloop

O `SystemServerCrashGuard` marca a inicialização como concluída quando o `system_server` executa de forma estável por 50 segundos. Se detectar 3 inicializações incompletas consecutivas em uma janela de 600 segundos, pausa automaticamente o registro de hooks.

Você pode verificar o status em **Proteção contra bootloop** no app. Toque em **Redefinir proteção contra falhas** para retomar os hooks na próxima reinicialização do dispositivo ou recarregamento do módulo. Os hooks também voltam automaticamente quando o módulo é atualizado ou quando uma atualização do sistema altera `Build.FINGERPRINT`.

## Idiomas suportados

A interface do app e o README oferecem suporte a **10 idiomas**:

- Japonês, inglês, coreano, chinês simplificado, chinês tradicional, russo, português (Brasil), indonésio, turco e espanhol

O app acompanha o idioma do sistema por padrão e oferece suporte à configuração de **Idiomas do app** do Android 13+ (`localeConfig`) nas Configurações do sistema.

## Aparência

Compatível com os temas claro e escuro do Material 3. Ative **Material You** no app para usar cores dinâmicas baseadas no papel de parede ou desative para voltar ao tema azul padrão.

## Inicialização e uso de memória

- Na inicialização normal, o módulo reutiliza os resultados do DexKit em cache persistente para cada recurso e só reanalisa quando o cache perde a validade (como após uma atualização do sistema ou do módulo).
- O APK de lançamento usa R8 para reduzir código e recursos e inclui apenas a ABI `arm64-v8a` e os 10 idiomas suportados (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`), reduzindo o tamanho do APK e a memória ocupada pelo DEX em `system_server`.

## Licença

O Accessibility Keeper é publicado sob a [MIT License](../LICENSE). Abra **Licenças de código aberto** no app para pesquisar, ler e copiar as licenças do app e de suas dependências, incluindo o DexKit, em um visualizador em tela cheia.

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
