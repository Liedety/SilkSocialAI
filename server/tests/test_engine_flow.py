import sys
import time
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import bootstrap  # noqa: E402

GPU = {"name": "RTX 4070", "compute_cap": "8.9", "driver": "581.15"}
CRASH = "illegal instruction (0xC000001D): this build needs a processor feature this CPU does not have"


def cand(version, cuda):
    return {"url": f"https://example.invalid/{version}-{cuda}.whl", "version": version, "cuda": cuda, "sort": ()}


class EngineFlowTests(unittest.TestCase):
    def run_flow(self, state, probes, selftests, candidates, cpu_ok=True):
        """probes: list of probe dicts returned in order; selftests: list of (ok, reason) in call order."""
        probe_seq = list(probes)
        test_seq = list(selftests)
        calls = {"install": [], "cpu": 0, "tests": []}

        def fake_probe():
            return probe_seq.pop(0) if len(probe_seq) > 1 else probe_seq[0]

        def fake_test(use_gpu):
            calls["tests"].append(use_gpu)
            return test_seq.pop(0) if len(test_seq) > 1 else test_seq[0]

        def fake_install(c):
            calls["install"].append(c["version"] + "-" + c["cuda"])
            return True

        def fake_cpu():
            calls["cpu"] += 1
            return cpu_ok

        with mock.patch.object(bootstrap, "nvidia_info", return_value=GPU), \
             mock.patch.object(bootstrap, "probe_engine", side_effect=fake_probe), \
             mock.patch.object(bootstrap, "engine_selftest", side_effect=fake_test), \
             mock.patch.object(bootstrap, "windows_cuda_candidates", return_value=candidates), \
             mock.patch.object(bootstrap, "install_windows_candidate", side_effect=fake_install), \
             mock.patch.object(bootstrap, "install_cpu_engine", side_effect=fake_cpu), \
             mock.patch.object(bootstrap.platform, "system", return_value="Windows"), \
             mock.patch.object(bootstrap, "say", lambda *a, **k: None):
            result = bootstrap.ensure_engine(state, repair=False)
        return result, calls, state

    def test_crashing_engine_is_replaced_by_working_candidate(self):
        # The installed engine (0.3.16) is checked first; it crashes, then the candidates are tried.
        state = {}
        probes = [
            {"ok": True, "version": "0.3.16", "gpu": True},   # installed engine
            {"ok": True, "version": "0.3.16", "gpu": True},   # after installing candidate 1
            {"ok": True, "version": "0.3.20", "gpu": True},   # after installing candidate 2
        ]
        result, calls, state = self.run_flow(
            state,
            probes=probes,
            selftests=[(False, CRASH), (False, CRASH), (True, "ok")],
            candidates=[cand("0.3.16", "12.1"), cand("0.3.20", "13.0")],
        )
        self.assertTrue(result["ok"])
        self.assertEqual(result["version"], "0.3.20")
        self.assertEqual(calls["install"], ["0.3.16-12.1", "0.3.20-13.0"])
        self.assertEqual(calls["cpu"], 0)
        self.assertTrue(state["engine_verified"]["source"].startswith("cuda-13.0"))
        self.assertTrue(state["engine_verified"]["gpu_mode"])

    def test_falls_back_to_cpu_when_all_gpu_builds_fail(self):
        crash_probe = {"ok": True, "version": "0.3.16", "gpu": True}
        cpu_probe = {"ok": True, "version": "0.3.36", "gpu": False}
        probes = [crash_probe, crash_probe, cpu_probe]
        result, calls, state = self.run_flow(
            {},
            probes=probes,
            selftests=[(False, CRASH), (False, CRASH), (True, "ok")],
            candidates=[cand("0.3.16", "12.1")],
        )
        self.assertTrue(result["ok"])
        self.assertEqual(calls["cpu"], 1)
        self.assertEqual(state["engine_verified"]["source"], "cpu")
        self.assertFalse(state["engine_verified"]["gpu_mode"])

    def test_cpu_engine_is_not_accepted_when_gpu_exists(self):
        cpu_probe = {"ok": True, "version": "0.3.36", "gpu": False}
        ok_probe = {"ok": True, "version": "0.3.20", "gpu": True}
        state = {"engine_verified": {"version": "0.3.36", "gpu": "RTX 4070", "gpu_mode": False, "source": "cpu"}}
        result, calls, state = self.run_flow(
            state,
            probes=[cpu_probe, ok_probe],
            selftests=[(True, "ok")],
            candidates=[cand("0.3.20", "13.0")],
        )
        self.assertEqual(calls["install"], ["0.3.20-13.0"])
        self.assertTrue(result["ok"])
        self.assertTrue(result["gpu"])

    def test_failed_gpu_attempt_is_not_repeated_on_normal_start(self):
        cpu_probe = {"ok": True, "version": "0.3.36", "gpu": False}
        state = {
            "engine_verified": {"version": "0.3.36", "gpu": "RTX 4070", "gpu_mode": False, "source": "cpu"},
            "gpu_engine_attempt": {"fingerprint": "RTX 4070|581.15", "result": "failed", "schema": bootstrap.GPU_ATTEMPT_SCHEMA, "at": time.time()},
        }
        result, calls, _ = self.run_flow(state, probes=[cpu_probe], selftests=[(True, "ok")], candidates=[cand("0.3.20", "13.0")])
        self.assertEqual(calls["install"], [])
        self.assertTrue(result["ok"])
        self.assertFalse(result["gpu"])

    def test_old_failed_gpu_attempt_is_retried_automatically(self):
        # A failure from long ago must not pin the server to the CPU forever.
        cpu_probe = {"ok": True, "version": "0.3.36", "gpu": False}
        ok_probe = {"ok": True, "version": "0.3.37", "gpu": True}
        state = {
            "engine_verified": {"version": "0.3.36", "gpu": "RTX 4070", "gpu_mode": False, "source": "cpu"},
            "gpu_engine_attempt": {
                "fingerprint": "RTX 4070|581.15", "result": "failed", "schema": bootstrap.GPU_ATTEMPT_SCHEMA,
                "at": time.time() - (bootstrap.GPU_RETRY_HOURS + 1) * 3600,
            },
        }
        result, calls, state = self.run_flow(state, probes=[cpu_probe, ok_probe], selftests=[(True, "ok")], candidates=[cand("0.3.37", "12.4")])
        self.assertEqual(calls["install"], ["0.3.37-12.4"])
        self.assertTrue(result["gpu"])
        self.assertEqual(state["gpu_engine_attempt"]["result"], "ok")

    def test_gpu_candidate_without_offload_is_rejected(self):
        # A wheel that imports but reports no GPU offload must not be accepted as the GPU engine.
        cpu_probe = {"ok": True, "version": "0.3.36", "gpu": False}
        no_gpu = {"ok": True, "version": "0.3.37", "gpu": False}
        good = {"ok": True, "version": "0.3.20", "gpu": True}
        result, calls, state = self.run_flow(
            {}, probes=[cpu_probe, no_gpu, good], selftests=[(True, "ok")],
            candidates=[cand("0.3.37", "12.4"), cand("0.3.20", "13.0")],
        )
        self.assertEqual(calls["install"], ["0.3.37-12.4", "0.3.20-13.0"])
        self.assertTrue(result["gpu"])
        self.assertEqual(calls["tests"], [True])

    def test_driver_update_retries_gpu_engines(self):
        cpu_probe = {"ok": True, "version": "0.3.36", "gpu": False}
        ok_probe = {"ok": True, "version": "0.3.20", "gpu": True}
        state = {
            "engine_verified": {"version": "0.3.36", "gpu": "RTX 4070", "gpu_mode": False, "source": "cpu"},
            "gpu_engine_attempt": {"fingerprint": "RTX 4070|560.70", "result": "failed", "schema": bootstrap.GPU_ATTEMPT_SCHEMA},
        }
        result, calls, _ = self.run_flow(state, probes=[cpu_probe, ok_probe], selftests=[(True, "ok")], candidates=[cand("0.3.20", "13.0")])
        self.assertEqual(calls["install"], ["0.3.20-13.0"])

    def test_old_gave_up_note_from_previous_candidate_list_is_ignored(self):
        cpu_probe = {"ok": True, "version": "0.3.36", "gpu": False}
        ok_probe = {"ok": True, "version": "0.3.36", "gpu": True}
        state = {
            "engine_verified": {"version": "0.3.36", "gpu": "RTX 4070", "gpu_mode": False, "source": "cpu"},
            "gpu_engine_attempt": {"fingerprint": "RTX 4070|560.94", "result": "failed", "schema": 1},
        }
        result, calls, _ = self.run_flow(state, probes=[cpu_probe, ok_probe], selftests=[(True, "ok")], candidates=[cand("0.3.36", "12.4")])
        self.assertEqual(calls["install"], ["0.3.36-12.4"])

    def test_verified_engine_is_not_retested(self):
        probe = {"ok": True, "version": "0.3.20", "gpu": True}
        state = {"engine_verified": {"version": "0.3.20", "gpu": "RTX 4070", "gpu_mode": True, "source": "x"}}
        result, calls, _ = self.run_flow(state, probes=[probe], selftests=[(True, "ok")], candidates=[])
        self.assertEqual(calls["tests"], [])
        self.assertEqual(calls["install"], [])
        self.assertTrue(result["ok"])

    def test_engine_change_triggers_new_check(self):
        probe = {"ok": True, "version": "0.3.20", "gpu": True}
        state = {"engine_verified": {"version": "0.3.16", "gpu": "RTX 4070", "gpu_mode": True, "source": "x"}}
        result, calls, _ = self.run_flow(state, probes=[probe], selftests=[(True, "ok")], candidates=[])
        self.assertEqual(calls["tests"], [True])

    def test_unusable_cpu_engine_reports_failure(self):
        crash_probe = {"ok": False, "error": "illegal instruction (0xC000001D)", "code": -1073741795}
        result, calls, state = self.run_flow(
            {},
            probes=[crash_probe],
            selftests=[(False, CRASH)],
            candidates=[],
        )
        self.assertFalse(result["ok"])
        self.assertNotIn("engine_verified", state)

    def test_windows_vulkan_tried_first_and_avoids_cuda_illegal_instruction(self):
        cpu_probe = {"ok": True, "version": "0.3.36", "gpu": False}
        vulkan_probe = {"ok": True, "version": "0.3.37", "gpu": True}
        vulkan_cand = {"url": "https://example.invalid/v0.3.37-vulkan/llama_cpp_python-0.3.37-py3-none-win_amd64.whl",
                       "version": "0.3.37", "cuda": "vulkan", "backend": "vulkan", "official": True, "sort": ()}
        installed = []
        probes = [cpu_probe, vulkan_probe]
        with mock.patch.object(bootstrap, "nvidia_info", return_value=GPU), \
             mock.patch.object(bootstrap, "has_vulkan_windows", return_value=True), \
             mock.patch.object(bootstrap, "official_vulkan_candidate", return_value=vulkan_cand), \
             mock.patch.object(bootstrap, "windows_cuda_candidates", return_value=[cand("0.3.37", "12.4")]), \
             mock.patch.object(bootstrap, "install_windows_candidate", side_effect=lambda c: (installed.append(c["cuda"]), True)[1]), \
             mock.patch.object(bootstrap, "probe_engine", side_effect=lambda: probes.pop(0) if len(probes) > 1 else probes[0]), \
             mock.patch.object(bootstrap, "engine_selftest", return_value=(True, "ok")), \
             mock.patch.object(bootstrap.platform, "system", return_value="Windows"), \
             mock.patch.object(bootstrap, "say", lambda *a, **k: None):
            state = {}
            result = bootstrap.ensure_engine(state, repair=False)
        self.assertEqual(installed, ["vulkan"])
        self.assertTrue(result["gpu"])
        self.assertEqual(state["engine_verified"]["source"], "vulkan-0.3.37")

    def test_download_wheel_isolates_same_filename_across_backends(self):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            orig_dir = bootstrap.WHEEL_DIR
            bootstrap.WHEEL_DIR = Path(tmp)
            try:
                u1 = "https://github.com/abetlen/llama-cpp-python/releases/download/v0.3.37-cu124/llama_cpp_python-0.3.37-py3-none-win_amd64.whl"
                u2 = "https://github.com/abetlen/llama-cpp-python/releases/download/v0.3.37-vulkan/llama_cpp_python-0.3.37-py3-none-win_amd64.whl"
                class FakeResp:
                    status = 200
                    headers = {"Content-Length": "4"}
                    def __init__(self, data): self._data = data; self._pos = 0
                    def read(self, n=-1):
                        if self._pos >= len(self._data): return b""
                        chunk = self._data[self._pos:] if n < 0 else self._data[self._pos:self._pos + n]
                        self._pos += len(chunk); return chunk
                    def __enter__(self): return self
                    def __exit__(self, *a): pass
                with mock.patch.object(bootstrap.urllib.request, "urlopen", side_effect=lambda req, timeout=60: FakeResp(b"CUDA" if "cu124" in req.full_url else b"VULK")):
                    p1 = bootstrap.download_wheel(u1)
                    p2 = bootstrap.download_wheel(u2)
                self.assertNotEqual(p1, p2)
                self.assertEqual(p1.read_bytes(), b"CUDA")
                self.assertEqual(p2.read_bytes(), b"VULK")
            finally:
                bootstrap.WHEEL_DIR = orig_dir


if __name__ == "__main__":
    unittest.main()
