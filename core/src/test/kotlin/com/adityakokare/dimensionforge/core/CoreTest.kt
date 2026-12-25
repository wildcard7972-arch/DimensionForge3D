package com.adityakokare.dimensionforge.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CoreTest {
    private fun session() = Session(Files.createTempDirectory("df").toFile(), null)
    private fun Session.ok(c: String, vararg p: Pair<String, Any?>): Map<String, Any?> {
        val r = execute(c, mapOf(*p)); assertEquals("$c: ${r["error"]}", true, r["ok"]); return r
    }
    private fun sceneFile() = listOf("scenes", "../scenes").map { File(it, "EP01_S01_test.json") }.first { it.isFile }

    @Suppress("UNCHECKED_CAST")
    private fun Session.playTestScene() {
        for (c in Json.obj(sceneFile().readText())["commands"] as List<Map<String, Any?>>) {
            val r = execute(c["command"] as String, c["params"] as? Map<String, Any?> ?: emptyMap())
            assertEquals("${c["command"]}: ${r["error"]}", true, r["ok"])
        }
    }

    @Test fun jsonRoundTrip() {
        val text = """{"a":[1,2.5,true,null],"b":{"c":"x\n\"y\""}}"""
        assertEquals(text, Json.write(Json.parse(text)))
        assertThrows(IllegalArgumentException::class.java) { Json.parse("[".repeat(500)) }
    }

    @Test fun builtinsAreReadableGlb() {
        for (n in Builtins.PROPS.filter { it != "cloth" } + "env:night_bungalow") assertTrue(n, GlbInspector.inspect(Builtins.glb(n)).hasUv)
        val rig = GlbInspector.inspect(Builtins.glb("rig"))
        assertEquals(16, rig.joints.size)
        assertEquals(6, rig.morphTargets.getValue("face").size)
    }

    @Test fun ikReachesTargets() {
        val rig = GlbInspector.inspect(Builtins.glb("rig"))
        for ((end, target) in listOf("hand_R" to Vec3(-0.3, 1.45, 0.3), "hand_L" to Vec3(0.35, 1.0, 0.15), "foot_L" to Vec3(0.2, 0.3, 0.25))) {
            val rot = HashMap<String, Quat>()
            Ik.solve(rig, rot, end, target, Vec3(0.0, 0.0, -1.0))
            assertTrue("$end missed by ${(Ik.position(rig, rot, end) - target).length()}", (Ik.position(rig, rot, end) - target).length() < 0.005)
        }
    }

    @Test fun clothIsDeterministicAndPinned() {
        val spec = ClothSpec(8, 8, 1.0, 1.0, Vec3(0.0, 2.0, 0.0), (0 until 8).toList())
        val wind = Wind(Vec3(0.0, 0.0, 1.0), 4.0, 0.5, 0.9, 9.81)
        val a = ClothSim(spec, wind)
        val first = a.at(1.0)
        a.at(2.0)
        assertEquals(first, a.at(1.0))
        assertEquals(first, ClothSim(spec, wind).at(1.0))
        assertEquals(2.0, first[0].y, 1e-9)
        assertTrue(first.last().z > 0.05)
        assertTrue(first.all { it.y.isFinite() && it.y > 0 })
    }

    @Test fun testSceneUndoSaveLoad() {
        val s = session()
        s.playTestScene()
        val before = Json.write(s.snapshot())
        val state = s.newEvaluator().evaluate(s.snapshot(), 24)
        assertEquals(28, state.objects.size)
        val hero = state.objects.first { it.id == "hero" }
        assertEquals(0.4 * 0 + 0.8, hero.morphs.getValue("browUp"), 1e-9)
        assertTrue("upperarm_R" in hero.bones)
        s.ok("delete_object", "id" to "hero"); s.ok("undo")
        assertEquals(before, Json.write(s.snapshot()))
        s.ok("save_scene", "name" to "t"); s.ok("new_scene"); s.ok("load_scene", "name" to "t")
        assertEquals(before, Json.write(s.snapshot()))
    }

    @Test fun badInputIsRejectedWithoutChangingTheScene() {
        val s = session()
        val before = Json.write(s.snapshot())
        for ((c, p) in listOf(
            "nope" to emptyMap<String, Any?>(), "spawn_asset" to mapOf("asset" to "file:../../etc/passwd"),
            "save_scene" to mapOf("name" to "../x"), "set_camera" to mapOf("lens_mm" to 2.0),
            "scatter_instances" to mapOf("asset" to "builtin:rock", "count" to 100000.0),
            "set_timeline" to mapOf("fps" to 25.0), "capture_preview" to emptyMap<String, Any?>(),
        )) assertEquals(c, false, s.execute(c, p)["ok"])
        assertEquals(before, Json.write(s.snapshot()))
    }
}
