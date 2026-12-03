# Why the shipped Android graphs are fp16 and not int8

The weights are the same checkpoint the iOS app uses, `checkpoints_words_r35/best`, exported to
two ONNX graphs (encoder, decoder step with an explicit key/value cache) and run by
`onnxruntime-android` on the CPU. Precision was chosen by measurement, not by preference: a
quantization that changes the generated Lisu is a broken translation, and a smaller file is not
worth that.

What was measured, all 24 fixture sentences, greedy decoding, compared against the tokens the
shipped fp16 graphs produce on this runtime (`app/src/main/assets/parity/android_generation.json`):

| Variant | Exact rows against Android's own gold |
| --- | --- |
| fp16 weights, both graphs (**shipped**) | 24/24 |
| int8 encoder + fp16 decoder | 1/24 |
| int8 encoder + int8 decoder | 0/3 on the sampled rows |
| fp16 encoder + int8 decoder | 0/3 on the sampled rows |
| fp32 graphs (reference, not shipped) | encoder and decoder agree with PyTorch at 0.0 relative error |

The encoder half is where int8 does the damage: per-channel 8-bit weights change the very first
generated token, and from there the sentence diverges. The decoder half is worse still. The mixed
variant costs the whole 217 MB saving to lose 23 of 24 sentences, so it is not shipped. The
mixed export exists as a mode anyway -- `--quantize encoder-int8-fp16` in `mlx/export_onnx_android.py`
and `mlx/measure_int8_variant.py <dir>` -- so the claim can be re-measured rather than trusted.

Agreement with the *iOS* recording is a separate, weaker number, and the app reports it as notes
rather than failures: ONNX Runtime on a CPU rounds activations differently from MLX, and a byte-level
model turns a near-tie between two adjacent Lisu letters into a different letter. On the shipped
fp16 graphs the export gate recorded 2/24 beam rows and 0/24 greedy rows matching the iPhone, with
the differing rows listed in `app/src/main/assets/model/model-manifest.json`. The device self test
reads those counts into its report as `gate`, so a reviewer sees the gap without opening the
manifest.

Sizes: encoder 435,429,867 B and decoder 165,173,621 B, inside a 665,331,982 B release APK. The iOS
app ships a 572 MB MLX bundle; fp32 graphs would have made this APK about 1.2 GB.
