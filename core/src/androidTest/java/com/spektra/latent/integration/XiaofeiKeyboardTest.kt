package com.spektra.latent.integration

import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.LatentApp
import com.spektra.latent.MainActivity
import com.spektra.latent.Startup
import com.spektra.latent.ui.LocalOverlays
import com.spektra.latent.ui.LocalShell
import com.spektra.latent.ui.Overlays
import com.spektra.latent.ui.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the real software keyboard and chat, including a long in-progress conversation. */
@RunWith(AndroidJUnit4::class)
class XiaofeiKeyboardTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun emptyChatKeepsHeaderAndComposerVisible() = checkKeyboard(emptyList())

    @Test fun activeConversationKeepsLatestReplyAboveComposer() = checkKeyboard(
        (1..12).flatMap { listOf(FilinLine(true, "Photo edit request $it"),
            FilinLine(false, "Reply $it: preview and editing progress.")) })

    private fun checkKeyboard(lines: List<FilinLine>) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val ready = withTimeout(60_000) { app.startup.first { it is Startup.Ready } } as Startup.Ready
        await("Application chat runtime did not finish loading") { app.integrations?.filin?.loaded?.value == true }
        val journal = FilinJournal(app.noBackupFilesDir)
        val original = journal.read()
        val record = FilinRecord(view = FilinView(lines = lines,
            phase = if (lines.isEmpty()) FilinPhase.Idle else FilinPhase.Thinking))
        journal.write(record)
        val host = Integrations(app, ready)
        withContext(Dispatchers.Main) { host.filin.initialize() }
        withTimeout(10_000) { host.filin.loaded.first { it } }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(
                            LocalShell provides Shell(app.getSharedPreferences("keyboard-test", 0)),
                            LocalOverlays provides Overlays(),
                        ) {
                            XiaofeiChat(host, host.providerStore, mutableStateOf(host.providerStore.load()),
                                Modifier.fillMaxSize(), openProvider = {}, navigation = {})
                        }
                    }
                }
                for (orientation in listOf(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)) {
                    scenario.onActivity { it.requestedOrientation = orientation }
                    await("Chat input missing") { input() != null }
                    SystemClock.sleep(500)
                    val headerLabel = com.spektra.latent.i18n.tr(com.spektra.latent.R.string.ui_0088)
                    await("Chat header missing") { find { it.contentDescription?.toString() == headerLabel } != null }
                    val headerBefore = bounds { it.contentDescription?.toString() == headerLabel }
                    val edit = input()!!
                    shell("input tap ${edit.centerX()} ${edit.centerY()}")
                    await("Software keyboard did not open") { imeHeight(scenario) > 0 }
                    SystemClock.sleep(600)
                    val headerAfter = bounds { it.contentDescription?.toString() == headerLabel }
                    assertEquals("Keyboard must not pan the header", headerBefore, headerAfter)
                    val visible = Rect()
                    scenario.onActivity { it.window.decorView.getWindowVisibleDisplayFrame(visible) }
                    val tolerance = (app.resources.displayMetrics.density * 2).toInt()
                    await("Composer ${input()} has not resized above the keyboard at $visible (orientation $orientation)") { input()?.bottom?.let { it <= visible.bottom + tolerance } == true }
                    val composer = input()!!
                    assertTrue("Composer $composer must fit above IME at ${visible.bottom}", composer.bottom <= visible.bottom + tolerance)
                    assertTrue("Composer must remain below the header", composer.top > headerAfter.bottom)
                    if (lines.isNotEmpty()) {
                        await("Latest reply missing after keyboard resize") { find { it.text?.toString()?.trim() == lines.last().text } != null }
                        val reply = bounds { it.text?.toString()?.trim() == lines.last().text }
                        assertTrue("Reply $reply must fit between header $headerAfter and composer $composer (orientation $orientation)",
                            reply.top >= headerAfter.bottom && reply.bottom <= composer.top)
                    }
                    shell("input keyevent 4")
                    await("Software keyboard did not close") { imeHeight(scenario) == 0 }
                }
            }
        } finally {
            journal.write(original)
            java.io.File(app.noBackupFilesDir, "xiaofei-conversations/${record.session}.json").delete()
        }
    }

    private fun input(): Rect? = find { it.className?.toString() == "android.widget.EditText" }
        ?.let { Rect().also(it::getBoundsInScreen) }
    private fun bounds(match: (AccessibilityNodeInfo) -> Boolean): Rect =
        Rect().also { checkNotNull(find(match)) { "Chat element missing" }.getBoundsInScreen(it) }
    private fun find(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun walk(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            node.refresh()
            if (match(node)) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it)?.let { found -> return found } }
            return null
        }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::walk)
    }
    private fun imeHeight(scenario: ActivityScenario<MainActivity>): Int {
        var height = 0
        scenario.onActivity { height = ViewCompat.getRootWindowInsets(it.window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0 }
        return height
    }
    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { stream -> stream.readBytes() }
        }
    }
    private fun await(message: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail(message)
    }
}
