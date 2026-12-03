@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.siga.lisuapp

import android.content.Context
import android.graphics.Bitmap
import android.app.ActivityManager
import android.os.Process
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import dev.siga.lisukit.ByT5Runner
import dev.siga.lisukit.ChatMessage
import dev.siga.lisukit.ChatRole
import dev.siga.lisukit.ChatStore
import dev.siga.lisukit.ContributorName
import dev.siga.lisukit.Graphemes
import dev.siga.lisukit.Numbers
import dev.siga.lisukit.Scan
import dev.siga.lisukit.ByT5Tokenizer
import dev.siga.lisukit.DecodeOptions
import dev.siga.lisukit.NewWords
import dev.siga.lisukit.NewWordsMatch
import dev.siga.lisukit.Quotative
import dev.siga.lisukit.QuotativeResult
import dev.siga.lisukit.ServedRules
import dev.siga.lisukit.TextRules
import dev.siga.lisukit.Translation
import dev.siga.lisukit.BanRules
import dev.siga.lisukit.Decoder
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.put

/**
 * The on-device self-test: the shipped graphs, the shipped fixtures, and the app's own pipeline,
 * checked against token lists recorded elsewhere.
 *
 * iOS ran its equivalent with `swift selftest`, which needs a Mac. This build ships `.onnx` graphs
 * for a phone, so the check that matters -- does *this* artifact produce the tokens the recorded run
 * produced -- can only be answered on the device. Ask the activity for it:
 *
 * ```
 * adb shell am start -n dev.siga.lisuapp/.MainActivity --ez selftest true
 * ```
 *
 * and it writes `files/selftest.json` and logs under [TAG], ending with `LISU_SELFTEST_DONE`.
 *
 * Two fixtures ship, and they answer different questions:
 *
 *  * `parity/android_generation.json` was recorded from the graphs in *this* APK. Matching it is
 *    the pass condition: it says the pipeline in this file is the pipeline that produced the file.
 *  * `parity/generation.json` was recorded on iOS, from MLX weights. It is where the normalized
 *    question and the token ids come from, and it is reported as a comparison, not as a failure:
 *    the same sentence through a different runtime and a different precision can part ways, and a
 *    red result there says something about the weights, not about this port.
 *
 * Three things it will not do. It will not claim a fixture it could not read: with neither file in
 * the APK the report says so and `ok` is false, because a green result from an absent file is worse
 * than a red one. It will not pretend a row it never ran agreed: the budget is spent in row order,
 * rows past it are counted as skipped, and counts are only ever over the rows that ran. And it will
 * not treat an unrecorded row as a mismatch -- rows the Android fixture left null are counted
 * separately, under `android_beam_recorded`.
 */
object SelfTest {

    /** `--ez selftest true`. */
    const val EXTRA = "selftest"

    /** `--el selftest_budget_ms 90000`, for a device slow enough to need more than the default. */
    const val BUDGET_EXTRA = "selftest_budget_ms"

    const val TAG = "LisuSelfTest"

    const val FILE_NAME = "selftest.json"

    const val defaultBudgetMs = 45_000L

    /** Recorded on iOS. The source of the normalized question and the recorded input ids. */
    private const val IOS_FIXTURE = "parity/generation.json"

    /** Recorded from the graphs in this APK. The pass condition. */
    private const val ANDROID_FIXTURE = "parity/android_generation.json"

    /** Rows in the fixtures are long; this is how many disagreements are worth putting in the report. */
    private const val maxFailureLines = 12

    fun run(context: Context, budgetMs: Long = defaultBudgetMs) {
        val started = System.currentTimeMillis()
        Log.i(TAG, "self-test started, budget $budgetMs ms")

        val report = try {
            // The worker thread owns a coroutine of its own: the runner is a suspend call, and a
            // headless run has no composition to borrow a scope from.
            kotlinx.coroutines.runBlocking { buildReport(context, budgetMs) }
        } catch (error: Throwable) {
            Log.e(TAG, "self-test failed: ${error.message ?: error.javaClass.simpleName}")
            failedReport(error)
        }

        write(context, report)

        val ok = (report["ok"] as? JsonPrimitive)?.content?.toBoolean() ?: false
        Log.i(TAG, "model ${report["model"]?.let { (it as JsonObject)["checkpoint"]?.jsonPrimitive?.content } ?: "unreadable"}")
        Log.i(TAG, "fixture rows ${report["fixture_rows"]?.jsonPrimitive?.content ?: "0"}, run ${report["rows_run"]?.jsonPrimitive?.content ?: "0"}")
        Log.i(TAG, "greedy ${report["greedy_matches"]?.jsonPrimitive?.content ?: "0"} matched, " +
            "beam 4 ${report["beam_matches"]?.jsonPrimitive?.content ?: "0"} matched")
        Log.i(TAG, "against iOS: greedy ${report["ios_greedy_matches"]?.jsonPrimitive?.content ?: "0"}, " +
            "beam 4 ${report["ios_beam_matches"]?.jsonPrimitive?.content ?: "0"}")
        (report["kit_checks"] as? JsonArray)?.forEach { row ->
            val body = row.jsonObject
            Log.i(TAG, "kit ${body["name"]?.jsonPrimitive?.content}: " +
                "${if (body["ok"]?.jsonPrimitive?.content == "true") "pass" else "FAIL"} ${body["detail"]?.jsonPrimitive?.content}")
        }
        (report["failures"] as? JsonArray)?.forEach { Log.i(TAG, "failure: ${it.jsonPrimitive.content}") }
        (report["notes"] as? JsonArray)?.forEach { Log.i(TAG, "note: ${it.jsonPrimitive.content}") }
        Log.i(TAG, "elapsed ${System.currentTimeMillis() - started} ms, ok=$ok")
        // The line a harness waits for. Exactly this, always last.
        Log.i(TAG, "LISU_SELFTEST_DONE")
    }

