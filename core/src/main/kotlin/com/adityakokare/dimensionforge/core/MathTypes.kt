package com.adityakokare.dimensionforge.core

import kotlin.math.*

data class Vec3(val x: Double = 0.0, val y: Double = 0.0, val z: Double = 0.0) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)
    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(dot(this))
    fun normalized(): Vec3 { val l = length(); return if (l < 1e-12) Vec3() else this * (1.0 / l) }
    fun lerp(o: Vec3, t: Double) = this + (o - this) * t
    fun toList() = listOf(x, y, z)
}

data class Quat(val x: Double = 0.0, val y: Double = 0.0, val z: Double = 0.0, val w: Double = 1.0) {
    operator fun times(o: Quat) = Quat(
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
        w * o.w - x * o.x - y * o.y - z * o.z,
    )
    fun inverse() = Quat(-x, -y, -z, w)
    fun normalized(): Quat { val l = sqrt(x * x + y * y + z * z + w * w); return Quat(x / l, y / l, z / l, w / l) }
    fun rotate(v: Vec3): Vec3 {
        val q = Vec3(x, y, z)
        val t = q.cross(v) * 2.0
        return v + t * w + q.cross(t)
    }
    fun toList() = listOf(x, y, z, w)

    companion object {
        fun axisAngle(axis: Vec3, rad: Double): Quat {
            val a = axis.normalized(); val s = sin(rad / 2)
            return Quat(a.x * s, a.y * s, a.z * s, cos(rad / 2))
        }
        /** Degrees, applied X then Y then Z. */
        fun euler(deg: Vec3): Quat =
            axisAngle(Vec3(0.0, 0.0, 1.0), Math.toRadians(deg.z)) *
                axisAngle(Vec3(0.0, 1.0, 0.0), Math.toRadians(deg.y)) *
                axisAngle(Vec3(1.0, 0.0, 0.0), Math.toRadians(deg.x))
    }
}

/** Column-major 4x4 TRS matrix, the layout Filament and glTF use. */
fun trsMatrix(t: Vec3, q: Quat, s: Vec3): FloatArray {
    val x = q.rotate(Vec3(1.0, 0.0, 0.0)) * s.x
    val y = q.rotate(Vec3(0.0, 1.0, 0.0)) * s.y
    val z = q.rotate(Vec3(0.0, 0.0, 1.0)) * s.z
    return floatArrayOf(
        x.x.toFloat(), x.y.toFloat(), x.z.toFloat(), 0f,
        y.x.toFloat(), y.y.toFloat(), y.z.toFloat(), 0f,
        z.x.toFloat(), z.y.toFloat(), z.z.toFloat(), 0f,
        t.x.toFloat(), t.y.toFloat(), t.z.toFloat(), 1f,
    )
}

/** Seeded value noise in [-1, 1]; identical on every device. */
fun noise(seed: Int, t: Double): Double {
    fun h(n: Int): Double {
        var v = n * 374761393 + seed * 668265263
        v = (v xor (v ushr 13)) * 1274126177
        v = v xor (v ushr 16)
        return (v and 0x7fffffff) / 1073741823.5 - 1.0
    }
    val i = floor(t).toInt(); val f = t - floor(t); val u = f * f * (3 - 2 * f)
    return h(i) * (1 - u) + h(i + 1) * u
}
