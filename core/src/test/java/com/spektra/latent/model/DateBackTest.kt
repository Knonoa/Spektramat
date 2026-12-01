package com.spektra.latent.model

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class DateBackTest {
    @Test fun dateEffectsRoundTripAndOldRecipesKeepTheirOriginalDefaults() {
        val back = DateBack(on = true, face = "dots", size = 175f, brightness = 5.2f, leaks = 48f, glow = 63f)
        assertEquals(back, DateBack.fromJson(back.toJson()))
        val old = DateBack.fromJson(JSONObject("{\"on\":true,\"face\":\"dots\"}"))
        assertEquals(0f, old.leaks); assertEquals(0f, old.glow)
        assertEquals(100f, old.size); assertEquals(3.5f, old.brightness)
    }
}
