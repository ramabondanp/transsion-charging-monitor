#!/usr/bin/env python3
"""Hasilkan mipmap PNG ic_launcher dari desain yang sama dengan
adaptive icon vector di res/drawable (bg gradien petrol->navy,
baterai outline putih + baut lime). Stdlib saja, supersampling 4x.

Jalankan sekali setelah mengubah koordinat di bawah:
    python3 generate_icon.py
"""
import binascii
import math
import os
import struct
import zlib

BG1 = (20, 61, 61)    # #143D3D kiri-atas
BG2 = (10, 22, 38)    # #0A1626 kanan-bawah
WHITE = (255, 255, 255)
LIME = (163, 230, 53)  # #A3E635
BOLT = [(57, 41), (46, 58), (53, 58), (51, 70), (64, 51), (56, 51)]


def inside_rr(x, y, x0, y0, x1, y1, r):
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    hx, hy = (x1 - x0) / 2, (y1 - y0) / 2
    qx, qy = abs(x - cx) - (hx - r), abs(y - cy) - (hy - r)
    sdf = math.hypot(max(qx, 0), max(qy, 0)) + min(max(qx, qy), 0) - r
    return sdf <= 0


def inside_poly(x, y, poly):
    inside = False
    j = len(poly) - 1
    for i in range(len(poly)):
        xi, yi = poly[i]
        xj, yj = poly[j]
        if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi:
            inside = not inside
        j = i
    return inside


def shade(x, y):
    """Warna pada koordinat ruang-108."""
    t = (x + y) / 216.0
    r = int(BG1[0] + (BG2[0] - BG1[0]) * t)
    g = int(BG1[1] + (BG2[1] - BG1[1]) * t)
    b = int(BG1[2] + (BG2[2] - BG1[2]) * t)
    if inside_poly(x, y, BOLT):
        return LIME
    outer = inside_rr(x, y, 29, 32, 75, 76, 9)
    inner = inside_rr(x, y, 33.5, 36.5, 70.5, 71.5, 5)
    if (outer and not inner) or (79 <= x <= 85 and 47 <= y <= 61):
        return WHITE
    return (r, g, b)


def render(size):
    """Return (normal_rows, round_rows) RGBA bytes per baris."""
    ss = 4
    wd = size * ss
    sub = []  # baris subpiksel RGBA
    for py in range(wd):
        y = (py + 0.5) / wd * 108.0
        row = bytearray(wd * 4)
        for px in range(wd):
            x = (px + 0.5) / wd * 108.0
            r, g, b = shade(x, y)
            i = px * 4
            row[i], row[i + 1], row[i + 2], row[i + 3] = r, g, b, 255
        sub.append(row)

    def downscale(round_icon):
        rows = []
        for oy in range(size):
            out = bytearray(size * 4)
            for ox in range(size):
                sr = sg = sb = sa = 0
                for dy in range(ss):
                    srow = sub[oy * ss + dy]
                    for dx in range(ss):
                        i = (ox * ss + dx) * 4
                        # koordinat subpiksel utk mask lingkaran versi round
                        a = srow[i + 3]
                        if round_icon:
                            cx = ((ox * ss + dx) + 0.5) / wd * 108.0
                            cy = ((oy * ss + dy) + 0.5) / wd * 108.0
                            if math.hypot(cx - 54, cy - 54) > 54:
                                a = 0
                        sr += srow[i]
                        sg += srow[i + 1]
                        sb += srow[i + 2]
                        sa += a
                n = ss * ss
                j = ox * 4
                # Warna rata-rata lurus; alpha rata-rata memberi tepi lingkaran halus (round)
                out[j], out[j + 1], out[j + 2] = sr // n, sg // n, sb // n
                out[j + 3] = sa // n
            rows.append(bytes(out))
        return rows

    return downscale(False), downscale(True)


def chunk(typ, data):
    return (struct.pack(">I", len(data)) + typ + data
            + struct.pack(">I", binascii.crc32(typ + data) & 0xFFFFFFFF))


def write_png(path, rows, size):
    raw = b"".join(b"\x00" + row for row in rows)
    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw, 9))
           + chunk(b"IEND", b""))
    with open(path, "wb") as f:
        f.write(png)


def main():
    densities = [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
                 ("xxhdpi", 144), ("xxxhdpi", 192)]
    for name, size in densities:
        outdir = os.path.join("res", f"mipmap-{name}")
        os.makedirs(outdir, exist_ok=True)
        normal, rnd = render(size)
        write_png(os.path.join(outdir, "ic_launcher.png"), normal, size)
        write_png(os.path.join(outdir, "ic_launcher_round.png"), rnd, size)
        print(f"{name} {size}px ok")


if __name__ == "__main__":
    main()
