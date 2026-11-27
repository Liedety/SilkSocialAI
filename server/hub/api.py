"""HTTP layer: OpenAI-compatible endpoints for the phone app and management endpoints for the dashboard."""

import asyncio
import inspect
import json
import os
import platform
import sys
import threading
import time
from contextlib import asynccontextmanager
from datetime import datetime
from pathlib import Path
from typing import Any, Dict, List, Optional

import psutil
from fastapi import FastAPI, HTTPException, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse, Response, StreamingResponse
from fastapi.staticfiles import StaticFiles

from . import __version__, archs, library, settings, store
from .context import fit_messages
from .downloads import downloads
from .engine import GenerationJob, engine, engine_info
from .hardware import analyze_hardware, build_profile
from .log import logger
from .network import local_adapters
from .pairing import APP_ID, pair_payload, pair_url
from .paths import DATA_DIR, MODELS_DIR, WEB_DIR
from .sanitize import JsonEndDetector, StreamSanitizer, cut_role_leak, extract_reasoning_and_content

DEFAULT_STOP_TOKENS = [
    "<end_of_turn>", "<start_of_turn>",
    "<|eot_id|>", "<|im_end|>", "<|im_start|>",
    "<|turn>", "<turn|>", "<|end|>", "<|user|>", "<|endoftext|>",
    # Small models sometimes start writing the next chat turn themselves (often right after the
    # answer, without a newline: '...}USER: ASSISTANT: ...').
    "USER:", "ASSISTANT:", "HUMAN:", "SYSTEM:",
    "\nUser:", "\nHuman:", "\nAssistant:",
    "\n### User", "\n### Instruction", "[INST]",
]


def wants_json(body: Dict[str, Any]) -> bool:
    response_format = body.get("response_format")
    return isinstance(response_format, dict) and response_format.get("type") in ("json_object", "json_schema")

CLIENT_ACTIVE_SEC = 90
LOOPBACK = {"127.0.0.1", "::1", "localhost"}
EXPOSED_HEADERS = ["X-SilkSocial-Context"]
# Management paths that the phone may call over the network.
PUBLIC_API_PATHS = {"/api/pair"}

started_at = time.time()
clients: Dict[str, float] = {}
port_holder = {"port": 8095}


def engine_setup_diagnostics() -> Dict[str, Any]:
    """Last engine selection trace written by bootstrap.py, for the dashboard and remote checks."""
    path = DATA_DIR / "setup_state.json"
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return {"gpu": {}, "attempts": []}
    return {
        "gpu": data.get("gpu_info") or {},
        "attempts": data.get("engine_attempts") or [],
        "gpu_engine": data.get("gpu_engine_attempt") or {},
    }


def _error(status: int, code: str, message: str) -> JSONResponse:
    return JSONResponse({"error": {"message": message, "type": code, "code": code}}, status_code=status)


def _is_local_client(host: str) -> bool:
    if host in LOOPBACK:
        return True
    return host in {a["ip"] for a in local_adapters()}


def _auto_load_last_model():
    prefs = settings.get_all()
    last = prefs.get("last_model")
    if not (prefs["auto_load_last"] and last and last.get("model")):
        return
    if not (MODELS_DIR / last["model"]).is_file() or not engine_info()["available"]:
        return
    try:
        engine.load_async(last["model"], last.get("projector") or None, {})
    except RuntimeError:
        pass


def pair_info() -> Dict[str, Any]:
    """Payload of GET /api/pair: what the phone needs to know right after scanning the QR code."""
    status = engine.status()
    return {
        "app": APP_ID,
        "version": __version__,
        "model": status["model"] or None,
        "vision": bool(status["projector"]),
        "ctx": int(status["n_ctx"] or 0),
        "recommended_batch": int(status.get("recommended_batch") or 0),
    }


