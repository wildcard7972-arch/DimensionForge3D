package com.adityakokare.dimensionforge.core

import kotlin.math.*

data class ClothSpec(
    val cols: Int, val rows: Int, val width: Double, val height: Double,
    val origin: Vec3, val pins: List<Int>,
)

data class Wind(val direction: Vec3, val strength: Double, val gust: Double, val stiffness: Double, val gravity: Double)

/**
 * Verlet cloth with a fixed 1/120 s step. Frame N is always reached by stepping from frame 0,
 * so preview and export match. Row 0 is the top edge. No self or object collision.
 */
class ClothSim(val spec: ClothSpec, private val wind: Wind) {
    private val n = spec.cols * spec.rows
    private val rest = Array(n) { i ->
        val c = i % spec.cols; val r = i / spec.cols
        spec.origin + Vec3((c.toDouble() / (spec.cols - 1) - 0.5) * spec.width, -r.toDouble() / (spec.rows - 1) * spec.height, 0.0)
    }
    private var pos = rest.copyOf()
    private var prev = rest.copyOf()
    private var steps = 0
    private val pinned = BooleanArray(n).also { a -> spec.pins.forEach { if (it in 0 until n) a[it] = true } }
    private val links = ArrayList<Triple<Int, Int, Double>>()
    private val strength = ArrayList<Double>()

    init {
        fun link(a: Int, b: Int, k: Double) { links += Triple(a, b, (rest[a] - rest[b]).length()); strength += k }
        val w = spec.cols
        for (r in 0 until spec.rows) for (c in 0 until w) {
            val i = r * w + c
            if (c + 1 < w) link(i, i + 1, 1.0)
            if (r + 1 < spec.rows) link(i, i + w, 1.0)
            if (c + 1 < w && r + 1 < spec.rows) { link(i, i + w + 1, 0.6); link(i + 1, i + w, 0.6) }
            if (c + 2 < w) link(i, i + 2, 0.2)
            if (r + 2 < spec.rows) link(i, i + 2 * w, 0.2)
        }
    }

    private fun step() {
        val t = steps * DT
        val dir = wind.direction.normalized()
        for (i in 0 until n) {
            if (pinned[i]) continue
            val p = pos[i]
            val gust = 1.0 + wind.gust * noise(11, t * 1.7 + p.x * 0.8)
            val flutter = Vec3(0.0, 0.0, wind.gust * noise(23, t * 4.0 + p.x * 3.0 + p.y * 2.0))
            val acc = Vec3(0.0, -wind.gravity, 0.0) + (dir * gust + flutter) * wind.strength
            var next = p + (p - prev[i]) * 0.985 + acc * (DT * DT)
            if (next.y < 0.01) next = next.copy(y = 0.01)
            prev[i] = p
            pos[i] = next
        }
        repeat(6) {
            for (k in links.indices) {
                val (a, b, len) = links[k]
                val d = pos[b] - pos[a]
                val dist = d.length()
                if (dist < 1e-9) continue
                val wa = if (pinned[a]) 0.0 else 1.0; val wb = if (pinned[b]) 0.0 else 1.0
                if (wa + wb == 0.0) continue
                val corr = d * ((dist - len) / dist * strength[k] * wind.stiffness.coerceIn(0.05, 1.0) / (wa + wb))
                pos[a] = pos[a] + corr * wa
                pos[b] = pos[b] - corr * wb
            }
        }
        steps++
    }

    /** Vertex positions at [seconds]. Rewinds and re-simulates when asked for an earlier time. */
    fun at(seconds: Double): List<Vec3> {
        val wanted = (seconds * 120).roundToInt()
        if (wanted < steps) { pos = rest.copyOf(); prev = rest.copyOf(); steps = 0 }
        while (steps < wanted) step()
        return pos.toList()
    }

    companion object { const val DT = 1.0 / 120 }
}
