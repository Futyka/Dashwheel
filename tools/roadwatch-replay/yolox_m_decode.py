# YOLOX's own ONNX (BGR 0-255 in, 85 raw values per cell out) -> RGB 0-255 in, and Qualcomm's outputs:
# boxes [1,8400,4] x0 y0 x1 y1 in pixels, scores [1,8400], class_idx [1,8400].
import sys
import numpy as np
import onnx
from onnx import helper as h, numpy_helper as nh, TensorProto as T

m = onnx.load(sys.argv[1])
g = m.graph
old_in = g.input[0].name
g.input.remove(g.input[0])
g.input.insert(0, h.make_tensor_value_info("image", T.FLOAT, [1, 3, 640, 640]))
grid = []
for s in (8, 16, 32):
    n = 640 // s
    ys, xs = np.mgrid[0:n, 0:n]
    grid.append(np.stack([xs.ravel(), ys.ravel()], 1))
gxy = np.concatenate(grid)[None].astype(np.float32)
stride = np.concatenate([np.full(((640 // s) ** 2, 1), s, np.float32) for s in (8, 16, 32)])[None]
def c(name, arr): g.initializer.append(nh.from_array(np.asarray(arr), name)); return name
c("bgr", np.array([2, 1, 0], np.int64)); c("gxy", gxy); c("stride", stride); c("half", np.array(0.5, np.float32))
for nm, a in {"s0": [0], "s2": [2], "s4": [4], "s5": [5], "s85": [85], "ax2": [2]}.items(): c(nm, np.array(a, np.int64))
out = g.output[0].name
g.output.remove(g.output[0])
g.node.insert(0, h.make_node("Gather", ["image", "bgr"], [old_in], axis=1))
opset = next(o.version for o in m.opset_import if o.domain in ("", "ai.onnx"))
print("opset", opset)
nodes = [
    h.make_node("Slice", [out, "s0", "s2", "ax2"], ["xy"]),
    h.make_node("Slice", [out, "s2", "s4", "ax2"], ["wh"]),
    h.make_node("Slice", [out, "s4", "s5", "ax2"], ["obj"]),
    h.make_node("Slice", [out, "s5", "s85", "ax2"], ["cls"]),
    h.make_node("Add", ["xy", "gxy"], ["xyg"]), h.make_node("Mul", ["xyg", "stride"], ["cxy"]),
    h.make_node("Exp", ["wh"], ["ewh"]), h.make_node("Mul", ["ewh", "stride"], ["pwh"]), h.make_node("Mul", ["pwh", "half"], ["hwh"]),
    h.make_node("Sub", ["cxy", "hwh"], ["p0"]), h.make_node("Add", ["cxy", "hwh"], ["p1"]),
    h.make_node("Concat", ["p0", "p1"], ["boxes"], axis=2),
    h.make_node("ReduceMax", ["cls", "ax2"], ["cmax"], keepdims=0) if opset >= 18 else h.make_node("ReduceMax", ["cls"], ["cmax"], keepdims=0, axes=[2]),
    h.make_node("Squeeze", ["obj", "ax2"], ["obj1"]) if opset >= 13 else h.make_node("Squeeze", ["obj"], ["obj1"], axes=[2]),
    h.make_node("Mul", ["obj1", "cmax"], ["scores"]),
    h.make_node("ArgMax", ["cls"], ["cidx"], axis=2, keepdims=0),
    h.make_node("Cast", ["cidx"], ["class_idx"], to=T.INT32),
]
g.node.extend(nodes)
g.output.extend([h.make_tensor_value_info("boxes", T.FLOAT, [1, 8400, 4]), h.make_tensor_value_info("scores", T.FLOAT, [1, 8400]),
                 h.make_tensor_value_info("class_idx", T.INT32, [1, 8400])])
onnx.checker.check_model(m)
onnx.save(m, sys.argv[2])
# check against the raw model on a random picture
import onnxruntime as ort
x = np.random.randint(0, 255, (1, 3, 640, 640)).astype(np.float32)
raw = ort.InferenceSession(sys.argv[1]).run(None, {old_in: x[:, ::-1].copy()})[0][0]
b, sc, ci = ort.InferenceSession(sys.argv[2]).run(None, {"image": x})
i = int(sc[0].argmax())
print("score", sc[0, i], raw[i, 4] * raw[i, 5:].max(), "class", ci[0, i], raw[i, 5:].argmax(), "box", b[0, i])
