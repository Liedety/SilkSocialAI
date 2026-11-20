"""End-to-end QR check: web/qrcode.min.js renders the pairing payload and a real decoder reads it back.

Needs `node` and the `zxingcpp` + `numpy` Python packages; skipped when they are not available.
"""

import shutil
import subprocess
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from hub.pairing import pair_payload  # noqa: E402

try:
    import numpy as np  # noqa: E402
    import zxingcpp  # noqa: E402
except Exception:  # pragma: no cover - optional dependency
    np = None
    zxingcpp = None


def render_matrix(text: str):
    out = subprocess.run(
        ["node", str(ROOT / "tests" / "qr_matrix.js"), text],
        capture_output=True,
        text=True,
        timeout=30,
        check=True,
    ).stdout
    return [[c == "1" for c in line] for line in out.split() if line]


def to_image(matrix, scale: int = 8, quiet: int = 4):
    size = len(matrix)
    img = np.full(((size + 2 * quiet) * scale, (size + 2 * quiet) * scale), 255, dtype=np.uint8)
    for y, row in enumerate(matrix):
        for x, dark in enumerate(row):
            if dark:
                y0, x0 = (y + quiet) * scale, (x + quiet) * scale
                img[y0:y0 + scale, x0:x0 + scale] = 0
    return img


@unittest.skipUnless(shutil.which("node") and zxingcpp is not None, "node and zxingcpp are required")
class QrRenderTests(unittest.TestCase):
    def test_dashboard_qr_decodes_to_pairing_payload(self):
        for ip, port in (("192.168.1.23", 8095), ("10.0.0.5", 8101), ("172.16.254.254", 65535)):
            payload = pair_payload(ip, port)
            matrix = render_matrix(payload)
            self.assertGreaterEqual(len(matrix), 21)
            self.assertTrue(all(len(r) == len(matrix) for r in matrix))
            results = zxingcpp.read_barcodes(to_image(matrix))
            self.assertEqual([r.text for r in results], [payload])
            self.assertEqual(payload, f"silksocial://pair?url=http://{ip}:{port}/v1")


if __name__ == "__main__":
    unittest.main()
