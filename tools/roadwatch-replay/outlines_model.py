#!/usr/bin/env python3
"""Builds the vehicle outline model the HUD view runs (vehicle_outline.tflite
beside this script): given the picture around a vehicle the detector boxed,
which of its pixels are the vehicle. Ours, trained here; nothing of the
teacher ships.

The teacher is Segment Anything (Apache 2.0, Kirillov et al. 2023), far too
heavy for a phone: prompted with each box the detector found in recorded
drives (detect.py), it outlines the vehicle in it. The small model learns to
do the same from the box's picture alone.

Usage, each step from its own folder of recorded drives (<dir>/*/clip.mp4 and det.jsonl):
  python -I outlines_model.py teach <dir> <sam_vit_b_01ec64.pth> examples.npz
  python -I outlines_model.py train examples.npz outline.pt
  python -I outlines_model.py export outline.pt vehicle_outline.tflite
And for roadreplay (--outlines), the model run on a drive's boxes as the phone runs it:
  python -I outlines_model.py look <dir>/<drive> vehicle_outline.tflite

Needs ffmpeg on the PATH and: pip install torch torchvision segment-anything ai-edge-litert
(look: ai-edge-litert and numpy alone)

The model: input [1, 64, 64, 3] float RGB 0..1, the vehicle's box grown by
MARGIN of its size on every side and squeezed to 64 x 64 (past the frame's
edge, the edge's pixels again); output [1, 32, 32, 1] float, the chance each
pixel of that same picture is the vehicle.
"""
import glob
import json
import os
import subprocess
import sys

import numpy as np

SIZE, OUT = 64, 32
MARGIN = 0.15
VEHICLES = {1, 2, 3, 5, 7}  # the detector's labels: bicycle, car, motorcycle, bus, truck
KEPT = 128   # an example is kept at this size, of the box grown by KEPT_MARGIN, for the training to shift and scale
KEPT_MARGIN = 0.5
WIDTHS = (24, 40, 64, 96)


def probe(video):
    out = subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                                   "stream=width,height", "-of", "csv=p=0", video], text=True)
    w, h = out.strip().split(",")[:2]
    return int(w), int(h)


