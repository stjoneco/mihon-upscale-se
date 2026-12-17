# Part of the Mihon Upscale SE 1D experiment (docs/ultralight-neural-se.md).
# Reads the pretrained weights of Anime4KCPP v3.2.0 core
# (core/include/AC/Core/Model/Param/{ACNet,ArtCNN}.p, MIT License,
# Copyright (c) 2020-2024 TianZerL; ArtCNN weights by Artoriuz, MIT License).
# The weights are not stored in this repository; pass the path of a local copy.
"""Faithful ncnn FP32 export of Anime4KCPP v3.2.0 ACNet<8> and ArtCNN<16> C4 (MIT core) for the app's W2xEX pipeline.

Input blob: 3 channels B,G,R in [0,1] (app layout). Output: B,G,R in [0,1], 2x.
Reference (core/src/processor/Processor.cpp, ImageProcess.cpp, CPUProcessor.cpp):
  Y = .299R+.587G+.114B, U = .564(B-Y)+.5, V = .713(R-Y)+.5
  Y2 = clamp(conv8to4(prelu(conv)^B(prelu(conv1to8(Y)))) -> pixelshuffle + nearest(Y))
  UV2 = Catmull-Rom 2x (ncnn: bicubic a=-0.75, documented deviation)
  R = Y+1.403(V-.5), G = Y-.344(U-.5)-.714(V-.5), B = Y+1.773(U-.5)
Weights are only re-ordered from NHWC [cout][ky*3+kx][cin] to ncnn [cout][cin][ky][kx].
"""
import re, struct, sys
from pathlib import Path

def load(p_file, name, family='ACNet', kinds=('kernels', 'biases', 'alphas')):
    text = Path(p_file).read_text()
    out = {}
    for kind in kinds:
        m = re.search(r'%s_%s_NHWC_%s\[\]\s*=\s*\{(.*?)\};' % (family, name, kind), text, re.S)
        out[kind] = [float(v.rstrip('f')) for v in re.findall(r'[+-]?\d+\.\d+f', m.group(1))]
    return out

