package com.spektra.latent.integration

import android.content.Context
import android.util.AtomicFile
import java.io.File

/** App-owned skills are updated on each engine boot, independently of the Ubuntu image. */
internal object BundledSkills {
    val names = listOf("spektramat-style-match", "spektramat-edit-loop", "spektramat-exposure-advisor")

    fun install(context: Context, state: File) {
        names.forEach { name ->
            val directory = File(state, "bundled-skills/$name")
            check(directory.isDirectory || directory.mkdirs())
            listOf("SKILL.md", "LICENSE", "SOURCE.md").forEach { filename ->
                val bytes = context.assets.open("skills/$name/$filename").use { it.readBytes() }
                val target = AtomicFile(File(directory, filename))
                if (!runCatching { target.readFully().contentEquals(bytes) }.getOrDefault(false)) {
                    val output = target.startWrite()
                    try { output.write(bytes); target.finishWrite(output) }
                    catch (e: Exception) { target.failWrite(output); throw e }
                }
            }
        }
    }
}
