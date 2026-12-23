package com.geminiwings.app.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.geminiwings.app.data.AgentState
import kotlin.math.abs

class FloatingOverlayManager(
    private val service: AccessibilityService,
    private val onMicClicked: () -> Unit,
    private val onStopClicked: () -> Unit,
    private val onConfirmClicked: (Boolean) -> Unit,
    private val onDismissClicked: () -> Unit
) {
    private val windowManager =
        service.getSystemService(AccessibilityService.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var currentState: AgentState = AgentState.Idle
    private var isShowing = false
    private var isTempHidden = false

    fun show() {
        runOnMain {
            if (isShowing) return@runOnMain
            val view = buildRootView()
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(16)
                y = dp(140)
            }

            attachDragListener(view, params)
            rootView = view
            layoutParams = params
            renderState(view, currentState)
            view.visibility = if (isTempHidden) View.INVISIBLE else View.VISIBLE

            runCatching {
                windowManager.addView(view, params)
                isShowing = true
            }
        }
    }

    fun hide() {
        runOnMain {
            val view = rootView ?: return@runOnMain
            runCatching { windowManager.removeView(view) }
            rootView = null
            layoutParams = null
            isShowing = false
        }
    }

    fun isVisible(): Boolean = isShowing

    fun updateState(state: AgentState) {
        currentState = state
        runOnMain {
            val view = rootView ?: return@runOnMain
            renderState(view, state)
        }
    }

    fun setTemporarilyHidden(hidden: Boolean) {
        isTempHidden = hidden
        runOnMain {
            rootView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
    }

    private fun buildRootView(): LinearLayout {
        return LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            elevation = dp(10).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#E6161822"))
                setStroke(dp(1), Color.parseColor("#44818CF8"))
            }
        }
    }

    private fun renderState(container: LinearLayout, state: AgentState) {
        container.removeAllViews()
        val maxTextWidth = dp(220)

        when (state) {
            is AgentState.Idle -> {
                val row = horizontalRow()
                row.addView(pillButton("Speak", "#FF4F46E5") { onMicClicked() })
                row.addView(spacer(dp(8)))
                row.addView(closeButton { onDismissClicked() })
                container.addView(row)
            }

            is AgentState.Listening -> {
                val row = horizontalRow()
                row.addView(statusText("Listening…", "#FFA5B4FC", maxTextWidth))
                row.addView(spacer(dp(10)))
                row.addView(pillButton("CANCEL", "#FF475569") { onStopClicked() })
                container.addView(row)
            }

            is AgentState.Running -> {
                val row = horizontalRow()
                val label = "Step ${state.step}/${state.maxSteps} · ${state.status}"
                row.addView(statusText(label, "#FFE2E8F0", maxTextWidth))
                row.addView(spacer(dp(10)))
                row.addView(pillButton("STOP", "#FFDC2626") { onStopClicked() })
                container.addView(row)
            }

            is AgentState.Confirming -> {
                val promptView = TextView(service).apply {
                    text = state.prompt
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    maxWidth = dp(260)
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(2), 0, dp(2), dp(8))
                }
                val btnRow = horizontalRow()
                btnRow.addView(pillButton("CONFIRM", "#FF16A34A") { onConfirmClicked(true) })
                btnRow.addView(spacer(dp(8)))
                btnRow.addView(pillButton("CANCEL", "#FFDC2626") { onConfirmClicked(false) })
                container.addView(promptView)
                container.addView(btnRow)
            }

            is AgentState.Error -> {
                val row = horizontalRow()
                row.addView(statusText(state.message, "#FFFCA5A5", maxTextWidth))
                row.addView(spacer(dp(8)))
                row.addView(pillButton("RETRY", "#FF4F46E5") { onMicClicked() })
                row.addView(spacer(dp(6)))
                row.addView(closeButton { onDismissClicked() })
                container.addView(row)
            }
        }
    }

    private fun horizontalRow(): LinearLayout = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun statusText(content: String, colorHex: String, maxWidthPx: Int): TextView =
        TextView(service).apply {
            text = content
            setTextColor(Color.parseColor(colorHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            maxWidth = maxWidthPx
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun pillButton(label: String, bgHex: String, onClick: () -> Unit): TextView =
        TextView(service).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            setOnClickListener { onClick() }
        }

    private fun closeButton(onClick: () -> Unit): TextView =
        TextView(service).apply {
            text = "✕"
            setTextColor(Color.parseColor("#FFCBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#33FFFFFF"))
            }
            setOnClickListener { onClick() }
        }

    private fun spacer(widthPx: Int): View = View(service).apply {
        layoutParams = LinearLayout.LayoutParams(widthPx, 1)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(view: View, params: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragging = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        dragging = true
                    }
                    if (dragging) {
                        params.x = (initialX + dx).coerceAtLeast(0)
                        params.y = (initialY + dy).coerceAtLeast(0)
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> dragging
                else -> false
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            service.resources.displayMetrics
        ).toInt()
}
