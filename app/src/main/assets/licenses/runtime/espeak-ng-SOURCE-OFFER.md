# espeak-ng — source and build information (GPL-3.0)

The prebuilt `libsherpa-onnx-jni.so` bundled in this app is the official Android
JNI library of **sherpa-onnx v1.12.40**. That library statically links
**eSpeak NG** (GPL-3.0-or-later) for phonemisation, in addition to ONNX Runtime
(MIT) and sherpa-onnx itself (Apache-2.0). Ark笔记 only uses the ASR APIs, but
the distributed `.so` still contains the eSpeak NG code, so the GPL-3.0 licence
of eSpeak NG applies to that binary.

## Full licence text

`espeak-ng-GPL-3.0.txt` in this directory is the complete GNU General Public
License version 3 text.

## Corresponding source

- sherpa-onnx v1.12.40:
  https://github.com/k2-fsa/sherpa-onnx/tree/v1.12.40
- eSpeak NG (the submodule used by the sherpa-onnx TTS build):
  https://github.com/k2-fsa/sherpa-onnx/tree/v1.12.40/extern/espeak-ng
  and upstream: https://github.com/espeak-ng/espeak-ng
- Build scripts for the Android JNI library (CMake, `SHERPA_ONNX_ENABLE_TTS=ON`,
  Android NDK, arm64-v8a): https://github.com/k2-fsa/sherpa-onnx/tree/v1.12.40/scripts

## Written offer (GPL-3.0 §6)

For at least three years from the date this ROM build was distributed, the
ArkUI Project will provide the complete corresponding source code of the
sherpa-onnx / eSpeak NG build used for `libsherpa-onnx-jni.so` (including the
build scripts and any modifications) to any recipient who asks, on a medium
customarily used for software interchange, at no more than the cost of
physically performing the source distribution. Requests can be made through the
ArkUI Project's source/distribution channels.

## Planned simplification

Ark笔记 does not use TTS, so a future release may ship an ASR-only build of
sherpa-onnx (without eSpeak NG) for this app. That would remove this binary
from GPL-3.0 scope; the licence files above remain accurate until then.
