package com.spektra.latent.integration

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import com.spektra.latent.agent.Api
import com.spektra.latent.agent.Provider
import com.spektra.latent.agent.ProviderConfig
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.plugin.ConfirmDecision
import com.spektra.latent.plugin.ConfirmRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class XiaofeiStorageTest {
    @Test fun clearingJournalRemovesAllConversationsButPreservesPhotosAndConfiguration() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "xiaofei-clear-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val original = File(directory, "original.jpg").apply { writeText("original") }
            val config = File(directory, "provider.json").apply { writeText("keep") }
            val journal = FilinJournal(directory)
            val a = FilinRecord(view = FilinView(lines = listOf(FilinLine(true, "第一段"))), dshSession = "engine-a")
            val b = FilinRecord(view = FilinView(lines = listOf(FilinLine(true, "第二段"))), dshSession = "engine-b")
            journal.write(a); journal.write(b)
            journal.clear()
            assertTrue(journal.records().isEmpty())
            assertTrue(journal.read().view.lines.isEmpty())
            assertNull(journal.read().dshSession)
            assertEquals("original", original.readText())
            assertEquals("keep", config.readText())
            journal.write(FilinRecord())
            assertEquals(1, journal.records().size)
            assertTrue(journal.read().view.lines.isEmpty())
            assertThrows(java.io.FileNotFoundException::class.java) { journal.read(a.session) }
        } finally { directory.deleteRecursively() }
    }

    @Test fun bundledSkillsInstallAndRefreshWithoutTouchingRuntimeOrSessions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = File(context.cacheDir, "xiaofei-skills-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val keep = File(state, "original.jpg").apply { writeText("keep") }
            BundledSkills.install(context, state)
            assertEquals(3, File(state, "bundled-skills").listFiles()!!.size)
            BundledSkills.names.forEach { name ->
                val skill = File(state, "bundled-skills/$name/SKILL.md")
                assertTrue(skill.readText().contains("darkroom__edit"))
                assertTrue(File(skill.parentFile, "LICENSE").readText().contains("MIT License"))
                skill.writeText("old")
            }
            BundledSkills.install(context, state)
            BundledSkills.names.forEach { assertTrue(File(state, "bundled-skills/$it/SKILL.md").readText().startsWith("---")) }
            assertEquals("keep", keep.readText())
        } finally { state.deleteRecursively() }
    }

    @Test fun answeringConfirmationClearsQuestionForBothAllowAndDeny() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val ready = withTimeout(30_000) { app.startup.filterIsInstance<Startup.Ready>().first() }
        withContext(Dispatchers.Main) {
            val host = Integrations(app, ready).apply { visible = true }
            for (answer in listOf(ConfirmDecision.ONCE, ConfirmDecision.DENIED)) {
                var phase = FilinPhase.Thinking
                val response = async(FilinTurn { next, _ -> phase = next }) { host.confirm(ConfirmRequest("测试确认")) }
                val pending = withTimeout(5_000) { host.approval.filterNotNull().first() }
                assertEquals(PetSignal.Question, petSignal(phase, true, true, unread = false))
                pending.answer.complete(answer)
                assertEquals(answer, response.await())
                assertNull(host.approval.value)
                assertEquals(PetSignal.Processing, petSignal(phase, true, false, unread = false))
            }
        }
    }

    @Test fun firstMessageTitleSurvivesTrimmingAndLegacyRecordsMigrate() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "xiaofei-title-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val journal = FilinJournal(directory)
            val first = FilinRecord(view = FilinView(lines = listOf(FilinLine(true, "最初的调色需求"))))
            journal.write(first.copy(view = FilinView(lines = listOf(FilinLine(true, "后续问题")))))
            assertEquals("最初的调色需求", journal.read().conversation(0).title)
            assertEquals("最初的调色需求", journal.records().single().title)
            val pointer = File(directory, "filin-session-v1.json")
            val legacy = org.json.JSONObject(pointer.readText()).apply { remove("title") }
            pointer.writeText(legacy.toString())
            val migrated = journal.read()
            assertEquals("后续问题", migrated.title)
            journal.write(migrated)
            assertEquals("后续问题", org.json.JSONObject(pointer.readText()).getString("title"))
        } finally { directory.deleteRecursively() }
    }

    @Test fun conversationsRemainIndependentAfterSwitchingAndRestarting() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "xiaofei-history-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val journal = FilinJournal(directory)
            val first = FilinRecord(view = FilinView(lines = listOf(FilinLine(true, "第一张照片"), FilinLine(false, "完成")), phase = FilinPhase.Done), dshSession = "engine-one")
            val second = FilinRecord(view = FilinView(lines = listOf(FilinLine(true, "第二张照片"))), dshSession = "engine-two")
            journal.write(first); journal.write(second)
            val restored = FilinJournal(directory)
            assertEquals(second, restored.read())
            assertEquals(first, restored.read(first.session))
            assertEquals(second, restored.read(second.session))
            assertEquals(setOf("第一张照片", "第二张照片"), restored.records().map { it.title }.toSet())
            restored.write(restored.read(first.session))
            assertEquals("engine-one", restored.read().dshSession)
            assertEquals("engine-two", restored.read(second.session).dshSession)
        } finally { directory.deleteRecursively() }
    }

    @Test fun providerProfilesRetainEncryptedKeysWhenSwitchingModelsAndProviders() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("agent-provider-v1", Context.MODE_PRIVATE)
        val previous = prefs.all.toMap()
        val store = ProviderStore(context)
        try {
            store.clear()
            val first = ProviderConfig(Provider.Bailian, Api.Chat, Provider.Bailian.base, "qwen-plus", "test-fixture-key-one")
            val second = ProviderConfig(Provider.Custom, Api.Chat, "https://example.invalid/v1", "fixture-model", "test-fixture-key-two")
            store.save(first)
            prefs.edit().remove("profiles").commit() // migrate the previous single-provider format
            store.save(second)
            assertEquals(second, store.load())
            assertEquals(setOf(first, second), store.profiles().toSet())
            store.save(first.copy(model = "qwen-turbo", reasoning = "high"))
            assertEquals(2, store.profiles().size)
            assertEquals("test-fixture-key-one", store.load().key)
            assertEquals(second, store.profiles().first { it.provider == Provider.Custom })
            assertFalse(prefs.getString("profiles", "").orEmpty().contains("test-fixture-key"))
            assertFalse(prefs.getString("secret", "").orEmpty().contains("test-fixture-key"))
        } finally {
            val edit = prefs.edit().clear()
            previous.forEach { (name, value) -> when (value) {
                is String -> edit.putString(name, value)
                is Boolean -> edit.putBoolean(name, value)
                is Int -> edit.putInt(name, value)
                is Long -> edit.putLong(name, value)
                is Float -> edit.putFloat(name, value)
                is Set<*> -> edit.putStringSet(name, value.filterIsInstance<String>().toSet())
            } }
            edit.commit()
        }
    }
}
