#!/usr/bin/env python3
"""The facing network the companion ships (companion/src/main/assets/vehicle_facing.tflite): which end of itself a
vehicle shows, its front, its tail or its side, from the 40 x 40 picture of its box with a small margin. Four
convolutions, 137,000 weights.

Taught on the Vehicle Orientation Dataset (sekilab, University of Tokyo, MIT licence; its part 5: 61,000 vehicles
named front, back or side) and on our own recorded drives, where hindsight names a vehicle's end (one that came
showed its front, one that drove the car's way its tail). On drives it was not taught on it named 91 % of fronts
and 93 % of tails, 97 % and 95 % of those it was sure of; the lamps' colours had named 4 % and 45 %.

The teaching itself is in facing/, run from the folder of recorded drives (vod_crops.py, facing_data.py,
facing_train2.py --save facing.pt); this writes its weights out for the phone:

  python -I facing_model.py export facing.pt vehicle_facing.tflite

Needs: pip install torch ai-edge-litert numpy
"""
import os, sys
import numpy as np

SIDE = 40
# The share of its box's width and height added on each side of a vehicle's picture (facing_data.py, VehicleFacing.kt).
MARGIN = 0.08
CLASSES = ["front", "tail", "side"]


def net():
    import torch.nn as nn
    c = lambda i, o: nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU())
    return nn.Sequential(c(3, 24), nn.MaxPool2d(2), c(24, 48), nn.MaxPool2d(2), c(48, 96), nn.MaxPool2d(2), c(96, 96),
                         nn.AdaptiveAvgPool2d(1), nn.Flatten(), nn.Dropout(0.3), nn.Linear(96, 3))


def export(weights, out):
    """Written straight into TFLite's own format, as outlines_model.py's: four convolutions need no converter."""
    import torch
    from ai_edge_litert import schema_py_generated as fb
    import flatbuffers
    model = net()
    model.load_state_dict(torch.load(weights, map_location="cpu", weights_only=True))
    model.eval()
    buffers, tensors, ops, codes = [fb.BufferT()], [], [], []

    def tensor(name, shape, values=None):
        t = fb.TensorT()
        t.name, t.shape, t.type, t.buffer = name, list(shape), fb.TensorType.FLOAT32, 0
        if values is not None:
            b = fb.BufferT()
            b.data = np.frombuffer(np.ascontiguousarray(values, dtype=np.float32).tobytes(), dtype=np.uint8)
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

    def conv(x, block, size):
        layer, bn = block[0], block[1]
        # The normalisation folded into the convolution: one multiply and one add a channel.
        k = (bn.weight / torch.sqrt(bn.running_var + bn.eps)).detach()
        w = (layer.weight.detach() * k[:, None, None, None]).numpy().transpose(0, 2, 3, 1)  # OIHW to TFLite's OHWI
        b = ((layer.bias.detach() - bn.running_mean) * k + bn.bias.detach()).numpy()
        c = fb.Conv2DOptionsT()
        c.padding, c.strideW, c.strideH = fb.Padding.SAME, 1, 1
        c.dilationWFactor = c.dilationHFactor = 1
        c.fusedActivationFunction = fb.ActivationFunctionType.RELU
        return op(fb.BuiltinOperator.CONV_2D, [x, tensor(f"w{len(tensors)}", w.shape, w), tensor(f"b{len(tensors)}", [w.shape[0]], b)],
                  [1, size, size, w.shape[0]], fb.BuiltinOptions.Conv2DOptions, c)

    def pool(x, code, size, depth, by):
        p = fb.Pool2DOptionsT()
        p.padding, p.strideW, p.strideH, p.filterWidth, p.filterHeight = fb.Padding.VALID, by, by, by, by
        p.fusedActivationFunction = fb.ActivationFunctionType.NONE
        return op(code, [x], [1, size, size, depth], fb.BuiltinOptions.Pool2DOptions, p)

    x = tensor("picture", [1, SIDE, SIDE, 3])
    y = pool(conv(x, model[0], 40), fb.BuiltinOperator.MAX_POOL_2D, 20, 24, 2)
    y = pool(conv(y, model[2], 20), fb.BuiltinOperator.MAX_POOL_2D, 10, 48, 2)
    y = pool(conv(y, model[4], 10), fb.BuiltinOperator.MAX_POOL_2D, 5, 96, 2)
    y = pool(conv(y, model[6], 5), fb.BuiltinOperator.AVERAGE_POOL_2D, 1, 96, 5)
    f = fb.FullyConnectedOptionsT()
    f.fusedActivationFunction = fb.ActivationFunctionType.NONE
    last = model[10]
    y = op(fb.BuiltinOperator.FULLY_CONNECTED, [y, tensor("fw", [3, 96], last.weight.detach().numpy()), tensor("fb", [3], last.bias.detach().numpy())], [1, 3],
           fb.BuiltinOptions.FullyConnectedOptions, f)
    s = fb.SoftmaxOptionsT()
    s.beta = 1.0
    y = op(fb.BuiltinOperator.SOFTMAX, [y], [1, 3], fb.BuiltinOptions.SoftmaxOptions, s)
    tensors[y].name = "facing"

    g = fb.SubGraphT()
    g.tensors, g.operators, g.inputs, g.outputs, g.name = tensors, ops, [x], [y], "facing"
    m = fb.ModelT()
    m.version, m.subgraphs, m.buffers, m.description = 3, [g], buffers, "Dashwheel vehicle facing: " + ", ".join(CLASSES)
    m.operatorCodes = []
    for code in codes:
        oc = fb.OperatorCodeT()
        oc.builtinCode, oc.deprecatedBuiltinCode, oc.version = code, code, 1
        m.operatorCodes.append(oc)
    builder = flatbuffers.Builder(1 << 20)
    builder.Finish(m.Pack(builder), b"TFL3")
    with open(out, "wb") as fh:
        fh.write(builder.Output())

    # The file must say what PyTorch says.
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model_path=out)
    it.allocate_tensors()
    worst = 0
    rng = np.random.default_rng(0)
    for _ in range(8):
        p = rng.random((1, SIDE, SIDE, 3), dtype=np.float32)
        it.set_tensor(it.get_input_details()[0]["index"], p)
        it.invoke()
        ours = it.get_tensor(it.get_output_details()[0]["index"])[0]
        with torch.no_grad():
            theirs = torch.softmax(model(torch.tensor(p).permute(0, 3, 1, 2)), 1)[0].numpy()
        worst = max(worst, float(np.abs(ours - theirs).max()))
    print(f"{os.path.getsize(out)} bytes; furthest from PyTorch {worst:.2e}", file=sys.stderr)
    assert worst < 1e-4, "the TFLite file does not agree with PyTorch"


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "export":
        export(sys.argv[2], sys.argv[3])
    else:
        sys.exit(__doc__)
