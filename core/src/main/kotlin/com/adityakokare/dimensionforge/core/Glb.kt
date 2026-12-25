package com.adityakokare.dimensionforge.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BaseMaterial(val color: Vec3, val roughness: Double, val metallic: Double)

class GlbJoint(val name: String, val parent: String?, val translation: Vec3)

/** Skeleton, morph targets and UV presence, read straight from the glTF JSON chunk. */
class ModelInfo(
    val joints: Map<String, GlbJoint>,
    val morphTargets: Map<String, List<String>>,
    val hasUv: Boolean,
    /** Node name to the original factors of each of its primitives. */
    val materials: Map<String, List<BaseMaterial>>,
) {
    fun toMap(): Map<String, Any?> = node("bones" to joints.keys.toList(), "morph_targets" to morphTargets.values.flatten().distinct())
}

object GlbInspector {
    private fun jsonOf(bytes: ByteArray): Map<String, Any?> {
        require(bytes.size > 20) { "File is too small to be a .glb or .gltf" }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != 0x46546C67) return Json.obj(String(bytes, Charsets.UTF_8))
        val len = b.getInt(12)
        require(len >= 0 && len <= bytes.size - 20) { "Corrupt GLB header" }
        return Json.obj(String(bytes, 20, len, Charsets.UTF_8))
    }

    fun inspect(bytes: ByteArray): ModelInfo {
        val g = jsonOf(bytes)
        fun list(k: String) = (g[k] as? List<*>).orEmpty().map { it as Map<*, *> }
        val nodes = list("nodes")
        val meshes = list("meshes")
        fun name(i: Int) = nodes[i]["name"] as? String ?: "node_$i"
        val parent = HashMap<Int, Int>()
        nodes.forEachIndexed { i, n -> (n["children"] as? List<*>)?.forEach { parent[(it as Number).toInt()] = i } }
        val jointIds = list("skins").flatMap { s -> (s["joints"] as List<*>).map { (it as Number).toInt() } }.toSet()
        val joints = LinkedHashMap<String, GlbJoint>()
        for (i in jointIds.sorted()) {
            val t = (nodes[i]["translation"] as? List<*>)?.map { (it as Number).toDouble() } ?: listOf(0.0, 0.0, 0.0)
            val p = parent[i]?.takeIf { it in jointIds }?.let(::name)
            joints[name(i)] = GlbJoint(name(i), p, Vec3(t[0], t[1], t[2]))
        }
        val morphs = LinkedHashMap<String, List<String>>()
        nodes.forEachIndexed { i, n ->
            val m = (n["mesh"] as? Number)?.toInt() ?: return@forEachIndexed
            val names = (meshes[m]["extras"] as? Map<*, *>)?.get("targetNames") as? List<*>
            if (names != null) morphs[name(i)] = names.map { it.toString() }
        }
        val hasUv = meshes.all { m ->
            (m["primitives"] as List<*>).all { ((it as Map<*, *>)["attributes"] as Map<*, *>).containsKey("TEXCOORD_0") }
        }
        val mats = list("materials")
        val base = LinkedHashMap<String, List<BaseMaterial>>()
        nodes.forEachIndexed { i, n ->
            val m = (n["mesh"] as? Number)?.toInt() ?: return@forEachIndexed
            base[name(i)] = (meshes[m]["primitives"] as List<*>).map { prim ->
                val index = ((prim as Map<*, *>)["material"] as? Number)?.toInt()
                val pbr = index?.let { mats[it]["pbrMetallicRoughness"] as? Map<*, *> }
                val c = (pbr?.get("baseColorFactor") as? List<*>)?.map { (it as Number).toDouble() } ?: listOf(1.0, 1.0, 1.0)
                BaseMaterial(Vec3(c[0], c[1], c[2]),
                    (pbr?.get("roughnessFactor") as? Number)?.toDouble() ?: 1.0,
                    (pbr?.get("metallicFactor") as? Number)?.toDouble() ?: 1.0)
            }
        }
        return ModelInfo(joints, morphs, hasUv, base)
    }
}

/** Triangle soup being assembled for one primitive. */
class Mesh {
    val pos = ArrayList<Vec3>()
    val nrm = ArrayList<Vec3>()
    val uv = ArrayList<Pair<Double, Double>>()
    val joint = ArrayList<Int>()
    val idx = ArrayList<Int>()

