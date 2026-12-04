# The facing network (facing_train2.py --save) run over a clip's vehicles as the replay followed them, with the network
# that was not taught on this clip: <clip>/faces<sfx>.csv (now,id,front,tail,side) for roadreplay --faces.
# Usage: facing_look.py <clip-dir> [sfx e.g. .s3]      (run with .venv-train)
import sys, os, glob, subprocess, collections
import numpy as np, torch, torch.nn as nn
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import trace
W, H, SIDE = 1280, 720, 40
clip = sys.argv[1].rstrip('/'); sfx = sys.argv[2] if len(sys.argv) > 2 else ''
c = lambda i, o: nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU())
model = nn.Sequential(c(3, 24), nn.MaxPool2d(2), c(24, 48), nn.MaxPool2d(2), c(48, 96), nn.MaxPool2d(2), c(96, 96), nn.AdaptiveAvgPool2d(1), nn.Flatten(), nn.Dropout(0.3), nn.Linear(96, 3))
fold = next((f for f in sorted(glob.glob('facing.fold*.txt')) if clip in open(f).read().split()), 'facing.fold0.txt')
model.load_state_dict(torch.load(fold.replace('.txt', '.pt'), map_location='cpu')); model.eval()
want = collections.defaultdict(list)
for f, vs, ss in trace.read(clip, 'trace' + sfx + '.csv'):
    for v in vs:
        if v['bb'] is not None and v['fresh'] and (v['br'] - v['bl']) * W >= 12: want[trace.frame(v['now'])].append(v)
p = subprocess.Popen(['ffmpeg', '-v', 'error', '-i', os.path.join(clip, 'clip.mp4'), '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-'], stdout=subprocess.PIPE, bufsize=1 << 22)
out = open(os.path.join(clip, ('facesn' if os.environ.get('NEAREST') else 'faces') + sfx + '.csv'), 'w'); n = 0; last = max(want) if want else -1
while n <= last:
    buf = p.stdout.read(W * H * 3)
    if len(buf) < W * H * 3: break
    if n in want:
        im = Image.frombuffer('RGB', (W, H), buf); X = []
        for v in want[n]:
            l, t, r, b = v['bl'] * W, v['bt'] * H, v['br'] * W, v['bb'] * H
            mx, my = 0.08 * (r - l), 0.08 * (b - t)
            if os.environ.get('NEAREST'):
                # As the phone cuts it (VehicleFacing.kt): the pixel under each cell's middle, the frame's edge again past it.
                # each cell the mean of up to 3 x 3 pixels spread over it
                A = np.asarray(im).astype(np.float32); k = int(min(3, max(1, np.ceil((r - l + 2 * mx) / SIDE)))); g = (np.arange(SIDE * k) + 0.5) / (SIDE * k)
                xs = np.clip((l - mx + g * (r - l + 2 * mx)).astype(int), 0, W - 1); ys = np.clip((t - my + g * (b - t + 2 * my)).astype(int), 0, H - 1)
                X.append(A[ys][:, xs].reshape(SIDE, k, SIDE, k, 3).mean((1, 3)).astype(np.uint8))
            else:
                X.append(np.asarray(im.crop((int(l - mx), int(t - my), int(r + mx) + 1, int(b + my) + 1)).resize((SIDE, SIDE), Image.BILINEAR)))
        with torch.no_grad(): P = torch.softmax(model(torch.tensor(np.array(X)).permute(0, 3, 1, 2).float().div(255)), 1).numpy()
        for v, q in zip(want[n], P): out.write(f"{int(v['now'])},{int(v['id'])},{q[0]:.3f},{q[1]:.3f},{q[2]:.3f}\n")
    n += 1
p.kill(); out.close(); print(clip, sfx, fold)
