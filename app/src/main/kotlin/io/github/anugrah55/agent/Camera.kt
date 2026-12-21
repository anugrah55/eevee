package io.github.anugrah55.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.util.Base64
import android.view.Display
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/** Takes a picture of the screen, numbers the controls on it, and keeps it only in memory. */
object Camera {
    private const val LONG_SIDE = 1024

    suspend fun shoot(service: AgentService, screen: Screen, windowId: Int): String? {
        var shot = capture(service, windowId)
        if (shot.second == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            delay(350)
            shot = capture(service, windowId)
        }
        val full = shot.first ?: return null.also { DebugHooks.log("no picture, error ${shot.second}") }
        val scale = LONG_SIDE.toFloat() / maxOf(full.width, full.height)
        val small = if (scale < 1) Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true) else full
        mark(small, screen)
        return ByteArrayOutputStream().use { out ->
            small.compress(Bitmap.CompressFormat.JPEG, 72, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }
    }

    private suspend fun capture(service: AgentService, windowId: Int): Pair<Bitmap?, Int> {
        // Android 14 can photograph the app's own window, which leaves our pill out of the picture.
        val single = Build.VERSION.SDK_INT >= 34 && windowId >= 0
        if (!single) service.overlay?.hideForPhoto(true)
        try {
            if (!single) delay(60)
            return suspendCancellableCoroutine { cont ->
                val callback = object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val bitmap = result.hardwareBuffer.use { buffer ->
                            Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, true)
                        }
                        if (cont.isActive) cont.resume(bitmap to 0)
                    }

                    override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null to errorCode) }
                }
                if (single) service.takeScreenshotOfWindow(windowId, service.mainExecutor, callback)
                else service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback)
            }
        } finally {
            if (!single) service.overlay?.hideForPhoto(false)
        }
    }

    private fun mark(bitmap: Bitmap, screen: Screen) {
        val canvas = Canvas(bitmap)
        val sx = bitmap.width.toFloat() / screen.size.width
        val sy = bitmap.height.toFloat() / screen.size.height
        val line = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.rgb(255, 0, 110) }
        val tag = Paint().apply { color = Color.rgb(255, 0, 110) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15f; isFakeBoldText = true }
        for (e in screen.elements) {
            if (e.role == "text" || e.role == "image" || (e.role == "list" && e.box.area > screen.size.area / 3)) continue
            val r = RectF(e.box.left * sx, e.box.top * sy, e.box.right * sx, e.box.bottom * sy)
            canvas.drawRect(r, line)
            val name = e.id.toString()
            val w = text.measureText(name) + 6
            canvas.drawRect(r.left, r.top, r.left + w, r.top + 17, tag)
            canvas.drawText(name, r.left + 3, r.top + 14, text)
        }
    }
}
