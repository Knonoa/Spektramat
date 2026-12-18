package com.spektra.latent.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** null is the explicit all-projects view. A missing/empty project never falls through to it. */
internal data class BenchPosition(val projectId: Long?, val frameId: Long?) {
    fun select(frames: List<Frame>): Frame? = frames.firstOrNull { it.id == frameId } ?: frames.firstOrNull()
}

internal fun benchFrames(rolls: List<Roll>, projectId: Long?, removed: Set<Long>): List<Frame> =
    rolls.asSequence().filter { projectId == null || it.id == projectId }
        .flatMap { it.frames.asSequence() }.filterNot { it.id in removed }
        .sortedByDescending { it.taken }.toList()

/**
 * Membership of the workbench, independent of the library catalogue.
 * Removing a photograph here keeps its original, project, edits and prints.
 */
class BenchStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("bench", Context.MODE_PRIVATE))

    // Keep the legacy "frame" preference as the independent all-projects cursor.
    private fun frameKey(projectId: Long?) = if (projectId == null) "frame" else "frame:$projectId"

    internal fun resume(projectId: Long? = prefs.getLong(PROJECT, -1L).takeIf { it > 0 }) =
        BenchPosition(projectId, prefs.getLong(frameKey(projectId), -1L).takeIf { it > 0 })

    internal fun activate(position: BenchPosition) {
        prefs.edit().putLong(PROJECT, position.projectId ?: -1L)
            .putLong(frameKey(position.projectId), position.frameId ?: -1L).apply()
    }

    private val _removed = MutableStateFlow(
        prefs.getStringSet(REMOVED, emptySet()).orEmpty()
            .mapNotNull { it.toLongOrNull()?.takeIf { id -> id > 0 } }.toSet(),
    )
    val removed: StateFlow<Set<Long>> = _removed

    /** Returns the next neighbour, or the preceding one when the last photograph is removed. */
    fun remove(frameId: Long, orderedFrameIds: List<Long>): Long? {
        if (frameId <= 0) return orderedFrameIds.firstOrNull { it !in _removed.value }
        save(_removed.value + frameId)
        val at = orderedFrameIds.indexOf(frameId)
        return if (at < 0) orderedFrameIds.firstOrNull { it !in _removed.value }
        else orderedFrameIds.drop(at + 1).firstOrNull { it !in _removed.value }
            ?: orderedFrameIds.take(at).lastOrNull { it !in _removed.value }
    }

    /** Explicitly opening an existing project photograph puts it back on the workbench. */
    fun restore(frameId: Long) {
        if (frameId > 0 && frameId in _removed.value) save(_removed.value - frameId)
    }

    internal fun restoreProject(project: Roll) {
        save(_removed.value - project.frames.map { it.id }.toSet())
    }

    private fun save(next: Set<Long>) {
        prefs.edit().putStringSet(REMOVED, next.map { it.toString() }.toSet()).apply()
        _removed.value = next
    }

    private companion object {
        const val PROJECT = "benchProject"
        const val REMOVED = "removedFrames"
    }
}
