package com.local.docscanner.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionGeometryTest {

    @Test
    fun orderPoints_ordersArbitraryQuadCorrectly() {
        val shuffled = listOf(
            Point2D(0.9f, 0.85f), // br
            Point2D(0.1f, 0.15f), // tl
            Point2D(0.12f, 0.88f), // bl
            Point2D(0.88f, 0.12f)  // tr
        )
        val ordered = NormalizedQuad.orderPoints(shuffled)
        assertEquals(0.1f, ordered.tl.x, 0.001f)
        assertEquals(0.88f, ordered.tr.x, 0.001f)
        assertEquals(0.9f, ordered.br.x, 0.001f)
        assertEquals(0.12f, ordered.bl.x, 0.001f)
    }

    @Test
    fun csvRoundTrip_preservesCoordinates() {
        val quad = NormalizedQuad(
            Point2D(0.1f, 0.2f),
            Point2D(0.8f, 0.2f),
            Point2D(0.85f, 0.9f),
            Point2D(0.05f, 0.9f)
        )
        val parsed = NormalizedQuad.fromCsv(quad.toCsv())
        assertTrue(quad.maxCornerDelta(parsed) < 0.0001f)
        assertFalse(parsed.isFullFrame())
    }
}
