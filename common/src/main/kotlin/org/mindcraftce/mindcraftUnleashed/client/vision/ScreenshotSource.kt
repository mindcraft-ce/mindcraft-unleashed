package org.mindcraftce.mindcraftUnleashed.client.vision

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.client.Minecraft
import net.minecraft.client.Screenshot
import org.mindcraftce.mindcraftUnleashed.client.compat.mainTarget
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import java.awt.image.BufferedImage

// captures minecraft's main framebuffer, returning null on timeout or blank frame (e.g. headlessmc) so VisionService falls back to raycasting
object ScreenshotSource {

    suspend fun capture(client: Minecraft, timeoutMs: Long = 3_000): BufferedImage? {
        val img = withTimeoutOrNull(timeoutMs) {
            val deferred = CompletableDeferred<BufferedImage?>()
            onMainThread {
                if (client.player == null || client.level == null) {
                    deferred.complete(null)
                    return@onMainThread
                }
                try {
                    Screenshot.takeScreenshot(client.mainTarget()) { native ->
                        try {
                            val w = native.width
                            val h = native.height
                            val pixels = native.pixels
                            val bi = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                            bi.setRGB(0, 0, w, h, pixels, 0, w)
                            deferred.complete(bi)
                        } catch (_: Throwable) {
                            deferred.complete(null)
                        } finally {
                            runCatching { native.close() }
                        }
                    }
                } catch (_: Throwable) {
                    deferred.complete(null)
                }
            }
            deferred.await()
        } ?: return null
        return if (looksBlank(img)) null else img
    }

    // stubbed framebuffers are one solid color
    private fun looksBlank(img: BufferedImage): Boolean {
        val first = img.getRGB(0, 0)
        val stepX = maxOf(1, img.width / 8)
        val stepY = maxOf(1, img.height / 8)
        var y = 0
        while (y < img.height) {
            var x = 0
            while (x < img.width) {
                if (img.getRGB(x, y) != first) return false
                x += stepX
            }
            y += stepY
        }
        return true
    }

    fun scaleTo(img: BufferedImage, width: Int, height: Int): BufferedImage {
        if (img.width == width && img.height == height) return img
        val out = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            g.drawImage(img, 0, 0, width, height, null)
        } finally {
            g.dispose()
        }
        return out
    }
}
