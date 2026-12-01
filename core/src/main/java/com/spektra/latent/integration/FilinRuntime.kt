package com.spektra.latent.integration

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Intent
import com.spektra.latent.LatentApp
import com.spektra.latent.agent.ProviderConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Only tool calls from the service-owned run get the background waiting policy. */
internal class FilinTurn(val status: (FilinPhase, String) -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<FilinTurn>
}

/** Main-thread owner of the chat view and journal. The service, not Compose, runs the tools. */
internal class FilinRuntime(private val app: LatentApp, private val host: Integrations, private val store: ProviderStore) {
    private val journal = FilinJournal(app.noBackupFilesDir)
    private var record = FilinRecord()
    private val _view = MutableStateFlow(FilinView(phase = FilinPhase.Starting, detail = tr(R.string.ui_1000)))
    val view = _view.asStateFlow()
    val loaded = MutableStateFlow(false)
    private val readState = app.getSharedPreferences("xiaofei-read-v1", android.content.Context.MODE_PRIVATE)
    private val _conversations = MutableStateFlow<List<FilinConversation>>(emptyList())
    val conversations = _conversations.asStateFlow()
    val session = MutableStateFlow(record.session)
    private val startingId = MutableStateFlow<String?>(null)
    private var starting: String?
        get() = startingId.value
        set(value) { startingId.value = value }
    private var runner: Job? = null
    private var stopNote: String? = null
    private var rejectedId: String? = null
    private var updating = false

    fun initialize() {
        app.scope.launch {
            val initial = runCatching { withContext(Dispatchers.IO) { journal.read() } }.getOrElse {
                FilinRecord(view = FilinView(phase = FilinPhase.Failed, detail = tr(R.string.ui_1001)))
            }
            val recovered = if (!app.dsh.enabled.value && initial.work != null)
                initial.finish(FilinPhase.Stopped, tr(R.string.ui_0952))
            else initial.afterProcessLoss()
            // Also migrates the previous single-session journal into the conversation library.
            runCatching { withContext(Dispatchers.IO) { journal.write(recovered) } }
            val saved = withContext(Dispatchers.IO) { journal.records() }
            _conversations.value = saved.map(::withReadState)
            publish(recovered)
            loaded.value = true
        }
    }

    fun submit(config: ProviderConfig, message: String): Boolean {
        if (!app.dsh.enabled.value || !loaded.value || starting != null || runner != null || updating || record.work != null) return false
        val next = try {
            config.endpoint()
            val provider = identity(config)
            val base = when {
                record.provider == provider -> record
                record.provider.isBlank() && record.view.lines.isEmpty() -> record.copy(provider = provider)
                else -> FilinRecord(provider = provider)
            }
            val checkpoint = com.spektra.latent.agent.AgentCheckpoint("[]")
            base.copy(title = base.title.ifBlank { base.view.lines.firstOrNull { it.mine }?.text ?: message },
                work = FilinWork(UUID.randomUUID().toString(), message, checkpoint), view = FilinView(
                lines = (base.view.lines + FilinLine(true, message)).takeLast(48), phase = FilinPhase.Starting, detail = tr(R.string.ui_1002)))
        } catch (_: Exception) {
            _view.value = record.view.copy(phase = FilinPhase.Failed, detail = tr(R.string.ui_1003))
            return false
        }
        start(next)
        return true
    }

    fun resume() {
        if (!app.dsh.enabled.value || !loaded.value || starting != null || runner != null || updating || record.work == null) return
        start(record.copy(view = record.view.copy(phase = FilinPhase.Starting, detail = tr(R.string.ui_1004))))
    }

    private fun start(next: FilinRecord) {
        val id = checkNotNull(next.work).id
        starting = id
        _view.value = next.view
        // Write the durable intent before starting Android's service. If the process dies in
        // the hand-off window, the next process still has a complete task to recover.
        app.scope.launch {
            try {
                commit(next)
                if (stopNote != null || !app.dsh.enabled.value) {
                    terminal(FilinPhase.Stopped, stopNote ?: tr(R.string.ui_1005))
                    return@launch
                }
                try {
                    app.startForegroundService(Intent(app, FilinService::class.java).putExtra(FilinService.WORK_ID, id))
                } catch (_: Exception) {
                    startRejected(id)
                    return@launch
                }
            } catch (_: Exception) {
                _view.value = record.view.copy(phase = if (record.work != null) FilinPhase.ResumeAvailable else FilinPhase.Failed,
                    detail = tr(R.string.ui_1006))
            } finally {
                starting = null
                if (record.work == null) rejectedId = null
                if (runner == null && record.work == null) stopNote = null
            }
        }
    }

    fun startRejected(id: String?) {
        if (id == null) return
        if (starting == id) rejectedId = id
        else if (record.work?.id == id && runner == null && !updating) app.scope.launch {
            updating = true
            try { terminal(FilinPhase.Failed, FGS_REJECTED) }
            finally { updating = false }
        }
    }

