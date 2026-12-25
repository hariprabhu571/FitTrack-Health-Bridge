package com.fittrack.healthbridge

import android.bluetooth.le.ScanRecord
import kotlin.math.pow

/**
 * HB-411 / LYE-0003 broadcast frame parser, adapted from LocalScale's MIT-licensed
 * BroadcastCodec (https://github.com/anxkhn/localscale).
 *
 * Decryption requires the separately distributed Elink SDK binary. We deliberately
 * do not treat ciphertext as weight or claim a decoded reading without that SDK.
 */
object Hb411BroadcastDecoder {
    data class Reading(val weightKg: Double, val stable: Boolean, val status: Int, val adc: Int, val algorithmId: Int)
    data class Result(val reading: Reading?, val reason: String, val unloaded:Boolean=false)

    fun decode(record: ScanRecord?): Result {
        if (record == null) return Result(null, "No scan record")
        val raw = record.bytes ?: return Result(null, "No advertising bytes")
        val manufacturer = ArrayList<ByteArray>()
        val sparse = record.manufacturerSpecificData
        for (i in 0 until sparse.size()) {
            val id = sparse.keyAt(i)
            val value = sparse.valueAt(i)
            manufacturer.add(byteArrayOf(id.toByte(), (id shr 8).toByte()) + value)
            manufacturer.add(value)
        }
        manufacturer.add(raw)
        val sdkAvailable = listOf("com.pinwang.ailinkble.AiLinkPwdUtil", "com.elinkthings.ailinksecretlib.AiLinkBleCheckUtil").any { runCatching { Class.forName(it) }.isSuccess }
        var validFrameFound = false
        for (candidate in manufacturer) {
            if (candidate.size < 20) continue
            for (offset in 0..candidate.size - 20) {
                val frame = candidate.copyOfRange(offset, offset + 20)
                val cid = frame[0].toInt() and 255
                if (cid != 0x16) continue
                val encrypted = frame.copyOfRange(10, 20)
                val checksum = encrypted.fold(0) { sum, b -> (sum + (b.toInt() and 255)) and 255 }
                if (checksum != (frame[9].toInt() and 255)) continue
                validFrameFound = true
                val plaintexts = listOfNotNull(decryptLingYang(encrypted), decryptBroadcast(cid, frame[1].toInt() and 255, frame[2].toInt() and 255, encrypted))
                for (plain in plaintexts) {
                    val reading = parsePlain(plain)
                    if (reading != null) { if(reading.weightKg<5.0)return Result(null,"Decoded HB-411 unloaded frame",unloaded=true); return Result(reading,"Decoded HB-411 encrypted frame") }
                }
            }
        }
        return if (validFrameFound && !sdkAvailable) Result(null, "Valid encrypted HB-411 frame; AiLinkPwdUtil SDK class NOT installed")
        else if (validFrameFound) Result(null, "SDK present but decrypt or plaintext validation failed")
        else Result(null, "No checksum-valid CID 0x16 frame")
    }

    private fun decryptLingYang(ciphertext: ByteArray): ByteArray? {
        // Optional runtime SDK bridge; avoid a hard compile-time dependency.
        return runCatching {
            val cls = Class.forName("com.pinwang.ailinkble.AiLinkPwdUtil")
            val method = cls.getMethod("decryptLingYang", ByteArray::class.java)
            method.invoke(null, ciphertext) as? ByteArray
        }.getOrNull()
    }

    private fun decryptBroadcast(cid: Int, vid: Int, pid: Int, encrypted: ByteArray): ByteArray? = runCatching {
        val cls = Class.forName("com.elinkthings.ailinksecretlib.AiLinkBleCheckUtil")
        val method = cls.getMethod("decryptBroadcast", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, ByteArray::class.java)
        method.invoke(null, cid, vid, pid, encrypted) as? ByteArray
    }.getOrNull()

    private fun parsePlain(bytes: ByteArray): Reading? {
        if (bytes.size < 10) return null
        val status = bytes[1].toInt() and 255
        if (status !in setOf(0, 1, 2, 3, 255)) return null
        val flags = bytes[2].toInt() and 255
        val unit = (flags shr 3) and 15
        val decimals = (flags shr 1) and 3
        val stable = flags and 1 == 1
        val rawWeight = ((bytes[3].toInt() and 127) shl 8) or (bytes[4].toInt() and 255)
        val adc = ((bytes[5].toInt() and 255) shl 8) or (bytes[6].toInt() and 255)
        val algorithmId = bytes[7].toInt() and 255
        var kg = rawWeight / 10.0.pow(decimals)
        kg = when (unit) {
            1 -> kg / 2.0
            4, 6 -> kg / 2.2046226218
            else -> kg
        }
        if (kg !in 0.0..250.0 || (adc != 0 && adc != 65535 && adc !in 1..1000)) return null
        return Reading(kg, stable, status, adc, algorithmId)
    }
}
