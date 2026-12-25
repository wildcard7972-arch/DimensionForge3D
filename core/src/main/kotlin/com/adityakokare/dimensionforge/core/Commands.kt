package com.adityakokare.dimensionforge.core

import kotlin.math.*
import kotlin.random.Random

private typealias Edit = (Node, Map<String, Any?>, Session) -> Any?

/** Scene-editing commands. Each receives a private copy of the scene. */
object Commands {
    val EXPRESSIONS: Map<String, Map<String, Double>> = linkedMapOf(
        "neutral" to emptyMap(),
        "smile" to mapOf("smile" to 1.0),
        "angry" to mapOf("browDown" to 1.0, "mouthWide" to 0.3),
        "surprise" to mapOf("browUp" to 1.0, "jawOpen" to 0.8),
        "scared" to mapOf("browUp" to 0.8, "jawOpen" to 0.4, "mouthWide" to 0.7),
        "viseme_A" to mapOf("jawOpen" to 1.0),
        "viseme_E" to mapOf("jawOpen" to 0.3, "mouthWide" to 0.8),
        "viseme_I" to mapOf("jawOpen" to 0.2, "mouthWide" to 1.0),
        "viseme_O" to mapOf("jawOpen" to 0.6, "mouthPucker" to 0.7),
        "viseme_U" to mapOf("jawOpen" to 0.25, "mouthPucker" to 1.0),
        "viseme_MBP" to emptyMap(),
    )

    private fun obj(s: Node, p: Map<String, Any?>): Node {
        val id = p.str("id")
        @Suppress("UNCHECKED_CAST")
        return s.child("objects")[id] as? Node ?: throw IllegalArgumentException("No object '$id'")
    }

    @Suppress("UNCHECKED_CAST")
    private fun putKey(holder: Node, list: String, key: Node, same: (Map<String, Any?>) -> Boolean = { true }) {
        val l = holder.getOrPut(list) { ArrayList<Any?>() } as MutableList<Any?>
        l.removeAll { val m = it as Map<String, Any?>; m["frame"] == key["frame"] && same(m) }
        require(l.size < 2000) { "Too many keyframes" }
        l.add(key)
    }

    private fun frameOf(p: Map<String, Any?>): Double? {
        if (p["frame"] == null) return null
        val f = p.int("frame", 0)
        require(f in 0..100000) { "'frame' out of range" }
        return f.toDouble()
    }

    private fun newId(s: Node, p: Map<String, Any?>, base: String): String {
        val objects = s.child("objects")
        val wanted = p["id"] as? String
        if (wanted != null) {
            require(Regex("[A-Za-z0-9_-]{1,40}").matches(wanted)) { "id may use letters, digits, _ and -" }
            require(wanted !in objects) { "Object '$wanted' already exists" }
            return wanted
        }
        var i = 1
        while ("${base}_$i" in objects) i++
        return "${base}_$i"
    }

    private fun checkAsset(asset: String, session: Session) {
        if (asset == "builtin:cloth") return
        require(!asset.startsWith("builtin:env")) { "Use set_environment" }
        session.modelInfo(asset)
    }

    private fun create(s: Node, p: Map<String, Any?>, session: Session, id: String): Node {
        val asset = p.str("asset")
        checkAsset(asset, session)
        require(s.child("objects").size < 300) { "Object limit (300) reached" }
        val defaultPos = if (asset == "builtin:cloth") Vec3(0.0, 2.2, 0.0) else Vec3()
        val o = node("asset" to asset, "position" to p.vec("position", defaultPos).toList(),
            "rotation" to p.vec("rotation", Vec3()).toList(), "scale" to p.vec("scale", Vec3(1.0, 1.0, 1.0)).toList())
        if (asset == "builtin:cloth") {
            val cols = p.int("cols", 16); val rows = p.int("rows", 18)
            require(cols in 2..32 && rows in 2..32) { "cols and rows must be 2..32" }
            val w = p.num("width", 1.2); val h = p.num("height", 1.4)
            require(w in 0.05..20.0 && h in 0.05..20.0) { "width and height must be 0.05..20" }
            o["cloth"] = node("cols" to cols.toDouble(), "rows" to rows.toDouble(), "width" to w, "height" to h,
                "pins" to (0 until cols).map { it.toDouble() })
        }
        s.child("objects")[id] = o
        return o
    }

    private fun unit(p: Map<String, Any?>, key: String, def: Double): Double {
        val v = p.num(key, def)
        require(v in 0.0..1.0) { "'$key' must be 0..1" }
        return v
    }