    fun stop(id: String? = null, note: String = tr(R.string.ui_1007)) {
        if (id != null && id != record.work?.id && id != starting) return
        if (record.work == null && starting == null) return
        stopNote = note
        _view.value = _view.value.copy(phase = FilinPhase.Stopping, detail = tr(R.string.ui_1008))
        runner?.cancel()
        if (starting == null && runner == null && !updating) {
            updating = true
            app.scope.launch {
                try { terminal(FilinPhase.Stopped, note) }
                finally { stopNote = null; updating = false }
            }
        }
    }

    fun resetConversation() {
        if (!loaded.value || starting != null || runner != null || updating || record.work != null) return
        if (record.view.lines.isEmpty()) return
        updating = true
        app.scope.launch {
            try { commit(FilinRecord()) }
            catch (_: Exception) { _view.value = record.view.copy(detail = tr(R.string.ui_1009)) }
            finally { updating = false }
        }
    }

    suspend fun clearConversations() = withContext(Dispatchers.Main.immediate) {
        check(loaded.value && starting == null && runner == null && !updating && record.work == null) {
            tr(R.string.ui_0051)
        }
        updating = true
        try {
            withContext(NonCancellable) {
                app.dsh.clearConversationStorage()
                withContext(Dispatchers.IO) { journal.clear() }
                check(readState.edit().clear().commit()) { tr(R.string.ui_1010) }
                _conversations.value = emptyList()
                commit(FilinRecord())
            }
        } finally { updating = false }
    }

    fun selectConversation(id: String) {
        if (id == record.session || !loaded.value || starting != null || runner != null || updating || record.work != null) return
        updating = true
        app.scope.launch {
            try { commit(withContext(Dispatchers.IO) { journal.read(id) }.afterProcessLoss()) }
            catch (_: Exception) { _view.value = record.view.copy(detail = tr(R.string.ui_1011)) }
            finally { updating = false }
        }
    }

    fun markRead() {
        val item = record.conversation(0)
        readState.edit().putString(item.id, item.readToken).apply()
        _conversations.value = _conversations.value.map(::withReadState)
    }

    private fun withReadState(item: FilinConversation) = item.copy(unread = item.readToken.isNotEmpty() &&
        item.readToken != readState.getString(item.id, ""))

    suspend fun run(requestedId: String?) {
        loaded.first { it }
        startingId.first { it == null }
        val work = record.work ?: run { stopNote = null; return }
        if ((requestedId != null && requestedId != work.id) || runner != null || updating) return
        runner = currentCoroutineContext().job
        try {
            if (stopNote != null || !app.dsh.enabled.value) { terminal(FilinPhase.Stopped, stopNote ?: tr(R.string.ui_1005)); return }
            val config = store.load()
            if (identity(config) != record.provider || config.key.isBlank()) {
                terminal(FilinPhase.Interrupted, tr(R.string.ui_1012))
                return
            }
            runDsh(config, work)
        } catch (_: TimeoutCancellationException) {
            terminal(FilinPhase.Interrupted, tr(R.string.ui_1013))
        } catch (e: CancellationException) {
            terminal(if (stopNote == null) FilinPhase.Interrupted else FilinPhase.Stopped,
                stopNote ?: tr(R.string.ui_1014))
            throw e
        } catch (e: Exception) {
            val detail = when (e) {
                is IllegalArgumentException, is IllegalStateException -> e.message?.take(300) ?: tr(R.string.ui_1015)
                else -> tr(R.string.ui_1016)
            }
            // why, for the person who has to find out: the log holds the exception, never a key
            android.util.Log.w("FilinUbuntu", "a task did not finish (${e.javaClass.simpleName}): ${e.message?.take(300)}", e)
            terminal(FilinPhase.Failed, tr(R.string.ui_1017, (detail)))
        } finally { runner = null; stopNote = null }
    }

