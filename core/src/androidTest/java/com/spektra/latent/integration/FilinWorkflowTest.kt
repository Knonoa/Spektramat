package com.spektra.latent.integration

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.LatentApp
import com.spektra.latent.MainActivity
import com.spektra.latent.Startup
import com.spektra.latent.R
import com.spektra.latent.i18n.tr
import com.spektra.latent.model.StampContent
import com.spektra.latent.model.stampContent
import com.spektra.latent.plugin.*
import com.spektra.latent.ui.newsroom.Template
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercise the actual registry, UI callbacks, top Android window and approval gate.
 * The instrumentation package owns its catalogue. No provider or user photos are used. */
@RunWith(AndroidJUnit4::class)
class FilinWorkflowTest {
    private lateinit var host: Integrations
    private val library get() = host.ready.library

    private fun scenario(test: suspend (Long, List<Long>) -> Unit) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        withTimeout(60_000) { app.startup.first { it is Startup.Ready } }
        host = checkNotNull(app.integrations)
        val project = library.createProject("Bridge test ${System.nanoTime()}")
        val input = File.createTempFile("filin-workflow", ".jpg", app.cacheDir)
        try {
            val image = Bitmap.createBitmap(360, 240, Bitmap.Config.ARGB_8888)
            for (y in 0 until image.height) for (x in 0 until image.width) {
                image.setPixel(x, y, Color.rgb(35 + x / 2, 15 + y * 9 / 10, 20 + (x + y) / 3))
            }
            input.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
            image.recycle()
            val ids = library.import(List(3) { Uri.fromFile(input) }, project).added
            assertEquals(3, ids.size)
            ActivityScenario.launch(MainActivity::class.java).use {
                await("foreground") { host.visible && host.windows?.top?.name == "activity" && host.browse != null }
                val initial = call("app__pages").getJSONObject("surface")
                if (!initial.isNull("sheet")) {
                    android.util.Log.d("FilinWorkflowTest", "Dismissing startup sheet $initial")
                    call("app__back")
                    await("startup dismissed") { host.windows?.top?.sheet == null }
                }
                test(project, ids)
            }
        } finally {
            input.delete()
            library.removeProject(project, deleteFiles = true)
        }
        Unit
    }

    private suspend fun await(label: String, ready: () -> Boolean) {
        val done = withTimeoutOrNull(25_000) {
            while (!withContext(Dispatchers.Main) { ready() }) delay(60)
            true
        }
        if (done == null) fail("Waiting for $label. ${withContext(Dispatchers.Main) { host.surfaceState() }}")
    }

    private suspend fun tool(name: String, args: JSONObject = obj(), error: Boolean = false): ToolResult =
        host.inside.callTool(name, args, Caller.INSIDE).also {
            if (error != it.isError) {
                val message = it.content.filterIsInstance<Content.Text>().joinToString { part -> part.text }.take(400)
                fail("$name $message (expected error=$error). ${withContext(Dispatchers.Main) { host.surfaceState() }}")
            }
        }

    private suspend fun call(name: String, vararg args: Pair<String, Any?>) = tool(name, obj(*args)).structured as JSONObject

    private suspend fun approved(name: String, args: JSONObject, allow: Boolean = true, error: Boolean = !allow) = coroutineScope {
        val operation = async { tool(name, args, error) }
        val request = withTimeout(10_000) { host.approval.first { it != null }!! }
        request.answer.complete(if (allow) ConfirmDecision.ONCE else ConfirmDecision.DENIED)
        operation.await().structured as? JSONObject
    }

    @Test fun newsroomTracksCurrentDraftAndCannotOperateUnderlyingPage() = scenario { _, ids ->
        val privateNames = host.inside.toolsFor(Caller.INSIDE).map { it.name }.filter {
            it.startsWith("newsroom__") || it.startsWith("studio__") || it in listOf("app__controls","app__act","app__select_photos")
        }
        assertTrue(privateNames.containsAll(listOf("newsroom__edit", "studio__sync_plan", "app__act")))
        assertTrue(host.server.toolsFor(Caller.OUTSIDE).none { it.name in privateNames })
        assertTrue(host.server.callTool("newsroom__open", obj(), Caller.OUTSIDE).isError)
        assertTrue((host.server.callTool("app__pages", obj(), Caller.OUTSIDE).structured as JSONObject).isNull("surface"))
        assertEquals(Template.entries.size, (tool("newsroom__templates").structured as JSONArray).length())
        tool("newsroom__edit", obj("headline" to "fail"), error = true)
        call("newsroom__open", "photo" to ids[0])
        await("draft") { host.windows?.top?.name == "newsroom" && host.newsroom?.state()?.optBoolean("ready") == true }
        assertEquals("newsroom", call("app__pages").getJSONObject("surface").getString("window"))
        tool("app__open", obj("page" to "settings"), error = true)
        tool("library__open_photo", obj("id" to ids[1]), error = true)
        val first = call("newsroom__state")
        assertEquals(ids[0], first.getLong("photo"))
        tool("newsroom__edit", obj("photo" to ids[2], "host" to "not-a-host", "headline" to "no"), error = true)
        tool("newsroom__edit", obj("headline" to "x".repeat(55)), error = true)
        assertEquals(first.getString("draft"), call("newsroom__state").getString("draft"))
        call("newsroom__edit", "template" to "Orbit", "host" to "quark", "pose" to 6, "photo" to ids[1],
            "fit" to true, "headline" to "小菲演播室", "panel" to "Copy")
        tool("newsroom__export", obj("draft" to first.getString("draft")), error = true)
        await("new art and photo") { host.newsroom?.state()?.let { it.optLong("photo") == ids[1] && it.optBoolean("ready") } == true }
        val current = call("newsroom__state")
        assertNotEquals(current.getString("draft"), first.getString("draft"))
        assertEquals("小菲演播室", current.getJSONObject("content").getString("headline"))
        assertEquals(6, current.getJSONObject("content").getInt("pose"))
        assertEquals("Copy", current.getString("panel"))
        val preview = tool("newsroom__preview").content.filterIsInstance<Content.Image>().single().data
        val decoded = BitmapFactory.decodeByteArray(preview, 0, preview.size)
        assertEquals(960, decoded.width)
        assertEquals(540, decoded.height)
        decoded.recycle()
        val controls = call("app__controls").getJSONArray("controls")
        val back = (0 until controls.length()).map(controls::getJSONObject).first { it.getString("label") == tr(R.string.flow_back) }
        val request = obj("id" to back.getLong("id"), "label" to back.getString("label"))
        approved("app__act", request, allow = false)
        assertTrue(call("newsroom__state").getBoolean("open"))
        approved("app__act", request)
        await("dismissed") { host.windows?.top?.name == "activity" && host.newsroom == null }
        assertFalse(call("newsroom__state").getBoolean("open"))
        approved("app__act", request, error = true)
        call("newsroom__open", "photo" to ids[2])
        await("reopened") { host.windows?.top?.name == "newsroom" && host.newsroom != null }
        call("newsroom__close")
        await("closed") { host.windows?.top?.name == "activity" }
    }

    @Test fun projectSelectionVersionSafetyAndSyncUndo() = scenario { project, ids ->
        val source = ids.first()
        val targets = ids.drop(1).reversed()
        val selected = JSONArray(targets)
        call("studio__browse", "tab" to "projects", "project" to project)
        await("project selection") { host.windows?.top?.selection?.name == "project" }
        call("app__select_photos", "ids" to selected)
        await("selection order") { host.windows?.top?.selection?.ids == targets }
        tool("app__select_photos", obj("ids" to JSONArray(listOf(Long.MAX_VALUE))), error = true)
        assertEquals(selected.toString(), call("app__pages").getJSONObject("surface").getJSONArray("selected_ids").toString())
        call("studio__mark", "ids" to selected, "rating" to 4)
        assertTrue(targets.all { library.frame(it)?.rating == 4 })
        call("app__back")
        await("end multi-select") { host.windows?.top?.selection?.ids?.isEmpty() == true }
        assertEquals(project, call("app__pages").getJSONObject("surface").getJSONObject("details").getLong("project"))
        call("app__back")
        await("back to all projects") { host.pageDetails?.invoke()?.isNull("project") == true }
        call("studio__browse", "tab" to "workbench", "project" to project)
        call("library__open_photo", "id" to source)
        await("editor") { host.darkroomFrame == source && host.editPanel != null }
        tool("studio__date_back", obj("id" to source, "date" to "2025-02-29"), error = true)
        call("studio__date_back", "id" to source, "date" to "2024-02-29", "content" to "Both", "opacity" to 76)
        val stamp = library.frame(source)!!.look
        assertEquals(StampContent.Both, stamp.stampContent)
        assertEquals(76f, stamp.date.opacity, 0f)
        val version = call("studio__save_version", "id" to source, "name" to "Keep").getLong("version")
        call("studio__date_back", "id" to source, "opacity" to 30)
        val restore = obj("id" to source, "version" to version)
        approved("studio__restore_version", restore, allow = false)
        assertEquals(30f, library.frame(source)!!.look.date.opacity, 0f)
        approved("studio__restore_version", restore)
        assertEquals(stamp, library.frame(source)!!.look)
        assertTrue(library.versions(source).any { it.look.date.opacity == 30f })
        val defaults = call("studio__sync_plan", "source" to source, "ids" to selected)
        assertTrue(defaults.getJSONArray("other_differences").toString().contains("Border"))
        val plan = call("studio__sync_plan", "source" to source, "ids" to selected, "parts" to JSONArray(listOf("Border")))
        assertEquals(selected.toString(), plan.getJSONArray("changed_ids").toString())
        val confirm = obj("plan" to plan.getString("plan"), "source" to source, "ids" to selected)
        approved("studio__sync_apply", confirm, allow = false)
        assertTrue(targets.all { library.frame(it)!!.look.date.opacity == 100f })
        assertEquals(2, approved("studio__sync_apply", confirm)!!.getInt("synced"))
        assertTrue(targets.all { library.frame(it)!!.look.date.opacity == 76f && library.frame(it)!!.look.date.manual.isEmpty() })
        approved("studio__sync_apply", confirm, error = true)
        assertEquals(2, approved("studio__undo_sync", obj("project" to project))!!.getInt("restored"))
        assertTrue(targets.all { library.frame(it)!!.look.date.opacity == 100f })
        call("studio__panel", "panel" to "versions")
        await("version sheet") { host.windows?.top?.sheet != null }
        assertTrue(call("app__pages").getJSONObject("surface").getBoolean("dialog"))
        call("app__back")
        await("back from versions") { host.windows?.top?.sheet == null }
        call("studio__panel", "panel" to "versions")
        approved("app__act", button("Keep"))
        await("version comparison") { host.windows?.top?.activeControls?.proof != null }
        assertEquals("Keep", call("app__controls").getJSONObject("proof").getString("right"))
        call("app__back")
        await("version list") { host.windows?.top?.activeControls?.proof == null }
        call("app__back")
        await("versions dismissed") { host.windows?.top?.sheet == null }
    }

    private suspend fun controls(): List<JSONObject> {
        val rows = mutableListOf<JSONObject>()
        do {
            val result = call("app__controls", "offset" to rows.size)
            val page = result.getJSONArray("controls")
            if (page.length() == 0) break
            rows += (0 until page.length()).map(page::getJSONObject)
        } while (rows.size < result.getInt("total"))
        return rows
    }

    private suspend fun button(label: String): JSONObject {
        var labels = emptyList<String>()
        val found = withTimeoutOrNull(8_000) {
            var item: JSONObject? = null
            while (item == null) {
                val current = controls()
                labels = current.map { it.getString("label") }
                item = current.firstOrNull { it.getString("label") == label && it.getBoolean("enabled") }
                if (item == null) delay(120)
            }
            item
        }
        checkNotNull(found) { "Missing $label among $labels" }
        return obj("id" to found.getLong("id"), "label" to label)
    }

    @Test fun frontControlsFollowNestedProofAndKeepSourceAndSelectionOnReturn() = scenario { project, ids ->
        val source = ids.first()
        val targets = ids.drop(1).reversed()
        call("studio__browse", "tab" to "workbench", "project" to project)
        call("library__open_photo", "id" to source)
        await("source") { host.darkroomFrame == source && host.editPanel != null }
        call("studio__date_back", "id" to source, "date" to "2026-11-05", "opacity" to 60)
        val old = button(tr(R.string.flow_sync))
        call("library__open_photo", "id" to ids.last())
        await("other photo") { host.darkroomFrame == ids.last() }
        approved("app__act", old, error = true)
        call("library__open_photo", "id" to source)
        await("back at source") { host.darkroomFrame == source }
        assertTrue("Returning editor should still accept the current photo",
            withContext(Dispatchers.Main) { host.darkroom!!.prepareSync() })
        val sync = button(tr(R.string.flow_sync))
        approved("app__act", sync)
        await("sync targets") { host.windows?.top?.name == "sync" && host.windows?.top?.selection?.reference == source }
        tool("app__select_photos", obj("ids" to JSONArray(listOf(source))), error = true)
        call("app__select_photos", "ids" to JSONArray(targets))
        val next = button(tr(R.string.sync_pick_next, targets.size))
        approved("app__act", next)
        await("confirmation sheet") { host.windows?.top?.sheet != null }
        tool("app__select_photos", obj("ids" to JSONArray()), error = true)
        approved("app__act", button(tr(R.string.sync_include_parts)))
        approved("app__act", button(tr(R.string.batch_proof_sync)))
        await("proof owns the window") { host.windows?.top?.name == "batch_proof" }
        assertTrue(controls().none { it.getString("label") == tr(R.string.sync_confirm, targets.size) })
        val inspect = button("${tr(R.string.lab_compare)} · ${targets.first()}")
        approved("app__act", inspect)
        await("comparison proof") { host.windows?.top?.activeControls?.proof != null }
        val proofId = call("app__controls").getJSONObject("proof").getString("id")
        val bytes = tool("app__proof", obj("id" to proofId)).content.filterIsInstance<Content.Image>().single().data
        val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertTrue(image.width in 6..960 && image.height in 1..640)
        image.recycle()
        call("app__back")
        await("comparison dismissed") { host.windows?.top?.activeControls?.proof == null }
        tool("app__proof", obj("id" to proofId), error = true)
        call("app__back")
        await("sheet restored") { host.windows?.top?.name == "sync" && host.windows?.top?.sheet != null }
        call("app__back")
        await("selection retained") { host.windows?.top?.let { it.sheet == null && it.selection?.ids == targets } == true }
        approved("app__act", next, error = true)
        approved("app__act", button(tr(R.string.sync_pick_next, targets.size)))
        await("sheet reopened") { host.windows?.top?.sheet != null }
        approved("app__act", button(tr(R.string.sync_include_parts)))
        approved("app__act", button(tr(R.string.sync_confirm, targets.size)))
        await("review after sync") { host.windows?.top?.name == "activity" && host.darkroomFrame == targets.first() }
        assertTrue(targets.all { library.frame(it)!!.look.date.opacity == 60f })
        assertEquals(2, approved("studio__undo_sync", obj("project" to project))!!.getInt("restored"))
    }

    @Test fun projectStyleUsesOriginalsDeduplicatesReferencesAndNeverMutatesSources() = scenario { project, ids ->
        val before = ids.map { library.frame(it)!!.revision }
        val result = call("studio__style_from_photos", "project" to project, "name" to "Test style", "ids" to JSONArray(ids))
        assertEquals(1, result.getInt("references"))
        val data = call("studio__style_spectrum", "project" to project, "style" to result.getLong("style"))
        assertTrue(data.getBoolean("estimated"))
        assertEquals(380, data.getInt("start_nm"))
        for (zone in listOf("shadows", "midtones", "highlights")) {
            val spectrum = data.getJSONArray(zone)
            assertEquals(81, spectrum.length())
            assertEquals(1.0, (0 until spectrum.length()).maxOf { spectrum.getDouble(it) }, .0001)
        }
        assertEquals(before, ids.map { library.frame(it)!!.revision })
        tool("studio__style_from_photos", obj("project" to project, "name" to "", "ids" to JSONArray(ids)), error = true)
        assertEquals(1, library.projectStyles(project).size)
    }

    @Test fun workbenchAndPageNavigationOfferOnlyForegroundActions() = scenario { project, ids ->
        call("studio__browse", "tab" to "workbench", "project" to project)
        call("library__open_photo", "id" to ids.first())
        await("workbench") { host.darkroomFrame == ids.first() && host.editPanel != null }
        for (panel in listOf("match","fit","recipe","mark","versions","print")) {
            call("studio__panel", "panel" to panel)
            await(panel) { host.windows?.top?.sheet != null }
            await("controls in $panel") { host.windows?.top?.activeControls?.size?.let { it > 0 } == true }
            call("app__back")
            await("dismiss $panel") { host.windows?.top?.sheet == null }
        }
        for (page in listOf("table", "prints", "settings", "monitor", "library")) {
            call("app__open", "page" to page)
            await("load $page") { host.place.value == page && host.windows?.top?.name == "activity" }
            delay(520)
            val labels = controls().map { it.getString("label") }
            assertTrue("Empty $page", labels.isNotEmpty())
            if (page != "library") assertFalse("Stale workbench controls on $page", tr(R.string.flow_sync) in labels)
            if (page == "settings") {
                assertFalse(tr(R.string.ui_0024) in labels)
                assertFalse(tr(R.string.ui_0017) in labels)
            }
            if (host.windows?.top?.sheet != null) {
                call("app__back")
                await("dismiss notification") { host.windows?.top?.sheet == null }
            }
        }
    }
}
