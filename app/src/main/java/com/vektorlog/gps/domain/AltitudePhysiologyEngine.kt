package com.vektorlog.gps.domain

import kotlin.math.ln
import kotlin.math.pow

enum class HypoxiaRiskTier {
    SEA_LEVEL,
    MODERATE_ALTITUDE,
    HIGH_ALTITUDE,
    VERY_HIGH_ALTITUDE,
    EXTREME_ALTITUDE
}

data class AltitudePhysiologySnapshot(
    val altitudeMeters: Double,
    val isaPressureHpa: Float,
    val airDensityKgM3: Float,
    val effectiveOxygenPct: Float,
    val estimatedRestingSpo2Pct: Int,
    val waterBoilingPointC: Float,
    val aerobicVo2PenaltyPct: Float,
    val riskTier: HypoxiaRiskTier
)

/**
 * International Standard Atmosphere (ISA) & Mountain Hypoxia / AMS Physiology Advisor:
 * - Barometric ISA pressure P(h) = 1013.25 * (1 - 2.25577e-5 * h)^5.25588 hPa
 * - ISA air density rho(h) = 1.225 * (1 - 2.25577e-5 * h)^4.25588 kg/m^3
 * - Effective sea-level equivalent oxygen % = 20.95 * (P(h) / 1013.25)
 * - Empirical unacclimatized resting arterial SpO2 estimate & Daniels aerobic VO2max penalty %
 * - Clausius-Clapeyron water boiling point at ambient pressure (essential backcountry utility)
 * - Lake Louise altitude acclimatization / Acute Mountain Sickness (AMS) risk tier
 */
object AltitudePhysiologyEngine {

    private const val SEA_LEVEL_HPA = 1013.25
    private const val SEA_LEVEL_RHO = 1.225
    private const val SEA_LEVEL_O2_PCT = 20.95

    fun isaPressureHpa(altitudeM: Double): Double {
        if (!altitudeM.isFinite()) return SEA_LEVEL_HPA
        val h = altitudeM.coerceIn(-500.0, 11_000.0)
        return SEA_LEVEL_HPA * (1.0 - 2.25577e-5 * h).pow(5.25588)
    }

    fun isaAirDensityKgM3(altitudeM: Double): Double {
        if (!altitudeM.isFinite()) return SEA_LEVEL_RHO
        val h = altitudeM.coerceIn(-500.0, 11_000.0)
        return SEA_LEVEL_RHO * (1.0 - 2.25577e-5 * h).pow(4.25588)
    }

    /**
     * Water boiling point in °C via Clausius-Clapeyron relation from pressure in hPa
     * (100.0 °C at 1013.25 hPa, ~90.1 °C at 3000m, ~81.5 °C at 5500m).
     */
    fun waterBoilingPointC(pressureHpa: Double): Double {
        if (!pressureHpa.isFinite() || pressureHpa <= 100.0) return 100.0
        val invT = (1.0 / 373.15) - (8.31446 / 40_660.0) * ln(pressureHpa / SEA_LEVEL_HPA)
        return ((1.0 / invT) - 273.15).coerceIn(60.0, 105.0)
    }

    fun evaluate(altitudeM: Double, measuredPressureHpa: Float? = null): AltitudePhysiologySnapshot {
        val h = if (altitudeM.isFinite()) altitudeM.coerceIn(-500.0, 9_500.0) else 0.0
        val pressure = if (measuredPressureHpa != null && measuredPressureHpa.isFinite() && measuredPressureHpa in 250f..1100f) {
            measuredPressureHpa.toDouble()
        } else {
            isaPressureHpa(h)
        }
        val rho = isaAirDensityKgM3(h)
        val effO2 = (SEA_LEVEL_O2_PCT * (pressure / SEA_LEVEL_HPA)).coerceIn(5.0, 22.0)

        // Empirical unacclimatized resting SpO2 curve (98% at sea level, ~92% at 2500m, ~85% at 4000m, ~75% at 5500m)
        val spo2 = when {
            h <= 500.0 -> 98
            else -> {
                val km = h / 1000.0
                (99.0 - 0.55 * km * km - 1.1 * km).toInt().coerceIn(60, 98)
            }
        }

        // Aerobic VO2max drop above 1000m (~7.5% per 1000m above 1000m)
        val vo2Penalty = if (h > 1_000.0) {
            (((h - 1_000.0) / 1_000.0) * 7.5).toFloat().coerceIn(0f, 65f)
        } else {
            0f
        }

        val tier = when {
            h >= 5_500.0 -> HypoxiaRiskTier.EXTREME_ALTITUDE
            h >= 3_500.0 -> HypoxiaRiskTier.VERY_HIGH_ALTITUDE
            h >= 2_500.0 -> HypoxiaRiskTier.HIGH_ALTITUDE
            h >= 1_500.0 -> HypoxiaRiskTier.MODERATE_ALTITUDE
            else -> HypoxiaRiskTier.SEA_LEVEL
        }

        return AltitudePhysiologySnapshot(
            altitudeMeters = h,
            isaPressureHpa = pressure.toFloat(),
            airDensityKgM3 = rho.toFloat(),
            effectiveOxygenPct = effO2.toFloat(),
            estimatedRestingSpo2Pct = spo2,
            waterBoilingPointC = waterBoilingPointC(pressure).toFloat(),
            aerobicVo2PenaltyPct = vo2Penalty,
            riskTier = tier
        )
    }
}
