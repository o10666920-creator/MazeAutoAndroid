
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
import org.opencv.core.Rect
import org.opencv.android.OpenCVLoader
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.content.ContentValues
import android.provider.MediaStore

class MazeCaptureService : Service() {

    private var debugImageSaved = false
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null

    private val arrowVision = ArrowVision()
    private var openCvReady = false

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

            openCvReady = OpenCVLoader.initLocal()

if (!openCvReady) {
    throw IllegalStateException("OpenCV 초기화 실패")
}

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
                        analyzeAndNotify(count)
                    }
                } catch (e: Exception) {
                    updateNotification("분석 오류: ${e.message}")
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

    private fun analyzeAndNotify(frameCount: Long) {
        if (!openCvReady) {
    updateNotification("OpenCV 초기화 대기 중")
    return
        }
        val width = MazeFramePipeline.lastFrameWidth
        val height = MazeFramePipeline.lastFrameHeight
        val bounds = MazeFramePipeline.lastBoardBounds

        if (bounds == null) {
            updateNotification(
                "캡처 정상 · ${width}×${height} · " +
                    "프레임 ${frameCount}개 · 미로판 찾는 중"
            )
            return
        }

        val bitmap = MazeFramePipeline.latestBitmap()
        if (bitmap == null) {
            updateNotification("화면 이미지 준비 중")
            return
        }

        
        try {
            val boardRect = Rect(
                bounds.left,
                bounds.top,
                bounds.width,
                bounds.height
            )

            val arrows = arrowVision.detect(bitmap, boardRect)

            if (!debugImageSaved && arrows.isNotEmpty()) {
                debugImageSaved = saveDebugImage(bitmap, arrows)
            }

            val up = arrows.count { it.direction == Direction.UP }
            val right = arrows.count { it.direction == Direction.RIGHT }
            val down = arrows.count { it.direction == Direction.DOWN }
            val left = arrows.count { it.direction == Direction.LEFT }

            // 분석 전용: 아직 자동 터치/제거는 실행하지 않습니다.
            val nodes = arrows.mapIndexed { index, arrow ->
                ArrowNode(index, arrow.x, arrow.y, arrow.direction)
            }
            val dependencies = TrackAnalyzer.findDependencies(
                nodes,
                bounds.width,
                bounds.height
            )
            val solution = MazeSolver.solve(nodes, dependencies)
            val orderText = if (solution.orderedArrowIds.isEmpty()) {
                "없음"
            } else {
                solution.orderedArrowIds.joinToString(",") { (it + 1).toString() }
            }
            val stuckText = if (solution.stuckArrowIds.isEmpty()) {
                "없음"
            } else {
                solution.stuckArrowIds.joinToString(",") { (it + 1).toString() }
            }

            val message =
                "캡처 정상 · ${width}×${height} · 프레임 ${frameCount}개\n" +
                "화살표 ${arrows.size}개 · ↑ $up · → $right · ↓ $down · ← $left\n" +
                "직선 경로 방해 관계: ${dependencies.size}개\n" +
                "계산 순서(검증 필요): $orderText\n" +
                "계산 막힘: $stuckText\n" +
                "※ 자동 클릭은 실행하지 않음"

            updateNotification(message)

        } finally {
            bitmap.recycle()
        }
    }

    private fun saveDebugImage(
    source: Bitmap,
    arrows: List<DetectedArrow>
): Boolean {
    val output = source.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(output)

    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = 4f
        textSize = 24f
    }

    for (arrow in arrows) {
        val x = arrow.x
        val y = arrow.y

        canvas.drawCircle(x, y, 15f, paint)

        val (dx, dy) = when (arrow.direction) {
            Direction.UP -> Pair(0f, -30f)
            Direction.RIGHT -> Pair(30f, 0f)
            Direction.DOWN -> Pair(0f, 30f)
            Direction.LEFT -> Pair(-30f, 0f)
        }

        canvas.drawLine(x, y, x + dx, y + dy, paint)
        canvas.drawText(arrow.direction.name, x + 16f, y - 16f, paint)
    }

    return try {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "MazeDetection.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                "Pictures/MazeAuto"
            )
        }

        val uri = contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ) ?: return false

        val stream = contentResolver.openOutputStream(uri)
            ?: return false

        stream.use {
            output.compress(Bitmap.CompressFormat.PNG, 100, it)
        }

        updateNotification("검출 이미지 저장 완료 · 사진 갤러리 확인")
        true

    } catch (e: Exception) {
        updateNotification("검출 이미지 저장 실패: ${e.message}")
        false
    } finally {
        output.recycle()
    }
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
