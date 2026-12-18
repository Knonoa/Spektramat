package com.spektra.latent.model

import com.spektra.latent.data.PhotoLutCache
import com.spektra.latent.engine.Catalog
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.FilmStock
import com.spektra.latent.engine.LutTexture
import com.spektra.latent.engine.PaperStock
import com.spektra.latent.ui.filmStocks
import com.spektra.latent.ui.darkroom.recipeLine
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** A LUT look stands in for a film: what it keeps of the darkroom, and what it cannot carry. */
class LutStockTest {
    private val sepia = FilmStock("lut:sepia", "Sepia", positive = false, blackAndWhite = false, cine = false, paper = "", lut = true)
    private val portra = FilmStock(Look.DEFAULT_FILM, "Kodak Portra 400", positive = false, blackAndWhite = false, cine = false, paper = "kodak_portra_endura")

    /** The engine has no native library on the host: the stocks a test names are put in its place. */
    private fun install(vararg stocks: FilmStock) {
        val field = FilmEngine::class.java.getDeclaredField("catalog").apply { isAccessible = true }
        field.set(FilmEngine, Catalog(emptyList(), emptyList(), stocks.toList()))
    }

    @After fun restore() {
        val field = FilmEngine::class.java.getDeclaredField("catalog").apply { isAccessible = true }
        field.set(FilmEngine, Catalog(emptyList(), emptyList()))
    }

    @Test fun aLutLookKeepsItsFilmEdgeAndDate() {
        install(sepia)
        val look = Look(film = sepia.id, format = "6x6", edge = Edge(on = true), date = DateBack(on = true, manual = "2026-11-30"))
        assertTrue(look.lut)
        assertFalse(look.scanFilm)
        assertTrue(look.rebate(null).edge)
        assertTrue(look.rebate(Shooting(2026, 11, 30)).date)
        assertFalse(look.photoOrder(1L).rebate.idle)
        // LUT color conversion is followed by the same border/date geometry.
        assertTrue(look.edge.on && look.date.on)
    }

    @Test fun aFilmKeepsItsEdge() {
        install(portra)
        val look = Look(film = portra.id, edge = Edge(on = true))
        assertFalse(look.lut)
        assertTrue(look.rebate(null).edge)
    }

    @Test fun aSavedLookKeepsItsLutAndDropsOneThatIsGone() {
        install(sepia)
        assertEquals(sepia.id, Look.fromJson(Look(film = sepia.id).toJson().toString()).film)
        assertEquals(Look.DEFAULT_FILM, Look.fromJson(Look(film = "lut:gone").toJson().toString()).film)
    }

    @Test fun changingStockKeepsThePaperAndBringsTheLutBack() {
        install(portra, sepia)
        val start = Look(film = portra.id, edge = Edge(on = true))
        val lut = start.withFilm(sepia.id)
        assertEquals(sepia.id, lut.film)
        assertEquals(start.paper, lut.paper)
        assertEquals(start, lut.withFilm(portra.id))
    }

    @Test fun reviewedLutMatchesItsPreviewButKeepsPreviousTextureForReactivation() {
        install(portra, sepia)
        val old = Look(film = portra.id, exposure = .5f, lutIntensity = 75f,
            edge = Edge(on = true), lutTexture = LutTexture(true, 33f, 47f, 63f))
        val bare = old.withFilm(sepia.id).copy(lutIntensity = 100f, lutTexture = old.lutTexture.copy(enabled = false))
        assertEquals(bare, old.withReviewedLut(sepia.id))
        assertEquals(bare.copy(lutIntensity = 46f), old.withReviewedLut(sepia.id, 46f))
        assertEquals(old, old.withReviewedLut("lut:gone"))
        assertEquals(old, old.withReviewedLut(portra.id))
        assertTrue("质感" in recipeLine(old.withFilm(sepia.id)))
        assertFalse("质感" in recipeLine(bare))
    }

    @Test fun aRecipeLineSaysLutAndOnlyWhatTheLookCarries() {
        install(sepia, portra)
        val line = recipeLine(Look(film = sepia.id, format = "6x6", edge = Edge(on = true), date = DateBack(on = true)))
        assertTrue(line.startsWith("SEPIA"))
        assertTrue("LUT" in line)
        assertTrue("片边" in line && "日期" in line && Format.F66.label in line)
        val film = recipeLine(Look(film = portra.id, edge = Edge(on = true), date = DateBack(on = true)))
        assertTrue("片边" in film && "日期" in film && "LUT" !in film)
    }

