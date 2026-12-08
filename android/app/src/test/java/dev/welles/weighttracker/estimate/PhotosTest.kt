package dev.welles.weighttracker.estimate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PhotosTest {
    @Test
    fun scalesTheLongerSideDown() {
        assertEquals(1568 to 1176, scaledSize(4000, 3000))
        assertEquals(1176 to 1568, scaledSize(3000, 4000))
        assertEquals(1568 to 1568, scaledSize(5000, 5000))
    }

    @Test
    fun keepsSmallImages() {
        assertEquals(800 to 600, scaledSize(800, 600))
        assertEquals(1568 to 10, scaledSize(1568, 10))
    }

    @Test
    fun neverScalesASideToNothing() {
        assertEquals(1568 to 1, scaledSize(100_000, 10))
    }

    @Test
    fun refusesEmptyImages() {
        assertThrows(IllegalArgumentException::class.java) { scaledSize(0, 10) }
    }
}
