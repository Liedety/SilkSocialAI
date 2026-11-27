import struct
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from hub import archs, context, gguf, hardware, network, pairing, planner, sanitize, store  # noqa: E402
from hub import engine as engine_mod  # noqa: E402
from hub.hardware import GIB, build_profile  # noqa: E402


def make_hw(vram_gb=0.0, ram_gb=16.0, kind="cuda"):
    has_gpu = vram_gb > 0
    return {
        "ram_total": int(ram_gb * GIB),
        "ram_available": int(ram_gb * GIB),
        "cpu": {"cores": 8, "threads": 16, "arch": "x86_64", "name": "test"},
        "gpu": {
            "has_gpu": has_gpu,
            "kind": kind if has_gpu else "none",
            "name": "Test GPU",
            "count": 1,
            "vram_total": int(vram_gb * GIB),
            "vram_free": int(vram_gb * GIB),
            "compute_cap": "8.9",
            "driver": "560",
        },
    }


def llama_info(size_gb, n_layer=32, n_head_kv=8, head_dim=128, ctx_train=131072):
    return {
        "size_bytes": int(size_gb * GIB),
        "arch": "llama",
        "n_layer": n_layer,
        "n_ctx_train": ctx_train,
        "n_embd": 4096,
        "n_head": 32,
        "n_head_kv": n_head_kv,
        "key_len": head_dim,
        "val_len": head_dim,
    }


def write_gguf(path, kv):
    def s(text):
        raw = text.encode()
        return struct.pack("<Q", len(raw)) + raw

    blob = b"GGUF" + struct.pack("<I", 3) + struct.pack("<QQ", 0, len(kv))
    for key, value in kv:
        blob += s(key)
        if isinstance(value, str):
            blob += struct.pack("<I", 8) + s(value)
        elif isinstance(value, list):
            blob += struct.pack("<I", 9) + struct.pack("<I", 4) + struct.pack("<Q", len(value))
            blob += b"".join(struct.pack("<I", v) for v in value)
        else:
            blob += struct.pack("<I", 4) + struct.pack("<I", value)
    Path(path).write_bytes(blob)


class PlannerTests(unittest.TestCase):
    def test_small_model_on_big_gpu_gets_large_context_fully_offloaded(self):
        plan = planner.plan_load(llama_info(4.9), make_hw(vram_gb=16))
        self.assertEqual(plan["offload"], "full")
        self.assertEqual(plan["n_gpu_layers"], -1)
        self.assertGreaterEqual(plan["n_ctx"], 16384)
        self.assertEqual(plan["kv_type"], "q8_0")
        self.assertTrue(plan["flash_attn"])

    def test_8gb_gpu_with_8b_model_keeps_comfortable_context(self):
        plan = planner.plan_load(llama_info(4.9), make_hw(vram_gb=8))
        self.assertEqual(plan["offload"], "full")
        self.assertGreaterEqual(plan["n_ctx"], 8192)
        self.assertLessEqual(plan["est_gpu_gb"], 8.0)

    def test_model_larger_than_vram_uses_partial_offload(self):
        plan = planner.plan_load(llama_info(7.5, n_layer=40), make_hw(vram_gb=8, ram_gb=32))
        self.assertEqual(plan["offload"], "partial")
        self.assertGreater(plan["layers_gpu"], 0)
        self.assertLess(plan["layers_gpu"], 40)
        self.assertGreaterEqual(plan["n_ctx"], 4096)

    def test_cpu_only_has_no_gpu_flags(self):
        plan = planner.plan_load(llama_info(2.0), make_hw(vram_gb=0, ram_gb=16))
        self.assertEqual(plan["offload"], "none")
        self.assertEqual(plan["n_gpu_layers"], 0)
        self.assertFalse(plan["flash_attn"])
        self.assertEqual(plan["kv_type"], "f16")
        self.assertLessEqual(plan["n_ctx"], 8192)

    def test_context_never_exceeds_training_length(self):
        plan = planner.plan_load(llama_info(1.0, ctx_train=4096), make_hw(vram_gb=24))
        self.assertLessEqual(plan["n_ctx"], 4096)

    def test_user_context_override_is_respected(self):
        plan = planner.plan_load(llama_info(4.9), make_hw(vram_gb=16), ctx_request=12288)
        self.assertEqual(plan["n_ctx"], 12288)

    def test_kv_quant_halves_cache_estimate(self):
        info = llama_info(4.9)
        self.assertLess(planner.kv_bytes_per_token(info, "q8_0"), planner.kv_bytes_per_token(info, "f16") * 0.6)

    def test_fit_classification(self):
        hw = make_hw(vram_gb=8, ram_gb=32)
        self.assertEqual(planner.classify_fit(int(4.5 * GIB), hw), "gpu_full")
        self.assertEqual(planner.classify_fit(int(12 * GIB), hw), "gpu_partial")
        self.assertEqual(planner.classify_fit(int(60 * GIB), hw), "too_big")
        self.assertEqual(planner.classify_fit(int(4 * GIB), make_hw(vram_gb=0, ram_gb=16)), "cpu_ok")


