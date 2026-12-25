package com.adityakokare.dimensionforge

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.adityakokare.dimensionforge.core.Json
import com.adityakokare.dimensionforge.core.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class RenderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ForgeApp

    private fun Session.ok(command: String, params: Map<String, Any?> = emptyMap()) {
        val reply = execute(command, params)
        assertEquals("$command: ${reply["error"]}", true, reply["ok"])
    }

    /** Renders, checks the picture is not one flat colour, and logs a JPEG copy of it. */
    private fun shoot(name: String, frame: Int): Bitmap {
        val bitmap = app.host.renderBitmap(app.session.snapshot(), frame, 480, 270)
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
        Base64.encodeToString(jpeg, Base64.NO_WRAP).chunked(3000).forEach { Log.i("DFSHOT", "$name $it") }
        val levels = HashSet<Int>()
        var total = 0L
        for (y in 0 until bitmap.height step 3) for (x in 0 until bitmap.width step 3) {
            val c = bitmap.getPixel(x, y)
            val level = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
            levels += level
            total += level
        }
        val mean = total / ((bitmap.height / 3) * (bitmap.width / 3))
        Log.i("DFSHOT", "stats $name mean=$mean levels=${levels.size}")
        assertTrue("$name looks blank: mean=$mean levels=${levels.size}", levels.size > 8 && mean in 3..245)
        return bitmap
    }

    @Test
    fun picturesAreTheRightWayUp() {
        val session = app.session
        session.ok("new_scene")
        session.ok("set_environment", mapOf("name" to "empty"))
        session.ok("set_camera", mapOf("position" to listOf(0.0, 1.0, 4.0), "target" to listOf(0.0, 1.0, 0.0)))
        // A glowing lantern above the camera's aim point must appear in the top half.
        session.ok("spawn_asset", mapOf("asset" to "builtin:lantern", "position" to listOf(0.0, 1.5, 0.0)))
        val bitmap = app.host.renderBitmap(session.snapshot(), 0, 480, 270)
        fun brightPixels(rows: IntRange) = rows.sumOf { y ->
            (0 until bitmap.width).count { x -> Color.red(bitmap.getPixel(x, y)) > 150 }
        }
        val top = brightPixels(0 until 135)
        val bottom = brightPixels(135 until 270)
        assertTrue("Lantern should be in the top half: top=$top bottom=$bottom", top > 20 && top > bottom * 4)
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun rendersTheTestSceneAndSurvivesEdits() {
        val session = app.session
        session.ok("new_scene")
        shoot("empty_bungalow", 0)

        val text = instrumentation.context.assets.open("EP01_S01_test.json").bufferedReader().readText()
        for (step in Json.obj(text)["commands"] as List<Map<String, Any?>>) {
            session.ok(step["command"] as String, step["params"] as? Map<String, Any?> ?: emptyMap())
        }
        shoot("ep01_start", 0)
        shoot("ep01_end", 47)

        // The paths the test scene does not reach: every prop, material override, deletion, undo.
        for (prop in listOf("box", "sphere", "pillar")) session.ok("spawn_asset", mapOf("asset" to "builtin:$prop", "id" to prop))
        session.ok("set_material", mapOf("id" to "box", "base_color" to listOf(0.1, 0.5, 0.1)))
        session.ok("add_light", mapOf("id" to "spot", "type" to "spot"))
        shoot("edited", 10)
        session.ok("delete_object", mapOf("id" to "curtain"))
        session.ok("set_skin_shader", mapOf("id" to "hero", "enabled" to false))
        shoot("after_delete", 10)
        session.ok("undo")
        session.ok("undo")
        shoot("after_undo", 10)

        val png = app.host.renderPng(session.snapshot(), 0, 1920, 1080)
        assertTrue(app.host.writeFrame("ci_test", "frame_00000.png", png).contains("DimensionForge"))
    }
}
