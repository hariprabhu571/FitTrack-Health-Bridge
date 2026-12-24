package com.fittrack.healthbridge

/**
 * Tracks one scale session without confusing repeated BLE advertisements with
 * independent measurements. Status 255 is a completion candidate, not proof
 * that the hardware stable bit was set.
 *
 * This class does not write to Health Connect.
 */
class Hb411MeasurementTracker {
    data class Decision(
        val candidateKg: Double?,
        val hardwareConfirmedKg: Double?,
        val completedWithoutStable: Boolean,
        val readyForAutomaticSave: Boolean
    )

    private var lastWeightKg: Double? = null
    private var stableWeightKg: Double? = null
    private var completed = false
    private var completionWeightKg: Double? = null

    fun observe(weightKg: Double, stable: Boolean, status: Int): Decision {
        if (!weightKg.isFinite() || weightKg !in 5.0..250.0) {
            return snapshot()
        }
        if (lastWeightKg != null && kotlin.math.abs(lastWeightKg!! - weightKg) > 0.1) {
            stableWeightKg = null
            completed = false
            completionWeightKg = null
        }
        lastWeightKg = weightKg
        if (stable) stableWeightKg = weightKg
        if (status == 255) {
            completed = true
            completionWeightKg = weightKg
        }
        return snapshot()
    }

    fun reset() {
        lastWeightKg = null
        stableWeightKg = null
        completed = false
        completionWeightKg = null
    }

    private fun snapshot(): Decision {
        val matchingStable = stableWeightKg?.takeIf {
            lastWeightKg != null && completionWeightKg != null &&
                kotlin.math.abs(it - lastWeightKg!!) <= 0.1 &&
                kotlin.math.abs(it - completionWeightKg!!) <= 0.1
        }
        return Decision(
            candidateKg = lastWeightKg,
            hardwareConfirmedKg = matchingStable,
            completedWithoutStable = completed && matchingStable == null,
            readyForAutomaticSave = completed && matchingStable != null
        )
    }
}
