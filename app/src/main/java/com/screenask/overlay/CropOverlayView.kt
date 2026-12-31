package com.screenask.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.util.TypedValue
import android.view.*
import android.widget.*
import android.window.OnBackInvokedCallback
import com.screenask.capture.BitmapCropper
import com.screenask.capture.PixelRect
import kotlin.math.*

/** 全屏冻结画面 + 矩形框选覆盖层：1:1 零偏移、手掌先碰屏手写笔接管与 ACTION_POINTER_UP 抬笔确认 */
class CropOverlayController(
    private val serviceContext: Context,
    private val windowManager: WindowManager,
    private val instantPopupOnRelease: Boolean,
    private val onConfirmCrop: (PixelRect) -> Unit,
    private val onCancel: () -> Unit
) {
    private val themedContext = OverlayWindowHelper.createThemedContext(serviceContext)
    private var rootView: CropOverlayRoot? = null
    private var backInvokedCallback: OnBackInvokedCallback? = null
    private var isAttached = false

    fun show(frozenBitmap: Bitmap) {
        if (isAttached) dismissAndDetach()
        val b = windowManager.maximumWindowMetrics.bounds
        val root = CropOverlayRoot(themedContext, frozenBitmap, b.width(), b.height()).also { rootView = it }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        windowManager.addView(root, params)
        isAttached = true
        backInvokedCallback = OverlayWindowHelper.registerBackCallback(root, onCancel)
    }

    fun dismissAndDetach() {
        val root = rootView ?: return
        OverlayWindowHelper.unregisterBackCallback(root, backInvokedCallback); backInvokedCallback = null
        root.clearBitmapReference()
        OverlayWindowHelper.safeRemoveView(windowManager, root)
        rootView = null; isAttached = false
    }

    private enum class DragMode { NONE, DRAW_NEW, MOVE_BOX, RESIZE_TL, RESIZE_TR, RESIZE_BL, RESIZE_BR }
    private fun dp(v: Float): Int = OverlayWindowHelper.dpToPx(serviceContext, v)

    private inner class CropOverlayRoot(context: Context, frozenBitmap: Bitmap, displayW: Int, displayH: Int) : FrameLayout(context) {
        private val canvasView = CropCanvasView(context, frozenBitmap, displayW, displayH)
        private val topBar = barContainer("#CC181C24", 22f, "#33FFFFFF", 6f, 14f, 10f).apply {
            addView(TextView(context).apply {
                text = "矩形框选题目（支持手写笔）"; setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, 0, dp(12f), 0)
            })
            addView(pillButton("全屏提问", "#2E3545", Color.WHITE) { triggerFullScreenCrop() })
            addView(View(context), LinearLayout.LayoutParams(dp(6f), 1))
            addView(pillButton("取消", "#4A252A", Color.parseColor("#FFB4AB"), onCancel))
        }
        private val actionBar = barContainer("#E6181C24", 24f, "#40FFFFFF", 10f, 10f, 10f).apply {
            visibility = View.GONE
            listOf(
                Triple("确认提问", "#1A65F6", Color.WHITE) to { canvasView.resolveSelectedBitmapRect()?.let(onConfirmCrop) ?: Unit },
                Triple("重选", "#2E3545", Color.WHITE) to { canvasView.clearSelection(); hideActionBar() },
                Triple("全屏", "#2E3545", Color.WHITE) to { triggerFullScreenCrop() },
                Triple("取消", "#4A252A", Color.parseColor("#FFB4AB")) to onCancel
            ).forEachIndexed { idx, (style, click) ->
                if (idx > 0) addView(View(context), LinearLayout.LayoutParams(dp(8f), 1))
                addView(pillButton(style.first, style.second, style.third, click))
            }
        }

        init {
            isFocusable = true; isFocusableInTouchMode = true
            addView(canvasView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(topBar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = OverlayWindowHelper.systemBarInsets(windowManager).top + dp(12f)
            })
            addView(actionBar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean =
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { onCancel(); true } else super.dispatchKeyEvent(event)

        fun clearBitmapReference() = canvasView.clearBitmapReference()
        private fun triggerFullScreenCrop() = canvasView.resolveFullBitmapRect()?.let(onConfirmCrop) ?: onCancel()

        private fun barContainer(fill: String, radiusDp: Float, stroke: String, elevDp: Float, padStartDp: Float, padEndDp: Float) =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(padStartDp), dp(8f), dp(padEndDp), dp(8f))
                background = OverlayWindowHelper.roundedBg(fill, dp(radiusDp).toFloat(), dp(1f), stroke)
                elevation = dp(elevDp).toFloat()
            }

        private fun pillButton(label: String, bgHex: String, textColor: Int, onClick: () -> Unit) = TextView(context).apply {
            text = label; setTextColor(textColor); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
            background = OverlayWindowHelper.roundedBg(bgHex, dp(16f).toFloat())
            setOnClickListener { onClick() }
        }

        fun updateActionBarForSelection(rect: RectF, isActivelyDragging: Boolean) {
            if (isActivelyDragging || rect.width() < dp(16f) || rect.height() < dp(16f)) { hideActionBar(); return }
            actionBar.visibility = View.VISIBLE
            actionBar.measure(MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(height.coerceAtLeast(1), MeasureSpec.AT_MOST))
            val barW = actionBar.measuredWidth; val barH = actionBar.measuredHeight; val m = dp(12f)
            val bottomLimit = height - OverlayWindowHelper.systemBarInsets(windowManager).bottom - m
            val belowY = rect.bottom.roundToInt() + m; val aboveY = rect.top.roundToInt() - barH - m
            (actionBar.layoutParams as LayoutParams).apply {
                leftMargin = (rect.centerX().roundToInt() - barW / 2).coerceIn(m, (width - barW - m).coerceAtLeast(m))
                topMargin = when {
                    belowY + barH <= bottomLimit -> belowY
                    aboveY >= topBar.bottom + m -> aboveY
                    else -> (rect.bottom.roundToInt() - barH - m).coerceIn(topBar.bottom + m, (bottomLimit - barH).coerceAtLeast(m))
                }
                actionBar.layoutParams = this
            }
        }

        fun hideActionBar() { if (actionBar.visibility != View.GONE) actionBar.visibility = View.GONE }

        private inner class CropCanvasView(context: Context, private var bitmap: Bitmap?, private val physW: Int, private val physH: Int) : View(context) {
            private val screenLoc = IntArray(2)
            private val bitmapDest = RectF()
            private val selectionRect = RectF()
            private val preStrokeRect = RectF()
            private val badgeRect = RectF()
            private var preStrokeHadSelection = false; private var hasSelection = false; private var dragMode = DragMode.NONE
            private var activePointerId = MotionEvent.INVALID_POINTER_ID; private var activeIsStylus = false
            private var anchorX = 0f; private var anchorY = 0f; private var lastX = 0f; private var lastY = 0f
            private var pointerX = 0f; private var pointerY = 0f; private var showCrosshair = false

            private fun strokePaint(hex: String, widthDp: Float, round: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor(hex); style = Paint.Style.STROKE; strokeWidth = dp(widthDp).toFloat()
                if (round) { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
            }
            private val scrimPaint = Paint().apply { color = Color.parseColor("#8C000000"); style = Paint.Style.FILL }
            private val borderPaint = strokePaint("#4D94FF", 2.2f)
            private val gridPaint = strokePaint("#55FFFFFF", 1f)
            private val handlePaint = strokePaint("#FFFFFF", 4f, round = true)
            private val stylusPaint = strokePaint("#CC4D94FF", 1.5f)
            private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CC181C24"); style = Paint.Style.FILL }
            private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
            }
            private val handleLen = dp(18f).toFloat(); private val minRectPx = dp(24f).toFloat()

            fun clearBitmapReference() { bitmap = null; invalidate() }
            fun clearSelection() { hasSelection = false; selectionRect.setEmpty(); dragMode = DragMode.NONE; invalidate() }

            fun resolveSelectedBitmapRect(): PixelRect? {
                val bmp = bitmap?.takeIf { hasSelection && !it.isRecycled } ?: return null
                getLocationOnScreen(screenLoc)
                return BitmapCropper.mapViewRectToBitmapRect(selectionRect.left, selectionRect.top, selectionRect.right, selectionRect.bottom, screenLoc[0], screenLoc[1], physW, physH, bmp.width, bmp.height)
            }
            fun resolveFullBitmapRect(): PixelRect? = bitmap?.takeIf { !it.isRecycled }?.let { PixelRect(0, 0, it.width, it.height) }

            override fun onDraw(canvas: Canvas) {
                val bmp = bitmap?.takeIf { !it.isRecycled } ?: return
                getLocationOnScreen(screenLoc)
                bitmapDest.set(-screenLoc[0].toFloat(), -screenLoc[1].toFloat(), physW - screenLoc[0].toFloat(), physH - screenLoc[1].toFloat())
                canvas.drawBitmap(bmp, null, bitmapDest, null)
                if (!hasSelection || selectionRect.isEmpty) {
                    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
                    return
                }

                canvas.save()
                canvas.clipOutRect(selectionRect)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
                canvas.restore()
                if (dragMode != DragMode.NONE) {
                    for (i in 1..2) {
                        val vx = selectionRect.left + selectionRect.width() * i / 3f
                        val hy = selectionRect.top + selectionRect.height() * i / 3f
                        canvas.drawLine(vx, selectionRect.top, vx, selectionRect.bottom, gridPaint)
                        canvas.drawLine(selectionRect.left, hy, selectionRect.right, hy, gridPaint)
                    }
                }
                canvas.drawRect(selectionRect, borderPaint)
                val len = min(handleLen, min(selectionRect.width(), selectionRect.height()) / 2.2f)
                val r = selectionRect
                canvas.drawLine(r.left, r.top, r.left + len, r.top, handlePaint)
                canvas.drawLine(r.left, r.top, r.left, r.top + len, handlePaint)
                canvas.drawLine(r.right, r.top, r.right - len, r.top, handlePaint)
                canvas.drawLine(r.right, r.top, r.right, r.top + len, handlePaint)
                canvas.drawLine(r.left, r.bottom, r.left + len, r.bottom, handlePaint)
                canvas.drawLine(r.left, r.bottom, r.left, r.bottom - len, handlePaint)
                canvas.drawLine(r.right, r.bottom, r.right - len, r.bottom, handlePaint)
                canvas.drawLine(r.right, r.bottom, r.right, r.bottom - len, handlePaint)
                drawDimensionBadge(canvas, bmp)
                if (showCrosshair && dragMode != DragMode.NONE) {
                    val rad = dp(8f).toFloat()
                    canvas.drawCircle(pointerX, pointerY, rad, stylusPaint)
                    canvas.drawLine(pointerX - rad * 1.4f, pointerY, pointerX + rad * 1.4f, pointerY, stylusPaint)
                    canvas.drawLine(pointerX, pointerY - rad * 1.4f, pointerX, pointerY + rad * 1.4f, stylusPaint)
                }
            }

            private fun drawDimensionBadge(canvas: Canvas, bmp: Bitmap) {
                val px = BitmapCropper.mapViewRectToBitmapRect(
                    selectionRect.left, selectionRect.top, selectionRect.right, selectionRect.bottom,
                    screenLoc[0], screenLoc[1], physW, physH, bmp.width, bmp.height
                ) ?: return
                val label = "${px.width} × ${px.height} px"
                val fm = badgeTextPaint.fontMetrics
                val padH = dp(8f).toFloat()
                val padV = dp(4f).toFloat()
                val boxW = badgeTextPaint.measureText(label) + padH * 2
                val boxH = (fm.descent - fm.ascent) + padV * 2
                val left = selectionRect.left.coerceIn(dp(8f).toFloat(), max(dp(8f).toFloat(), width - boxW - dp(8f)))
                val top = (selectionRect.top - boxH - dp(6f)).let { if (it > topBar.bottom + dp(4f)) it else selectionRect.top + dp(6f) }
                badgeRect.set(left, top, left + boxW, top + boxH)
                val radius = dp(8f).toFloat()
                canvas.drawRoundRect(badgeRect, radius, radius, badgeBgPaint)
                canvas.drawText(label, left + padH, top + padV - fm.ascent, badgeTextPaint)
            }

            private fun startPointer(x: Float, y: Float, pointerId: Int, isStylus: Boolean) {
                activePointerId = pointerId; activeIsStylus = isStylus; showCrosshair = isStylus
                pointerX = x; pointerY = y; lastX = x; lastY = y
                dragMode = resolveHitMode(x, y, isStylus)
                if (dragMode == DragMode.DRAW_NEW) { anchorX = x; anchorY = y; selectionRect.set(x, y, x, y); hasSelection = true }
                hideActionBar(); invalidate()
            }

            private fun finishInteraction(isCanceled: Boolean = false) {
                val finished = dragMode; dragMode = DragMode.NONE; activePointerId = MotionEvent.INVALID_POINTER_ID
                activeIsStylus = false; showCrosshair = false
                val valid = hasSelection && selectionRect.width() >= minRectPx && selectionRect.height() >= minRectPx
                when {
                    !valid -> { clearSelection(); hideActionBar() }
                    !isCanceled && instantPopupOnRelease && finished == DragMode.DRAW_NEW ->
                        resolveSelectedBitmapRect()?.let(onConfirmCrop) ?: updateActionBarForSelection(selectionRect, false)
                    else -> updateActionBarForSelection(selectionRect, false)
                }
                invalidate()
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        preStrokeHadSelection = hasSelection && !selectionRect.isEmpty; preStrokeRect.set(selectionRect)
                        startPointer(event.x.coerceIn(0f, width.toFloat()), event.y.coerceIn(0f, height.toFloat()), event.getPointerId(0), event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS)
                        return true
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        if (activeIsStylus) return true
                        val idx = event.actionIndex
                        if (event.getToolType(idx) == MotionEvent.TOOL_TYPE_STYLUS) {
                            if (activePointerId != MotionEvent.INVALID_POINTER_ID) { hasSelection = preStrokeHadSelection; selectionRect.set(preStrokeRect) }
                            startPointer(event.getX(idx).coerceIn(0f, width.toFloat()), event.getY(idx).coerceIn(0f, height.toFloat()), event.getPointerId(idx), true)
                        }
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val idx = event.findPointerIndex(activePointerId); if (idx < 0) return true
                        val x = event.getX(idx).coerceIn(0f, width.toFloat()); val y = event.getY(idx).coerceIn(0f, height.toFloat())
                        pointerX = x; pointerY = y
                        when (dragMode) {
                            DragMode.DRAW_NEW -> selectionRect.set(min(anchorX, x), min(anchorY, y), max(anchorX, x), max(anchorY, y))
                            DragMode.MOVE_BOX -> {
                                val w = selectionRect.width(); val h = selectionRect.height()
                                val nl = (selectionRect.left + x - lastX).coerceIn(0f, (width - w).coerceAtLeast(0f))
                                val nt = (selectionRect.top + y - lastY).coerceIn(0f, (height - h).coerceAtLeast(0f))
                                selectionRect.set(nl, nt, nl + w, nt + h)
                            }
                            DragMode.RESIZE_TL -> { selectionRect.left = x.coerceIn(0f, selectionRect.right - minRectPx); selectionRect.top = y.coerceIn(0f, selectionRect.bottom - minRectPx) }
                            DragMode.RESIZE_TR -> { selectionRect.right = x.coerceIn(selectionRect.left + minRectPx, width.toFloat()); selectionRect.top = y.coerceIn(0f, selectionRect.bottom - minRectPx) }
                            DragMode.RESIZE_BL -> { selectionRect.left = x.coerceIn(0f, selectionRect.right - minRectPx); selectionRect.bottom = y.coerceIn(selectionRect.top + minRectPx, height.toFloat()) }
                            DragMode.RESIZE_BR -> { selectionRect.right = x.coerceIn(selectionRect.left + minRectPx, width.toFloat()); selectionRect.bottom = y.coerceIn(selectionRect.top + minRectPx, height.toFloat()) }
                            DragMode.NONE -> Unit
                        }
                        lastX = x; lastY = y; invalidate(); return true
                    }
                    MotionEvent.ACTION_POINTER_UP -> { if (event.getPointerId(event.actionIndex) == activePointerId) finishInteraction(); return true }
                    MotionEvent.ACTION_UP -> { if (activePointerId != MotionEvent.INVALID_POINTER_ID) finishInteraction(); return true }
                    MotionEvent.ACTION_CANCEL -> { if (activePointerId != MotionEvent.INVALID_POINTER_ID) finishInteraction(true); return true }
                }
                return super.onTouchEvent(event)
            }

            private fun resolveHitMode(x: Float, y: Float, isStylus: Boolean): DragMode {
                if (!hasSelection || selectionRect.isEmpty) return DragMode.DRAW_NEW
                val hitR = dp(if (isStylus) 22f else 32f).toFloat()
                val nearest = listOf(
                    DragMode.RESIZE_TL to hypot(x - selectionRect.left, y - selectionRect.top),
                    DragMode.RESIZE_TR to hypot(x - selectionRect.right, y - selectionRect.top),
                    DragMode.RESIZE_BL to hypot(x - selectionRect.left, y - selectionRect.bottom),
                    DragMode.RESIZE_BR to hypot(x - selectionRect.right, y - selectionRect.bottom)
                ).minByOrNull { it.second }
                return when {
                    nearest != null && nearest.second <= hitR -> nearest.first
                    selectionRect.contains(x, y) -> DragMode.MOVE_BOX
                    else -> DragMode.DRAW_NEW
                }
            }
        }
    }
}
