package com.fittrack.healthbridge

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Open Jinghuawei / Aicare algorithm (algNum = 1), ported from Elink's
 * published iOS source in AiLinkSecretFlutter/ios/Classes/Algorithm/AlgorithmSDK.m.
 */
object JinghuaweiAlgorithm {
    fun calculate(
        weightKg: Double,
        adc: Int,
        sex: Sex,
        age: Int,
        heightCm: Int,
    ): BodyComposition? {
        if (weightKg <= 0 || weightKg > 220) return null
        if (age !in 0..120) return null
        if (heightCm !in 1..269) return null
        if (adc !in 1..1000) return null

        val heightM = heightCm / 100.0
        val bmi = oneDecimalUp(weightKg / (heightM * heightM))
        val bone = boneMass(sex, heightM, age, adc, weightKg)
        val muscle = musclePercent(sex, weightKg, heightM, age, adc)
        val water = waterPercent(sex, bmi, adc, age)
        val fat = bodyFatPercent(sex, bmi, adc, age)
        val sub = subcutaneous(sex, age, fat)
        val protein = proteinPercent(fat, water, bone, weightKg, age, sex)
        val visceral = visceralFat(sex, weightKg, heightM, age, adc)
        val bmr = bmrKcal(sex, weightKg, heightM, age, adc)
        val bodyAge = bodyAge(age, bmi, sex)

        return BodyComposition(
            bmi = bmi,
            bodyFatPercent = oneDecimalUp(fat),
            subcutaneousFatPercent = oneDecimal(sub),
            visceralFat = visceral,
            musclePercent = oneDecimal(muscle),
            bmrKcal = bmr,
            boneMassKg = oneDecimal(bone),
            waterPercent = oneDecimal(water),
            bodyAge = bodyAge,
            proteinPercent = oneDecimal(protein),
        )
    }

    private fun boneMass(sex: Sex, heightM: Double, age: Int, adc: Int, weight: Double): Double {
        if (age < 10) return 1.0
        var bm = when {
            sex == Sex.Male && age < 15 ->
                0.015 * weight + (2 - 0.00055 * adc) * heightM + 0.035 * age - 1.79
            sex == Sex.Male ->
                0.015 * weight + (2 - 0.00055 * adc) * heightM - 1.15
            else ->
                0.000022 * adc * weight + (4.99 - 0.00284 * adc) * heightM + 0.0012 * adc - 4.45
        }
        bm = bm.coerceIn(weight * 0.02, weight * 0.15)
        if (bm < 1.0) bm = 1.0
        return bm
    }

    private fun musclePercent(sex: Sex, weight: Double, heightM: Double, age: Int, adc: Int): Double {
        if (age < 10) return 5.0
        val rom = when {
            sex == Sex.Male && age < 16 ->
                (0.0001262 * adc + 0.2196) * weight + (49.64 - 0.031 * adc) * heightM + 0.018 * adc + 0.52 * age - 46.5
            sex == Sex.Male ->
                (0.0001262 * adc + 0.2196) * weight + (49.64 - 0.031 * adc) * heightM + 0.018 * adc - 36.12
            age < 16 ->
                (0.0001555 * adc + 0.0448) * weight + (55.76 - 0.032 * adc) * heightM + 0.0225 * adc - 44.41
            else ->
                (0.0001555 * adc + 0.0448) * weight + (55.76 - 0.032 * adc) * heightM + 0.026 * adc - 45.51
        }
        return rom.coerceIn(15.0, 75.0)
    }

    private fun waterPercent(sex: Sex, bmi: Double, adc: Int, age: Int): Double {
        if (age < 5) return 60.0
        val moi = if (sex == Sex.Male) {
            1_000_000 / (bmi * (2.688 * adc - 78.28)) - 10058.0 / adc - 0.05 * age + 47.1
        } else {
            1_000_000 / (bmi * (2.467 * adc - 75.37)) - 14215.0 / adc - 0.034 * age + 43.2
        }
        return moi.coerceIn(20.0, 70.0)
    }

    private fun bodyFatPercent(sex: Sex, bmi: Double, adc: Int, age: Int): Double {
        if (age < 10) return 5.0
        val bfr = when {
            sex == Sex.Male && age < 15 ->
                -1_000_000 / (bmi * (1.966 * adc - 58.46)) + 13176.0 / adc - 1.8 * age + 67.04
            sex == Sex.Male ->
                -1_000_000 / (bmi * (1.966 * adc - 58.46)) + 13176.0 / adc + 0.067 * age + 36.79
            age < 15 ->
                -1_000_000 / (bmi * (1.803 * adc - 45.22)) + 18911.0 / adc - 0.485 * age + 49.1
            else ->
                -1_000_000 / (bmi * (1.803 * adc - 45.22)) + 18911.0 / adc + 0.046 * age + 41.5
        }
        return bfr.coerceIn(5.0, 50.0)
    }

    private fun subcutaneous(sex: Sex, age: Int, bfr: Double): Double {
        if (age < 5) return 10.0
        val sfr = if (sex == Sex.Male) 0.898 * bfr else 0.876 * bfr + 1.66
        return maxOf(sfr, 10.0)
    }

    private fun proteinPercent(
        bfr: Double,
        water: Double,
        bone: Double,
        weight: Double,
        age: Int,
        sex: Sex,
    ): Double {
        if (age < 5) return 10.0
        val factor = if (sex == Sex.Male) 0.8 else 0.75
        return (factor * (100 - bfr - water - bone / weight)).coerceIn(10.0, 50.0)
    }

    private fun visceralFat(sex: Sex, weight: Double, heightM: Double, age: Int, adc: Int): Int {
        if (age < 5) return 1
        val uvi = if (sex == Sex.Male) {
            0.224 * weight - 25.58 * heightM + 0.151 * age + 0.005 * adc + 29.0
        } else {
            0.183 * weight - 15.34 * heightM + 0.063 * age + 0.005 * adc + 14.2
        }
        return uvi.roundToInt().coerceIn(1, 20)
    }

    private fun bmrKcal(sex: Sex, weight: Double, heightM: Double, age: Int, adc: Int): Int {
        if (age < 5) return 0
        val bmr = if (sex == Sex.Male) {
            (9.937 + 0.0015 * adc) * weight + (1350 - 0.88 * adc) * heightM + 3088.0 / age + 0.748 * adc - 1263
        } else {
            (0.00307 * adc + 7.194) * weight + (1459 - 0.989 * adc) * heightM + 3105.0 / age + 0.923 * adc - 1386
        }
        return bmr.roundToInt()
    }

    private fun bodyAge(age: Int, bmi: Double, sex: Sex): Int {
        if (age < 18) return age
        val (ref, lowK, highK) = if (sex == Sex.Male) Triple(22.0, 0.04, 0.02) else Triple(21.2, 0.04, 0.02)
        val k = if (bmi < ref) lowK else highK
        val pAge = age * (1 + k * (bmi - ref))
        return pAge.coerceIn(age - 10.0, age + 10.0).roundToInt()
    }

    private fun oneDecimal(value: Double): Double = floor(value * 10.0) / 10.0
    private fun oneDecimalUp(value: Double): Double = (value * 10.0).roundToInt() / 10.0
}
