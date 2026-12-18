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
        assertEquals(100f, old.opacity)
        assertEquals(26f, DateBack.fromJson(back.copy(opacity = 26f).toJson()).opacity)
        assertEquals(100f, DateBack.fromJson(JSONObject().put("opacity", 400)).opacity)
        assertEquals(0f, DateBack.fromJson(JSONObject().put("opacity", -2)).opacity)
        assertEquals(100f, DateBack.fromJson(JSONObject().put("opacity", "NaN")).opacity)
    }

    @Test fun explicitContentReplacesLegacyFlagsAndNeverInventsExif() {
        val legacy = Look(edge = Edge(on = true, data = true))
        assertEquals(StampContent.Parameters, legacy.stampContent)
        assertEquals(StampContent.Both, legacy.copy(date = DateBack(on = true)).stampContent)
        assertFalse(legacy.withStamp(false).edge.data)
        val shot = Shooting(2026, 12, 17, exposureTime = .01, fNumber = 2.0, focal35 = 50.0)
        for (content in StampContent.entries) {
            val look = legacy.withStamp(true, content)
            assertFalse(look.edge.data)
            assertEquals(content, DateBack.fromJson(look.date.toJson()).content)
            val stamp = rebateOf(look.copy(edge = Edge()), shot, 1)
            assertTrue(stamp.date)
            assertEquals(if (content == StampContent.Parameters) shot.dataText else shot.dateText("ymd"), stamp.dateText)
            assertEquals(if (content == StampContent.Both) shot.dataText else "", stamp.dataText)
            assertFalse(rebateOf(look.withStamp(false), shot, 1).date)
            assertFalse(rebateOf(look.copy(date = look.date.copy(opacity = 0f)), shot, 1).date)
            assertEquals(content != StampContent.Parameters, rebateOf(look, Shooting(2026, 1, 1), 1).date)
        }
    }

    @Test fun invalidCalendarDatesAreIgnored() {
        assertNull(DateBack.parseDate("2026-02-29"))
        assertNull(DateBack.parseDate("1999-06-31"))
        assertArrayEquals(intArrayOf(2024,2,29), DateBack.parseDate("2024-02-29"))
    }
}
