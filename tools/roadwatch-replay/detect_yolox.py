#!/usr/bin/env python3
"""As detect.py, with Qualcomm's YOLOX-S (w8a8, 640x640, for the Snapdragon NPU) in place of EfficientDet-Lite2:
the same crops, the same det.jsonl, its COCO-80 classes written as EfficientDet's ids, so roadreplay reads either.

Usage: python -I detect_yolox.py <model.tflite> <video.mp4> <out.jsonl> [--horizon 0.5] [--bonnet 0.92] [--every 1]
"""
import argparse
import json
import subprocess
import sys

import numpy as np

SIZE = 640
EDGE = 0.01
NMS_IOU = 0.45
# COCO-80 to EfficientDet's ids (COCO-90 less one): the same up to fire hydrant, then one more.
COCO80_TO_90 = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12]


def probe(video):
    out = subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                                   "stream=width,height", "-of", "csv=p=0", video], text=True)
    w, h = out.strip().split(",")[:2]
    return int(w), int(h)


def nms(boxes, scores, iou):
    """Indices kept, the surest first: a box overlapping a surer one of its class by more than [iou] goes."""
    order = np.argsort(-scores)
    keep = []
    area = (boxes[:, 2] - boxes[:, 0]).clip(0) * (boxes[:, 3] - boxes[:, 1]).clip(0)
    while order.size:
        i = order[0]
        keep.append(i)
        rest = order[1:]
        x0 = np.maximum(boxes[i, 0], boxes[rest, 0]); y0 = np.maximum(boxes[i, 1], boxes[rest, 1])
        x1 = np.minimum(boxes[i, 2], boxes[rest, 2]); y1 = np.minimum(boxes[i, 3], boxes[rest, 3])
        inter = (x1 - x0).clip(0) * (y1 - y0).clip(0)
        order = rest[inter / (area[i] + area[rest] - inter + 1e-9) <= iou]
    return keep


class Onnx:
    """YOLOX's own ONNX export (yolox_s/m/l.onnx from its releases): BGR 0-255, raw cells to decode."""
    def __init__(self, path):
        import onnxruntime as ort
        self.s = ort.InferenceSession(path, providers=["CPUExecutionProvider"])
        g = []
        for stride in (8, 16, 32):
            n = SIZE // stride
            ys, xs = np.mgrid[0:n, 0:n]
            g.append(np.stack([xs.ravel(), ys.ravel(), np.full(n * n, stride)], 1))
        self.grid = np.concatenate(g).astype(np.float32)

    def __call__(self, small, min_score):
        x = small[:, :, ::-1].transpose(2, 0, 1)[None].astype(np.float32)
        o = self.s.run(None, {"images": x})[0][0]
        xy = (o[:, :2] + self.grid[:, :2]) * self.grid[:, 2:]
        wh = np.exp(o[:, 2:4]) * self.grid[:, 2:]
        cls = o[:, 5:].argmax(1)
        score = o[:, 4] * o[np.arange(len(o)), 5 + cls]
        m = score >= min_score
        boxes = np.concatenate([xy - wh / 2, xy + wh / 2], 1)[m] / SIZE
        return group(boxes, score[m], cls[m])


def group(boxes, scores, classes):
    found = []
    for c in np.unique(classes):
        k = np.where(classes == c)[0]
        for i in nms(boxes[k], scores[k], NMS_IOU):
            found.append((*map(float, boxes[k[i]]), int(c), float(scores[k[i]])))
    return found


