import json
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from fastapi.testclient import TestClient  # noqa: E402

from hub import __version__, api, settings  # noqa: E402
from hub.engine import engine  # noqa: E402


class FakeLlama:
    """Stands in for llama_cpp.Llama: records the call and returns canned output."""

    def __init__(self, text="<think>plan</think>Hello from the hub.", chunks=None):
        self.text = text
        self.chunks = chunks
        self.calls = []

    def tokenize(self, data, add_bos=False, special=False):
        return list(range(max(1, len(data) // 4)))

    def create_chat_completion(self, messages, stream=False, temperature=0.8, top_p=0.95, repeat_penalty=1.1,
                               max_tokens=256, stop=None, top_k=40, min_p=0.05, seed=None, response_format=None):
        self.calls.append({"messages": messages, "stream": stream, "response_format": response_format, "max_tokens": max_tokens})
        if stream:
            return self._stream()
        return {
            "id": "chatcmpl-test",
            "object": "chat.completion",
            "choices": [{"index": 0, "message": {"role": "assistant", "content": self.text}, "finish_reason": "stop"}],
        }

    def _stream(self):
        pieces = self.chunks or ["<th", "ink>plan</th", "ink>", "Hel", "lo"]
        for p in pieces:
            yield {"id": "c", "object": "chat.completion.chunk", "choices": [{"index": 0, "delta": {"content": p}, "finish_reason": None}]}
        yield {"id": "c", "object": "chat.completion.chunk", "choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}]}


class ApiTestBase(unittest.TestCase):
    def setUp(self):
        self._saved = (engine.llama, engine.projector_name, engine.model_name, dict(engine.plan))
        self.client = TestClient(api.create_app())
        self.local = TestClient(api.create_app(), client=("127.0.0.1", 50000))

    def tearDown(self):
        engine.llama, engine.projector_name, engine.model_name, engine.plan = self._saved

    def load_fake(self, llama, projector=""):
        engine.llama = llama
        engine.model_name = "test-model.gguf"
        engine.projector_name = projector
        engine.plan = {"n_ctx": 8192, "offload": "full", "n_layer": 32, "layers_gpu": 32}


class VisionGuardTests(ApiTestBase):
    def test_image_without_vision_model_is_rejected_with_clear_error(self):
        self.load_fake(FakeLlama())
        body = {"messages": [{"role": "user", "content": [
            {"type": "text", "text": "what is this?"},
            {"type": "image_url", "image_url": {"url": "data:image/png;base64,AAAA"}},
        ]}]}
        res = self.client.post("/v1/chat/completions", json=body)
        self.assertEqual(res.status_code, 400)
        self.assertEqual(res.json()["error"]["code"], "vision_unavailable")

    def test_image_with_projector_is_passed_through(self):
        llama = FakeLlama(text="A cat.")
        self.load_fake(llama, projector="mmproj.gguf")
        body = {"messages": [{"role": "user", "content": [
            {"type": "text", "text": "what is this?"},
            {"type": "image_url", "image_url": {"url": "data:image/png;base64,AAAA"}},
        ]}]}
        res = self.client.post("/v1/chat/completions", json=body)
        self.assertEqual(res.status_code, 200)
        parts = llama.calls[0]["messages"][-1]["content"]
        self.assertEqual(parts[1]["type"], "image_url")

    def test_no_model_returns_503(self):
        engine.llama = None
        res = self.client.post("/v1/chat/completions", json={"messages": [{"role": "user", "content": "hi"}]})
        self.assertEqual(res.status_code, 503)
        self.assertEqual(res.json()["error"]["code"], "no_model")

    def test_invalid_requests(self):
        self.assertEqual(self.client.post("/v1/chat/completions", content=b"not json").status_code, 400)
        self.assertEqual(self.client.post("/v1/chat/completions", json={"messages": []}).status_code, 400)


class CompletionTests(ApiTestBase):
    def test_non_stream_separates_reasoning(self):
        self.load_fake(FakeLlama(chunks=["<think>pl", "an</think>", "Hello from ", "the hub."]))
        res = self.client.post("/v1/chat/completions", json={"messages": [{"role": "user", "content": "hi"}]})
        self.assertEqual(res.status_code, 200)
        msg = res.json()["choices"][0]["message"]
        self.assertEqual(msg["content"], "Hello from the hub.")
        self.assertEqual(msg["reasoning_content"], "plan")
        self.assertIn("X-SilkSocial-Context", res.headers)

    def test_non_stream_cuts_invented_user_turn(self):
        self.load_fake(FakeLlama(chunks=["ну латте наверное", "\nUSER: kot: а ты любишь", " сладкое?"]))
        res = self.client.post("/v1/chat/completions", json={"messages": [{"role": "user", "content": "hi"}]})
        self.assertEqual(res.json()["choices"][0]["message"]["content"], "ну латте наверное")

    def test_default_stops_include_role_labels(self):
        llama = FakeLlama(chunks=["ok"])
        params = api.build_generation_params({}, [{"role": "user", "content": "hi"}], 64, llama)
        for token in ("USER:", "ASSISTANT:", "\nHuman:", "<turn|>", "<|turn>", "<end_of_turn>"):
            self.assertIn(token, params["stop"])

    def test_stream_separates_reasoning(self):
        self.load_fake(FakeLlama())
        with self.client.stream("POST", "/v1/chat/completions", json={"messages": [{"role": "user", "content": "hi"}], "stream": True}) as res:
            self.assertEqual(res.status_code, 200)
            lines = [line for line in res.iter_lines() if line.startswith("data: ")]
        self.assertEqual(lines[-1], "data: [DONE]")
        content, reasoning = "", ""
        for line in lines[:-1]:
            delta = json.loads(line[6:])["choices"][0]["delta"]
            content += delta.get("content", "")
            reasoning += delta.get("reasoning_content", "")
        self.assertEqual(content, "Hello")
        self.assertEqual(reasoning, "plan")

    def test_json_request_stops_after_complete_object(self):
        llama = FakeLlama(chunks=['{"messages": ["ну ', 'латте"], "image_query": null}', '\nUSER: kot: а ты?"}'])
        self.load_fake(llama)
        res = self.client.post("/v1/chat/completions", json={
            "messages": [{"role": "user", "content": "json"}],
            "response_format": {"type": "json_object"},
        })
        self.assertEqual(res.status_code, 200)
        content = res.json()["choices"][0]["message"]["content"]
        self.assertEqual(json.loads(content), {"messages": ["ну латте"], "image_query": None})
        # No grammar is forced on the engine unless the client asks for it.
        self.assertIsNone(llama.calls[0]["response_format"])

    def test_json_stream_stops_after_complete_object(self):
        llama = FakeLlama(chunks=['{"items":[{"t":"a}b"}', ']}', ' trailing', ' USER: more'])
        self.load_fake(llama)
        body = {"messages": [{"role": "user", "content": "json"}], "stream": True, "response_format": {"type": "json_object"}}
        with self.client.stream("POST", "/v1/chat/completions", json=body) as res:
            lines = [line for line in res.iter_lines() if line.startswith("data: ")]
        content = "".join(json.loads(l[6:])["choices"][0]["delta"].get("content", "") for l in lines[:-1])
        self.assertEqual(json.loads(content), {"items": [{"t": "a}b"}]})
        self.assertEqual(lines[-1], "data: [DONE]")

    def test_grammar_opt_in_passes_response_format(self):
        llama = FakeLlama(chunks=['{"posts": []}'])
        self.load_fake(llama)
        res = self.client.post("/v1/chat/completions", json={
            "messages": [{"role": "user", "content": "json"}],
            "response_format": {"type": "json_object"},
            "grammar": True,
        })
        self.assertEqual(res.status_code, 200)
        self.assertEqual(llama.calls[0]["response_format"], {"type": "json_object"})

    def test_response_format_ignored_when_engine_lacks_it(self):
        class OldLlama(FakeLlama):
            def create_chat_completion(self, messages, stream=False, temperature=0.8, top_p=0.95, repeat_penalty=1.1, max_tokens=256, stop=None):
                self.calls.append({"messages": messages})
                return {"choices": [{"index": 0, "message": {"role": "assistant", "content": "ok"}, "finish_reason": "stop"}]}

        self.load_fake(OldLlama())
        res = self.client.post("/v1/chat/completions", json={
            "messages": [{"role": "user", "content": "json"}],
            "response_format": {"type": "json_object"},
            "grammar": True,
        })
        self.assertEqual(res.status_code, 200)
        self.assertEqual(res.json()["choices"][0]["message"]["content"], "ok")

    def test_stream_disconnect_cancels_generation(self):
        produced = []

        class SlowLlama(FakeLlama):
            def _stream(self):
                for i in range(200):
                    produced.append(i)
                    time.sleep(0.01)
                    yield {"choices": [{"index": 0, "delta": {"content": "x"}, "finish_reason": None}]}

        self.load_fake(SlowLlama())
        with self.client.stream("POST", "/v1/chat/completions", json={"messages": [{"role": "user", "content": "hi"}], "stream": True}) as res:
            for line in res.iter_lines():
                if line.startswith("data: "):
                    break
        deadline = time.time() + 3
        while engine.inference_lock.locked() and time.time() < deadline:
            time.sleep(0.05)
        self.assertFalse(engine.inference_lock.locked())
        self.assertLess(len(produced), 200)

    def test_models_lists_loaded_model(self):
        self.load_fake(FakeLlama(), projector="mmproj.gguf")
        data = self.client.get("/v1/models").json()["data"]
        self.assertEqual(data[0]["id"], "test-model.gguf")
        self.assertTrue(data[0]["vision"])
        self.assertEqual(data[0]["context_length"], 8192)
        engine.llama, engine.model_name = None, ""
        self.assertEqual(self.client.get("/v1/models").json()["data"], [])


class PairTests(ApiTestBase):
    def test_pair_is_public_and_describes_the_server(self):
        engine.llama, engine.model_name, engine.projector_name = None, "", ""
        res = self.client.get("/api/pair", headers={"Origin": "http://example.test"})
        self.assertEqual(res.status_code, 200)
        self.assertEqual(res.headers.get("access-control-allow-origin"), "*")
        self.assertEqual(res.json(), {
            "app": "silksocial-hub",
            "version": __version__,
            "model": None,
            "vision": False,
            "ctx": 0,
            "recommended_batch": 0,
        })

    def test_pair_reports_loaded_model(self):
        self.load_fake(FakeLlama(), projector="mmproj.gguf")
        data = self.client.get("/api/pair").json()
        self.assertEqual(data["model"], "test-model.gguf")
        self.assertTrue(data["vision"])
        self.assertEqual(data["ctx"], 8192)
        self.assertGreaterEqual(data["recommended_batch"], 1)

    def test_pair_marks_phone_as_connected(self):
        api.clients.clear()
        self.client.get("/api/pair")
        status = self.local.get("/api/status").json()
        self.assertTrue(status["phone"]["connected"])

    def test_cors_preflight(self):
        res = self.client.options("/v1/chat/completions", headers={
            "Origin": "capacitor://localhost",
            "Access-Control-Request-Method": "POST",
            "Access-Control-Request-Headers": "content-type",
        })
        self.assertEqual(res.status_code, 200)
        self.assertEqual(res.headers.get("access-control-allow-origin"), "*")

    def test_status_exposes_qr_payload_per_adapter(self):
        data = self.local.get("/api/status").json()
        port = data["port"]
        for a in data["network"]["adapters"]:
            self.assertEqual(a["url"], f"http://{a['ip']}:{port}/v1")
            self.assertEqual(a["pair_uri"], f"silksocial://pair?url=http://{a['ip']}:{port}/v1")

    def test_health(self):
        data = self.client.get("/health").json()
        self.assertEqual(data["status"], "ok")
        self.assertEqual(data["app"], "silksocial-hub")
        self.assertEqual(self.client.get("/v1/health").status_code, 200)


class DashboardTests(ApiTestBase):
    def test_dashboard_is_local_only_and_fast(self):
        self.assertEqual(self.client.get("/").status_code, 403)
        self.assertEqual(self.client.get("/api/status").status_code, 403)

        html = self.local.get("/")
        self.assertEqual(html.status_code, 200)
        self.assertIn("SilkSocial Hub", html.text)

        t0 = time.monotonic()
        st = self.local.get("/api/status")
        self.assertLess(time.monotonic() - t0, 1.5)
        self.assertEqual(st.status_code, 200)
        data = st.json()
        self.assertEqual(data["version"], __version__)
        for key in ("engine", "model", "network", "phone", "settings"):
            self.assertIn(key, data)
        for removed in ("image_engine", "lora_trainer", "coordinator"):
            self.assertNotIn(removed, data)

        static_js = self.local.get("/static/app.js")
        self.assertEqual(static_js.status_code, 200)
        self.assertEqual(static_js.headers.get("cache-control"), "no-store")

    def test_removed_routes_are_gone(self):
        for path in ("/v1/images/generations", "/api/images/models", "/api/assistant/config", "/api/images/lora/status"):
            self.assertEqual(self.local.get(path).status_code, 404, path)

    def test_settings_roundtrip_and_validation(self):
        with tempfile.TemporaryDirectory() as tmp, \
                mock.patch.object(settings, "SETTINGS_FILE", Path(tmp) / "settings.json"), \
                mock.patch.dict(settings._cache, clear=True):
            res = self.local.post("/api/settings", json={"ctx_mode": "8192", "kv_quant": False, "preferred_ip": "192.168.1.5", "unknown": 1})
            self.assertEqual(res.status_code, 200)
            data = res.json()
            self.assertEqual(data["ctx_mode"], "8192")
            self.assertFalse(data["kv_quant"])
            self.assertEqual(data["preferred_ip"], "192.168.1.5")
            self.assertNotIn("unknown", data)
            self.assertEqual(self.local.post("/api/settings", json={"ctx_cap": "abc"}).status_code, 400)

    def test_download_rejects_non_gguf(self):
        res = self.local.post("/api/downloads", json={"repo_id": "a/b", "files": [{"filename": "x.safetensors"}]})
        self.assertEqual(res.status_code, 400)


if __name__ == "__main__":
    unittest.main()
