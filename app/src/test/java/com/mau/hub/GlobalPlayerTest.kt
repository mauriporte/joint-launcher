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
}
