package dev.siga.lisukit

import java.io.File

/**
 * Where the repository is, for the tests that read corpus files the Swift tests read too.
 *
 * Gradle runs the tests with `android/` as the working directory, so the repository root is a
 * parent of it. Walking up until the markers are found is what makes the same test work from
 * Gradle, from an IDE that sets a different working directory, and from the repository root.
 */
object Repo {
    val root: File by lazy {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            if (File(dir, "data").isDirectory && File(dir, "ios").isDirectory) return@lazy dir
            dir = dir.parentFile
        }
        error(
            "No Lisu Ai repository root found above ${System.getProperty("user.dir")}. " +
            "The tests read corpus files from data/ and fixtures from ios/LisuKit/Tests."
        )
    }

    fun read(relative: String): String = File(root, relative).readText()

    fun exists(relative: String): Boolean = File(root, relative).isFile
}

/**
 * The recorded Python output every parity test is checked against.
 *
 * `mlx/swift_fixtures.py` writes these files from the Python build, and the Swift tests read the
 * same ones. That is the whole point of sharing them: a change in the Python pipeline has to fail
 * on both platforms instead of quietly diverging, and an Android port that disagrees with the
 * phone is a bug in the port, not a different correct answer.
 */
object Fixtures {
    val directory: File by lazy {
        val relative = "ios/LisuKit/Tests/LisuKitTests/Fixtures"
        val found = File(Repo.root, relative)
        if (!found.isDirectory) {
            error(
                "Fixtures are missing at $found. Generate them with " +
                "mlx/swift_fixtures.py --model <build>, the same way the Swift tests need them."
            )
        }
        found
    }

    fun read(name: String): String = File(directory, name).readText()

    fun exists(name: String): Boolean = File(directory, name).isFile
}

internal fun String.debug(): String = buildString {
    // Test output has to show control bytes; a raw one makes the report unreadable in a terminal.
    for (character in this@debug) {
        val code = character.code
        when {
            code < 0x20 -> append("\\u").append("%04X".format(code))
            else -> append(character)
        }
    }
}
