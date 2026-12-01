package com.spektra.latent.integration

import com.spektra.latent.agent.Provider
import com.spektra.latent.agent.ProviderConfig
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class LocalDataTest {
    @Test fun byteCountsMatchClearableFilesAndExcludePhotosRuntimeAndExports() {
        val root = Files.createTempDirectory("storage-count").toFile()
        fun put(path: String, bytes: Int) = root.resolve(path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }
        try {
            put("xiaofei-conversations/chat.json", 13)
            put("filin-session-v1.json", 17)
            put("filin-ubuntu/state/.dsh/sessions/log", 19)
            put("filin-ubuntu/state/.dsh/storages/index", 23)
            val original = put("original.jpg", 101)
            put("filin-ubuntu/rootfs/runtime", 103)
            put("filin-ubuntu/state/.dsh/provider.json", 107)
            assertEquals(72L, conversationStorageBytes(root))
            put("photo-sources/a.f32", 29)
            com.spektra.latent.data.PhotoLutCache.cacheDirectory(root).resolve("lut.rgb").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(31)) }
            put("stock-samples/swatch.jpg", 37)
            put("stock-samples/in-flight.tmp", 109)
            put("print-previews/export.jpg", 113)
            put(".linear-dng-active.strip", 127)
            runCatching { Files.createSymbolicLink(root.resolve("photo-sources/link").toPath(), original.toPath()) }
            assertEquals(97L, previewStorageBytes(root))
            assertEquals(0L, localTreeBytes(root.resolve("missing")))
        } finally { root.deleteRecursively() }
    }

    @Test fun cleanupDoesNotFollowLinksOrRemoveNeighbours() {
        val root = Files.createTempDirectory("local-data").toFile()
        try {
            val original = root.resolve("original.jpg").apply { writeText("original") }
            val cache = root.resolve("cache").apply { mkdir() }
            cache.resolve("nested").apply { mkdir() }.resolve("preview").writeText("proxy")
            // Symlinks are tested where the host grants the capability (always on Android).
            runCatching { Files.createSymbolicLink(cache.resolve("link").toPath(), original.toPath()) }
            eraseLocalTree(cache)
            assertFalse(cache.exists())
            assertEquals("original", original.readText())
            eraseLocalTree(cache) // empty cleanup is repeatable
        } finally { root.deleteRecursively() }
    }

    @Test fun skillsAreDiscoverableInsideTheFilinPreset() {
        val p = Provider.Bailian
        val rows = JSONArray(engineConfig(ProviderConfig(p, p.defaultApi, p.base, p.defaultModel, "fixture"), 8765)
            .replace(Regex("!!js '[^']*'"), "\"expression\""))
        val inserted = (0 until rows.length()).map { rows.getJSONObject(it) }.mapNotNull { it.optJSONArray("insert") }
            .flatMap { a -> (0 until a.length()).map(a::getJSONObject) }
        val plugins = inserted.single { it.optString("id") == "preset-filin" }.getJSONObject("config").getJSONArray("plugins")
        val config = (0 until plugins.length()).map(plugins::getJSONObject)
        assertFalse(config.single { it.getString("id") == "persona" }.getJSONObject("config").getBoolean("complete"))
        val loader = config.single { it.getString("id") == "filin-skill-filesystem" }.getJSONObject("config")
        assertFalse(loader.getBoolean("includeDefaultRoots"))
        assertEquals("/mnt/bundled-skills", loader.getJSONArray("customSkillDirs").getString(0))
        assertTrue(config.any { it.getString("name") == "@deepseek-ai/dsh-tool-skill" })
    }
}
