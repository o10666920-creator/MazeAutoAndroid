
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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager

class MazeCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null

    private val projectionCallback =
        object : MediaProjection.Callback() {
            override fun onStop() {
                releaseCapture(false)
                stopSelf()
            }
        }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        createNotificationChannel()

        startForeground(
            7,
            buildNotification("화면 캡처를 준비하고 있습니다.")
        )

        try {
            val code = intent?.getIntExtra(
                "resultCode",
                Activity.RESULT_CANCELED
            ) ?: Activity.RESULT_CANCELED

            val data = if (Build.VERSION.SDK_INT >= 33) {
                intent?.getParcelableExtra(
                    "captureData",
                    Intent::class.java
                )
            } else {
                @Suppress("DEPRECATION")
                intent?.getParcelableExtra<Intent>("captureData")
            }

            if (code != Activity.RESULT_OK || data == null) {
                updateNotification("화면 캡처 권한이 없습니다.")
                stopSelf()
                return START_NOT_STICKY
            }

            val manager = getSystemService(
                MEDIA_PROJECTION_SERVICE
            ) as MediaProjectionManager

            projection = manager.getMediaProjection(code, data)

            projection?.registerCallback(
                projectionCallback,
                Handler(Looper.getMainLooper())
            )

            startCapture()
            updateNotification("화면 캡처가 시작되었습니다.")

        } catch (e: SecurityException) {
            updateNotification("화면 캡처 보안 오류: ${e.message}")
            releaseCapture(true)
            stopSelf()

        } catch (e: Exception) {
            updateNotification("화면 캡처 오류: ${e.message}")
            releaseCapture(true)
            stopSelf()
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

        reader?.setOnImageAvailableListener(
            { imageReader ->
                val image = imageReader.acquireLatestImage()
                    ?: return@setOnImageAvailableListener

                try {
                    MazeFramePipeline.onFrame(image)

                    val count = MazeFramePipeline.framesReceived()

                    if (count == 1L || count % 30L == 0L) {
                        val size =
                            "${MazeFramePipeline.lastFrameWidth}×" +
                            "${MazeFramePipeline.lastFrameHeight}"

                        val bounds = MazeFramePipeline.lastBoardBounds

                        val boardText = if (bounds != null) {
                            "미로판 ${bounds.left},${bounds.top} ~ " +
                            "${bounds.right},${bounds.bottom}"
                        } else {
                            "미로판 영역 찾는 중"
                        }

                        updateNotification(
                            "캡처 정상 · $size · 프레임 ${count}개 · $boardText"
                        )
                    }
                } finally {
                    image.close()
                }
            },
            Handler(Looper.getMainLooper())
        )

        virtualDisplay = projection?.createVirtualDisplay(
            "MazeAutoCapture",
            metrics.widthPixels,
            metrics.heightPixels,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader?.surface,
            null,
            null
        ) ?: throw IllegalStateException(
            "가상 화면 생성에 실패했습니다."
        )
    }

    private fun releaseCapture(stopProjection: Boolean) {
        virtualDisplay?.release()
        virtualDisplay = null

        reader?.setOnImageAvailableListener(null, null)
        reader?.close()
        reader = null

        val currentProjection = projection
        projection = null

        if (stopProjection) {
            currentProjection?.stop()
        }
    }

    private fun buildNotification(message: String): Notification {
        return Notification.Builder(this, "maze_capture")
            .setContentTitle("미로 화면 분석")
            .setContentText(message)
            .setStyle(
                Notification.BigTextStyle().bigText(message)
            )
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
        releaseCapture(true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
