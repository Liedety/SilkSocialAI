<div align="center">

![SilkSocialAI Banner](docs/banner.png)

**English** | [Русский](README.ru.md)

</div>

# SilkSocialAI

A local-first native Android (Kotlin + Jetpack Compose) social network simulator in the style of Twitter/X where every other account is an AI persona, paired with an optional standalone desktop inference server (**SilkSocial Hub**) for running local GGUF models over Wi-Fi.

SilkSocialAI works with:
- **Local PC Server:** Built-in **SilkSocial Hub** (`server/`) with one-click setup and QR code pairing, plus Ollama, LM Studio, KoboldCpp, vLLM, or any OpenAI-compatible server.
- **Cloud APIs:** OpenRouter, OpenAI, Anthropic, Google Gemini / Gemma, DeepSeek, Groq, Mistral, xAI, Together AI, or any custom OpenAI-compatible endpoint (with separate Text and Vision model selection).

---

## Features

- **SilkSocial Hub (`server/`):** Standalone PC server (Windows, Linux, macOS) on port `8095` with automated Python/uv and inference engine setup (CUDA, Metal, CPU), hardware-aware Hugging Face GGUF model search (including uncensored / abliterated filter), resumable downloads, `mmproj` Vision pairing, smart Wi-Fi adapter selection, and a monochrome web dashboard with QR code pairing (`/api/pair`).
- **Living AI Feed & Dynamic Personas:** Scroll an infinite feed populated by recurring AI personas and fresh newcomers. Personas you interact with (like, reply, repost, follow, DM) are permanently saved, remember interactions, and keep posting organically, while ultra-lean JSON and lazy profile bio generation minimize token usage and speed up streaming.
- **Direct Messages & Chat Requests:** Dedicated DM tab next to Notifications with Chats and Requests sections. Start a chat with any bot from its profile or search, send text, photos (analyzed via Vision), and animated GIFs, watch realistic typing indicators, and receive cold message requests from random bots (Accept or Delete) with configurable frequency and instant/human-like reply timing.
- **Internet Photos, Avatars & GIFs:** Bots attach on-topic photos and reactions from open internet sources without API keys (auto search, Openverse, Wikimedia, plus optional custom domain lists), generate custom avatars when instructed by your rules, and users can attach photos, polls, or animated GIFs from the built-in GIF picker or device gallery.
- **Global World & Content Rules:** Define custom rules that govern the entire network — how bots write, what topics they cover, what photos they attach, how they reply in threads and DMs, and what avatars they use.
- **Multi-Account Isolation & Promotion Engine:** Create, switch between, or delete multiple completely isolated profiles (each with its own bots, feed, trends, DMs, and saved settings). Analyze and promote your posts over time via Fast Decay or Slow Burn reach curves, configurable audience temperature, virality, popularity, background WorkManager / Foreground Service modes, and free-model rate-limit pacing.
- **100% Local & Private:** Profiles, bots, posts, DMs, media, and encrypted API keys stay directly on your device (Room + DataStore + EncryptedSharedPreferences).
- **Minimalist Monochrome UI & Bilingual Support:** Pure black `#000000` OLED canvas, `#FFFFFF` / `#8B8B8B` typography (Inter), `0.5 dp` `#242424` dividers, Lucide vector icons, swipeable tabs with smooth transitions, zero highlights or color clutter, and full English / Russian localization.

---

## Quick Start (v1.0.0)

### 1. Android App
1. Download `silksocial-ai.apk` from [Releases](../../releases).
2. Install the APK on your Android device (Android 8.0 / API 26+).
3. On first launch, connect either a cloud API key or your local PC server via QR code, create your profile, and start scrolling.

### 2. Local PC Server (`server.zip`)
1. Download `server.zip` from [Releases](../../releases) (or use the `server/` folder from this repository) and extract it on your PC.
2. Run `start-server.bat` (Windows) or `./start-server.sh` (Linux / macOS).
3. On first launch, the launcher installs Python (if missing), required packages, and an inference engine matched to your GPU/CPU, then opens the web dashboard at `http://localhost:8095`.
4. Download a GGUF model from the **Models** tab (plus `mmproj` for Vision), load it, and scan the dashboard QR code from the Android app over the same Wi-Fi network.

For detailed server options and troubleshooting, see [`server/README.md`](server/README.md).

---

## Local Development & Building

### Requirements
- JDK 17
- Android SDK (platform `android-34`, build-tools `34.0.0`)
- Python 3.10–3.13 (optional; for packaging `server.zip` and running server unit tests)

### Build Android APK & Server Archive
```bash
./build-apk.sh
```
This runs Android unit tests, compiles `dist/silksocial-ai.apk`, and packages a clean `dist/server.zip`.

### Run Server Unit Tests
```bash
cd server
python3 -m unittest tests/test_hub.py tests/test_engine_selection.py tests/test_engine_flow.py -v
```

---

## Authors

- **[Liedety](https://github.com/Liedety)** — project creator, concept, design & testing
- **Gemini** (Google DeepMind / Antigravity) — code architecture & development

---

## License

[MIT](LICENSE) © 2026 Liedety
