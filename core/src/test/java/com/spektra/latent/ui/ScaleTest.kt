package com.spektra.latent.ui

import androidx.compose.ui.unit.Dp
import org.junit.Assert.*
import org.junit.Test

class ScaleTest {
    @Test fun aPhoneKeepsItsScaleWhicheverWayItIsHeld() {
        assertEquals(Scale.Phone, Scale.of(360, 800))
        assertEquals(Scale.Phone, Scale.of(320, 640))
        assertEquals(Scale.Phone, Scale.of(800, 360))
    }
    @Test fun aWindowNeedsRoomInBothDirectionsToBeADesk() {
        assertEquals(Scale.Phone, Scale.of(899, 1200))
        assertEquals(Scale.Phone, Scale.of(1600, 599))
        assertEquals(Scale.Desk, Scale.of(900, 600))
        assertEquals(Scale.Desk, Scale.of(1920, 1080))
        assertEquals(Scale.Desk, Scale.of(2560, 1440))
    }
    @Test fun theDeskStandsEverythingFurtherApartThanThePhone() {
        fun wider(phone: Dp, desk: Dp) = assertTrue("$desk is not wider than $phone", desk >= phone)
        wider(Scale.Phone.gap, Scale.Desk.gap)
        wider(Scale.Phone.page, Scale.Desk.page)
        wider(Scale.Phone.room, Scale.Desk.room)
        wider(Scale.Phone.card, Scale.Desk.card)
        wider(Scale.Phone.cell, Scale.Desk.cell)
        wider(Scale.Phone.row, Scale.Desk.row)
        wider(Scale.Phone.foot, Scale.Desk.foot)
        wider(Scale.Phone.tray, Scale.Desk.tray)
        wider(Scale.Phone.sheet, Scale.Desk.sheet)
        wider(Scale.Phone.column, Scale.Desk.column)
    }
}
