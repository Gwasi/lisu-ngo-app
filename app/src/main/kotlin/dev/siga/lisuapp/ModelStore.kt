package dev.siga.lisuapp

import android.content.Context
import dev.siga.lisukit.ThresholdFile
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * The model that ships inside the app, and the record of what it should be.
 *
 * `mlx/export_onnx_android.py` writes `model-manifest.json` next to the graphs. The app reads it
 * before loading anything: the graphs are 300 MB of binary that a packaging mistake can truncate
 * or mix between quantized and unquantized variants, and a wrong graph does not crash -- it
 * produces fluent, wrong Lisu. Checking a digest at launch is the only way that becomes a visible
 * failure instead of a translation nobody notices.
 */
@Serializable
data class ManifestFile(
    val name: String,
    val sha256: String,
    val bytes: Long,
)

@Serializable
data class ManifestGraph(
    val file: String,
    val inputs: List<String>,
    val outputs: List<String>,
)

@Serializable
data class ModelManifest(
    val checkpoint: String,
    @SerialName("checkpoint_sha256") val checkpointSha256: String,
    val files: List<ManifestFile>,
    val encoder: ManifestGraph,
    val decoder: ManifestGraph,
    val check: ModelCheck? = null,
)

/**
 * What the export gate measured for one variant. Every field is optional on purpose: this is a
 * record of a measurement, and a manifest written by an older or newer exporter must still open.
 * A model that fails to parse is a model that cannot load, and the app would say "no model"
 * rather than say what changed.
 */
@Serializable
data class ModelCheckVariant(
    val directory: String = "",
    @SerialName("encoder_max_relative_error_vs_torch") val encoderMaxRelativeError: Double? = null,
    @SerialName("decoder_max_relative_error_vs_torch") val decoderMaxRelativeError: Double? = null,
    @SerialName("beam4_tokens_matching_recorded") val beam4MatchingRecorded: String? = null,
    @SerialName("greedy_tokens_matching_recorded") val greedyMatchingRecorded: String? = null,
    @SerialName("greedy_tokens_matching_fp32_graphs") val greedyMatchingFp32Graphs: String? = null,
    @SerialName("greedy_tokens_matching_fp32") val greedyMatchingFp32: String? = null,
    @SerialName("recorded_rows") val recordedRows: Int? = null,
    @SerialName("recorded_failures") val recordedFailures: List<String> = emptyList(),
    @SerialName("graph_failures") val graphFailures: List<String> = emptyList(),
    /**
     * The sentences the export gate could not reproduce against the iOS recording. This is the
     * evidence for the fp16 question the reviewer is asking about, so it has to survive being read
     * into the app; under the plain name `failures` the manifest's key was ignored and the app
     * reported an empty list as though the gate had found nothing.
     */
    @SerialName("beam4_failures") val beam4Failures: List<String> = emptyList(),
    val failures: List<String> = emptyList(),
)

@Serializable
data class ModelCheck(
    val fp32: ModelCheckVariant? = null,
    val shipped: ModelCheckVariant? = null,
    val int8: ModelCheckVariant? = null,
    val failed: String? = null,
)

object ModelAssets {
    const val MANIFEST = "model-manifest.json"
    const val DIRECTORY = "model"

    /**
     * The validated confidence threshold that ships beside the graphs -- an unchanged copy of
     * `logs/confidence_threshold.json`. Not part of the manifest: it describes a measurement, not
     * the model's bytes, and [ModelStore.prepare] copies and digests only the manifest's files. A
     * build without it is a valid build -- the badge stays silent, which is what UNVALIDATED is
     * for. Note that `mlx/export_onnx_android.py` deletes this whole directory on every run; the
     * file has to be copied back with the NOTICE and licence, like they are.
     */
    const val CONFIDENCE_THRESHOLD = "model/confidence-threshold.json"

    private val json = Json { ignoreUnknownKeys = true }

    fun manifest(context: Context): ModelManifest {
        val text = context.assets.open(MANIFEST).use { it.readBytes().decodeToString() }
        return json.decodeFromString<ModelManifest>(text)
    }

    /**
     * The threshold asset as parsed, or null: absent, unreadable, or not the shape the verdict
     * needs. Silence is the correct fallback for a missing badge, so nothing here throws.
     */
    fun confidenceThreshold(context: Context): ThresholdFile? = try {
        ThresholdFile.parse(
            context.assets.open(CONFIDENCE_THRESHOLD).use { it.readBytes().decodeToString() }
        )
    } catch (_: Exception) {
        null
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Where the graphs actually live at runtime.
 *
 * ONNX Runtime opens a graph from a filesystem path, not from an asset, so the first launch copies
 * them into the app's private files. The copy is checked against the manifest digest as it is
 * written and again on every later launch: a partial copy from a killed first run must not be
 * loaded as if it were the model.
 */
class ModelStore(private val context: Context) {

    val directory: File = File(context.filesDir, ModelAssets.DIRECTORY)

    /**
     * Returns the files to open, having verified every one of them.
     *
     * Throwing here is deliberate. A missing or mismatched graph is a broken install, and the
     * alternative -- translating with whatever is on disk -- is the failure mode this whole check
     * exists to prevent.
     */
    fun prepare(): PreparedModel {
        val manifest = ModelAssets.manifest(context)
        directory.mkdirs()
        val opened = manifest.files.map { expected ->
            val target = File(directory, expected.name)
            if (!target.isFile || target.length() != expected.bytes || ModelAssets.sha256(target) != expected.sha256) {
                copyAndVerify(expected.name, target, expected.bytes, expected.sha256)
            }
            target
        }
        return PreparedModel(
            manifest = manifest,
            encoder = opened.first { it.name == manifest.encoder.file },
            decoder = opened.first { it.name == manifest.decoder.file },
        )
    }

    private fun copyAndVerify(assetName: String, target: File, bytes: Long, sha256: String) {
        val temporary = File(directory, "$assetName.tmp")
        try {
            context.assets.open("${ModelAssets.DIRECTORY}/$assetName").use { source ->
                temporary.outputStream().use { sink ->
                    val buffer = ByteArray(1 shl 20)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                    }
                }
            }
            if (temporary.length() != bytes || ModelAssets.sha256(temporary) != sha256) {
                throw ModelIntegrityException(assetName, "the copy on disk does not match the manifest")
            }
            if (!temporary.renameTo(target)) {
                throw ModelIntegrityException(assetName, "the copied graph could not be put in place")
            }
        } catch (failure: java.io.IOException) {
            throw ModelIntegrityException(assetName, "the graph could not be read from the app: ${failure.message}")
        } finally {
            temporary.delete()
        }
    }
}

data class PreparedModel(
    val manifest: ModelManifest,
    val encoder: File,
    val decoder: File,
)

class ModelIntegrityException(asset: String, reason: String) :
    Exception("The bundled model is not intact: $asset $reason. Reinstall the app.")
