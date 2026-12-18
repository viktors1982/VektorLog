package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeatmapAndFogOfWarTest {

    @Test
    fun heatmap_aggregatesRepeatedCoordinatesAndNormalizesIntensity() {
        val hotPoint = PointCoordProjection(1L, 56.9496, 24.1052, 2f, 10.0, 1000L)
        val coldPoint = PointCoordProjection(1L, 56.9800, 24.1500, 2f, 10.0, 2000L)
        val input = List(10) { hotPoint } + listOf(coldPoint)

        val result = HeatmapEngine.build(input, gridZoom = 16)
        assertEquals(2, result.cells.size)
        assertEquals(10, result.maxHitCount)

        val maxCell = result.cells.maxBy { it.hitCount }
        val minCell = result.cells.minBy { it.hitCount }
        assertEquals(1.0f, maxCell.intensity, 0.01f)
        assertTrue(minCell.intensity < maxCell.intensity)
    }

    @Test
    fun fogOfWar_interpolatesSegmentsAndComputesExploredArea() {
        val empty = FogOfWarEngine.compute(emptyList())
        assertEquals(0, empty.uniqueCellCount)
        assertEquals(1, empty.explorerLevel)

        // Two points ~1.1 km apart on the same track should interpolate intermediate fog cells
        val pts = listOf(
            PointCoordProjection(1L, 56.9500, 24.1000, 15f, 10.0, 1000L),
            PointCoordProjection(1L, 56.9600, 24.1000, 15f, 10.0, 60_000L)
        )
        val fog = FogOfWarEngine.compute(pts)
        assertTrue("Expected interpolated cells >= 10, got ${fog.uniqueCellCount}", fog.uniqueCellCount >= 10)
        assertTrue("Expected positive km2 area", fog.exploredAreaKm2 > 0.05)
    }
}
