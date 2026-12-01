package com.spektra.latent.integration

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.plugin.Caller
import com.spektra.latent.plugin.Content
import com.spektra.latent.plugin.ToolResult
import com.spektra.latent.ui.darkroom.DarkroomState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AgentVisualsTest {
    @Test fun agentSeesOrderedQueueLiveEditsAndFreshEffectsWithoutChangingOriginals() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val ready = withTimeout(60_000) { app.startup.first { it !is Startup.Loading } } as Startup.Ready
        // A separate host and the instrumentation package's storage leave the user's app untouched.
        val host = Integrations(app, ready)
        withContext(Dispatchers.Main) { host.installBuiltins(app) }
        val input = File(app.cacheDir, "agent-visual-${System.nanoTime()}.jpg")
        val bitmap = Bitmap.createBitmap(360, 240, Bitmap.Config.ARGB_8888)
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            bitmap.setPixel(x, y, Color.rgb(20 + x * 180 / 360, 15 + y * 190 / 240, 50 + (x + y) * 100 / 600))
        }
        input.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }; bitmap.recycle()
        var added = emptyList<Long>()
        val editorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var editor: DarkroomState? = null
        try {
            val report = ready.library.import(listOf(Uri.fromFile(input), Uri.fromFile(input)))
            assertTrue(report.failed.toString(), report.failed.isEmpty())
            added = report.added; assertEquals(2, added.size)
            val id = added.first(); val order = added.reversed()
            val frame = checkNotNull(ready.library.frame(id))
            val originalHash = digest(frame.file.readBytes())
            withContext(Dispatchers.Main) {
                host.benchPhotos = { order }; host.currentPhoto = { id }; host.place.value = "library"
            }
            suspend fun call(name: String, args: JSONObject = JSONObject()): ToolResult =
                host.inside.callTool(name, args, Caller.INSIDE).also { assertFalse(it.content.filterIsInstance<Content.Text>().joinToString { t -> t.text }, it.isError) }
            fun ToolResult.json() = structured as JSONObject
            fun ToolResult.image(): ByteArray = content.filterIsInstance<Content.Image>().single().data.also {
                val decoded = BitmapFactory.decodeByteArray(it, 0, it.size)
                assertNotNull(decoded); assertTrue(maxOf(decoded.width, decoded.height) <= 960); decoded.recycle()
            }
            assertTrue(host.inside.toolsFor(Caller.INSIDE).map { it.name }.containsAll(VISUAL_TOOLS))
            val workspace = call("library__workspace").json()
            assertEquals(id, workspace.getJSONObject("current_photo").getLong("id"))
            assertEquals(order.first(), workspace.getJSONArray("photos").getJSONObject(0).getLong("id"))
            val contact = call("library__queue_preview"); contact.image()
            assertEquals(order.first(), contact.json().getJSONArray("photos").getJSONObject(0).getLong("id"))
            val source = call(PREVIEW_TOOL, obj("id" to id, "view" to "original")); val sourceBytes = source.image()
            val before = call(PREVIEW_TOOL); val beforeBytes = before.image()
            val changed = call("darkroom__edit", obj("id" to id, "patch" to "{\"exposure\":1}"))
            assertTrue(changed.json().getBoolean("saved"))
            assertNotEquals(before.json().getString("look_token"), changed.json().getString("look_token"))
            assertFalse(beforeBytes.contentEquals(changed.image()))
            val proof = call(PREVIEW_TOOL, obj("id" to id, "view" to "effect"))
            assertEquals(changed.json().getString("look_token"), proof.json().getString("look_token"))
            assertEquals(ready.library.frame(id)!!.revision, proof.json().getInt("revision"))
            // DSH reads MCP image content, rather than a filename or a textual placeholder.
            val wire = host.inside.callResult(proof).getJSONArray("content")
            val imageBlock = (0 until wire.length()).map(wire::getJSONObject).single { it.getString("type") == "image" }
            assertEquals("image/jpeg", imageBlock.getString("mimeType"))
            assertArrayEquals(proof.image(), android.util.Base64.decode(imageBlock.getString("data"), android.util.Base64.DEFAULT))
            assertArrayEquals(sourceBytes, call(PREVIEW_TOOL, obj("id" to id, "view" to "original")).image())

            // A slider value not yet committed to the library must be visible and survive a tool patch.
            withContext(Dispatchers.Main) {
                editor = DarkroomState(app, ready.library, ready.library.frame(id)!!, editorScope, true)
                host.darkroom = editor; host.darkroomFrame = id
                editor!!.change(editor!!.look.copy(exposure = .25f))
            }
            assertEquals(.25, call("darkroom__look", obj("id" to id)).json().getJSONObject("look").getDouble("exposure"), .0001)
            val current = call(PREVIEW_TOOL)
            assertEquals("adjustments", current.json().getString("view")); current.image()
            val decorated = call("darkroom__edit", obj("id" to id, "patch" to "{\"edge\":{\"on\":true},\"date\":{\"on\":true,\"manual\":\"2026-12-01\"}}"))
            assertEquals(.25, decorated.json().getJSONObject("look").getDouble("exposure"), .0001)
            assertNotEquals(current.json().getString("look_token"), decorated.json().getString("look_token")); decorated.image()
            withContext(Dispatchers.Main) {
                val l = editor!!.look
                editor!!.change(l.copy(model = l.model.copy(outputColorSpace = "Display P3", outputCctfEncoding = false)))
            }
            val wide = call(PREVIEW_TOOL, obj("id" to id, "view" to "effect")); wide.image()
            assertEquals("Display P3", wide.json().getJSONObject("look").getJSONObject("model").getString("outputColorSpace"))
            // Text-only routes still retain queue metadata but cannot request images.
            val prefs = app.getSharedPreferences("agent-provider-v1", android.content.Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean("imageInput", true)
            try {
                prefs.edit().putBoolean("imageInput", false).commit()
                assertTrue(host.inside.toolsFor(Caller.INSIDE).none { it.name in VISUAL_TOOLS })
                assertEquals(2, call("library__workspace").json().getInt("total"))
                val textEdit = call("darkroom__edit", obj("id" to id, "patch" to "{\"exposure\":0.5}"))
                assertTrue(textEdit.content.none { it is Content.Image })
            } finally { prefs.edit().putBoolean("imageInput", enabled).commit() }
            assertArrayEquals(originalHash, digest(frame.file.readBytes()))
        } finally {
            withContext(Dispatchers.Main) { editor?.dispose(); host.darkroom = null; host.darkroomFrame = null }
            editorScope.cancel()
            ready.library.delete(added)
            input.delete()
        }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
}
