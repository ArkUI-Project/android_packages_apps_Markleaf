# 许可证与第三方声明清单

本目录是 Ark笔记（Markleaf fork）的开源许可与第三方声明集中位置。所有文件同时打进 APK
（`app/src/main/assets/licenses/`），由应用内“设置 → 关于 → 开源 → 第三方许可”页面读取展示。
ROM 打包时 `heavy/` 下的文件同时复制到 `/product/etc/arkvoice/heavy/licenses/`。

## 组件清单

| 组件 | 许可证 | 文件 | 分发要求 |
|---|---|---|---|
| Markleaf（本 fork 基础）及其 ArkUI 修改 | Apache-2.0 | 根目录 `LICENSE`、`NOTICE`、`MODIFICATIONS.md`；`licenses/Markleaf-Apache-2.0.txt` | 随分发附许可证；修改过的源文件加显著修改声明；保留原版权/署名；不暗示官方背书 |
| sherpa-onnx v1.12.40（`classes.jar`、`libsherpa-onnx-jni.so`） | Apache-2.0 | `runtime/sherpa-onnx-LICENSE.txt`、`runtime/sherpa-onnx-NOTICE.txt` | 附许可与 NOTICE；源码 https://github.com/k2-fsa/sherpa-onnx/tree/v1.12.40 |
| ONNX Runtime（静态链接进 sherpa-onnx JNI） | MIT | `runtime/ONNX-Runtime-LICENSE.txt`、`runtime/ONNXRuntime-ThirdPartyNotices.txt` | 附 MIT 许可与第三方声明 |
| espeak-ng（静态包含于 sherpa-onnx 预编译库） | **GPL-3.0** | `runtime/espeak-ng-GPL-3.0.txt`、`runtime/espeak-ng-SOURCE-OFFER.md` | 附 GPL-3.0 全文，并提供对应源码/构建信息与书面要约；ASR-only 重建后可移除 |
| SenseVoiceSmall（ONNX int8 权重） | FunASR Model License v1.1（非 OSI） | `heavy/SenseVoiceSmall-MODEL_LICENSE.md` | 附许可全文；注明作者与出处，保留 `SenseVoiceSmall` 名称；标明 ONNX int8 转换来源（许可页顶部固定展示署名） |
| Silero VAD（ONNX） | MIT | `heavy/Silero-VAD-LICENSE.txt` | 保留版权与许可声明 |
| Streaming Zipformer bilingual zh-en 2023-02-20（流式预览） | Apache-2.0 | `heavy/Streaming-Zipformer-NOTICE.txt` | 附许可与 NOTICE；模型来自 ArkVoice `models/stt`，不随本 APK 分发 |
| CommonMark 0.30.0 及扩展 | BSD-2-Clause | `dependencies/CommonMark-BSD-2-Clause.txt` | 附 BSD-2 全文与版权声明 |
| Kotlin / AndroidX / Jetpack Compose / Coil / OkHttp | Apache-2.0 | `dependencies/THIRD-PARTY-DEPENDENCIES.md`（全文见 `Markleaf-Apache-2.0.txt`） | 附许可与 NOTICE |

## 要点

1. **SenseVoice 不是 Apache-2.0**：是 FunASR 模型许可 v1.1，允许商用与量化/ONNX 分发，但必须署名、保留模型名并附许可文件；应用内许可页顶部固定展示其署名。
2. **espeak-ng 是 GPL-3.0**：当前复用的 sherpa-onnx 预编译 `.so` 静态包含 espeak-ng。`runtime/espeak-ng-SOURCE-OFFER.md` 给出对应源码、构建脚本与书面要约；后续可改为 ASR-only 的 sherpa-onnx 构建彻底移除。ArkVoice 同样使用该 `.so`（且用到 TTS），保留相同许可。
3. **已移除的组件**：pyannote/segmentation-3.0 与 3D-Speaker CAM++ 因原生崩溃已停用并从模型目录和许可清单删除（应用不再加载说话人分离或声纹）。
4. **Gradle 依赖**：主要直接依赖与许可见 `dependencies/THIRD-PARTY-DEPENDENCIES.md`；CommonMark 为 BSD-2-Clause，其余为 Apache-2.0。
5. 正式发版前请复核各上游模型卡与许可的最新版本；本目录不构成法律意见。
