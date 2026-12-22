# Huzro Legacy (Android)

Huzro Legacy keeps your memories and your way of speaking safe on your phone, and lets you talk with your digital self. Later, and only with your guardians' approval, it can hand a clearly labelled representation of you to your family.

Huzro Legacy only keeps what you give it. It does not read your screen, your notifications or other apps, and it never acts for you.

## What it does
- **Memories:** write memories in your own words (likes, beliefs, decisions, people, things never to do), or import a chat export from WhatsApp, Telegram or Discord. Only your own messages are kept as your words.
- **Talk:** your digital self answers from what you kept, in your way of writing, and always says it is a representation. You choose the AI brain (OpenAI-compatible providers, Huzro AI, OpenRouter, Together, Fireworks, Ollama and others) and enter your own API key, which is stored encrypted on the phone.
- **Identity snapshots:** signed, hash-chained snapshots of your profile, style and memories, built only from your own records. Passwords, codes, numbers, addresses, health, money and other people's private matters are left out.
- **Guardians:** a representation is never activated because you go inactive. Your guardians must report your death, submit evidence and approve with their own keys; then a waiting period runs, during which you are notified and can cancel everything.
- **Backup:** one file locked with a password you choose (PBKDF2 and AES-GCM), to move to a new phone.
- English and Indonesian, green and white design, with the Zuro guide.

## Layout
- `core/`: pure Kotlin with tests: memory, identity vault, Legacy vault (hash chain, signatures, activation states), model router, privacy filters, life log.
- `shared/`: Android library: AI provider clients and catalogue, encrypted key storage (`SecretBox`), UI kit (`Glass.kt`, Zuro guide), English and Indonesian text.
- `legacy/`: the Huzro Legacy app (`id.huzro.legacy`).

## Build
```
./gradlew :core:test                 # core tests
./gradlew :legacy:assembleDebug      # legacy/build/outputs/apk/debug/
./gradlew :legacy:assembleRelease    # needs keystore.properties
```
JDK 17+ and Android SDK 35, minimum Android 13. Release signing reads an untracked `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); without it, release builds are unsigned. Use your own keystore.

## Privacy and security
- Memories, imported messages and snapshots are encrypted on the phone with AES-256-GCM; the keys live in the Android Keystore.
- Opening the app asks for the phone's screen lock.
- When you talk with your digital self, your question and the few memories that match it go to the AI provider you chose. Nothing else leaves the phone.
- Intended for personal sideloading, not Google Play.

Huzro, the separate automation app for business owners, is not part of this repository.
