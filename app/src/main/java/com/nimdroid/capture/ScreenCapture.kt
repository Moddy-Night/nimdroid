package com.nimdroid.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import com.nimdroid.agent.AgentBus
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference

/**
 * Captures the screen at a low rate and keeps only the newest JPEG frame in memory.
 * Nothing is written to disk.
 */
class ScreenCapture(
    private val context: Context,
    private val projection: MediaProjection,
    private val screenWidth: Int,
    private val screenHeight: Int
) {
    data class Frame(val jpeg: ByteArray, val width: Int, val height: Int)

    private val latest = AtomicReference<Frame?>(null)
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private var lastCaptureAt = 0L

    private val captureWidth = TARGET_WIDTH
    private val captureHeight = (screenHeight.toLong() * TARGET_WIDTH / screenWidth).toInt().let { it - (it % 2) }

    fun start() {
        val ht = HandlerThread("nimdroid-capture").apply { start() }
        thread = ht
        val handler = Handler(ht.looper)
        val metrics = DisplayMetrics().also { dm ->
            dm.densityDpi = context.resources.displayMetrics.densityDpi
        }
        val ir = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
        reader = ir
        ir.setOnImageAvailableListener({ r -> onImage(r) }, handler)
        virtualDisplay = projection.createVirtualDisplay(
            "nimdroid-capture",
            captureWidth,
            captureHeight,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            ir.surface,
            null,
            handler
        )
    }

    private fun onImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return
        try {
            val now = System.currentTimeMillis()
            if (now - lastCaptureAt < MIN_INTERVAL_MS) return
            lastCaptureAt = now
            val frame = imageToJpeg(image) ?: return
            latest.set(frame)
        } catch (e: Exception) {
            AgentBus.addLog("Capture error: ${e.message}")
        } finally {
            image.close()
        }
    }

    private fun imageToJpeg(image: Image): Frame? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride
        val bitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(plane.buffer)
        val cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height)
        bitmap.recycle()

        val scaled = if (width > TARGET_WIDTH) {
            Bitmap.createScaledBitmap(cropped, TARGET_WIDTH, (height.toLong() * TARGET_WIDTH / width).toInt(), true)
                .also { cropped.recycle() }
        } else {
            cropped
        }

        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        val w = scaled.width
        val h = scaled.height
        scaled.recycle()
        return Frame(out.toByteArray(), w, h)
    }

    suspend fun awaitFrame(timeoutMs: Long = 900): Frame? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            latest.get()?.let { return it }
            delay(50)
        }
        return latest.get()
    }

    fun stop() {
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null
        try {
            reader?.close()
        } catch (_: Exception) {
        }
        reader = null
        thread?.quitSafely()
        thread = null
        latest.set(null)
    }

    companion object {
        private const val TARGET_WIDTH = 720
        private const val JPEG_QUALITY = 60
        private const val MIN_INTERVAL_MS = 1000L
    }
}
