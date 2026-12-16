
package com.example.mazeauto

import android.app.*
import android.app.Activity
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * Captures screen frames and reports diagnostic information.
 * Automatic tapping remains disabled until maze detection is validated.
 */
class MazeCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        createNotificationChannel()
        startForeground(
            7,
            buildNotification("화면 캡처 권한이 활성화되었습니다.")
        )

        val code = intent?.getIntExtra(
            "resultCode",
            Activity.RESULT_CANCELED
        ) ?: Activity.RESULT_CANCELED

        val data = intent?.getParcelableExtra<Intent>("captureData")

        if (code == Activity.RESULT_OK && data != null) {
            val mgr = getSystemService(
                MEDIA_PROJECTION_SERVICE
            ) as MediaProjectionManager

            projection = mgr.getMediaProjection(code, data)
            startCapture()
        }

        return START_NOT_STICKY
    }

    private fun startCapture() {
        val metrics = DisplayMetrics()

        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager)
            .defaultDisplay.getRealMetrics(metrics)

        val density = resources.displayMetrics.densityDpi

        reader = ImageReader.newInstance(
            metrics.widthPixels,
            metrics.heightPixels,
            PixelFormat.RGBA_8888,
            2
        )

        reader?.setOnImageAvailableListener({ imageReader ->
            val image = imageReader.acquireLatestImage()
                ?: return@setOnImageAvailableListener

            try {
                MazeFramePipeline.onFrame(image)

                val count = MazeFramePipeline.framesReceived()

                if (count == 1L || count % 30L == 0L) {
                    val size =
                        "${MazeFramePipeline.lastFrameWidth}×" +
                        "${MazeFramePipeline.lastFrameHeight}"

                    updateNotification(
                        
"캡처 정상 · $size · 프레임 ${count}개"

                    )
                }
            } finally {
                image.close()
            }
        }, null)

        virtualDisplay = projection?.createVirtualDisplay(
            "MazeAutoCapture",
            metrics.widthPixels,
            metrics.heightPixels,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader?.surface,
            null,
            null
        )
    }

    private fun buildNotification(message: String): Notification {
        return Notification.Builder(this, "maze_capture")
            .setContentTitle("미로 화면 분석")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .build()
    }

    private fun updateNotification(message: String) {
        val manager =
            getSystemService(NotificationManager::class.java)

        manager.notify(7, buildNotification(message))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                "maze_capture",
                "미로 화면 분석",
                NotificationManager.IMPORTANCE_LOW
            )

            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        virtualDisplay?.release()
        reader?.close()
        projection?.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
