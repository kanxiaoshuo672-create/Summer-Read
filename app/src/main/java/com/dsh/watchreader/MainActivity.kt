package com.dsh.watchreader

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember

sealed interface Dest {
    data object Onboarding : Dest
    data object Library : Dest
    data object Settings : Dest
    data object Import : Dest
    data object Transfer : Dest
    data object Stats : Dest
    data object Bookmarks : Dest
    data object Backup : Dest
    data class Reader(val file: String, val chapter: Int = -1, val offset: Int = 0) : Dest
}

class MainActivity : ComponentActivity() {

    private lateinit var appState: AppState

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setDecorFitsSystemWindows(false)
        appState = AppState(this)
        appState.applyBrightness(window)
        handleIntent(intent)
        setContent {
            SummerReadTheme(appState.theme, appState.dpi) {
                AppRoot(appState)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        window.decorView.windowInsetsController?.apply {
            hide(android.view.WindowInsets.Type.systemBars())
            systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val uris = Importer.fromIntent(intent)
        if (uris.isEmpty()) return
        val resolver = contentResolver
        val dir = Books.dir(this)
        Thread({
            for (uri in uris) runCatching { Importer.copy(resolver, uri, dir) }
            runOnUiThread { appState.touchLibrary() }
        }, "import-shared").start()
    }
}

@Composable
private fun AppRoot(state: AppState) {
    val initial = remember { if (state.onboardingDone) Dest.Library else Dest.Onboarding }
    val stack = remember { mutableStateListOf<Dest>(initial) }
    val current = stack.lastOrNull() ?: Dest.Library

    fun push(dest: Dest) {
        if (stack.lastOrNull() == dest) return
        stack.add(dest)
    }

    fun pop() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    BackHandler(enabled = stack.size > 1) { pop() }

    AnimatedContent(
        targetState = current,
        transitionSpec = {
            (fadeIn(tween(170)) + scaleIn(initialScale = 0.97f, animationSpec = tween(220)))
                .togetherWith(fadeOut(tween(90)))
        },
        label = "screen",
    ) { dest ->
        when (dest) {
            Dest.Onboarding -> OnboardingScreen(
                onDone = {
                    state.setOnboardingDone()
                    stack.clear()
                    stack.add(Dest.Library)
                },
            )

            Dest.Library -> LibraryScreen(
                state = state,
                onOpen = { file, chapter, offset -> push(Dest.Reader(file.name, chapter, offset)) },
                onSettings = { push(Dest.Settings) },
                onImport = { push(Dest.Import) },
                onStats = { push(Dest.Stats) },
                onBookmarks = { push(Dest.Bookmarks) },
            )

            Dest.Settings -> SettingsScreen(
                state = state,
                onBack = { pop() },
                onBackup = { push(Dest.Backup) },
            )

            Dest.Stats -> StatsScreen(
                onOpen = { name, chapter, offset -> push(Dest.Reader(name, chapter, offset)) },
                onBack = { pop() },
            )

            Dest.Bookmarks -> BookmarksScreen(
                onOpen = { name, chapter, offset -> push(Dest.Reader(name, chapter, offset)) },
                onBack = { pop() },
            )

            Dest.Backup -> BackupScreen(onBack = { pop() })

            Dest.Import -> ImportScreen(
                state = state,
                onBack = { pop() },
                onTransfer = { push(Dest.Transfer) },
            )

            Dest.Transfer -> TransferScreen(state = state, onBack = { pop() })

            is Dest.Reader -> ReaderScreen(
                state = state,
                dest = dest,
                onExit = { pop() },
                onSettings = { push(Dest.Settings) },
            )
        }
    }
}
