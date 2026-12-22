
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
import android.view.Gravity
import android.view.MotionEvent
import android.graphics.drawable.GradientDrawable
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.Button
import android.widget.ScrollView
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.ClipData
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.view.View
import android.view.ViewGroup
import org.opencv.core.Rect
import org.opencv.android.OpenCVLoader
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.content.ContentValues
import android.provider.MediaStore
import android.provider.Settings

class MazeCaptureService : Service() {

    private var debugImageSaved = false
    private var lastLoggedStatus = ""
    private val logPrefs by lazy { getSharedPreferences("mazeauto_logs", MODE_PRIVATE) }
    private val logLock = Any()
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    // Accessibility gestures use display coordinates. Keep the exact virtual
    // display size so captured-frame coordinates can be mapped explicitly.
    private var displayWidthPixels = 0
    private var displayHeightPixels = 0

    private val arrowVision = ArrowVision()
    private var openCvReady = false
    private var autoPlayEnabled = false
    private var stableFrames = 0
    private var previousStableArrows: List<DetectedArrow> = emptyList()
    private var pendingTap: DetectedArrow? = null
    private var pendingWaitFrames = 0
    private var pendingArrowInkBefore = 0
    private var tapVerificationFailures = 0
    // Arrows that turned red / remained after a dispatched tap are treated as
    // failed for the current board state. Reconsider them only after another
    // arrow is confirmed removed and the obstacle layout may have changed.
    private val failedArrowPositions = mutableListOf<DetectedArrow>()
    private var autoPlayStatus = "자동 클릭 꺼짐"
    private var gridActivationInProgress = false
    // Keep watching after a clear so the next stage can be initialized automatically.
    private var awaitingNextStage = false
    private val nextStageGate = NextStageGate(requiredFrames = 2)
    private var gridTapSent = false
    private var gridWaitFrames = 0
    private var gridActivationStableFrames = 0
    private var mazeReadyFrames = 0
    private var zoomGestureSent = false
    private var zoomGestureInFlight = false
    private var zoomGestureGeneration = 0
    private var zoomWaitFrames = 0
    private var zoomOriginalBoardWidth = 0
    private var zoomOriginalBoardHeight = 0
    private var zoomBaselineReacquired = false
    private var zoomAttempts = 0
    private var lastAnalysisAt = 0L
    private var lastPipelineFrameAt = 0L
    private var previousDarkMask: ByteArray? = null
    private var previousMaskWidth = 0
    private var previousMaskHeight = 0
    private var disappearedGridPixels = 0
    private var gridAnalysisEnabled = false
    private var currentAnalysisStartedAt = 0L
    private var stageStartedAt = 0L
    private var lastAnalysisDurationMs = 0L
    private var analysisRetryCount = 0
    private var hashTapInProgress = false
    private var gridRebuildPending = false
    private var gridMissingFrames = 0
    private var gridRebuildWaitFrames = 0
    private var gridRebuildStableFrames = 0
    private var gridRebuildTapSent = false
    private var gridRebuildRetryCount = 0
    private var cachedPathChecks: List<TrackAnalyzer.PathCheck> = emptyList()
    private var cachedSolution: SolveResult? = null
    private var pathRefreshNeeded = true
    private var overlayWindowManager: WindowManager? = null
    private var overlayView: LinearLayout? = null
    private var overlayStatusView: TextView? = null
    private var overlayToggleButton: Button? = null
    private var logWindowView: LinearLayout? = null
    private var overlayCollapsed = false
    private var overlayStatus = "대기 중"
    private var initialArrowCount = 0
    private var currentArrowCount = 0
    private var removedArrowCount = 0
    // Reuse initial full-board arrow detection throughout this stage.
    private var cachedArrows: List<DetectedArrow>? = null
    private var cachedDependencies: List<ArrowDependency> = emptyList()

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
        if (intent?.action == ACTION_AUTOPLAY_ON) {
            if (projection == null || reader == null) {
                autoPlayEnabled = false
                autoPlayStatus = "자동 클릭 시작 실패 · 먼저 화면 캡처를 시작하세요"
                updateNotification(autoPlayStatus)
                return START_NOT_STICKY
            }
            autoPlayEnabled = false
            gridAnalysisEnabled = false
            // Clear stale removal/grid-rebuild state from the previous run.
            // Otherwise the overlay can claim "grid rebuilding" while autoplay
            // has actually stopped and the new stage has not detected arrows.
            gridRebuildPending = false
            gridMissingFrames = 0
            gridRebuildWaitFrames = 0
            gridRebuildStableFrames = 0
            gridRebuildTapSent = false
            gridRebuildRetryCount = 0
            hashTapInProgress = false
            gridActivationInProgress = true
            debugImageSaved = false
            gridTapSent = false
            gridWaitFrames = 0
            gridActivationStableFrames = 0
            mazeReadyFrames = 0
            zoomGestureSent = false
            zoomGestureInFlight = false
            zoomGestureGeneration++
            zoomWaitFrames = 0
            zoomOriginalBoardWidth = 0
            zoomOriginalBoardHeight = 0
            zoomBaselineReacquired = false
            zoomAttempts = 0
            autoPlayStatus = "미로 로딩 감지 · 전체 화면 맞춤 준비"
            initialArrowCount = 0
            currentArrowCount = 0
            removedArrowCount = 0
            failedArrowPositions.clear()
            cachedArrows = null
            cachedDependencies = emptyList()
            cachedPathChecks = emptyList()
            cachedSolution = null
            pathRefreshNeeded = true
            gridRebuildRetryCount = 0
            stageStartedAt = 0L
            lastAnalysisDurationMs = 0L
            analysisRetryCount = 0
            overlayStatus = autoPlayStatus
            showProgressOverlay()
            stableFrames = 0
            previousStableArrows = emptyList()
            pendingTap = null
            pendingWaitFrames = 0
            tapVerificationFailures = 0
            updateNotification(autoPlayStatus)
            return START_STICKY
        }
        if (intent?.action == ACTION_AUTOPLAY_OFF) {
            autoPlayEnabled = false
            gridActivationInProgress = false
            gridAnalysisEnabled = false
            gridTapSent = false
            gridRebuildPending = false
            gridMissingFrames = 0
            gridRebuildWaitFrames = 0
            gridRebuildStableFrames = 0
            gridRebuildTapSent = false
            hashTapInProgress = false
            pendingTap = null
            pendingWaitFrames = 0
            stableFrames = 0
            updateNotification("자동 클릭 중지됨")
            return START_STICKY
        }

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
        MazeFramePipeline.resetBoardBounds()
        val metrics = DisplayMetrics()

        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager)
            .defaultDisplay.getRealMetrics(metrics)

        displayWidthPixels = metrics.widthPixels
        displayHeightPixels = metrics.heightPixels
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
                    // Process at most 30 captured frames per second. The game
                    // animation remains smooth, while avoiding a full-screen pixel
                    // conversion and board scan on every high-refresh display frame.
                    val now = System.currentTimeMillis()
                    if (now - lastPipelineFrameAt >= 33L) {
                        lastPipelineFrameAt = now
                        MazeFramePipeline.onFrame(image)
                    }

                    val count = MazeFramePipeline.framesReceived()

                    // Keep autoplay analysis aligned with the 30fps capture pipeline.
                    // Full-board arrow detection is cached; path checks refresh only after a confirmed removal.
                    if (gridActivationInProgress ||
                        (gridAnalysisEnabled && now - lastAnalysisAt >= 33L) ||
                        (awaitingNextStage && now - lastAnalysisAt >= 100L) ||
                        (!gridAnalysisEnabled && !gridActivationInProgress && !awaitingNextStage && count == 1L)) {
                        lastAnalysisAt = now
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

        val bitmap = MazeFramePipeline.latestBitmap()
        if (bitmap == null) {
            updateNotification("화면 이미지 준비 중")
            return
        }

        try {
            if (gridActivationInProgress) {
                handleGridActivation(bitmap, frameCount)
                return
            }

            if (awaitingNextStage) {
                val nextBounds = bounds
                if (nextBounds == null) return
                val nextBoard = Rect(nextBounds.left, nextBounds.top, nextBounds.width, nextBounds.height)
                val nextArrows = arrowVision.detect(bitmap, nextBoard)
                if (!nextStageGate.observe(nextArrows.size)) {
                    if (frameCount % 30L == 0L) {
                        autoPlayStatus = "다음 단계 미로 대기 · 새 화살촉 탐색 중"
                        updateNotification(autoPlayStatus)
                    }
                    return
                }
                // Discard every cached result from the completed stage before normal setup.
                awaitingNextStage = false
                nextStageGate.reset()
                gridActivationInProgress = true
                gridAnalysisEnabled = false
                autoPlayEnabled = false
                gridTapSent = false
                gridWaitFrames = 0
                gridActivationStableFrames = 0
                mazeReadyFrames = 0
                zoomGestureSent = false
                zoomGestureInFlight = false
                zoomGestureGeneration++
                zoomWaitFrames = 0
                zoomOriginalBoardWidth = 0
                zoomOriginalBoardHeight = 0
                zoomAttempts = 0
                initialArrowCount = 0
                currentArrowCount = 0
                removedArrowCount = 0
                failedArrowPositions.clear()
                cachedArrows = null
                cachedDependencies = emptyList()
                cachedPathChecks = emptyList()
                cachedSolution = null
                pathRefreshNeeded = true
                pendingTap = null
                pendingWaitFrames = 0
                pendingArrowInkBefore = 0
                stableFrames = 0
                previousStableArrows = emptyList()
                stageStartedAt = 0L
                tapVerificationFailures = 0
                analysisRetryCount = 0
                gridRebuildPending = false
                gridRebuildTapSent = false
                gridRebuildRetryCount = 0
                autoPlayStatus = "새 단계 감지 · 이전 단계 분석 초기화 · 화면 맞춤 시작"
                appendLog("다음 단계 새 미로 감지: 화살촉 ${nextArrows.size}개 · 이전 단계 캐시 전부 초기화")
                updateNotification(autoPlayStatus)
                handleGridActivation(bitmap, frameCount)
                return
            }

            if (gridAnalysisEnabled && stageStartedAt > 0L) {
                val stageElapsed = System.currentTimeMillis() - stageStartedAt
                if (stageElapsed >= 90_000L) {
                    autoPlayEnabled = false
                    gridAnalysisEnabled = false
                    gridRebuildPending = false
                    pendingTap = null
                    autoPlayStatus = "단계 시간 초과 · 전체 화살촉 제거 ${removedArrowCount}/${initialArrowCount}개 · 90초"
                    updateNotification(autoPlayStatus)
                    return
                }
            }

            if (bounds == null) {
                updateNotification(
                    "캡처 정상 · ${width}×${height} · " +
                        "프레임 ${frameCount}개 · 미로판 찾는 중"
                )
                return
            }

            val boardRect = Rect(
                bounds.left,
                bounds.top,
                bounds.width,
                bounds.height
            )

            if (gridRebuildPending) {
                // Android gesture completion is not game-level success.
                // Confirm disappearance of the actual arrowhead pixels first.
                val tappedArrow = pendingTap
                if (tappedArrow != null) {
                    val inkAfter = countArrowHeadInk(bitmap, tappedArrow, bounds)
                    val requiredDrop = maxOf(4, pendingArrowInkBefore / 3)
                    val actuallyDisappeared = pendingArrowInkBefore >= 8 &&
                        inkAfter <= pendingArrowInkBefore - requiredDrop
                    if (actuallyDisappeared) {
                        finishCachedArrowRemoval("실제 화살촉 사라짐 확인 · 제거 $removedArrowCount/$initialArrowCount")
                        // Every confirmed removal must pass the same grid
                        // completeness gate, even when some guide dots remain
                        // visible. Partial/stale grids must never authorize the
                        // next arrow tap.
                        gridRebuildPending = true
                        gridRebuildWaitFrames = 0
                        gridRebuildStableFrames = 0
                        gridMissingFrames = 0
                    } else {
                        pendingWaitFrames++
                        if (pendingWaitFrames >= 8) {
                            val inkBefore = pendingArrowInkBefore
                            val failed = tappedArrow
                            // Record this exact arrow position before clearing pending state.
                            // A dispatched gesture with unchanged head pixels must not
                            // cause the same arrow to be selected again on the fresh scan.
                            if (failed != null) {
                                val alreadyTracked = failedArrowPositions.any {
                                    it.direction == failed.direction &&
                                        kotlin.math.hypot(
                                            (it.x - failed.x).toDouble(),
                                            (it.y - failed.y).toDouble()
                                        ) <= 30.0
                                }
                                if (!alreadyTracked) failedArrowPositions.add(failed)
                                appendLog("8프레임 제거 검증 실패 화살표 보류: ${failed.direction} (${failed.x.toInt()},${failed.y.toInt()}) · 보류 ${failedArrowPositions.size}개")
                            }
                            // Gesture dispatch is not proof of game-level removal.
                            // Discard cached vision/path data and retry from a fresh frame,
                            // while excluding the failed position until another arrow clears.
                            tapVerificationFailures++
                            pendingTap = null
                            gridRebuildPending = false
                            pendingWaitFrames = 0
                            pendingArrowInkBefore = 0
                            cachedArrows = null
                            cachedDependencies = emptyList()
                            cachedPathChecks = emptyList()
                            cachedSolution = null
                            pathRefreshNeeded = true
                            stableFrames = 0
                            previousStableArrows = emptyList()
                            appendLog("화살촉 제거 검증 실패(8프레임): 삼각형 잉크 $inkBefore→$inkAfter, 실패횟수=$tapVerificationFailures")
                            if (tapVerificationFailures >= 2) {
                                autoPlayEnabled = false
                                gridAnalysisEnabled = false
                                autoPlayStatus = "터치 2회 제거 미확인 · 최신 화면 재분석 후 안전 중단 (잉크 $inkAfter)"
                            } else {
                                autoPlayEnabled = true
                                autoPlayStatus = "제거 미확인 · 캐시 폐기 · 최신 화면 재분석 후 1회 재시도 (잉크 $inkBefore→$inkAfter)"
                            }
                            updateNotification(autoPlayStatus)
                        }
                        return
                    }
                }

                val gridVisible = hasVisibleGrid(bitmap, boardRect)
                if (gridVisible) {
                    gridRebuildStableFrames++
                    gridRebuildWaitFrames = 0
                } else {
                    gridRebuildStableFrames = 0
                }

                if (gridRebuildTapSent) {
                    // A single visible frame can be a partial grid. Require
                    // the complete grid signature on three consecutive
                    // captures before resuming arrow removal.
                    if (gridRebuildStableFrames >= 3) {
                        gridRebuildPending = false
                        gridMissingFrames = 0
                        gridRebuildWaitFrames = 0
                        gridRebuildStableFrames = 0
                        gridRebuildTapSent = false
                        gridRebuildRetryCount = 0
                        autoPlayStatus = "격자 전체 생성 3프레임 확인 · 다음 화살촉 탐색"
                        appendLog("격자 재생성 완료: 연속 3프레임 확인")
                        updateNotification(autoPlayStatus)
                    } else if (!gridVisible) {
                        gridRebuildWaitFrames++
                        if (gridRebuildWaitFrames >= 2) {
                            gridRebuildTapSent = false
                            gridRebuildWaitFrames = 0
                            gridRebuildStableFrames = 0
                            gridRebuildRetryCount++
                            if (gridRebuildRetryCount >= 3) {
                                autoPlayEnabled = false
                                gridAnalysisEnabled = false
                                gridRebuildPending = false
                                autoPlayStatus = "격자 재생성 실패 · # 버튼 3회 시도 후 안전 중단"
                                updateNotification(autoPlayStatus)
                                return
                            }
                            autoPlayStatus = "격자 미확인 · # 버튼 재시도 ${gridRebuildRetryCount}/3"
                            updateNotification(autoPlayStatus)
                        }
                    } else {
                        autoPlayStatus = "격자 전체 생성 확인 중 · 안정 프레임 ${gridRebuildStableFrames}/3 · 화살촉 클릭 차단"
                        updateNotification(autoPlayStatus)
                    }
                    return
                }

                if (gridVisible) {
                    gridMissingFrames = 0
                    if (gridRebuildStableFrames >= 3) {
                        gridRebuildPending = false
                        gridRebuildWaitFrames = 0
                        gridRebuildStableFrames = 0
                        autoPlayStatus = "격자 유지 확인 · 연속 3프레임 · 다음 화살촉 탐색"
                        appendLog("기존 격자 유지 확인: 연속 3프레임")
                        updateNotification(autoPlayStatus)
                    } else {
                        autoPlayStatus = "격자 완전성 확인 중 · 안정 프레임 ${gridRebuildStableFrames}/3 · 화살촉 클릭 차단"
                        updateNotification(autoPlayStatus)
                    }
                    return
                }

                gridRebuildWaitFrames = 0
                gridMissingFrames++
                if (gridMissingFrames >= 1 && !hashTapInProgress) {
                    val center = findHashButtonCenter(bitmap)
                    val service = MazeAccessibilityService.instance
                    if (center != null && service != null) {
                        gridRebuildTapSent = true
                        hashTapInProgress = true
                        autoPlayStatus = "화살촉 제거 후 격자 사라짐 · # 버튼 재생성"
                        updateNotification(autoPlayStatus)
                        service.tap(center.first, center.second) { success ->
                            hashTapInProgress = false
                            if (!success) gridRebuildTapSent = false
                            autoPlayStatus = if (success) "격자 재생성 확인 중" else "격자 재생성 터치 실패 · 재시도"
                            updateNotification(autoPlayStatus)
                        }
                    } else {
                        autoPlayStatus = "격자 재생성 대기 · # 버튼 탐색 중"
                        updateNotification(autoPlayStatus)
                    }
                }
                return
            }

            currentAnalysisStartedAt = System.currentTimeMillis()
            val analysisStartedAt = currentAnalysisStartedAt

            // Run OpenCV full-board arrow detection once. Reuse coordinates
            // after each removal; only validate paths against the current grid.
            val cached = cachedArrows
            val arrows: List<DetectedArrow>
            val dependencies: List<ArrowDependency>
            if (cached == null) {
                arrows = arrowVision.detect(bitmap, boardRect)
                if (initialArrowCount > 0) {
                    val expectedRemaining = (initialArrowCount - removedArrowCount).coerceAtLeast(0)
                    if (!ArrowCountSafety.isPlausible(initialArrowCount, removedArrowCount, arrows.size)) {
                        // A detector count above the mathematically possible
                        // remaining count indicates duplicate/fake heads or a
                        // stale transition frame. Never let it authorize taps.
                        cachedArrows = null
                        cachedDependencies = emptyList()
                        cachedPathChecks = emptyList()
                        cachedSolution = null
                        pathRefreshNeeded = true
                        stableFrames = 0
                        previousStableArrows = emptyList()
                        autoPlayEnabled = false
                        gridAnalysisEnabled = false
                        autoPlayStatus = "화살촉 수 불일치 · 예상 $expectedRemaining / 감지 ${arrows.size} · 오클릭 방지 중단"
                        appendLog("안전 중단: 남은 화살촉 예상 $expectedRemaining, 감지 ${arrows.size}, 제거 $removedArrowCount/$initialArrowCount")
                        updateNotification(autoPlayStatus)
                        return
                    }
                }
                cachedArrows = arrows
                dependencies = TrackAnalyzer.findDependencies(
                    arrows.mapIndexed { index, arrow ->
                        ArrowNode(index, arrow.x, arrow.y, arrow.direction)
                    }, bounds.width, bounds.height
                )
                cachedDependencies = dependencies
                if (initialArrowCount == 0 && arrows.isNotEmpty()) initialArrowCount = arrows.size
            } else {
                arrows = cached
                dependencies = cachedDependencies
            }
            currentArrowCount = arrows.size
            // Recompute ray paths and the dependency solution only after an
            // actual arrow removal. Repeating board-wide scans every frame
            // wastes the stage budget without changing the answer.
            val refreshPathsNow = pathRefreshNeeded || cachedPathChecks.isEmpty()
            if (refreshPathsNow) {
                cachedPathChecks = TrackAnalyzer.analyzePaths(arrows, bitmap, bounds)
                disappearedGridPixels = countDisappearedMazePixels(bitmap, bounds)
                pathRefreshNeeded = false
            }
            val pathChecks = cachedPathChecks

            // Full-resolution PNG export is intentionally excluded from the
            // autoplay hot path. Synchronous MediaStore compression blocked
            // capture processing and could trigger repeated analysis retries.
            val up = arrows.count { it.direction == Direction.UP }
            val right = arrows.count { it.direction == Direction.RIGHT }
            val down = arrows.count { it.direction == Direction.DOWN }
            val left = arrows.count { it.direction == Direction.LEFT }

            val solution = cachedSolution ?: MazeSolver.solve(
                arrows.mapIndexed { index, arrow ->
                    ArrowNode(index, arrow.x, arrow.y, arrow.direction)
                },
                dependencies
            ).also { cachedSolution = it }

            lastAnalysisDurationMs = System.currentTimeMillis() - analysisStartedAt
            // A result taking more than five seconds may already describe a
            // stale board. Discard it and let the next ImageReader callback
            // supply a fresh frame. Stop after three consecutive slow scans
            // rather than looping indefinitely on an unsupported board layout.
            if (lastAnalysisDurationMs > 5_000L) {
                analysisRetryCount++
                cachedArrows = null
                cachedDependencies = emptyList()
                cachedPathChecks = emptyList()
                cachedSolution = null
                pathRefreshNeeded = true
                if (analysisRetryCount >= 3) {
                    autoPlayEnabled = false
                    gridAnalysisEnabled = false
                    autoPlayStatus = "분석 5초 초과 3회 · 최신 화면 재분석 실패 · 안전 중단"
                } else {
                    autoPlayStatus = "분석 5초 초과 · 최신 화면 재캡처 후 재분석 ${analysisRetryCount}/3"
                }
                updateNotification(autoPlayStatus)
                return
            }
            analysisRetryCount = 0

            if (gridAnalysisEnabled) processAutoPlay(arrows, dependencies, pathChecks, bitmap, bounds, solution)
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
                "격자 변화: 사라진 선 픽셀 $disappearedGridPixels\n" +
                "자동 화살촉 클릭: ${if (autoPlayEnabled) "켜짐" else "꺼짐"}\n" +
                "자동 처리 상태: $autoPlayStatus"

            updateNotification(message)

        } finally {
            bitmap.recycle()
        }
    }


    private fun arrowFailureKey(arrow: DetectedArrow): String =
        "${arrow.direction.name}:${(arrow.x / 8f).toInt()}:${(arrow.y / 8f).toInt()}"

    private fun countArrowHeadInk(
        bitmap: Bitmap,
        arrow: DetectedArrow,
        bounds: MazeBoardBounds
    ): Int {
        if (bitmap.isRecycled || bounds.width <= 0) return 0
        // ArrowVision's match center is the center of a small triangular
        // head template. Count only pixels inside that triangle, not the
        // surrounding square: maze walls and neighboring shafts otherwise
        // make the "head still exists" count increase after a real removal.
        val scale = (bounds.width.toFloat() / 840f).coerceIn(0.5f, 3f)
        // ArrowVision's reported center can shift a few pixels when the
        // remaining maze becomes visually dense. Use a slightly wider
        // direction-aware triangle so anti-aliased head edges are included,
        // while still excluding most of the straight shaft.
        val half = 8.4f * scale
        val cx = arrow.x
        val cy = arrow.y
        val radius = (9.5f * scale).toInt().coerceAtLeast(6)
        val left = (cx.toInt() - radius).coerceIn(0, bitmap.width - 1)
        val top = (cy.toInt() - radius).coerceIn(0, bitmap.height - 1)
        val right = (cx.toInt() + radius).coerceIn(left + 1, bitmap.width)
        val bottom = (cy.toInt() + radius).coerceIn(top + 1, bitmap.height)
        val width = right - left
        val height = bottom - top
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, left, top, width, height)
        var ink = 0
        for (py in top until bottom) {
            for (px in left until right) {
                val dx = (px + 0.5f) - cx
                val dy = (py + 0.5f) - cy
                val insideHead = when (arrow.direction) {
                    Direction.RIGHT -> dx in -half..half && kotlin.math.abs(dy) <= (dx + half) * 0.5f
                    Direction.LEFT -> dx in -half..half && kotlin.math.abs(dy) <= (half - dx) * 0.5f
                    Direction.DOWN -> dy in -half..half && kotlin.math.abs(dx) <= (dy + half) * 0.5f
                    Direction.UP -> dy in -half..half && kotlin.math.abs(dx) <= (half - dy) * 0.5f
                }
                if (!insideHead) continue
                val color = pixels[(py - top) * width + (px - left)]
                val red = Color.red(color)
                val green = Color.green(color)
                val blue = Color.blue(color)
                // Include anti-aliased navy edge pixels in the head mask.
                val darkArrow = red < 145 && green < 145 && blue < 175
                // A selected red head is still present and must not count as removed.
                val selectedRedArrow = red > 135 &&
                    red > green * 1.25 &&
                    red > blue * 1.20 &&
                    green < 165 &&
                    blue < 175
                if (darkArrow || selectedRedArrow) ink++
            }
        }
        return ink
    }

    private fun finishCachedArrowRemoval(status: String) {
        val removed = pendingTap
        if (removed != null) {
            tapVerificationFailures = 0
            val remaining = (cachedArrows ?: emptyList()).filterNot {
                it.direction == removed.direction &&
                    kotlin.math.hypot(
                        (it.x - removed.x).toDouble(),
                        (it.y - removed.y).toDouble()
                    ) <= 24.0
            }
            cachedArrows = remaining
            val board = MazeFramePipeline.lastBoardBounds
            cachedDependencies = if (board != null) {
                TrackAnalyzer.findDependencies(
                    remaining.mapIndexed { index, arrow ->
                        ArrowNode(index, arrow.x, arrow.y, arrow.direction)
                    },
                    board.width,
                    board.height
                )
            } else emptyList()
            // Rebuild the inexpensive arrow dependency graph after each
            // confirmed removal so solver IDs match the remaining arrows.
            cachedSolution = MazeSolver.solve(
                remaining.mapIndexed { index, arrow ->
                    ArrowNode(index, arrow.x, arrow.y, arrow.direction)
                },
                cachedDependencies
            )
            cachedPathChecks = emptyList()
            pathRefreshNeeded = true
            removedArrowCount++
            currentArrowCount = remaining.size
        }
        pendingTap = null
        pendingWaitFrames = 0
        gridRebuildPending = false
        gridMissingFrames = 0
        gridRebuildWaitFrames = 0
        gridRebuildTapSent = false
        stableFrames = 2
        previousStableArrows = cachedArrows ?: emptyList()
        previousDarkMask = null
        autoPlayStatus = status
        updateNotification(autoPlayStatus)
    }

    private fun handleGridActivation(bitmap: Bitmap, frameCount: Long) {
        if (!gridTapSent) {
            if (zoomGestureInFlight) return
            val bounds = MazeFramePipeline.lastBoardBounds
            if (bounds == null) {
                mazeReadyFrames = 0
                val candidate = MazeFramePipeline.candidateBoardBounds
                val stable = MazeFramePipeline.candidateBoardStableFrames
                autoPlayStatus = if (candidate != null) {
                    "미로 재탐색 중 · 후보 ${candidate.width}x${candidate.height} · 안정화 $stable/4"
                } else {
                    "미로 재탐색 중 · 후보 없음 · 화면 ${bitmap.width}x${bitmap.height}"
                }
                if (frameCount % 5L == 0L) updateNotification(autoPlayStatus)
                return
            }
            // Do not run the expensive arrow detector before zoom/grid setup.
            // Two stable board-bound frames are enough to begin the setup flow.
            // Board bounds are already locked by MazeFramePipeline after
            // multiple consistent frames. Do not require the maze to occupy
            // 45% of the phone display: compact levels would remain stuck at 0/2.
            if (bounds.width >= bitmap.width * 0.20f &&
                bounds.height >= bitmap.height * 0.20f) {
                mazeReadyFrames++
            } else {
                mazeReadyFrames = 0
            }
            if (mazeReadyFrames < 2) {
                autoPlayStatus = "미로판 확인 중 · 안정화 $mazeReadyFrames/2"
                if (frameCount % 5L == 0L) updateNotification(autoPlayStatus)
                return
            }

            // Re-evaluate a suspiciously small first lock BEFORE starting
            // another pinch attempt. Otherwise the retry branch returns early
            // and the baseline-rebase check below is skipped repeatedly.
            if (zoomAttempts > 0 && !zoomBaselineReacquired &&
                ZoomScaleVerifier.needsBaselineRebase(
                    zoomOriginalBoardWidth, zoomOriginalBoardHeight,
                    bounds.width, bounds.height
                )) {
                zoomOriginalBoardWidth = bounds.width
                zoomOriginalBoardHeight = bounds.height
                zoomBaselineReacquired = true
                zoomAttempts = 0
                zoomGestureSent = false
                zoomGestureInFlight = false
                zoomWaitFrames = 0
                appendLog("줌 기준 재보정: 재시도 전 경계 확장 감지 · 새 기준 ${zoomOriginalBoardWidth}x${zoomOriginalBoardHeight}")
                autoPlayStatus = "미로판 경계 재보정 · 새 기준으로 줌 재시작"
                updateNotification(autoPlayStatus)
                MazeFramePipeline.resetBoardBounds()
                return
            }

            if (!zoomGestureSent) {
                val accessibility = MazeAccessibilityService.instance
                if (accessibility == null) {
                    gridActivationInProgress = false
                    autoPlayEnabled = false
                    autoPlayStatus = "화면 축소 실패 · 접근성 서비스 연결 필요"
                    updateNotification(autoPlayStatus)
                    return
                }
                val cx = (bounds.left + bounds.right) / 2f
                val cy = (bounds.top + bounds.bottom) / 2f
                // Accessibility gestures require display pixels, while board
                // detection uses captured-frame pixels. Convert the pinch
                // center and span before dispatching the zoom gesture.
                val centerDisplay = mapCapturePointToDisplay(
                    cx, cy, bitmap.width, bitmap.height
                )
                if (centerDisplay == null) {
                    gridActivationInProgress = false
                    autoPlayEnabled = false
                    autoPlayStatus = "줌 아웃 중단 · 화면 좌표 변환 실패"
                    updateNotification(autoPlayStatus)
                    return
                }
                val scaleX = displayWidthPixels.toFloat() / bitmap.width.toFloat()
                val scaleY = displayHeightPixels.toFloat() / bitmap.height.toFloat()
                if (zoomAttempts == 0) {
                    zoomOriginalBoardWidth = bounds.width
                    zoomOriginalBoardHeight = bounds.height
                }
                zoomAttempts++
                zoomGestureSent = true
                zoomGestureInFlight = true
                zoomWaitFrames = 0
                zoomGestureGeneration++
                val gestureGeneration = zoomGestureGeneration
                // Moderate pinch-in: the previous 82% finger travel was too aggressive.
                val span = minOf(bounds.width * scaleX, bounds.height * scaleY) * 0.72f
                val endSpan = span * 0.48f
                appendLog("줌 기준 고정: ${zoomOriginalBoardWidth}x${zoomOriginalBoardHeight} · 시도 $zoomAttempts · 핀치 ${span.toInt()}→${endSpan.toInt()}")
                autoPlayStatus = "줌 아웃 실행 $zoomAttempts/3 · 기준 크기 유지 · 축소 확인 대기"
                updateNotification(autoPlayStatus)
                MazeFramePipeline.resetBoardBounds()
                accessibility.pinchZoomOut(
                    centerDisplay.first, centerDisplay.second, span, endSpan
                ) { success ->
                    if (gestureGeneration != zoomGestureGeneration || !gridActivationInProgress) return@pinchZoomOut
                    zoomGestureInFlight = false
                    zoomWaitFrames = 0
                    if (success) {
                        autoPlayStatus = "줌 제스처 완료 · 새 화면 크기 안정화 대기"
                    } else {
                        zoomGestureSent = false
                        autoPlayStatus = "줌 제스처 전달 실패 · 재시도 준비"
                    }
                    appendLog("줌 제스처 콜백: 성공=$success · 시도=$zoomAttempts · 기준=${zoomOriginalBoardWidth}x${zoomOriginalBoardHeight}")
                    updateNotification(autoPlayStatus)
                }
                return
            }

            // A first bounds lock can capture only a dense inner fragment of a
            // clipped board. If the post-gesture bounds suddenly grow far beyond
            // that baseline, the baseline was not the board's outer extent.
            // Rebase once and restart the zoom attempts; never interpret growth
            // as a successful zoom or allow grid/arrow actions from it.
            if (false && !zoomBaselineReacquired && ZoomScaleVerifier.needsBaselineRebase(
                    zoomOriginalBoardWidth, zoomOriginalBoardHeight,
                    bounds.width, bounds.height
                )) {
                zoomOriginalBoardWidth = bounds.width
                zoomOriginalBoardHeight = bounds.height
                zoomBaselineReacquired = true
                zoomAttempts = 0
                zoomGestureSent = false
                zoomWaitFrames = 0
                MazeFramePipeline.resetBoardBounds()
                appendLog("줌 기준 재보정: 초기 미로판 일부만 검출됨 · 새 기준 ${zoomOriginalBoardWidth}x${zoomOriginalBoardHeight} · 핀치 재시작")
                autoPlayStatus = "미로판 전체 경계 재확인 · 줌 기준 재보정"
                updateNotification(autoPlayStatus)
                return
            }

            // Do not create the grid or start arrow analysis until the newly
            // detected board is measurably smaller than the pre-zoom board.
            val zoomVerified = ZoomScaleVerifier.isVerified(
                zoomOriginalBoardWidth, zoomOriginalBoardHeight,
                bounds.width, bounds.height
            )
            if (!zoomVerified) {
                zoomWaitFrames++
                if (zoomWaitFrames == 1 || zoomWaitFrames % 3 == 0) {
                    appendLog("줌 축소 미확인: 기준 ${zoomOriginalBoardWidth}x${zoomOriginalBoardHeight}, 현재 ${bounds.width}x${bounds.height}, 대기 $zoomWaitFrames/12")
                }
                if (zoomWaitFrames >= 12) {
                    if (zoomAttempts < 3) {
                        zoomGestureSent = false
                        MazeFramePipeline.resetBoardBounds()
                        autoPlayStatus = "줌 축소 부족 · 고정 기준으로 핀치 재시도 $zoomAttempts/3"
                    } else {
                        gridActivationInProgress = false
                        autoPlayEnabled = false
                        appendLog("줌 최종 실패: 기준 ${zoomOriginalBoardWidth}x${zoomOriginalBoardHeight}, 현재 ${bounds.width}x${bounds.height} · 격자/클릭 차단")
                        autoPlayStatus = "줌 아웃 실패 · 실제 화면 축소 미확인 · 격자/클릭 중단"
                    }
                    updateNotification(autoPlayStatus)
                } else if (zoomWaitFrames % 3 == 0) {
                    autoPlayStatus = "줌 검증 $zoomWaitFrames/12 · 원본 ${zoomOriginalBoardWidth}x${zoomOriginalBoardHeight} · 현재 ${bounds.width}x${bounds.height}"
                    updateNotification(autoPlayStatus)
                }
                return
            }
            zoomWaitFrames = 0
            autoPlayStatus = "줌 아웃 확인 완료 · 격자 생성 단계 진입"
            updateNotification(autoPlayStatus)

            // Automatically create the grid after the board has been fitted.
            val hashCenter = findHashButtonCenter(bitmap)
            val accessibility = MazeAccessibilityService.instance
            if (hashCenter == null || accessibility == null) {
                autoPlayStatus = "격자 버튼 탐색 중 · 화면 오른쪽 아래 확인"
                updateNotification(autoPlayStatus)
                return
            }
            if (!hashTapInProgress) {
                val hashDisplay = mapCapturePointToDisplay(
                    hashCenter.first, hashCenter.second, bitmap.width, bitmap.height
                )
                if (hashDisplay == null) {
                    autoPlayStatus = "격자 버튼 터치 중단 · 화면 좌표 변환 실패"
                    updateNotification(autoPlayStatus)
                    return
                }
                hashTapInProgress = true
                autoPlayStatus = "# 버튼 터치 · 화면 좌표 ${hashDisplay.first.toInt()},${hashDisplay.second.toInt()}"
                updateNotification(autoPlayStatus)
                accessibility.tap(hashDisplay.first, hashDisplay.second) { success ->
                    hashTapInProgress = false
                    if (success) {
                        gridTapSent = true
                        gridWaitFrames = 0
                        autoPlayStatus = "# 버튼 터치 전달 · 격자 표시 확인 중"
                    } else {
                        autoPlayStatus = "격자 버튼 터치 실패 · 재시도 대기"
                    }
                    updateNotification(autoPlayStatus)
                }
            }
            return
        }

        gridWaitFrames++
        val activationBounds = MazeFramePipeline.lastBoardBounds
        val activationBoard = activationBounds?.let {
            Rect(it.left, it.top, it.width, it.height)
        }
        val gridDetected = activationBoard != null &&
            hasVisibleGrid(bitmap, activationBoard)
        if (gridDetected) gridActivationStableFrames++ else gridActivationStableFrames = 0

        // Never allow arrow taps after detecting only a partial guide grid.
        if (gridActivationStableFrames >= 3) {
            gridActivationInProgress = false
            gridTapSent = false
            gridActivationStableFrames = 0
            autoPlayEnabled = true
            gridAnalysisEnabled = true
            stageStartedAt = System.currentTimeMillis()
            lastAnalysisDurationMs = 0L
            analysisRetryCount = 0
            stableFrames = 0
            previousStableArrows = emptyList()
            pendingTap = null
            pendingWaitFrames = 0
            previousDarkMask = null
            previousMaskWidth = 0
            previousMaskHeight = 0
            autoPlayStatus = "격자 전체 생성 3프레임 확인 완료 · 자동 화살촉 클릭 실행 중"
            appendLog("격자 생성 확인 완료: 연속 3프레임")
            updateNotification(autoPlayStatus)
            return
        }
        if (gridWaitFrames % 15 == 0) {
            autoPlayStatus = if (gridDetected) {
                "격자 전체 생성 확인 중 · 안정 프레임 $gridActivationStableFrames/3"
            } else {
                "격자 생성 중 · 부분 격자 감지 · 화살촉 클릭 차단"
            }
            updateNotification(autoPlayStatus)
        }
        if (gridWaitFrames >= 1800) {
            gridActivationInProgress = false
            autoPlayEnabled = false
            gridAnalysisEnabled = false
            autoPlayStatus = "격자 확인 시간 초과 · # 버튼을 직접 눌러주세요"
            updateNotification(autoPlayStatus)
        }
    }

    // Compare successive maze masks. A decrease in dark maze-stroke pixels
    // is reported as a possible disappearing path; it never triggers a tap.
    private fun countDisappearedMazePixels(bitmap: Bitmap, bounds: MazeBoardBounds): Int {
        if (bounds.width <= 0 || bounds.height <= 0) return 0
        val mask = ByteArray(bounds.width * bounds.height)
        var index = 0
        for (y in bounds.top until bounds.bottom) {
            for (x in bounds.left until bounds.right) {
                val color = bitmap.getPixel(x, y)
                val r = Color.red(color)
                val g = Color.green(color)
                val b = Color.blue(color)
                mask[index++] = if (r < 125 && g < 125 && b < 165) 1 else 0
            }
        }
        val previous = previousDarkMask
        var disappeared = 0
        if (previous != null && previousMaskWidth == bounds.width && previousMaskHeight == bounds.height) {
            for (i in mask.indices) if (previous[i].toInt() == 1 && mask[i].toInt() == 0) disappeared++
        }
        previousDarkMask = mask
        previousMaskWidth = bounds.width
        previousMaskHeight = bounds.height
        return disappeared
    }

    private fun findHashButtonCenter(bitmap: Bitmap): Pair<Float, Float>? {
        val left = (bitmap.width * 0.86f).toInt()
        val top = (bitmap.height * 0.84f).toInt()
        var minX = bitmap.width
        var minY = bitmap.height
        var maxX = -1
        var maxY = -1
        var count = 0
        for (y in top until bitmap.height step 2) {
            for (x in left until bitmap.width step 2) {
                val color = bitmap.getPixel(x, y)
                val r = android.graphics.Color.red(color)
                val g = android.graphics.Color.green(color)
                val b = android.graphics.Color.blue(color)
                if (r in 150..245 && g in 150..245 && b in 185..255 &&
                    b > r + 8 && b > g + 2) {
                    minX = minOf(minX, x); maxX = maxOf(maxX, x)
                    minY = minOf(minY, y); maxY = maxOf(maxY, y)
                    count++
                }
            }
        }
        if (count < 180) return null
        val w = maxX - minX + 1
        val h = maxY - minY + 1
        if (w < bitmap.width * 0.035f || h < bitmap.height * 0.025f) return null
        if (w > bitmap.width * 0.18f || h > bitmap.height * 0.14f) return null
        if (w.toFloat() / h.toFloat() !in 0.65f..1.45f) return null
        return Pair((minX + maxX) / 2f, (minY + maxY) / 2f)
    }

    private fun hasVisibleGrid(bitmap: Bitmap, board: Rect): Boolean {
        // Restore the line-based detector that matched the game's actual
        // lavender horizontal/vertical guide-grid rendering. The dot-only
        // connected-component detector rejected these long guide lines.
        val marginX = (board.width * 0.18f).toInt().coerceAtLeast(12)
        val marginY = (board.height * 0.18f).toInt().coerceAtLeast(12)
        val left = (board.x - marginX).coerceIn(0, bitmap.width)
        val top = (board.y - marginY).coerceIn(0, bitmap.height)
        val right = (board.x + board.width + marginX).coerceIn(left, bitmap.width)
        val bottom = (board.y + board.height + marginY).coerceIn(top, bitmap.height)
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return false

        val rowHits = IntArray(height)
        val colHits = IntArray(width)
        var totalHits = 0
        for (y in 0 until height step 2) {
            for (x in 0 until width step 2) {
                val color = bitmap.getPixel(left + x, top + y)
                val r = android.graphics.Color.red(color)
                val g = android.graphics.Color.green(color)
                val b = android.graphics.Color.blue(color)
                if (r in 185..250 && g in 185..250 && b in 200..255 &&
                    b >= r + 2 && kotlin.math.abs(r - g) < 24) {
                    rowHits[y]++
                    colHits[x]++
                    totalHits++
                }
            }
        }
        val rowThreshold = (width * 0.035f).toInt().coerceAtLeast(10)
        val colThreshold = (height * 0.035f).toInt().coerceAtLeast(10)
        val activeRows = rowHits.count { it >= rowThreshold }
        val activeCols = colHits.count { it >= colThreshold }
        // A handful of leftover dots/short fragments after an arrow
        // disappears must not be mistaken for a complete regenerated grid.
        // A real board grid spans most of the board in both axes and has
        // substantially more guide pixels than the residual fragments.
        val minActiveRows = maxOf(20, (height * 0.025f).toInt())
        val minActiveCols = maxOf(20, (width * 0.025f).toInt())
        val visible = totalHits >= 5_000 &&
            activeRows >= minActiveRows &&
            activeCols >= minActiveCols
        appendLog(
            "격자 선 판정: pixels=$totalHits rows=$activeRows cols=$activeCols visible=$visible"
        )
        return visible
    }

    private fun processAutoPlay(
        arrows: List<DetectedArrow>,
        dependencies: List<ArrowDependency>,
        pathChecks: List<TrackAnalyzer.PathCheck>,
        bitmap: Bitmap,
        bounds: MazeBoardBounds,
        solution: SolveResult
    ) {
        if (!autoPlayEnabled) return

        // Fail closed: never dispatch an arrow tap while the guide grid is
        // absent or only partially rendered. Recheck visibility at the final
        // autoplay boundary so stale state cannot authorize a click.
        val activeBoard = Rect(bounds.left, bounds.top, bounds.width, bounds.height)
        if (!hasVisibleGrid(bitmap, activeBoard)) {
            autoPlayStatus = "격자 완전성 재확인 중 · 전체 격자 미확인 · 화살촉 클릭 차단"
            updateNotification(autoPlayStatus)
            return
        }

        val accessibility = MazeAccessibilityService.instance
        if (accessibility == null) {
            appendLog("자동클릭 중단: 접근성 서비스 인스턴스가 null")
            autoPlayEnabled = false
            autoPlayStatus = "자동 클릭 중단 · 접근성 서비스가 연결되지 않음"
            updateNotification(autoPlayStatus)
            return
        }

        if (stageStartedAt > 0L && System.currentTimeMillis() - stageStartedAt >= 90_000L) {
            autoPlayEnabled = false
            gridAnalysisEnabled = false
            pendingTap = null
            autoPlayStatus = "단계 시간 초과 · 전체 화살촉 제거 ${removedArrowCount}/${initialArrowCount}개 · 90초"
            updateNotification(autoPlayStatus)
            return
        }

        val previous = previousStableArrows
        if (previous === arrows) {
            // Cached detection list is unchanged; no O(n²) rematching needed.
            stableFrames++
        } else {
            // 1:1 proximity matching is only needed when the detected list changes.
            val unmatched = arrows.toMutableList()
            var matched = 0
            if (previous.isNotEmpty() && previous.size == arrows.size) {
                for (old in previous) {
                    val nearest = unmatched.indices
                        .filter { unmatched[it].direction == old.direction }
                        .minByOrNull { index ->
                            kotlin.math.hypot(
                                (unmatched[index].x - old.x).toDouble(),
                                (unmatched[index].y - old.y).toDouble()
                            )
                        }
                    if (nearest != null) {
                        val current = unmatched[nearest]
                        val distance = kotlin.math.hypot(
                            (current.x - old.x).toDouble(),
                            (current.y - old.y).toDouble()
                        )
                        if (distance <= 32.0) {
                            matched++
                            unmatched.removeAt(nearest)
                        }
                    }
                }
            }
            val sameFrame = previous.isNotEmpty() &&
                previous.size == arrows.size &&
                matched >= (arrows.size * 0.95).toInt().coerceAtLeast(arrows.size - 1)
            stableFrames = if (sameFrame) stableFrames + 1 else 1
            previousStableArrows = arrows
        }

        val pending = pendingTap
        if (pending != null) {
            val stillVisible = arrows.any {
                it.direction == pending.direction &&
                    kotlin.math.hypot(
                        (it.x - pending.x).toDouble(),
                        (it.y - pending.y).toDouble()
                    ) <= 24.0
            }
            if (!stillVisible) {
                pendingTap = null
                pendingWaitFrames = 0
                stableFrames = 0
                previousStableArrows = emptyList()
                removedArrowCount++
                // A confirmed removal changes the obstacle layout. Failed/red
                // arrows may now have an open exit path, so re-evaluate them.
                failedArrowPositions.clear()
                currentArrowCount = arrows.size
                gridRebuildPending = true
                gridMissingFrames = 0
                gridRebuildWaitFrames = 0
                gridRebuildStableFrames = 0
                gridRebuildTapSent = false
                gridRebuildRetryCount = 0
                autoPlayStatus = "화살표 제거 확인 · 격자 재생성 대기"
                updateNotification(autoPlayStatus)
                return
            }
            pendingWaitFrames++
            if (pendingWaitFrames >= 2) {
                val failed = pending
                val alreadyTracked = failedArrowPositions.any {
                    it.direction == failed.direction &&
                        kotlin.math.hypot(
                            (it.x - failed.x).toDouble(),
                            (it.y - failed.y).toDouble()
                        ) <= 30.0
                }
                if (!alreadyTracked) failedArrowPositions.add(failed)
                tapVerificationFailures++
                appendLog("제거 실패/빨간 화살촉 기록: ${failed.direction} (${failed.x.toInt()},${failed.y.toInt()}) · 위치 오차 30px 이내 재클릭 제외 · 실패 ${failedArrowPositions.size}개")
                pendingTap = null
                pendingWaitFrames = 0
                // Do not stop the whole run for one blocked arrow. Continue
                // with other independently clear arrows; retry this one only
                // after a confirmed removal changes the board.
                stableFrames = 2
                autoPlayStatus = "제거 실패 화살촉 ${failedArrowPositions.size}개 보류 · 다른 안전 후보 탐색"
                updateNotification(autoPlayStatus)
            }
            return
        }

        if (stableFrames < 2) {
            autoPlayStatus = "자동 클릭 대기 · 검출 안정화 $stableFrames/2"
            updateNotification(autoPlayStatus)
            return
        }

        if (arrows.isEmpty()) {
            autoPlayEnabled = false
            gridAnalysisEnabled = false
            if (initialArrowCount > 0 && removedArrowCount >= initialArrowCount) {
                autoPlayStatus = "단계 클리어 · 다음 단계 미로 대기"
                appendLog("단계 클리어 확인: ${removedArrowCount}/${initialArrowCount} · 다음 단계 자동 탐색 대기")
                awaitingNextStage = true
                nextStageGate.reset()
                cachedArrows = null
                cachedDependencies = emptyList()
                cachedPathChecks = emptyList()
                cachedSolution = null
                pathRefreshNeeded = true
            } else {
                autoPlayStatus = "화살표 미검출 · 화면 재확인 필요"
                awaitingNextStage = false
            }
            stageStartedAt = 0L
            updateNotification(autoPlayStatus)
            return
        }

        // Never tap an arrow solely because the approximate dependency
        // solver placed it first. A false dependency-free result can select
        // a visibly blocked arrow (the tap is delivered, but ink stays).
        // The live pixel-ray check is the safety gate for every tap.
        val clearCount = pathChecks.count { it.clear == true }
        val blockedCount = pathChecks.count { it.clear == false }
        appendLog("경로 판정 상세: 전체 ${pathChecks.size}, 통과 $clearCount, 차단 $blockedCount, 미확인 ${pathChecks.count { it.clear == null }}")
        pathChecks.sortedByDescending { it.arrow.confidence }.take(12).forEachIndexed { index, check ->
            appendLog("후보#$index ${check.arrow.direction} 좌표=${check.arrow.x.toInt()},${check.arrow.y.toInt()} 신뢰도=${"%.3f".format(check.arrow.confidence)} 통과=${check.clear} 광선끝=${check.endX.toInt()},${check.endY.toInt()}")
        }
        appendLog("경로 검사: 전체 ${pathChecks.size}, 통과 $clearCount, 차단 $blockedCount, 미확인 ${pathChecks.count { it.clear == null }}")
        // A path-safe candidate can still have an imprecise head center.
        // Try the remaining path-safe arrows before stopping the whole stage.
        // This prevents one low-ink detection from blocking every later arrow.
        val selectedCheck = pathChecks
            .asSequence()
            .filter { it.clear == true && it.arrow.confidence >= 0.58 }
            .filter { candidate ->
                failedArrowPositions.none { failed ->
                    failed.direction == candidate.arrow.direction &&
                        kotlin.math.hypot(
                            (failed.x - candidate.arrow.x).toDouble(),
                            (failed.y - candidate.arrow.y).toDouble()
                        ) <= 30.0
                }
            }
            .sortedByDescending { it.arrow.confidence }
            .firstOrNull { countArrowHeadInk(bitmap, it.arrow, bounds) >= 8 }
        val candidate = selectedCheck?.arrow
        if (selectedCheck != null) {
            appendLog("안전 후보 확정: 통과=true · 방향=${candidate?.direction} · 좌표=${candidate?.x?.toInt()},${candidate?.y?.toInt()} · 광선 시작=${selectedCheck.startX.toInt()},${selectedCheck.startY.toInt()} · 광선 끝=${selectedCheck.endX.toInt()},${selectedCheck.endY.toInt()}")
        }

        if (candidate == null) {
            val safePathCount = pathChecks.count { it.clear == true && it.arrow.confidence >= 0.58 }
            val heldFailedCount = failedArrowPositions.size
            appendLog("클릭 보류: 화살촉 픽셀 기준을 통과한 안전 후보 없음 · 안전경로 $safePathCount · 통과 $clearCount · 차단 $blockedCount")
            autoPlayStatus = if (safePathCount > 0) {
                "안전 경로는 있으나 화살촉 픽셀 부족 · 다음 화면 프레임에서 재확인"
            } else {
                "안전 후보 없음 · 통과 $clearCount / 차단 $blockedCount · 실패 보류 $heldFailedCount · 터치 보류"
            }
            updateNotification(autoPlayStatus)
            return
        }

        // Final fail-closed check immediately before calculating or dispatching
        // a touch. Do not let a solver order or stale/unknown path authorize it.
        if (selectedCheck?.clear != true ||
            pathChecks.none { it === selectedCheck && it.clear == true }) {
            appendLog("최종 안전검사 차단: 선택 경로가 현재 프레임의 통과=true 항목이 아님")
            autoPlayStatus = "최종 안전검사 실패 · 클릭 차단"
            updateNotification(autoPlayStatus)
            return
        }
        appendLog("선택 후보: 방향 ${candidate.direction}, 좌표 (${candidate.x.toInt()},${candidate.y.toInt()}), 신뢰도 ${"%.2f".format(candidate.confidence)}")
        pendingArrowInkBefore = countArrowHeadInk(bitmap, candidate, bounds)
        appendLog("클릭 전 화살촉 픽셀 수: $pendingArrowInkBefore")
        if (pendingArrowInkBefore < 8) {
            // A fresh frame may shift the detector center by a few pixels.
            // Do not permanently disable autoplay on this single-frame mismatch.
            appendLog("클릭 보류: 화살촉 픽셀 부족 ($pendingArrowInkBefore) · 다음 프레임에서 재검증")
            autoPlayStatus = "화살촉 픽셀 부족 · 새 프레임에서 재검증 중"
            updateNotification(autoPlayStatus)
            return
        }
        // ArrowVision reports the center of the triangular template box.
        // The game's hit target is the arrowhead tip, so shift a small,
        // scale-aware distance in the detected direction before dispatching.
        val headOffset = (bounds.width / 840f * 16f * 0.34f).coerceIn(3f, 10f)
        val tapX = when (candidate.direction) {
            Direction.LEFT -> candidate.x - headOffset
            Direction.RIGHT -> candidate.x + headOffset
            else -> candidate.x
        }
        val tapY = when (candidate.direction) {
            Direction.UP -> candidate.y - headOffset
            Direction.DOWN -> candidate.y + headOffset
            else -> candidate.y
        }
        val tapPoint = mapCapturePointToDisplay(
            tapX,
            tapY,
            bitmap.width,
            bitmap.height
        )
        if (tapPoint == null) {
            appendLog("클릭 중단: 좌표 변환 실패 · 캡처=${bitmap.width}x${bitmap.height} 화면=${displayWidthPixels}x${displayHeightPixels}")
            autoPlayEnabled = false
            autoPlayStatus = "터치 좌표 변환 실패 · 캡처 ${bitmap.width}×${bitmap.height} / 화면 ${displayWidthPixels}×${displayHeightPixels}"
            updateNotification(autoPlayStatus)
            return
        }

        pendingTap = candidate
        pendingWaitFrames = 0
        gridRebuildPending = true
        gridMissingFrames = 0
        gridRebuildWaitFrames = 0
        gridRebuildTapSent = false
        autoPlayStatus = "화살촉 끝점 터치 · 화면 좌표 ${tapPoint.first.toInt()},${tapPoint.second.toInt()} · 실제 제거 검증 중"
        updateNotification(autoPlayStatus)
        appendLog("터치 전송: ${tapPoint.first.toInt()},${tapPoint.second.toInt()} · 캡처좌표=${tapX.toInt()},${tapY.toInt()}")
        accessibility.tap(tapPoint.first, tapPoint.second) { success ->
            appendLog("터치 콜백: ${if (success) "dispatch 완료" else "dispatch 취소/실패"}")
            if (!success) {
                autoPlayEnabled = false
                gridAnalysisEnabled = false
                pendingTap = null
                gridRebuildPending = false
                pendingArrowInkBefore = 0
                autoPlayStatus = "자동 클릭 안전 중단 · 터치 동작 실패"
                updateNotification(autoPlayStatus)
            } else {
                autoPlayStatus = "터치 전달 완료 · 실제 화살촉 사라짐 확인 중"
                updateNotification(autoPlayStatus)
            }
        }
    }

    /**
     * ArrowVision returns coordinates in the captured bitmap's pixel space.
     * AccessibilityService.dispatchGesture expects display pixel coordinates.
     * They normally match, but map explicitly instead of relying on that
     * assumption (foldable/resolution changes can make them differ).
     */
    private fun mapCapturePointToDisplay(
        x: Float,
        y: Float,
        frameWidth: Int,
        frameHeight: Int
    ): Pair<Float, Float>? {
        if (frameWidth <= 0 || frameHeight <= 0 ||
            displayWidthPixels <= 0 || displayHeightPixels <= 0 ||
            !x.isFinite() || !y.isFinite()
        ) return null

        val mappedX = x * displayWidthPixels.toFloat() / frameWidth.toFloat()
        val mappedY = y * displayHeightPixels.toFloat() / frameHeight.toFloat()
        if (!mappedX.isFinite() || !mappedY.isFinite()) return null

        return mappedX.coerceIn(0f, (displayWidthPixels - 1).toFloat()) to
            mappedY.coerceIn(0f, (displayHeightPixels - 1).toFloat())
    }

    private fun saveDebugImage(
    source: Bitmap,
    arrows: List<DetectedArrow>,
    pathChecks: List<TrackAnalyzer.PathCheck>
): Boolean {
    val output = source.copy(Bitmap.Config.ARGB_8888, true)
        ?: throw IllegalStateException("분석 이미지 메모리 복사 실패")
    val canvas = Canvas(output)

    val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = 4f
        textSize = 24f
    }
    val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
    }
    val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    // The orange overlay is the arrowhead itself, not a synthetic grid or
    // a guessed route line. Mark every detected triangular head so the saved
    // capture makes the vision result directly auditable.
    val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 145, 0)
        style = Paint.Style.FILL
    }
    val headOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(190, 85, 0)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    val boardWidth = MazeFramePipeline.lastBoardBounds?.width ?: 840
    val headSize = (boardWidth / 840f * 16f).coerceIn(10f, 22f)

    for (check in pathChecks) {
        // Draw only decisive results. Unknown paths are intentionally omitted:
        // no gray guide lines, no synthetic grid, and no visual implication
        // that an unverified route is safe.
        val overlayColor = when (check.clear) {
            true -> Color.rgb(30, 130, 245)
            false -> Color.rgb(245, 135, 25)
            null -> continue
        }
        pathPaint.color = overlayColor
        canvas.drawLine(check.startX, check.startY, check.endX, check.endY, pathPaint)
        markerPaint.color = overlayColor
        canvas.drawCircle(check.startX, check.startY, 10f, markerPaint)
    }
    for (arrow in arrows) {
        val half = headSize * 0.62f
        val tip = headSize * 0.78f
        val triangle = android.graphics.Path()
        when (arrow.direction) {
            Direction.RIGHT -> {
                triangle.moveTo(arrow.x + tip, arrow.y)
                triangle.lineTo(arrow.x - half, arrow.y - half)
                triangle.lineTo(arrow.x - half, arrow.y + half)
            }
            Direction.LEFT -> {
                triangle.moveTo(arrow.x - tip, arrow.y)
                triangle.lineTo(arrow.x + half, arrow.y - half)
                triangle.lineTo(arrow.x + half, arrow.y + half)
            }
            Direction.UP -> {
                triangle.moveTo(arrow.x, arrow.y - tip)
                triangle.lineTo(arrow.x - half, arrow.y + half)
                triangle.lineTo(arrow.x + half, arrow.y + half)
            }
            Direction.DOWN -> {
                triangle.moveTo(arrow.x, arrow.y + tip)
                triangle.lineTo(arrow.x - half, arrow.y - half)
                triangle.lineTo(arrow.x + half, arrow.y - half)
            }
        }
        triangle.close()
        canvas.drawPath(triangle, headPaint)
        canvas.drawPath(triangle, headOutlinePaint)

        // Keep the red circle/text as a diagnostic label, but make the
        // detected triangular arrowhead unmistakably orange.
        arrowPaint.color = Color.RED
        canvas.drawCircle(arrow.x, arrow.y, 15f, arrowPaint)
        arrowPaint.style = Paint.Style.FILL
        canvas.drawText(arrow.direction.name, arrow.x + 16f, arrow.y - 16f, arrowPaint)
        arrowPaint.style = Paint.Style.STROKE
    }

    var savedUri: android.net.Uri? = null
    return try {
        val fileName = "MazeDetection_${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MazeAuto")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ) ?: throw IllegalStateException("갤러리 파일 항목 생성 실패")
        savedUri = uri

        val compressed = contentResolver.openOutputStream(uri, "w")?.use { stream ->
            output.compress(Bitmap.CompressFormat.PNG, 100, stream)
        } ?: false
        if (!compressed) throw IllegalStateException("PNG 이미지 기록 실패")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val publish = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            val updated = contentResolver.update(uri, publish, null, null)
            if (updated <= 0) throw IllegalStateException("갤러리 공개 처리 실패")
        }

        updateNotification("분석 캡처 저장 완료 · 갤러리 > 앨범 > MazeAuto")
        true
    } catch (e: Exception) {
        savedUri?.let { uri ->
            try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
        }
        updateNotification("분석 캡처 저장 실패 · ${e.javaClass.simpleName}: ${e.message}")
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

    private fun isAutoplayRunning(): Boolean =
        autoPlayEnabled || gridActivationInProgress || gridAnalysisEnabled

    private fun showProgressOverlay() {
        if (Build.VERSION.SDK_INT < 23 || !Settings.canDrawOverlays(this)) return
        if (overlayView != null) { updateProgressOverlay(overlayStatus); return }
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(10, 8, 10, 8)
                background = GradientDrawable().apply {
                    setColor(Color.argb(232, 25, 31, 44))
                    cornerRadius = 18f
                    setStroke(1, Color.argb(170, 150, 170, 210))
                }
                elevation = 10f
            }
            val header = TextView(this).apply {
                text = "MazeAuto · 진행창 (끌어서 이동)"
                setTextColor(Color.WHITE); textSize = 12f; setPadding(8, 5, 8, 8)
            }
            val status = TextView(this).apply {
                setTextColor(Color.WHITE); textSize = 11f; setPadding(8, 5, 8, 7)
            }
            val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val toggle = Button(this).apply {
                textSize = 11f; isAllCaps = false
                setOnClickListener {
                    val actionName = if (isAutoplayRunning()) ACTION_AUTOPLAY_OFF else ACTION_AUTOPLAY_ON
                    startService(Intent(this@MazeCaptureService, MazeCaptureService::class.java).apply { action = actionName })
                }
            }
            val logs = Button(this).apply {
                text = "로그"
                textSize = 11f; isAllCaps = false
                setOnClickListener { showLogDialog() }
            }
            val collapse = Button(this).apply {
                textSize = 11f; isAllCaps = false
                setOnClickListener { overlayCollapsed = !overlayCollapsed; updateProgressOverlay(overlayStatus) }
            }
            controls.addView(toggle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            controls.addView(logs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            controls.addView(collapse, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(header); root.addView(controls); root.addView(status)

            val windowType = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.START; x = 12; y = 150 }

            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragged = false
            header.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX; downY = event.rawY; startX = params.x; startY = params.y; dragged = false; true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downX).toInt(); val dy = (event.rawY - downY).toInt()
                        if (kotlin.math.abs(dx) > 6 || kotlin.math.abs(dy) > 6) dragged = true
                        if (dragged) { params.x = startX + dx; params.y = startY + dy; try { wm.updateViewLayout(root, params) } catch (_: Exception) {} }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragged) { overlayCollapsed = !overlayCollapsed; updateProgressOverlay(overlayStatus) }
                        true
                    }
                    else -> true
                }
            }
            wm.addView(root, params)
            overlayWindowManager = wm; overlayView = root; overlayStatusView = status; overlayToggleButton = toggle
            updateProgressOverlay(overlayStatus)
        } catch (_: Exception) {
            overlayView = null; overlayStatusView = null; overlayToggleButton = null; overlayWindowManager = null
        }
    }

    private fun readFullLog(): String = synchronized(logLock) {
        runCatching { openFileInput("mazeauto.log").bufferedReader().use { it.readText() } }.getOrDefault("")
    }

    private fun appendLog(message: String) {
        if (message.isBlank()) return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.KOREA).format(Date())
        synchronized(logLock) {
            runCatching {
                openFileOutput("mazeauto.log", MODE_APPEND).bufferedWriter().use {
                    it.append("[").append(stamp).append("] ").append(message).append(10.toChar())
                }
            }
        }
    }

    private fun showLogDialog() {
        if (logWindowView != null) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 12, 14, 12)
            background = GradientDrawable().apply {
                setColor(Color.rgb(25, 31, 44)); cornerRadius = 18f
                setStroke(2, Color.rgb(125, 145, 190))
            }
        }
        val header = TextView(this).apply {
            text = "MazeAuto 전체 실행 로그"; setTextColor(Color.WHITE)
            textSize = 16f; setPadding(8, 6, 8, 12)
        }
        val content = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 11f; setTextIsSelectable(true)
            setPadding(8, 8, 8, 8)
            text = readFullLog().ifBlank { "기록된 로그가 없습니다." }
        }
        val scroll = ScrollView(this).apply { addView(content); setBackgroundColor(Color.rgb(35, 42, 58)) }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val copy = Button(this).apply {
            text = "전체 복사"; isAllCaps = false
            setOnClickListener {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("MazeAuto 전체 로그", content.text))
                text = "복사 완료"
            }
        }
        val refresh = Button(this).apply {
            text = "새로고침"; isAllCaps = false
            setOnClickListener {
                content.text = readFullLog().ifBlank { "기록된 로그가 없습니다." }
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
        }
        val clear = Button(this).apply {
            text = "기록 삭제"; isAllCaps = false
            setOnClickListener {
                if (text == "기록 삭제") {
                    text = "삭제 확인"
                    header.text = "로그 전체 삭제 · 한 번 더 누르면 삭제됩니다"
                } else {
                    val result = synchronized(logLock) {
                        runCatching {
                            openFileOutput("mazeauto.log", MODE_PRIVATE).use { it.flush() }
                            true
                        }.getOrDefault(false)
                    }
                    content.text = if (result) "기록된 로그가 없습니다." else "로그 삭제 실패 · 다시 시도하세요"
                    header.text = if (result) "MazeAuto 전체 실행 로그 · 삭제 완료" else "MazeAuto 전체 실행 로그"
                    text = "기록 삭제"
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
        val close = Button(this).apply { text = "닫기"; isAllCaps = false; setOnClickListener { closeLogWindow() } }
        buttons.addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(refresh, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(clear, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(close, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(buttons)
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.94f).toInt(),
            (resources.displayMetrics.heightPixels * 0.78f).toInt(),
            type, WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }
        try {
            wm.addView(root, params); logWindowView = root
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            appendLog("전체 로그 창 열기")
        } catch (e: Exception) {
            appendLog("로그 창 열기 실패: ${e.javaClass.simpleName}: ${e.message}")
            logWindowView = null
        }
    }

    private fun closeLogWindow() {
        val view = logWindowView ?: return
        runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(view) }
        logWindowView = null
    }

    private fun updateProgressOverlay(message: String) {
        appendLog(message)
        overlayStatus = message
        val status = overlayStatusView ?: return
        val running = isAutoplayRunning()
        overlayToggleButton?.text = if (running) "자동클릭 정지" else "자동클릭 시작"
        status.visibility = View.VISIBLE
        val stageElapsed = if (stageStartedAt > 0L) System.currentTimeMillis() - stageStartedAt else 0L
        val stageSeconds = (stageElapsed / 1000.0).coerceAtMost(300.0)
        status.text = if (overlayCollapsed) {
            "${if (running) "실행 중" else "대기"} · 제거 $removedArrowCount/$initialArrowCount · 단계 ${"%.1f".format(stageSeconds)}/90초 · 분석 ${lastAnalysisDurationMs}ms"
        } else {
            "상태: ${if (running) "실행 중" else "대기"}\n" +
                "$message\n" +
                "화살표: $currentArrowCount / 시작 $initialArrowCount\n" +
                "제거 완료: $removedArrowCount\n" +
                "단계 경과: ${"%.1f".format(stageSeconds)}/90초\n" +
                "최근 분석: ${lastAnalysisDurationMs}ms (제한 5초)\n" +
                "격자: ${if (gridRebuildPending) "재생성 중" else if (gridAnalysisEnabled) "분석 중" else "준비 중"}"
        }
        val controls = overlayView?.getChildAt(1) as? LinearLayout
        (controls?.getChildAt(1) as? Button)?.text = if (overlayCollapsed) "펼치기" else "접기"
    }

    private fun removeProgressOverlay() {
        val view = overlayView ?: return
        try { overlayWindowManager?.removeView(view) } catch (_: Exception) {}
        overlayView = null; overlayStatusView = null; overlayToggleButton = null; overlayWindowManager = null
    }

    private fun updateNotification(message: String) {
        val manager =
            getSystemService(NotificationManager::class.java)

        manager.notify(7, buildNotification(message))
        if (overlayView == null && gridActivationInProgress) showProgressOverlay()
        updateProgressOverlay(message)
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
        closeLogWindow()
        removeProgressOverlay()
        releaseCapture(true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_AUTOPLAY_ON = "com.example.mazeauto.AUTOPLAY_ON"
        const val ACTION_AUTOPLAY_OFF = "com.example.mazeauto.AUTOPLAY_OFF"
    }
}