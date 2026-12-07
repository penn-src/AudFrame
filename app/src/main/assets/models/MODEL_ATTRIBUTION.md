# Model Attribution — Silero VAD

- **Model Name**: Silero VAD (`silero_vad.onnx`)
- **Upstream Repository**: https://github.com/snakers4/silero-vad
- **Release Tag / Version**: `v5.1.2`
- **Source File Path**: `src/silero_vad/data/silero_vad.onnx`
- **File Size**: `2,327,524` bytes (~2.22 MiB)
- **SHA-256**: `2623A2953F6FF3D2C1E61740C6CDB7168133479B267DFEF114A4A3CC5BDD788F`
- **ONNX Metadata**:
  - `ir_version`: `8`
  - `producer_name`: `spox`
  - `opset_import`: `ai.onnx` v16

## Verified Tensor Signatures (16 kHz Streaming)

| Direction | Name | Element Type | Graph Shape | Runtime Shape (16 kHz, batch=1) | Notes |
| --- | --- | --- | --- | --- | --- |
| Input | `input` | `float32` | `[batch, samples]` | `[1, 576]` | 64-sample trailing context + 512-sample frame (32 ms) |
| Input | `state` | `float32` | `[2, batch, 128]` | `[2, 1, 128]` | Combined recurrent hidden state carried across frames |
| Input | `sr` | `int64` | `[]` (scalar) | `[]` (`16000L`) | Audio sample rate in Hz |
| Output | `output` | `float32` | `[batch, 1]` | `[1, 1]` | Speech probability in `[0.0, 1.0]` |
| Output | `stateN` | `float32` | `[2, batch, 128]` | `[2, 1, 128]` | Updated hidden state for the next frame |

## License

MIT License

Copyright (c) 2020-present Silero Team

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
