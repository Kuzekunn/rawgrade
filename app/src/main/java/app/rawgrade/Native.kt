package app.rawgrade

import java.nio.ByteBuffer

object Native {
    init { System.loadLibrary("rawgrade") }

    @JvmStatic external fun open(fd: Int, maxSide: Int): Long
    @JvmStatic external fun close(h: Long)
    @JvmStatic external fun proxySize(h: Long): IntArray
    @JvmStatic external fun autoEv(h: Long): Float
    @JvmStatic external fun meta(h: Long): String
    @JvmStatic external fun proxyPixels(h: Long): ByteBuffer
    @JvmStatic external fun histogram(h: Long, params: FloatArray, out: IntArray)
    @JvmStatic external fun decodeFull(h: Long): Long
    @JvmStatic external fun fullSize(fh: Long): IntArray
    @JvmStatic external fun renderFull(fh: Long, params: FloatArray, bitmap: android.graphics.Bitmap)
    @JvmStatic external fun freeFull(fh: Long)
    @JvmStatic external fun thumb(fd: Int): ByteArray?
}

/** Indices MUST match the P_* enum in grade.h. */
object P {
    const val EV = 0; const val TEMP = 1; const val TINT = 2; const val CONTRAST = 3
    const val HIGHLIGHTS = 4; const val SHADOWS = 5; const val SATURATION = 6; const val VIBRANCE = 7
    const val BASE_EV = 8; const val COUNT = 10
}

data class SliderDef(val index: Int, val label: String, val min: Float, val max: Float)

val SLIDERS = listOf(
    SliderDef(P.EV, "Exposure", -4f, 4f),
    SliderDef(P.TEMP, "Temperature", -1f, 1f),
    SliderDef(P.TINT, "Tint", -1f, 1f),
    SliderDef(P.CONTRAST, "Contrast", -1f, 1f),
    SliderDef(P.HIGHLIGHTS, "Highlights", -1f, 1f),
    SliderDef(P.SHADOWS, "Shadows", -1f, 1f),
    SliderDef(P.SATURATION, "Saturation", -1f, 1f),
    SliderDef(P.VIBRANCE, "Vibrance", -1f, 1f),
)

/** Kotlin mirror of make_consts() in grade.h, used for GL uniforms. */
class GradeUniforms(p: FloatArray) {
    val k: Float = Math.pow(2.0, (p[P.EV] + p[P.BASE_EV]).toDouble()).toFloat()
    val wb = FloatArray(3)
    val contrast = p[P.CONTRAST]; val highlights = p[P.HIGHLIGHTS]; val shadows = p[P.SHADOWS]
    val sat = p[P.SATURATION]; val vib = p[P.VIBRANCE]
    init {
        val t = p[P.TEMP] * 0.5; val ti = p[P.TINT] * 0.35
        val m0 = Math.pow(2.0, t); val m1 = Math.pow(2.0, -ti); val m2 = Math.pow(2.0, -t)
        val n = 0.2627 * m0 + 0.6780 * m1 + 0.0593 * m2
        wb[0] = (m0 / n).toFloat(); wb[1] = (m1 / n).toFloat(); wb[2] = (m2 / n).toFloat()
    }
}
