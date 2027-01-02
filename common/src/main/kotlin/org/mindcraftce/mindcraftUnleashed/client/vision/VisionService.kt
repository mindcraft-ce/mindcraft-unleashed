package org.mindcraftce.mindcraftUnleashed.client.vision

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.LightLayer
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.opt.HeadlessRuntime
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.slf4j.LoggerFactory
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.sqrt
import org.mindcraftce.mindcraftUnleashed.core.vision.EntityCategory
import org.mindcraftce.mindcraftUnleashed.core.vision.FrameComposer
import org.mindcraftce.mindcraftUnleashed.core.vision.FrameParts
import org.mindcraftce.mindcraftUnleashed.core.vision.FramePartsCache
import org.mindcraftce.mindcraftUnleashed.core.vision.Raycaster
import org.mindcraftce.mindcraftUnleashed.core.vision.RenderMode
import org.mindcraftce.mindcraftUnleashed.core.vision.SceneCamera
import org.mindcraftce.mindcraftUnleashed.core.vision.SceneEntity
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionFrame
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionScene
import org.mindcraftce.mindcraftUnleashed.core.vision.computeSceneEnv

// first person jpeg frames for dashboard, api and vision models (screenshot or cpu raycaster fallback)
class VisionService(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftVision")
    private val cfg get() = agent.config.vision

    // lazy, VisionService exists before agent.scope
    private val textures by lazy { VisionTextures(agent.client, agent.scope) }
    private val blockPalette by lazy { BlockPalette(agent.client, agent.scope, textures) }
    private val cache by lazy { SectionCache(agent.client, blockPalette) }
    private val entityMeshes by lazy { EntityMeshes(agent.client, textures) }
    @Volatile private var cacheWarm = false
    @Volatile private var texturesWarm = false
    private val frameRef = AtomicReference<VisionFrame?>(null)
    private val seqCounter = AtomicLong(0)
    private val lastConsumedAt = AtomicLong(0)
    private val renderMutex = Mutex()
    private val screenshotFallback = ScreenshotFallback(headless = HeadlessRuntime.isHeadless())
    private var loopJob: Job? = null
    private val frameParts = FramePartsCache()

    fun start() {
        screenshotFallback.reset()
        if (loopJob?.isActive == true) return
        loopJob = agent.scope.launch { periodicLoop() }
    }

    fun stop() {
        loopJob?.cancel()
        loopJob = null
        releaseIdleCache(clearTextures = true)
    }

    private fun releaseIdleCache(clearTextures: Boolean) {
        if (renderMutex.isLocked) return
        if (cacheWarm) {
            cacheWarm = false
            cache.clear()
            blockPalette.clearTintedCache()
        }
        if (clearTextures && texturesWarm) {
            texturesWarm = false
            blockPalette.clearFaces()
            textures.clear()
        }
    }

    fun noteConsumed() {
        lastConsumedAt.set(System.currentTimeMillis())
    }

    fun latestFrame(): VisionFrame? = frameRef.get()

    fun activeSource(): String = when {
        cfg.source == "raycast" -> "raycast"
        cfg.source == "screenshot" -> "screenshot"
        screenshotFallback.inFallback(System.currentTimeMillis()) -> "raycast"
        else -> frameRef.get()?.source ?: "auto"
    }

    fun tick() {
        if (!cfg.enabled) {
            releaseIdleCache(clearTextures = true)
            return
        }
        val idle = System.currentTimeMillis() - lastConsumedAt.get() > cfg.idlePauseMs
        if (idle) {
            releaseIdleCache(clearTextures = false)
            return
        }
        if (!usingRaycast()) {
            if (frameRef.get()?.source == "screenshot") releaseIdleCache(clearTextures = false)
            return
        }
        if (cfg.captureIntervalMs <= 0) return // on demand renders fill the cache themselves
        cacheWarm = true
        texturesWarm = true
        cache.refresh(budgetNanos = 1_500_000, radiusBlocks = cfg.maxDistance)
    }

    private fun usingRaycast(nowMs: Long = System.currentTimeMillis()): Boolean =
        cfg.source == "raycast" || (cfg.source == "auto" && screenshotFallback.inFallback(nowMs))

    // callers share one render, do not call on main thread
    suspend fun captureNow(maxAgeMs: Long): VisionFrame? = capture(maxAgeMs, consumer = true)

    private suspend fun capture(maxAgeMs: Long, consumer: Boolean): VisionFrame? {
        if (!cfg.enabled) return null
        if (!agent.isConnected) return null
        if (consumer) noteConsumed()
        fresh(maxAgeMs)?.let { return it }
        return renderMutex.withLock {
            if (consumer) noteConsumed()
            fresh(maxAgeMs)?.let { return it }
            withContext(Dispatchers.Default) { renderFrame() }
        }
    }

    private fun fresh(maxAgeMs: Long): VisionFrame? {
        if (maxAgeMs <= 0) return null
        return frameRef.get()?.takeIf { System.currentTimeMillis() - it.atMs <= maxAgeMs }
    }

    suspend fun attachmentForLlm(llmConfig: LlmConfig): ImageAttachment? {
        if (!cfg.enabled || cfg.llmAttach != "auto" || !llmConfig.supportsVision) return null
        val frame = captureNow(maxAgeMs = maxOf(1_000, cfg.captureIntervalMs)) ?: return null
        noteConsumed()
        return toAttachment(frame)
    }

    fun partsOf(jpeg: ByteArray): FrameParts? = frameParts.get(jpeg)

    fun toAttachment(frame: VisionFrame): ImageAttachment =
        ImageAttachment(Base64.getEncoder().encodeToString(frame.jpeg), "image/jpeg")

    private suspend fun periodicLoop() {
        while (true) {
            val interval = cfg.captureIntervalMs
            delay(if (interval > 0) interval else 1_000)
            if (!cfg.enabled || interval <= 0) continue
            if (!agent.isConnected) continue
            if (System.currentTimeMillis() - lastConsumedAt.get() > cfg.idlePauseMs) continue
            try {
                capture(maxAgeMs = interval / 2, consumer = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("vision: periodic capture failed: {}", e.message)
            }
        }
    }

    private suspend fun renderFrame(): VisionFrame? {
        if (!agent.isConnected) return null
        val started = System.currentTimeMillis()
        val (w, h) = dims()

        val tryScreenshot = when (cfg.source) {
            "raycast" -> false
            "screenshot" -> true
            else -> screenshotFallback.shouldTryScreenshot(started)
        }
        if (tryScreenshot) {
            val shot = try {
                ScreenshotSource.capture(agent.client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logger.debug("vision: GL screenshot capture failed: {}", e.message)
                null
            }
            if (shot != null) {
                if (screenshotFallback.recordSuccess()) {
                    logger.info("vision: GL screenshot recovered, switching back from CPU raycaster")
                }
                val jpeg = FrameComposer.encodeJpeg(ScreenshotSource.scaleTo(shot, w, h), cfg.jpegQuality)
                if (agent.config.training.capture) frameParts.put(jpeg, FrameParts("screenshot", null, emptyList()))
                return publish(jpeg, w, h, started, "screenshot")
            }
            if (!agent.isConnected) return null
            if (cfg.source == "screenshot") {
                logger.warn("vision: source=screenshot but the framebuffer capture produced nothing (headless?)")
                return null
            }
            val failed = screenshotFallback.recordFailure(System.currentTimeMillis())
            when (failed.outcome) {
                ScreenshotFallback.FailureOutcome.TRANSIENT ->
                    logger.debug(
                        "vision: GL screenshot attempt {} failed, falling back to CPU raycaster for this frame",
                        failed.consecutiveFailures
                    )
                ScreenshotFallback.FailureOutcome.BACKOFF ->
                    logger.info(
                        "vision: GL screenshot unavailable ({} consecutive failures), using CPU raycaster for {}s",
                        failed.consecutiveFailures,
                        failed.backoffMs / 1000
                    )
            }
        }

        val built = onMainThread { buildScene() } ?: return null
        val (scene, statusLines) = built
        val rc = Raycaster(scene, w, h, cfg.fovDegrees)
        val threads = cfg.threads.coerceIn(1, 8)
        if (threads == 1) {
            rc.renderRows(0, h)
        } else {
            val band = (h + threads - 1) / threads
            coroutineScope {
                for (i in 0 until threads) {
                    val start = i * band
                    val end = min(h, start + band)
                    if (start < end) launch { rc.renderRows(start, end) }
                }
            }
        }
        val labels = rc.renderEntities()
        val img = FrameComposer.compose(rc.pixels, w, h, labels, statusLines)
        val jpeg = FrameComposer.encodeJpeg(img, cfg.jpegQuality)
        // training traces keep a labelless base frame so player names can be redrawn
        if (agent.config.training.capture) {
            val base = FrameComposer.encodeJpeg(FrameComposer.compose(rc.pixels, w, h, emptyList(), statusLines), cfg.jpegQuality)
            frameParts.put(jpeg, FrameParts("raycast", base, labels))
        }
        return publish(jpeg, w, h, started, "raycast")
    }

    private fun buildScene(): Pair<VisionScene, List<String>>? {
        val world = agent.client.level ?: return null
        val player = agent.client.player ?: return null

        cacheWarm = true
        texturesWarm = true
        var guard = 0
        while (!cache.refresh(budgetNanos = 12_000_000, radiusBlocks = cfg.maxDistance) && ++guard < 5) {
            // warm cold cache
        }

        val eye = player.eyePosition
        val camera = SceneCamera(eye.x, eye.y, eye.z, player.yRot, player.xRot)
        val dim = world.dimension().identifier().path
        val cameraSky = runCatching {
            world.getBrightness(LightLayer.SKY, BlockPos.containing(eye))
        }.getOrDefault(15)
        val env = computeSceneEnv(
            timeOfDay = world.overworldClockTime,
            dimension = dim,
            raining = world.isRaining,
            underwater = player.isUnderWater,
            cameraSkyLight = cameraSky
        )

        val mode = RenderMode.of(cfg.renderMode)
        if (mode == RenderMode.HEAVY) blockPalette.requestFaceTextures()
        val entityRange = min(48.0, cfg.maxDistance.toDouble())
        val meshStarted = System.nanoTime()
        val entities = world.entitiesForRendering().asSequence()
            .filter { it != player }
            .map { it to sqrt(it.distanceToSqr(player.position())) }
            .filter { it.second <= entityRange }
            .sortedBy { it.second }
            .take(40)
            .map { (e, dist) ->
                val box = e.boundingBox
                val mesh = if (mode == RenderMode.ECO || dist > MESH_RANGE ||
                    System.nanoTime() - meshStarted > MESH_BUDGET_NANOS) null
                else entityMeshes.capture(e, eye.x, eye.y, eye.z, mode)
                SceneEntity(
                    name = e.name.string,
                    category = when {
                        e is Player -> EntityCategory.PLAYER
                        e is ItemEntity -> EntityCategory.ITEM
                        e.type.category == MobCategory.MONSTER -> EntityCategory.HOSTILE
                        e is LivingEntity -> EntityCategory.PASSIVE
                        else -> EntityCategory.OTHER
                    },
                    minX = box.minX, minY = box.minY, minZ = box.minZ,
                    maxX = box.maxX, maxY = box.maxY, maxZ = box.maxZ,
                    distance = dist,
                    mesh = mesh
                )
            }
            .toList()

        val scene = VisionScene(
            sections = cache.sections,
            palette = blockPalette.palette,
            bottomY = world.minY,
            topY = world.minY + world.height - 1,
            camera = camera,
            env = env,
            entities = entities,
            maxDistance = cfg.maxDistance.toDouble(),
            mode = mode
        )

        val yaw = ((player.yRot % 360) + 360) % 360
        val facing = arrayOf("S", "SW", "W", "NW", "N", "NE", "E", "SE")[((yaw + 22.5f) / 45f).toInt() % 8]
        val pos = player.blockPosition()
        val statusLines = listOf(
            "XYZ ${pos.x} ${pos.y} ${pos.z}  $facing",
            "$dim | ${agent.worldReader.getBiome()} | ${agent.worldReader.getTimeOfDayName()}" +
                (if (world.isRaining) " | rain" else ""),
            "HP ${player.health.toInt()}/${player.maxHealth.toInt()} | Food ${player.foodData.foodLevel}"
        )
        return scene to statusLines
    }

    private fun publish(jpeg: ByteArray, w: Int, h: Int, startedMs: Long, source: String): VisionFrame {
        val now = System.currentTimeMillis()
        val frame = VisionFrame(jpeg, w, h, seqCounter.incrementAndGet(), now, now - startedMs, source)
        frameRef.set(frame)
        // metadata only and not replayed so frames don't push out dashboard history
        BrainEventBus.emit("vision_frame", replay = false, data = mapOf(
            "seq" to frame.seq.toString(),
            "at" to frame.atMs.toString(),
            "render_ms" to frame.renderMs.toString(),
            "source" to source,
            "width" to w.toString(),
            "height" to h.toString()
        ))
        return frame
    }

    private fun dims(): Pair<Int, Int> = when (cfg.resolution) {
        "360p" -> 640 to 360
        "720p" -> 1280 to 720
        else -> 854 to 480
    }

    private companion object {
        const val MESH_RANGE = 32.0
        const val MESH_BUDGET_NANOS = 1_500_000L
    }
}
