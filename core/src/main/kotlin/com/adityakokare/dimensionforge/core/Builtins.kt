package com.adityakokare.dimensionforge.core

/** Procedural starter assets. All are original geometry generated at runtime. */
object Builtins {
    val PROPS = listOf("rig", "box", "sphere", "rock", "pillar", "lantern", "cloth")

    fun glb(name: String): ByteArray = when (name) {
        "rig" -> rig()
        "box" -> single("box", GlbMaterial("wood", listOf(0.23, 0.12, 0.05), 0.75)) { box(Vec3(0.0, 0.25, 0.0), Vec3(0.5, 0.5, 0.5)) }
        "sphere" -> single("sphere", GlbMaterial("red", listOf(0.6, 0.03, 0.03), 0.35)) { sphere(Vec3(0.0, 0.25, 0.0), Vec3(0.25, 0.25, 0.25)) }
        "rock" -> single("rock", GlbMaterial("rock", listOf(0.12, 0.12, 0.13), 0.95)) { sphere(Vec3(0.0, 0.12, 0.0), Vec3(0.24, 0.16, 0.2), seg = 7, rings = 5) }
        "pillar" -> single("pillar", GlbMaterial("stone", listOf(0.22, 0.21, 0.2), 0.9)) {
            box(Vec3(0.0, 1.2, 0.0), Vec3(0.3, 2.4, 0.3)); box(Vec3(0.0, 2.48, 0.0), Vec3(0.44, 0.16, 0.44))
        }
        "lantern" -> single("lantern", GlbMaterial("glow", listOf(1.0, 0.55, 0.2), 0.5, 0.0, listOf(1.0, 0.5, 0.15))) {
            sphere(Vec3(0.0, 0.2, 0.0), Vec3(0.1, 0.14, 0.1))
        }
        "env:night_bungalow" -> bungalow()
        else -> throw IllegalArgumentException("Unknown builtin '$name'")
    }

    private fun single(name: String, m: GlbMaterial, build: Mesh.() -> Unit): ByteArray =
        GlbWriter().apply { mesh(name, Mesh().apply(build), material(m)) }.toBytes()

    val JOINTS = listOf(
        Joint("hips", -1, Vec3(0.0, 0.95, 0.0)), Joint("spine", 0, Vec3(0.0, 1.2, 0.0)),
        Joint("neck", 1, Vec3(0.0, 1.5, 0.0)), Joint("head", 2, Vec3(0.0, 1.6, 0.0)),
        Joint("upperarm_L", 1, Vec3(0.23, 1.42, 0.0)), Joint("forearm_L", 4, Vec3(0.51, 1.42, 0.0)), Joint("hand_L", 5, Vec3(0.77, 1.42, 0.0)),
        Joint("upperarm_R", 1, Vec3(-0.23, 1.42, 0.0)), Joint("forearm_R", 7, Vec3(-0.51, 1.42, 0.0)), Joint("hand_R", 8, Vec3(-0.77, 1.42, 0.0)),
        Joint("thigh_L", 0, Vec3(0.11, 0.92, 0.0)), Joint("shin_L", 10, Vec3(0.11, 0.5, 0.0)), Joint("foot_L", 11, Vec3(0.11, 0.08, 0.0)),
        Joint("thigh_R", 0, Vec3(-0.11, 0.92, 0.0)), Joint("shin_R", 13, Vec3(-0.11, 0.5, 0.0)), Joint("foot_R", 14, Vec3(-0.11, 0.08, 0.0)),
    )

