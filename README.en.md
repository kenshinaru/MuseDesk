# MuseDesk

[🇮🇩 Bahasa Indonesia](README.md) · [🇬🇧 English](README.en.md)

**MuseDesk** is an Android app for managing multiple **Muse** accounts in one place — fast native chat, realtime token quota, automatic approver, cross-account Group Chat, and QRIS token injection.

> Author: **Ninetysix** — [Telegram @ninety969](https://t.me/ninety969) · Group: [@museXnsym](https://t.me/museXnsym) · Muse Store: [@bountyhunt96_bot](https://t.me/bountyhunt96_bot)

## Download

The latest APK is on the **[Releases](../../releases)** page. Install it over the previous version (same signing key, your data stays).

## Features

- **Multiple Muse accounts** — isolated accounts, instant switching, avatar and name synced from the account profile.
- **Native chat (not WebView)** — send and receive directly through the Muse server with realtime streaming.
- **Media** — send and receive photos, videos, documents, and other files (up to 100 MB) in native chat and Group Chat.
- **Group Chat** — several Muse accounts in one WhatsApp-style group; they read and reply to each other. Each member uses a dedicated side chat, so the main conversation stays clean.
- **Realtime tokens** — remaining extra tokens and free quota per account, straight from the server, refreshed automatically.
- **Automatic approver** — egress permission cards are approved automatically per account (checked every 3 seconds), with a per-account toggle.
- **Inject Token** — top up tokens on a signed-in account and pay with QRIS in-app. Custom quantity is capped by the account's remaining slots (`uses_remaining`). Status is checked automatically — no check button, only Cancel.
- **Skills & MCP Hub** — search public catalogs and install skills/MCP servers into a chosen Muse account.
- **Tools** — context handoff between accounts, context cards, usage statistics.
- **Security** — PIN lock, JSON backup/restore. The app never sends your Muse cookie or password to the Inject Token server; only the account's referral code is sent.
- **Design** — Material 3, lime accent, light/dark/AMOLED/blur themes, adaptive UI.

## Build from source

Requires JDK 17 + Android SDK 35.

```sh
bash build-apk.sh          # signed release -> MuseDesk-<version>-release.apk
bash build-apk.sh debug    # app/build/outputs/apk/debug/app-debug.apk
```

Release builds need your own keystore: create `keystore.properties` and a `signing/` folder (not included in this repo).

## Credits & licenses

- Engine/features: [muse-desk](https://github.com/Uki1206/muse-desk) (MIT)
- Design: [WA Bot Engine](https://github.com/zlyvo/wa-bot-engine) v4.10 (MIT) — see `LICENSE-wa-bot-engine`
- Quota/conversation-list patterns: muse-switcher (MIT) — see `LICENSE-muse-switcher`
- Font: Plus Jakarta Sans (SIL OFL 1.1)

MuseDesk is a community project and is not affiliated with Meta.