    fun vertex(p: Vec3, n: Vec3, u: Double, v: Double, j: Int = 0): Int {
        pos += p; nrm += n; uv += u to v; joint += j
        return pos.size - 1
    }

    /** Quad with corners counter-clockwise as seen from the normal side. */
    fun quad(a: Vec3, b: Vec3, c: Vec3, d: Vec3, j: Int = 0) {
        val n = (b - a).cross(c - a).normalized()
        val i = vertex(a, n, 0.0, 1.0, j); vertex(b, n, 1.0, 1.0, j); vertex(c, n, 1.0, 0.0, j); vertex(d, n, 0.0, 0.0, j)
        idx += listOf(i, i + 1, i + 2, i, i + 2, i + 3)
    }

    fun box(center: Vec3, size: Vec3, j: Int = 0) {
        val h = size * 0.5
        fun c(x: Int, y: Int, z: Int) = center + Vec3(x * h.x, y * h.y, z * h.z)
        quad(c(-1, -1, 1), c(1, -1, 1), c(1, 1, 1), c(-1, 1, 1), j)
        quad(c(1, -1, -1), c(-1, -1, -1), c(-1, 1, -1), c(1, 1, -1), j)
        quad(c(1, -1, 1), c(1, -1, -1), c(1, 1, -1), c(1, 1, 1), j)
        quad(c(-1, -1, -1), c(-1, -1, 1), c(-1, 1, 1), c(-1, 1, -1), j)
        quad(c(-1, 1, 1), c(1, 1, 1), c(1, 1, -1), c(-1, 1, -1), j)
        quad(c(-1, -1, -1), c(1, -1, -1), c(1, -1, 1), c(-1, -1, 1), j)
    }

    fun sphere(center: Vec3, r: Vec3, j: Int = 0, seg: Int = 20, rings: Int = 14) {
        val base = pos.size
        for (y in 0..rings) {
            val phi = Math.PI * y / rings
            for (x in 0..seg) {
                val th = 2 * Math.PI * x / seg
                val d = Vec3(Math.sin(phi) * Math.sin(th), Math.cos(phi), Math.sin(phi) * Math.cos(th))
                vertex(center + Vec3(d.x * r.x, d.y * r.y, d.z * r.z), Vec3(d.x / r.x, d.y / r.y, d.z / r.z).normalized(),
                    x.toDouble() / seg, y.toDouble() / rings, j)
            }
        }
        for (y in 0 until rings) for (x in 0 until seg) {
            val a = base + y * (seg + 1) + x
            val b = a + seg + 1
            idx += listOf(a, b, a + 1, a + 1, b, b + 1)
        }
    }
}

class GlbMaterial(val name: String, val color: List<Double>, val rough: Double = 0.8, val metal: Double = 0.0, val emissive: List<Double>? = null)

class Joint(val name: String, val parent: Int, val world: Vec3)

/** Writes a small self-contained GLB so the app needs no bundled third-party assets. */
class GlbWriter {
    private val bin = ByteArrayOutputStream()
    private val views = ArrayList<Any?>()
    private val accessors = ArrayList<Any?>()
    private val materials = ArrayList<Any?>()
    private val meshes = ArrayList<Any?>()
    private val nodes = ArrayList<Node>()
    private val roots = ArrayList<Int>()
    private val skins = ArrayList<Any?>()

    private fun view(data: ByteArray): Int {
        while (bin.size() % 4 != 0) bin.write(0)
        views += node("buffer" to 0, "byteOffset" to bin.size(), "byteLength" to data.size)
        bin.write(data)
        return views.size - 1
    }

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun floats(values: List<FloatArray>, type: String, bounds: Boolean = false): Int {
        val n = values.first().size
        val b = le(values.size * n * 4)
        values.forEach { v -> v.forEach { b.putFloat(it) } }
        val a = node("bufferView" to view(b.array()), "componentType" to 5126, "count" to values.size, "type" to type)
        if (bounds) {
            a["min"] = (0 until n).map { k -> values.minOf { it[k] }.toDouble() }
            a["max"] = (0 until n).map { k -> values.maxOf { it[k] }.toDouble() }
        }
        accessors += a
        return accessors.size - 1
    }

    private fun v3(v: Vec3) = floatArrayOf(v.x.toFloat(), v.y.toFloat(), v.z.toFloat())

