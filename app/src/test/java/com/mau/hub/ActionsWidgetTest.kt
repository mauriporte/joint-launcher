package com.mau.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** MauHome Acciones: the example tile file parses, and a pressed button's time reads as local day and time. */
class ActionsWidgetTest {
    @Test fun exampleParses() {
        val s = ActionsWidget.parse(File("actions_tiles.example.json").readText())
        assertEquals(4, s.tiles.size)
        assertEquals(ActionTile.Kind.AUTO, s.tiles[2].kind)
        assertEquals(7, s.tiles[3].flux)
        assertEquals("https://cloud.example.com/report.html", s.tiles[1].open)
        assertNull(s.tiles[0].open)
        assertEquals("select.lamp_animation_style", s.mode)
    }

    @Test fun pressedTime() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        assertEquals("01/12 08:05", ActionsWidget.pressed("2026-12-01T08:05:09.123456+00:00"))
        assertNull(ActionsWidget.pressed("unknown"))
    }
}
