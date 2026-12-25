package com.adityakokare.dimensionforge.core

/**
 * The scene is a plain JSON-compatible tree. It is never mutated in place: every command
 * works on a deep copy, which makes undo/redo and persistence the same thing.
 */
typealias Node = MutableMap<String, Any?>

@Suppress("UNCHECKED_CAST")
fun deepCopy(v: Any?): Any? = when (v) {
    is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> v.forEach { (k, x) -> m[k as String] = deepCopy(x) } }
    is List<*> -> v.mapTo(ArrayList<Any?>()) { deepCopy(it) }
    else -> v
}

@Suppress("UNCHECKED_CAST")
fun Node.copyTree(): Node = deepCopy(this) as Node

@Suppress("UNCHECKED_CAST")
fun Node.child(key: String): Node = getOrPut(key) { LinkedHashMap<String, Any?>() } as Node

fun node(vararg pairs: Pair<String, Any?>): Node = linkedMapOf(*pairs)

fun Map<String, Any?>.num(key: String, def: Double): Double {
    val v = this[key] ?: return def
    return (v as? Number)?.toDouble()?.takeIf { it.isFinite() }
        ?: throw IllegalArgumentException("'$key' must be a finite number")
}
fun Map<String, Any?>.int(key: String, def: Int): Int = num(key, def.toDouble()).toInt()
fun Map<String, Any?>.bool(key: String, def: Boolean): Boolean {
    val v = this[key] ?: return def
    return v as? Boolean ?: throw IllegalArgumentException("'$key' must be true or false")
}
fun Map<String, Any?>.str(key: String): String =
    this[key] as? String ?: throw IllegalArgumentException("'$key' (string) is required")
fun Map<String, Any?>.vec(key: String, def: Vec3): Vec3 {
    val v = this[key] ?: return def
    val l = v as? List<*>
    require(l != null && l.size == 3 && l.all { it is Number && it.toDouble().isFinite() }) { "'$key' must be [x,y,z]" }
    return Vec3((l[0] as Number).toDouble(), (l[1] as Number).toDouble(), (l[2] as Number).toDouble())
}

object Scenes {
    const val FORMAT = "dfscene/1"
    val ENVIRONMENTS = listOf("night_bungalow", "empty")

    fun empty(): Node = node(
        "format" to FORMAT,
        "environment" to "night_bungalow",
        "timeline" to node("fps" to 24.0, "duration_frames" to 72.0, "current_frame" to 0.0),
        "camera" to node(
            "position" to listOf(0.0, 1.6, 5.0), "target" to listOf(0.0, 1.2, 0.0),
            "lens_mm" to 35.0, "aperture" to 2.8, "dof" to false, "focus_distance" to 5.0,
        ),
        "camera_keys" to ArrayList<Any?>(),
        "shake" to node("amplitude" to 0.0, "frequency" to 8.0, "seed" to 1.0),
        "fog" to node("enabled" to true, "density" to 0.04, "color" to listOf(0.05, 0.07, 0.12), "start" to 3.0, "height_falloff" to 0.3),
        "wind" to node("direction" to listOf(1.0, 0.0, 0.3), "strength" to 2.0, "gust" to 0.4, "stiffness" to 0.9, "gravity" to 9.81),
        "lights" to node(
            "moon" to node("type" to "directional", "direction" to listOf(0.4, -0.8, -0.45), "color" to listOf(0.55, 0.65, 1.0), "intensity" to 1500.0),
            "porch" to node("type" to "point", "position" to listOf(-1.4, 2.1, -1.3), "color" to listOf(1.0, 0.55, 0.22), "intensity" to 30000.0, "falloff" to 7.0),
        ),
        "objects" to node(),
    )
}
