#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Fnh Go 启动图标生成器（Pillow + numpy，无外部素材）。

设计沿用原来的品牌 F 轮廓（三块：顶部横条、左竖条、蓝色右条），只升级质感：
  * 深空蓝渐变底 + 柔光（A，默认）：银白渐变 F + 青蓝渐变强调条，投影/发光/玻璃高光；
  * 冰白底备选（B）：石墨渐变 F + 更鲜明的蓝条，保留原来白底的感觉。

生成物（相对仓库根，默认主题 A）：
  android/app/src/main/res/mipmap-{mdpi..xxxhdpi}/ic_launcher.png        传统圆角图标（48dp）
  android/app/src/main/res/mipmap-{mdpi..xxxhdpi}/ic_launcher_round.png  传统圆形图标（48dp）
  android/app/src/main/res/drawable-{mdpi..xxxhdpi}/ic_launcher_background.png  自适应背景层（108dp）
  android/app/src/main/res/drawable-{mdpi..xxxhdpi}/ic_launcher_foreground.png  自适应前景层（108dp）
  docs/app-icon.png                                                     512px 预览

用法：python tools/make-launcher-icons.py [--theme A|B]
依赖：Python 3、Pillow、numpy（本机 DSH 自带 Python 即可）。
"""
from __future__ import annotations

import argparse
import re
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "android" / "app" / "src" / "main" / "res"
PREVIEW = ROOT / "docs" / "app-icon.png"

CANVAS = 108.0
# 原图标（手描 525×604）的轮廓外接框中心；绘制时挪到画布正中。
SRC_CENTER = (53.725, 54.165)
DST_CENTER = (54.0, 54.0)

# 原品牌 F 的三块轮廓（viewBox 108×108，逐点来自原矢量，保证同形）。
_PATH_DATA = [
    "M33.32 24.84 L32.33 25.29 L31.77 25.84 L31.44 26.40 L31.22 27.39 L31.22 39.37 L31.33 40.14 "
    "L31.66 40.92 L32.44 41.69 L33.77 42.14 L65.58 42.14 L66.47 41.92 L75.01 36.71 L75.78 35.93 "
    "L76.01 35.49 L76.23 34.71 L76.23 27.17 L75.78 25.95 L75.12 25.29 L74.12 24.84 Z",
    "M33.77 46.13 L32.44 46.57 L31.66 47.35 L31.33 48.12 L31.22 48.90 L31.22 77.06 L31.44 78.17 "
    "L31.66 78.61 L32.44 79.39 L37.20 81.49 L41.75 82.82 L45.52 83.49 L46.96 83.49 L47.63 83.27 "
    "L48.51 82.49 L48.84 81.94 L49.07 81.05 L49.07 48.68 L48.62 47.35 L47.85 46.57 L46.52 46.13 Z",
    "M54.61 46.13 L53.72 46.35 L53.17 46.68 L52.61 47.24 L52.17 48.24 L52.17 61.32 L52.73 62.54 "
    "L53.39 63.09 L54.17 63.42 L63.48 63.42 L63.92 63.31 L75.23 56.33 L75.90 55.55 L76.23 54.55 "
    "L76.23 48.57 L76.01 47.68 L75.34 46.79 L74.34 46.24 L73.68 46.13 Z",
]
POLYS = [
    [(float(a), float(b)) for a, b in re.findall(r"(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)", d)]
    for d in _PATH_DATA
]
WHITE_PATHS = POLYS[:2]
ACCENT_PATH = POLYS[2:3]
ALL_PATHS = POLYS

THEMES = {
    "A": dict(
        bg_p0=(4, 0), bg_p1=(104, 108),
        bg_stops=[(0.0, "#2638B4"), (0.42, "#182777"), (1.0, "#080D28")],
        glows=[((50, 40), 58, 0.46, 1.7, "#3F63FF"),
               ((79, 69), 36, 0.30, 1.9, "#0FB4F0"),
               ((96, 8), 34, 0.26, 2.0, "#5B7CFF")],
        bar_stops=[(0.0, "#FFFFFF"), (0.5, "#F1F6FF"), (1.0, "#C4D4F8")],
        accent_stops=[(0.0, "#8CF3FF"), (0.38, "#40D4FF"), (0.78, "#239BFF"), (1.0, "#3273FF")],
        shadow_color="#020618", shadow_alpha=0.55, shadow_shift=(0.5, 2.4), shadow_blur=2.4,
        glow_color="#27C5FF", glow_alpha=0.52, glow_blur=4.2,
        sheen=0.14, bevel=0.30,
    ),
    "B": dict(
        bg_p0=(0, 0), bg_p1=(108, 108),
        bg_stops=[(0.0, "#FFFFFF"), (0.5, "#F2F6FF"), (1.0, "#DBE6FF")],
        glows=[((76, 66), 38, 0.22, 1.9, "#47C8FF"),
               ((20, 100), 40, 0.20, 2.0, "#8FA8FF")],
        bar_stops=[(0.0, "#48536B"), (0.5, "#333C52"), (1.0, "#1D2333")],
        accent_stops=[(0.0, "#27D3FF"), (0.45, "#1D9CF5"), (1.0, "#3355F4")],
        shadow_color="#1B2F7A", shadow_alpha=0.20, shadow_shift=(0.5, 2.3), shadow_blur=2.6,
        glow_color="#35C9FF", glow_alpha=0.30, glow_blur=4.1,
        sheen=0.12, bevel=0.35,
    ),
}

# 各密度下的像素尺寸：传统图标 48dp、自适应图层 108dp。
DENSITIES = [("mdpi", 1.0), ("hdpi", 1.5), ("xhdpi", 2.0), ("xxhdpi", 3.0), ("xxxhdpi", 4.0)]
SS = 4  # 多边形超采样倍数


def hx(h: str) -> np.ndarray:
    h = h.lstrip("#")
    return np.array([int(h[i:i + 2], 16) / 255.0 for i in (0, 2, 4)], dtype=np.float32)


def mask_of_polys(polys, size, scale=1.0, shift=(0.0, 0.0)):
    big = size * SS
    img = Image.new("L", (big, big), 0)
    d = ImageDraw.Draw(img)
    k = big / CANVAS
    cx, cy = DST_CENTER
    sx, sy = SRC_CENTER
    for poly in polys:
        pts = [((cx + (x - sx) * scale + shift[0]) * k, (cy + (y - sy) * scale + shift[1]) * k) for x, y in poly]
        d.polygon(pts, fill=255)
    img = img.resize((size, size), Image.Resampling.LANCZOS)
    return np.clip(np.asarray(img, dtype=np.float32) / 255.0, 0.0, 1.0)


def blur(mask, size, radius_units):
    r = radius_units * size / CANVAS
    if r <= 0:
        return mask
    im = Image.fromarray(np.uint8(np.clip(mask, 0, 1) * 255)).filter(ImageFilter.GaussianBlur(r))
    return np.asarray(im, dtype=np.float32) / 255.0


def grid(size):
    ys, xs = np.mgrid[0:size, 0:size].astype(np.float32)
    return (xs + 0.5) / size * CANVAS, (ys + 0.5) / size * CANVAS


def linear_rgb(size, p0, p1, stops):
    ux, uy = grid(size)
    dx, dy = p1[0] - p0[0], p1[1] - p0[1]
    t = ((ux - p0[0]) * dx + (uy - p0[1]) * dy) / (dx * dx + dy * dy)
    t = np.clip(t, 0.0, 1.0)
    pos = np.array([s[0] for s in stops], dtype=np.float32)
    cols = np.stack([hx(s[1]) for s in stops], axis=0)
    out = np.empty((size, size, 3), dtype=np.float32)
    for c in range(3):
        out[..., c] = np.interp(t, pos, cols[:, c])
    return out


def radial_alpha(size, center, radius, peak, power):
    ux, uy = grid(size)
    d = np.sqrt((ux - center[0]) ** 2 + (uy - center[1]) ** 2) / radius
    return (peak * np.clip(1.0 - d, 0.0, 1.0) ** power).astype(np.float32)


class Canvas:
    """预乘 alpha 的 RGBA 画布。"""

    def __init__(self, size):
        self.size = size
        self.p = np.zeros((size, size, 3), dtype=np.float32)
        self.a = np.zeros((size, size), dtype=np.float32)

    def over(self, rgb, alpha):
        if isinstance(rgb, np.ndarray) and rgb.ndim == 1:
            rgb = rgb.reshape(1, 1, 3)
        a = np.full((self.size, self.size), float(alpha), dtype=np.float32) if np.isscalar(alpha) else alpha.astype(np.float32)
        self.p = rgb * a[..., None] + self.p * (1.0 - a[..., None])
        self.a = a + self.a * (1.0 - a)

    def rgba(self):
        a = np.clip(self.a, 0, 1)
        rgb = np.clip(self.p / np.maximum(a[..., None], 1e-6), 0, 1)
        out = np.empty((self.size, self.size, 4), dtype=np.float32)
        out[..., :3] = rgb
        out[..., 3] = a
        return out

    def image(self):
        return Image.fromarray(np.uint8(np.clip(self.rgba(), 0, 1) * 255.0 + 0.5), "RGBA")


def tile_mask(size, shape, radius_units=25.2):
    big = size * SS
    img = Image.new("L", (big, big), 0)
    d = ImageDraw.Draw(img)
    if shape == "circle":
        d.ellipse([0, 0, big - 1, big - 1], fill=255)
    elif shape == "rounded":
        r = radius_units * big / CANVAS
        d.rounded_rectangle([0, 0, big - 1, big - 1], radius=r, fill=255)
    else:
        d.rectangle([0, 0, big, big], fill=255)
    img = img.resize((size, size), Image.Resampling.LANCZOS)
    return np.clip(np.asarray(img, dtype=np.float32) / 255.0, 0.0, 1.0)


def render_bg(size, th):
    c = Canvas(size)
    c.over(linear_rgb(size, th["bg_p0"], th["bg_p1"], th["bg_stops"]), 1.0)
    for center, radius, peak, power, color in th["glows"]:
        c.over(hx(color), radial_alpha(size, center, radius, peak, power))
    return c


def glyph_canvas(size, th, scale=1.0):
    c = Canvas(size)
    m_white = mask_of_polys(WHITE_PATHS, size, scale=scale)
    m_acc = mask_of_polys(ACCENT_PATH, size, scale=scale)
    m_all = np.clip(m_white + m_acc, 0, 1)
    # 蓝色强调条的外发光（紧 + 宽两层）
    if th["glow_alpha"] > 0:
        c.over(hx(th["glow_color"]), blur(m_acc, size, th["glow_blur"]) * th["glow_alpha"])
        c.over(hx(th["glow_color"]), blur(m_acc, size, th["glow_blur"] * 2.4) * th["glow_alpha"] * 0.35)
    # 整枚 F 的柔和投影
    sh = blur(mask_of_polys(ALL_PATHS, size, scale=scale, shift=th["shadow_shift"]), size, th["shadow_blur"])
    c.over(hx(th["shadow_color"]), sh * th["shadow_alpha"])
    # 银白渐变 + 青蓝渐变
    c.over(linear_rgb(size, (54, 24), (54, 84), th["bar_stops"]), m_white)
    c.over(linear_rgb(size, (51, 45), (77, 64), th["accent_stops"]), m_acc)
    # 顶部高光（形状内、顶边下 0.9u 的细带）
    if th["bevel"] > 0:
        for masks, polys in ((m_white, WHITE_PATHS), (m_acc, ACCENT_PATH)):
            up = mask_of_polys(polys, size, scale=scale, shift=(0.0, -0.9))
            hl = blur(np.clip(masks - up, 0, 1), size, 0.25)
            c.over(np.ones(3, dtype=np.float32), hl * th["bevel"] * 0.9)
    # 右下 45° 的玻璃反光带
    if th["sheen"] > 0:
        ux, uy = grid(size)
        band = np.clip(1.0 - np.abs((ux + uy) - 92.0) / 26.0, 0.0, 1.0) ** 2
        c.over(np.ones(3, dtype=np.float32), band * m_all * th["sheen"])
    return c


def composite(bg, fg):
    bg.p = fg.p + bg.p * (1.0 - fg.a[..., None])
    bg.a = fg.a + bg.a * (1.0 - fg.a)
    return bg


def render_legacy(size, th, shape="rounded", scale=1.12):
    img = composite(render_bg(size, th), glyph_canvas(size, th, scale)).image()
    arr = np.asarray(img, dtype=np.float32).copy()
    arr[..., 3] *= tile_mask(size, shape)
    return Image.fromarray(np.uint8(np.clip(arr, 0, 255) + 0.5), "RGBA")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--theme", choices=sorted(THEMES), default="A")
    args = ap.parse_args()
    th = THEMES[args.theme]

    for density, factor in DENSITIES:
        mip = RES / f"mipmap-{density}"
        drw = RES / f"drawable-{density}"
        mip.mkdir(parents=True, exist_ok=True)
        drw.mkdir(parents=True, exist_ok=True)
        legacy_size = round(48 * factor)
        adaptive_size = round(108 * factor)
        render_legacy(legacy_size, th, "rounded").save(mip / "ic_launcher.png", optimize=True)
        render_legacy(legacy_size, th, "circle").save(mip / "ic_launcher_round.png", optimize=True)
        render_bg(adaptive_size, th).image().convert("RGB").save(drw / "ic_launcher_background.png", optimize=True)
        glyph_canvas(adaptive_size, th, 1.0).image().save(drw / "ic_launcher_foreground.png", optimize=True)
        print(f"{density}: legacy {legacy_size}px, adaptive layers {adaptive_size}px")

    PREVIEW.parent.mkdir(parents=True, exist_ok=True)
    render_legacy(512, th, "rounded").save(PREVIEW, optimize=True)
    print(f"theme {args.theme} -> {PREVIEW.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
