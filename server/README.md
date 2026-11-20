# SilkSocial Hub

Local inference server for the SilkSocialAI Android app. It runs a GGUF language model on your computer (Windows, Linux, macOS) and exposes an OpenAI-compatible API on your local network. The phone connects to it by scanning a QR code.

The installer selects the inference engine (CUDA, Metal or CPU) from the hardware of the computer. Models are not bundled: the dashboard recommends GGUF models from Hugging Face that fit the available memory.

## Quick start

1. **Download.** Get `server.zip` and extract it to any folder with a few GB of free space.
2. **Run.** Windows: double-click `start-server.bat`. Linux and macOS: run `./start-server.sh`. The first start installs Python (if needed), the packages and the engine; later starts take seconds. The dashboard opens at http://localhost:8095. Open **Models** and download a recommended model.
3. **Scan.** In SilkSocialAI on the phone choose *Connect to computer* and scan the QR code on the dashboard home page. The phone and the computer must be on the same network.

The QR code encodes `silksocial://pair?url=http://<ip>:<port>/v1`. The plain URL is shown next to it for manual entry.

## Launcher options

| Option | Effect |
| --- | --- |
| *(none)* | Install anything missing, then start |
| `install` | Install only, do not start |
| `--repair` | Reinstall the inference engine and request the firewall rule again |
| `--no-browser` | Do not open the dashboard |
| `--port N` | Listen on port N (default 8095; also `SILKSOCIAL_PORT` or `PORT`) |

If the port is busy the server takes the next free one (up to +19) and shows it on the dashboard.

## Troubleshooting

- **The phone does not connect.** Check that both devices are on the same Wi-Fi network and that the dashboard shows a Wi-Fi or Ethernet adapter, not a VPN or virtual one (pick the right adapter in the list). Guest Wi-Fi networks often block traffic between devices.
- **Firewall (Windows).** The first start asks to allow TCP ports 8095-8114 (rule `SilkSocial-Hub`). If the prompt was declined, run `start-server.bat --repair`. Third-party firewalls need a manual inbound rule for the port shown on the dashboard.
- **Firewall (Linux).** For example `sudo ufw allow 8095/tcp`.
- **The model runs on the CPU although a GPU is present.** The dashboard shows a warning. Run `start-server --repair` to reinstall the GPU engine.
- **Load fails with out of memory.** Choose a smaller model or quantization, or lower the context size in **System**.
- **Gated Hugging Face repositories.** Set the `HF_TOKEN` environment variable before starting.
- **Diagnostics.** **System** > *Diagnostic report* downloads hardware, engine, model and log information. The log is also in `data/server.log`.

## API

All endpoints allow CORS from any origin. Management endpoints (`/api/*` except `/api/pair`, the dashboard and `/static/*`) are reachable only from the computer itself unless `SILKSOCIAL_ALLOW_REMOTE_DASHBOARD=1` is set.

| Method and path | Description |
| --- | --- |
| `GET /api/pair` | `{"app": "silksocial-hub", "version", "model", "vision", "ctx", "recommended_batch"}`. Called by the phone after scanning. |
| `GET /health`, `GET /v1/health` | Server and model state |
| `GET /v1/models` | Loaded model with `context_length`, `vision`, `recommended_batch` |
| `POST /v1/chat/completions` | OpenAI chat completions, streaming (SSE) and non-streaming |
| `GET /api/status` | Dashboard state: engine, model, download, network adapters with pairing URL, phone activity |
| `GET /api/hardware` | Hardware profile |
| `GET /api/models`, `GET /api/models/plan` | Local GGUF files, load plan preview |
| `POST /api/models/load`, `POST /api/models/unload`, `DELETE /api/models/{file}` | Model management |
| `GET /api/recommendations?kind=chat\|vision&uncensored=bool` | Models that fit this computer |
| `GET /api/hf/search?q=&kind=&uncensored=bool`, `POST /api/hf/inspect` | Hugging Face search and repository inspection |
| `POST /api/downloads`, `POST /api/downloads/cancel` | Resumable downloads into `models/` |
| `GET/POST /api/settings` | Context, GPU layers, KV cache compression, auto-load, preferred adapter |
| `GET /api/logs`, `POST /api/logs/clear`, `GET /api/logs/download` | Log and diagnostic report |

Chat completion details:

- Messages may contain OpenAI `image_url` parts (data URLs). They require a vision model loaded with its `mmproj` projector; otherwise the server answers `400` with code `vision_unavailable`.
- `response_format: {"type": "json_object"}` (or `json_schema`) is passed to the engine for grammar-constrained JSON. Engines without support ignore it.
- Reasoning blocks (`<think>...</think>`, Gemma channel tokens) are moved from `content` to `reasoning_content`, in both modes.
- Closing a streaming connection stops generation at the next token.
- `recommended_batch` is how many independent items (posts, replies) a client should request per call on this machine; `recommended_prompt_tokens` is a prompt size that keeps generation responsive.
- The *uncensored* filter matches repositories by Hugging Face tags and repository-name keywords (`uncensored`, `abliterated`). No model names are built in.

## Development

```
python3 -m unittest tests/test_hub.py tests/test_engine_selection.py tests/test_engine_flow.py -v
python -m unittest tests/test_api.py      # needs fastapi and httpx
python -m unittest tests/test_qr.py       # needs node, zxing-cpp and numpy; skipped otherwise
./build-zip.sh                            # writes ../dist/server.zip
```

`tools/make_logo.py` regenerates `web/logo.png` and `web/logo.svg`.
