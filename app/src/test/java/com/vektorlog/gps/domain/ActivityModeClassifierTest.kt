package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityModeClassifierTest {

    @Test
    fun classifyInstant_coversAllModes() {
        assertEquals(TransportMode.STATIONARY, ActivityModeClassifier.classifyInstant(0.1f))
        assertEquals(TransportMode.WALKING, ActivityModeClassifier.classifyInstant(1.4f))
        assertEquals(TransportMode.RUNNING, ActivityModeClassifier.classifyInstant(3.1f))
        assertEquals(TransportMode.CYCLING, ActivityModeClassifier.classifyInstant(6.5f))
        assertEquals(TransportMode.DRIVING, ActivityModeClassifier.classifyInstant(22.0f))
        assertEquals(TransportMode.FLIGHT, ActivityModeClassifier.classifyInstant(190.0f, 9500.0))
    }

    @Test
    fun classifyPoints_distinguishesWalkingCyclingDrivingAndFlight() {
        fun synth(speed: Float, alt: Double = 20.0): List<TrackPointEntity> =
            (0..20).map { i ->
                TrackPointEntity(
                    trackId = 1L,
                    timestampMs = i * 5_000L,
                    latitude = 56.95 + i * 0.0001,
                    longitude = 24.10,
                    altitudeM = alt,
                    speedMps = speed
                )
            }

        assertEquals(TransportMode.UNKNOWN, ActivityModeClassifier.classifyPoints(emptyList()))
        assertEquals(TransportMode.WALKING, ActivityModeClassifier.classifyPoints(synth(1.3f)))
        assertEquals(TransportMode.RUNNING, ActivityModeClassifier.classifyPoints(synth(3.0f)))
        assertEquals(TransportMode.CYCLING, ActivityModeClassifier.classifyPoints(synth(6.2f)))
        assertEquals(TransportMode.DRIVING, ActivityModeClassifier.classifyPoints(synth(18.0f)))
        assertEquals(TransportMode.FLIGHT, ActivityModeClassifier.classifyPoints(synth(210.0f, 10000.0)))
    }
}