    private fun positive(v: Vec3): Vec3 { require(v.x > 0 && v.y > 0 && v.z > 0) { "scale must be positive" }; return v }

    private fun meshName(o: Node, p: Map<String, Any?>, session: Session): String? {
        val mesh = p["mesh"] as? String ?: return null
        val names = session.modelInfo(o.str("asset"))?.materials?.keys.orEmpty()
        require(mesh in names) { "No mesh '$mesh'. Meshes: $names" }
        return mesh
    }

    private fun cameraFields(p: Map<String, Any?>): Node {
        val c = node()
        for (k in listOf("position", "target")) if (p[k] != null) c[k] = p.vec(k, Vec3()).toList()
        fun range(k: String, lo: Double, hi: Double) {
            if (p[k] == null) return
            val v = p.num(k, 0.0)
            require(v in lo..hi) { "'$k' must be $lo..$hi" }
            c[k] = v
        }
        range("lens_mm", 8.0, 300.0); range("aperture", 0.95, 32.0); range("focus_distance", 0.1, 1000.0)
        return c
    }

    val EDITS: Map<String, Edit> = linkedMapOf(
        "spawn_asset" to { s, p, session ->
            val id = newId(s, p, p.str("asset").substringAfter(':').substringBefore('.').replace(Regex("[^A-Za-z0-9_-]"), "_").take(30))
            create(s, p, session, id)
            node("id" to id)
        },
        "transform_object" to { s, p, _ ->
            val o = obj(s, p)
            val frame = frameOf(p)
            val change = node()
            for (k in listOf("position", "rotation", "scale")) if (p[k] != null) {
                val v = p.vec(k, Vec3()); if (k == "scale") positive(v)
                change[k] = v.toList()
            }
            require(change.isNotEmpty()) { "Give position, rotation or scale" }
            if (frame == null) o.putAll(change) else putKey(o, "keys", node("frame" to frame).apply { putAll(change) })
            null
        },
        "delete_object" to { s, p, _ -> obj(s, p); s.child("objects").remove(p.str("id")); null },
        "scatter_instances" to { s, p, session ->
            val count = p.int("count", 10)
            require(count in 1..200) { "count must be 1..200" }
            val center = p.vec("center", Vec3())
            val radius = p.num("radius", 2.0)
            require(radius > 0) { "radius must be positive" }
            val lo = p.num("min_scale", 0.7); val hi = p.num("max_scale", 1.3)
            require(lo > 0 && hi >= lo) { "Need 0 < min_scale <= max_scale" }
            val rnd = Random(p.int("seed", 1))
            val prefix = (p["prefix"] as? String ?: "scatter").also { require(Regex("[A-Za-z0-9_-]{1,30}").matches(it)) { "Bad prefix" } }
            var n = 0
            val ids = (0 until count).map {
                while ("${prefix}_$n" in s.child("objects")) n++
                val id = "${prefix}_$n"
                val r = radius * sqrt(rnd.nextDouble()); val a = rnd.nextDouble() * 2 * PI
                val k = lo + (hi - lo) * rnd.nextDouble()
                create(s, node("asset" to p.str("asset"), "position" to (center + Vec3(r * cos(a), 0.0, r * sin(a))).toList(),
                    "rotation" to listOf(0.0, rnd.nextDouble() * 360, 0.0), "scale" to listOf(k, k, k)), session, id)
                id
            }
            node("ids" to ids)
        },
        "pose_bone" to { s, p, session ->
            val o = obj(s, p)
            val bone = p.str("bone")
            val info = session.modelInfo(o.str("asset"))
            require(info != null && bone in info.joints) { "No bone '$bone'. Bones: ${info?.joints?.keys ?: "none"}" }
            require(p["rotation"] != null) { "'rotation' [x,y,z] degrees is required" }
            val r = p.vec("rotation", Vec3()).toList()
            val frame = frameOf(p)
            if (frame == null) o.child("bones")[bone] = r
            else putKey(o, "pose_keys", node("frame" to frame, "bone" to bone, "rotation" to r)) { it["bone"] == bone }
            null
        },
        "set_ik_target" to { s, p, session ->
            val o = obj(s, p)
            val bone = p.str("bone")
            if (p.bool("clear", false)) { o.child("ik").remove(bone) } else {
                val info = session.modelInfo(o.str("asset"))
                val mid = info?.joints?.get(bone)?.parent
                require(mid != null && info.joints[mid]?.parent != null) { "'$bone' needs two parent bones (try hand_L or foot_R)" }
                require(p["target"] != null) { "'target' [x,y,z] is required" }
                o.child("ik")[bone] = node("target" to p.vec("target", Vec3()).toList(), "pole" to p.vec("pole", Vec3(0.0, 0.0, -1.0)).toList())
            }
            null
        },
        "set_expression" to { s, p, session ->
            val o = obj(s, p)
            val weights = LinkedHashMap<String, Any?>()
            val preset = p["preset"] as? String
            if (preset != null) {
                val w = EXPRESSIONS[preset] ?: throw IllegalArgumentException("Unknown preset. Use one of ${EXPRESSIONS.keys}")
                val k = unit(p, "intensity", 1.0)
                w.forEach { (m, v) -> weights[m] = v * k }
            }
            @Suppress("UNCHECKED_CAST")
            (p["weights"] as? Map<String, Any?>)?.let { w -> w.keys.forEach { weights[it] = unit(w, it, 0.0) } }
            require(preset != null || p["weights"] != null) { "Give 'preset' or 'weights'" }
            val available = session.modelInfo(o.str("asset"))?.morphTargets?.values?.flatten()?.toSet().orEmpty()
            require(available.isNotEmpty()) { "This model has no morph targets" }
            val missing = weights.keys.filter { it !in available }
            val frame = frameOf(p)
            if (frame == null) o["expression"] = weights else putKey(o, "expression_keys", node("frame" to frame, "weights" to weights))
            node("applied" to weights.filterKeys { it in available }, "missing_targets" to missing)
        },
        "set_material" to { s, p, session ->
            val o = obj(s, p)
            require(session.modelInfo(o.str("asset"))?.hasUv != false) { "Model has no UVs, so materials cannot be replaced" }
            val m = o.child("material")
            meshName(o, p, session)?.let { m["mesh"] = it }
            if (p["base_color"] != null) m["base_color"] = p.vec("base_color", Vec3()).toList()
            for (k in listOf("roughness", "metallic")) if (p[k] != null) m[k] = unit(p, k, 0.0)
            for (k in listOf("base_color_map", "normal_map", "roughness_map", "metallic_map")) if (p.containsKey(k)) {
                val name = p[k] as? String
                if (name == null) m.remove(k) else { session.assetFile(name); m[k] = name }
            }
            null
        },
        "set_skin_shader" to { s, p, session ->
            val o = obj(s, p)
            require(session.modelInfo(o.str("asset"))?.hasUv != false) { "Model has no UVs, so the shader cannot be applied" }
            val meshes = session.modelInfo(o.str("asset"))?.materials?.keys.orEmpty()
            val target = meshName(o, p, session) ?: meshes.firstOrNull { it.startsWith("skin") }
            if (!p.bool("enabled", true)) o.remove("skin") else o["skin"] = node(
                "mesh" to target,
                "sss" to unit(p, "sss", 0.5), "toon" to unit(p, "toon", 0.35), "rim" to unit(p, "rim", 0.25),
                "toon_steps" to p.int("toon_steps", 3).also { require(it in 2..8) { "toon_steps must be 2..8" } }.toDouble(),
                "sss_color" to p.vec("sss_color", Vec3(0.9, 0.25, 0.15)).toList(),
            )
            null
        },
        "set_camera" to { s, p, _ ->
            val c = s.child("camera")
            c.putAll(cameraFields(p))
            if (p["dof"] != null) c["dof"] = p.bool("dof", false)
            // A direct camera change replaces any animation, otherwise it would have no visible effect.
            s["camera_keys"] = ArrayList<Any?>()
            null
        },
        "animate_camera" to { s, p, _ ->
            val keys = p["keys"] as? List<*> ?: throw IllegalArgumentException("'keys' array is required")
            require(keys.size in 1..500) { "1..500 keys" }
            s["camera_keys"] = keys.mapTo(ArrayList<Any?>()) { raw ->
                @Suppress("UNCHECKED_CAST")
                val k = raw as? Map<String, Any?> ?: throw IllegalArgumentException("Each key must be an object")
                val frame = frameOf(k) ?: throw IllegalArgumentException("Each key needs 'frame'")
                node("frame" to frame).apply { putAll(cameraFields(k)) }
            }
            null
        },
        "set_camera_shake" to { s, p, _ ->
            val amp = p.num("amplitude", 0.02); val freq = p.num("frequency", 8.0)
            require(amp in 0.0..1.0 && freq in 0.0..60.0) { "amplitude 0..1, frequency 0..60" }
            s["shake"] = node("amplitude" to amp, "frequency" to freq, "seed" to p.int("seed", 1).toDouble())
            null
        },
        "add_light" to { s, p, _ ->
            val lights = s.child("lights")
            val id = p["id"] as? String ?: "light_${lights.size + 1}"
            require(Regex("[A-Za-z0-9_-]{1,40}").matches(id)) { "Bad light id" }
            require(id in lights || lights.size < 32) { "Light limit reached" }
            val type = p["type"] as? String ?: "point"
            require(type in listOf("point", "spot", "directional")) { "type: point, spot or directional" }
            val intensity = p.num("intensity", if (type == "directional") 1500.0 else 30000.0)
            require(intensity >= 0) { "intensity must be >= 0" }
            lights[id] = node("type" to type, "color" to p.vec("color", Vec3(1.0, 1.0, 1.0)).toList(), "intensity" to intensity,
                "position" to p.vec("position", Vec3(0.0, 2.5, 1.0)).toList(), "direction" to p.vec("direction", Vec3(0.0, -1.0, 0.0)).toList(),
                "falloff" to p.num("falloff", 10.0), "cone_deg" to p.num("cone_deg", 30.0))
            node("id" to id)
        },
        "remove_light" to { s, p, _ -> require(s.child("lights").remove(p.str("id")) != null) { "No such light" }; null },
        "set_fog" to { s, p, _ ->
            val f = s.child("fog")
            if (p["enabled"] != null) f["enabled"] = p.bool("enabled", true)
            for (k in listOf("density", "start", "height_falloff")) if (p[k] != null) f[k] = p.num(k, 0.0).also { require(it >= 0) { "'$k' must be >= 0" } }
            if (p["color"] != null) f["color"] = p.vec("color", Vec3()).toList()
            null
        },
        "set_environment" to { s, p, _ ->
            val name = p.str("name")
            require(name in Scenes.ENVIRONMENTS) { "Environments: ${Scenes.ENVIRONMENTS}" }
            s["environment"] = name; null
        },
        "set_wind_physics" to { s, p, _ ->
            val w = s.child("wind")
            if (p["direction"] != null) w["direction"] = p.vec("direction", Vec3()).toList()
            fun range(k: String, lo: Double, hi: Double) {
                if (p[k] == null) return
                val v = p.num(k, 0.0); require(v in lo..hi) { "'$k' must be $lo..$hi" }; w[k] = v
            }
            range("strength", 0.0, 50.0); range("gust", 0.0, 2.0); range("stiffness", 0.05, 1.0); range("gravity", 0.0, 30.0)
            null
        },
        "pin_cloth_vertices" to { s, p, _ ->
            val c = obj(s, p)["cloth"] as? Map<*, *> ?: throw IllegalArgumentException("Object is not cloth")
            @Suppress("UNCHECKED_CAST")
            val cloth = c as Node
            val cols = cloth.int("cols", 16); val rows = cloth.int("rows", 16)
            val list = p["indices"] as? List<*>
            val pins = if (list != null) list.map {
                val i = (it as? Number)?.toInt() ?: throw IllegalArgumentException("indices must be numbers")
                require(i in 0 until cols * rows) { "Index $i outside 0..${cols * rows - 1}" }; i
            } else when (p["preset"]) {
                "top_row" -> (0 until cols).toList()
                "top_corners" -> listOf(0, cols - 1)
                "left_edge" -> (0 until rows).map { it * cols }
                "none" -> emptyList()
                else -> throw IllegalArgumentException("Give 'indices' or preset top_row|top_corners|left_edge|none")
            }
            cloth["pins"] = pins.distinct().map { it.toDouble() }
            null
        },
        "set_timeline" to { s, p, _ ->
            val t = s.child("timeline")
            if (p["fps"] != null) t["fps"] = p.int("fps", 24).also { require(it == 24 || it == 30) { "fps must be 24 or 30" } }.toDouble()
            if (p["duration_frames"] != null) t["duration_frames"] = p.int("duration_frames", 72).also { require(it in 1..3600) { "1..3600 frames" } }.toDouble()
            val max = t.int("duration_frames", 72) - 1
            t["current_frame"] = p.int("current_frame", t.int("current_frame", 0)).coerceIn(0, max).toDouble()
            null
        },
    )
}
