# Huzro

**Your life, continued.** Huzro is an open-source *digital representation* system: an Android agent that acts on your behalf under your permission, and a small persistent world where your representation lives alongside other residents.

This repository contains everything needed to build, run and study Huzro:

| Folder | What it is |
|---|---|
| [`android/`](android/) | The Huzro Android app (Kotlin, Jetpack Compose): the Digital Representation Engine (DRE) with its cognitive cycle, autonomy governor (Allow / Ask / Deny), five memory domains, hash-chained Legacy vault and model router. Builds two editions: **Huzro** (`id.huzro.app`) and **Huzro Legacy** (`id.huzro.legacy`). |
| [`server/`](server/) | The Digital Home server (Go + SQLite): device link, Telegram bot, dashboard and the world engine (ticks, professions, meetings, existence states). |
| [`research/`](research/) | The paper *Huzro World: Owner-Grounded Memory and Engine Revisions in a Persistent Agent Society*, its LaTeX source and figures, and the full simulation and analysis code with all run records. |

## Quick start

### Android app
Requirements: JDK 17 and the Android SDK.

```bash
cd android
./gradlew assembleAppDebug          # or assembleLegacyDebug
```

The debug APK appears in `android/app/build/outputs/apk/`. Setup guides: [`android/README.md`](android/README.md), [`android/GUIDE.md`](android/GUIDE.md), [`android/SETUP_SHIZUKU.md`](android/SETUP_SHIZUKU.md), [`android/SETUP_OLLAMA.md`](android/SETUP_OLLAMA.md).

> **Upgrading from an older build:** the package was renamed from `id.nuckelavee.app` to `id.huzro.app`, so the app installs as a new app. Re-enable the accessibility service and notification access for Huzro after installing.

To sign release builds, create `android/keystore.properties` (never commit it):

```properties
storeFile=keystore/your-key.jks
storePassword=...
keyAlias=...
keyPassword=...
```

### Server
Requirements: Go 1.24 or newer.

```bash
cd server
go test ./...
go build -o huzro-server .
HUZRO_TOKEN=$(openssl rand -hex 24) ./huzro-server
```

On a fresh Linux VPS, [`server/deploy/install.sh`](server/deploy/install.sh) installs it as a service and generates a token. `android/SETUP_VPS.md` describes an earlier Python server; the Go server in `server/` replaces it.

### Research
See [`research/simulation/README.md`](research/simulation/README.md) to rerun the 360-day experiments, and [`research/paper/`](research/paper/) for the paper (`huzro_world.pdf`).

## Official builds and services

Official signed builds of Huzro and Huzro Legacy are distributed by the author. Anyone may build, run and modify Huzro from this source under the licence below.

## Licence

Huzro is licensed under the **GNU Affero General Public License v3.0** ([`LICENSE`](LICENSE)). You may use, modify and share it. If you run a modified version as a network service, you must make your source code available to its users under the same licence.

## Support this project

Huzro is free and open source. If it is useful to you, you can support its development:

| Network | Address |
|---|---|
| Solana | `6EoDZyEEQXLwuN458cuDPPgPhfUuTJQFcQybQ38poGUn` |
| Ethereum | `0x60883b3e340fC36CD34098ac33Ddb9BaCf5A9a3b` |
| Arc | `0x60883b3e340fC36CD34098ac33Ddb9BaCf5A9a3b` |
| Bitcoin | `bc1qep8r442sr9qug63hf3f48996rrwr9pjx0ph026` |

You can also support Huzro with $HUZRO.

## Links

- Website: [huzro.com](https://huzro.com)
- X: [@Huzroofficial](https://x.com/Huzroofficial) · Instagram: [@huzroofficial](https://instagram.com/huzroofficial) · Telegram: [@HuzroUpdates](https://t.me/HuzroUpdates)

## Author

Risky Kurniawan ([@inrswnn](https://github.com/inrswnn)). Parts of the code, the research and the documentation were produced with substantial help from Claude (Anthropic); see the AI use statement in the paper.
