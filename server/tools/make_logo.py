#!/usr/bin/env python3
"""Generate web/logo.png and web/logo.svg: a white mark on black, monochrome, no dependencies.

The mark is a ring with a solid center dot (a node in a network). Run from the server folder:
    python3 tools/make_logo.py
"""

import struct
import zlib
from pathlib import Path

WEB = Path(__file__).resolve().parent.parent / "web"
SIZE = 128
SS = 4  # supersampling factor for anti-aliased edges

RING_R = 0.36
RING_W = 0.085
DOT_R = 0.12


def coverage(x: float, y: float) -> float:
    dx, dy = x - 0.5, y - 0.5
    d = (dx * dx + dy * dy) ** 0.5
    if d <= DOT_R:
        return 1.0
    if RING_R - RING_W / 2 <= d <= RING_R + RING_W / 2:
        return 1.0
    return 0.0


def render_png(path: Path, size: int) -> None:
    rows = []
    n = size * SS
    for py in range(size):
        row = bytearray([0])  # filter type 0
        for px in range(size):
            acc = 0.0
            for sy in range(SS):
                for sx in range(SS):
                    acc += coverage((px * SS + sx + 0.5) / n, (py * SS + sy + 0.5) / n)
            v = int(round(255 * acc / (SS * SS)))
            row += bytes((v, v, v))
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(raw, 9))
    png += chunk(b"IEND", b"")
    path.write_bytes(png)


def render_svg(path: Path) -> None:
    s = 100
    svg = (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {s} {s}" width="{s}" height="{s}">'
        f'<rect width="{s}" height="{s}" fill="#000"/>'
        f'<circle cx="50" cy="50" r="{RING_R * s:.1f}" fill="none" stroke="#fff" stroke-width="{RING_W * s:.1f}"/>'
        f'<circle cx="50" cy="50" r="{DOT_R * s:.1f}" fill="#fff"/>'
        "</svg>\n"
    )
    path.write_text(svg, encoding="utf-8")


if __name__ == "__main__":
    WEB.mkdir(parents=True, exist_ok=True)
    render_png(WEB / "logo.png", SIZE)
    render_svg(WEB / "logo.svg")
    print(f"Wrote {WEB / 'logo.png'} and {WEB / 'logo.svg'}")
