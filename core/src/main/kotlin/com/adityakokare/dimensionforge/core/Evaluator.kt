package com.adityakokare.dimensionforge.core

import kotlin.math.*

class CameraState(val position: Vec3, val target: Vec3, val lensMm: Double, val aperture: Double, val dof: Boolean, val focusDistance: Double)
class ObjectState(
    val id: String, val asset: String, val position: Vec3, val rotation: Quat, val scale: Vec3,
    val bones: Map<String, Quat>, val morphs: Map<String, Double>,
    val material: Map<String, Any?>?, val skin: Map<String, Any?>?, val cloth: ClothFrame?,
)
class ClothFrame(val cols: Int, val rows: Int, val positions: List<Vec3>)
class FrameState(val frame: Int, val camera: CameraState, val objects: List<ObjectState>)

/** Turns the stored scene plus a frame number into exactly what the renderer must show. */
class Evaluator(private val modelInfo: (String) -> ModelInfo?) {
    private val sims = HashMap<String, Pair<String, ClothSim>>()

    @Suppress("UNCHECKED_CAST")
    private fun keys(v: Any?) = (v as? List<Map<String, Any?>>).orEmpty().sortedBy { it.num("frame", 0.0) }

    /** Surrounding keys and eased blend factor for [frame]. */
    private fun span(k: List<Map<String, Any?>>, frame: Int): Triple<Map<String, Any?>, Map<String, Any?>, Double> {
        val after = k.indexOfFirst { it.num("frame", 0.0) >= frame }
        if (after == 0) return Triple(k[0], k[0], 0.0)
        if (after < 0) return Triple(k.last(), k.last(), 0.0)
        val a = k[after - 1]; val b = k[after]
        val t = (frame - a.num("frame", 0.0)) / (b.num("frame", 0.0) - a.num("frame", 0.0))
        return Triple(a, b, t * t * (3 - 2 * t))
    }

    private fun vecAt(base: Map<String, Any?>, k: List<Map<String, Any?>>, key: String, def: Vec3, frame: Int): Vec3 {
        val relevant = k.filter { it.containsKey(key) }
        if (relevant.isEmpty()) return base.vec(key, def)
        val (a, b, t) = span(relevant, frame)
        return a.vec(key, def).lerp(b.vec(key, def), t)
    }

    private fun numAt(base: Map<String, Any?>, k: List<Map<String, Any?>>, key: String, def: Double, frame: Int): Double {
        val relevant = k.filter { it.containsKey(key) }
        if (relevant.isEmpty()) return base.num(key, def)
        val (a, b, t) = span(relevant, frame)
        return a.num(key, def) + (b.num(key, def) - a.num(key, def)) * t
    }

    @Suppress("UNCHECKED_CAST")
    fun evaluate(scene: Node, frame: Int): FrameState {
        val fps = scene.child("timeline").num("fps", 24.0)
        val seconds = frame / fps

        val cam = scene.child("camera")
        val ck = keys(scene["camera_keys"])
        var pos = vecAt(cam, ck, "position", Vec3(0.0, 1.6, 5.0), frame)
        var target = vecAt(cam, ck, "target", Vec3(0.0, 1.2, 0.0), frame)
        val shake = scene.child("shake")
        val amp = shake.num("amplitude", 0.0)
        if (amp > 0) {
            val s = shake.int("seed", 1); val f = seconds * shake.num("frequency", 8.0)
            pos += Vec3(noise(s, f), noise(s + 1, f), noise(s + 2, f) * 0.3) * amp
            target += Vec3(noise(s + 3, f), noise(s + 4, f), 0.0) * amp
        }
        val camera = CameraState(
            pos, target, numAt(cam, ck, "lens_mm", 35.0, frame), numAt(cam, ck, "aperture", 2.8, frame),
            cam.bool("dof", false), numAt(cam, ck, "focus_distance", 5.0, frame),
        )

        val w = scene.child("wind")
        val wind = Wind(w.vec("direction", Vec3(1.0, 0.0, 0.0)), w.num("strength", 0.0), w.num("gust", 0.0), w.num("stiffness", 0.9), w.num("gravity", 9.81))

        val objects = scene.child("objects").map { (id, raw) ->
            val o = raw as Node
            val asset = o.str("asset")
            val k = keys(o["keys"])
            val position = vecAt(o, k, "position", Vec3(), frame)
            val rotation = Quat.euler(vecAt(o, k, "rotation", Vec3(), frame))
            val scale = vecAt(o, k, "scale", Vec3(1.0, 1.0, 1.0), frame)

            val bones = LinkedHashMap<String, Quat>()
            val poseKeys = keys(o["pose_keys"])
            (o["bones"] as? Map<String, Any?>)?.keys?.forEach { b -> bones[b] = Quat.euler((o["bones"] as Node).vec(b, Vec3())) }
            poseKeys.map { it.str("bone") }.distinct().forEach { b ->
                val (a, c, t) = span(poseKeys.filter { it.str("bone") == b }, frame)
                bones[b] = Quat.euler(a.vec("rotation", Vec3()).lerp(c.vec("rotation", Vec3()), t))
            }
            val info = modelInfo(asset)
            (o["ik"] as? Map<String, Any?>)?.forEach { (end, v) ->
                val t = v as Map<String, Any?>
                if (info != null) {
                    // IK targets are given in world space; the solver works in model space.
                    val local = rotation.inverse().rotate(t.vec("target", Vec3()) - position)
                    val model = Vec3(local.x / scale.x, local.y / scale.y, local.z / scale.z)
                    Ik.solve(info, bones, end, model, t.vec("pole", Vec3(0.0, 0.0, -1.0)))
                }
            }

            val morphs = LinkedHashMap<String, Double>()
            (o["expression"] as? Map<String, Any?>)?.forEach { (m, v) -> morphs[m] = (v as Number).toDouble() }
            val ek = keys(o["expression_keys"])
            if (ek.isNotEmpty()) {
                val (a, b, t) = span(ek, frame)
                val wa = a["weights"] as Map<String, Any?>; val wb = b["weights"] as Map<String, Any?>
                (wa.keys + wb.keys).forEach { m -> morphs[m] = wa.num(m, 0.0) + (wb.num(m, 0.0) - wa.num(m, 0.0)) * t }
            }

            val cloth = (o["cloth"] as? Node)?.let { c ->
                val spec = ClothSpec(
                    c.int("cols", 16), c.int("rows", 16), c.num("width", 1.2), c.num("height", 1.4), position,
                    (c["pins"] as List<*>).map { (it as Number).toInt() },
                )
                val signature = "$spec|$wind"
                val sim = sims[id]?.takeIf { it.first == signature }?.second
                    ?: ClothSim(spec, wind).also { sims[id] = signature to it }
                ClothFrame(spec.cols, spec.rows, sim.at(seconds))
            }
            ObjectState(id, asset, position, rotation, scale, bones, morphs, o["material"] as? Map<String, Any?>, o["skin"] as? Map<String, Any?>, cloth)
        }
        return FrameState(frame, camera, objects)
    }
}
