package com.adityakokare.dimensionforge

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import com.adityakokare.dimensionforge.core.*
import com.google.android.filament.*
import com.google.android.filament.android.TextureHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Offscreen Filament renderer. All Filament calls run on one thread. The UI preview, bridge
 * captures and sequence export share this path, so they show the same picture.
 */
class FilamentHost(private val context: Context) : RenderHost {
    lateinit var session: Session

    private val thread = HandlerThread("df-render").apply { start() }
    private val handler = Handler(thread.looper)
    private val callbacks = Handler(HandlerThread("df-readback").apply { start() }.looper)

    private val gpu by lazy { Gpu() }
    private val evaluator by lazy { session.newEvaluator() }

    private class Loaded(
        val signature: String,
        val asset: FilamentAsset?,
        val cloth: Gpu.ClothMesh?,
        val materials: List<MaterialInstance>,
        val textures: List<Texture>,
        /** Bone name to (transform instance, original local matrix). */
        val bones: Map<String, Pair<Int, FloatArray>>,
        /** Renderable instance to its morph target names. */
        val morphs: List<Pair<Int, List<String>>>,
    )

    override fun renderPng(scene: Node, frame: Int, width: Int, height: Int): ByteArray {
        val bitmap = renderBitmap(scene, frame, width, height)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** Blocks the caller; never call from the main thread. */
    fun renderBitmap(scene: Node, frame: Int, width: Int, height: Int): Bitmap {
        val task = FutureTask(Callable { gpu.render(scene, frame, width, height) })
        handler.post(task)
        try {
            return task.get(60, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw IllegalStateException("Render failed: ${e.cause?.message ?: e.cause}", e.cause)
        }
    }

    override fun writeFrame(job: String, fileName: String, png: ByteArray): String {
        val folder = "${Environment.DIRECTORY_PICTURES}/DimensionForge/$job"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, folder)
        }
        val resolver = context.contentResolver
        val uri: Uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create $fileName")
        resolver.openOutputStream(uri)?.use { it.write(png) } ?: error("Could not write $fileName")
        return folder
    }

