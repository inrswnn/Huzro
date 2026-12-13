# Huzro

**Your life, continued.** This repository holds the open parts of Huzro: **Huzro Legacy**, an Android app that keeps your memories and your way of speaking safe on your phone so you can talk with your digital self, the shared core it is built on, the self-hosted Digital Home server and the research behind it.

**Huzro** itself, the phone automation app for business owners (24/7 customer service, goal-driven app control, Telegram control), is a separate paid app. Its source is not in this repository.

This repository contains everything needed to build, run and study Huzro:

| Folder | What it is |
|---|---|
| [`android/`](android/) | **Huzro Legacy** (`id.huzro.legacy`, Kotlin and Jetpack Compose) and the shared code it uses: `core` (memory, identity vault, hash-chained Legacy vault, model router, privacy filters) and `shared` (AI provider clients, encrypted API-key storage, the green and white UI kit with the Zuro guide, English and Indonesian text). |
| [`server/`](server/) | The Digital Home server (Go + SQLite): device link, dashboard, buyer accounts with invites, the world engine (ticks, professions, meetings, existence states) and the **embodiment intent and safety layer** (`server/embodiment`, `/api/embodiment`): confirmation, standby/arming, safe stop, motion watchdog, per-device channel keys, sealed audit log with retention, and a reference body adapter. |
| [`research/`](research/) | Papers, preregistrations, code and results. Every package has its own README. |
| [`web/home/`](web/home/) | The huzro.com homepage in five languages (English, Indonesian, Korean, Chinese, Hindi), with the free waitlist form that posts to the server's `/api/public/waitlist`. |

### Research packages

| Package | Question | Status |
|---|---|---|
| [`overview/`](research/overview/) | What digital representation is and how Huzro implements it | Overview paper |
| [`paper/`](research/paper/), [`simulation/`](research/simulation/) | Owner-grounded memory and engine revisions in a persistent agent society (360-day runs) | Paper and full run records |
| [`identity/`](research/identity/) | How faithfully a representation reproduces its owner (Identity Fidelity Benchmark) | Paper v4: answer matching now by whole word sequence |
| [`identity/ideonomy/`](research/identity/ideonomy/) | Ideonomy-style measures of how much of the owner's knowledge the vault carries (T, R, N) | v2 scoring: bootstrap intervals, Altman intervals for N, Holm; terms are Johnathan Marquis's |
| [`ideodensity/`](research/ideodensity/) | Idea density as definitional density (voidance and nucleation) | v2 with a Yes/No/Unknown answer format, API and local models |
| [`continuity/`](research/continuity/), [`continuum/`](research/continuum/) | Digital Continuity Protocol; service-based existence economy | Protocol checks |
| [`tet/`](research/tet/) | Branching of a resident from one checkpoint (E4) | Pilot |
| [`agent-safety/`](research/agent-safety/) | Where phone-agent safeguards hold and fail | Paper |
| [`legacy-security/`](research/legacy-security/), [`server-security/`](research/server-security/) | Security of Huzro Legacy and of the self-hosted server | Papers |
| [`agent-market/`](research/agent-market/) | What other agents can take from an autonomous wallet after its owner's death | Paper |
| [`embodiment/`](research/embodiment/) | *Artificial Embodiment*: an assistive artificial body after severe neurological impairment; a safety layer tested by simulation and by a preregistered replay of a real EEG decoder (PhysioNet, 105 volunteers), a decoder robustness study, a prompt-economy study, a night study on sleep EEG, a threat model and a mapping to Indonesia's Permenkes 5/2026 and Kepmenkes 951/2026 | Paper v7 |

## Quick start

### Huzro Legacy (Android)
Requirements: JDK 17 and the Android SDK.

```bash
cd android
./gradlew :core:test :legacy:assembleDebug
```

The debug APK appears in `android/legacy/build/outputs/apk/debug/`. See [`android/README.md`](android/README.md).

To sign release builds, create `android/keystore.properties` (never commit it):

```properties
storeFile=keystore/your-key.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Signed release APKs of Huzro Legacy can also be built on GitHub: add the secrets `HUZRO_KEYSTORE_BASE64`, `HUZRO_STORE_PASSWORD`, `HUZRO_KEY_ALIAS` and `HUZRO_KEY_PASSWORD`, then run the **Android release** workflow (or push a `v*` tag). The APKs and their SHA-256 checksums are attached to the run. Keep the keystore and its passwords backed up somewhere safe: every future update must be signed with the same key.

### Server
Requirements: Go 1.24 or newer.

```bash
cd server
go test ./...
go build -o huzro-server .
HUZRO_TOKEN=$(openssl rand -hex 24) ./huzro-server
```

Embodiment layer settings: `DATA_KEY` (or a generated `embodiment.key` in the data directory, owner-only) seals profiles and audit entries with AES-256-GCM; `EMBODIMENT_RETENTION_DAYS` (default 365) sets audit retention; `EMBODIMENT_OPEN_CHANNELS=on` lets the account token act on every channel and is for development only. In normal use each input device gets its own key from `POST /api/embodiment/channels`.

On a fresh Linux VPS, [`server/deploy/install.sh`](server/deploy/install.sh) installs it as a service and generates a token. Telegram control and paid buyer licences are part of the paid Huzro server build, not of this open server; the open server leaves them out through small extension points in `server/ext.go`.

### Research
Each package in `research/` says how to rerun it. For example, [`research/simulation/README.md`](research/simulation/README.md) reruns the 360-day experiments, and [`research/embodiment/README.md`](research/embodiment/README.md) reruns the embodiment simulation and the real-EEG replay. Raw personal data used in the identity studies never leaves the author's machine; only aggregates are published.

## Official builds and services

Official signed builds are sent by the author to people on the waitlist at [huzro.com](https://huzro.com/#get): Android today, with iOS, macOS, Windows and Linux to follow. The server stores sign-ups and shows them in the dashboard's Waitlist tab.

- **Huzro Legacy** is open source. Anyone may build, run and modify it from this repository under the licence below.
- **Huzro** is a separate paid app that needs a licence key. It is not built from this repository.

## Licence

Everything in this repository (Huzro Legacy, the shared core, the server and the research code) is licensed under the **GNU Affero General Public License v3.0** ([`LICENSE`](LICENSE)). You may use, modify and share it. If you run a modified version as a network service, you must make your source code available to its users under the same licence.

Earlier releases that were published here under the AGPL, including those that contained the automation app, stay available under the AGPL. Later versions of the Huzro automation app are proprietary and are not covered by this licence.

## Support this project

If Huzro Legacy or the research is useful to you, you can support its development:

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
