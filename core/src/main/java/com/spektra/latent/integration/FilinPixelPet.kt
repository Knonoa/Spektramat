package com.spektra.latent.integration

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.spektra.latent.R
import com.spektra.latent.ui.LocalReducedMotion
import com.spektra.latent.ui.animationsOff
import kotlinx.coroutines.delay
import kotlin.random.Random

/** What the maid is going through. Each has clips of its own in the atlas, and a frame to stand on when nothing moves. */
internal enum class PetMood { Boot, Work, Talk, Think, Done, Sad, Idle }

/** Every clip in the atlas, named as the table beside it names it. */
internal enum class PetClip(val wire: String) {
    IdleBreathe("idle_breathe"), IdleBlink("idle_blink"), IdleLook("idle_look"), IdleHum("idle_hum"), IdleDoze("idle_doze"),
    BootRise("boot_rise"), BootWake("boot_wake"), BootStretch("boot_stretch"), BootWait("boot_wait"),
    WorkScan("work_scan"), WorkWrite("work_write"), WorkCheck("work_check"), WorkRush("work_rush"),
    TalkSay("talk_say"), TalkWave("talk_wave"), TalkNod("talk_nod"),
    ThinkAsk("think_ask"), ThinkWait("think_wait"),
    DoneCheer("done_cheer"), SadSigh("sad_sigh"),
}

/** One clip: where its frames start in the atlas and how long each of them stays. */
internal class PetFrames(val start: Int, val stays: LongArray) {
    val size: Int get() = stays.size
}

/**
 * The sprite sheet and the table written next to it by `tools/draw_filin_pet.py`.
 * They are made together, and neither can be read without the other.
 */
internal class PetAtlas(val frames: Map<PetClip, PetFrames>, val standing: Map<PetMood, Int>, val frameCount: Int) {
    operator fun get(clip: PetClip): PetFrames = checkNotNull(frames[clip]) { "The sprite sheet has no clip ${clip.wire}." }

    /** The frame the maid stands on when nothing moves: the one with nothing in the air. */
    fun standing(mood: PetMood): Int = checkNotNull(standing[mood])

    /**
     * What a mood plays next: the clips of one round, in order. [pass] counts the rounds
     * already played. No clip at all means the last frame stays where it is.
     */
    fun round(mood: PetMood, pass: Int, dozing: Boolean, chance: Random = Random.Default): List<PetClip> = when (mood) {
        // she rises, wakes and stretches once, then keeps scanning the strip until the engine answers
        PetMood.Boot -> if (pass == 0) listOf(PetClip.BootRise, PetClip.BootWake, PetClip.BootStretch) else listOf(PetClip.BootWait)
        // four ways of being busy, each once, in an order that changes
        PetMood.Work -> listOf(PetClip.WorkScan, PetClip.WorkWrite, PetClip.WorkCheck, PetClip.WorkRush).shuffled(chance)
        // speaking, waving and nodding, each once, in an order that changes
        PetMood.Talk -> listOf(PetClip.TalkSay, PetClip.TalkWave, PetClip.TalkNod).shuffled(chance)
        // a question while she waits for the model, an exclamation while she waits for the person
        PetMood.Think -> listOf(if (pass % 2 == 0) PetClip.ThinkAsk else PetClip.ThinkWait)
        // once, and then the last frame stays
        PetMood.Done, PetMood.Sad -> if (pass == 0) listOf(if (mood == PetMood.Done) PetClip.DoneCheer else PetClip.SadSigh) else emptyList()
        // breathing between small things she does; after a long quiet she dozes
        PetMood.Idle -> if (dozing) listOf(PetClip.IdleDoze) else listOf(PetClip.IdleBreathe, TRIFLES[pass % TRIFLES.size])
    }

    companion object {
        /** Frames per row of the atlas; the rows follow one another. */
        const val COLUMNS = 8

        /** What she does between breaths while waiting: a blink most of the time, a look round, now and then a tune. */
        private val TRIFLES = listOf(PetClip.IdleBlink, PetClip.IdleLook, PetClip.IdleBlink, PetClip.IdleHum, PetClip.IdleBlink, PetClip.IdleLook)

        /**
         * Reads the table as it is written beside the atlas. A clip the app does not know, one
         * that is not where its length says, or a standing frame outside the atlas is an error.
         */
        fun read(names: List<String>, starts: List<Int>, sizes: List<Int>, stays: List<Int>, standing: List<Int>): PetAtlas {
            require(names.size == starts.size && names.size == sizes.size) { "The clip table's columns differ in length." }
            val byWire = PetClip.entries.associateBy { it.wire }
            var at = 0
            val frames = names.mapIndexed { i, name ->
                val clip = byWire[name] ?: error("The app does not know the clip $name.")
                require(starts[i] == at && sizes[i] > 0 && at + sizes[i] <= stays.size) { "The clip $name is not where its length says it is." }
                at += sizes[i]
                clip to PetFrames(starts[i], LongArray(sizes[i]) { j -> stays[starts[i] + j].toLong() })
            }.toMap()
            require(frames.size == PetClip.entries.size) { "The clip table is missing a clip." }
            require(stays.size == at) { "The clip table has $at frames of timing for ${stays.size} frames." }
            require(standing.size == PetMood.entries.size) { "A standing frame is missing for one of the states." }
            val still = PetMood.entries.mapIndexed { i, mood -> mood to standing[i] }
            require(still.all { (_, frame) -> frame in 0 until at }) { "A standing frame is outside the atlas." }
            return PetAtlas(frames, still.toMap(), at)
        }
    }
}

