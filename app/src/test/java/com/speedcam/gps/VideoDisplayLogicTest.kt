package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoDisplayLogicTest {
    @Test fun `staende film fyller hojden centrerad aspekt`() {
        val (w, h) = VideoDisplayLogic.fitSize(1920, 1080, 90, 1000, 1600)
        assertEquals(900, w); assertEquals(1600, h)
    }
    @Test fun `liggande film fyller bredden`() {
        val (w, h) = VideoDisplayLogic.fitSize(1920, 1080, 0, 1000, 1600)
        assertEquals(1000, w); assertEquals(563, h)
    }
    @Test fun `rot270 ar staende, rot180 liggande`() {
        assertEquals(1080 to 1920, VideoDisplayLogic.displaySize(1920, 1080, 270))
        assertEquals(1920 to 1080, VideoDisplayLogic.displaySize(1920, 1080, 180))
    }
    @Test fun `ogiltiga matt ger hela ytan`() {
        assertEquals(1000 to 1600, VideoDisplayLogic.fitSize(0, 0, 0, 1000, 1600))
        assertTrue(VideoDisplayLogic.fitSize(1920, 1080, 90, 0, 1600).first == 0)
    }
}