    /** Created lazily so that everything in here lives on the render thread. */
    private inner class Gpu {
        private val engine: Engine
        private val renderer: Renderer
        private val filamentScene: com.google.android.filament.Scene
        private val view: View
        private val cameraEntity: Int
        private val camera: Camera
        private val materialProvider: UbershaderProvider
        private val assetLoader: AssetLoader
        private val resourceLoader: ResourceLoader
        private val swapChains = HashMap<Pair<Int, Int>, SwapChain>()
        private val loaded = HashMap<String, Loaded>()
        private val lights = ArrayList<Int>()
        private var lightSignature = ""
        private var environment: FilamentAsset? = null
        private val surface: Material by lazy { SurfaceMaterial.build(engine) }
        private val white: Texture

        init {
            Filament.init()
            Gltfio.init()
            engine = Engine.Builder().backend(Engine.Backend.OPENGL).build()
            renderer = engine.createRenderer()
            filamentScene = engine.createScene()
            view = engine.createView()
            cameraEntity = EntityManager.get().create()
            camera = engine.createCamera(cameraEntity)
            view.scene = filamentScene
            view.camera = camera
            view.setShadowingEnabled(true)
            materialProvider = UbershaderProvider(engine)
            assetLoader = AssetLoader(engine, materialProvider, EntityManager.get())
            resourceLoader = ResourceLoader(engine, true)
            white = texture(Bitmap.createBitmap(intArrayOf(-1), 1, 1, Bitmap.Config.ARGB_8888), false)
            renderer.clearOptions = renderer.clearOptions.apply { clear = true }
            createSky()
        }

        /** A generated night-sky gradient used for ambient light and reflections. */
        private fun createSky() {
            val size = 32
            val levels = 6
            val cube = Texture.Builder().width(size).height(size).levels(levels)
                .sampler(Texture.Sampler.SAMPLER_CUBEMAP).format(Texture.InternalFormat.RGBA8).build(engine)
            for (level in 0 until levels) {
                val n = size shr level
                val pixels = ByteBuffer.allocateDirect(n * n * 4 * 6)
                val blur = level.toDouble() / (levels - 1)
                for (face in 0 until 6) for (y in 0 until n) for (x in 0 until n) {
                    val u = 2.0 * (x + 0.5) / n - 1
                    val v = 2.0 * (y + 0.5) / n - 1
                    val up = when (face) { 2 -> 1.0; 3 -> -1.0; else -> -v }
                    val elevation = up / sqrt(1 + u * u + v * v)
                    val t = ((elevation + 0.2) / 1.2).coerceIn(0.0, 1.0)
                    val k = t * (1 - blur) + 0.4 * blur
                    pixels.put((90 - 70 * k).toInt().toByte()).put((100 - 65 * k).toInt().toByte())
                        .put((150 - 60 * k).toInt().toByte()).put(-1)
                }
                pixels.flip()
                cube.setImage(engine, level, 0, 0, 0, n, n, 6,
                    Texture.PixelBufferDescriptor(pixels, Texture.Format.RGBA, Texture.Type.UBYTE))
            }
            // Two-band irradiance: a constant term plus a little more light from above.
            val sh = floatArrayOf(0.20f, 0.24f, 0.38f, 0.04f, 0.05f, 0.09f, 0f, 0f, 0f, 0f, 0f, 0f)
            filamentScene.indirectLight = IndirectLight.Builder().reflections(cube).irradiance(2, sh).intensity(600f).build(engine)
            filamentScene.skybox = Skybox.Builder().color(0.02f, 0.03f, 0.08f, 1f).build(engine)
        }

        fun render(scene: Node, frame: Int, width: Int, height: Int): Bitmap {
            val state = evaluator.evaluate(scene, frame)
            syncEnvironment(scene)
            syncLights(scene)
            syncObjects(state)
            applyFog(scene)
            applyCamera(state.camera, width.toDouble() / height)

            val swapChain = swapChains.getOrPut(width to height) {
                if (swapChains.size >= 3) {
                    swapChains.values.forEach(engine::destroySwapChain)
                    swapChains.clear()
                }
                engine.createSwapChain(width, height, SwapChainFlags.CONFIG_READABLE)
            }
            view.viewport = Viewport(0, 0, width, height)
            val pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
            val done = CountDownLatch(1)
            // Offscreen rendering is not paced by the display, so a "skip this frame" hint is ignored.
            renderer.beginFrame(swapChain, System.nanoTime())
            renderer.render(view)
            renderer.readPixels(0, 0, width, height, Texture.PixelBufferDescriptor(
                pixels, Texture.Format.RGBA, Texture.Type.UBYTE, 1, 0, 0, 0, callbacks, Runnable { done.countDown() }))
            renderer.endFrame()
            engine.flushAndWait()
            check(done.await(5, TimeUnit.SECONDS)) { "Timed out reading pixels back from the GPU" }

            pixels.rewind()
            val raw = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(pixels)
            raw.setHasAlpha(false)
            // OpenGL rows start at the bottom.
            val flipped = Bitmap.createBitmap(raw, 0, 0, width, height, Matrix().apply { preScale(1f, -1f) }, false)
            flipped.setHasAlpha(false)
            return flipped
        }

        private fun direct(bytes: ByteArray): ByteBuffer =
            ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); flip() }

        private fun loadAsset(bytes: ByteArray): FilamentAsset {
            val asset = assetLoader.createAsset(direct(bytes)) ?: error("Filament could not parse the model")
            if (asset.resourceUris.any { !it.startsWith("data:") }) {
                assetLoader.destroyAsset(asset)
                error("Model references external files; export it as a self-contained .glb")
            }
            resourceLoader.loadResources(asset)
            filamentScene.addEntities(asset.entities)
            val renderables = engine.renderableManager
            asset.renderableEntities.forEach {
                val i = renderables.getInstance(it)
                renderables.setCastShadows(i, true)
                renderables.setReceiveShadows(i, true)
            }
            return asset
        }

        private fun removeAsset(asset: FilamentAsset) {
            filamentScene.removeEntities(asset.entities)
            assetLoader.destroyAsset(asset)
        }

        private fun syncEnvironment(scene: Node) {
            val wanted = scene["environment"] == "night_bungalow"
            if (wanted && environment == null) {
                environment = loadAsset(session.assetBytes("builtin:env:night_bungalow"))
            } else if (!wanted) {
                environment?.let(::removeAsset)
                environment = null
            }
        }

        @Suppress("UNCHECKED_CAST")
        private fun syncLights(scene: Node) {
            val specs = scene["lights"] as Map<String, Map<String, Any?>>
            val signature = specs.toString()
            if (signature == lightSignature) return
            lights.forEach {
                filamentScene.removeEntity(it)
                engine.destroyEntity(it)
                EntityManager.get().destroy(it)
            }
            lights.clear()
            for (spec in specs.values) {
                val type = when (spec["type"]) {
                    "directional" -> LightManager.Type.DIRECTIONAL
                    "spot" -> LightManager.Type.SPOT
                    else -> LightManager.Type.POINT
                }
                val c = spec.vec("color", Vec3(1.0, 1.0, 1.0))
                val p = spec.vec("position", Vec3(0.0, 2.0, 0.0))
                val d = spec.vec("direction", Vec3(0.0, -1.0, 0.0)).normalized()
                val entity = EntityManager.get().create()
                val builder = LightManager.Builder(type)
                    .color(c.x.toFloat(), c.y.toFloat(), c.z.toFloat())
                    .intensity(spec.num("intensity", 1000.0).toFloat())
                    .position(p.x.toFloat(), p.y.toFloat(), p.z.toFloat())
                    .direction(d.x.toFloat(), d.y.toFloat(), d.z.toFloat())
                    .castShadows(type != LightManager.Type.POINT)
                if (type != LightManager.Type.DIRECTIONAL) builder.falloff(spec.num("falloff", 10.0).toFloat())
                if (type == LightManager.Type.SPOT) {
                    val outer = Math.toRadians(spec.num("cone_deg", 30.0).coerceIn(1.0, 89.0)).toFloat()
                    builder.spotLightCone(outer * 0.7f, outer)
                }
                builder.build(engine, entity)
                filamentScene.addEntity(entity)
                lights += entity
            }
            lightSignature = signature
        }

        private fun syncObjects(state: FrameState) {
            val live = state.objects.map { it.id }.toSet()
            loaded.keys.filter { it !in live }.toList().forEach(::unload)
            for (o in state.objects) {
                val file = if (o.asset.startsWith("file:")) session.assetFile(o.asset.removePrefix("file:")) else null
                val signature = listOf(o.asset, o.material, o.skin, o.cloth?.cols, o.cloth?.rows,
                    file?.lastModified(), file?.length()).toString()
                var item = loaded[o.id]
                if (item == null || item.signature != signature) {
                    unload(o.id)
                    item = load(o, signature)
                    loaded[o.id] = item
                }
                update(item, o)
            }
        }

        private fun unload(id: String) {
            val item = loaded.remove(id) ?: return
            item.asset?.let(::removeAsset)
            item.cloth?.destroy()
            item.materials.forEach(engine::destroyMaterialInstance)
            item.textures.forEach(engine::destroyTexture)
        }

        private fun load(o: ObjectState, signature: String): Loaded {
            val materials = ArrayList<MaterialInstance>()
            val textures = ArrayList<Texture>()
            if (o.cloth != null) {
                val instance = surfaceInstance(o, BaseMaterial(Vec3(0.35, 0.02, 0.02), 0.85, 0.0), true, textures)
                materials += instance
                return Loaded(signature, null, ClothMesh(o.cloth!!, instance), materials, textures, emptyMap(), emptyList())
            }
            val asset = loadAsset(session.assetBytes(o.asset))
            val info = session.modelInfo(o.asset) ?: error("No model information for ${o.asset}")
            val transforms = engine.transformManager
            val renderables = engine.renderableManager

            if (o.material != null || o.skin != null) {
                for (entity in asset.renderableEntities) {
                    val name = asset.getName(entity) ?: continue
                    val bases = info.materials[name] ?: continue
                    val useMaterial = o.material?.let { it["mesh"] == null || it["mesh"] == name } == true
                    val useSkin = o.skin?.let { it["mesh"] == null || it["mesh"] == name } == true
                    if (!useMaterial && !useSkin) continue
                    val ri = renderables.getInstance(entity)
                    for (primitive in 0 until minOf(bases.size, renderables.getPrimitiveCount(ri))) {
                        val instance = surfaceInstance(o, bases[primitive], useMaterial, textures, useSkin)
                        materials += instance
                        renderables.setMaterialInstanceAt(ri, primitive, instance)
                    }
                }
            }

            val bones = info.joints.keys.mapNotNull { name ->
                val entity = asset.getFirstEntityByName(name)
                if (entity == 0) null else {
                    val ti = transforms.getInstance(entity)
                    name to (ti to transforms.getTransform(ti, FloatArray(16)))
                }
            }.toMap()
            val morphs = info.morphTargets.mapNotNull { (node, names) ->
                val entity = asset.getFirstEntityByName(node)
                if (entity == 0) null else renderables.getInstance(entity) to names
            }
            return Loaded(signature, asset, null, materials, textures, bones, morphs)
        }

        private fun texture(bitmap: Bitmap, srgb: Boolean): Texture {
            val texture = Texture.Builder().width(bitmap.width).height(bitmap.height).levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(if (srgb) Texture.InternalFormat.SRGB8_A8 else Texture.InternalFormat.RGBA8)
                .build(engine)
            TextureHelper.setBitmap(engine, texture, 0, bitmap)
            return texture
        }

        private fun imported(name: String, srgb: Boolean): Texture {
            val path = session.assetFile(name).path
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPremultiplied = false
            }
            return texture(BitmapFactory.decodeFile(path, options) ?: error("'$name' is not a readable image"), srgb)
        }

        private fun surfaceInstance(
            o: ObjectState, base: BaseMaterial, useMaterial: Boolean,
            textures: MutableList<Texture>, useSkin: Boolean = o.skin != null,
        ): MaterialInstance {
            val instance = surface.createInstance()
            val m = if (useMaterial) o.material.orEmpty() else emptyMap()
            val s = if (useSkin) o.skin.orEmpty() else emptyMap()
            val color = m.vec("base_color", base.color)
            instance.setParameter("baseColor", color.x.toFloat(), color.y.toFloat(), color.z.toFloat())
            instance.setParameter("roughness", m.num("roughness", base.roughness).toFloat())
            instance.setParameter("metallic", m.num("metallic", base.metallic).toFloat())
            val scatter = s.vec("sss_color", Vec3(0.9, 0.25, 0.15))
            instance.setParameter("sssColor", scatter.x.toFloat(), scatter.y.toFloat(), scatter.z.toFloat())
            instance.setParameter("sss", s.num("sss", 0.0).toFloat())
            instance.setParameter("toon", s.num("toon", 0.0).toFloat())
            instance.setParameter("toonSteps", s.num("toon_steps", 3.0).toFloat())
            instance.setParameter("rim", s.num("rim", 0.0).toFloat())
            val sampler = TextureSampler(TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.REPEAT)
            val keys = listOf("base_color_map", "normal_map", "roughness_map", "metallic_map")
            val flags = listOf("hasBase", "hasNormal", "hasRough", "hasMetal")
            SurfaceMaterial.MAPS.forEachIndexed { i, parameter ->
                val name = m[keys[i]] as? String
                val texture = if (name == null) white else imported(name, i == 0).also { textures += it }
                instance.setParameter(parameter, texture, sampler)
                instance.setParameter(flags[i], if (name == null) 0f else 1f)
            }
            return instance
        }

        private fun update(item: Loaded, o: ObjectState) {
            item.cloth?.let { it.update(o.cloth!!); return }
            val asset = item.asset ?: return
            val transforms = engine.transformManager
            transforms.setTransform(transforms.getInstance(asset.root), trsMatrix(o.position, o.rotation, o.scale))
            for ((name, bone) in item.bones) {
                val (instance, rest) = bone
                val rotation = o.bones[name]
                if (rotation == null) transforms.setTransform(instance, rest) else {
                    val posed = FloatArray(16)
                    android.opengl.Matrix.multiplyMM(posed, 0, rest, 0, trsMatrix(Vec3(), rotation, Vec3(1.0, 1.0, 1.0)), 0)
                    transforms.setTransform(instance, posed)
                }
            }
            for ((instance, names) in item.morphs) {
                val weights = FloatArray(names.size) { (o.morphs[names[it]] ?: 0.0).toFloat() }
                engine.renderableManager.setMorphWeights(instance, weights, 0)
            }
            asset.instance.animator.updateBoneMatrices()
        }

        private fun applyFog(scene: Node) {
            val fog = scene["fog"] as Map<*, *>
            @Suppress("UNCHECKED_CAST")
            val f = fog as Map<String, Any?>
            val c = f.vec("color", Vec3(0.05, 0.07, 0.12))
            view.fogOptions = view.fogOptions.apply {
                enabled = f.bool("enabled", false)
                density = f.num("density", 0.04).toFloat()
                distance = f.num("start", 0.0).toFloat()
                heightFalloff = f.num("height_falloff", 0.3).toFloat()
                color = floatArrayOf(c.x.toFloat(), c.y.toFloat(), c.z.toFloat())
            }
        }

        private fun applyCamera(c: CameraState, aspect: Double) {
            camera.setLensProjection(c.lensMm, aspect, 0.05, 200.0)
            val forward = (c.target - c.position).normalized()
            val up = if (abs(forward.y) > 0.999) Vec3(0.0, 0.0, -1.0) else Vec3(0.0, 1.0, 0.0)
            camera.lookAt(c.position.x, c.position.y, c.position.z, c.target.x, c.target.y, c.target.z, up.x, up.y, up.z)
            // ISO follows aperture so that changing depth of field does not change brightness.
            val iso = 100.0 * (c.aperture / 2.8) * (c.aperture / 2.8)
            camera.setExposure(c.aperture.toFloat(), 1f / 125f, iso.toFloat())
            camera.setFocusDistance(c.focusDistance.toFloat())
            view.depthOfFieldOptions = view.depthOfFieldOptions.apply { enabled = c.dof }
        }

        /** Cloth has its own vertex buffers because its shape changes every frame. */
        inner class ClothMesh(first: ClothFrame, instance: MaterialInstance) {
            private val count = first.cols * first.rows
            private val vertices = VertexBuffer.Builder().vertexCount(count).bufferCount(3)
                .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3)
                .attribute(VertexBuffer.VertexAttribute.TANGENTS, 1, VertexBuffer.AttributeType.FLOAT4)
                .attribute(VertexBuffer.VertexAttribute.UV0, 2, VertexBuffer.AttributeType.FLOAT2)
                .build(engine)
            private val indices: IndexBuffer
            private val entity = EntityManager.get().create()

            init {
                val cols = first.cols
                val rows = first.rows
                val indexCount = (cols - 1) * (rows - 1) * 6
                val index = ByteBuffer.allocateDirect(indexCount * 2).order(ByteOrder.nativeOrder())
                for (r in 0 until rows - 1) for (c in 0 until cols - 1) {
                    val a = r * cols + c
                    intArrayOf(a, a + cols, a + 1, a + 1, a + cols, a + cols + 1).forEach { index.putShort(it.toShort()) }
                }
                index.flip()
                indices = IndexBuffer.Builder().indexCount(indexCount).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
                indices.setBuffer(engine, index)
                val uv = floats(count * 2)
                for (i in 0 until count) uv.put((i % cols) / (cols - 1f)).put((i / cols) / (rows - 1f))
                uv.flip()
                vertices.setBufferAt(engine, 2, uv)
                update(first)
                RenderableManager.Builder(1)
                    .boundingBox(Box(0f, 0f, 0f, 100f, 100f, 100f))
                    .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vertices, indices)
                    .material(0, instance)
                    .culling(false).castShadows(true).receiveShadows(true)
                    .build(engine, entity)
                filamentScene.addEntity(entity)
            }

            private fun floats(n: Int) = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

            fun update(frame: ClothFrame) {
                val p = frame.positions
                val cols = frame.cols
                val rows = frame.rows
                val position = floats(count * 3)
                val tangents = floats(count * 4)
                for (i in 0 until count) {
                    val c = i % cols
                    val r = i / cols
                    position.put(p[i].x.toFloat()).put(p[i].y.toFloat()).put(p[i].z.toFloat())
                    val du = p[r * cols + minOf(c + 1, cols - 1)] - p[r * cols + maxOf(c - 1, 0)]
                    val dv = p[minOf(r + 1, rows - 1) * cols + c] - p[maxOf(r - 1, 0) * cols + c]
                    var n = dv.cross(du).normalized()
                    if (n.length() < 0.5) n = Vec3(0.0, 0.0, 1.0)
                    // Tangent frame quaternion: the rotation taking +Z onto the normal.
                    val q = if (n.z < -0.9999) Quat(1.0, 0.0, 0.0, 1e-4) else Quat(-n.y, n.x, 0.0, 1.0 + n.z).normalized()
                    tangents.put(q.x.toFloat()).put(q.y.toFloat()).put(q.z.toFloat()).put(q.w.toFloat())
                }
                position.flip()
                tangents.flip()
                vertices.setBufferAt(engine, 0, position)
                vertices.setBufferAt(engine, 1, tangents)
            }

            fun destroy() {
                filamentScene.removeEntity(entity)
                engine.destroyEntity(entity)
                EntityManager.get().destroy(entity)
                engine.destroyVertexBuffer(vertices)
                engine.destroyIndexBuffer(indices)
            }
        }
    }
}
