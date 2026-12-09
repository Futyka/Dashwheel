# YOLOX-M for the NPU (`road_yolox_m.tflite`, in the `road-models-1` release; the app fetches it when the driver asks)

YOLOX-M (Apache 2.0) from YOLOX's own release, with its boxes read inside the model so it answers as
Qualcomm's YOLOX-S does (`boxes` x0 y0 x1 y1 in pixels, `scores`, `class_idx`), and RGB 0-255 in.

1. `yolox_m.onnx` from https://github.com/Megvii-BaseDetection/YOLOX/releases/tag/0.1.1rc0
   (sha256 21ff6cfdeb53b013bac2249599e55f00bff3cfdfdab37ed7a4620818c1d15b3f).
2. `python -I yolox_m_decode.py yolox_m.onnx yolox_m_dec.onnx` (onnx, onnxruntime): adds the decoding and checks
   it against the raw model.
3. `onnx2tf -i yolox_m_dec.onnx -o out -n` (onnx2tf 2.6.9, TensorFlow 2.22): `out/yolox_m_dec_float32.tflite` is
   the file (sha256 56aa542dc2db8aa384c753f0f0724ffecd4b1d99eb0d96ab18b60bea331e097a).

On an S25 the NPU runs it at half precision (QNN `HTP_PRECISION_FP16`): 385 of 386 steps, 15 ms in
`benchmark_model`, 22 ms through LiteRT 1.4.2's Java API.

Tried and not used:
- `*_float16.tflite` (half-precision weights): fails on the NPU under LiteRT 1.4.2 (`qnn_graph_execute` error 6000).
- 8-bit (`-oiqt`, calibrated with `yolox_m_calib.py` on 160 crops from clips): 6.7 ms, but invents boxes
  (7.4 vehicles a frame on a town clip against 2.5) and misses real ones.
- 16-bit activations: only part of it runs on the NPU, 14 s a frame.

`detect_yolox.py` runs any of these over a clip (`--unit 1` for this one's 0-255 input).