def network_info(port: int) -> Dict[str, Any]:
    """Adapters with the pairing URL and QR payload for each, preferred adapter first."""
    adapters = [dict(a) for a in local_adapters()]
    preferred = str(settings.get_all().get("preferred_ip") or "")
    if preferred and any(a["ip"] == preferred for a in adapters):
        adapters.sort(key=lambda a: 0 if a["ip"] == preferred else 1)
    for a in adapters:
        a["url"] = pair_url(a["ip"], port)
        a["pair_uri"] = pair_payload(a["ip"], port)
    return {"adapters": adapters, "primary_ip": adapters[0]["ip"], "preferred_ip": preferred}


def _has_images(messages) -> bool:
    return any(
        isinstance(m.get("content"), list) and any(isinstance(p, dict) and p.get("type") == "image_url" for p in m["content"])
        for m in messages
        if isinstance(m, dict)
    )


def _accepted_kwargs(fn) -> Optional[set]:
    """Names accepted by fn, or None when it takes **kwargs (accepts anything)."""
    try:
        sig = inspect.signature(fn)
    except (TypeError, ValueError):
        return set()
    if any(p.kind == inspect.Parameter.VAR_KEYWORD for p in sig.parameters.values()):
        return None
    return set(sig.parameters)


def _clean_message_content(result: Dict[str, Any]) -> Dict[str, Any]:
    for ch in result.get("choices") or []:
        msg = ch.get("message")
        if isinstance(msg, dict) and isinstance(msg.get("content"), str):
            clean_text, parsed_reasoning = extract_reasoning_and_content(msg["content"])
            msg["content"] = clean_text
            if parsed_reasoning:
                existing = (msg.get("reasoning_content") or "").strip()
                msg["reasoning_content"] = f"{existing}\n\n{parsed_reasoning}".strip() if existing else parsed_reasoning
    return result


def build_generation_params(body: Dict[str, Any], fitted, max_tokens: int, llama) -> Dict[str, Any]:
    """Map an OpenAI request body to llama-cpp-python create_chat_completion arguments."""
    stop = body.get("stop")
    stops = list(stop) if isinstance(stop, list) else [stop] if isinstance(stop, str) else []
    stops += [s for s in DEFAULT_STOP_TOKENS if s not in stops]

    params: Dict[str, Any] = {
        "messages": fitted,
        "temperature": float(body.get("temperature", 0.8)),
        "top_p": float(body.get("top_p", 0.95)),
        "repeat_penalty": float(body.get("repeat_penalty", body.get("repetition_penalty", 1.1))),
        "max_tokens": max_tokens,
        "stop": stops,
    }
    optional: Dict[str, Any] = {
        "top_k": int(body.get("top_k", 40)),
        "min_p": float(body.get("min_p", 0.05)),
        "presence_penalty": float(body.get("presence_penalty", 0.0)),
        "frequency_penalty": float(body.get("frequency_penalty", 0.0)),
    }
    if body.get("seed") is not None:
        optional["seed"] = int(body["seed"])
    response_format = body.get("response_format")
    # JSON requests are finished by the JSON end detector instead of a grammar: grammar sampling is
    # slow with large vocabularies and breaks some chat templates. Clients can still opt in.
    if body.get("grammar") is True and isinstance(response_format, dict) and response_format.get("type") in ("json_object", "json_schema"):
        optional["response_format"] = response_format

    accepted = _accepted_kwargs(getattr(llama, "create_chat_completion", None))
    for key, val in optional.items():
        if accepted is None or key in accepted:
            params[key] = val
        elif key == "response_format":
            logger.warning("response_format is not supported by the installed engine; ignoring it")
    return params