def export(p_file, name, blocks, dst_stem):
    art = name.startswith('C4')
    F = 16 if art else 8
    w = load(p_file, name, 'ArtCNN', ('kernels', 'biases')) if art else load(p_file, name)
    k, b, a = w['kernels'], w['biases'], w.get('alphas', [])
    if art:
        assert len(k) == F*9 + F*F*9*(blocks+1) + F*4*9 and len(b) == F + F*(blocks+1) + 4, (len(k), len(b))
    else:
        assert len(k) == F*9 + F*F*9*blocks + F*4*9 and len(b) == F + F*blocks + 4 and len(a) == F*(blocks+1), (len(k), len(b), len(a))
    layers, blob = [], []
    def L(t, n, ins, outs, params=''):
        layers.append(f'{t:<16} {n:<12} {len(ins)} {len(outs)} ' + ' '.join(ins + outs) + (' ' + params if params else ''))
    def conv_bin(weights, bias):
        blob.append(struct.pack('<I', 0) + struct.pack(f'<{len(weights)}f', *weights) + struct.pack(f'<{len(bias)}f', *bias))
    koff = boff = aoff = 0
    def nhwc_to_ncnn(cin, cout):
        nonlocal koff
        src = k[koff:koff + cout*9*cin]; koff += cout*9*cin
        return [src[n*9*cin + p*cin + c] for n in range(cout) for c in range(cin) for p in range(9)]
    L('Input', 'in', [], ['bgr'])
    L('Split', 'split0', ['bgr'], ['bgr_y', 'bgr_uv'])
    L('Convolution', 'to_y', ['bgr_y'], ['y'], '0=1 1=1 5=1 6=3')
    conv_bin([0.114, 0.587, 0.299], [0.0])
    # U = .564(B-Y)+.5, V = .713(R-Y)+.5 with Y over (B,G,R)
    yv = [0.114, 0.587, 0.299]
    u = [0.564*((1 if i == 0 else 0) - yv[i]) for i in range(3)]
    v = [0.713*((1 if i == 2 else 0) - yv[i]) for i in range(3)]
    L('Convolution', 'to_uv', ['bgr_uv'], ['uv'], '0=2 1=1 5=1 6=6')
    conv_bin(u + v, [0.5, 0.5])
    if not art:
        L('Split', 'split1', ['y'], ['y_net', 'y_skip'])
    if art:
        # head (identity) -> feat; 4 x conv+ReLU; conv identity + feat; conv 16->4 + pixelshuffle (no skip)
        def conv(n, src, dst, cin, cout, act):
            nonlocal boff
            wts = nhwc_to_ncnn(cin, cout); bias = b[boff:boff+cout]; boff += cout
            L('Convolution', n, [src], [dst], f'0={cout} 1=3 4=1 5=1 6={len(wts)}' + (' 9=1' if act else ''))
            conv_bin(wts, bias)
        conv('head', 'y', 'feat', 1, F, False)
        L('Split', 'split_feat', ['feat'], ['feat_a', 'feat_b'])
        cur = 'feat_a'
        for layer in range(blocks):
            conv(f'body{layer}', cur, f'r{layer}', F, F, True); cur = f'r{layer}'
        conv('body_last', cur, 'body_out', F, F, False)
        L('BinaryOp', 'feat_add', ['body_out', 'feat_b'], ['body_sum'], '0=0')
        conv('conv_out', 'body_sum', 'y2_raw', F, 4, False)
        assert koff == len(k) and boff == len(b)
        L('PixelShuffle', 'shuffle', ['y2_raw'], ['y2_shuf'], '0=2 1=0')
        L('Clip', 'y_clip', ['y2_shuf'], ['y2'], '0=0.0 1=1.0')
    else:
        cur, cin = 'y_net', 1
        for layer in range(blocks + 1):
            wts = nhwc_to_ncnn(cin, F); bias = b[boff:boff+F]; boff += F
            L('Convolution', f'conv{layer}', [cur], [f'c{layer}'], f'0={F} 1=3 4=1 5=1 6={len(wts)}')
            conv_bin(wts, bias)
            slope = a[aoff:aoff+F]; aoff += F
            L('PReLU', f'prelu{layer}', [f'c{layer}'], [f'p{layer}'], f'0={F}')
            blob.append(struct.pack(f'<{F}f', *slope))
            cur, cin = f'p{layer}', F
        wts = nhwc_to_ncnn(F, 4); bias = b[boff:boff+4]; boff += 4
        assert koff == len(k) and boff == len(b) and aoff == len(a)
        L('Convolution', 'conv_out', [cur], ['c_out'], f'0=4 1=3 4=1 5=1 6={len(wts)}')
        conv_bin(wts, bias)
        L('PixelShuffle', 'shuffle', ['c_out'], ['y_res'], '0=2 1=0')
        L('Interp', 'y_nearest', ['y_skip'], ['y_up'], '0=1 1=2.0 2=2.0')
        L('BinaryOp', 'y_add', ['y_res', 'y_up'], ['y2_raw'], '0=0')
        L('Clip', 'y_clip', ['y2_raw'], ['y2'], '0=0.0 1=1.0')
    L('Interp', 'uv_bicubic', ['uv'], ['uv_up'], '0=3 1=2.0 2=2.0')
    L('Clip', 'uv_clip', ['uv_up'], ['uv2'], '0=0.0 1=1.0')
    L('Concat', 'yuv', ['y2', 'uv2'], ['yuv2'], '0=0')
    # out B,G,R from (Y, U, V); bias removes the 0.5 chroma offset
    m = [[1, 1.773, 0], [1, -0.344, -0.714], [1, 0, 1.403]]
    L('Convolution', 'to_bgr', ['yuv2'], ['out'], '0=3 1=1 5=1 6=9')
    conv_bin([x for row in m for x in row], [-0.5*(row[1]+row[2]) for row in m])
    blobs = {t for l in layers for t in l.split()[4:] if '=' not in t}
    Path(dst_stem + '.param').write_text(f'7767517\n{len(layers)} {len(blobs)}\n' + '\n'.join(layers) + '\n')
    Path(dst_stem + '.bin').write_bytes(b''.join(blob))

if __name__ == '__main__':
    export(sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4])
