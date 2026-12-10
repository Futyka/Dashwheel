# Calibration pictures as the phone crops them (square on the road + horizon look), RGB 0-255, NHWC float32.
import subprocess, sys, numpy as np
SIZE = 640
out, clips = sys.argv[1], sys.argv[2:]
pics = []
for c in clips:
    v = f"{c}/clip.mp4"
    dur = float(subprocess.check_output(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", v]))
    for k in range(10):
        t = dur * (k + 0.5) / 10
        raw = subprocess.check_output(["ffmpeg", "-v", "error", "-ss", str(t), "-i", v, "-vframes", "1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"])
        w, h = 1280, 720
        f = np.frombuffer(raw, np.uint8).reshape(h, w, 3)
        side = round(0.75 * w); left = (w - side) // 2; top = (h - side) // 2
        tside = side // 2; tleft = (w - tside) // 2; ttop = int(round(0.5 * h - tside / 3))
        for sx, sy, ss in ((left, top, side), (tleft, ttop, tside)):
            ys = sy + np.arange(SIZE) * ss // SIZE; xs = sx + np.arange(SIZE) * ss // SIZE
            p = np.full((SIZE, SIZE, 3), 114, np.uint8)
            vy = (ys >= 0) & (ys < h); vx = (xs >= 0) & (xs < w)
            p[np.ix_(vy, vx)] = f[np.ix_(ys[vy], xs[vx])]
            pics.append(p)
np.save(out, np.stack(pics).astype(np.float32))
print(len(pics))
