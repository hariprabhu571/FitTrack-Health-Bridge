package com.fittrack.healthbridge

enum class Sex { Female, Male }
data class BodyComposition(val bmi: Double, val bodyFatPercent: Double, val subcutaneousFatPercent: Double, val visceralFat: Int, val musclePercent: Double, val bmrKcal: Int, val boneMassKg: Double, val waterPercent: Double, val bodyAge: Int, val proteinPercent: Double)
