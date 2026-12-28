<p align="center">
  <img src="docs/assets/diceframe-logo.svg" width="88" height="88" alt="DiceFrame Logo">
</p>
<h1 align="center">DiceFrame for Android</h1>
<p align="center">English | <a href="README_zh-CN.md">简体中文</a></p>
<p align="center">
  <a href="https://github.com/diceframe/diceframe-android/releases"><img src="https://img.shields.io/github/v/release/diceframe/diceframe-android?style=flat-square&logo=android&label=Release" alt="GitHub Release"></a>
  <a href="https://github.com/diceframe/diceframe-android/stargazers"><img src="https://img.shields.io/github/stars/diceframe/diceframe-android?style=flat-square&logo=github&label=Stars" alt="GitHub Stars"></a>
  <a href="https://github.com/diceframe/diceframe"><img src="https://img.shields.io/badge/Core-diceframe%2Fdiceframe-d8ad52?style=flat-square" alt="DiceFrame Core"></a>
</p>

The official Android app for [DiceFrame](https://github.com/diceframe/diceframe) — run full AI-powered tabletop RPG campaigns right on your phone, or connect seamlessly to your desktop / self-hosted DiceFrame server.

## Features

- **Complete Standalone Experience**: Runs the full DiceFrame experience locally on your phone (AI storytelling, rulesets, character sheets, lorebooks, long-term memory, voice, and scene galleries) with zero extra server setup.
- **Cross-Device Campaign Handoff (PC ↔ Phone)**:
  - **Direct / LAN Sync**: Pair with your desktop DiceFrame host using a pairing code or access password to pull or push campaigns along with chat logs, media assets, and long-term memories.
  - **Encrypted WebDAV Relay**: Use any WebDAV storage (Nextcloud, Alist, Jianguoyun, etc.) with optional client-side AES-256-GCM end-to-end encryption to continue playing across devices while away from home.
  - **Conflict Protection**: Automatically detects diverged edits on both devices and saves a local backup snapshot before any overwrite.
- **In-Place Updates**: Check for updates directly inside the app and upgrade in place while preserving all local campaigns, memories, and settings.
- **Immersive Mobile UI**: Adapts status and navigation bars automatically to light/dark themes and skins, with a draggable low-profile control center button.
- **Remote Host Mode**: Switch anytime to connect directly to a remote DiceFrame instance on your PC or cloud server.

## Download & Install

1. Download the latest signed `.apk` from [Releases](https://github.com/diceframe/diceframe-android/releases/latest).
2. Requirements: **Android 8.0+** (`arm64-v8a` 64-bit devices).
3. **Upgrading**: Install the new APK over your existing official release, or open **Settings → Check for Updates** (or the floating control center) inside the app to update in place without losing data.

## Syncing Between PC and Phone

1. Tap the floating gear icon on the right edge to open the **Control Center** → **Cross-Device Handoff**.
2. Choose either channel:
   - **Direct / LAN Host**: Generate a pairing code on your desktop DiceFrame (or enter its access password) and add your computer address to compare, pull, or push campaigns.
   - **WebDAV Cloud Relay**: Configure the same WebDAV URL, credentials, and optional encryption passphrase on both PC and phone to hand off campaigns anytime across networks.

## Releases & Feedback

- Android builds track [diceframe/diceframe](https://github.com/diceframe/diceframe) releases automatically and are published under [Releases](https://github.com/diceframe/diceframe-android/releases).
- For Android-specific issues, crash logs, or suggestions, please open an issue in [Issues](https://github.com/diceframe/diceframe-android/issues) (you can copy runtime logs directly from the in-app Control Center).
- For core engine, ruleset, and web interface contributions, visit [diceframe/diceframe](https://github.com/diceframe/diceframe).
