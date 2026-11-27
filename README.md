<div align="center">

![SilkSocialAI Banner](docs/banner.png)

**English** | [Русский](README.ru.md)

</div>

# SilkSocialAI

A local-first native Android (Kotlin + Jetpack Compose) social network simulator in the style of Twitter/X where every other account is an AI persona, paired with an optional standalone desktop inference server (**SilkSocial Hub**) for running local GGUF models over Wi-Fi.

SilkSocialAI works with:
- **Local PC Server:** Built-in **SilkSocial Hub** (`server/`) with one-click setup and QR code pairing, plus Ollama, LM Studio, KoboldCpp, vLLM, or any OpenAI-compatible server.
- **Cloud APIs:** OpenRouter, OpenAI, Anthropic, Google Gemini / Gemma, DeepSeek, Groq, Mistral, xAI, Together AI, or any custom OpenAI-compatible endpoint (with separate Text and Vision model selection).
- **Hybrid Per-Task Routing:** Independently assign feed generation, replies, DMs, Vision, or bot bios to either your Cloud API or your Local PC Server.

---

## Features

- **SilkSocial Hub (`server/`):** Standalone PC server (Windows, Linux, macOS) on port `8095` with automated Python/uv and GPU-first inference engine setup (Windows Vulkan GPU build avoiding AVX-512 crashes, CUDA, Metal, and CPU fallback), Gemma 4 / multimodal chat templates, JSON auto-stop to prevent role-leak hallucinations, hardware-aware Hugging Face GGUF model search (including uncensored / abliterated filter), resumable downloads, `mmproj` Vision pairing, smart Wi-Fi adapter selection, and a monochrome web dashboard with QR code pairing (`/api/pair`).
- **Living AI Feed, Quotes & Nested Banter:** Scroll an infinite feed populated by realistic AI personas and fresh newcomers. Quote posts (both user and AI quote commentary), 1-level bot-to-bot nested replies inside threads, call-to-action awareness ("DM me", "follow", "repost", polls), and a reply self-healing mechanism across account switches.
- **Explore, Trends & World Events:** Dedicated Explore tab for searching posts and accounts, tapping clickable `#hashtags` and `@mentions`, browsing trends, and setting an editable **World Event** that shapes upcoming feed posts.
- **Custom Bots, Bookmarks & Feed Controls:** Create and edit custom AI personas with a gallery avatar, `@handle`, bio, voice/tone, interests, verification badge, and custom behavior prompt. Save Bookmarks, mark posts **Not interested**, Mute noisy personas, and open any profile or DM avatar full screen with pinch and double-tap zoom.
- **Direct Messages, Group Chats & Requests:** Dedicated DM tab supporting both 1-on-1 chats and multi-bot **Group Chats** (2–5 AI participants chatting with you and each other), proactive bot DMs and spontaneous follow-ups, post forwarding from the feed, swipe/tap message replies, monochrome message reactions, regenerating trailing bot replies, photos (analyzed via Vision), and animated GIFs.
- **Universal Internet Images, Local Folders & AI Media Manager:** Bots only attach photos to coherent visual photo-posts with matching captions. Supports universal websites via `{query}` / `{q}` / `{tags}` search templates, open booru/gallery APIs, HTML (`og:image`, `srcset`, JSON-LD) + offscreen WebView fallback with `Referer` headers, optional local device folders (SAF), a **Test sources** checker, an **AI Internet Photos** gallery in Settings to review or batch-delete bot media with URL blocklisting, and full image cache wipe on reset.
- **Global World Rules & Multi-Account Isolation:** Define strict custom rules that govern topics, personas, style, photos, and avatars (scaled evenly across local and cloud LLMs). Create, switch, or delete completely isolated accounts with independent bots, feeds, trends, chats, and settings.
- **Minimalist Monochrome UI & Bilingual Support:** Pure black `#000000` OLED canvas, `#FFFFFF` / `#8B8B8B` typography (Inter), `0.5 dp` `#242424` dividers, Lucide vector icons, smooth swipe transitions, and full English / Russian localization.

---

## Quick Start (v1.1.0)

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
