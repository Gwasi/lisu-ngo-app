# Lisu Ngo for Android

Translates English to Lisu (Fraser script) on the phone. The weights are inside the
APK, so translation needs no network; the camera is for reading a page of Lisu, and
the network is only for sending a correction to the editors' review queue.

`lisukit` is the logic -- ByT5 byte tokenizer, the text rules, number spelling, the
quotative and new-word checks, chat storage, the theme palettes and the Lisu keyboard
layout -- with no Android dependency, so its tests run on a JVM in seconds. `app` is
everything that needs an Android API: Compose screens, camera and OCR, ONNX Runtime,
file paths.

## What this repository is not

It is the Android app only. The training project that produced the model -- the
corpus, the Python pipeline, the iOS app -- is not here, and two things follow from
that:

- **The ONNX graphs are not committed.** `app/src/main/assets/model/*.onnx` is 416 MB
  and 158 MB of derived weights, beyond what git should carry. They are exported by
  `mlx/export_onnx_android.py --checkpoint checkpoints_words_r35/best` in that other
  project. The app refuses to load graphs whose digests do not match
  `app/src/main/assets/model/model-manifest.json`, so a missing or wrong graph fails at
  startup and names the file it expected instead of translating badly. The prebuilt APK
  on the Releases page has the graphs inside it.
- **`:lisukit:test` needs fixtures from that project.** A few parity tests read recorded
  Python output and corpus files by walking up to a repository that has `data/` and
  `ios/`. Cloned on its own, this repository has neither, and those tests stop with that
  message rather than passing vacuously. The app itself builds and runs regardless.

## Toolchain

`setup_toolchain.sh` installs a JDK 17, the Android command line tools with the
platform and build tools, an ARM64 system image, and Gradle 8.11.1 into `~/tools`.
Homebrew is used if present, and is not required.

## Building

```sh
JAVA_HOME=~/tools/jdk17/Contents/Home ~/tools/gradle-8.11.1/bin/gradle :app:assembleDebug
bash stamp_build.sh   # writes build_number.txt, which becomes versionName
```

`local.properties` (the SDK path) and `build_number.txt` are untracked on purpose: one
names a machine, the other changes on every build for reasons that are not a source
change. Without a `local.properties`, point Gradle at the SDK with
`ANDROID_HOME=$HOME/Library/Android/sdk`.

## Signing

Release signing reads an untracked `keystore.properties` (`storeFile`, `storePassword`,
`keyAlias`, `keyPassword`). With no keystore the release build still compiles and falls
back to the debug key, because a missing key should not look like a broken app.
Generate one with `keytool` and keep it: Android refuses to install a new build over an
installed one when the signing keys differ.

## Running it

```sh
./emulator.sh start
./emulator.sh install app/build/outputs/apk/debug/app-debug.apk
./emulator.sh selftest   # the shipped app runs its own suite and writes a report
```

`selftest` checks the graphs that actually got packaged and the themes a user switches
between, rather than a stub model under instrumentation, so a wrong APK cannot pass it.
`MODEL.md` records why the shipped graphs are fp16 rather than int8: int8 changes the
generated Lisu, and that was measured, not assumed.

## Licence

Apache-2.0 -- `LICENSE`, with the attribution in `NOTICE.txt`. That is the licence of
`google/byt5-small`, and the weights this app ships are a derivative of it: fine-tuned
on Lisu data, then exported to ONNX. Apache-2.0 lets you use, modify and redistribute
that, commercially, provided the licence text and the attribution travel with the work
-- which is why the packaged APK carries its own copy at
`app/src/main/assets/model/LICENSE-Apache-2.0.txt` instead of only pointing at a URL.

The training corpus is not under Apache-2.0 and is not distributed here. Its
provenance is not fully recorded, so a model rebuilt from it is not something you can
publish.
