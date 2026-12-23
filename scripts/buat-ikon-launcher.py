#!/usr/bin/env python3
"""Buat ikon launcher Brankas Akun yang sama persis dengan ikon halaman PIN.

Sumber kebenaran: LogoView di UiTheme.kt (tiga pita gradien biru) di dalam
logoSquircle MainActivity.kt (squircle permukaan putih, logo 72% di tengah).
Skrip ini menggambar ulang geometri + gradien yang sama menjadi layer
adaptive icon (432px), mipmap lama semua densitas, dan pratinjau PNG.
Jalankan: python3 scripts/buat-ikon-launcher.py
"""
import math
import os

import numpy as np
from PIL import Image, ImageDraw

ROOT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res")
PREVIEW = os.path.expanduser("~/workspace/your_files/brankas-akun/ikon-baru.png")

# Warna tema terang (UiTheme.kt): permukaan putih, border biru sangat muda.
SURFACE = (255, 255, 255)
SURFACE_ALT = (234, 241, 255)
BORDER = (217, 230, 255)

# Pita LogoView: (top, bottom, warna awal gradien, warna akhir, geser x).
RIBBONS = [
    (0.34, 0.86, (0, 163, 255), (8, 47, 180), -0.14),
    (0.20, 0.74, (56, 189, 248), (22, 99, 255), 0.0),
    (0.08, 0.60, (255, 255, 255), (147, 197, 253), 0.14),
]
SS = 4  # supersampling untuk tepi halus


def cubic(p0, p1, p2, p3, n=72):
    """Sampel kurva kubik Bezier menjadi daftar titik.

    @param p0 titik awal, p1/p2 titik kontrol, p3 titik akhir (tuple x,y).
    @param n jumlah sampel.
    @return daftar titik sepanjang kurva.
    """
    pts = []
    for i in range(n + 1):
        t = i / n
        u = 1 - t
        x = u**3 * p0[0] + 3 * u * u * t * p1[0] + 3 * u * t * t * p2[0] + t**3 * p3[0]
        y = u**3 * p0[1] + 3 * u * u * t * p1[1] + 3 * u * t * t * p2[1] + t**3 * p3[1]
        pts.append((x, y))
    return pts


def ribbon_polygon(top, bottom, x_shift, ox, oy, s):
    """Poligon satu pita LogoView dalam koordinat piksel.

    @param top/bottom batas atas/bawah pita (fraksi kotak logo).
    @param x_shift geser horizontal pita (fraksi).
    @param ox/oy pojok kiri atas kotak logo, s ukuran kotak (piksel).
    @return daftar titik poligon tertutup.
    """
    def pt(fx, fy):
        return (ox + s * (fx + x_shift), oy + s * fy)

    pts = []
    pts += cubic(pt(0.30, bottom), pt(0.18, bottom - 0.18), pt(0.42, top + 0.22), pt(0.52, top))
    pts += cubic(pt(0.52, top), pt(0.60, top + 0.16), pt(0.44, bottom - 0.20), pt(0.52, bottom))
    pts += cubic(pt(0.52, bottom), pt(0.44, bottom + 0.03), pt(0.36, bottom + 0.03), pt(0.30, bottom))
    return pts


def draw_ribbons(size, box):
    """Gambar tiga pita gradien LogoView pada kanvas transparan.

    @param size ukuran kanvas persegi (piksel).
    @param box ukuran kotak logo di tengah kanvas (piksel).
    @return Image RGBA berisi pita saja.
    """
    big = size * SS
    box_big = box * SS
    ox = oy = (big - box_big) / 2
    out = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    for top, bottom, c1, c2, x_shift in RIBBONS:
        mask = Image.new("L", (big, big), 0)
        ImageDraw.Draw(mask).polygon(
            ribbon_polygon(top, bottom, x_shift, ox, oy, box_big), fill=255)
        # Gradien diagonal sama seperti LogoView: (ox, atas) -> (ox+s, bawah).
        gx0, gy0 = ox, oy + box_big * top
        gx1, gy1 = ox + box_big, oy + box_big * bottom
        dx, dy = gx1 - gx0, gy1 - gy0
        yy, xx = np.mgrid[0:big, 0:big]
        t = np.clip(((xx - gx0) * dx + (yy - gy0) * dy) / (dx * dx + dy * dy), 0, 1)
        arr = np.empty((big, big, 4), dtype=np.uint8)
        for i in range(3):
            arr[..., i] = np.round(c1[i] + (c2[i] - c1[i]) * t)
        arr[..., 3] = 255
        out.paste(Image.fromarray(arr, "RGBA"), (0, 0), mask)
    return out.resize((size, size), Image.LANCZOS)


