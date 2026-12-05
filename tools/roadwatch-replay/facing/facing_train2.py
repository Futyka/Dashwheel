# Front, tail or side: a small network taught on the Vehicle Orientation Dataset (vod_crops.py) and our own clips'
# pictures (facing_data.py), tried on clips it was not taught on (five ways round) and on dataset pictures kept back.
# Usage: facing_train2.py [own|vod|both] [--save facing.pt]       (run with .venv-train)
import sys, glob, numpy as np, torch, torch.nn as nn, torch.nn.functional as F
torch.manual_seed(1); np.random.seed(1)
MODE = sys.argv[1] if len(sys.argv) > 1 and not sys.argv[1].startswith('-') else 'both'
SAVE = sys.argv[sys.argv.index('--save') + 1] if '--save' in sys.argv else None
dev = 'cuda'
Xs, Ms, Cs = [], [], []
for k, f in enumerate(sorted(glob.glob('2026*/facing-crops.npz'))):
    z = np.load(f)
    if len(z['X']): Xs.append(z['X']); Ms.append(z['M']); Cs.append(np.full(len(z['X']), k))
X = np.concatenate(Xs); M = np.concatenate(Ms); C = np.concatenate(Cs)
lab = M[:, 0].astype(int); y = lab % 2                                   # 0 front, 1 tail (2, 3: the weak ones); the net's third is side
track = C * 10000 + M[:, 1].astype(int)
v = np.load('vod/crops5.npz'); VX = v['X']; VM = v['M']
vy = np.array([1, 2, 0])[VM[:, 0].astype(int)]                           # theirs: back, side, front
vtest = VM[:, 3].astype(int) % 10 == 0
def net():
    c = lambda i, o: nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU())
    return nn.Sequential(c(3, 24), nn.MaxPool2d(2), c(24, 48), nn.MaxPool2d(2), c(48, 96), nn.MaxPool2d(2), c(96, 96), nn.AdaptiveAvgPool2d(1), nn.Flatten(), nn.Dropout(0.3), nn.Linear(96, 3)).to(dev)
T = torch.tensor(X).permute(0, 3, 1, 2).float().div(255)
VT = torch.tensor(VX).permute(0, 3, 1, 2)                                # bytes: 300 MB as floats
def rough(x):
    if np.random.rand() < 0.5: x = x.flip(3)
    x = x * (0.6 + 0.8 * torch.rand(len(x), 1, 1, 1, device=dev)) + 0.05 * torch.randn_like(x)
    s = np.random.randint(-3, 4, 2); x = torch.roll(x, (int(s[0]), int(s[1])), (2, 3))
    if np.random.rand() < 0.6: k = np.random.choice([12, 16, 24, 32]); x = F.interpolate(F.interpolate(x, size=int(k), mode='bilinear'), size=40, mode='bilinear')
    return x
def teach(own_w, steps=6000):
    """own_w: each own picture's weight (0: kept back)."""
    model = net(); opt = torch.optim.AdamW(model.parameters(), 2e-3, weight_decay=1e-2)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, 3e-3, total_steps=steps)
    vw = np.zeros(len(VX))
    for c in range(3): m = (vy == c) & ~vtest; vw[m] = 1 / m.sum()
    vs = torch.tensor(vw / vw.sum()); os_ = torch.tensor(own_w / own_w.sum()) if own_w.sum() > 0 else None
    for step in range(steps):
        xs, ys = [], []
        if MODE != 'own':
            i = torch.multinomial(vs, 192, replacement=True); xs.append(VT[i].to(dev).float().div(255)); ys.append(torch.tensor(vy[i.numpy()]))
        if MODE != 'vod' and os_ is not None:
            i = torch.multinomial(os_, 64, replacement=True); xs.append(T[i].to(dev)); ys.append(torch.tensor(y[i.numpy()]))
        loss = F.cross_entropy(model(rough(torch.cat(xs))), torch.cat(ys).to(dev), label_smoothing=0.05)
        opt.zero_grad(); loss.backward(); opt.step(); sched.step()
    return model.eval()
def weights(keep):
    w = np.zeros(len(X))
    for t in set(track[keep]): m = track == t; w[m] = 1 / m.sum()
    for c in (0, 1): m = (y == c) & keep; w[m] /= max(w[m].sum(), 1e-9)
    w[~keep] = 0
    return w
def says(model, t, bytes_=False):
    out = []
    with torch.no_grad():
        for i in range(0, len(t), 4096):
            x = t[i:i + 4096].to(dev).float(); x = x.div(255) if bytes_ else x
            out.append(torch.softmax(model(x), 1).cpu().numpy())
    return np.concatenate(out)
clips = np.unique(C); np.random.shuffle(clips)
P = np.zeros((len(X), 3)); model = None
for fold in range(5):
    test = np.isin(C, clips[fold::5])
    model = teach(weights(~test))
    if SAVE:
        torch.save(model.state_dict(), SAVE.replace('.pt', f'.fold{fold}.pt'))
        import os; names = sorted(glob.glob('2026*/facing-crops.npz')); kept = [os.path.dirname(names[k]) for k in clips[fold::5]]
        open(SAVE.replace('.pt', f'.fold{fold}.txt'), 'w').write(' '.join(kept))
    P[test] = says(model, T[test])
said = P.argmax(1); lamp = M[:, 4]; wide = M[:, 3]; sure = P.max(1) >= 0.8
def line(name, m):
    out = f"{name:22s}"
    for c, word in ((0, 'front'), (1, 'tail')):
        k = m & (y == c)
        if k.sum() == 0: continue
        veh = [np.mean(said[track == t] == c) for t in set(track[k])]
        s = k & sure
        out += f" | {word} n{k.sum():5d} right {100*(said[k]==c).mean():3.0f}% side {100*(said[k]==2).mean():2.0f}% (a vehicle {100*np.mean(veh):3.0f}%; sure on {100*s.sum()/k.sum():3.0f}%, of which right {100*(said[s]==c).mean() if s.sum() else 0:3.0f}%)"
    print(out)
print('taught on:', MODE)
strong = lab < 2
line('ours, named by motion', strong)
for lo, hi in ((10, 20), (20, 35), (35, 60), (60, 999)): line(f'  {lo}-{hi} px wide', strong & (wide >= lo) & (wide < hi))
line('ours parked, by side', ~strong)
VP = says(model, VT[vtest], True); vs_ = VP.argmax(1); vt = vy[vtest]; vwide = VM[vtest, 2]
for lo, hi in ((14, 25), (25, 40), (40, 80), (80, 9999)):
    m = (vwide >= lo) & (vwide < hi)
    print(f"dataset kept back, {lo}-{hi} px (n {m.sum()}): " + '  '.join(f"{w} {100*(vs_[m & (vt==c)]==c).mean():3.0f}%" for c, w in ((0, 'front'), (1, 'tail'), (2, 'side'))))
if SAVE:
    model = teach(weights(np.ones(len(X), bool)))
    torch.save(model.state_dict(), SAVE); print('saved', SAVE, 'weights', sum(p.numel() for p in model.parameters()))