class ContextTests(unittest.TestCase):
    @staticmethod
    def count(text):
        return len(text) // 4 + 1

    def conversation(self, turns, size=400):
        msgs = [{"role": "system", "content": "You are a social network user. " * 20}]
        for i in range(turns):
            msgs.append({"role": "user" if i % 2 == 0 else "assistant", "content": f"turn {i} " + "x" * size})
        msgs.append({"role": "user", "content": "latest question"})
        return msgs

    def test_short_conversation_is_untouched(self):
        msgs = self.conversation(4, size=50)
        fitted, report = context.fit_messages(msgs, 4096, 512, self.count)
        self.assertEqual(len(fitted), len(msgs))
        self.assertEqual(report["dropped"], 0)

    def test_long_conversation_fits_and_keeps_latest_turn(self):
        msgs = self.conversation(80)
        fitted, report = context.fit_messages(msgs, 2048, 512, self.count)
        total = sum(context.message_tokens(m, self.count) for m in fitted)
        self.assertLessEqual(total, 2048 - 256)
        self.assertEqual(fitted[-1]["content"], "latest question")
        self.assertGreater(report["dropped"], 0)
        self.assertEqual(fitted[0]["role"], "system")
        self.assertIn(context.DIGEST_HEADER, fitted[0]["content"])

    def test_history_starts_with_user_turn_after_pruning(self):
        fitted, _ = context.fit_messages(self.conversation(80), 2048, 512, self.count)
        first_dialogue = next(m for m in fitted if m["role"] != "system")
        self.assertEqual(first_dialogue["role"], "user")

    def test_window_moves_in_blocks_so_the_prompt_prefix_stays_stable(self):
        changes = 0
        previous = None
        for turns in range(90, 120):
            fitted, _ = context.fit_messages(self.conversation(turns, size=60), 2048, 512, self.count)
            prefix = fitted[0]["content"]
            if previous is not None and prefix != previous:
                changes += 1
            previous = prefix
        self.assertLessEqual(changes, 30 // context.BLOCK_MESSAGES + 2)

    def test_oversized_system_prompt_is_trimmed_not_dropped(self):
        msgs = [{"role": "system", "content": "RULES " + "lore " * 4000 + " END"}, {"role": "user", "content": "hi"}]
        fitted, report = context.fit_messages(msgs, 2048, 512, self.count)
        self.assertTrue(report["system_trimmed"])
        self.assertTrue(fitted[0]["content"].startswith("RULES"))
        self.assertTrue(fitted[0]["content"].endswith("END"))

    def test_images_count_against_budget(self):
        image = {"role": "user", "content": [{"type": "text", "text": "look"}, {"type": "image_url", "image_url": {"url": "data:"}}]}
        self.assertGreaterEqual(context.message_tokens(image, self.count), context.IMAGE_TOKENS)


class GgufTests(unittest.TestCase):
    def test_reads_architecture_and_layout(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "m.gguf"
            write_gguf(path, [
                ("general.architecture", "llama"),
                ("general.name", "Test"),
                ("llama.block_count", 32),
                ("llama.context_length", 8192),
                ("llama.embedding_length", 4096),
                ("llama.attention.head_count", 32),
                ("llama.attention.head_count_kv", 8),
                ("tokenizer.ggml.model", "gpt2"),
            ])
            info = gguf.inspect_model(path)
            self.assertTrue(info["valid"])
            self.assertEqual(info["arch"], "llama")
            self.assertEqual(info["n_layer"], 32)
            self.assertEqual(info["n_head_kv"], 8)
            self.assertEqual(info["key_len"], 128)
            self.assertFalse(info["is_projector"])

    def test_detects_projector(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "p.gguf"
            write_gguf(path, [("general.architecture", "clip"), ("clip.projector_type", "mlp")])
            info = gguf.inspect_model(path)
            self.assertTrue(info["is_projector"])
            self.assertEqual(info["projector_type"], "mlp")

    def test_rejects_non_gguf(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "bad.gguf"
            path.write_bytes(b"not a model at all")
            info = gguf.inspect_model(path)
            self.assertFalse(info["valid"])


class ArchSupportTests(unittest.TestCase):
    def test_detects_exact_and_tail_merged_names(self):
        with tempfile.TemporaryDirectory() as tmp:
            lib = Path(tmp) / "libllama.so"
            lib.write_bytes(b"\x00\x01llama\x00rwkv6qwen2\x00gemma3\x00\x02")
            archs._cache.update(path=None, stamp=None, known={})
            with mock.patch.object(archs, "_library_path", return_value=lib):
                self.assertTrue(archs.supports_architecture("llama"))
                self.assertTrue(archs.supports_architecture("qwen2"))
                self.assertTrue(archs.supports_architecture("gemma3"))
                self.assertFalse(archs.supports_architecture("mamba9"))
                self.assertTrue(archs.supports_architecture("clip"))
                self.assertIsNone(archs.supports_architecture(""))
            archs._cache.update(path=None, stamp=None, known={})


class StoreTests(unittest.TestCase):
    def files(self):
        def f(name, gb, proj=False):
            return {"filename": name, "size_bytes": int(gb * GIB), "quant": store.quant_of(name), "is_projector": proj, "split": False}
        return [f("m-Q8_0.gguf", 8.5), f("m-Q6_K.gguf", 6.6), f("m-Q4_K_M.gguf", 4.9), f("m-Q3_K_M.gguf", 3.9),
                f("m-Q2_K.gguf", 3.0), f("mmproj-f16.gguf", 0.9, True)]

    def test_fast_pick_takes_best_quality_that_fits_gpu(self):
        picked = store.pick_file(self.files(), make_hw(vram_gb=12), "fast")
        self.assertEqual(picked["quant"], "Q6_K")
        picked = store.pick_file(self.files(), make_hw(vram_gb=8), "fast")
        self.assertEqual(picked["quant"], "Q4_K_M")

    def test_small_gpu_prefers_smaller_quant(self):
        picked = store.pick_file(self.files(), make_hw(vram_gb=6), "fast")
        self.assertIn(picked["quant"], ("Q4_K_M", "Q3_K_M"))

    def test_stretch_pick_defaults_to_q4(self):
        self.assertEqual(store.pick_file(self.files(), make_hw(vram_gb=8), "stretch")["quant"], "Q4_K_M")

    def test_never_picks_projector_as_model(self):
        picked = store.pick_file(self.files(), make_hw(vram_gb=24), "fast")
        self.assertFalse(picked["is_projector"])
        self.assertEqual(store.pick_projector(self.files())["filename"], "mmproj-f16.gguf")

    def test_repo_id_parsing(self):
        self.assertEqual(store.parse_repo_id("https://huggingface.co/a/b/tree/main"), "a/b")
        self.assertEqual(store.parse_repo_id("a/b"), "a/b")

    def test_generic_file_names_get_repo_prefix(self):
        self.assertEqual(store.local_name("x/Great-Model-GGUF", "Great-Model-Q4_K_M.gguf"), "Great-Model-Q4_K_M.gguf")
        self.assertTrue(store.local_name("x/Great-Model-GGUF", "model-q4.gguf").startswith("Great-Model-"))


class UncensoredFilterTests(unittest.TestCase):
    def test_matches_by_tag_or_repo_keyword_only(self):
        self.assertTrue(store.is_uncensored({"repo_id": "someone/Model-Abliterated-GGUF", "tags": []}))
        self.assertTrue(store.is_uncensored({"repo_id": "someone/model-gguf", "tags": ["gguf", "uncensored"]}))
        self.assertFalse(store.is_uncensored({"repo_id": "someone/model-gguf", "tags": ["gguf", "chat"]}))

    def test_search_filters_pool_and_queries_tags(self):
        calls = []

        def fake_list(filters, search="", pipeline="", limit=100):
            calls.append((tuple(filters), search))
            return [
                {"repo_id": "a/plain-GGUF", "tags": ["gguf"], "arch": "llama", "downloads": 50, "params_b": 7.0},
                {"repo_id": "b/x-abliterated-GGUF", "tags": ["gguf"], "arch": "llama", "downloads": 10, "params_b": 7.0},
                {"repo_id": "c/y-GGUF", "tags": ["gguf", "uncensored"], "arch": "llama", "downloads": 30, "params_b": 7.0},
            ]

        with mock.patch.object(store, "_list_repos", side_effect=fake_list):
            res = store.search("y", "chat", lambda arch: True, uncensored=True)
        self.assertEqual([r["repo_id"] for r in res], ["c/y-GGUF", "b/x-abliterated-GGUF"])
        self.assertTrue(all(r["uncensored"] for r in res))
        self.assertIn((("gguf", "uncensored"), "y"), calls)
        self.assertIn((("gguf", "abliterated"), "y"), calls)

    def test_plain_search_does_not_filter(self):
        with mock.patch.object(store, "_list_repos", return_value=[{"repo_id": "a/m", "tags": [], "arch": "llama"}]) as lr:
            res = store.search("m", "chat", lambda arch: True)
        self.assertEqual(len(res), 1)
        self.assertFalse(res[0]["uncensored"])
        lr.assert_called_once()


class PairingTests(unittest.TestCase):
    def test_payload_format(self):
        self.assertEqual(pairing.pair_url("192.168.1.10", 8095), "http://192.168.1.10:8095/v1")
        self.assertEqual(pairing.pair_payload("192.168.1.10", 8095), "silksocial://pair?url=http://192.168.1.10:8095/v1")
        self.assertEqual(pairing.APP_ID, "silksocial-hub")

    def test_payload_is_parseable_as_uri(self):
        from urllib.parse import parse_qs, urlsplit

        parts = urlsplit(pairing.pair_payload("10.0.0.7", 8100))
        self.assertEqual(parts.scheme, "silksocial")
        self.assertEqual(parts.netloc, "pair")
        self.assertEqual(parse_qs(parts.query)["url"], ["http://10.0.0.7:8100/v1"])

    def test_recommended_batch_depends_on_placement_and_context(self):
        mgr = engine_mod.Engine()
        self.assertEqual(mgr.recommended_batch(), 0)
        mgr.llama = object()
        mgr.plan = {"n_ctx": 16384, "offload": "full"}
        self.assertEqual(mgr.recommended_batch(), 6)
        mgr.plan = {"n_ctx": 16384, "offload": "none"}
        self.assertEqual(mgr.recommended_batch(), 2)
        mgr.plan = {"n_ctx": 2048, "offload": "full"}
        self.assertEqual(mgr.recommended_batch(), 1)


class ProfileTests(unittest.TestCase):
    def test_tiers(self):
        self.assertEqual(build_profile(make_hw(vram_gb=24))["tier"], "ultra")
        self.assertEqual(build_profile(make_hw(vram_gb=12))["tier"], "high")
        self.assertEqual(build_profile(make_hw(vram_gb=8))["tier"], "mid")
        self.assertEqual(build_profile(make_hw(vram_gb=0))["tier"], "cpu")


class JsonEndAndRoleLeakTests(unittest.TestCase):
    def test_vision_handler_uses_model_template_before_vicuna_fallback(self):
        gemma4 = engine_mod.vision_handler_candidates({"arch": "gemma4", "name": ""}, {"projector_type": "gemma4v"}, "Gemma-4-E4B-Q4_K_M.gguf")
        self.assertEqual(gemma4[:2], ["Gemma4ChatHandler", "MTMDChatHandler"])
        self.assertEqual(gemma4[-1], "Llava15ChatHandler")
        unknown = engine_mod.vision_handler_candidates({"arch": "mistral3", "name": ""}, {"projector_type": "pixtral"}, "x.gguf")
        self.assertLess(unknown.index("MTMDChatHandler"), unknown.index("Llava15ChatHandler"))
    def test_gpu_fallbacks_keep_layers_on_gpu_before_cpu(self):
        plan = {
            "n_ctx": 16384, "n_gpu_layers": -1, "layers_gpu": 42, "n_layer": 42, "offload": "full",
            "flash_attn": True, "type_k": 8, "type_v": 8, "kv_type": "q8_0", "n_threads": 8,
        }
        attempts = engine_mod.Engine()._attempts(plan)
        offloads = [a[1] for a in attempts]
        # Context shrinks first while every layer stays on the GPU.
        self.assertEqual(attempts[1][0]["n_gpu_layers"], -1)
        self.assertLess(attempts[1][0]["n_ctx"], 16384)
        # The processor is only the final fallback.
        self.assertEqual(offloads[-1], "none")
        self.assertEqual(offloads.count("none"), 1)
        self.assertGreaterEqual(len([o for o in offloads if o != "none"]), 5)

    def test_detects_end_of_object_across_chunks_ignoring_braces_in_strings(self):
        d = sanitize.JsonEndDetector()
        self.assertEqual(d.feed('{"t":"a } { b'), -1)
        self.assertEqual(d.feed('\\" }"'), -1)
        end = d.feed(', "x":[1,{"y":2}]}\nUSER: hi')
        self.assertTrue(d.done)
        self.assertEqual(', "x":[1,{"y":2}]}\nUSER: hi'[:end], ', "x":[1,{"y":2}]}')

    def test_text_before_json_is_ignored(self):
        d = sanitize.JsonEndDetector()
        text = 'вот ответ: {"a":1} и ещё'
        end = d.feed(text)
        self.assertEqual(text[:end], 'вот ответ: {"a":1}')

    def test_cut_role_leak(self):
        self.assertEqual(sanitize.cut_role_leak("ну латте\nUSER: kot: а ты?"), "ну латте")
        self.assertEqual(sanitize.cut_role_leak('{"a":1}USER: ASSISTANT: ещё'), '{"a":1}')
        self.assertEqual(sanitize.cut_role_leak("ок\nHuman (@kot): привет"), "ок")
        self.assertEqual(sanitize.cut_role_leak("user: это ник в тексте"), "user: это ник в тексте")
        self.assertEqual(sanitize.cut_role_leak("обычный текст"), "обычный текст")


class SanitizeTests(unittest.TestCase):
    @staticmethod
    def stream(chunks):
        s = sanitize.StreamSanitizer()
        out_c, out_r = [], []
        for ch in chunks:
            c, r = s.feed(ch)
            out_c.append(c)
            out_r.append(r)
        tc, tr = s.finish()
        out_c.append(tc)
        out_r.append(tr)
        return "".join(out_c), "".join(out_r)

    def test_extracts_gemma_channel_thought_and_turn_tokens(self):
        raw = "<|turn>model\n<|channel>thought\nPlan the post.\n<channel|>Morning run done. 5 km.<turn|>"
        content, reasoning = sanitize.extract_reasoning_and_content(raw)
        self.assertEqual(content, "Morning run done. 5 km.")
        self.assertEqual(reasoning, "Plan the post.")

    def test_extracts_think_tags(self):
        content, reasoning = sanitize.extract_reasoning_and_content("<think>Pick a topic</think>\nNew blog post is up.")
        self.assertEqual(content, "New blog post is up.")
        self.assertEqual(reasoning, "Pick a topic")

    def test_unclosed_think_goes_to_reasoning(self):
        content, reasoning = sanitize.extract_reasoning_and_content("Visible.<think>still thinking when max_tokens hit")
        self.assertEqual(content, "Visible.")
        self.assertEqual(reasoning, "still thinking when max_tokens hit")

    def test_plain_text_and_markup_are_untouched(self):
        raw = 'Tags: <b>bold</b> [link] {"a": [1, 2]} a < b > c'
        content, reasoning = sanitize.extract_reasoning_and_content(raw)
        self.assertEqual(content, raw)
        self.assertEqual(reasoning, "")
        self.assertEqual(self.stream([raw[:7], raw[7:20], raw[20:]]), (raw, ""))

    def test_json_output_survives_streaming(self):
        raw = '[{"author": "bot_1", "text": "hello [world]"}, {"author": "bot_2", "text": "<3"}]'
        chunks = [raw[i:i + 3] for i in range(0, len(raw), 3)]
        content, reasoning = self.stream(chunks)
        self.assertEqual(content, raw)
        self.assertEqual(reasoning, "")

    def test_stream_sanitizer_buffers_split_control_tokens(self):
        chunks = [
            "<|tu", "rn>m", "odel\n",
            "<|chan", "nel>thought\n", "Internal ", "plan", "<chan", "nel|>",
            "Final ", "answer.",
            "<|im_end|>",
        ]
        content, reasoning = self.stream(chunks)
        self.assertEqual(content, "Final answer.")
        self.assertEqual(reasoning.strip(), "Internal plan")

    def test_stream_think_split_across_chunks(self):
        content, reasoning = self.stream(["<th", "ink>", "idea one", "</thi", "nk>\n", "Posted."])
        self.assertEqual(content, "Posted.")
        self.assertEqual(reasoning, "idea one")

    def test_stream_unclosed_reasoning_is_flushed_as_reasoning(self):
        content, reasoning = self.stream(["<think>", "partial thought"])
        self.assertEqual(content, "")
        self.assertEqual(reasoning, "partial thought")

    def test_no_roleplay_specific_cutoff(self):
        raw = "Line one\n[Note: keep this]\n>user mentioned it\nUser: hi"
        content, _ = sanitize.extract_reasoning_and_content(raw)
        self.assertEqual(content, raw)
        self.assertEqual(self.stream([raw[:10], raw[10:]])[0], raw)


class HardwareAndEngineWarningTests(unittest.TestCase):
    def test_parse_mib_handles_units_and_invalid_values(self):
        self.assertEqual(hardware._parse_mib("8192 MiB"), 8192 * 1024 * 1024)
        self.assertEqual(hardware._parse_mib("12288"), 12288 * 1024 * 1024)
        self.assertEqual(hardware._parse_mib(""), 0)
        self.assertEqual(hardware._parse_mib("N/A"), 0)

    def test_detect_windows_wmi_nvidia_parses_card_and_driver(self):
        payload = '[{"Name":"Intel(R) UHD Graphics","AdapterRAM":1073741824,"DriverVersion":"31.0"},' \
                  '{"Name":"NVIDIA GeForce RTX 3070","AdapterRAM":4293918720,"DriverVersion":"32.0.15.6070"}]'
        with mock.patch.object(hardware.os, "name", "nt"), \
             mock.patch.object(hardware.subprocess, "check_output", return_value=payload):
            gpu = hardware._detect_windows_wmi_nvidia()
        self.assertIsNotNone(gpu)
        self.assertEqual(gpu["name"], "NVIDIA GeForce RTX 3070")
        self.assertEqual(gpu["vram_total"], 8 * GIB)
        self.assertEqual(gpu["driver"], "32.0.15.6070")

        # AdapterRAM is capped at 4 GiB, so VRAM is estimated from the card name.
        self.assertEqual(hardware._estimate_wmi_nvidia_vram("NVIDIA GeForce RTX 3060 Ti", 4293918720), 8 * GIB)
        self.assertEqual(hardware._estimate_wmi_nvidia_vram("NVIDIA GeForce RTX 5060 Ti 16GB", 4293918720), 16 * GIB)
        self.assertEqual(hardware._estimate_wmi_nvidia_vram("NVIDIA GeForce RTX 3060", 4293918720), 12 * GIB)
        self.assertEqual(hardware._estimate_wmi_nvidia_vram("NVIDIA GeForce RTX 3080", 4293918720), 10 * GIB)
        self.assertEqual(hardware._estimate_wmi_nvidia_vram("NVIDIA GeForce RTX 3080 Laptop GPU", 4293918720), 8 * GIB)
        self.assertEqual(hardware._estimate_wmi_nvidia_vram("NVIDIA GeForce RTX 3080 Ti", 4293918720), 12 * GIB)
        self.assertEqual(hardware._estimate_wmi_nvidia_vram("NVIDIA GeForce GTX 1080 Ti", 4293918720), 11 * GIB)
        self.assertEqual(hardware._estimate_wmi_nvidia_vram("NVIDIA GeForce GTX 1060 3GB", 3221225472), 3 * GIB)

        # When the 64-bit registry QwMemorySize is present it wins over the name estimate.
        payload_16gb = (
            '[{"Name":"NVIDIA GeForce RTX 5060 Ti","AdapterRAM":4293918720,'
            f'"DriverVersion":"32.0.15.6094","QwMemorySize":{16 * GIB}}}]'
        )
        with mock.patch.object(hardware.os, "name", "nt"), \
             mock.patch.object(hardware.subprocess, "check_output", return_value=payload_16gb):
            gpu_16 = hardware._detect_windows_wmi_nvidia()
        self.assertIsNotNone(gpu_16)
        self.assertEqual(gpu_16["vram_total"], 16 * GIB)

    def test_build_plan_emits_engine_cpu_only_warning_when_cuda_present_without_offload(self):
        mgr = engine_mod.Engine()
        with mock.patch.object(engine_mod, "inspect_model", return_value=llama_info(4.9)), \
             mock.patch.object(engine_mod, "analyze_hardware", return_value=make_hw(vram_gb=12, kind="cuda")), \
             mock.patch.object(engine_mod, "engine_info", return_value={"available": True, "gpu_offload": False}):
            plan = mgr.build_plan("dummy.gguf", None, {})
        self.assertEqual(plan["offload"], "none")
        self.assertEqual(plan["n_gpu_layers"], 0)
        self.assertIn("engine_cpu_only", plan.get("warnings", []))

        # Retry on a genuinely CPU-only machine must NOT append a false cpu_only_with_gpu warning
        cpu_plan = {
            "n_ctx": 8192,
            "n_gpu_layers": 0,
            "layers_gpu": 0,
            "n_layer": 32,
            "offload": "none",
            "flash_attn": False,
            "kv_type": "f16",
            "type_k": 1,
            "type_v": 1,
            "n_threads": 8,
            "profile": "cpu",
            "warnings": [],
        }
        calls = []

        def fake_llama(**kwargs):
            calls.append(kwargs)
            if len(calls) == 1:
                raise RuntimeError("context allocation failed")
            return object()

        with mock.patch.object(engine_mod, "Llama", side_effect=fake_llama):
            inst, used, err = mgr._instantiate("dummy.gguf", cpu_plan, None)
        self.assertIsNotNone(inst)
        self.assertEqual(err, "")
        self.assertNotIn("cpu_only_with_gpu", used["warnings"])
        self.assertIn("fallback_settings", used["warnings"])


class NetworkTests(unittest.TestCase):
    def test_russian_windows_wifi_beats_virtualbox_and_wsl(self):
        import socket
        from types import SimpleNamespace

        fake_addrs = {
            "Ethernet 2": [SimpleNamespace(family=socket.AF_INET, address="192.168.56.1")],
            "vEthernet (WSL)": [SimpleNamespace(family=socket.AF_INET, address="172.24.0.1")],
            "Беспроводная сеть": [SimpleNamespace(family=socket.AF_INET, address="192.168.1.42")],
        }
        fake_stats = {k: SimpleNamespace(isup=True) for k in fake_addrs}
        with mock.patch.object(network.psutil, "net_if_addrs", return_value=fake_addrs), \
             mock.patch.object(network.psutil, "net_if_stats", return_value=fake_stats), \
             mock.patch.object(network, "_default_route_ip", return_value="192.168.1.42"):
            adapters = network.local_adapters()
        self.assertEqual(len(adapters), 3)
        self.assertEqual(adapters[0]["ip"], "192.168.1.42")
        self.assertEqual(adapters[0]["kind"], "wifi")
        self.assertTrue(adapters[0]["is_primary"])
        by_ip = {a["ip"]: a for a in adapters}
        self.assertEqual(by_ip["192.168.56.1"]["kind"], "virtual")
        self.assertFalse(by_ip["192.168.56.1"]["is_primary"])
        self.assertEqual(by_ip["172.24.0.1"]["kind"], "virtual")


if __name__ == "__main__":
    unittest.main()
