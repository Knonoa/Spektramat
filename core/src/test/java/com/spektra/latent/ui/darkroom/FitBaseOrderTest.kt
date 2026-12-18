package com.spektra.latent.ui.darkroom

import com.spektra.latent.engine.FilmStock
import org.junit.Assert.assertEquals
import org.junit.Test

class FitBaseOrderTest {
    private fun negative(id: String) = FilmStock(id, id, positive = false, blackAndWhite = false,
        cine = false, paper = "kodak_portra_endura")

    @Test fun openingStockThenNeuralThenOtherNegativesInCatalogueOrder() {
        val vendor = negative("cinestill_800t")
        val c200 = negative("fujifilm_c200")
        val ektar = negative("kodak_ektar_100")
        val gold = negative("kodak_gold_200")
        val normal = negative("kodak_portra_160")
        val portra = negative("kodak_portra_400")
        val pushed = negative("kodak_portra_800_push1")
        val catalog = listOf(vendor, c200, ektar, gold, normal, portra, pushed)
        assertEquals(listOf(pushed, ektar, gold, portra, vendor, c200, normal), orderedFitBases(catalog, pushed.id))
        assertEquals(listOf(portra, ektar, gold, vendor, c200, normal, pushed), orderedFitBases(catalog, portra.id))
        val wrongPaper = ektar.copy(paper = "other")
        assertEquals(listOf(pushed, gold, portra, vendor, c200, wrongPaper, normal),
            orderedFitBases(catalog.map { if (it == ektar) wrongPaper else it }, pushed.id))
    }
}
