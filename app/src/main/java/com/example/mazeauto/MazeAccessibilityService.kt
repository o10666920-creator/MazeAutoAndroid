
package com.example.mazeauto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

class MazeAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No event processing yet.
    }

    override fun onInterrupt() {
        instance = null
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun tap(
        x: Float,
        y: Float,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        val path = Path().apply {
            moveTo(x, y)
        }

        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(path, 0, 40)
            )
            .build()

        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(
                    gestureDescription: GestureDescription?
                ) {
                    onResult?.invoke(true)
                }

                override fun onCancelled(
                    gestureDescription: GestureDescription?
                ) {
                    onResult?.invoke(false)
                }
            },
            null
        )
        if (!accepted) onResult?.invoke(false)
    }

    fun pinchZoomOut(
        centerX: Float,
        centerY: Float,
        startSpan: Float,
        endSpan: Float,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        // Keep both fingers inside the active display and use a slower,
        // sustained inward pinch. Short gestures were intermittently accepted
        // by Accessibility but ignored by the game surface.
        val safeHalfStart = (startSpan / 2f).coerceAtLeast(1f)
        val safeHalfEnd = (endSpan / 2f).coerceAtLeast(1f)
        val first = Path().apply {
            moveTo(centerX - safeHalfStart, centerY)
            lineTo(centerX - safeHalfEnd, centerY)
        }
        val second = Path().apply {
            moveTo(centerX + safeHalfStart, centerY)
            lineTo(centerX + safeHalfEnd, centerY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(first, 0, 650))
            .addStroke(GestureDescription.StrokeDescription(second, 0, 650))
            .build()
        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onResult?.invoke(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onResult?.invoke(false)
                }
            },
            null
        )
        if (!accepted) onResult?.invoke(false)
    }

    companion object {
        @Volatile
        var instance: MazeAccessibilityService? = null
            private set
    }
}