def frames(video, w, h):
    dec = subprocess.Popen(["ffmpeg", "-v", "error", "-i", video, "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                           stdout=subprocess.PIPE, bufsize=1 << 20)
    while True:
        raw = dec.stdout.read(w * h * 3)
        if len(raw) < w * h * 3:
            break
        yield np.frombuffer(raw, dtype=np.uint8).reshape(h, w, 3)
    dec.wait()


def crop(picture, l, t, r, b, margin, size):
    """The box grown by [margin] and squeezed to [size] square, as the phone cuts it (VehicleOutlines.kt)."""
    h, w = picture.shape[:2]
    gx, gy = (r - l) * margin, (b - t) * margin
    xs = np.clip(((l - gx) + (np.arange(size) + 0.5) / size * (r - l + 2 * gx)).astype(int), 0, w - 1)
    ys = np.clip(((t - gy) + (np.arange(size) + 0.5) / size * (b - t + 2 * gy)).astype(int), 0, h - 1)
    return picture[ys][:, xs]


def teach(root, weights, out, every=6):
    import torch
    from segment_anything import SamPredictor, sam_model_registry
    sam = sam_model_registry["vit_b"](checkpoint=weights).cuda().eval()
    predictor = SamPredictor(sam)
    images, masks, clips = [], [], []
    for c, d in enumerate(sorted(glob.glob(os.path.join(root, "*", "det.jsonl")))):
        video = os.path.join(os.path.dirname(d), "clip.mp4")
        w, h = probe(video)
        found = {}
        for line in open(d):
            j = json.loads(line)
            found[j["frame"]] = j["boxes"]
        kept = 0
        for n, frame in enumerate(frames(video, w, h)):
            if n % every:
                continue
            boxes = []
            for l, t, r, b, kind, score, *_ in sorted(found.get(n, []), key=lambda x: -x[5]):
                box = np.array([l * w, t * h, r * w, b * h])
                if int(kind) not in VEHICLES or score < 0.3 or box[2] - box[0] < 28 or box[3] - box[1] < 20:
                    continue
                # (The same vehicle in the frame's other look: the surer box has it.)
                if any(iou(box, o) > 0.6 for o in boxes):
                    continue
                boxes.append(box)
            if not boxes:
                continue
            predictor.set_image(frame)
            tb = torch.tensor(np.array(boxes), dtype=torch.float32, device="cuda")
            with torch.no_grad():
                m, sure, _ = predictor.predict_torch(None, None, boxes=predictor.transform.apply_boxes_torch(tb, frame.shape[:2]), multimask_output=False)
            m = m[:, 0].cpu().numpy()
            for box, mask, s in zip(boxes, m, sure[:, 0].cpu().numpy()):
                l, t, r, b = (int(v) for v in box)
                inside = mask[t:b, l:r].mean() if b > t and r > l else 0
                # Not an example: the teacher unsure, the box nearly empty or one flat block, or most of the outline outside it.
                if s < 0.85 or not 0.35 < inside < 0.97 or mask[t:b, l:r].sum() < 0.8 * mask.sum():
                    continue
                images.append(crop(frame, *box, KEPT_MARGIN, KEPT))
                masks.append(crop(mask, *box, KEPT_MARGIN, KEPT))
                clips.append(c)
                kept += 1
        print(f"{os.path.dirname(d)}: {kept} examples", file=sys.stderr)
    np.savez_compressed(out, images=np.array(images), masks=np.array(masks), clips=np.array(clips))


def look(drive, model):
    import base64
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model_path=model)
    it.allocate_tensors()
    inp, outp = it.get_input_details()[0]["index"], it.get_output_details()[0]["index"]
    video = os.path.join(drive, "clip.mp4")
    w, h = probe(video)
    found = {}
    for line in open(os.path.join(drive, "det.jsonl")):
        j = json.loads(line)
        found[j["frame"]] = j["boxes"]
    with open(os.path.join(drive, "clip.outlines"), "w") as out:
        for n, frame in enumerate(frames(video, w, h)):
            row = []
            for l, t, r, b, kind, score, *_ in found.get(n, []):
                if int(kind) not in VEHICLES or score < 0.3 or (r - l) * w < 24:
                    continue
                it.set_tensor(inp, (crop(frame, l * w, t * h, r * w, b * h, MARGIN, SIZE).astype(np.float32) / 255)[None])
                it.invoke()
                mask = np.clip(np.rint(it.get_tensor(outp)[0, :, :, 0] * 255), 0, 255).astype(np.uint8)
                row.append([l, t, r, b, base64.b64encode(mask.tobytes()).decode()])
            if row:
                out.write(json.dumps({"frame": n, "outlines": row}) + "\n")


def iou(a, b):
    w = min(a[2], b[2]) - max(a[0], b[0])
    h = min(a[3], b[3]) - max(a[1], b[1])
    if w <= 0 or h <= 0:
        return 0
    return w * h / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - w * h)


def net():
    import torch
    from torch import nn
    import torch.nn.functional as F

    class Outline(nn.Module):
        """Three steps down, two back up beside what was seen on the way down. NCHW here, the phone's NHWC on export."""
        def __init__(self):
            super().__init__()
            a, b, c, d = WIDTHS
            self.d1, self.d2, self.d3 = nn.Conv2d(3, a, 3, 2), nn.Conv2d(a, b, 3, 2), nn.Conv2d(b, c, 3, 2)
            self.mid = nn.Conv2d(c, d, 3, padding=1)
            self.u2, self.u1 = nn.Conv2d(d + b, b, 3, padding=1), nn.Conv2d(b + a, a, 3, padding=1)
            self.head = nn.Conv2d(a, 1, 1)

        def forward(self, x):
            # A step down pads right and below only, as TFLite's SAME does for an even size.
            down = lambda conv, v: F.relu(conv(F.pad(v, (0, 1, 0, 1))))
            x1 = down(self.d1, x)
            x2 = down(self.d2, x1)
            x3 = F.relu(self.mid(down(self.d3, x2)))
            y = F.relu(self.u2(torch.cat([F.interpolate(x3, scale_factor=2), x2], 1)))
            y = F.relu(self.u1(torch.cat([F.interpolate(y, scale_factor=2), x1], 1)))
            return self.head(y)

    return Outline()