def collect_completion(llama, params: Dict[str, Any], json_mode: bool, prompt_tokens: int = 0) -> Dict[str, Any]:
    """Non-streaming completion built from the engine's stream.

    Reasoning is separated, invented chat turns are cut, and a JSON answer stops generating the
    moment its top-level value is complete (saves time and prevents trailing garbage).
    """
    sanitizer = StreamSanitizer()
    detector = JsonEndDetector() if json_mode else None
    content_parts: List[str] = []
    reasoning_parts: List[str] = []
    finish_reason = "stop"
    completion_tokens = 0
    generator = llama.create_chat_completion(stream=True, **params)
    if isinstance(generator, dict):
        # Engines without streaming support return the whole completion at once.
        result = _clean_message_content(generator)
        for ch in result.get("choices") or []:
            msg = ch.get("message")
            if isinstance(msg, dict) and isinstance(msg.get("content"), str):
                text = msg["content"]
                if detector is not None:
                    end = detector.feed(text)
                    if end >= 0:
                        text = text[:end]
                else:
                    text = cut_role_leak(text)
                msg["content"] = text
        return result
    try:
        for chunk in generator:
            choice0 = (chunk.get("choices") or [{}])[0] if isinstance(chunk, dict) else {}
            delta = choice0.get("delta") or {}
            piece = delta.get("content") if isinstance(delta, dict) else None
            if isinstance(piece, str) and piece:
                completion_tokens += 1
                c, r = sanitizer.feed(piece)
                if r:
                    reasoning_parts.append(r)
                if c:
                    if detector is not None:
                        end = detector.feed(c)
                        if end >= 0:
                            content_parts.append(c[:end])
                            break
                    content_parts.append(c)
            if choice0.get("finish_reason"):
                finish_reason = choice0["finish_reason"]
                break
    finally:
        try:
            generator.close()
        except Exception:
            pass
    if detector is None or not detector.done:
        tail_c, tail_r = sanitizer.finish()
        content_parts.append(tail_c)
        reasoning_parts.append(tail_r)
    content = "".join(content_parts)
    if not json_mode:
        content = cut_role_leak(content)
    content, extra_reasoning = extract_reasoning_and_content(content)
    reasoning = "\n\n".join(p for p in ["".join(reasoning_parts).strip(), extra_reasoning] if p)
    message: Dict[str, Any] = {"role": "assistant", "content": content}
    if reasoning:
        message["reasoning_content"] = reasoning
    return {
        "id": f"chatcmpl-{int(time.time() * 1000)}",
        "object": "chat.completion",
        "created": int(time.time()),
        "model": "local",
        "choices": [{"index": 0, "message": message, "finish_reason": finish_reason}],
        "usage": {
            "prompt_tokens": int(prompt_tokens),
            "completion_tokens": completion_tokens,
            "total_tokens": int(prompt_tokens) + completion_tokens,
        },
    }


@asynccontextmanager
async def lifespan(_app: FastAPI):
    threading.Timer(1.0, _auto_load_last_model).start()
    yield


