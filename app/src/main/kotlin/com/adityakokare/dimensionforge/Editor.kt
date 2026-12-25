@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.adityakokare.dimensionforge

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adityakokare.dimensionforge.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Red = Color(0xFFFF2D2D)

@Composable
fun ForgeTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Red, onPrimary = Color.Black, secondary = Red, onSecondary = Color.Black,
        secondaryContainer = Color(0xFF4A0B0B), onSecondaryContainer = Color.White,
        background = Color.Black, onBackground = Color.White, surface = Color.Black, onSurface = Color.White,
        surfaceVariant = Color(0xFF1A1A1A), onSurfaceVariant = Color(0xFFE0E0E0), outline = Color(0xFF8A1F1F),
    ),
    content = content,
)

@Composable
fun Editor(app: ForgeApp, onImport: () -> Unit) {
    val session = app.session
    val scope = rememberCoroutineScope()
    var revision by remember { mutableLongStateOf(session.revision) }
    var message by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    var frame by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var tab by remember { mutableIntStateOf(0) }

    // The bridge edits the same session, so poll its revision counter.
    LaunchedEffect(Unit) {
        while (true) {
            revision = session.revision
            delay(200)
        }
    }

    val scene = remember(revision) { session.snapshot() }
    val timeline = scene.child("timeline")
    val duration = timeline.int("duration_frames", 72)
    val fps = timeline.int("fps", 24)
    LaunchedEffect(duration) { frame = frame.coerceIn(0, duration - 1) }
    LaunchedEffect(timeline.int("current_frame", 0)) { frame = timeline.int("current_frame", 0) }

    LaunchedEffect(revision, frame, playing) {
        try {
            picture = withContext(Dispatchers.Default) { app.host.renderBitmap(scene, frame, 960, 540) }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            message = e.message ?: e.toString()
            playing = false
        }
        // Preview playback runs as fast as this device can render, up to the timeline rate.
        if (playing) {
            delay(1000L / fps)
            frame = (frame + 1) % duration
        }
    }

    fun run(command: String, params: Map<String, Any?> = emptyMap()) {
        scope.launch {
            val reply = withContext(Dispatchers.Default) { session.execute(command, params) }
            message = if (reply["ok"] == true) "$command done" else "${reply["error"]}"
            revision = session.revision
        }
    }

    @Suppress("UNCHECKED_CAST")
    val objects = scene.child("objects") as Map<String, Map<String, Any?>>
    val current = selected?.takeIf { it in objects }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("DIMENSIONFORGE 3D", color = Red, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                TextButton({ run("undo") }) { Text("Undo") }
                TextButton({ run("redo") }) { Text("Redo") }
            }
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF080808)), Alignment.Center) {
                val p = picture
                if (p == null) Text("Preparing renderer…")
                else Image(p.asImageBitmap(), "Viewport", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ playing = !playing }) { Text(if (playing) "Pause" else "Play") }
                Slider(frame.toFloat(), { playing = false; frame = it.toInt() }, Modifier.weight(1f),
                    valueRange = 0f..maxOf(duration - 1, 1).toFloat())
                Text(" $frame/${duration - 1} @$fps")
            }
            if (message.isNotEmpty()) Text(message, Modifier.padding(horizontal = 12.dp), color = Red, maxLines = 8)
            ScrollableTabRow(tab, edgePadding = 0.dp) {
                listOf("Scene", "Character", "Camera", "Light/FX", "Bridge").forEachIndexed { i, title ->
                    Tab(tab == i, { tab = i }, text = { Text(title) })
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(8.dp)) {
                when (tab) {
                    0 -> {
                        Buttons(Builtins.PROPS.map { it to { run("spawn_asset", mapOf("asset" to "builtin:$it")) } })
                        Buttons(session.importedFiles().filter { it.endsWith(".glb", true) || it.endsWith(".gltf", true) }
                            .map { it to { run("spawn_asset", mapOf("asset" to "file:$it")) } })
                        Buttons(listOf(
                            "Import GLB/texture" to onImport,
                            "Scatter rocks" to { run("scatter_instances", mapOf("asset" to "builtin:rock", "count" to 20, "seed" to scene.child("objects").size)) },
                            "New scene" to { run("new_scene") },
                        ))
                        objects.keys.forEach { id ->
                            Text(if (id == current) "▶ $id" else id,
                                Modifier.fillMaxWidth().clickable { selected = id }.padding(vertical = 6.dp),
                                color = if (id == current) Red else Color.White)
                        }
                        if (current != null) {
                            val p = objects.getValue(current).vec("position", Vec3())
                            fun move(d: Vec3) = run("transform_object", mapOf("id" to current, "position" to (p + d).toList()))
                            Buttons(listOf(
                                "X−" to { move(Vec3(-0.25, 0.0, 0.0)) }, "X+" to { move(Vec3(0.25, 0.0, 0.0)) },
                                "Y−" to { move(Vec3(0.0, -0.25, 0.0)) }, "Y+" to { move(Vec3(0.0, 0.25, 0.0)) },
                                "Z−" to { move(Vec3(0.0, 0.0, -0.25)) }, "Z+" to { move(Vec3(0.0, 0.0, 0.25)) },
                                "Delete" to { run("delete_object", mapOf("id" to current)) },
                            ))
                        }
                    }
                    1 -> if (current == null) Text("Select a character in the Scene tab.") else {
                        Text("Expression: $current")
                        Buttons(Commands.EXPRESSIONS.keys.map { it to { run("set_expression", mapOf("id" to current, "preset" to it)) } })
                        Text("Skin shader")
                        Commit("Subsurface", 0.5f, 0f..1f) { run("set_skin_shader", mapOf("id" to current, "sss" to it)) }
                        Commit("Cel-toon", 0.35f, 0f..1f) { run("set_skin_shader", mapOf("id" to current, "toon" to it)) }
                        Buttons(listOf("Raise right hand" to {
                            run("set_ik_target", mapOf("id" to current, "bone" to "hand_R", "target" to listOf(-0.35, 1.8, 0.25)))
                        }))
                    }
                    2 -> {
                        val camera = scene.child("camera")
                        Commit("Lens mm", camera.num("lens_mm", 35.0).toFloat(), 12f..135f) { run("set_camera", mapOf("lens_mm" to it)) }
                        Commit("Aperture f/", camera.num("aperture", 2.8).toFloat(), 1.2f..16f) { run("set_camera", mapOf("aperture" to it)) }
                        Commit("Focus m", camera.num("focus_distance", 5.0).toFloat(), 0.3f..20f) { run("set_camera", mapOf("focus_distance" to it)) }
                        Buttons(listOf(
                            "DoF on/off" to { run("set_camera", mapOf("dof" to !camera.bool("dof", false))) },
                            "Shake on" to { run("set_camera_shake", mapOf("amplitude" to 0.02)) },
                            "Shake off" to { run("set_camera_shake", mapOf("amplitude" to 0.0)) },
                        ))
                        Text("Changing lens or focus here replaces camera keyframes. Undo brings them back.")
                    }
                    3 -> {
                        Commit("Fog density", scene.child("fog").num("density", 0.04).toFloat(), 0f..0.5f) { run("set_fog", mapOf("density" to it)) }
                        Commit("Wind", scene.child("wind").num("strength", 2.0).toFloat(), 0f..20f) { run("set_wind_physics", mapOf("strength" to it)) }
                        Buttons(listOf(
                            "Fog on/off" to { run("set_fog", mapOf("enabled" to !scene.child("fog").bool("enabled", true))) },
                            "Add red light" to { run("add_light", mapOf("color" to listOf(1.0, 0.05, 0.05), "position" to listOf(1.5, 1.5, 0.5))) },
                            "Bungalow" to { run("set_environment", mapOf("name" to "night_bungalow")) },
                            "Empty set" to { run("set_environment", mapOf("name" to "empty")) },
                        ))
                    }
                    else -> {
                        Text(app.bridgeStatus)
                        Text("Token (keep private):")
                        SelectionContainer { Text(app.token, color = Red) }
                        Buttons(listOf(
                            "Save scene" to { run("save_scene", mapOf("name" to "autosave")) },
                            "Load scene" to { run("load_scene", mapOf("name" to "autosave")) },
                            "Export PNG sequence" to { run("render_sequence") },
                            "24 fps" to { run("set_timeline", mapOf("fps" to 24)) },
                            "30 fps" to { run("set_timeline", mapOf("fps" to 30)) },
                        ))
                        Text("Exports go to Pictures/DimensionForge/.")
                    }
                }
            }
        }
    }
}

@Composable
private fun Buttons(items: List<Pair<String, () -> Unit>>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (label, action) -> OutlinedButton(action) { Text(label) } }
    }
}

/** Slider that sends one command on release, so one drag is one undo step. */
@Composable
private fun Commit(label: String, value: Float, range: ClosedFloatingPointRange<Float>, send: (Double) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Text("$label: ${"%.2f".format(v)}")
    Slider(v, { v = it }, valueRange = range, onValueChangeFinished = { send(v.toDouble()) })
}
