# Optional TensorFlow Lite Model Slot

Place a TensorFlow Lite feature-extractor model here named:

`feature_extractor.tflite`

Expected tensor format:
- Input: `[1, H, W, 3]` (`FLOAT32` normalized `[-1, 1]` or `UINT8` `[0, 255]`)
- Output: `[1, D]` embedding vector (e.g., MobileNetV3-Small / EfficientNet-Lite0 feature vector)

If no `.tflite` file is present, `EmbeddingExtractor` automatically uses the built-in 64-dim spatial color + edge descriptor so on-device few-shot training works immediately out of the box.