    fun material(m: GlbMaterial): Int {
        val d = node("name" to m.name, "pbrMetallicRoughness" to node(
            "baseColorFactor" to m.color + 1.0, "roughnessFactor" to m.rough, "metallicFactor" to m.metal))
        if (m.emissive != null) d["emissiveFactor"] = m.emissive
        materials += d
        return materials.size - 1
    }

    fun skin(joints: List<Joint>): Int {
        val first = nodes.size
        joints.forEach { j ->
            val local = if (j.parent < 0) j.world else j.world - joints[j.parent].world
            nodes += node("name" to j.name, "translation" to local.toList())
        }
        joints.forEachIndexed { i, j ->
            if (j.parent < 0) roots += first + i
            else {
                @Suppress("UNCHECKED_CAST")
                val kids = nodes[first + j.parent].getOrPut("children") { ArrayList<Int>() } as MutableList<Int>
                kids += first + i
            }
        }
        val inverseBind = joints.map { j ->
            floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, (-j.world.x).toFloat(), (-j.world.y).toFloat(), (-j.world.z).toFloat(), 1f)
        }
        skins += node("joints" to joints.indices.map { first + it }, "inverseBindMatrices" to floats(inverseBind, "MAT4"))
        return skins.size - 1
    }

    /** morphs: target name to per-vertex position deltas. */
    fun mesh(name: String, mesh: Mesh, material: Int, skin: Int? = null, morphs: Map<String, List<Vec3>> = emptyMap()) {
        val attributes = node(
            "POSITION" to floats(mesh.pos.map(::v3), "VEC3", true),
            "NORMAL" to floats(mesh.nrm.map(::v3), "VEC3"),
            "TEXCOORD_0" to floats(mesh.uv.map { floatArrayOf(it.first.toFloat(), it.second.toFloat()) }, "VEC2"),
        )
        if (skin != null) {
            val j = le(mesh.pos.size * 4)
            mesh.joint.forEach { j.put(it.toByte()).put(0).put(0).put(0) }
            accessors += node("bufferView" to view(j.array()), "componentType" to 5121, "count" to mesh.pos.size, "type" to "VEC4")
            attributes["JOINTS_0"] = accessors.size - 1
            attributes["WEIGHTS_0"] = floats(mesh.pos.map { floatArrayOf(1f, 0f, 0f, 0f) }, "VEC4")
        }
        val ib = le(mesh.idx.size * 4)
        mesh.idx.forEach { ib.putInt(it) }
        accessors += node("bufferView" to view(ib.array()), "componentType" to 5125, "count" to mesh.idx.size, "type" to "SCALAR")
        val prim = node("attributes" to attributes, "indices" to accessors.size - 1, "material" to material)
        val m = node("name" to name, "primitives" to listOf(prim))
        if (morphs.isNotEmpty()) {
            prim["targets"] = morphs.values.map { d -> node("POSITION" to floats(d.map(::v3), "VEC3", true)) }
            m["extras"] = node("targetNames" to morphs.keys.toList())
            m["weights"] = morphs.keys.map { 0.0 }
        }
        meshes += m
        val n = node("name" to name, "mesh" to meshes.size - 1)
        if (skin != null) n["skin"] = skin
        nodes += n
        roots += nodes.size - 1
    }

    fun toBytes(): ByteArray {
        while (bin.size() % 4 != 0) bin.write(0)
        val doc = node(
            "asset" to node("version" to "2.0", "generator" to "DimensionForge"),
            "scene" to 0, "scenes" to listOf(node("nodes" to roots)),
            "nodes" to nodes, "meshes" to meshes, "materials" to materials,
            "accessors" to accessors, "bufferViews" to views, "buffers" to listOf(node("byteLength" to bin.size())),
        )
        if (skins.isNotEmpty()) doc["skins"] = skins
        var json = Json.write(doc).toByteArray()
        json += ByteArray((4 - json.size % 4) % 4) { ' '.code.toByte() }
        val total = 12 + 8 + json.size + 8 + bin.size()
        return le(total).putInt(0x46546C67).putInt(2).putInt(total)
            .putInt(json.size).putInt(0x4E4F534A).put(json)
            .putInt(bin.size()).putInt(0x004E4942).put(bin.toByteArray()).array()
    }
}
