package com.mau.hub

import org.junit.Assert.assertEquals
import org.junit.Test

class GlobalPlayerTest {
    @Test fun appNameFromPackage() {
        assertEquals("Smarttube", GlobalPlayer.nameOf("org.smarttube.beta"))
        assertEquals("Spotify", GlobalPlayer.nameOf("com.spotify.music"))
        assertEquals("Youtube", GlobalPlayer.nameOf("com.google.android.youtube"))
        assertEquals("Netflix", GlobalPlayer.nameOf("com.netflix.mediaclient"))
        assertEquals("Flux", GlobalPlayer.nameOf("com.mau.flux.tablet.music"))
    }

    @Test fun ownOrderFirstNewOnesAtTheEnd() {
        val jr = listOf("tv", "pad", "new1", "mac", "new2") // Joint Remote's order
        assertEquals(listOf("mac", "tv", "pad", "new1", "new2"), GlobalPlayer.sortBy(listOf("mac", "tv", "pad", "gone"), jr) { it })
    }
}
