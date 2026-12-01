package com.spektra.latent.integration

import android.util.AtomicFile
import com.spektra.latent.agent.AgentCheckpoint
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

internal data class FilinLine(val mine: Boolean, val text: String)
internal enum class FilinPhase { Idle, Starting, Thinking, RunningTool, ForegroundNeeded, ApprovalNeeded, Stopping, Done, Failed, Interrupted, Stopped, ResumeAvailable }
internal data class FilinStep(val index: Int, val title: String, val success: Boolean? = null)
internal data class FilinView(
    val lines: List<FilinLine> = emptyList(),
    val steps: List<FilinStep> = emptyList(),
    val phase: FilinPhase = FilinPhase.Idle,
    val detail: String = "",
) {
    val running get() = phase in setOf(FilinPhase.Starting, FilinPhase.Thinking, FilinPhase.RunningTool,
        FilinPhase.ForegroundNeeded, FilinPhase.ApprovalNeeded, FilinPhase.Stopping)
}

internal data class FilinWork(val id: String, val message: String, val checkpoint: AgentCheckpoint, val pendingEffects: Boolean = false)
internal data class FilinRecord(
    val session: String = UUID.randomUUID().toString(),
    val provider: String = "",
    val history: String = "[]",
    val work: FilinWork? = null,
    val view: FilinView = FilinView(),
    val dshSession: String? = null,
    val title: String = view.lines.firstOrNull { it.mine }?.text.orEmpty(),
) {
    fun afterProcessLoss(): FilinRecord {
        if (work == null) return this
        if (work.pendingEffects) return finish(FilinPhase.Interrupted,
            "上次在执行工具期间中断。部分操作可能已生效，已停止以避免重复执行。请先检查照片、项目或冲印队列。")
        return copy(view = view.copy(phase = FilinPhase.ResumeAvailable, detail = "已保存进度，可以从上一步继续。"))
    }

    fun finish(phase: FilinPhase, detail: String, reply: String? = null, nextHistory: String = history): FilinRecord = copy(
        title = title.ifBlank { view.lines.firstOrNull { it.mine }?.text.orEmpty() },
        history = nextHistory, work = null, view = view.copy(phase = phase, detail = detail,
            lines = (view.lines + listOfNotNull(reply?.let { FilinLine(false, it.take(24_000)) })).takeLast(48)),
    )
}

internal data class FilinConversation(val id: String, val title: String, val phase: FilinPhase, val updated: Long,
    val readToken: String, val unread: Boolean = false)

internal fun FilinRecord.conversation(updated: Long) = FilinConversation(session,
    title.ifBlank { view.lines.firstOrNull { it.mine }?.text.orEmpty() }.trim().replace(Regex("\\s+"), " ").ifBlank { "新对话" },
    view.phase, updated, view.lines.lastOrNull { !it.mine }?.text?.hashCode()?.toString().orEmpty())

/** Only one runtime writes this file. No API credentials are contained in it. */
internal class FilinJournal(directory: File) {
    private val file = AtomicFile(File(directory, "filin-session-v1.json"))
    private val conversations = File(directory, "xiaofei-conversations")

    fun clear() {
        eraseLocalTree(conversations)
        file.delete()
    }

    fun records(): List<FilinConversation> = conversations.listFiles().orEmpty()
        .filter { it.extension == "json" }.mapNotNull { entry -> runCatching {
            decode(JSONObject(AtomicFile(entry).readFully().toString(Charsets.UTF_8))).conversation(entry.lastModified())
        }.getOrNull() }.sortedByDescending { it.updated }

    fun read(session: String): FilinRecord {
        require(session.matches(Regex("[a-zA-Z0-9-]{1,80}")))
        return decode(JSONObject(AtomicFile(File(conversations, "$session.json")).readFully().toString(Charsets.UTF_8)))
    }

    fun read(): FilinRecord = try {
        decode(JSONObject(file.readFully().toString(Charsets.UTF_8)))
    } catch (_: FileNotFoundException) {
        FilinRecord()
    }

    fun write(record: FilinRecord) {
        val data = encode(record).toString().toByteArray(Charsets.UTF_8)
        check(data.size <= 16 * 1024 * 1024) { "小菲任务记录过大。" }
        // Save every conversation before moving the current pointer; a new chat never erases the old one.
        check(conversations.isDirectory || conversations.mkdirs())
        require(record.session.matches(Regex("[a-zA-Z0-9-]{1,80}")))
        write(AtomicFile(File(conversations, "${record.session}.json")), data)
        write(file, data)
    }

    private fun write(target: AtomicFile, data: ByteArray) {
        val output = target.startWrite()
        try {
            output.write(data)
            target.finishWrite(output)
        } catch (e: Exception) {
            target.failWrite(output)
            throw e
        }
    }

    private fun encode(r: FilinRecord) = JSONObject().put("v", 1).put("session", r.session).put("provider", r.provider)
        .put("dshSession", r.dshSession).put("title", r.title.ifBlank { r.view.lines.firstOrNull { it.mine }?.text.orEmpty() })
        .put("history", r.history).put("phase", r.view.phase.name).put("detail", r.view.detail)
        .put("lines", JSONArray(r.view.lines.map { JSONObject().put("mine", it.mine).put("text", it.text) }))
        .put("steps", JSONArray(r.view.steps.map { JSONObject().put("index", it.index).put("title", it.title).put("ok", it.success ?: JSONObject.NULL) }))
        .put("work", r.work?.let { w -> JSONObject().put("id", w.id).put("message", w.message).put("messages", w.checkpoint.messages)
            .put("rounds", w.checkpoint.rounds).put("calls", w.checkpoint.toolCalls).put("pending", w.pendingEffects) } ?: JSONObject.NULL)

    private fun decode(o: JSONObject): FilinRecord {
        check(o.getInt("v") == 1)
        val lines = o.getJSONArray("lines")
        val steps = o.getJSONArray("steps")
        val work = o.optJSONObject("work")?.let { w ->
            FilinWork(w.getString("id"), w.getString("message"),
                AgentCheckpoint(w.getString("messages"), w.getInt("rounds"), w.getInt("calls")), w.getBoolean("pending"))
        }
        return FilinRecord(o.getString("session"), o.getString("provider"), o.getString("history"), work,
            FilinView(List(lines.length()) { i -> lines.getJSONObject(i).let { FilinLine(it.getBoolean("mine"), it.getString("text")) } },
                List(steps.length()) { i -> steps.getJSONObject(i).let { FilinStep(it.getInt("index"), it.getString("title"), if (it.isNull("ok")) null else it.getBoolean("ok")) } },
                FilinPhase.valueOf(o.getString("phase")), o.getString("detail")),
            o.optString("dshSession").takeIf { it.isNotBlank() && it != "null" },
            o.optString("title").ifBlank {
                (0 until lines.length()).firstOrNull { lines.getJSONObject(it).getBoolean("mine") }
                    ?.let { lines.getJSONObject(it).getString("text") }.orEmpty()
            })
    }
}
