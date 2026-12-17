# Part of the Mihon Upscale SE 1D experiment (docs/ultralight-neural-se.md).
# Reads the pretrained weights of Anime4KCPP v3.2.0 core
# (core/include/AC/Core/Model/Param/{ACNet,ArtCNN}.p, MIT License,
# Copyright (c) 2020-2024 TianZerL; ArtCNN weights by Artoriuz, MIT License).
# The weights are not stored in this repository; pass the path of a local copy.
"""Pure-Python transcription of Anime4KCPP v3.2.0 ACNet<8> CPU path (generic backend) on a crop.
Compares against the tablet ncnn output. Usage: anime4kcpp_reference.py ACNet.p|ArtCNN.p NAME src.webp tablet.png x y size"""
import sys, math
sys.path.insert(0, str(__import__('pathlib').Path(__file__).resolve().parent))
from anime4kcpp_ncnn import load
from PIL import Image

pfile, name, src, tab, X, Y, S = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], *map(int, sys.argv[5:8])
M = 6 + 2  # receptive radius 6 (+2 for bicubic chroma)
art = name.startswith('C4')
w = load(pfile, name, 'ArtCNN', ('kernels', 'biases')) if art else load(pfile, name); K, B, A = w['kernels'], w['biases'], w.get('alphas', [])
im = Image.open(src).convert('RGB'); W, H = im.size
px = im.load()
x0, y0, x1, y1 = X - M, Y - M, X + S + M, Y + S + M
assert x0 >= 0 and y0 >= 0 and x1 <= W and y1 <= H
cw, ch = x1 - x0, y1 - y0
def rgb(x, y): r, g, b = px[x0 + x, y0 + y]; return r / 255, g / 255, b / 255
Yc = [[0.0] * cw for _ in range(ch)]; U = [[0.0] * cw for _ in range(ch)]; V = [[0.0] * cw for _ in range(ch)]
for y in range(ch):
    for x in range(cw):
        r, g, b = rgb(x, y); yy = .299 * r + .587 * g + .114 * b
        Yc[y][x] = yy; U[y][x] = .564 * (b - yy) + .5; V[y][x] = .713 * (r - yy) + .5
def conv(inp, cin, cout, koff, boff, aoff, relu=False):
    # clamp-to-edge as in conv3x3_* (only matters outside the compared interior)
    h, wd = len(inp), len(inp[0])
    out = [[[0.0] * cout for _ in range(wd)] for _ in range(h)]
    for i in range(h):
        rows = (max(i - 1, 0), i, min(i + 1, h - 1))
        for j in range(wd):
            cols = (max(j - 1, 0), j, min(j + 1, wd - 1))
            taps = [inp[rr][cc] for rr in rows for cc in cols]
            o = out[i][j]
            for n in range(cout):
                s = B[boff + n]; base = koff + n * 9 * cin
                for p in range(9):
                    t = taps[p]; kb = base + p * cin
                    if cin == 1: s += t * K[kb]
                    else:
                        for c in range(cin): s += t[c] * K[kb + c]
                o[n] = (max(s, 0.0) if relu else s) if aoff is None or s > 0 else s * A[aoff + n]
    return out
if art:
    F = 16; feat = conv(Yc, 1, F, 0, 0, None); koff, boff = 144, 16; f = feat
    for l in range(4):
        f = conv(f, F, F, koff, boff, None, relu=True); koff += 2304; boff += F
    f = conv(f, F, F, koff, boff, None); koff += 2304; boff += F
    f = [[[a + b for a, b in zip(r1, r2)] for r1, r2 in zip(x1, x2)] for x1, x2 in zip(f, feat)]
    o4 = conv(f, F, 4, koff, boff, None)
else:
    blocks = (len(A) // 8) - 1
    f = conv(Yc, 1, 8, 0, 0, 0); koff, boff = 72, 8
    for l in range(blocks):
        f = conv(f, 8, 8, koff, boff, 8 * (l + 1)); koff += 576; boff += 8
    o4 = conv(f, 8, 4, koff, boff, None)
def bicubic_w(t, a=-0.75):
    t = abs(t)
    return ((a + 2) * t - (a + 3)) * t * t + 1 if t <= 1 else (((t - 5) * t + 8) * t - 4) * a if t < 2 else 0
def up_bicubic(P, X2, Y2):
    sx = (X2 + .5) / 2 - .5; sy = (Y2 + .5) / 2 - .5; ix, iy = math.floor(sx), math.floor(sy)
    s = 0.0
    for dy in range(-1, 3):
        for dx in range(-1, 3):
            s += P[min(max(iy + dy, 0), ch - 1)][min(max(ix + dx, 0), cw - 1)] * bicubic_w(sy - iy - dy) * bicubic_w(sx - ix - dx)
    return s
tab_im = Image.open(tab).convert('RGB').load()
errs = []; yerrs = []
clip = lambda v: min(max(v, 0.0), 1.0)
for y2 in range(2 * M, 2 * (M + S)):
    for x2 in range(2 * M, 2 * (M + S)):
        i, j = y2 // 2, x2 // 2
        yo = clip(o4[i][j][(y2 & 1) * 2 + (x2 & 1)] + (0 if art else Yc[i][j]))
        u = clip(up_bicubic(U, x2, y2)) - .5; v = clip(up_bicubic(V, x2, y2)) - .5
        ref = [clip(yo + 1.403 * v), clip(yo - .344 * u - .714 * v), clip(yo + 1.773 * u)]
        got = tab_im[2 * x0 + x2, 2 * y0 + y2]
        errs += [abs(round(ref[c] * 255) - got[c]) for c in range(3)]
        yerrs.append(abs(yo * 255 - (.299 * got[0] + .587 * got[1] + .114 * got[2])))
n = len(errs)
print(f'{name} crop ({X},{Y},{S}) RGB |diff| mean={sum(errs)/n:.3f} max={max(errs)} >1:{sum(e>1 for e in errs)/n*100:.2f}%  luma |diff| mean={sum(yerrs)/len(yerrs):.3f} max={max(yerrs):.2f}')
