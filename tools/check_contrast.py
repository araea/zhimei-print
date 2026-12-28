#!/usr/bin/env python3
"""按 WCAG 2.2 相对亮度公式校验纸墨 6.0 两套主题与四套主色的对比度。"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def load(path):
    text = Path(path).read_text(encoding="utf-8")
    return {m.group(1): m.group(2) for m in re.finditer(
        r'<color name="([a-z_]+)">#FF([0-9A-Fa-f]{6})</color>', text)}


def channel(v):
    v /= 255.0
    return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4


def luminance(hex6):
    r, g, b = (int(hex6[i:i + 2], 16) for i in (0, 2, 4))
    return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)


def contrast(a, b):
    la, lb = luminance(a), luminance(b)
    hi, lo = max(la, lb), min(la, lb)
    return (hi + 0.05) / (lo + 0.05)


ROLE_PAIRS = [
    ("on_surface", "surface", 7.0), ("on_surface", "surface_container_low", 7.0),
    ("on_surface_variant", "surface", 4.5), ("on_surface_variant", "surface_container_low", 4.5),
    ("on_surface_variant", "surface_container", 4.5),
    ("on_primary", "primary", 4.5), ("on_primary_container", "primary_container", 4.5),
    ("on_secondary", "secondary", 4.5), ("on_secondary_container", "secondary_container", 4.5),
    ("on_tertiary", "tertiary", 4.5), ("on_tertiary_container", "tertiary_container", 4.5),
    ("on_success", "success", 4.5), ("on_success_container", "success_container", 4.5),
    ("success", "surface", 4.5), ("tertiary", "surface", 4.5), ("secondary", "surface", 4.5),
    ("on_warning_container", "warning_container", 4.5), ("warning", "surface", 4.5),
    ("on_error", "error", 4.5), ("error", "surface", 4.5),
    ("on_error_container", "error_container", 4.5),
    ("gold", "surface", 4.5), ("gold", "surface_container_low", 4.5),
    ("on_gold_container", "gold_container", 4.5),
]

PALETTES = ["primary", "ink", "pine", "sand"]
PALETTE_CONTAINERS = {
    "primary": "primary_container", "ink": "ink_container",
    "pine": "pine_container", "sand": "sand_container",
}
PALETTE_ON_CONTAINERS = {
    "primary": "on_primary_container", "ink": "on_ink_container",
    "pine": "on_pine_container", "sand": "on_sand_container",
}


def main():
    failures = 0
    for name, path in (("浅色", ROOT / "res/values/colors.xml"),
                       ("深色", ROOT / "res/values-night/colors.xml")):
        colors = load(path)
        print(f"== {name} ==")
        for fg, bg, minimum in ROLE_PAIRS:
            ratio = contrast(colors[fg], colors[bg])
            ok = ratio >= minimum
            print(f"  {'OK ' if ok else 'LOW'} {fg} / {bg}: {ratio:.2f} (≥{minimum})")
            failures += 0 if ok else 1
        for p in PALETTES:
            on_primary = contrast(colors["on_primary"], colors[p])
            on_container = contrast(colors[PALETTE_ON_CONTAINERS[p]], colors[PALETTE_CONTAINERS[p]])
            checks = [("on_primary/" + p, on_primary, 4.5),
                      (PALETTE_ON_CONTAINERS[p], on_container, 4.5)]
            for label, ratio, minimum in checks:
                ok = ratio >= minimum
                print(f"  {'OK ' if ok else 'LOW'} [{p}] {label}: {ratio:.2f} (≥{minimum})")
                failures += 0 if ok else 1
    if failures:
        print(f"{failures} contrast checks failed", file=sys.stderr)
        return 1
    print("all contrast checks passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
