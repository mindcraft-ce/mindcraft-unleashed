package org.mindcraftce.mindcraftUnleashed.client.vision

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.util.RandomSource
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import java.io.ByteArrayInputStream
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import javax.imageio.ImageIO
import org.mindcraftce.mindcraftUnleashed.core.vision.BlockKind
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionPalette
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionTexture

// maps block states to palette entries, refines from textures async (heavy mode also loads face textures)
class BlockPalette(
    private val client: Minecraft,
    private val scope: CoroutineScope,
    private val textures: VisionTextures
) {
    val palette = VisionPalette()

    // BlockState instances are singletons, main thread only
    private val indices = IdentityHashMap<BlockState, Int>()

    private val refineQueue = ConcurrentLinkedQueue<Pair<Identifier, Int>>()
    private val refineWorkerRunning = AtomicBoolean(false)

    private val entryStates = ArrayList<BlockState?>()
    private val entryTints = ArrayList<Int>()
    private val facesRequested = AtomicBoolean(false)
    private val faceQueue = ConcurrentLinkedQueue<Triple<Int, BlockState, Int>>()
    private val faceWorkerRunning = AtomicBoolean(false)
    private val tintedTextures = ConcurrentHashMap<Pair<VisionTexture, Int>, VisionTexture>()

    fun clearTintedCache() {
        tintedTextures.clear()
    }

    fun clearFaces() {
        faceQueue.clear()
        tintedTextures.clear()
        val f = palette.faces
        val n = minOf(palette.size, f.size)
        for (i in 1 until n) f[i] = null
        facesRequested.set(false)
    }

    // main thread only
    fun indexFor(state: BlockState, world: Level, pos: BlockPos): Int {
        indices[state]?.let { return it }
        val idx = classify(state, world, pos)
        indices[state] = idx
        return idx
    }

    private fun classify(state: BlockState, world: Level, pos: BlockPos): Int {
        if (state.isAir) return 0
        val fluid = state.fluidState
        if (!fluid.isEmpty) {
            val path = BuiltInRegistries.BLOCK.getKey(state.block).path
            return if ("lava" in path) palette.add(0xE25822, BlockKind.LAVA, 15)
            else palette.add(0x3F76E4, BlockKind.WATER, 0)
        }
        // treat non-solid blocks (plants, torches, rails) as transparent so rays hit what's behind
        val collisionEmpty = runCatching { state.getCollisionShape(world, pos).isEmpty }.getOrDefault(false)
        if (collisionEmpty) return 0
        val mapColor = runCatching { state.getMapColor(world, pos).col }.getOrDefault(0x7F7F7F)
        // MapColor.CLEAR (glass) is transparent
        if (mapColor == 0) return 0

        val id = BuiltInRegistries.BLOCK.getKey(state.block)
        val override = overrideColor(id.path)
        @Suppress("DEPRECATION") // mojang marks block-state accessors deprecated for subclasses only
        val idx = palette.add(override ?: mapColor, BlockKind.SOLID, state.lightEmission)
        if (override == null) {
            refineQueue.add(id to idx)
            if (refineWorkerRunning.compareAndSet(false, true)) {
                scope.launch { runRefineWorker() }
            }
        }
        while (entryStates.size <= idx) {
            entryStates.add(null)
            entryTints.add(0)
        }
        entryStates[idx] = state
        entryTints[idx] = override ?: mapColor
        if (facesRequested.get()) queueFaces(idx)
        return idx
    }

    // main thread only
    fun requestFaceTextures() {
        if (!facesRequested.compareAndSet(false, true)) return
        for (i in entryStates.indices) queueFaces(i)
    }

    private fun queueFaces(idx: Int) {
        val state = entryStates.getOrNull(idx) ?: return
        faceQueue.add(Triple(idx, state, entryTints[idx]))
        if (faceWorkerRunning.compareAndSet(false, true)) scope.launch { runFaceWorker() }
    }

    private fun runFaceWorker() {
        try {
            while (true) {
                val (idx, state, tint) = faceQueue.poll() ?: break
                runCatching { resolveFaces(state, tint) }.getOrNull()?.let { palette.setFaces(idx, it) }
            }
        } finally {
            faceWorkerRunning.set(false)
            if (faceQueue.isNotEmpty() && faceWorkerRunning.compareAndSet(false, true)) {
                scope.launch { runFaceWorker() }
            }
        }
    }

    private fun resolveFaces(state: BlockState, tint: Int): Array<VisionTexture?> {
        val faces = arrayOfNulls<VisionTexture>(6)
        if (!HeadlessRuntime.isHeadless()) {
            runCatching {
                val parts = ArrayList<BlockStateModelPart>()
                client.modelManager.blockStateModelSet.get(state).collectParts(RandomSource.create(42L), parts)
                for (dir in Direction.entries) {
                    val quad = parts.firstNotNullOfOrNull { it.getQuads(dir).firstOrNull() }
                        ?: parts.firstNotNullOfOrNull { p ->
                            runCatching { p.getQuads(null) }.getOrNull()?.firstOrNull { it.direction() == dir }
                        }
                        ?: continue
                    val info = quad.materialInfo()
                    val tex = textures.load(VisionTextures.spriteResource(info.sprite().contents().name())) ?: continue
                    faces[dir.ordinal] = if (info.isTinted) tinted(tex, tint) else tex
                }
            }
        }
        val id = BuiltInRegistries.BLOCK.getKey(state.block)
        if (faces.any { it == null }) {
            resolveFacesFromResources(state, id, tint, faces)
        }
        if (faces.any { it == null }) {
            fun guess(vararg suffixes: String): VisionTexture? = suffixes.firstNotNullOfOrNull {
                textures.load(Identifier.fromNamespaceAndPath(id.namespace, "textures/block/${id.path}$it.png"))
            }
            val top = guess("_top", "")
            val side = guess("_side", "") ?: top
            val bottom = guess("_bottom", "") ?: top
            val grassy = overrideColor(id.path) != null
            for (d in faces.indices) if (faces[d] == null) {
                val t = when (d) {
                    0 -> bottom
                    1 -> top
                    else -> side
                } ?: continue
                // only tint grass tops and tintable leaves, guessed sides stay untinted
                faces[d] = if (grassy && (d == 1 || isTintableLeaf(id.path))) tinted(t, tint) else t
            }
        }
        return faces
    }

    private data class ModelVariant(val model: String, val x: Int = 0, val y: Int = 0)

    // reads blockstate + model json parent chains directly from ResourceManager (used in headless mode where ModelManager skips baking)
    private fun resolveFacesFromResources(state: BlockState, id: Identifier, tint: Int, faces: Array<VisionTexture?>) {
        val rm = client.resourceManager
        val stateJson = loadJson(rm, Identifier.fromNamespaceAndPath(id.namespace, "blockstates/${id.path}.json"))
        val props = stateProperties(state)
        val variants = stateJson?.let { matchingBlockModels(it, props) }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(ModelVariant("${id.namespace}:block/${id.path}"))

        for (variant in variants) {
            applyModelVariant(rm, state, variant, id, tint, faces)
            if (faces.none { it == null }) break
        }
    }

    private fun applyModelVariant(
        rm: net.minecraft.server.packs.resources.ResourceManager,
        state: BlockState,
        variant: ModelVariant,
        id: Identifier,
        tint: Int,
        faces: Array<VisionTexture?>,
    ) {
        val texMap = HashMap<String, String>()
        var elements: JsonArray? = null
        var current: Identifier? = modelIdToResource(variant.model)
        var depth = 0
        while (current != null && depth++ < 16) {
            val obj = loadJson(rm, current) ?: break
            (obj["textures"] as? JsonObject)?.forEach { (k, v) ->
                if (k !in texMap) {
                    val texVal = when (v) {
                        is JsonPrimitive -> if (v.isString) v.content else null
                        is JsonObject -> (v["sprite"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        else -> null
                    }
                    if (texVal != null) texMap[k] = texVal
                }
            }
            if (elements == null) {
                elements = obj["elements"] as? JsonArray
            }
            val parent = (obj["parent"] as? JsonPrimitive)?.contentOrNull ?: break
            if (parent.startsWith("builtin/")) break
            current = modelIdToResource(parent)
        }
        if (texMap.isEmpty()) return

        if (elements != null) {
            for (el in elements) {
                val elFaces = (el as? JsonObject)?.get("faces") as? JsonObject ?: continue
                for ((faceName, faceVal) in elFaces) {
                    val localDir = directionByName(faceName) ?: continue
                    val worldDir = rotateDirection(localDir, variant.x, variant.y)
                    if (faces[worldDir.ordinal] != null) continue
                    val faceObj = faceVal as? JsonObject ?: continue
                    val rawRef = (faceObj["texture"] as? JsonPrimitive)?.contentOrNull ?: continue
                    val resolved = resolveTexRef(rawRef, texMap) ?: continue
                    val tid = Identifier.tryParse(resolved) ?: continue
                    val tex = textures.load(Identifier.fromNamespaceAndPath(tid.namespace, "textures/${tid.path}.png")) ?: continue
                    val tintIdx = (faceObj["tintindex"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                    val hasTint = tintIdx != null && tintIdx >= 0 && runCatching {
                        client.blockColors.getTintSource(state, tintIdx) != null
                    }.getOrDefault(false)
                    faces[worldDir.ordinal] = if (hasTint) tinted(tex, tint) else tex
                }
            }
            return
        }

        // fallback for models without explicit elements (e.g., builtin)
        val grassy = overrideColor(id.path) != null
        for (localDir in Direction.entries) {
            val worldDir = rotateDirection(localDir, variant.x, variant.y)
            if (faces[worldDir.ordinal] != null) continue
            val keys = when (localDir) {
                Direction.DOWN -> FACE_KEYS_DOWN
                Direction.UP -> FACE_KEYS_UP
                Direction.NORTH -> FACE_KEYS_NORTH
                Direction.SOUTH -> FACE_KEYS_SOUTH
                Direction.WEST -> FACE_KEYS_WEST
                Direction.EAST -> FACE_KEYS_EAST
            }
            val rawRef = keys.firstNotNullOfOrNull { texMap[it] } ?: continue
            val resolved = resolveTexRef(rawRef, texMap) ?: continue
            val tid = Identifier.tryParse(resolved) ?: continue
            val tex = textures.load(Identifier.fromNamespaceAndPath(tid.namespace, "textures/${tid.path}.png")) ?: continue
            val shouldTint = grassy && (localDir == Direction.UP || isTintableLeaf(id.path))
            faces[worldDir.ordinal] = if (shouldTint) tinted(tex, tint) else tex
        }
    }

    private fun stateProperties(state: BlockState): Map<String, String> {
        val props = state.properties
        if (props.isEmpty()) return emptyMap()
        val map = HashMap<String, String>(props.size * 2)
        for (prop in props) {
            @Suppress("UNCHECKED_CAST")
            val p = prop as net.minecraft.world.level.block.state.properties.Property<Comparable<Any>>
            map[p.name] = p.getName(state.getValue(p))
        }
        return map
    }

    private fun loadJson(rm: net.minecraft.server.packs.resources.ResourceManager, loc: Identifier): JsonObject? {
        val res = rm.getResource(loc).orElse(null) ?: return null
        val text = runCatching { res.open().use { it.readBytes().decodeToString() } }.getOrNull() ?: return null
        return runCatching { LenientJson.parseToJsonElement(text).jsonObject }.getOrNull()
    }

    private fun matchingBlockModels(root: JsonObject, props: Map<String, String>): List<ModelVariant> {
        val variants = root["variants"] as? JsonObject
        if (variants != null) {
            for ((key, v) in variants) {
                if (variantKeyMatches(key, props)) {
                    extractVariant(v)?.let { return listOf(it) }
                }
            }
            variants[""]?.let { extractVariant(it) }?.let { return listOf(it) }
            for (v in variants.values) extractVariant(v)?.let { return listOf(it) }
        }
        val multipart = root["multipart"] as? JsonArray
        if (multipart != null) {
            val matched = ArrayList<ModelVariant>()
            for (part in multipart) {
                val obj = part as? JsonObject ?: continue
                val cond = obj["when"] as? JsonObject
                if (cond == null || multipartMatches(cond, props)) {
                    obj["apply"]?.let { extractVariant(it) }?.let { matched.add(it) }
                }
            }
            if (matched.isNotEmpty()) return matched
            for (part in multipart) {
                val apply = (part as? JsonObject)?.get("apply") ?: continue
                extractVariant(apply)?.let { return listOf(it) }
            }
        }
        return emptyList()
    }

    private fun variantKeyMatches(key: String, props: Map<String, String>): Boolean {
        if (key.isEmpty()) return true
        var start = 0
        while (start <= key.length) {
            val comma = key.indexOf(',', start).let { if (it == -1) key.length else it }
            val eq = key.indexOf('=', start)
            if (eq <= start || eq >= comma) return false
            val k = key.substring(start, eq)
            val v = key.substring(eq + 1, comma)
            if (props[k] != v) return false
            start = comma + 1
        }
        return true
    }

    private fun multipartMatches(cond: JsonObject, props: Map<String, String>): Boolean {
        val orArr = cond["OR"] as? JsonArray
        if (orArr != null) {
            return orArr.any { (it as? JsonObject)?.let { c -> multipartMatches(c, props) } == true }
        }
        val andArr = cond["AND"] as? JsonArray
        if (andArr != null) {
            return andArr.all { (it as? JsonObject)?.let { c -> multipartMatches(c, props) } == true }
        }
        for ((k, v) in cond) {
            val actual = props[k] ?: return false
            val expected = (v as? JsonPrimitive)?.contentOrNull ?: return false
            if (actual !in expected.split('|')) return false
        }
        return true
    }

    private fun extractVariant(el: JsonElement): ModelVariant? = when (el) {
        is JsonObject -> {
            val model = (el["model"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val x = (el["x"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
            val y = (el["y"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
            ModelVariant(model, x, y)
        }
        is JsonArray -> el.firstNotNullOfOrNull { extractVariant(it) }
        else -> null
    }

    private fun directionByName(name: String): Direction? = when (name) {
        "down" -> Direction.DOWN
        "up" -> Direction.UP
        "north" -> Direction.NORTH
        "south" -> Direction.SOUTH
        "west" -> Direction.WEST
        "east" -> Direction.EAST
        else -> null
    }

    private fun rotateDirection(dir: Direction, xDeg: Int, yDeg: Int): Direction {
        var d = dir
        val xSteps = ((xDeg / 90) % 4 + 4) % 4
        repeat(xSteps) {
            d = when (d) {
                Direction.NORTH -> Direction.DOWN
                Direction.DOWN -> Direction.SOUTH
                Direction.SOUTH -> Direction.UP
                Direction.UP -> Direction.NORTH
                else -> d
            }
        }
        val ySteps = ((yDeg / 90) % 4 + 4) % 4
        repeat(ySteps) {
            d = when (d) {
                Direction.NORTH -> Direction.EAST
                Direction.EAST -> Direction.SOUTH
                Direction.SOUTH -> Direction.WEST
                Direction.WEST -> Direction.NORTH
                else -> d
            }
        }
        return d
    }

    private fun isTintableLeaf(path: String): Boolean =
        path.endsWith("_leaves") && path !in UNTINTED_LEAVES

    private fun modelIdToResource(ref: String): Identifier? {
        val pid = Identifier.tryParse(ref) ?: return null
        return Identifier.fromNamespaceAndPath(pid.namespace, "models/${pid.path}.json")
    }

    private fun resolveTexRef(ref: String, map: Map<String, String>): String? {
        var v = ref
        var guard = 0
        while (v.startsWith("#") && guard++ < 8) v = map[v.substring(1)] ?: return null
        return if (v.startsWith("#")) null else v
    }

    private fun tinted(tex: VisionTexture, tint: Int): VisionTexture = tintedTextures.getOrPut(tex to tint) {
        val avg = tex.average
        fun scale(shift: Int): Double = ((tint shr shift) and 0xFF) / maxOf(1, (avg shr shift) and 0xFF).toDouble()
        val sr = scale(16)
        val sg = scale(8)
        val sb = scale(0)
        val out = IntArray(tex.argb.size) { i ->
            val c = tex.argb[i]
            val r = (((c shr 16) and 0xFF) * sr).toInt().coerceAtMost(255)
            val g = (((c shr 8) and 0xFF) * sg).toInt().coerceAtMost(255)
            val b = ((c and 0xFF) * sb).toInt().coerceAtMost(255)
            (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
        VisionTexture(tex.width, tex.height, out, tint)
    }

    // fixed colors for grayscale biome-tinted blocks since raw texture average would be gray
    private fun overrideColor(path: String): Int? = when {
        path == "grass_block" -> 0x5FA33E
        isTintableLeaf(path) -> 0x3E6F26
        path == "water" -> 0x3F76E4
        else -> null
    }

    private fun runRefineWorker() {
        try {
            while (true) {
                val (id, idx) = refineQueue.poll() ?: break
                runCatching { textureAverage(id) }.getOrNull()?.let { palette.refineColor(idx, it) }
            }
        } finally {
            refineWorkerRunning.set(false)
            // relaunch if items arrived between the empty poll and resetting the flag
            if (refineQueue.isNotEmpty() && refineWorkerRunning.compareAndSet(false, true)) {
                scope.launch { runRefineWorker() }
            }
        }
    }

    private fun textureAverage(id: Identifier): Int? {
        val rm = client.resourceManager
        for (candidate in listOf("${id.path}_top", id.path, "${id.path}_side")) {
            val res = rm.getResource(Identifier.fromNamespaceAndPath(id.namespace, "textures/block/$candidate.png"))
                .orElse(null) ?: continue
            val bytes = res.open().use { it.readBytes() }
            val img = ImageIO.read(ByteArrayInputStream(bytes)) ?: continue
            var r = 0L
            var g = 0L
            var b = 0L
            var n = 0L
            val stepX = maxOf(1, img.width / 16)
            val stepY = maxOf(1, img.height / 16)
            var y = 0
            while (y < img.height) {
                var x = 0
                while (x < img.width) {
                    val argb = img.getRGB(x, y)
                    if ((argb ushr 24) >= 128) {
                        r += (argb shr 16) and 0xFF
                        g += (argb shr 8) and 0xFF
                        b += argb and 0xFF
                        n++
                    }
                    x += stepX
                }
                y += stepY
            }
            if (n == 0L) continue
            return (((r / n).toInt()) shl 16) or (((g / n).toInt()) shl 8) or (b / n).toInt()
        }
        return null
    }

    private companion object {
        val UNTINTED_LEAVES = setOf(
            "azalea_leaves",
            "flowering_azalea_leaves",
            "cherry_leaves",
            "pale_oak_leaves",
            "red_poplar_leaves",
            "orange_poplar_leaves",
            "yellow_poplar_leaves",
        )
        val FACE_KEYS_DOWN = arrayOf("down", "bottom", "end", "all", "texture", "particle")
        val FACE_KEYS_UP = arrayOf("up", "top", "end", "all", "texture", "particle")
        val FACE_KEYS_NORTH = arrayOf("north", "front", "side", "wall", "all", "texture", "particle")
        val FACE_KEYS_SOUTH = arrayOf("south", "back", "side", "wall", "all", "texture", "particle")
        val FACE_KEYS_WEST = arrayOf("west", "side", "wall", "all", "texture", "particle")
        val FACE_KEYS_EAST = arrayOf("east", "side", "wall", "all", "texture", "particle")
    }
}