def create_app() -> FastAPI:
    app = FastAPI(title="SilkSocial Hub", version=__version__, docs_url=None, redoc_url=None, lifespan=lifespan)
    app.add_middleware(
        CORSMiddleware,
        allow_origins=["*"],
        allow_methods=["*"],
        allow_headers=["*"],
        expose_headers=EXPOSED_HEADERS,
    )

    allow_remote_dashboard = os.environ.get("SILKSOCIAL_ALLOW_REMOTE_DASHBOARD") == "1"

    @app.middleware("http")
    async def access_policy(request: Request, call_next):
        path = request.url.path
        host = request.client.host if request.client else ""
        public = path in PUBLIC_API_PATHS
        management = not public and (path == "/" or path.startswith("/api/") or path.startswith("/static/"))
        if management and request.method != "OPTIONS" and not allow_remote_dashboard and not _is_local_client(host):
            return _error(403, "local_only", "The dashboard is available only on the computer running the server.")
        if (public or path in ("/health", "/v1/health") or path.startswith("/v1/")) and host not in LOOPBACK:
            clients[host] = time.time()
        response = await call_next(request)
        if path.startswith("/static/"):
            response.headers["Cache-Control"] = "no-store"
        return response

    # ------------------------------------------------------------------ Pairing and OpenAI-compatible API

    @app.get("/api/pair")
    def pair():
        return pair_info()

    @app.get("/health")
    @app.get("/v1/health")
    def health():
        status = engine.status()
        return {
            "status": "ok",
            "service": "SilkSocial Hub",
            "app": APP_ID,
            "version": __version__,
            "active_model": status["model"] or "none",
            "model_ready": status["ready"],
            "is_loading": status["is_loading"],
            "loading_step": status["loading_step"],
            "loading_progress": status.get("loading_progress", 0.0),
            "loading_elapsed": status.get("loading_elapsed", 0.0),
            "n_ctx": status["n_ctx"],
            "vision": bool(status["projector"]),
            "recommended_prompt_tokens": status["recommended_prompt_tokens"],
            "recommended_batch": status["recommended_batch"],
            "engine_gpu_offload": bool(engine_info().get("gpu_offload")),
            "engine_setup": engine_setup_diagnostics(),
            "uptime_sec": int(time.time() - started_at),
        }

    @app.get("/v1/models")
    def list_models():
        status = engine.status()
        plan = status["plan"]
        data = []
        if status["model"]:
            data.append(
                {
                    "id": status["model"],
                    "object": "model",
                    "created": int(started_at),
                    "owned_by": "silksocial-hub",
                    "loaded": status["ready"],
                    "context_length": status["n_ctx"],
                    "recommended_prompt_tokens": status["recommended_prompt_tokens"],
                    "recommended_batch": status["recommended_batch"],
                    "vision": bool(status["projector"]),
                    "offload": plan.get("offload", ""),
                }
            )
        return {"object": "list", "data": data}

    @app.post("/v1/chat/completions")
    async def chat_completions(req: Request):
        try:
            body = await req.json()
        except Exception:
            return _error(400, "invalid_json", "Request body must be JSON.")
        if not isinstance(body, dict):
            return _error(400, "invalid_request", "Request body must be a JSON object.")
        messages = body.get("messages")
        if not isinstance(messages, list) or not messages:
            return _error(400, "invalid_request", "messages must be a non-empty list.")

        llama = engine.llama
        if llama is None:
            message = "A model is still loading. Try again in a moment." if engine.is_loading else "No model is loaded. Open the dashboard and choose a model."
            return _error(503, "no_model", message)

        if _has_images(messages) and not engine.status()["projector"]:
            return _error(
                400,
                "vision_unavailable",
                "The loaded model cannot read images. Load a vision model together with its projector (mmproj) file in the dashboard.",
            )

        n_ctx = engine.n_ctx
        stream = bool(body.get("stream", False))
        try:
            requested = int(body.get("max_tokens") or body.get("max_completion_tokens") or 1024)
        except (TypeError, ValueError):
            requested = 1024
        max_tokens = max(16, min(requested, max(256, n_ctx // 2)))

        fitted, report = await asyncio.to_thread(fit_messages, messages, n_ctx, max_tokens, engine.count_tokens)
        max_tokens = max(64, min(max_tokens, n_ctx - report["prompt_tokens"] - 16))
        if report["dropped"] or report["system_trimmed"]:
            logger.warning(
                f"Context guard: prompt {report['prompt_tokens']}/{n_ctx} tokens, "
                f"dropped {report['dropped']} old turns, system trimmed: {report['system_trimmed']}"
            )

        try:
            params = build_generation_params(body, fitted, max_tokens, llama)
        except (TypeError, ValueError) as e:
            return _error(400, "invalid_request", f"Invalid sampling parameter: {e}")

        headers = {
            "X-SilkSocial-Context": f"n_ctx={n_ctx}; prompt={report['prompt_tokens']}; dropped={report['dropped']}"
        }
        json_mode = wants_json(body)
        client = req.client.host if req.client else "unknown"
        logger.info(
            f"Request from {client}: {len(messages)} messages, prompt {report['prompt_tokens']}/{n_ctx} tokens, "
            f"stream={stream}{', json' if json_mode else ''}"
        )

        if stream:
            job = GenerationJob(llama, params, engine.inference_lock, asyncio.get_running_loop())
            job.start()
            sanitizer = StreamSanitizer()
            detector = JsonEndDetector() if json_mode else None

            def finish_chunk(reason: str = "stop") -> str:
                chunk = {
                    "id": "chatcmpl-end",
                    "object": "chat.completion.chunk",
                    "choices": [{"index": 0, "delta": {}, "finish_reason": reason}],
                }
                return f"data: {json.dumps(chunk)}\n\n"

            async def event_stream():
                try:
                    while True:
                        kind, payload = await job.events.get()
                        if kind == "chunk":
                            choice0 = (payload.get("choices") or [{}])[0] if isinstance(payload, dict) else {}
                            delta = choice0.get("delta") if isinstance(choice0, dict) else None
                            json_complete = False
                            if isinstance(delta, dict) and (
                                isinstance(delta.get("content"), str) or bool(choice0.get("finish_reason"))
                            ):
                                content_delta = ""
                                reasoning_delta = ""
                                raw_piece = delta.get("content")
                                if isinstance(raw_piece, str) and raw_piece:
                                    content_delta, reasoning_delta = sanitizer.feed(raw_piece)
                                existing_reasoning = delta.get("reasoning_content")
                                combined_reasoning = (existing_reasoning or "") + reasoning_delta
                                if choice0.get("finish_reason"):
                                    tail_c, tail_r = sanitizer.finish()
                                    content_delta += tail_c
                                    combined_reasoning += tail_r
                                if detector is not None and content_delta:
                                    end = detector.feed(content_delta)
                                    if end >= 0:
                                        content_delta = content_delta[:end]
                                        json_complete = True
                                if not content_delta and not combined_reasoning and not choice0.get("finish_reason") and not json_complete:
                                    continue
                                new_delta = dict(delta)
                                if content_delta:
                                    new_delta["content"] = content_delta
                                else:
                                    new_delta.pop("content", None)
                                if combined_reasoning:
                                    new_delta["reasoning_content"] = combined_reasoning
                                choice0["delta"] = new_delta
                            yield f"data: {json.dumps(payload)}\n\n"
                            if json_complete:
                                # The requested JSON is complete: stop the model before it invents more.
                                job.cancel.set()
                                yield finish_chunk()
                                yield "data: [DONE]\n\n"
                                break
                        elif kind == "error":
                            yield f"data: {json.dumps({'error': {'message': payload, 'type': 'inference_error', 'code': 'inference_error'}})}\n\n"
                        else:
                            tail_c, tail_r = sanitizer.finish()
                            if detector is not None and tail_c and not detector.done:
                                end = detector.feed(tail_c)
                                if end >= 0:
                                    tail_c = tail_c[:end]
                            if tail_c or tail_r:
                                tail_delta: Dict[str, Any] = {}
                                if tail_c:
                                    tail_delta["content"] = tail_c
                                if tail_r:
                                    tail_delta["reasoning_content"] = tail_r
                                flush_chunk = {
                                    "id": "chatcmpl-flush",
                                    "object": "chat.completion.chunk",
                                    "choices": [{"index": 0, "delta": tail_delta, "finish_reason": None}],
                                }
                                yield f"data: {json.dumps(flush_chunk)}\n\n"
                            yield "data: [DONE]\n\n"
                            break
                finally:
                    # Runs when the client disconnects too: stops generation at the next token.
                    job.cancel.set()

            return StreamingResponse(event_stream(), media_type="text/event-stream", headers=headers)

        prompt_tokens = int(report["prompt_tokens"])

        def run_blocking():
            # Generated as a stream internally, so a JSON answer can end the moment it is complete.
            with engine.inference_lock:
                with engine.state_lock:
                    engine.gen_started_at = time.time()
                try:
                    return collect_completion(llama, params, json_mode, prompt_tokens)
                finally:
                    with engine.state_lock:
                        engine.gen_started_at = 0.0

        try:
            result = await asyncio.to_thread(run_blocking)
        except Exception as e:
            logger.error(f"Inference error: {e}")
            return _error(500, "inference_error", str(e))
        return JSONResponse(result, headers=headers)

    # ------------------------------------------------------------------ Dashboard: status and hardware

    @app.get("/api/status")
    def get_status():
        port = port_holder["port"]
        mem = psutil.virtual_memory()
        now = time.time()
        recent = sorted(((t, h) for h, t in clients.items() if now - t < CLIENT_ACTIVE_SEC), reverse=True)
        return {
            "app": APP_ID,
            "version": __version__,
            "uptime_sec": int(now - started_at),
            "port": port,
            "engine": engine_info(),
            "engine_setup": engine_setup_diagnostics(),
            "model": engine.status(),
            "download": downloads.status(),
            "network": network_info(port),
            "phone": {
                "connected": bool(recent),
                "seconds_ago": int(now - recent[0][0]) if recent else None,
                "address": recent[0][1] if recent else None,
            },
            "ram": {"total": mem.total, "used": mem.total - mem.available},
            "settings": settings.get_all(),
        }

    @app.get("/api/hardware")
    def get_hardware():
        hw = analyze_hardware(fresh_gpu=True)
        return {"hardware": hw, "profile": build_profile(hw)}

    # ------------------------------------------------------------------ Dashboard: local models

    @app.get("/api/models")
    def get_models():
        status = engine.status()
        data = library.scan(status["model"], status["projector"])
        data["models_dir"] = str(MODELS_DIR)
        return data

    @app.get("/api/models/plan")
    def preview_plan(model: str, projector: str = ""):
        if Path(model).name != model:
            raise HTTPException(400, "invalid file name")
        if not (MODELS_DIR / model).is_file():
            raise HTTPException(404, "model not found")
        return engine.build_plan(model, projector or None, {})

    @app.post("/api/models/load")
    async def load_model(req: Request):
        data = await req.json()
        model = str(data.get("model") or "")
        projector = data.get("projector") or None
        if not model or Path(model).name != model:
            raise HTTPException(400, "model is required")
        if projector and Path(projector).name != projector:
            raise HTTPException(400, "invalid projector name")
        if projector is None and data.get("auto_projector", True):
            names = [p["filename"] for p in library.scan()["projectors"]]
            projector = library.pair_projector(model, names)
        try:
            engine.load_async(model, projector, {"n_ctx": data.get("n_ctx"), "n_gpu_layers": data.get("n_gpu_layers")})
        except RuntimeError:
            raise HTTPException(409, "another model is loading")
        return {"ok": True, "model": model, "projector": projector}

    @app.post("/api/models/unload")
    def unload_model():
        engine.unload()
        return {"ok": True}

    @app.delete("/api/models/{filename}")
    def delete_model(filename: str):
        if Path(filename).name != filename:
            raise HTTPException(400, "invalid file name")
        path = MODELS_DIR / filename
        if not path.is_file():
            raise HTTPException(404, "file not found")
        status = engine.status()
        if filename in (status["model"], status["projector"]):
            engine.unload()
        path.unlink()
        library.drop_meta(filename)
        logger.info(f"Deleted {filename}")
        return {"ok": True}

    # ------------------------------------------------------------------ Dashboard: catalog and downloads

    def arch_check(arch: str) -> Optional[bool]:
        return archs.supports_architecture(arch)

    def installed_names():
        data = library.scan()
        return [m["filename"] for m in data["models"] + data["projectors"]]

    @app.get("/api/recommendations")
    async def get_recommendations(kind: str = "chat", refresh: bool = False, uncensored: bool = False):
        if kind not in ("chat", "vision"):
            kind = "chat"
        hw = analyze_hardware(fresh_gpu=True)
        try:
            return await asyncio.to_thread(store.recommendations, kind, hw, arch_check, installed_names(), refresh, uncensored)
        except store.StoreError as e:
            raise HTTPException(502, str(e))

    @app.get("/api/hf/search")
    async def hf_search(q: str = "", kind: str = "chat", uncensored: bool = False):
        query = q.strip()
        if not query and not uncensored:
            return {"results": []}
        if "huggingface.co/" in query:
            query = store.parse_repo_id(query).split("/")[-1]
        try:
            results = await asyncio.to_thread(store.search, query, kind, arch_check, uncensored)
        except store.StoreError as e:
            raise HTTPException(502, str(e))
        return {"results": results}

    @app.post("/api/hf/inspect")
    async def hf_inspect(req: Request):
        data = await req.json()
        repo_id = store.parse_repo_id(str(data.get("repo_id") or ""))
        kind = str(data.get("kind") or "")
        if "/" not in repo_id:
            raise HTTPException(400, "repo_id is required")
        hw = analyze_hardware(fresh_gpu=False)
        try:
            result = await asyncio.to_thread(store.inspect_repo, repo_id, hw, arch_check, kind)
        except store.StoreError as e:
            code = 404 if str(e) == "not_found" else 502
            raise HTTPException(code, str(e))
        installed = set(installed_names())
        for f in result.get("files", []):
            f["installed"] = f["local_name"] in installed
        rec = result.get("recommended_download")
        if isinstance(rec, dict) and rec.get("file"):
            rec["file"]["installed"] = rec["file"].get("local_name") in installed
            all_inst = bool(rec["file"]["installed"])
            if isinstance(rec.get("projector"), dict):
                rec["projector"]["installed"] = rec["projector"].get("local_name") in installed
                all_inst = all_inst and bool(rec["projector"]["installed"])
            rec["all_installed"] = all_inst
        return result

    @app.post("/api/downloads")
    async def start_download(req: Request):
        data = await req.json()
        repo_id = store.parse_repo_id(str(data.get("repo_id") or ""))
        raw_files = data.get("files") or []
        if "/" not in repo_id or not raw_files:
            raise HTTPException(400, "repo_id and files are required")
        specs = []
        for item in raw_files:
            filename = str(item.get("filename") or "")
            if not filename.lower().endswith(".gguf") or ".." in filename or filename.startswith("/"):
                raise HTTPException(400, "invalid file name")
            role = "projector" if str(item.get("role") or "") == "projector" else "model"
            item_repo = store.parse_repo_id(str(item.get("repo_id"))) if item.get("repo_id") else repo_id
            custom_local = Path(str(item.get("local_name") or "")).name if item.get("local_name") else ""
            specs.append(
                {
                    "repo_id": item_repo,
                    "filename": filename,
                    "local_name": custom_local or store.local_name(item_repo, filename),
                    "size_bytes": int(item.get("size_bytes") or 0),
                    "role": role,
                }
            )
        load_after = bool(data.get("load_after"))

        def on_complete(_names):
            if not load_after:
                return
            model = next((s["local_name"] for s in specs if s["role"] == "model"), None)
            projector = next((s["local_name"] for s in specs if s["role"] == "projector"), None)
            if model and not engine.is_loading:
                try:
                    engine.load_async(model, projector, {})
                except RuntimeError:
                    pass

        try:
            downloads.start(repo_id, specs, on_complete)
        except RuntimeError:
            raise HTTPException(409, "another download is in progress")
        except OSError:
            raise HTTPException(507, "not enough disk space")
        return {"ok": True}

    @app.post("/api/downloads/cancel")
    def cancel_download():
        downloads.cancel()
        return {"ok": True}

    # ------------------------------------------------------------------ Dashboard: settings and diagnostics

    @app.get("/api/settings")
    def get_settings():
        return settings.get_all()

    @app.post("/api/settings")
    async def save_settings(req: Request):
        data = await req.json()
        clean: Dict[str, Any] = {}
        try:
            if "ctx_cap" in data:
                clean["ctx_cap"] = max(2048, min(int(data["ctx_cap"]), 131072))
            if "kv_quant" in data:
                clean["kv_quant"] = bool(data["kv_quant"])
            if "auto_load_last" in data:
                clean["auto_load_last"] = bool(data["auto_load_last"])
            if "ctx_mode" in data:
                clean["ctx_mode"] = "auto" if data["ctx_mode"] in ("auto", None, "") else str(int(data["ctx_mode"]))
            if "gpu_layers_mode" in data:
                clean["gpu_layers_mode"] = "auto" if data["gpu_layers_mode"] in ("auto", None, "") else str(int(data["gpu_layers_mode"]))
            if "preferred_ip" in data:
                clean["preferred_ip"] = str(data["preferred_ip"] or "").strip()[:64]
        except (TypeError, ValueError):
            raise HTTPException(400, "invalid setting value")
        return settings.update(clean)

    @app.get("/api/logs")
    def get_logs():
        return {"logs": logger.entries()}

    @app.post("/api/logs/clear")
    def clear_logs():
        logger.clear()
        return {"ok": True}

    @app.get("/api/logs/download")
    def download_report():
        hw = analyze_hardware(fresh_gpu=True)
        profile = build_profile(hw)
        info = engine_info()
        status = engine.status()
        adapters = local_adapters()
        lib = library.scan(status["model"], status["projector"])
        gib = 1024 ** 3
        lines = [
            "SilkSocial Hub - diagnostic report",
            f"Generated: {datetime.now().strftime('%Y-%m-%d %H:%M:%S')}",
            "",
            "[System]",
            f"OS: {hw['os']}",
            f"Python: {platform.python_version()} ({sys.executable})",
            f"Hub version: {__version__}",
            f"Engine: available={info['available']} backend={info['backend']} version={info['version']} {info['error']}",
            "",
            "[Hardware]",
            f"CPU: {hw['cpu']['cores']} cores / {hw['cpu']['threads']} threads ({hw['cpu']['arch']})",
            f"RAM: {hw['ram_total'] / gib:.1f} GB total, {hw['ram_available'] / gib:.1f} GB available",
            f"GPU: {hw['gpu']['name'] or 'none'} ({hw['gpu']['vram_total'] / gib:.1f} GB total, {hw['gpu']['vram_free'] / gib:.1f} GB free)",
            f"Compute capability: {hw['gpu']['compute_cap'] or 'n/a'}  Driver: {hw['gpu']['driver'] or 'n/a'}",
            f"Tier: {profile['tier']} (GPU budget {profile['gpu_budget_gb']} GB, RAM budget {profile['ram_budget_gb']} GB)",
            "",
            "[Network]",
            f"Port: {port_holder['port']}",
        ]
        lines += [f"  {a['ip']} ({a['interface']}, {a['kind']}){' primary' if a['is_primary'] else ''}" for a in adapters]
        lines += ["", "[Models]"]
        for m in lib["models"] + lib["projectors"]:
            tag = "projector" if m["is_projector"] else "model"
            lines.append(f"  {m['filename']} ({m['size_bytes'] / gib:.2f} GB, {tag}, arch={m['arch'] or '?'}){' ACTIVE' if m['is_active'] else ''}")
        lines += [
            "",
            "[Active model]",
            f"Model: {status['model'] or 'none'}  Projector: {status['projector'] or 'none'}",
            f"Plan: {json.dumps({k: v for k, v in status['plan'].items() if k != 'warnings'})}",
            f"Warnings: {status['plan'].get('warnings', [])}",
            f"Last load error: {status['load_error']}",
            "",
            "[Log]",
        ]
        lines += logger.entries()
        filename = f"silksocial_report_{datetime.now().strftime('%Y%m%d_%H%M%S')}.txt"
        return Response(
            "\n".join(lines),
            media_type="text/plain; charset=utf-8",
            headers={"Content-Disposition": f'attachment; filename="{filename}"'},
        )

    # ------------------------------------------------------------------ Web dashboard

    @app.get("/")
    def index():
        page = WEB_DIR / "index.html"
        if not page.is_file():
            return Response("Dashboard files are missing (web/index.html).", status_code=500)
        return FileResponse(page, headers={"Cache-Control": "no-store"})

    app.mount("/static", StaticFiles(directory=str(WEB_DIR)), name="static")

    return app
