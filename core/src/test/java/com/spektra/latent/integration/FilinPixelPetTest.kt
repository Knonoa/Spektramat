package com.spektra.latent.integration

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.random.Random

class FilinPixelPetTest {
    @Test fun dockingFollowsTheActiveSlotEvenWhenAnAlertArrives() {
        val area = PetArea(320f, 530f, 74f, 48f)
        val centre = Offset(280f, 24f)
        for (signal in PetSignal.entries) {
            assertEquals(Offset(256f, 0f), area.resting(PET_HOME, centre, signal))
        }
        assertEquals(Offset(0f, 482f), area.resting(PET_HOME, Offset(-30f, 900f), PetSignal.None))
    }

    @Test fun draggingOutOfACompactDockKeepsTheSameCentreInTheSafeArea() {
        val docked = PetArea(320f, 530f, 74f, 48f)
        val floating = PetArea(320f, 530f, 74f, BALL_DP)
        val saved = docked.dropped(Offset(158f, 350f))
        val topLeft = floating.resting(saved, null, PetSignal.None)
        assertEquals(Offset(153f, 345f), topLeft)
        assertEquals(topLeft, floating.resting(floating.dropped(topLeft), null, PetSignal.None))
        assertEquals(Offset(0f, 74f), floating.resting(docked.dropped(Offset.Zero), null, PetSignal.None))
        assertEquals(Offset(249f, 376f), floating.resting(PET_HOME, null, PetSignal.None))
        assertEquals(Offset.Zero, PetArea(40f, 42f, 74f, BALL_DP).resting(saved, null, PetSignal.None))
    }

    /** A file of the module's sources, found from the module or from the project's root. */
    private fun source(path: String): File = listOf(path, "core/$path").map(::File).first { it.isFile }

