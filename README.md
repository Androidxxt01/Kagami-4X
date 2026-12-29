<p align="center">
  <img src="android/app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" alt="Kagami 4X Logo" width="128" />
</p>

<h1 align="center">Kagami 4X</h1>

<p align="center">
  <strong>Low-Latency PlayStation 4 &amp; PlayStation 5 Remote Play Client for Android</strong><br/>
  <em>Cliente de Uso Remoto de baixa latência para PS4 e PS5 no Android</em>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%207.0%2B-3B9EFF?style=for-the-badge" alt="Platform Android 7.0+" />
  <img src="https://img.shields.io/badge/Consoles-PS4%20%26%20PS5-1A2438?style=for-the-badge" alt="PS4 & PS5" />
  <img src="https://img.shields.io/badge/License-AGPL--3.0--only-22C55E?style=for-the-badge" alt="License AGPL-3.0" />
</p>

---

## Sobre / Overview

**Kagami 4X** (*kagami* = espelho) é um cliente Android open-source de Remote Play para PlayStation 4 e PlayStation 5, construído sobre a base nativa `chiaki-lib` com foco em **menor latência de vídeo e áudio**, **controles profissionais** e **interface moderna Material 3 PlayStation Dark**.

**Kagami 4X** is an open-source Android Remote Play client for PlayStation 4 and PlayStation 5, built on top of `chiaki-lib` with a focus on **hardware low-latency decoding**, **responsive audio and controller support**, and a **modern Material 3 PlayStation Dark UI**.

---

## Recursos principais / Key Features

- **Decodificação de Vídeo em Baixa Latência:** hints de hardware (`low-latency`, `priority`, `operating-rate` e extensões Qualcomm/RTC), descarte automático de quadros acumulados na fila de saída e sincronia de taxa de quadros no SurfaceFlinger (Android 11+).
- **Telemetria em Tempo Real (HUD):** exibição discreta na tela de resolução, codec (`H264`/`H265`), FPS real, bitrate em Mbps e quadros perdidos.
- **Áudio Oboe Aprimorado:** reconexão automática ao trocar de fone/Bluetooth (`ErrorDisconnected`), ajuste de ganho de volume (25%–150%) e botão **Mute** rápido direto no overlay da transmissão.
- **Vibração Dual-Motor + Zona Morta:** suporte à vibração nativa de controles físicos (dual-motor no Android 12+, motor único no Android 7–11 e fallback no celular) com intensidade configurável e zona morta radial suave nos analógicos.
- **Mapeamento Avançado de Controles:** perfis por controle físico com suporte a **combos** (até 4 botões), além de editor visual de controles na tela com perfis, tamanho e opacidade individuais.
- **Interface Material 3 PlayStation Dark:** tema escuro moderno, tela *Sobre*, tradução completa para **Português (Brasil)** e pacote independente (`com.kagami4x.app`).

---

## Como compilar / Building

### Requisitos / Requirements
- Android Studio / JDK 17
- Android SDK (API 35) &amp; NDK `28.2.13676358`
- CMake `3.22.1` &amp; `protoc` (Protobuf compiler)

### Build rápido (ARM64)
```bash
cd android
./gradlew assembleDebug -PchiakiAbiFilters=arm64-v8a
```

Ou utilize o workflow **Android** em `.github/workflows/android.yml` no GitHub Actions para gerar o APK automaticamente.

---

## Créditos e Licença / Credits &amp; License

- **Base nativa:** desenvolvido a partir do projeto open-source [Chiaki](https://git.sr.ht/~thestr4ng3r/chiaki) / [chiaki-ng](https://github.com/streetpea/chiaki-ng) (`chiaki-lib`).
- **Licença:** distribuído sob **GNU Affero General Public License v3.0 (AGPL-3.0-only)** com exceção OpenSSL — veja [LICENSES/AGPL-3.0-only-OpenSSL.txt](LICENSES/AGPL-3.0-only-OpenSSL.txt).

## Aviso Legal / Disclaimer

Kagami 4X é um aplicativo independente e de código aberto. Não é afiliado, endossado ou associado à Sony Interactive Entertainment Inc. PlayStation, PS4, PS5 e DualSense são marcas registradas de seus respectivos proprietários.
