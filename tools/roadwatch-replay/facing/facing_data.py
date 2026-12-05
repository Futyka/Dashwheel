# Pictures of vehicles with the end they show, named by hindsight, to teach a small network which way a vehicle faces:
# one that came (oracle.truth) shows its front, one that drove the car's way its tail. One that stood is named weakly by
# its side of a two-way street (parked on the left: its front; on the right: its tail), and kept apart.
# Usage: facing_data.py <clip-dir>     writes <clip>/facing-crops.npz  (trace.s3.csv from replay_all.sh STRIDE=3)
import sys, os, subprocess, collections, importlib.util, io, contextlib
import numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import trace
W, H, SIDE = 1280, 720, 40

def main(clip):
    spec = importlib.util.spec_from_file_location('oracle', 'oracle.py')
    with contextlib.redirect_stdout(io.StringIO()):
        o = importlib.util.module_from_spec(spec); sys.argv = ['oracle.py', '.s3']; spec.loader.exec_module(o)
    own = {}; by = collections.defaultdict(list); two = {}
    for f, vs, ss in trace.read(clip, 'trace.s3.csv'):
        own[f['now']] = f['mps']; two[f['now']] = f['two']
        for v in vs: by[int(v['id'])].append(v)
    want = collections.defaultdict(list)
    for i, vs in by.items():
        m, x = o.truth(vs, own)
        if m == 'comes': lab = 0
        elif m == 'drives': lab = 1
        elif m == 'stands' and x is not None and x < -4.2: lab = 2          # weak: front
        elif m == 'stands' and x is not None and x > 2.6: lab = 3           # weak: tail
        else: continue
        for v in vs:
            if v['bb'] is None or not v['fresh'] or v['aheadM'] > 70 or abs(v['turn']) > 0.3: continue
            if lab >= 2 and not two[v['now']]: continue
            want[trace.frame(v['now'])].append((lab, i, v))
    p = subprocess.Popen(['ffmpeg', '-v', 'error', '-i', os.path.join(clip, 'clip.mp4'), '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-'], stdout=subprocess.PIPE, bufsize=1 << 22)
    X = []; M = []; n = 0; last = max(want) if want else -1
    while n <= last:
        buf = p.stdout.read(W * H * 3)
        if len(buf) < W * H * 3: break
        if n in want:
            im = Image.frombuffer('RGB', (W, H), buf)
            for lab, i, v in want[n]:
                l, t, r, b = v['bl'] * W, v['bt'] * H, v['br'] * W, v['bb'] * H
                if r - l < 10 or l < 162 or r > 1118: continue                # too small, or cut by the detector's side
                mx, my = 0.08 * (r - l), 0.08 * (b - t)
                X.append(np.asarray(im.crop((int(l - mx), int(t - my), int(r + mx) + 1, int(b + my) + 1)).resize((SIDE, SIDE), Image.BILINEAR)))
                M.append((lab, i, v['aheadM'], r - l, v['lamp'], n, (v['br'] - v['bl']) * W / ((v['bb'] - v['bt']) * H)))
        n += 1
    p.kill()
    np.savez_compressed(os.path.join(clip, 'facing-crops.npz'), X=np.array(X, np.uint8).reshape(-1, SIDE, SIDE, 3), M=np.array(M, np.float32).reshape(-1, 7))
    print(clip, len(X), np.bincount(np.array([m[0] for m in M], int), minlength=4) if M else '')

if __name__ == '__main__': main(sys.argv[1].rstrip('/'))