/** How long she shows an answer: the cheer, the sigh, and a reply being spoken. */
private const val CHEER_MS = 2_600L
private const val SIGH_MS = 3_400L
private const val TALK_MS = 3_400L

/** After this long with nothing asked of her, she dozes off. */
internal const val DOZE_AFTER_MS = 60_000L

/** What she goes through while a task runs, apart from the moments an answer is shown. */
private fun waitingMood(booting: Boolean, phase: FilinPhase): PetMood = when {
    booting -> PetMood.Boot
    phase == FilinPhase.Thinking || phase == FilinPhase.ApprovalNeeded || phase == FilinPhase.ForegroundNeeded -> PetMood.Think
    phase in BUSY -> PetMood.Work
    else -> PetMood.Idle
}

/** The phases in which she has her hands on a task. */
private val BUSY = setOf(FilinPhase.Starting, FilinPhase.RunningTool, FilinPhase.Stopping)

/** The phases in which a task ended without what was asked for. */
private val SETBACKS = setOf(FilinPhase.Failed, FilinPhase.Interrupted)

/**
 * The maid's state from the engine and the conversation: what the engine is doing, and for a
 * moment after it, what came of it: a cheer when a task is done, a sigh when it is not, and a
 * spoken line whenever she answers.
 */
@Composable
internal fun rememberPetMood(booting: Boolean, phase: FilinPhase, replies: Int): PetMood {
    var shown by remember { mutableStateOf<PetMood?>(null) }
    var before by remember { mutableStateOf(phase) }
    var heard by remember { mutableIntStateOf(replies) }
    LaunchedEffect(booting, phase, replies) {
        val ended = before in BUSY && phase !in BUSY
        val spoke = replies > heard
        before = phase
        heard = replies
        // what came of a task is shown first, and the line she says is spoken once the cheer is over
        val moments = listOfNotNull(
            when {
                booting -> null
                ended && phase == FilinPhase.Done -> PetMood.Done
                ended && phase in SETBACKS -> PetMood.Sad
                else -> null
            },
            if (spoke && phase !in BUSY && phase !in SETBACKS) PetMood.Talk else null,
        )
        for (moment in moments) {
            shown = moment
            delay(when (moment) { PetMood.Done -> CHEER_MS; PetMood.Sad -> SIGH_MS; else -> TALK_MS })
        }
        shown = null
    }
    return shown ?: waitingMood(booting, phase)
}

/**
 * The maid, drawn from one frame of the atlas at a time. While [visible] and the screen is on,
 * the clips of her [mood] play one after another; with nothing to show she stands still, and
 * so she does altogether when movement is turned off.
 */
@Composable
internal fun FilinPixelPet(modifier: Modifier, mood: PetMood, visible: Boolean, atlas: PetAtlas = rememberPetAtlas()) {
    val sprite = ImageBitmap.imageResource(R.drawable.filin_pixel_pet)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reduced = LocalReducedMotion.current || animationsOff(LocalContext.current)
    val cell = sprite.width / PetAtlas.COLUMNS
    var frame by remember(mood) { mutableIntStateOf(atlas.standing(mood)) }
    var dozing by remember { mutableStateOf(false) }
    LaunchedEffect(mood, visible) {
        dozing = false
        if (mood == PetMood.Idle && visible) { delay(DOZE_AFTER_MS); dozing = true }
    }
    LaunchedEffect(lifecycle, mood, visible, reduced, dozing) {
        val still = atlas.standing(mood)
        if (!visible || reduced) { frame = still; return@LaunchedEffect }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                var pass = 0
                while (true) {
                    val round = atlas.round(mood, pass++, dozing)
                    if (round.isEmpty()) break
                    for (clip in round) {
                        val frames = atlas[clip]
                        for (at in 0 until frames.size) {
                            frame = frames.start + at
                            delay(frames.stays[at])
                        }
                    }
                }
            } finally { frame = still }
        }
    }
    Canvas(modifier) {
        val available = size.minDimension.toInt()
        // Keep full art pixels where the view is large enough, with no texture filtering.
        val side = if (available >= cell) available / cell * cell else available
        if (side <= 0) return@Canvas
        drawImage(
            image = sprite,
            srcOffset = IntOffset((frame % PetAtlas.COLUMNS) * cell, (frame / PetAtlas.COLUMNS) * cell),
            srcSize = IntSize(cell, cell),
            dstOffset = IntOffset((size.width.toInt() - side) / 2, (size.height.toInt() - side) / 2),
            dstSize = IntSize(side, side),
            filterQuality = FilterQuality.None,
        )
    }
}

/** The table beside the atlas, read where the maid is drawn; it is small, and read once for each place. */
@Composable
internal fun rememberPetAtlas(): PetAtlas {
    val resources = LocalContext.current.resources
    return remember(resources) {
        fun ints(id: Int): List<Int> = resources.getIntArray(id).toList()
        PetAtlas.read(
            names = resources.getStringArray(R.array.filin_pet_clip_name).toList(),
            starts = ints(R.array.filin_pet_clip_start),
            sizes = ints(R.array.filin_pet_clip_size),
            stays = ints(R.array.filin_pet_clip_stay),
            standing = ints(R.array.filin_pet_rest),
        )
    }
}