def background(size):
    """Latar ikon: putih permukaan PIN, menggradasi sangat halus ke biru muda.

    @param size ukuran kanvas persegi (piksel).
    @return Image RGBA latar penuh (full-bleed untuk adaptive icon).
    """
    t = np.linspace(0, 1, size).reshape(size, 1)
    arr = np.empty((size, size, 4), dtype=np.uint8)
    for i in range(3):
        arr[..., i] = np.round(SURFACE[i] + (SURFACE_ALT[i] - SURFACE[i]) * t)
    arr[..., 3] = 255
    return Image.fromarray(arr, "RGBA")


def legacy_icon(size, round_mask):
    """Ikon lama satu gambar utuh: squircle/lingkaran putih + pita 72% + border.

    @param size ukuran ikon (piksel).
    @param round_mask True untuk lingkaran (ic_launcher_round), False squircle.
    @return Image RGBA ikon jadi.
    """
    big = size * SS
    img = background(big)
    img.alpha_composite(draw_ribbons(big, big * 0.72))
    mask = Image.new("L", (big, big), 0)
    d = ImageDraw.Draw(mask)
    if round_mask:
        d.ellipse([0, 0, big - 1, big - 1], fill=255)
    else:
        d.rounded_rectangle([0, 0, big - 1, big - 1], radius=big * 0.32, fill=255)
    out = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    # Border halus seperti squircle PIN, digambar di dalam tepi mask.
    d = ImageDraw.Draw(out)
    w = max(2, round(big * 0.012))
    if round_mask:
        d.ellipse([w // 2, w // 2, big - 1 - w // 2, big - 1 - w // 2],
                  outline=BORDER + (255,), width=w)
    else:
        d.rounded_rectangle([w // 2, w // 2, big - 1 - w // 2, big - 1 - w // 2],
                            radius=big * 0.32, outline=BORDER + (255,), width=w)
    return out.resize((size, size), Image.LANCZOS)


def save(img, *parts):
    """Simpan gambar ke folder res, membuat foldernya bila belum ada.

    @param img Image yang disimpan.
    @param parts potongan path relatif terhadap folder res.
    @return path lengkap berkas hasil.
    """
    path = os.path.join(ROOT, *parts)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path)
    return path


def main():
    """Hasilkan semua aset ikon launcher + pratinjau."""
    # Adaptive icon: kanvas 108dp, area terlihat tengah 72dp; kotak logo 72%
    # dari area terlihat, sama seperti logoSquircle, aman dari mask apa pun.
    canvas = 432
    save(background(canvas), "drawable-xxxhdpi", "ic_launcher_background.png")
    save(draw_ribbons(canvas, canvas * (72 / 108) * 0.72),
         "drawable-xxxhdpi", "ic_launcher_foreground.png")
    # Mipmap lama semua densitas (cadangan launcher non-adaptive).
    for density, size in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
                          ("xxhdpi", 144), ("xxxhdpi", 192)]:
        save(legacy_icon(size, False), f"mipmap-{density}", "ic_launcher.png")
        save(legacy_icon(size, True), f"mipmap-{density}", "ic_launcher_round.png")
    # Pratinjau: squircle + lingkaran besar di latar terang dan gelap.
    prev = Image.new("RGBA", (1024, 512), (238, 244, 255, 255))
    prev.paste(Image.new("RGBA", (512, 512), (13, 27, 48, 255)), (512, 0))
    for i, x in enumerate((64, 576)):
        prev.alpha_composite(legacy_icon(384, False), (x, 64))
    os.makedirs(os.path.dirname(PREVIEW), exist_ok=True)
    prev.convert("RGB").save(PREVIEW)
    print("ikon selesai:", PREVIEW)


if __name__ == "__main__":
    main()