    private fun table(tag: String): Map<String, List<String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(source("src/main/res/values/filin_pet_clips.xml"))
        val out = linkedMapOf<String, List<String>>()
        val arrays = doc.getElementsByTagName(tag)
        for (i in 0 until arrays.length) {
            val array = arrays.item(i) as org.w3c.dom.Element
            val items = array.getElementsByTagName("item")
            out[array.getAttribute("name")] = (0 until items.length).map { items.item(it).textContent.trim() }
        }
        return out
    }

    /** The width and height a PNG declares in its first chunk, read without a decoder. */
    private fun pngSize(file: File): Pair<Int, Int> {
        val bytes = file.readBytes()
        assertEquals("a PNG", "89504e470d0a1a0a", bytes.take(8).joinToString("") { "%02x".format(it) })
        fun int(at: Int): Int = (0..3).fold(0) { value, i -> (value shl 8) or (bytes[at + i].toInt() and 255) }
        assertEquals("IHDR", "49484452", (12..15).joinToString("") { "%02x".format(bytes[it]) })
        return int(16) to int(20)
    }

    /** The table as the app reads it, from the sources. */
    private fun atlas(): PetAtlas {
        val numbers = table("integer-array").mapValues { (_, values) -> values.map(String::toInt) }
        return PetAtlas.read(
            names = table("string-array").getValue("filin_pet_clip_name"),
            starts = numbers.getValue("filin_pet_clip_start"),
            sizes = numbers.getValue("filin_pet_clip_size"),
            stays = numbers.getValue("filin_pet_clip_stay"),
            standing = numbers.getValue("filin_pet_rest"),
        )
    }

    @Test fun theTableDescribesTheSpriteSheetFrameForFrame() {
        val (width, height) = pngSize(source("src/main/res/drawable-nodpi/filin_pixel_pet.png"))
        val atlas = atlas()
        val rows = (atlas.frameCount + PetAtlas.COLUMNS - 1) / PetAtlas.COLUMNS
        assertEquals(0, width % PetAtlas.COLUMNS)
        // one square cell per frame, eight to a row, and as many rows as the frames need
        assertEquals(width / PetAtlas.COLUMNS, height / rows)
        assertEquals(48, width / PetAtlas.COLUMNS)
    }

    @Test fun everyStateHasSeveralThingsToShow() {
        val atlas = atlas()
        val chance = Random(7)
        fun clips(mood: PetMood, passes: Int, dozing: Boolean = false): Set<PetClip> = (0 until passes).flatMap { atlas.round(mood, it, dozing, chance) }.toSet()

        assertEquals("waiting: breathing between a blink, a look round and a tune",
            setOf(PetClip.IdleBreathe, PetClip.IdleBlink, PetClip.IdleLook, PetClip.IdleHum), clips(PetMood.Idle, PASSES))
        assertEquals("waiting a long time: she dozes", setOf(PetClip.IdleDoze), clips(PetMood.Idle, 3, dozing = true))
        assertEquals(listOf(PetClip.BootRise, PetClip.BootWake, PetClip.BootStretch), atlas.round(PetMood.Boot, 0, false, chance))
        assertEquals("the start ends in a scan that repeats until the engine answers", listOf(PetClip.BootWait), atlas.round(PetMood.Boot, 1, false, chance))
        assertEquals(listOf(PetClip.BootWait), atlas.round(PetMood.Boot, 9, false, chance))
        assertEquals("at work: scanning, writing, checking and rushing", 4, clips(PetMood.Work, 1).size)
        assertEquals(clips(PetMood.Work, 1), clips(PetMood.Work, 5))
        assertEquals("talking: speaking, waving and nodding", 3, clips(PetMood.Talk, 1).size)
        assertEquals(setOf(PetClip.ThinkAsk, PetClip.ThinkWait), clips(PetMood.Think, 2))
        assertEquals(listOf(PetClip.DoneCheer), atlas.round(PetMood.Done, 0, false, chance))
        assertTrue("a cheer is shown once", atlas.round(PetMood.Done, 1, false, chance).isEmpty())
        assertEquals(listOf(PetClip.SadSigh), atlas.round(PetMood.Sad, 0, false, chance))
        assertTrue(atlas.round(PetMood.Sad, 1, false, chance).isEmpty())
        // the order of the many changes, so that it is not the same every time
        val orders = (0 until 8).map { atlas.round(PetMood.Work, it, false, Random(it)).joinToString() }.toSet()
        assertTrue("work is not always shown in the same order", orders.size > 1)
        for (clip in PetClip.entries) {
            val frames = atlas[clip]
            assertTrue("$clip stays long enough to be seen", frames.stays.all { it in 60..2_000 })
            assertTrue("$clip is inside the sheet", frames.start + frames.size <= atlas.frameCount)
        }
    }

    @Test fun standingFramesAreStillFramesInsideTheirClips() {
        val atlas = atlas()
        for (mood in PetMood.entries) assertTrue(mood.name, atlas.standing(mood) in 0 until atlas.frameCount)
        // the standing frames are the first frames of clips that stand still: boot, work, sad; and the last of the talk clip
        assertEquals(atlas[PetClip.BootWait].start, atlas.standing(PetMood.Boot))
        assertEquals(atlas[PetClip.WorkScan].start, atlas.standing(PetMood.Work))
        assertEquals(atlas[PetClip.SadSigh].start, atlas.standing(PetMood.Sad))
        assertEquals(atlas[PetClip.DoneCheer].let { it.start + it.size - 1 }, atlas.standing(PetMood.Done))
    }

    @Test fun aReadTableIsCheckedAgainstWhatItSays() {
        val names = PetClip.entries.map { it.wire }
        val sizes = List(names.size) { 2 }
        val starts = sizes.scan(0) { sum, size -> sum + size }.dropLast(1)
        val stays = List(names.size * 2) { 200 }
        val standing = List(PetMood.entries.size) { 0 }
        assertEquals(names.size * 2, PetAtlas.read(names, starts, sizes, stays, standing).frameCount)
        assertThrows(IllegalArgumentException::class.java) { PetAtlas.read(names.drop(1), starts, sizes, stays, standing) }
        assertThrows(IllegalArgumentException::class.java) { PetAtlas.read(names, starts.drop(1), sizes, stays, standing) }
        assertThrows(IllegalArgumentException::class.java) { PetAtlas.read(names, starts, sizes, stays.drop(1), standing) }
        assertThrows(IllegalArgumentException::class.java) { PetAtlas.read(names, starts, sizes, stays, standing.drop(1)) }
        assertThrows(IllegalArgumentException::class.java) { PetAtlas.read(names, starts, sizes, stays, standing.map { it + 999 }) }
        assertThrows(IllegalStateException::class.java) { PetAtlas.read(names + "nonsense", starts + 0, sizes + 2, stays + 200, standing) }
    }

    @Test fun theBallKeepsItsDistanceFromItsCornerHoweverTheWindowTurns() {
        val phone = 393f to 760f
        val turned = 760f to 393f
        val desk = 1280f to 720f
        // where she stood before she could be moved: 13 dp from the right, 96 dp above the bottom
        val home = PET_HOME
        assertEquals(393f - BALL_DP - 13f, home.left(phone.first), 0f)
        assertEquals(760f - BALL_DP - 96f, home.top(phone.second), 0f)
        assertEquals(760f - BALL_DP - 13f, home.left(turned.first), 0f)
        assertEquals(393f - BALL_DP - 96f, home.top(turned.second), 0f)
        assertEquals(1280f - BALL_DP - 13f, home.left(desk.first), 0f)
        // a corner is never left behind, and nothing of her goes off the window
        val topRight = PetPlace(PetCorner.TopEnd, 20f, 100f)
        assertEquals(393f - BALL_DP - 20f, topRight.left(phone.first), 0f)
        assertEquals(100f, topRight.top(turned.second), 0f)
        // a place put far outside is brought back to the window's edge, and a window too small holds her at its corner
        val draggedOut = PetPlace(PetCorner.TopStart, 5_000f, 5_000f)
        assertEquals(200f - BALL_DP, draggedOut.left(200f), 0f)
        assertEquals(200f - BALL_DP, draggedOut.top(200f), 0f)
        assertEquals(0f, draggedOut.left(30f), 0f)
        assertEquals(0f, draggedOut.top(30f), 0f)
        assertEquals(0f, PetPlace(PetCorner.TopStart, -40f, -40f).left(200f), 0f)
    }

    @Test fun whereSheIsDroppedIsWhereSheIsFoundAgain() {
        val chance = Random(3)
        for ((width, height) in listOf(393f to 760f, 760f to 393f, 1280f to 720f, 320f to 480f, 58f to 58f, 40f to 90f)) {
            repeat(200) {
                val left = chance.nextDouble(-80.0, width + 80.0).toFloat()
                val top = chance.nextDouble(-80.0, height + 80.0).toFloat()
                val place = PetPlace.at(left, top, width, height)
                val keptLeft = place.left(width)
                val keptTop = place.top(height)
                assertTrue(keptLeft in 0f..(width - BALL_DP).coerceAtLeast(0f))
                assertTrue(keptTop in 0f..(height - BALL_DP).coerceAtLeast(0f))
                assertEquals("as far left as she was let, or as far as the window allows", left.coerceIn(0f, (width - BALL_DP).coerceAtLeast(0f)), keptLeft, 0.001f)
                assertEquals(top.coerceIn(0f, (height - BALL_DP).coerceAtLeast(0f)), keptTop, 0.001f)
                assertTrue("the corner is the one she is nearest", place.x >= 0f && place.y >= 0f)
            }
        }
        assertEquals(PetCorner.TopStart, PetPlace.at(10f, 10f, 400f, 800f).corner)
        assertEquals(PetCorner.TopEnd, PetPlace.at(332f, 10f, 400f, 800f).corner)
        assertEquals(PetCorner.BottomStart, PetPlace.at(10f, 732f, 400f, 800f).corner)
        assertEquals(PetCorner.BottomEnd, PetPlace.at(332f, 732f, 400f, 800f).corner)
    }

    /** The number of passes after which waiting has shown every small thing she does. */
    private val PASSES = 6
}
