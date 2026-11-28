package com.cleantv.mobile.ir

import android.content.Context
import android.hardware.ConsumerIrManager

data class IrPowerVariant(
    val label: String,
    val frequencyHz: Int,
    val bytes: IntArray,
)

/**
 * Encodes and transmits Panasonic Kaseikyo 48-bit IR Power frames via Android ConsumerIrManager.
 */
class PanasonicIrController(context: Context) {
    private val irManager: ConsumerIrManager? =
        context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager

    val variants: List<IrPowerVariant> = listOf(
        IrPowerVariant(
            label = "Chuẩn Panasonic Power Toggle (36.7 kHz)",
            frequencyHz = 36700,
            bytes = intArrayOf(0x02, 0x20, 0x80, 0x00, 0x3D, 0xBD),
        ),
        IrPowerVariant(
            label = "Panasonic Discrete Power On (36.7 kHz)",
            frequencyHz = 36700,
            bytes = intArrayOf(0x02, 0x20, 0x80, 0x00, 0x3E, 0xBE),
        ),
        IrPowerVariant(
            label = "Panasonic Power Toggle (38 kHz)",
            frequencyHz = 38000,
            bytes = intArrayOf(0x02, 0x20, 0x80, 0x00, 0x3D, 0xBD),
        ),
        IrPowerVariant(
            label = "Panasonic Subdevice 0x04 (36.7 kHz)",
            frequencyHz = 36700,
            bytes = intArrayOf(0x02, 0x20, 0x80, 0x04, 0x3D, 0xB9),
        ),
    )

    fun hasIrEmitter(): Boolean = irManager?.hasIrEmitter() == true

    /**
     * Transmits the selected Panasonic Kaseikyo Power variant (repeated 3x so the TV wakes reliably).
     */
    fun transmitPower(variantIndex: Int = 0): Result<IrPowerVariant> {
        val manager = irManager
        if (manager == null || !manager.hasIrEmitter()) {
            return Result.failure(IllegalStateException("Điện thoại không có mắt hồng ngoại (IR Blaster)"))
        }
        val variant = variants[variantIndex.mod(variants.size)]
        val pattern = buildKaseikyoPattern(variant.bytes, repeats = 3)
        return runCatching {
            manager.transmit(variant.frequencyHz, pattern)
            variant
        }
    }

    private fun buildKaseikyoPattern(bytes: IntArray, repeats: Int): IntArray {
        val unit = 432
        val headerMark = 3456
        val headerSpace = 1728
        val zeroSpace = unit
        val oneSpace = unit * 3
        val frameGap = 74000

        val frame = ArrayList<Int>(2 + bytes.size * 16 + 2)
        frame.add(headerMark)
        frame.add(headerSpace)

        for (b in bytes) {
            for (bit in 0 until 8) {
                frame.add(unit)
                frame.add(if (((b ushr bit) and 1) == 1) oneSpace else zeroSpace)
            }
        }
        frame.add(unit)
        frame.add(frameGap)

        val total = IntArray(frame.size * repeats)
        for (r in 0 until repeats) {
            for (i in frame.indices) {
                total[r * frame.size + i] = frame[i]
            }
        }
        return total
    }
}
