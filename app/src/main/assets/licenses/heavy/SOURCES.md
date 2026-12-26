# 第三方模型来源与许可

本目录随重型 STT 模型一起分发（模型安装到 `/product/etc/arkvoice/heavy/`，本目录副本
安装到 `/product/etc/arkvoice/heavy/licenses/`，并保留在 APK 的 `assets/licenses/heavy/`）。

| 组件 | 用途 | 上游 / 文件 | 许可 | 分发要求 |
|---|---|---|---|---|
| **SenseVoiceSmall**（权重：`sense-voice-int8.onnx`、`tokens.txt`） | 会议转写（离线 ASR） | 原始权重：https://huggingface.co/FunAudioLLM/SenseVoiceSmall （ModelScope: `iic/SenseVoiceSmall`）。本项目使用 sherpa-onnx 导出的 ONNX int8 版本：https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17 | **FunASR Model Open Source License Agreement v1.1**（非 Apache-2.0），见 `SenseVoiceSmall-MODEL_LICENSE.md` | 必须附本许可全文及商用说明；必须注明出处/作者并保留 `SenseVoiceSmall` 名称；标明经过 ONNX int8 转换及来源 |
| **Silero VAD**（`silero_vad.onnx`） | 语音活动检测 | https://github.com/snakers4/silero-vad | MIT（见 `Silero-VAD-LICENSE.txt`） | 保留版权与许可声明 |
| **Streaming Zipformer bilingual zh-en 2023-02-20** | 实时预览（流式 STT） | https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20/tree/98590b7ed6443e77b714204da2757d75e1a642f4 | Apache-2.0（见 `Streaming-Zipformer-NOTICE.txt`） | 附许可与 NOTICE；文件与 ArkVoice `models/stt` 相同，运行时从 ArkVoice 安装目录读取，不随本 APK 分发 |

`heavy` 目录实际只安装 `sense-voice-int8.onnx`、`tokens.txt`、`silero_vad.onnx` 与
`SHA256SUMS`（见机器可读校验文件）。pyannote/segmentation-3.0 与 3D-Speaker CAM++
已因原生崩溃停用并删除（本应用不做说话人分离与声纹聚类）。

## 必须保留的 SenseVoice 署名（许可页顶部固定展示）

> SenseVoiceSmall by FunAudioLLM / FunASR, Alibaba Group.
> [Original model](https://huggingface.co/FunAudioLLM/SenseVoiceSmall) ·
> [FunASR Model License v1.1 and SenseVoiceSmall clarification](https://github.com/QwenAudio/SenseVoice/blob/main/MODEL_LICENSE.md)