    /** A blocky mannequin with a 16-bone skin and six face morph targets. */
    private fun rig(): ByteArray {
        val w = GlbWriter()
        val skin = w.skin(JOINTS)
        fun j(n: String) = JOINTS.indexOfFirst { it.name == n }
        fun p(n: String) = JOINTS[j(n)].world

        val body = Mesh()
        body.box(Vec3(0.0, 1.0, 0.0), Vec3(0.32, 0.2, 0.2), j("hips"))
        body.box(Vec3(0.0, 1.3, 0.0), Vec3(0.4, 0.4, 0.22), j("spine"))
        for (side in listOf("L", "R")) {
            fun limb(a: String, b: String, t: Double) {
                val s = p(a); val e = p(b); val d = e - s
                val size = Vec3(maxOf(Math.abs(d.x) * 0.96, t), maxOf(Math.abs(d.y) * 0.96, t), t)
                body.box(s.lerp(e, 0.5), size, j(a))
            }
            limb("upperarm_$side", "forearm_$side", 0.11); limb("forearm_$side", "hand_$side", 0.09)
            limb("thigh_$side", "shin_$side", 0.15); limb("shin_$side", "foot_$side", 0.12)
            val h = p("hand_$side")
            body.box(h + Vec3(if (side == "L") 0.07 else -0.07, 0.0, 0.0), Vec3(0.14, 0.05, 0.1), j("hand_$side"))
            body.box(p("foot_$side") + Vec3(0.0, -0.04, 0.06), Vec3(0.13, 0.08, 0.26), j("foot_$side"))
        }
        w.mesh("body", body, w.material(GlbMaterial("cloth", listOf(0.08, 0.08, 0.1), 0.85)), skin)

        val head = Mesh()
        val hj = j("head")
        head.sphere(Vec3(0.0, 1.69, 0.0), Vec3(0.13, 0.16, 0.13), hj, 32, 24)
        head.box(Vec3(0.0, 1.53, 0.0), Vec3(0.08, 0.1, 0.08), j("neck"))
        w.mesh("skin_head", head, w.material(GlbMaterial("skin", listOf(0.56, 0.3, 0.2), 0.55)), skin)

        // Eyes, brows and lips are one mesh so a single node carries every face morph.
        val face = Mesh()
        val parts = ArrayList<String>()
        fun part(tag: String, c: Vec3, s: Vec3) { face.box(c, s, hj); while (parts.size < face.pos.size) parts += tag }
        part("eye", Vec3(0.045, 1.72, 0.128), Vec3(0.03, 0.018, 0.01))
        part("eye", Vec3(-0.045, 1.72, 0.128), Vec3(0.03, 0.018, 0.01))
        part("brow", Vec3(0.045, 1.752, 0.128), Vec3(0.05, 0.01, 0.01))
        part("brow", Vec3(-0.045, 1.752, 0.128), Vec3(0.05, 0.01, 0.01))
        part("upper", Vec3(0.0, 1.641, 0.127), Vec3(0.07, 0.012, 0.012))
        part("lower", Vec3(0.0, 1.627, 0.127), Vec3(0.07, 0.012, 0.012))
        fun morph(f: (String, Vec3) -> Vec3) = face.pos.indices.map { f(parts[it], face.pos[it]) }
        val lip = { t: String -> t == "upper" || t == "lower" }
        val morphs = linkedMapOf(
            "jawOpen" to morph { t, _ -> if (t == "lower") Vec3(0.0, -0.035, 0.0) else Vec3() },
            "smile" to morph { t, v -> if (lip(t)) Vec3(0.0, Math.abs(v.x) * 0.45, 0.0) else Vec3() },
            "browDown" to morph { t, v -> if (t == "brow") Vec3(0.0, -0.028 + Math.abs(v.x) * 0.25, 0.0) else Vec3() },
            "browUp" to morph { t, _ -> if (t == "brow") Vec3(0.0, 0.02, 0.0) else Vec3() },
            "mouthWide" to morph { t, v -> if (lip(t)) Vec3(v.x * 0.4, 0.0, 0.0) else Vec3() },
            "mouthPucker" to morph { t, v -> if (lip(t)) Vec3(-v.x * 0.5, 0.0, 0.012) else Vec3() },
        )
        w.mesh("face", face, w.material(GlbMaterial("feature", listOf(0.02, 0.005, 0.005), 0.4)), skin, morphs)
        return w.toBytes()
    }

    private fun bungalow(): ByteArray {
        val w = GlbWriter()
        val ground = Mesh().apply { box(Vec3(0.0, -0.1, 0.0), Vec3(40.0, 0.2, 40.0)) }
        w.mesh("ground", ground, w.material(GlbMaterial("soil", listOf(0.035, 0.04, 0.03), 1.0)))
        // Stone courses with staggered joints on the front wall of the house.
        val tones = listOf(0.16, 0.20, 0.24)
        val stones = tones.map { Mesh() }
        for (row in 0 until 9) {
            var x = -3.6 - (row % 2) * 0.25
            var k = 0
            while (x < 3.6) {
                val width = 0.55 + 0.12 * noise(row, k * 1.7)
                val left = maxOf(x, -3.6); val right = minOf(x + width, 3.6)
                val mid = (left + right) / 2; val y = 0.17 + row * 0.33
                val doorway = Math.abs(mid) < 0.75 && y < 2.3
                val window = Math.abs(Math.abs(mid) - 2.2) < 0.6 && y > 1.0 && y < 2.3
                if (!doorway && !window && right - left > 0.1)
                    stones[(row + k) % 3].box(Vec3(mid, y, -2.0 + 0.02 * noise(row + 7, k * 2.3)), Vec3(right - left - 0.025, 0.305, 0.3))
                x += width; k++
            }
        }
        stones.forEachIndexed { i, m ->
            w.mesh("stone_$i", m, w.material(GlbMaterial("stone_$i", listOf(tones[i], tones[i] * 0.96, tones[i] * 0.9), 0.92)))
        }
        val roof = Mesh().apply {
            quad(Vec3(-4.0, 3.0, -1.55), Vec3(4.0, 3.0, -1.55), Vec3(4.0, 4.2, -3.2), Vec3(-4.0, 4.2, -3.2))
            box(Vec3(0.0, 1.45, -2.2), Vec3(7.2, 2.9, 0.1))
        }
        w.mesh("roof", roof, w.material(GlbMaterial("tile", listOf(0.07, 0.025, 0.02), 0.8)))
        val door = Mesh().apply { box(Vec3(0.0, 1.14, -2.05), Vec3(1.3, 2.28, 0.08)) }
        w.mesh("door", door, w.material(GlbMaterial("door", listOf(0.09, 0.045, 0.02), 0.7)))
        val panes = Mesh().apply { for (x in listOf(-2.2, 2.2)) box(Vec3(x, 1.65, -2.08), Vec3(1.15, 1.25, 0.04)) }
        w.mesh("windows", panes, w.material(GlbMaterial("window", listOf(0.3, 0.15, 0.05), 0.4, 0.0, listOf(0.9, 0.45, 0.12))))
        return w.toBytes()
    }
}