    private suspend fun runDsh(config: ProviderConfig, work: FilinWork) {
        var engine: DshClient? = null
        var session: String? = null
        var admitted = false
        var settled = false
        try {
            status(FilinPhase.Starting, tr(R.string.ui_1018))
            val client = app.dsh.engine(config).also { engine = it }
            val id = (record.dshSession ?: client.create().also {
                commit(record.copy(dshSession = it))
            }).also { session = it }
            // The reasoning level is the route's own default, written next to the model it was checked with.
            client.prepare(id, config.model, config.reasoning.takeUnless { it == "auto" })
            // Once dispatch is possible, process loss cannot safely imply a replay.
            commit(record.copy(work = checkNotNull(record.work).copy(pendingEffects = true)))
            currentCoroutineContext().ensureActive()
            app.dsh.activeTools(DshToolScope(currentCoroutineContext().job, FilinTurn(::status), before = { name ->
                val step = FilinStep(_view.value.steps.size + 1, (host.server.toolsFor(com.spektra.latent.plugin.Caller.INSIDE).firstOrNull { it.name == name }?.tool?.title ?: name).take(120))
                check(step.index <= 16) { tr(R.string.ui_1019) }
                commit(record.copy(view = _view.value.copy(phase = FilinPhase.RunningTool,
                    detail = tr(R.string.ui_1020, (step.title)), steps = _view.value.steps + step)))
                step.index
            }, after = { index, ok ->
                commit(record.copy(view = _view.value.copy(phase = FilinPhase.Thinking,
                    detail = if (ok) tr(R.string.ui_1021, (index)) else tr(R.string.ui_1022, (index)),
                    steps = _view.value.steps.map { if (it.index == index) it.copy(success = ok) else it })))
            }))
            val before = client.cursor(id)
            admitted = true // a failed transport may still have accepted the prompt
            client.prompt(id, work.id, work.message)
            if (_view.value.phase == FilinPhase.Starting) status(FilinPhase.Thinking, tr(R.string.ui_1023))
            val reply = withTimeout(9 * 60 * 1000L) {
                var seen = before
                var outcome: DshTurnResult? = null
                while (outcome == null) {
                    val head = client.cursor(id)
                    if (head > seen) {
                        outcome = dshTurn(client.snapshot(id, head), work.id)
                        seen = head
                    }
                    if (outcome == null) delay(850)
                }
                outcome
            }
            settled = true
            val (phase, detail) = when (reply.kind) {
                "completed" -> FilinPhase.Done to if (_view.value.steps.any { it.success == false }) tr(R.string.ui_1024) else tr(R.string.ui_1025)
                "aborted" -> FilinPhase.Stopped to tr(R.string.ui_1026)
                else -> FilinPhase.Failed to failureDetail(reply, config.key)
            }
            commit(record.copy(view = _view.value).finish(phase, detail, reply.text.ifBlank { detail }))
        } finally {
            app.dsh.activeTools(null)
            val client = engine
            val id = session
            if (admitted && !settled && client != null && id != null) withContext(NonCancellable) {
                // Cancel acknowledges the request, not necessarily the end of the old turn.
                app.dsh.invalidateEngine()
                runCatching { client.cancel(id) }
            }
        }
    }

    fun currentWorkId() = starting ?: record.work?.id

    private fun status(phase: FilinPhase, detail: String) {
        if (stopNote == null) _view.value = _view.value.copy(phase = phase, detail = detail)
    }

    private suspend fun terminal(phase: FilinPhase, detail: String) {
        val next = record.copy(view = _view.value).finish(phase, detail, detail)
        try { commit(next) }
        catch (_: Exception) { publish(next.copy(view = next.view.copy(detail = tr(R.string.ui_1027, (detail))))) }
    }

    private suspend fun commit(next: FilinRecord) = withContext(NonCancellable) {
        withContext(Dispatchers.IO) { journal.write(next) }
        if (stopNote == null || !next.view.running) publish(next) else {
            record = next
            _view.value = next.view.copy(phase = FilinPhase.Stopping, detail = tr(R.string.ui_1008))
        }
    }

    private fun publish(next: FilinRecord) {
        val changed = next != record
        record = next; session.value = next.session; _view.value = next.view
        val prior = _conversations.value.firstOrNull { it.id == next.session }
        val item = withReadState(next.conversation(if (changed) System.currentTimeMillis() else prior?.updated ?: System.currentTimeMillis()))
        _conversations.value = (_conversations.value.filterNot { it.id == next.session } + item).sortedByDescending { it.updated }
    }

    private fun identity(config: ProviderConfig): String = MessageDigest.getInstance("SHA-256")
        .digest(listOf("dsh", config.provider.name, config.api.name, config.base.trimEnd('/')).joinToString("\u0000").toByteArray())
        .joinToString("") { "%02x".format(it) }
}

private const val FGS_REJECTED = "系统未允许启动后台任务，请在 Spektramat 前台重试。"

/**
 * Why a task did not finish. A service that refuses names the cause in its answer — a key it does
 * not know, a model it has not, an address it cannot find — and the engine repeats it, so that is
 * shown too: without it, a person who chose a provider has only a code to go by. The key itself
 * is left out, as it may be echoed by the service and this is kept in the record of the task.
 */
internal fun failureDetail(reply: DshTurnResult, key: String): String {
    val code = reply.code ?: reply.kind.take(32)
    val head = if (com.spektra.latent.i18n.Languages.initialized) tr(R.string.ui_1029, code) else "DSH 任务未完成（$code）。"
    val said = reply.error?.let { if (key.isBlank()) it else it.replace(key, "…") }?.take(240)?.trim().orEmpty()
    return if (said.isEmpty()) head else head + said
}
