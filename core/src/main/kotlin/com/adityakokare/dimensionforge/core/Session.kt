package com.adityakokare.dimensionforge.core

import java.io.File
import java.util.Base64

/** What only a GPU host can do. Android implements it with Filament. */
interface RenderHost {
    /** PNG bytes of [scene] at [frame]. Blocks until rendered. */
    fun renderPng(scene: Node, frame: Int, width: Int, height: Int): ByteArray
    /** Stores one exported frame and returns where it went. */
    fun writeFrame(job: String, fileName: String, png: ByteArray): String
}

class RenderJob(val id: String, val total: Int) {
    @Volatile var done = 0
    @Volatile var state = "running"
    @Volatile var error: String? = null
    @Volatile var location = ""
    fun toMap() = node("job" to id, "state" to state, "done" to done, "total" to total, "location" to location, "error" to error)
}

/** Owns the scene, history, files and every command. Thread safe. */
class Session(private val root: File, private val host: RenderHost?) {
    private val assetsDir = File(root, "assets").apply { mkdirs() }
    private val scenesDir = File(root, "scenes").apply { mkdirs() }
    private val lock = Any()
    private var scene: Node = Scenes.empty()
    private val undo = ArrayDeque<Node>()
    private val redo = ArrayDeque<Node>()
    private val infoCache = HashMap<String, ModelInfo?>()
    private val jobs = LinkedHashMap<String, RenderJob>()
    @Volatile var revision = 0L
        private set
    @Volatile var onChange: (() -> Unit)? = null

    fun snapshot(): Node = synchronized(lock) { scene.copyTree() }

    fun assetBytes(asset: String): ByteArray = when {
        asset.startsWith("builtin:") -> Builtins.glb(asset.removePrefix("builtin:"))
        asset.startsWith("file:") -> assetFile(asset.removePrefix("file:")).readBytes()
        else -> throw IllegalArgumentException("Asset must start with builtin: or file:")
    }

    fun assetFile(name: String): File {
        require(SAFE_NAME.matches(name) && !name.startsWith(".")) { "Invalid file name '$name'" }
        return File(assetsDir, name).also { require(it.isFile) { "No imported file named '$name'" } }
    }

    fun importAsset(name: String, bytes: ByteArray): String {
        val safe = name.replace(Regex("[^A-Za-z0-9._ -]"), "_").trimStart('.').take(80).ifEmpty { "asset" }
        synchronized(lock) {
            File(assetsDir, safe).writeBytes(bytes)
            infoCache.remove("file:$safe")
            revision++
        }
        return safe
    }

    fun importedFiles(): List<String> = assetsDir.list()?.sorted().orEmpty()
    fun savedScenes(): List<String> = scenesDir.list()?.filter { it.endsWith(EXT) }?.map { it.removeSuffix(EXT) }?.sorted().orEmpty()

    fun modelInfo(asset: String): ModelInfo? = synchronized(lock) {
        infoCache.getOrPut(asset) {
            if (asset == "builtin:cloth") null
            else GlbInspector.inspect(assetBytes(asset))
        }
    }

    fun newEvaluator() = Evaluator { modelInfo(it) }

    /** Runs one command and returns a response envelope. Never throws for bad input. */
    fun execute(command: String, params: Map<String, Any?> = emptyMap()): Map<String, Any?> = try {
        node("ok" to true, "result" to run(command, params), "revision" to revision)
    } catch (e: Exception) {
        node("ok" to false, "error" to (e.message ?: e.javaClass.simpleName), "revision" to revision)
    } catch (e: OutOfMemoryError) {
        node("ok" to false, "error" to "Out of memory; lower the resolution", "revision" to revision)
    }

    private fun run(command: String, p: Map<String, Any?>): Any? = when (command) {
        "capture_preview" -> capture(p)
        "render_sequence" -> renderSequence(p)
        "get_render_status" -> synchronized(lock) { jobs[p.str("job")]?.toMap() ?: throw IllegalArgumentException("Unknown job") }
        "cancel_render" -> synchronized(lock) {
            val j = jobs[p.str("job")] ?: throw IllegalArgumentException("Unknown job")
            if (j.state == "running") j.state = "cancelled"
            j.toMap()
        }
        else -> synchronized(lock) { locked(command, p) }
    }.also { if (command !in READ_ONLY) onChange?.invoke() }