    @Test fun everyLutLookHasItsOwnPreviewCube() {
        install(sepia, sepia.copy(id = "lut:cyanotype", name = "Cyanotype"))
        val a = PhotoLutCache.key(Look(film = "lut:sepia").photoOrder(0L), 33)
        val b = PhotoLutCache.key(Look(film = "lut:cyanotype").photoOrder(0L), 33)
        val film = PhotoLutCache.key(Look().photoOrder(0L), 33)
        assertNotEquals(a, b)
        assertNotEquals(a, film)
        assertEquals(a, PhotoLutCache.key(Look(film = "lut:sepia").photoOrder(0L), 33))
    }

    @Test fun thePickerShowsTheLutLooksAfterTheFilmsAndSaysWhichTheyAre() {
        install(portra, sepia)
        val stocks = filmStocks()
        assertEquals(listOf(portra.id, sepia.id), stocks.map { it.id })
        assertEquals("LUT", stocks.last().kind)
        assertTrue(stocks.last().lut)
        assertFalse(stocks.first().lut)
        assertEquals("彩色负片", stocks.first().kind)
    }

    @Test fun theIntensityIsSavedInPercentAndReachesTheEngineAsAShare() {
        install(sepia)
        val look = Look(film = sepia.id, lutIntensity = 40f)
        assertEquals(40f, Look.fromJson(look.toJson().toString()).lutIntensity)
        assertEquals(.4f, look.photoOrder(1L).lutIntensity)
        assertEquals(0f, Look.fromJson(look.toJson().put("lutIntensity", -5.0).toString()).lutIntensity)
        assertEquals(200f, Look.fromJson(look.toJson().put("lutIntensity", 900.0).toString()).lutIntensity)
        assertEquals(1f, Look().photoOrder(1L).lutIntensity)
        // the grain control of a film reaches the engine as it does for any stock
        assertEquals(1.5f, look.copy(grain = 150f).photoOrder(1L).grainAmount)
    }

    @Test fun switchingStocksRetainsTextureAndTheOriginalGrainAndHalationControls() {
        val imported = sepia.copy(id = "lut:user:amber", name = "Amber")
        install(portra, sepia, imported)
        val texture = LutTexture(true, 120f, 75f, 33f)
        val look = Look(film = sepia.id, grain = 150f, halation = 25f, lutTexture = texture)
        val next = look.withFilm(imported.id)
        assertEquals(imported.id, next.film)
        assertEquals(texture, next.order(1L).lutTexture)
        val material = next.withFilm(portra.id)
        assertEquals(portra.id, material.film)
        assertEquals(texture, material.lutTexture)
        assertEquals(1.5f, material.photoOrder(1L).grainAmount, 0f)
        assertEquals(.25f, material.photoOrder(1L).halationAmount, 0f)
        assertEquals(look, material.withFilm(sepia.id))
    }

    @Test fun recipesPreserveEditedTextureEvenWhenSwitchedOff() {
        install(portra, sepia)
        val target = Look(exposure = 1.25f, lutTexture = LutTexture(enabled = true))
        for (enabled in listOf(false, true)) {
            val texture = LutTexture(enabled, 117.5f, 0f, 91f)
            val source = Look(film = sepia.id, grain = 0f, lutTexture = texture)
            val json = source.asRecipe().toJson()
            assertEquals(117.5, json.getJSONObject("lutTexture").getDouble("grain"), 0.0)
            val applied = target.withRecipe(Look.fromJson(json.toString()))
            assertEquals(sepia.id, applied.film)
            assertEquals(target.exposure, applied.exposure, 0f)
            assertEquals(texture, applied.lutTexture)
            assertEquals(texture, applied.photoOrder(1L).lutTexture)
            assertFalse(applied.photoOrder(1L).grain)
        }
        assertEquals(LutTexture(), target.withRecipe(Look.fromJson("{}")).lutTexture)
    }

    @Test fun lutGrainReportsOnlyTheSidecarRegardlessOfCustomTexture() {
        val tri = sepia.copy(id = "lut:plus_x", name = "Plus-X", blackAndWhite = true, lutGrain = .5f)
        install(portra, sepia, tri)
        assertFalse(Look(film = sepia.id).lutGrain)
        assertTrue(Look(film = tri.id).lutGrain)
        val texture = LutTexture(enabled = true, grain = 0f)
        assertFalse(Look(film = sepia.id, lutTexture = texture).lutGrain)
        assertTrue(Look(film = tri.id, lutTexture = texture).lutGrain)
        assertTrue(FilmEngine.catalog.film(tri.id)?.blackAndWhite == true)
        assertFalse(Look(film = portra.id).lutGrain)
    }
}
