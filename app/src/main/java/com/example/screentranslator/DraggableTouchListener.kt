package com.example.screentranslator

import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs

class DraggableTouchListener : View.OnTouchListener {

    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var isDragging = false

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                initialX = params.x
                initialY = params.y
                initialTouchX = event.rawX
                initialTouchY = event.rawY
                isDragging = false
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - initialTouchX).toInt()
                val dy = (event.rawY - initialTouchY).toInt()

                if (!isDragging && (abs(dx) > 12 || abs(dy) > 12)) {
                    isDragging = true
                }

                if (isDragging) {
                    params.x = initialX + dx
                    params.y = initialY + dy
                    val windowManager = view.context.getSystemService(WindowManager::class.java)
                    windowManager?.updateViewLayout(view, params)
                    return true
                }
            }
        }

        return false
    }
}