def train(examples, out, epochs=70):
    import torch
    import torch.nn.functional as F
    data = np.load(examples)
    clips = data["clips"]
    # Two drives are kept aside to mark the model on.
    aside = np.isin(clips, np.unique(clips)[-2:])
    images = torch.tensor(data["images"]).cuda().permute(0, 3, 1, 2).float() / 255
    masks = torch.tensor(data["masks"]).cuda().float()[:, None]
    model = net().cuda()
    opt = torch.optim.AdamW(model.parameters(), 2e-3, weight_decay=1e-4)
    steps = epochs * (int((~aside).sum()) // 256 + 1)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, 4e-3, total_steps=steps)

    def cut(idx, jitter):
        """Each example's box as the phone would cut it, shifted and scaled a little as the detector's boxes are."""
        n = len(idx)
        rnd = lambda s: (torch.rand(n, device="cuda") * 2 - 1) * s * jitter
        # The kept picture spans the box grown by KEPT_MARGIN; the phone's cut, by MARGIN.
        scale = (1 + 2 * MARGIN) / (1 + 2 * KEPT_MARGIN)
        sx, sy = scale * (1 + rnd(0.12)), scale * (1 + rnd(0.12))
        flip = torch.where(torch.rand(n, device="cuda") < 0.5 * jitter, -1.0, 1.0)
        theta = torch.zeros(n, 2, 3, device="cuda")
        theta[:, 0, 0], theta[:, 1, 1] = sx * flip, sy
        theta[:, 0, 2], theta[:, 1, 2] = rnd(0.08), rnd(0.08)
        x = F.grid_sample(images[idx], F.affine_grid(theta, (n, 3, SIZE, SIZE), align_corners=False), padding_mode="border", align_corners=False)
        y = F.grid_sample(masks[idx], F.affine_grid(theta, (n, 1, OUT, OUT), align_corners=False), padding_mode="border", align_corners=False)
        if jitter:
            # Dusk and glare: brighter, darker, flatter.
            gain = 1 + rnd(0.35)[:, None, None, None]
            x = ((x - 0.5) * (1 + rnd(0.25)[:, None, None, None]) + 0.5) * gain
            x = x.clamp(0, 1)
        return x, y

    def marks(idx):
        model.eval()
        with torch.no_grad():
            x, y = cut(idx, 0)
            p = torch.sigmoid(model(x)) > 0.5
            y = y > 0.5
            got = ((p & y).sum((1, 2, 3)) / (p | y).sum((1, 2, 3)).clamp(min=1)).mean().item()
            # What the HUD drew before: the box, whole.
            box = torch.zeros_like(y)
            e = round(OUT * MARGIN / (1 + 2 * MARGIN))
            box[:, :, e:OUT - e, e:OUT - e] = True
            was = ((box & y).sum((1, 2, 3)) / (box | y).sum((1, 2, 3)).clamp(min=1)).mean().item()
        model.train()
        return got, was

    tr = torch.tensor(np.flatnonzero(~aside)).cuda()
    va = torch.tensor(np.flatnonzero(aside)).cuda()
    print(f"{len(tr)} examples to learn from, {len(va)} kept aside", file=sys.stderr)
    for epoch in range(epochs):
        for batch in tr[torch.randperm(len(tr), device="cuda")].split(256):
            x, y = cut(batch, 1)
            logit = model(x)
            p = torch.sigmoid(logit)
            dice = 1 - (2 * (p * y).sum((1, 2, 3)) + 1) / (p.sum((1, 2, 3)) + y.sum((1, 2, 3)) + 1)
            loss = F.binary_cross_entropy_with_logits(logit, y) + dice.mean()
            opt.zero_grad()
            loss.backward()
            opt.step()
            sched.step()
        if epoch % 5 == 4 or epoch == epochs - 1:
            got, was = marks(va)
            print(f"epoch {epoch + 1}: loss {loss.item():.3f}, overlap with the teacher aside {got:.3f} (the box alone {was:.3f})", file=sys.stderr)
    torch.save(model.state_dict(), out)


def export(weights, out):
    """Written straight into TFLite's own format: seven convolutions need no converter."""
    import torch
    from ai_edge_litert import schema_py_generated as fb
    import flatbuffers
    model = net()
    model.load_state_dict(torch.load(weights, map_location="cpu", weights_only=True))
    model.eval()

    buffers, tensors, ops, codes = [fb.BufferT()], [], [], []

    def tensor(name, shape, values=None):
        t = fb.TensorT()
        t.name, t.shape, t.type = name, list(shape), fb.TensorType.FLOAT32
        if values is None:
            t.buffer = 0
        else:
            b = fb.BufferT()
            b.data = np.frombuffer(np.ascontiguousarray(values, dtype=np.dtype(np.int32 if values.dtype.kind == "i" else np.float32)).tobytes(), dtype=np.uint8)
            if values.dtype.kind == "i":
                t.type = fb.TensorType.INT32
            buffers.append(b)
            t.buffer = len(buffers) - 1
        tensors.append(t)
        return len(tensors) - 1

    def op(code, inputs, shape, options_type=0, options=None):
        if code not in codes:
            codes.append(code)
        o = fb.OperatorT()
        o.opcodeIndex, o.inputs = codes.index(code), inputs
        o.outputs = [tensor(f"t{len(tensors)}", shape)]
        o.builtinOptionsType, o.builtinOptions = options_type, options
        ops.append(o)
        return o.outputs[0]

    def conv(x, layer, size, stride, relu=True):
        w = layer.weight.detach().numpy().transpose(0, 2, 3, 1)  # OIHW to TFLite's OHWI
        c = fb.Conv2DOptionsT()
        c.padding, c.strideW, c.strideH = fb.Padding.SAME, stride, stride
        c.dilationWFactor = c.dilationHFactor = 1
        c.fusedActivationFunction = fb.ActivationFunctionType.RELU if relu else fb.ActivationFunctionType.NONE
        return op(fb.BuiltinOperator.CONV_2D, [x, tensor(f"w{len(tensors)}", w.shape, w), tensor(f"b{len(tensors)}", [w.shape[0]], layer.bias.detach().numpy())],
                  [1, size, size, w.shape[0]], fb.BuiltinOptions.Conv2DOptions, c)

    def up(x, size, depth):
        r = fb.ResizeNearestNeighborOptionsT()
        return op(fb.BuiltinOperator.RESIZE_NEAREST_NEIGHBOR, [x, tensor(f"s{len(tensors)}", [2], np.array([size, size], dtype=np.int32))], [1, size, size, depth],
                  fb.BuiltinOptions.ResizeNearestNeighborOptions, r)

    def cat(a, b, size, depth):
        c = fb.ConcatenationOptionsT()
        c.axis = 3
        return op(fb.BuiltinOperator.CONCATENATION, [a, b], [1, size, size, depth], fb.BuiltinOptions.ConcatenationOptions, c)

    a, b, c, d = WIDTHS
    x = tensor("picture", [1, SIZE, SIZE, 3])
    x1 = conv(x, model.d1, 32, 2)
    x2 = conv(x1, model.d2, 16, 2)
    x3 = conv(conv(x2, model.d3, 8, 2), model.mid, 8, 1)
    y = conv(cat(up(x3, 16, d), x2, 16, d + b), model.u2, 16, 1)
    y = conv(cat(up(y, 32, b), x1, 32, b + a), model.u1, 32, 1)
    y = op(fb.BuiltinOperator.LOGISTIC, [conv(y, model.head, 32, 1, relu=False)], [1, OUT, OUT, 1])
    tensors[y].name = "vehicle"

    g = fb.SubGraphT()
    g.tensors, g.operators, g.inputs, g.outputs, g.name = tensors, ops, [x], [y], "outline"
    m = fb.ModelT()
    m.version, m.subgraphs, m.buffers, m.description = 3, [g], buffers, "Dashwheel vehicle outline"
    m.operatorCodes = []
    for code in codes:
        oc = fb.OperatorCodeT()
        oc.builtinCode, oc.deprecatedBuiltinCode, oc.version = code, code, 1
        m.operatorCodes.append(oc)
    builder = flatbuffers.Builder(1 << 20)
    builder.Finish(m.Pack(builder), b"TFL3")
    with open(out, "wb") as f:
        f.write(builder.Output())

    # The file must say what PyTorch says.
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model_path=out)
    it.allocate_tensors()
    worst = 0
    rng = np.random.default_rng(0)
    for _ in range(8):
        p = rng.random((1, SIZE, SIZE, 3), dtype=np.float32)
        it.set_tensor(it.get_input_details()[0]["index"], p)
        it.invoke()
        ours = it.get_tensor(it.get_output_details()[0]["index"])[0, :, :, 0]
        with torch.no_grad():
            theirs = torch.sigmoid(model(torch.tensor(p).permute(0, 3, 1, 2)))[0, 0].numpy()
        worst = max(worst, float(np.abs(ours - theirs).max()))
    print(f"{os.path.getsize(out)} bytes; furthest from PyTorch {worst:.2e}", file=sys.stderr)
    assert worst < 1e-4, "the TFLite file does not agree with PyTorch"


if __name__ == "__main__":
    {"teach": teach, "train": train, "export": export, "look": look}[sys.argv[1]](*sys.argv[2:])
