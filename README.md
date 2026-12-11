# Lisu Ngo for Android

Translates English to Lisu (Fraser script) on the phone. The weights are inside the
APK, so translation needs no network; the camera is for reading a page of English, and
the network is only for sending a correction to the editors' review queue.

[docs/TUTORIAL.md](docs/TUTORIAL.md) walks through every screen with screenshots.

`android/lisukit` is the logic -- ByT5 byte tokenizer, the text rules, number
spelling, the quotative and new-word checks, chat storage, the theme palettes and the
Lisu keyboard layout -- with no Android dependency, so its tests run on a JVM in
seconds. `android/app` is everything that needs an Android API: Compose screens,
camera and OCR, ONNX Runtime, file paths.

## Toolchain

`android/setup_toolchain.sh` installs a JDK 17, the Android command line tools with
the platform and build tools, an ARM64 system image, and Gradle 8.11.1 into `~/tools`.
Homebrew is not required; it is used if present.

## Building

```sh
cd android
JAVA_HOME=~/tools/jdk17/Contents/Home ~/tools/gradle-8.11.1/bin/gradle :lisukit:test
JAVA_HOME=~/tools/jdk17/Contents/Home ~/tools/gradle-8.11.1/bin/gradle :app:assembleDebug
bash stamp_build.sh   # writes build_number.txt, which becomes versionName
```

`local.properties` (the SDK path) and `build_number.txt` are untracked on purpose: one
names a machine, the other changes on every build for reasons that are not a source
change.

## The model is not in this repository

`app/src/main/assets/model/*.onnx` is 416 MB and 158 MB of derived weights, beyond
what git should carry. Regenerate them from the training checkpoint:

```sh
mlx/export_onnx_android.py --checkpoint checkpoints_words_r35/best --quantize fp16
```

The `--quantize fp16` flag is not optional decoration: the script's default (`perchannel`, an
int8-family variant) was measured in `MODEL.md` to change the generated Lisu, and the app's own
gold rows drop from 24/24 to 1/24 under it. Omitting the flag ships a broken translation.
The script also deletes the whole assets directory at the start of every run without re-adding
`NOTICE.txt` and `LICENSE-Apache-2.0.txt`; restore them afterwards with
`git checkout -- android/app/src/main/assets/model/`.

The app refuses to load graphs whose digests do not match
`app/src/main/assets/model/model-manifest.json`, so an uncommitted graph cannot be
silently wrong: it fails at startup and says which file it expected. `MODEL.md`
records why the shipped graphs are fp16 rather than int8 -- int8 changes the
generated Lisu, and that was measured, not assumed.

## The unsure badge

An answer can carry one line under its bubble: "⚠ unsure answer — check it" or
"✓ model confident". It is the model's own uncertainty -- the log-probability of
every byte it chose while decoding, recorded by LisuKit's decode loop -- read
against a threshold that was validated on verses the model never trained on
(`grammar/confidence.py` on the Python side measures which of the model's own
numbers separate wrong answers from right ones, at which cut, with what precision
and recall). Answers shorter than the calibration band, and answers measured
against a threshold that belongs to a different checkpoint, get no badge at all:
the meter stays silent rather than cry wolf or lie.

The threshold ships as `app/src/main/assets/model/confidence-threshold.json`, an
unchanged copy of `logs/confidence_threshold.json`, and it is applied only when
its `checkpoint` path and its first sixteen hex digits of sha256 match
`model-manifest.json` -- the same record the graphs' digests are verified
against. A re-export without a re-validation therefore cannot put a stale badge
on new answers. The rules themselves are `ConfidenceVerdict` in LisuKit, tested
against the real threshold file in `ConfidenceTest`. Like `NOTICE.txt` in that
directory, the file is deleted by `mlx/export_onnx_android.py` on every run and
has to be copied back afterwards.

## Signing

Release signing reads an untracked `android/keystore.properties` (`storeFile`,
`storePassword`, `keyAlias`, `keyPassword`). With no keystore the release build still
compiles and falls back to the debug key, because a missing key should not look like a
broken app. Generate one with `keytool`; keep it, because Android refuses to install a
new build over an installed one when the signing keys differ.

## Running it

```sh
android/emulator.sh start
android/emulator.sh install android/app/build/outputs/apk/debug/app-debug.apk
android/emulator.sh selftest     # the shipped app runs its own suite and writes a report
```

`selftest` checks the graphs that actually got packaged and the themes a user switches
between, rather than a stub model under instrumentation, so a wrong APK cannot pass it.

## Licence

Apache-2.0 -- `LICENSE`, with the attribution in `NOTICE.txt`. That is the licence of
`google/byt5-small`, and the weights this app ships are a derivative of it: fine-tuned
on Lisu data and exported to ONNX. Apache-2.0 lets you use, modify and redistribute
that, commercially, as long as the licence text and the attribution travel with the
work -- which is why the packaged app carries its own copy at
`app/src/main/assets/model/LICENSE-Apache-2.0.txt` rather than only pointing at a URL.

The training corpus is not under Apache-2.0 and is not distributed here. Its
provenance is not fully recorded, so rebuilding the model from it produces something
you cannot publish.

