package dev.siga.lisuapp

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.siga.lisukit.AppTheme

/**
 * The one activity. Everything above it is Compose; everything below it is LisuKit.
 *
 * Two reasons it is this thin. The theme has to be read before the first frame -- iOS reads
 * `@AppStorage` at `init` for the same reason, and the note in that file says the first frame is
 * painted with the saved palette, so it never flashes the default first -- and the whole app has to
 * be inside one [ThemeScope], because a sheet opened from the chat must be in the same palette as
 * the chat behind it rather than in the system default.
 *
 * The self-test arrives here as an intent extra rather than a build variant: it is the same APK the
 * reviewer runs, asked to check itself, so nothing about the shipping build changes to make it
 * testable. With that extra the activity draws nothing, runs the check on a worker thread, writes
 * `files/selftest.json`, and finishes.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent?.getBooleanExtra(SelfTest.EXTRA, false) == true) {
            // A long extra is the documented spelling; a harness that passes `--es` is a long way
            // from the default, and 45 seconds of a phone's time is not worth arguing about.
            val budget = intent?.getLongExtra(SelfTest.BUDGET_EXTRA, SelfTest.defaultBudgetMs)
                ?.takeIf { it > 0 }
                ?: intent?.getStringExtra(SelfTest.BUDGET_EXTRA)?.toLongOrNull()?.takeIf { it > 0 }
                ?: SelfTest.defaultBudgetMs
            // Headless: no content view, no model on the UI thread. The file and the log lines are
            // the whole result, so there is nothing to draw while they are being produced.
            Thread {
                try {
                    SelfTest.run(this, budget)
                } catch (error: Throwable) {
                    // `SelfTest.run` writes a report for any failure of its own. Reaching here means
                    // it could not even do that, so say which, and still leave a readable log tail.
                    Log.e(SelfTest.TAG, "the self-test could not run: ${error.message ?: error.javaClass.simpleName}")
                    Log.i(SelfTest.TAG, "LISU_SELFTEST_DONE")
                } finally {
                    finish()
                }
            }.start()
            return
        }

        val storage = AppStorage.keyValue(this)

        setContent {
            // The saved theme before the first frame, then whatever Settings picks. One holder for
            // both, so the key is written in exactly one place.
            var theme by remember { mutableStateOf(AppStorage.savedTheme(storage)) }

            ThemeScope(theme) {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                val holder = remember { ModelHolder(context) }
                val runtime = remember {
                    ChatRuntime(context, AppStorage.chatStore(context), holder, scope)
                }

                DisposableEffect(Unit) {
                    onDispose { holder.close() }
                }

                AppNavigation(
                    runtime = runtime,
                    onThemeChange = { choice: AppTheme ->
                        AppStorage.saveTheme(storage, choice)
                        theme = choice
                    },
                )
            }
        }
    }
}
