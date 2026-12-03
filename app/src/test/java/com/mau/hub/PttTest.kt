package com.mau.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar

/** Luna push-to-talk: the learning window (02:45–03:30, nothing sent) and the example assistants file. */
class PttTest {
    private fun at(h: Int, m: Int) = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m) }

    @Test fun learningWindow() {
        assertFalse(Ptt.learning(at(2, 44)))
        assertTrue(Ptt.learning(at(2, 45)))
        assertTrue(Ptt.learning(at(3, 29)))
        assertFalse(Ptt.learning(at(3, 30)))
        assertFalse(Ptt.learning(at(14, 50)))
    }

    @Test fun exampleAssistants() {
        val o = org.json.JSONObject(File("assistants.example.json").readText())
        assertEquals("Luna", o.getJSONObject("luna").getString("name"))
        assertTrue(o.getJSONObject("ptt").has("device_id"))
        assertTrue(o.getJSONObject("ptt").has("pipeline_es") && o.getJSONObject("ptt").has("pipeline_en"))
    }
}