def run(it, small, min_score, unit=255.0):
    """The boxes in a SIZE x SIZE RGB picture: (x0, y0, x1, y1 as its fractions, class COCO-80, score)."""
    inp = it.get_input_details()[0]["index"]
    # By shape, not name (a converted model names them PartitionedCall:n): boxes [1,n,4], the class an integer.
    out = {}
    for o in it.get_output_details():
        out["boxes" if len(o["shape"]) == 3 else "scores" if np.issubdtype(o["dtype"], np.floating) or o["quantization"][0] else "class_idx"] = o
    d = it.get_input_details()[0]
    it.set_tensor(inp, small[None] if d["dtype"] == np.uint8 else (small[None] / unit).astype(d["dtype"]))
    it.invoke()

    def deq(name):
        d = out[name]
        s, z = d["quantization"]
        q = it.get_tensor(d["index"])[0].astype(np.float32)
        return (q - z) * s if s else q
    boxes = deq("boxes") / SIZE
    scores = deq("scores")
    classes = it.get_tensor(out["class_idx"]["index"])[0].astype(np.int32)
    m = scores >= min_score
    return group(boxes[m], scores[m], classes[m])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("model")
    ap.add_argument("video")
    ap.add_argument("out")
    ap.add_argument("--horizon", type=float, default=0.5)
    ap.add_argument("--bonnet", type=float, default=0.92)
    ap.add_argument("--every", type=int, default=1)
    ap.add_argument("--min-score", type=float, default=0.2)
    ap.add_argument("--unit", type=float, default=255.0, help="a float model's input: pixel / unit (1 for 0-255 models)")
    a = ap.parse_args()

    if a.model.endswith(".onnx"):
        it = Onnx(a.model)
    else:
        from ai_edge_litert.interpreter import Interpreter
        it = Interpreter(model_path=a.model, num_threads=8)
        it.allocate_tensors()

    w, h = probe(a.video)
    # The crops as detect.py's (RoadDetector.detect): the square on the road, and the horizon look in it.
    if w > h:
        side = round(0.75 * w); left = (w - side) // 2; top = (h - side) // 2; upright_h = side
    else:
        side = w; left = 0; top = min(max(int(round((a.horizon + a.bonnet) / 2 * h)) - side // 2, 0), h - side); upright_h = h
    tside = side // 2
    tleft = (w - tside) // 2
    ttop = int(round(a.horizon * h - tside / 3))
    ttop = min(max(ttop, top), top + upright_h - tside) if w > h else min(max(ttop, 0), h - tside)
    dec = subprocess.Popen(["ffmpeg", "-v", "error", "-i", a.video, "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                           stdout=subprocess.PIPE, bufsize=1 << 20)
    n = 0
    with open(a.out, "w") as out:
        while True:
            raw = dec.stdout.read(w * h * 3)
            if len(raw) < w * h * 3:
                break
            if n % a.every == 0:
                frame = np.frombuffer(raw, dtype=np.uint8).reshape(h, w, 3)
                found = []
                for horizon_look in (False, True):
                    sx, sy, ss = (tleft, ttop, tside) if horizon_look else (left, top, side)
                    ys = sy + np.arange(SIZE) * ss // SIZE
                    xs = sx + np.arange(SIZE) * ss // SIZE
                    small = np.full((SIZE, SIZE, 3), 114, np.uint8)
                    vy = (ys >= 0) & (ys < h); vx = (xs >= 0) & (xs < w)
                    small[np.ix_(vy, vx)] = frame[np.ix_(ys[vy], xs[vx])]
                    for x0, y0, x1, y1, c, s in (it(small, a.min_score) if isinstance(it, Onnx) else run(it, small, a.min_score, a.unit)):
                        if c >= len(COCO80_TO_90):
                            continue
                        if horizon_look and (x0 < EDGE or y0 < EDGE or x1 > 1 - EDGE or y1 > 1 - EDGE):
                            continue
                        found.append([round((sx + x0 * ss) / w, 4), round((sy + y0 * ss) / h, 4),
                                      round((sx + x1 * ss) / w, 4), round((sy + y1 * ss) / h, 4),
                                      COCO80_TO_90[c], round(s, 3), 1 if horizon_look else 0])
                out.write(json.dumps({"frame": n, "boxes": found}) + "\n")
                if n % 300 == 0:
                    print(f"frame {n}", file=sys.stderr)
            n += 1
    dec.wait()
    print(f"{n} frames", file=sys.stderr)


if __name__ == "__main__":
    main()