    private fun locked(command: String, p: Map<String, Any?>): Any? = when (command) {
        "list_commands" -> Commands.EDITS.keys.toList() + HOST_COMMANDS
        "get_scene_state" -> node(
            "scene" to scene.copyTree(), "undo_depth" to undo.size, "redo_depth" to redo.size,
            "imported_files" to importedFiles(), "saved_scenes" to savedScenes(), "builtins" to Builtins.PROPS,
            "models" to scene.child("objects").values.map { (it as Map<*, *>)["asset"] as String }.distinct()
                .mapNotNull { a -> modelInfo(a)?.let { a to it.toMap() } }.toMap(),
        )
        "undo" -> step(undo, redo, "Nothing to undo")
        "redo" -> step(redo, undo, "Nothing to redo")
        "save_scene" -> {
            val f = sceneFile(p.str("name"))
            val tmp = File(f.path + ".tmp")
            tmp.writeText(Json.write(scene))
            if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
            node("saved" to f.name)
        }
        "load_scene" -> {
            @Suppress("UNCHECKED_CAST")
            val inline = p["scene"] as? Map<String, Any?>
            val loaded: Node = if (inline != null) (deepCopy(inline) as Node) else {
                val f = sceneFile(p.str("name"))
                require(f.isFile) { "No saved scene '${f.name}'" }
                LinkedHashMap(Json.obj(f.readText()))
            }
            require(loaded["format"] == Scenes.FORMAT) { "Not a ${Scenes.FORMAT} scene" }
            // Fail now, not at render time, if the file is broken or references a missing asset.
            newEvaluator().evaluate(loaded, 0)
            commit(loaded)
            node("objects" to loaded.child("objects").keys.toList())
        }
        "new_scene" -> { commit(Scenes.empty()); null }
        else -> {
            val edit = Commands.EDITS[command] ?: throw IllegalArgumentException("Unknown command '$command'")
            val next = scene.copyTree()
            val result = edit(next, p, this)
            commit(next)
            result
        }
    }

    private fun commit(next: Node) {
        undo.addLast(scene)
        while (undo.size > 100) undo.removeFirst()
        redo.clear()
        scene = next
        revision++
    }

    private fun step(from: ArrayDeque<Node>, to: ArrayDeque<Node>, empty: String): Any? {
        require(from.isNotEmpty()) { empty }
        to.addLast(scene)
        scene = from.removeLast()
        revision++
        return null
    }

    private fun sceneFile(name: String): File {
        val base = name.removeSuffix(EXT)
        require(SAFE_NAME.matches(base) && !base.startsWith(".")) { "Invalid scene name" }
        return File(scenesDir, base + EXT)
    }

    private fun size(p: Map<String, Any?>, w: Int, h: Int): Pair<Int, Int> {
        val width = p.int("width", w); val height = p.int("height", h)
        require(width in 64..1920 && height in 64..1920) { "width and height must be 64..1920" }
        return width to height
    }

    private fun capture(p: Map<String, Any?>): Any {
        val h = host ?: throw IllegalStateException("No renderer attached (headless server)")
        val s = snapshot()
        val frame = p.int("frame", s.child("timeline").int("current_frame", 0))
        val (w, hh) = size(p, 960, 540)
        val png = h.renderPng(s, frame, w, hh)
        return node("frame" to frame, "width" to w, "height" to hh, "png_base64" to Base64.getEncoder().encodeToString(png))
    }

    private fun renderSequence(p: Map<String, Any?>): Any {
        val h = host ?: throw IllegalStateException("No renderer attached (headless server)")
        val s = snapshot()
        val last = s.child("timeline").int("duration_frames", 72) - 1
        val start = p.int("start", 0); val end = p.int("end", last)
        require(start in 0..last && end in start..last) { "start/end must be inside 0..$last" }
        val (w, hh) = size(p, 1920, 1080)
        val job = synchronized(lock) {
            require(jobs.values.none { it.state == "running" }) { "A render is already running" }
            RenderJob("render_${System.currentTimeMillis()}", end - start + 1).also { jobs[it.id] = it }
        }
        Thread {
            try {
                for (frame in start..end) {
                    if (job.state != "running") break
                    val png = h.renderPng(s, frame, w, hh)
                    job.location = h.writeFrame(job.id, "frame_%05d.png".format(frame), png)
                    job.done++
                }
                if (job.state == "running") job.state = "finished"
            } catch (e: Throwable) {
                job.error = e.message ?: e.javaClass.simpleName
                job.state = "failed"
            }
        }.start()
        return job.toMap()
    }

    companion object {
        const val EXT = ".dfscene.json"
        private val SAFE_NAME = Regex("[A-Za-z0-9._ -]{1,80}")
        private val HOST_COMMANDS = listOf("get_scene_state", "capture_preview", "undo", "redo", "save_scene", "load_scene", "new_scene", "render_sequence", "get_render_status", "cancel_render", "list_commands")
        private val READ_ONLY = setOf("get_scene_state", "capture_preview", "list_commands", "get_render_status", "save_scene")
    }
}
