# The Vehicle Orientation Dataset's vehicles (sekilab, MIT; YOLO labels: class = kind * 3 + back/side/front) cut out as
# facing_data.py cuts ours: 40 x 40 with a small margin. Read straight out of the zip. Usage: vod_crops.py <zip> <out.npz>
import sys, zipfile, io, numpy as np
from PIL import Image
SIDE = 40
z = zipfile.ZipFile(sys.argv[1])
names = set(z.namelist())
X = []; M = []
for k, n in enumerate(sorted(x for x in names if x.lower().endswith('.txt'))):
    jpg = n[:-4] + '.jpg'
    if jpg not in names: continue
    rows = [l.split() for l in z.read(n).decode('ascii', 'replace').splitlines() if len(l.split()) == 5]
    if not rows: continue
    try: im = Image.open(io.BytesIO(z.read(jpg))).convert('RGB')
    except Exception: continue
    W, H = im.size
    for c, cx, cy, w, h in rows:
        c = int(c); cx, cy, w, h = float(cx) * W, float(cy) * H, float(w) * W, float(h) * H
        if not 0 <= c < 15 or w < 14 or h < 10: continue
        l, t, r, b = cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2
        if l < 2 or r > W - 2 or b > H - 2: continue                              # cut by the picture's side
        mx, my = 0.08 * w, 0.08 * h
        X.append(np.asarray(im.crop((int(l - mx), int(t - my), int(r + mx) + 1, int(b + my) + 1)).resize((SIDE, SIDE), Image.BILINEAR)))
        M.append((c % 3, c // 3, w, k, w / h))
    if k % 2000 == 0: print(k, len(X), im.size, flush=True)
M = np.array(M, np.float32)
np.savez_compressed(sys.argv[2], X=np.array(X, np.uint8), M=M)
print('vehicles', len(X), 'back/side/front', np.bincount(M[:, 0].astype(int), minlength=3), 'kinds car/bus/truck/moto/bike', np.bincount(M[:, 1].astype(int), minlength=5))