    private fun write(context: Context, report: JsonObject) {
        val file = File(context.filesDir, FILE_NAME)
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), report))
        }.onSuccess {
            Log.i(TAG, "wrote ${file.absolutePath}")
        }.onFailure { error ->
            Log.e(TAG, "the report could not be written to ${file.absolutePath}: ${error.message}")
        }
    }

    private suspend fun buildReport(context: Context, budgetMs: Long): JsonObject {
        val failures = ArrayList<String>()
        val notes = ArrayList<String>()
        // The budget is for generating. Loading 600 MB of graphs is not part of it -- on a phone
        // that can be most of the wall-clock time, and spending it here would leave no rows run,
        // which reads as a broken model rather than a slow one. `load_ms` carries the load instead.
        var deadline = Long.MAX_VALUE
        var loadMs = 0L
        val model = modelFacts(context)

        // The fixtures first, before anything expensive: if neither is in the APK there is nothing
        // to compare against, and loading 600 MB of graphs to discover that wastes the budget.
        val ios = readFixture(context, IOS_FIXTURE, failures)
        val android = readFixture(context, ANDROID_FIXTURE, failures)
        val rows = mergeRows(ios, android, notes)
        Log.i(TAG, "fixtures: ${ios.size} iOS rows, ${android.size} android rows, ${rows.size} to run")

        // The platform checks first: they cost milliseconds, and a kit that cannot split a verse
        // number or save a transcript makes the rest of the run uninteresting.
        val kit = kitSmoke(context, rows.firstOrNull())
        kit.filterNot { it.ok }.forEach { failures += "kit check ${it.name} failed: ${it.detail}" }
        val gate = gateFacts(context)
        gate?.let {
            val examples = (it["beam4_failure_examples"] as? JsonArray)?.map { e -> e.jsonPrimitive.content } ?: emptyList()
            notes += "export gate (${it["beam4_tokens_matching_recorded"]?.jsonPrimitive?.content} beam 4 tokens matched " +
                "the iOS recording over ${it["recorded_rows"]?.jsonPrimitive?.content} sentences, " +
                "${it["beam4_failures"]?.jsonPrimitive?.content} sentences it could not reproduce)"
            examples.forEach { line -> notes += "gate: $line" }
        }

        val greedyMatches = ArrayList<Int>()
        val greedyExact = ArrayList<Int>()
        val beamMatches = ArrayList<Int>()
        val iosGreedyMatches = ArrayList<Int>()
        val iosBeamMatches = ArrayList<Int>()
        var rowsRun = 0
        var rowsSkipped = 0
        val eosNotes = ArrayList<String>()
        var normalizeMatches = 0
        var inputMatches = 0
        var androidGreedyRecorded = 0
        var androidBeamRecorded = 0
        var sample: String? = null

        val options = DecodeOptions()
        val greedyOptions = DecodeOptions().apply { beam = 1 }
        val eos = options.eosTokenId

        var holder: ModelHolder? = null
        // The app-path sections run while the model is loaded; empty when it never loaded.
        var appPaths: List<AppPathSection> = emptyList()
        // Why the loader refused, when it did. Kept outside the block because the report reads it.
        var directReason: String? = null
        try {
            holder = ModelHolder(context)
            val loadStarted = System.currentTimeMillis()
            // The loader is the app's own: it copies the bundle into private files and checks every
            // digest. When it refuses the bundle the test still has a question to answer -- do these
            // graphs, through this pipeline, produce the recorded tokens -- so it opens them itself
            // and records that it did, rather than reporting a model problem as a parity failure.
            val runner: ByT5Runner = try {
                holder.runner()
            } catch (error: Throwable) {
                directReason = error.message ?: error.javaClass.simpleName
                Log.i(TAG, "the loader refused the bundle: $directReason; opening the graphs directly")
                openGraphsDirectly(context)
            }
            loadMs = System.currentTimeMillis() - loadStarted
            Log.i(TAG, "model loaded in $loadMs ms")
            deadline = System.nanoTime() + budgetMs * 1_000_000L
            val tokenizer = ByT5Tokenizer()

            // The served rules and bans, spelled out rather than borrowed, because this is the step
            // the fixtures record: ask the sentence, generate, collapse what repeats, ban the bytes
            // a Lisu answer may not use.
            val rules = object : ServedRules {
                override fun question(text: String): String = NewWordsMatch.question(text)
                override fun collapseRepeatedOutput(text: String): String = TextRules.collapseRepeatedOutput(text)
            }
            val translator = Translator(runner)
            val bans = object : BanRules {
                override fun bannedByNgram(history: List<Int>, size: Int): Set<Int> =
                    TextRules.bannedByNgram(history, size)

                override fun bannedBytes(history: List<Int>): Set<Int> = TextRules.bannedBytes(history)
            }

            for ((index, row) in rows.withIndex()) {
                if (System.nanoTime() > deadline) {
                    rowsSkipped = rows.size - index
                    Log.i(TAG, "budget spent; $rowsSkipped rows not run")
                    break
                }
                rowsRun += 1

                // normalize -> ask. `question` normalizes on its own, so one call is the whole step.
                val asked = NewWordsMatch.question(row.source)
                if (row.normalizedSource.isEmpty()) {
                    notes += "row $index has no recorded question to compare"
                } else if (asked == row.normalizedSource) {
                    normalizeMatches += 1
                } else if (failures.size < maxFailureLines) {
                    failures += "row $index asked differently: got ${asked.take(60)}, recorded ${row.normalizedSource.take(60)}"
                }

                val ids = tokenizer.encode(asked).toList()
                if (row.inputIds.isEmpty()) {
                    notes += "row $index has no recorded input ids to compare"
                } else if (ids == row.inputIds) {
                    inputMatches += 1
                } else if (failures.size < maxFailureLines) {
                    failures += "row $index encoded differently: ${firstDisagreement(ids, row.inputIds)}"
                }

                // Greedy first: it is the cheaper run, and it is the row's own tokens rather than a
                // beam's, so a greedy disagreement means the graph or the bytes, not the search.
                val greedy = if (row.androidGreedy != null || row.iosGreedy.isNotEmpty()) {
                    Decoder.generate(runner, ids.toIntArray(), greedyOptions, bans)
                } else {
                    emptyList()
                }
                row.androidGreedy?.let {
                    androidGreedyRecorded += 1
                    if (greedy == it) {
                        greedyMatches += 1
                        greedyExact += 1
                    } else if (sameAnswer(greedy, it, eos)) {
                        greedyMatches += 1
                        if (eosNotes.size < maxFailureLines) eosNotes += "row $index"
                    } else if (failures.size < maxFailureLines) {
                        failures += "row $index greedy output vs this build's recording: ${firstDisagreement(greedy, it)}"
                    }
                }
                if (row.iosGreedy.isNotEmpty()) {
                    if (sameAnswer(greedy, row.iosGreedy, eos)) iosGreedyMatches += 1 else if (notes.size < maxFailureLines) {
                        notes += "row $index greedy differs from the iOS recording: ${firstDisagreement(greedy, row.iosGreedy)}"
                    }
                }

                val beam = if (row.androidBeam != null || row.iosBeam.isNotEmpty()) {
                    Decoder.generate(runner, ids.toIntArray(), options, bans)
                } else {
                    emptyList()
                }
                row.androidBeam?.let {
                    androidBeamRecorded += 1
                    if (beam == it) beamMatches += 1 else if (failures.size < maxFailureLines) {
                        failures += "row $index beam 4 output vs this build's recording: ${firstDisagreement(beam, it)}"
                    }
                }
                if (row.iosBeam.isNotEmpty()) {
                    if (sameAnswer(beam, row.iosBeam, eos)) iosBeamMatches += 1 else if (notes.size < maxFailureLines) {
                        notes += "row $index beam 4 differs from the iOS recording: ${firstDisagreement(beam, row.iosBeam)}"
                    }
                }

                val beamText = TextRules.collapseRepeatedOutput(tokenizer.decode(beam.toIntArray()))
                if (sample == null && beamText.isNotEmpty()) sample = beamText

                // The app's own top-level call, once, so what is checked is what the chat uses and
                // not only the decoder underneath it.
                if (index == 0 && row.iosBeam.isNotEmpty()) {
                    val measured = runCatching { Translation.translateMeasured(row.source, runner, options, rules, bans) }
                    measured.exceptionOrNull()?.let {
                        if (failures.size < maxFailureLines) {
                            failures += "translateMeasured threw: ${it.message ?: it.javaClass.simpleName}"
                        }
                    }
                    measured.getOrNull()?.text?.let { text ->
                        if (failures.size < maxFailureLines && TextRules.collapseRepeatedOutput(text) != beamText) {
                            failures += "row 0 translateMeasured disagrees with the decoder run"
                        }
                    }
                }

                Log.i(TAG, "row $index: greedy ${mark(greedy, row.androidGreedy)}, " +
                    "beam 4 ${mark(beam, row.androidBeam)} (${beam.size} tokens)")
            }
            // The app's own paths, measured here rather than assumed from a desktop JVM. iOS's
            // self test has these sections and this build did not: the reviewer's words asked
            // through a real chat, the pinned glosses asked through the door a send goes through,
            // the quotative marker, answers scanned for characters that are not Lisu, digits
            // carried through the number rule, and a page read without a camera. Each is a place
            // where Android can differ from iOS in a way no unit test on this Mac would see.
            appPaths = appPathChecks(context, translator, options, deadline)
            appPaths.flatMap { it.failures }.forEach { failures += it }
        } catch (error: Throwable) {
            failures += "the model could not be run: ${error.message ?: error.javaClass.simpleName}"
        } finally {
            runCatching { holder?.close() }
        }

        // A row whose Android recording is absent cannot be checked, so the pass condition counts
        // only the recorded rows -- and demands at least one of them.
        if (eosNotes.isNotEmpty()) {
            notes += "${eosNotes.size} greedy rows agree with this build's recording except for a trailing " +
                "end-of-sequence token the recording does not carry (${eosNotes.take(6).joinToString(", ")}" +
                (if (eosNotes.size > 6) ", ...)" else ")")
        }
        directReason?.let { notes += "the loader refused the bundle ($it), so the graphs were opened directly for this run" }
        val recordedRan = rowsRun > 0 && androidGreedyRecorded > 0 &&
            greedyMatches.size == androidGreedyRecorded && beamMatches.size == androidBeamRecorded
        return buildJsonObject {
            put("model", model)
            put("fixture", IOS_FIXTURE)
            put("android_fixture", ANDROID_FIXTURE)
            put("fixture_rows", rows.size)
            put("rows_run", rowsRun)
            put("rows_skipped", rowsSkipped)
            put("greedy_matches", greedyMatches.size)
            put("greedy_matches_exact", greedyExact.size)
            put("beam_matches", beamMatches.size)
            put("android_greedy_recorded", androidGreedyRecorded)
            put("android_beam_recorded", androidBeamRecorded)
            put("ios_greedy_matches", iosGreedyMatches.size)
            put("ios_beam_matches", iosBeamMatches.size)
            put("normalize_matches", normalizeMatches)
            put("kit_checks", buildJsonArray {
                kit.forEach { row ->
                    add(
                        buildJsonObject {
                            put("name", row.name)
                            put("ok", row.ok)
                            put("detail", row.detail)
                        },
                    )
                }
            })
            put("kit_passed", kit.count { it.ok })
            put("kit_failed", kit.count { !it.ok })
            gate?.let { put("gate", it) }
            put(
                "app_paths",
                buildJsonArray {
                    appPaths.forEach { row ->
                        add(
                            buildJsonObject {
                                put("name", row.name)
                                put("ok", row.ok)
                                put("detail", row.detail)
                                put("lines", buildJsonArray { row.lines.forEach { add(JsonPrimitive(it)) } })
                            },
                        )
                    }
                },
            )
            put("app_paths_run", appPaths.size)
            put("app_paths_ok", appPaths.count { it.ok })
            put("input_matches", inputMatches)
            put("budget_ms", budgetMs)
            put("load_ms", loadMs)
            put("opened_directly", directReason?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
            put(
                "failures",
                buildJsonArray {
                    failures.forEach { add(JsonPrimitive(it)) }
                    if (rowsSkipped > 0) {
                        add(
                            JsonPrimitive(
                                "$rowsSkipped fixture rows were not run: the $budgetMs ms budget ran out. " +
                                    "The counts above cover the $rowsRun rows that ran.",
                            ),
                        )
                    }
                    if (androidGreedyRecorded == 0 && rowsRun > 0) {
                        add(JsonPrimitive("nothing was recorded from these graphs to compare against"))
                    }
                },
            )
            put(
                "notes",
                buildJsonArray {
                    notes.forEach { add(JsonPrimitive(it)) }
                    if (ios.isEmpty()) add(JsonPrimitive("no iOS fixture at assets/$IOS_FIXTURE"))
                    if (android.isEmpty()) add(JsonPrimitive("no android fixture at assets/$ANDROID_FIXTURE"))
                },
            )
            put("translation_sample", sample?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
            put("ok", recordedRan && failures.isEmpty())
        }
    }

    /**
     * The same answer, recorded a token apart.
     *
     * A generation ends with the end-of-sequence token, and a recorder may keep it or drop it -- the
     * shipped android recording drops it on every greedy row and keeps it on every beam row. Both
     * are the same answer; only the terminator differs, and a port should not be called wrong for it.
     * Anything past that -- a different token, or a different length otherwise -- is a disagreement.
     */
    private fun sameAnswer(mine: List<Int>, recorded: List<Int>, eos: Int): Boolean =
        mine == recorded ||
            (mine.size == recorded.size + 1 && mine.last() == eos && mine.dropLast(1) == recorded)

    /** "match", "diff", or "not recorded" -- the last one so a log line never reads as a pass. */
    private fun mark(mine: List<Int>, recorded: List<Int>?): String =
        if (recorded == null) "not recorded" else if (mine == recorded) "match" else "diff"

    /**
     * The graphs, opened without the app's loader.
     *
     * Same rule as `ModelStore.prepare()`: copy each asset into private files and refuse to open
     * anything whose sha256 is not the manifest's. A wrong graph does not crash -- it produces
     * fluent, wrong Lisu -- so a fallback that skipped the digest would be worse than no run at all.
     */
    private fun openGraphsDirectly(context: Context): ByT5Runner {
        val manifest = ModelAssets.manifest(context)
        // The loader's own directory, so a bundle it already copied and verified is not copied a
        // second time: 600 MB of graphs twice is how a phone runs out of memory, not how it fails.
        val directory = File(context.filesDir, ModelAssets.DIRECTORY)
        directory.mkdirs()
        val opened = manifest.files.map { expected ->
            val target = File(directory, expected.name)
            if (!target.isFile || target.length() != expected.bytes || ModelAssets.sha256(target) != expected.sha256) {
                val temporary = File(directory, "${expected.name}.tmp")
                context.assets.open("${ModelAssets.DIRECTORY}/${expected.name}").use { source ->
                    temporary.outputStream().use { sink -> source.copyTo(sink, 1 shl 20) }
                }
                if (ModelAssets.sha256(temporary) != expected.sha256) {
                    temporary.delete()
                    throw IllegalStateException("${expected.name} did not copy with the manifest's digest")
                }
                if (!temporary.renameTo(target)) throw IllegalStateException("${expected.name} could not be put in place")
            }
            target
        }
        return OnnxModels.open(
            PreparedModel(
                manifest = manifest,
                encoder = opened.first { it.name == manifest.encoder.file },
                decoder = opened.first { it.name == manifest.decoder.file },
            ),
            OnnxModels.readConfig(context),
        )
    }

    /** One kit check: a name, whether it passed, and what it saw. */
    private class KitCheck(val name: String, val ok: Boolean, val detail: String)

    /**
     * The kit, run on the phone before the model loads.
     *
     * Host-side unit tests cannot catch this class of bug, and that is the whole reason this
     * section exists. They run on a desktop JDK, which has APIs Android does not: two of them
     * passed every host test and then threw on the device -- `Pattern.UNICODE_CHARACTER_CLASS`,
     * which Android's regex engine refuses to compile, took `Scan` down with an
     * ExceptionInInitializerError the moment a numbered line was split, and `Files.writeString`,
     * a Java 11 method, took the transcript save down with a NoSuchMethodError. Both are
     * platform facts, not logic facts, so they can only be checked on the platform. Each of the
     * kit's own first steps is therefore run here, in the order the app uses them, before
     * anything costs 600 MB. A failure lands in `failures`, which makes `ok` false: a chat that
     * cannot save its transcript, or a page whose verse number cannot be split off, is not a
     * working port no matter what its tokens say.
     */
    private fun kitSmoke(context: Context, sampleRow: FixtureRow?): List<KitCheck> {
        val checks = ArrayList<KitCheck>()

        fun check(name: String, block: () -> String) {
            val outcome = runCatching(block)
            val error = outcome.exceptionOrNull()
            if (error != null) {
                val detail = "${error.javaClass.simpleName}: ${error.message ?: "no message"}"
                checks += KitCheck(name, false, detail)
                Log.i(TAG, "kit $name: FAIL $detail")
            } else {
                val detail = outcome.getOrNull() ?: ""
                checks += KitCheck(name, true, detail)
                Log.i(TAG, "kit $name: pass $detail")
            }
        }

        fun expect(label: String, got: Any?, want: Any?): String {
            if (got?.toString() != want?.toString()) {
                throw IllegalStateException("$label got [$got], want [$want]")
            }
            return got?.toString() ?: ""
        }

        // The regex that lifts a verse number or a bullet off a scanned line. Android's engine is
        // the one that has to accept the character classes, and this is where it refused before.
        check("scan-numbering-label") {
            val split = Scan.splitLabel("1. And there was evening, and there was morning.")
            expect("label", split.label, "1.")
            "${split.label} | ${split.rest.take(24)}"
        }
        check("scan-bullet-label") {
            val split = Scan.splitLabel("\u2022 kept flocks, and Cain worked the soil")
            expect("label", split.label, "\u2022")
            "${split.label} | ${split.rest.take(24)}"
        }
        check("normalize-input") {
            val normalized = TextRules.normalizeInput("  And   there was evening,\nand there was morning. ")
            expect("collapsed", normalized, "And there was evening, and there was morning.")
            if (sampleRow != null && sampleRow.normalizedSource.isNotEmpty()) {
                expect("fixture question", NewWordsMatch.question(sampleRow.source), sampleRow.normalizedSource)
            }
            "collapsed, ${if (sampleRow == null) "no fixture row" else "fixture row 0 agrees"}"
        }
        check("numbers-digits-preserved") {
            val outcome = Numbers.inWords("Altogether, Lamech lived 777 years, and then he died.")
            expect("text", outcome.text, "Altogether, Lamech lived 777 years, and then he died.")
            expect("nothing to convert", outcome.converted.size, 0)
            "777 survived as a numeral"
        }
        check("numbers-words-converted") {
            val outcome = Numbers.inWords("two thousand three hundred years")
            expect("text", outcome.text, "2300 years")
            outcome.converted.firstOrNull() ?: "converted"
        }
        check("graphemes-combining-mark") {
            // "e" plus U+0301 is one character to Swift and two code units to Kotlin; a length
            // limit that counted code units would cut a name short.
            val text = "e\u0301"
            expect("count", Graphemes.count(text), 1)
            expect("clusters", Graphemes.clusters(text).size, 1)
            expect("code units", text.length, 2)
            "1 cluster over 2 code units"
        }
        check("graphemes-lisu-digraph") {
            // The keyboard's CLDR digraphs: two Lisu letters, two clusters, two code units, and
            // `take(1)` must stop at the first letter rather than half a cluster.
            val digraph = "\uA4F8\uA4FC"
            expect("count", Graphemes.count(digraph), 2)
            expect("take 1", Graphemes.take(digraph, 1), "\uA4F8")
            expect("code units", digraph.length, 2)
            "2 clusters, first is \uA4F8"
        }
        check("chatstore-round-trip") {
            // Its own file: the app's `sessions.json` is nobody's test fixture, and a smoke check
            // that overwrote it would destroy the chats on the phone.
            val file = File(context.filesDir, "selftest-sessions.json")
            val path = file.toPath()
            Files.deleteIfExists(path)
            try {
                val store = ChatStore(path)
                val session = store.createSession()
                store.append(ChatMessage(UUID.randomUUID(), ChatRole.YOU, "And there was evening, and there was morning-the third day."), session.id)
                store.append(ChatMessage(UUID.randomUUID(), ChatRole.LISU, "\uA4D0\uA4F6\uA4FC \uA4D8\uA4FF"), session.id)
                expect("saved cleanly", store.historyLine.contains("could not be saved"), false)
                val again = ChatStore(path)
                val readBack = again.session(session.id)
                    ?: throw IllegalStateException("the chat was not in the file after saving")
                expect("messages", readBack.messages.size, 2)
                expect("first text", readBack.messages.first().text, "And there was evening, and there was morning-the third day.")
                expect("total", again.totalMessages, 2)
                expect("read line", again.historyLine.contains("read back"), true)
                "2 messages saved and read back"
            } finally {
                Files.deleteIfExists(path)
            }
        }
        check("contributor-name-storage") {
            // Through the app's own SharedPreferences-backed storage, because a KeyValueStorage
            // that silently ignores a write passes a fake in a host test and fails here. The name
            // that was on the phone is put back either way: a self-test has no business deleting
            // somebody's contributor name.
            val storage = PreferencesStorage(context)
            val key = ContributorName.storageKey
            val original = storage.getString(key)
            try {
                ContributorName.store("Self Test Probe", storage)
                expect("stored", ContributorName.stored(storage), "Self Test Probe")
                ContributorName.store("", storage)
                expect("cleared", ContributorName.stored(storage), "")
                "stored and cleared"
            } finally {
                if (original != null) storage.putString(key, original) else storage.remove(key)
            }
        }

        return checks
    }

    /**
     * One section of [appPathChecks]: what it asked, what came back, and whether it is a failure.
     *
     * Only a broken app-side rule is a failure. What the model chose to write -- whether a sentence
     * came back with the quotative marker, whether a new word matched the reviewer's gloss -- is
     * reported as a line to read, exactly as iOS reports it, because the reviewer's expectation of
     * the model is not this port's pass condition.
     */
    private data class AppPathSection(
        val name: String,
        val ok: Boolean,
        val detail: String,
        val lines: List<String> = emptyList(),
        val failures: List<String> = emptyList(),
    )

    private suspend fun appPathChecks(
        context: Context,
        translator: Translator,
        options: DecodeOptions,
        deadline: Long,
    ): List<AppPathSection> {
        val sections = ArrayList<AppPathSection>()
        fun spent() = System.nanoTime() > deadline
        fun add(section: AppPathSection) {
            sections += section
            Log.i(TAG, "${section.name}: ${if (section.ok) "ok" else "CHECK"} ${section.detail}")
            section.lines.take(6).forEach { Log.i(TAG, "   ${it.take(120)}") }
        }

        // A transcript of its own. The chats on the phone are not a test fixture, and these
        // sections create and delete sessions the way iOS's self test does.
        val file = File(context.filesDir, "selftest-sessions.json")
        runCatching { file.delete() }
        val store = ChatStore(file.toPath())

        /** Ask through the store: one question, one answer, then the chat is removed again. */
        suspend fun ask(text: String, pins: Boolean): Translation.Measured {
            val session = store.createSession()
            store.append(ChatMessage(role = ChatRole.YOU, text = text), session.id)
            val answer = translator.translate(text, options, pins = pins)
            store.append(
                ChatMessage(role = ChatRole.LISU, text = answer.text, pending = false),
                session.id,
            )
            val produced = (store.session(session.id)?.messages ?: emptyList())
                .filter { it.role == ChatRole.LISU && !it.pending }
                .joinToString("") { it.text }
            store.delete(listOf(session.id))
            return if (produced == answer.text) answer else answer.copy(text = produced)
        }

        if (!spent()) {
            val probes = Quotative.probes + Quotative.control
            val results = probes.map { probe ->
                val answer = ask(probe.english, pins = false)
                QuotativeResult(
                    probe = probe,
                    answer = answer.text,
                    carriesMarker = Quotative.carries(answer.text),
                    carriesQuotePair = Quotative.carriesQuotePair(answer.text),
                    outputTokens = answer.outputTokens,
                )
            }
            val control = results.last()
            val carrying = results.count { it.carriesMarker }
            add(
                AppPathSection(
                    "quotative",
                    !control.carriesMarker,
                    "$carrying/${results.size} sentences with a saying verb carry the marker, " +
                        "the control without one ${if (control.carriesMarker) "carries it too" else "does not"}",
                    results.map { line ->
                        "${if (line.carriesMarker) "yes" else "no "} ${line.probe.label}: ${line.answer.take(64)}"
                    } + listOf(Quotative.summary(results)),
                    if (control.carriesMarker) listOf("quotative: the control sentence carries the marker") else emptyList(),
                ),
            )
        }

        if (!spent()) {
            val answers = ArrayList<String>()
            val lines = ArrayList<String>()
            var exact = 0
            var empty = 0
            for (pair in NewWords.pairs) {
                if (spent()) {
                    lines += "budget spent: ${NewWords.pairs.size - answers.size} pairs not asked"
                    break
                }
                val produced = ask(pair.english, pins = false).text
                answers += produced
                val matched = NewWords.matches(pair, produced)
                if (matched) exact += 1
                if (produced.isBlank()) empty += 1
                lines += "words [${if (matched) "exact" else "diff "}] ${pair.id}: ${pair.english} -> ${produced.take(64)}"
                if (!matched) {
                    lines += "   the reviewer wrote: ${pair.expected}"
                    lines += "   " + NewWords.differences(pair, produced.trim())
                }
            }
            add(
                AppPathSection(
                    "new_words",
                    empty == 0,
                    "$exact/${answers.size} pairs answered with the reviewer's own characters " +
                        "(asked with pins off, so that number is the model's)",
                    lines + listOf(NewWords.summary(NewWords.pairs, answers)),
                    if (empty > 0) listOf("new_words: $empty pair(s) came back empty") else emptyList(),
                ),
            )
        }

        if (!spent()) {
            val lines = ArrayList<String>()
            val failures = ArrayList<String>()
            var exact = 0
            var total = 0
            for (pair in NewWords.pairs.filter { it.id in NewWords.pinnedIds }) {
                for (asked in listOf(pair.english, pair.english.lowercase(), "\u00A0" + pair.english + ".")) {
                    total += 1
                    val answer = ask(asked, pins = true)
                    val ok = NewWords.matches(pair, answer.text) && answer.outputTokens == 0
                    if (ok) exact += 1
                    lines += "pinned [${if (ok) "exact" else "diff "}] ${pair.id} " +
                        "\"${asked.trim()}\" -> ${answer.text.take(64)} [${answer.outputTokens} tokens from the model]"
                    if (!ok) {
                        lines += "   the reviewer wrote: ${pair.expected}"
                        failures += "pinned gloss ${pair.id} did not answer as the reviewer wrote it"
                    }
                }
                // A gloss inside a sentence is a sentence: the pin matches a whole piece or nothing.
                if (NewWords.pin("${pair.english} is coming.") != null) {
                    failures += "pinned gloss ${pair.id} swallowed a whole sentence"
                    lines += "sentence [PINNED!] ${pair.english} is coming. -> the pin took the sentence"
                } else {
                    lines += "sentence [model  ] ${pair.english} is coming. -> the model answers this"
                }
            }
            add(
                AppPathSection(
                    "pinned_glosses",
                    exact == total && failures.isEmpty(),
                    "$exact/$total spellings answered by the pin with no model call",
                    lines,
                    failures,
                ),
            )
        }

        if (!spent()) {
            val lines = ArrayList<String>()
            val failures = ArrayList<String>()
            for (sentence in listOf("Do not forget to take your medicine.", "She said these words to her mother.")) {
                val answer = ask(sentence, pins = false).text
                val stray = foreignCharacters(answer)
                lines += "charset [$stray]: $sentence -> ${answer.take(64)}"
                if (stray != "clean") failures += "charset: an answer contains $stray"
            }
            add(
                AppPathSection(
                    "charset",
                    failures.isEmpty(),
                    if (failures.isEmpty()) "no answer contained a character outside the Lisu block" else "${failures.size} answer(s) strayed",
                    lines,
                    failures,
                ),
            )
        }

        if (!spent()) {
            val sentences = listOf(
                "John 3:16 says that God loved the world.",
                "He lived 130 years.",
                "There were 12 men in the room.",
                "He lived one hundred thirty years.",
                "1 person came and 9999 people stayed.",
                "In 23-24 days 40,500 came, and 2.5 remained.",
            )
            val lines = ArrayList<String>()
            val failures = ArrayList<String>()
            for (sentence in sentences) {
                val asked = Numbers.inWords(sentence).text
                val produced = ask(sentence, pins = false).text
                val kept = digitsKept(asked, produced)
                val changed = if (asked == sentence) "" else ", asked as $asked"
                lines += "numbers [${if (kept == "kept") "kept" else "lost"}]: $sentence$changed -> ${produced.take(64)}"
                if (kept != "kept") failures += "numbers: digits were lost in \"$sentence\" ($kept)"
            }
            add(
                AppPathSection(
                    "numbers",
                    failures.isEmpty(),
                    if (failures.isEmpty()) "every digit the app was asked with came back in the answer" else "${failures.size} sentence(s) lost their digits",
                    lines,
                    failures,
                ),
            )
        }

        if (!spent()) {
            val paragraphs = listOf(
                "In the beginning God created the heavens and the earth.",
                "Now the earth was formless and empty, and darkness was over the surface of the deep.",
            )
            val lines = ArrayList<String>()
            val failures = ArrayList<String>()
            val scanner = PageScanner(context)
            try {
                for ((label, degrees) in listOf("up" to 0f, "sideways" to 90f)) {
                    val drawn = drawPage(paragraphs, degrees)
                    val started = System.currentTimeMillis()
                    val reading = runCatching { scanner.read(drawn) }
                    drawn.recycle()
                    if (reading.isFailure) {
                        failures += "scan page [$label]: reading failed: ${reading.exceptionOrNull()?.message}"
                        lines += "scan [$label]: failed -- ${reading.exceptionOrNull()?.message}"
                        continue
                    }
                    val read = reading.getOrThrow()
                    val joined = read.paragraphs.joinToString("\n")
                    val seconds = (System.currentTimeMillis() - started) / 1000.0
                    val pieces = Scan.chunks(read.paragraphs, Scan.pieceLimit)
                    val legible = joined.contains("In the beginning", ignoreCase = true) &&
                        joined.contains("formless", ignoreCase = true)
                    lines += "scan [$label]: read it ${read.rotation.label}, ${read.paragraphs.count()} paragraphs, " +
                        "${pieces.size} pieces in ${"%.2f".format(seconds)} s :: ${read.paragraphs.firstOrNull().orEmpty().take(64)}"
                    if (!legible) failures += "scan page [$label]: what came back did not contain the drawn text"
                    if (pieces.isNotEmpty()) {
                        val answer = ask(pieces.first(), pins = false).text
                        lines += "scan answer [${pieces.first().take(48)}]: ${answer.take(64)}"
                    }
                }

                // The Read a page path as the button uses it: one question bubble and one answer
                // bubble holding both paragraphs, with nothing left thinking.
                val text = paragraphs.joinToString("\n\n")
                val session = store.createSession()
                store.append(ChatMessage(role = ChatRole.YOU, text = text), session.id)
                val answer = translator.translate(text, options)
                store.append(ChatMessage(role = ChatRole.LISU, text = answer.text, pending = false), session.id)
                val messages = store.session(session.id)?.messages ?: emptyList()
                val questions = messages.count { it.role == ChatRole.YOU }
                val answers = messages.count { it.role == ChatRole.LISU }
                val thinking = messages.count { it.pending }
                val askedBlocks = Scan.blocks(text).count { it.text.isNotBlank() }
                val answerBlocks = Scan.blocks(answer.text).count { it.text.isNotBlank() }
                lines += "page path: $questions question, $answers answer, $thinking thinking; " +
                    "format [${if (askedBlocks == answerBlocks) "kept" else "lost"}]: asked in $askedBlocks " +
                    "block(s), answered in $answerBlocks"
                lines += "paragraph lisu [${answer.text.take(160)}]"
                if (questions != 1 || answers != 1 || thinking != 0 || askedBlocks != answerBlocks) {
                    failures += "page path: expected one question, one answer and the same number of " +
                        "paragraphs, got $questions/$answers/$thinking and $askedBlocks -> $answerBlocks blocks"
                }
                store.delete(listOf(session.id))
            } finally {
                scanner.close()
                runCatching { file.delete() }
            }
            add(
                AppPathSection(
                    "scan_page",
                    failures.isEmpty(),
                    if (failures.isEmpty()) "a drawn page was read and translated, upright and sideways" else "${failures.size} problem(s) on the page path",
                    lines,
                    failures,
                ),
            )
        }

        if (!spent()) {
            // Verse markers across the reviewer's range: one digit, two, three, four, the hundred
            // boundary. The app takes the marker off before asking and puts it back untouched, so
            // the model never sees one and none of them may change.
            val marks = listOf(1, 2, 3, 10, 25, 99, 100, 101, 250, 512, 999, 1000)
            val numbered = marks.joinToString("\n") { "$it. The next thing." }
            val asked = Scan.blocks(numbered).map { it.label }
            val produced = ask(numbered, pins = false).text
            val back = Scan.blocks(produced).map { it.label }
            val same = asked == back
            val lines = ArrayList<String>()
            lines += "numbering [${if (same) "kept" else "lost"}]: ${asked.size} markers asked " +
                "(${asked.take(3).joinToString(" ")} … ${asked.takeLast(2).joinToString(" ")}) -> " +
                "${back.size} in the answer (${back.take(3).joinToString(" ")} … " +
                "${back.takeLast(2).joinToString(" ")}); the model was never shown any of them"
            if (!same) lines += "numbering expected [${asked.joinToString(" ")}] got [${back.joinToString(" ")}]"
            lines += "numbering lisu [${produced.take(160)}]"
            add(
                AppPathSection(
                    "numbering",
                    same && back.isNotEmpty(),
                    if (same) "${asked.size} markers came back unchanged" else "the markers came back differently",
                    lines,
                    if (same && back.isNotEmpty()) emptyList() else listOf("numbering: verse markers did not come back unchanged"),
                ),
            )
        }

        if (!spent()) {
            // The sentences that crashed the iOS app, plus the two joined the way a chat box joins
            // them. Memory is named after each one, since a long paragraph is where a port runs out.
            val sentences = listOf(
                "Noah bought the boat and left it on the top of the mountain.",
                "Next morning when he woke up from the bed, he found his boat on the top of the tree",
                "Noah bought the boat and left it on the top of the mountain. Next morning when he woke " +
                    "up from the bed, he found his boat on the top of the tree",
            )
            val lines = ArrayList<String>()
            val failures = ArrayList<String>()
            lines += "memory ${footprintMb(context)} MB before the long sentences"
            for (sentence in sentences) {
                if (spent()) { lines += "budget spent before the remaining long sentences"; break }
                val started = System.currentTimeMillis()
                val answer = translator.translate(sentence, options)
                val seconds = (System.currentTimeMillis() - started) / 1000.0
                val stray = foreignCharacters(answer.text)
                lines += "long [${answer.text.length} chars] ok ${"%.2f".format(seconds)} s " +
                    "${answer.inputTokens} in -> ${answer.outputTokens} out, memory " +
                    "${footprintMb(context)} MB, charset [$stray]: ${answer.text.take(64)}"
                if (stray != "clean") failures += "crash check: an answer contains $stray"
            }
            add(
                AppPathSection(
                    "crash_check",
                    failures.isEmpty(),
                    "three long paragraphs came back without straying, peak ${footprintMb(context)} MB",
                    lines,
                    failures,
                ),
            )
        }

        if (!spent()) {
            // Eight sends of the same paragraph, because a chat is a row of sends and the question
            // is what one of them costs that the previous one did not free: an answer that stops
            // growing, or a footprint that does, is the regression this catches.
            val sentence =
                "Noah bought the boat and left it on the top of the mountain. Next morning when he woke " +
                    "up from the bed, he found his boat on the top of the tree"
            val lines = ArrayList<String>()
            val failures = ArrayList<String>()
            var answered = 0
            for (round in 1..8) {
                if (spent()) { lines += "budget spent after $round send(s)"; break }
                val started = System.currentTimeMillis()
                val answer = translator.translate(sentence, options)
                val seconds = (System.currentTimeMillis() - started) / 1000.0
                if (answer.outputTokens > 0) answered += 1 else failures += "send $round produced no tokens"
                lines += "send $round: ${"%.2f".format(seconds)} s, ${answer.outputTokens} tokens out, " +
                    "footprint ${footprintMb(context)} MB :: ${answer.text.take(48)}"
            }
            add(
                AppPathSection(
                    "repeat_sends",
                    failures.isEmpty(),
                    "$answered of the sends answered; footprint ${footprintMb(context)} MB at the last one",
                    lines,
                    failures,
                ),
            )
        }

        return sections
    }

    /**
     * Megabytes this process is holding, which is what iOS's self test prints as its footprint.
     * `Debug.getTotalPss` is not a public SDK method on Android, so the activity manager is asked
     * for this process by pid -- no permission, since a process may always read its own numbers.
     */
    private fun footprintMb(context: Context): Long {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val readings = manager.getProcessMemoryInfo(intArrayOf(Process.myPid()))
        // `totalPss` arrives in kilobytes, and every reader of this prints megabytes.
        return readings?.firstOrNull()?.totalPss?.let { it / 1024L } ?: -1L
    }

    /** A page whose English is already known, so the recognizer can be checked against it. */
    private fun drawPage(paragraphs: List<String>, degrees: Float): Bitmap {
        val width = 1080
        val paint = TextPaint().apply {
            color = Color.BLACK
            textSize = 40f
            isAntiAlias = true
        }
        val layouts = paragraphs.map {
            StaticLayout.Builder.obtain(it, 0, it.length, paint, width).build()
        }
        val height = layouts.sumOf { it.height } + 80 * (layouts.size + 1)
        val bitmap = Bitmap.createBitmap(width, height.coerceAtLeast(400), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        var y = 40
        for (layout in layouts) {
            canvas.translate(0f, y.toFloat())
            layout.draw(canvas)
            canvas.translate(0f, -y.toFloat())
            y += layout.height + 80
        }
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            bitmap.recycle()
        }
    }

    /** Characters that are neither Fraser Lisu, nor Lisu punctuation, nor ordinary punctuation. */
    private fun foreignCharacters(text: String): String {
        val allowedPunctuation = setOf(0x2018, 0x2019, 0x201C, 0x201D, 0x2010, 0x2013, 0x2014, 0x2026)
        val stray = ArrayList<String>()
        for (point in text.codePoints()) {
            if (point in 0xA4D0..0xA4FF) continue
            if (point == 0x02CD || point == 0x02D7) continue
            if (point in 0x20..0x7E && !(point in 0x41..0x5A || point in 0x61..0x7A)) continue
            if (point in allowedPunctuation) continue
            stray += "U+%04X".format(point)
        }
        return if (stray.isEmpty()) "clean" else "stray " + stray.joinToString(" ")
    }

    /** Every digit the app was asked with has to appear in the answer, in the same order. */
    private fun digitsKept(asked: String, answer: String): String {
        val want = asked.filter { it.isDigit() }.toString()
        val got = answer.filter { it.isDigit() }.toString()
        return if (want == got) "kept" else "lost: asked $want, answer $got"
    }

    /**
     * What the export gate recorded about this artifact, read out of the manifest.
     *
     * The gate ran on the machine that exported the graphs and wrote down the sentences it could
     * not reproduce against the iOS recording. That is the reviewer's evidence about fp16, and it
     * belongs in the self-test's report rather than in a file nobody opens. It is reported as
     * notes and as a `gate` object -- never as a failure: the gate measured a different question
     * than this test does, and a difference between two runtimes is a fact to read, not a red
     * result.
     */
    private fun gateFacts(context: Context): JsonObject? {
        val manifest = runCatching { ModelAssets.manifest(context) }.getOrNull() ?: return null
        val check = manifest.check ?: return null
        val variant = check.shipped ?: check.fp32 ?: return null
        return buildJsonObject {
            put("variant", if (check.shipped != null) "shipped" else "fp32")
            put("directory", variant.directory)
            put("beam4_tokens_matching_recorded", variant.beam4MatchingRecorded ?: "not recorded")
            put("greedy_tokens_matching_recorded", variant.greedyMatchingRecorded ?: "not recorded")
            put("greedy_tokens_matching_fp32", variant.greedyMatchingFp32 ?: "not recorded")
            put("recorded_rows", variant.recordedRows ?: 0)
            put("beam4_failures", variant.beam4Failures.size)
            put("graph_failures", variant.graphFailures.size)
            put("recorded_failures", variant.recordedFailures.size)
            put(
                "beam4_failure_examples",
                buildJsonArray { variant.beam4Failures.take(2).forEach { add(JsonPrimitive(it)) } },
            )
        }
    }

    /** What shipped, in the words the manifest used. */
    private fun modelFacts(context: Context): JsonObject {
        val manifest = runCatching { ModelAssets.manifest(context) }.getOrNull()
        val bytesOf = { name: String -> manifest?.files?.firstOrNull { it.name == name }?.bytes ?: 0L }
        return buildJsonObject {
            put("checkpoint", manifest?.checkpoint ?: "unreadable")
            put("checkpoint_sha256", manifest?.checkpointSha256 ?: "unreadable")
            put("quantization", AppStorage.quantization(context) ?: "unreadable")
            put("encoder", manifest?.encoder?.file ?: "unreadable")
            put("encoder_bytes", manifest?.encoder?.file?.let { bytesOf(it) } ?: 0L)
            put("decoder", manifest?.decoder?.file ?: "unreadable")
            put("decoder_bytes", manifest?.decoder?.file?.let { bytesOf(it) } ?: 0L)
        }
    }

    private class FixtureRow(
        val source: String,
        val normalizedSource: String,
        val inputIds: List<Int>,
        val androidGreedy: List<Int>?,
        val androidBeam: List<Int>?,
        val iosGreedy: List<Int>,
        val iosBeam: List<Int>,
    )

    private class RecordedRow(
        val source: String,
        val normalizedSource: String,
        val inputIds: List<Int>,
        val greedyIds: List<Int>?,
        val beam4Ids: List<Int>?,
    )

    /**
     * One row per sentence, in the order the fixture that records this build's graphs uses, so a
     * truncated run stops at the same place whichever file drove it. Sentences only one fixture
     * knows are kept: an unknown recording is reported as missing, never as a mismatch.
     */
    private fun mergeRows(
        ios: List<RecordedRow>,
        android: List<RecordedRow>,
        notes: MutableList<String>,
    ): List<FixtureRow> {
        val iosBySource = ios.associateBy { it.source }
        val androidBySource = android.associateBy { it.source }
        val order = if (android.isNotEmpty()) android.map { it.source } else ios.map { it.source }
        val seen = order.toMutableSet()
        val rest = ArrayList<String>()
        (ios.map { it.source } + android.map { it.source }).forEach { sentence ->
            if (seen.add(sentence)) rest.add(sentence)
        }
        if (rest.isNotEmpty()) {
            notes += "${rest.size} sentences are in only one fixture and were left at the end"
        }
        return (order + rest).map { buildRow(it, iosBySource[it], androidBySource[it]) }
    }

    private fun buildRow(source: String, ios: RecordedRow?, android: RecordedRow?): FixtureRow = FixtureRow(
        source = source,
        normalizedSource = ios?.normalizedSource ?: android?.normalizedSource ?: "",
        inputIds = ios?.inputIds ?: android?.inputIds ?: emptyList(),
        androidGreedy = android?.greedyIds,
        androidBeam = android?.beam4Ids,
        iosGreedy = ios?.greedyIds ?: emptyList(),
        iosBeam = ios?.beam4Ids ?: emptyList(),
    )

    private fun readFixture(context: Context, path: String, failures: MutableList<String>): List<RecordedRow> {
        val text = runCatching { context.assets.open(path).bufferedReader().use { it.readText() } }
        if (text.isFailure) {
            failures += "no fixture: assets/$path is not in this APK, so nothing was compared against it"
            Log.i(TAG, "no fixture at assets/$path")
            return emptyList()
        }
        val document = runCatching { Json.parseToJsonElement(text.getOrThrow()).jsonObject }
        if (document.isFailure) {
            failures += "assets/$path could not be read as JSON: ${document.exceptionOrNull()?.message}"
            return emptyList()
        }
        val array = document.getOrThrow()["rows"]?.jsonArray
        if (array == null) {
            failures += "assets/$path has no rows array"
            return emptyList()
        }
        return array.mapNotNull { element ->
            val row = element.jsonObject
            RecordedRow(
                source = row["source"]?.jsonPrimitive?.content ?: "",
                normalizedSource = row["normalized_source"]?.jsonPrimitive?.content ?: "",
                inputIds = row["input_ids"]?.intList ?: emptyList(),
                // A null here is a row that was never generated, not an empty answer.
                greedyIds = row["greedy_ids"]?.intListOrNull,
                beam4Ids = row["beam4_ids"]?.intListOrNull,
            ).takeIf { it.source.isNotEmpty() }
        }
    }

    /** Where two token lists first part, in the shape a failing row is worth printing. */
    private fun firstDisagreement(mine: List<Int>, recorded: List<Int>): String {
        val first = mine.zip(recorded).indexOfFirst { (got, want) -> got != want }
        val at = if (first < 0) minOf(mine.size, recorded.size) else first
        return "first disagreement at $at (got ${mine.size} tokens, recorded ${recorded.size})"
    }

    private val JsonElement.intList: List<Int>
        get() = jsonArray.map { it.jsonPrimitive.int }

    /** Null when the JSON said null; a list otherwise. `null` means "this row was never recorded". */
    private val JsonElement.intListOrNull: List<Int>?
        get() = if (this is JsonPrimitive && content == "null") null else runCatching { intList }.getOrNull()

    private fun failedReport(error: Throwable): JsonObject = buildJsonObject {
        put("model", buildJsonObject { put("checkpoint", "not read") })
        put("fixture_rows", 0)
        put("rows_run", 0)
        put("rows_skipped", 0)
        put("greedy_matches", 0)
        put("greedy_matches_exact", 0)
        put("beam_matches", 0)
        put("android_greedy_recorded", 0)
        put("android_beam_recorded", 0)
        put("ios_greedy_matches", 0)
        put("ios_beam_matches", 0)
        put("normalize_matches", 0)
        put("input_matches", 0)
        put("kit_checks", buildJsonArray {})
        put("kit_passed", 0)
        put("kit_failed", 0)
        put("load_ms", 0)
        put(
            "failures",
            buildJsonArray { add(JsonPrimitive("the self-test itself failed: ${error.message ?: error.javaClass.simpleName}")) },
        )
        put("notes", buildJsonArray {})
        put("translation_sample", JsonPrimitive(null as String?))
        put("ok", false)
    }
}
