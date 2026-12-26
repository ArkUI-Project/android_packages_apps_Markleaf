# Bundled Android libraries (Gradle dependencies)

These libraries are linked into Markleaf.apk by Gradle. Their licence texts are
the standard Apache License 2.0 (full text: Markleaf-Apache-2.0.txt) unless noted.

| Library | Version | License | Upstream |
|---|---|---|---|
| Kotlin standard library | 2.x | Apache-2.0 | https://github.com/JetBrains/kotlin |
| kotlinx.coroutines | 1.x | Apache-2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| AndroidX (core, activity-compose, lifecycle, navigation-compose, room, datastore, biometric, documentfile, exifinterface, profileinstaller, tracing) | as in app/build.gradle.kts | Apache-2.0 | https://cs.android.com/androidx/platform/frameworks/support |
| Jetpack Compose (ui, foundation, runtime, material3 1.4.0, material-icons-extended, compose-bom 2024.12.01) | as in app/build.gradle.kts | Apache-2.0 | https://android.googlesource.com/platform/frameworks/support |
| Coil (coil-compose) | 2.6.0 | Apache-2.0 | https://github.com/coil-kt/coil |
| OkHttp / Okio (transitive via Coil) | as resolved | Apache-2.0 | https://square.github.io/okhttp/ |
| CommonMark (core + autolink, yaml-front-matter, footnotes, gfm-strikethrough, gfm-tables, task-list-items) | 0.30.0 | **BSD-2-Clause** (see CommonMark-BSD-2-Clause.txt) | https://github.com/commonmark/commonmark-java |

Test-only dependencies (JUnit, Mockito, Robolectric, Roborazzi, Espresso,
compose-ui-test) are not part of the distributed APK and are therefore not
listed here. The androidx.profileinstaller baseline profile is included under
Apache-2.0.

sherpa-onnx's `classes.jar` (Apache-2.0) and `libsherpa-onnx-jni.so`
(sherpa-onnx Apache-2.0 + ONNX Runtime MIT + eSpeak NG GPL-3.0) are covered in
../runtime/.
