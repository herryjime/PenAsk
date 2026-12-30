package com.screenask.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.screenask.capture.BitmapCropper
import com.screenask.capture.PixelRect
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 全屏冻结画面 + 矩形框选覆盖层控制器：
 * - 固定使用 TYPE_ACCESSIBILITY_OVERLAY，确保完整覆盖状态栏、导航栏与挖孔屏，选区与截图 1:1 零偏移；
 * - 底层采用原生自定义 Canvas View，保证荣耀平板手写笔（TOOL_TYPE_STYLUS）低延迟与高精度落点；
 * - 松手后展示 4 个可微调拖角与智能定位的浮动操作条（确认提问 / 重选 / 全屏提问 / 取消）；
 * - 退出前必须先清空对全屏 Bitmap 的引用再由调用方 recycle()，彻底规避 OOM 与已回收图绘制崩溃。
 */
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
    private var isAttached: Boolean = false

    fun show(frozenBitmap: Bitmap) {
        if (isAttached) {
            dismissAndDetach()
        }
        val displayBounds = windowManager.maximumWindowMetrics.bounds
        val root = CropOverlayRoot(
            context = themedContext,
            frozenBitmap = frozenBitmap,
            displayWidth = displayBounds.width(),
            displayHeight = displayBounds.height()
        )
        rootView = root

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            // 始终使用无障碍悬浮层，确保全屏覆盖系统栏、零坐标偏移
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        windowManager.addView(root, params)
        isAttached = true
        registerPredictiveBackHandler(root)
    }

    /**
     * 先清空画布对全屏 Bitmap 的引用，再从 WindowManager 移除视图。
     * 调用本方法之后，上层即可安全 recycle() 全屏原图。
     */
    fun dismissAndDetach() {
        val root = rootView ?: return
        unregisterPredictiveBackHandler(root)
        root.clearBitmapReference()
        OverlayWindowHelper.safeRemoveView(windowManager, root)
        rootView = null
        isAttached = false
    }

    private fun registerPredictiveBackHandler(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback {
                onCancel()
            }
            backInvokedCallback = callback
            view.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback
            )
        }
    }

    private fun unregisterPredictiveBackHandler(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = backInvokedCallback
            if (callback != null) {
                try {
                    view.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(callback)
                } catch (_: Exception) {
                    // 忽略窗口分离后的取消注册异常
                }
            }
            backInvokedCallback = null
        }
    }

    private enum class DragMode {
        NONE,
        DRAW_NEW,
        MOVE_BOX,
        RESIZE_TL,
        RESIZE_TR,
        RESIZE_BL,
        RESIZE_BR
    }

    /**
     * 框选根容器：承载全屏画布 + 顶部提示栏 + 随选区智能定位的浮动操作条
     */
    private inner class CropOverlayRoot(
        context: Context,
        frozenBitmap: Bitmap,
        private val displayWidth: Int,
        private val displayHeight: Int
    ) : FrameLayout(context) {

        private val canvasView = CropCanvasView(context, frozenBitmap, displayWidth, displayHeight)
        private val topBar: LinearLayout
        private val actionBar: LinearLayout
        private val confirmButton: TextView

        init {
            isFocusable = true
            isFocusableInTouchMode = true
            addView(
                canvasView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )

            // 顶部轻量浮条：展示当前框选模式提示 + 快捷全屏/取消入口
            topBar = buildTopBar()
            val topInset = windowManager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
            addView(
                topBar,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = topInset + dpToPx(12f)
                }
            )

            // 选区下方浮动操作条：确认提问 / 重选 / 全屏提问 / 取消
            val (bar, confirmBtn) = buildActionBar()
            actionBar = bar
            confirmButton = confirmBtn
            actionBar.visibility = View.GONE
            addView(
                actionBar,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
            )
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                onCancel()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        fun clearBitmapReference() {
            canvasView.clearBitmapReference()
        }

        private fun buildTopBar(): LinearLayout {
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpToPx(14f), dpToPx(8f), dpToPx(10f), dpToPx(8f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(22f).toFloat()
                    setColor(Color.parseColor("#CC181C24"))
                    setStroke(dpToPx(1f), Color.parseColor("#33FFFFFF"))
                }
                elevation = dpToPx(6f).toFloat()

                addView(TextView(context).apply {
                    text = "矩形框选题目（支持手写笔）"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(0, 0, dpToPx(12f), 0)
                })

                addView(createPillButton("全屏提问", "#2E3545", Color.WHITE) {
                    triggerFullScreenCrop()
                })

                addView(View(context), LinearLayout.LayoutParams(dpToPx(6f), 1))

                addView(createPillButton("取消", "#4A252A", Color.parseColor("#FFB4AB")) {
                    onCancel()
                })
            }
        }

        private fun buildActionBar(): Pair<LinearLayout, TextView> {
            lateinit var confirmBtn: TextView
            val bar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpToPx(10f), dpToPx(8f), dpToPx(10f), dpToPx(8f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(24f).toFloat()
                    setColor(Color.parseColor("#E6181C24"))
                    setStroke(dpToPx(1f), Color.parseColor("#40FFFFFF"))
                }
                elevation = dpToPx(10f).toFloat()

                confirmBtn = createPillButton("确认提问", "#1A65F6", Color.WHITE) {
                    val mapped = canvasView.resolveSelectedBitmapRect()
                    if (mapped != null) {
                        onConfirmCrop(mapped)
                    }
                }
                addView(confirmBtn)
                addView(View(context), LinearLayout.LayoutParams(dpToPx(8f), 1))

                addView(createPillButton("重选", "#2E3545", Color.WHITE) {
                    canvasView.clearSelection()
                    hideActionBar()
                })
                addView(View(context), LinearLayout.LayoutParams(dpToPx(8f), 1))

                addView(createPillButton("全屏", "#2E3545", Color.WHITE) {
                    triggerFullScreenCrop()
                })
                addView(View(context), LinearLayout.LayoutParams(dpToPx(8f), 1))

                addView(createPillButton("取消", "#4A252A", Color.parseColor("#FFB4AB")) {
                    onCancel()
                })
            }
            return bar to confirmBtn
        }

        private fun createPillButton(
            label: String,
            bgHex: String,
            textColor: Int,
            onClick: () -> Unit
        ): TextView {
            return TextView(context).apply {
                text = label
                setTextColor(textColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setPadding(dpToPx(14f), dpToPx(7f), dpToPx(14f), dpToPx(7f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(16f).toFloat()
                    setColor(Color.parseColor(bgHex))
                }
                setOnClickListener { onClick() }
            }
        }

        private fun triggerFullScreenCrop() {
            val fullRect = canvasView.resolveFullBitmapRect()
            if (fullRect != null) {
                onConfirmCrop(fullRect)
            } else {
                onCancel()
            }
        }

        fun updateActionBarForSelection(rect: RectF, isActivelyDragging: Boolean) {
            if (isActivelyDragging || rect.width() < dpToPx(16f) || rect.height() < dpToPx(16f)) {
                hideActionBar()
                return
            }

            if (actionBar.visibility != View.VISIBLE) {
                actionBar.visibility = View.VISIBLE
            }
            actionBar.measure(
                MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(height.coerceAtLeast(1), MeasureSpec.AT_MOST)
            )
            val barW = actionBar.measuredWidth
            val barH = actionBar.measuredHeight
            val margin = dpToPx(12f)
            val navBottom = windowManager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom

            val centerX = rect.centerX().roundToInt()
            val targetX = (centerX - barW / 2)
                .coerceIn(margin, (width - barW - margin).coerceAtLeast(margin))

            // 优先放在选区下方；如果下方空间不足则放到选区上方，再不足则浮于选区底部内侧
            val bottomLimit = height - navBottom - margin
            val belowY = rect.bottom.roundToInt() + margin
            val aboveY = rect.top.roundToInt() - barH - margin
            val targetY = when {
                belowY + barH <= bottomLimit -> belowY
                aboveY >= topBar.bottom + margin -> aboveY
                else -> (rect.bottom.roundToInt() - barH - margin)
                    .coerceIn(topBar.bottom + margin, (bottomLimit - barH).coerceAtLeast(margin))
            }

            val lp = actionBar.layoutParams as LayoutParams
            lp.leftMargin = targetX
            lp.topMargin = targetY
            actionBar.layoutParams = lp
            confirmButton.isEnabled = true
        }

        fun hideActionBar() {
            if (actionBar.visibility != View.GONE) {
                actionBar.visibility = View.GONE
            }
        }

        /**
         * 全屏冻结截图与手写笔/手指框选画布
         */
        private inner class CropCanvasView(
            context: Context,
            private var bitmap: Bitmap?,
            private val physDisplayWidth: Int,
            private val physDisplayHeight: Int
        ) : View(context) {

            private val overlayScreenLoc = IntArray(2)
            private val bitmapDrawDest = RectF()
            private val selectionRect = RectF()
            private var hasSelection = false
            private var dragMode = DragMode.NONE

            private var activePointerId = MotionEvent.INVALID_POINTER_ID
            private var activeIsStylus = false
            private var preStrokeHadSelection = false
            private val preStrokeSelectionRect = RectF()
            private var anchorX = 0f
            private var anchorY = 0f
            private var lastTouchX = 0f
            private var lastTouchY = 0f
            private var pointerX = 0f
            private var pointerY = 0f
            private var showStylusCrosshair = false

            private val scrimPaint = Paint().apply {
                color = Color.parseColor("#8C000000")
                style = Paint.Style.FILL
            }

            private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#4D94FF")
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(2.2f).toFloat()
            }

            private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#55FFFFFF")
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(1f).toFloat()
            }

            private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(4f).toFloat()
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

            private val stylusRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CC4D94FF")
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(1.5f).toFloat()
            }

            private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CC181C24")
                style = Paint.Style.FILL
            }

            private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP,
                    12f,
                    resources.displayMetrics
                )
            }

            private val handleLength = dpToPx(18f).toFloat()
            private val minRectSizePx = dpToPx(24f).toFloat()

            fun clearBitmapReference() {
                bitmap = null
                invalidate()
            }

            fun clearSelection() {
                hasSelection = false
                selectionRect.setEmpty()
                dragMode = DragMode.NONE
                invalidate()
            }

            fun resolveSelectedBitmapRect(): PixelRect? {
                val bmp = bitmap ?: return null
                if (!hasSelection || bmp.isRecycled) return null
                getLocationOnScreen(overlayScreenLoc)
                return BitmapCropper.mapViewRectToBitmapRect(
                    selectionLeft = selectionRect.left,
                    selectionTop = selectionRect.top,
                    selectionRight = selectionRect.right,
                    selectionBottom = selectionRect.bottom,
                    overlayScreenX = overlayScreenLoc[0],
                    overlayScreenY = overlayScreenLoc[1],
                    displayWidth = physDisplayWidth,
                    displayHeight = physDisplayHeight,
                    bitmapWidth = bmp.width,
                    bitmapHeight = bmp.height
                )
            }

            fun resolveFullBitmapRect(): PixelRect? {
                val bmp = bitmap ?: return null
                if (bmp.isRecycled) return null
                return PixelRect(0, 0, bmp.width, bmp.height)
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val bmp = bitmap
                if (bmp == null || bmp.isRecycled) return

                // 通过 getLocationOnScreen 校准任意状态栏/挖孔偏移，保证冻结图与物理屏幕 1:1 严丝合缝
                getLocationOnScreen(overlayScreenLoc)
                val offsetX = overlayScreenLoc[0].toFloat()
                val offsetY = overlayScreenLoc[1].toFloat()
                bitmapDrawDest.set(
                    -offsetX,
                    -offsetY,
                    physDisplayWidth - offsetX,
                    physDisplayHeight - offsetY
                )
                canvas.drawBitmap(bmp, null, bitmapDrawDest, null)

                if (!hasSelection || selectionRect.isEmpty) {
                    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
                    return
                }

                // 仅在选区外绘制半透明暗化遮罩，选区内部 100% 保持原图清晰度
                canvas.save()
                canvas.clipOutRect(selectionRect)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
                canvas.restore()

                // 拖动时绘制轻量三分辅助线
                if (dragMode != DragMode.NONE) {
                    val thirdW = selectionRect.width() / 3f
                    val thirdH = selectionRect.height() / 3f
                    for (i in 1..2) {
                        val vx = selectionRect.left + thirdW * i
                        val hy = selectionRect.top + thirdH * i
                        canvas.drawLine(vx, selectionRect.top, vx, selectionRect.bottom, gridPaint)
                        canvas.drawLine(selectionRect.left, hy, selectionRect.right, hy, gridPaint)
                    }
                }

                // 选区边框
                canvas.drawRect(selectionRect, borderPaint)

                // 四个 L 形微调拖角
                drawCornerHandles(canvas, selectionRect)

                // 选区上方实时像素尺寸标签
                drawDimensionBadge(canvas)

                // 手写笔拖动时显示精细落点准星环
                if (showStylusCrosshair && dragMode != DragMode.NONE) {
                    val r = dpToPx(8f).toFloat()
                    canvas.drawCircle(pointerX, pointerY, r, stylusRingPaint)
                    canvas.drawLine(pointerX - r * 1.4f, pointerY, pointerX + r * 1.4f, pointerY, stylusRingPaint)
                    canvas.drawLine(pointerX, pointerY - r * 1.4f, pointerX, pointerY + r * 1.4f, stylusRingPaint)
                }
            }

            private fun drawCornerHandles(canvas: Canvas, r: RectF) {
                val len = min(handleLength, min(r.width(), r.height()) / 2.2f)
                // 左上
                canvas.drawLine(r.left, r.top + len, r.left, r.top, handlePaint)
                canvas.drawLine(r.left, r.top, r.left + len, r.top, handlePaint)
                // 右上
                canvas.drawLine(r.right - len, r.top, r.right, r.top, handlePaint)
                canvas.drawLine(r.right, r.top, r.right, r.top + len, handlePaint)
                // 左下
                canvas.drawLine(r.left, r.bottom - len, r.left, r.bottom, handlePaint)
                canvas.drawLine(r.left, r.bottom, r.left + len, r.bottom, handlePaint)
                // 右下
                canvas.drawLine(r.right - len, r.bottom, r.right, r.bottom, handlePaint)
                canvas.drawLine(r.right, r.bottom, r.right, r.bottom - len, handlePaint)
            }

            private fun drawDimensionBadge(canvas: Canvas) {
                val pxRect = resolveSelectedBitmapRect() ?: return
                val label = "${pxRect.width} × ${pxRect.height} px"
                val textW = badgeTextPaint.measureText(label)
                val fm = badgeTextPaint.fontMetrics
                val textH = fm.descent - fm.ascent
                val padH = dpToPx(8f).toFloat()
                val padV = dpToPx(4f).toFloat()
                val boxW = textW + padH * 2
                val boxH = textH + padV * 2

                val left = selectionRect.left.coerceIn(dpToPx(8f).toFloat(), max(dpToPx(8f).toFloat(), width - boxW - dpToPx(8f)))
                val top = if (selectionRect.top - boxH - dpToPx(6f) > topBar.bottom + dpToPx(4f)) {
                    selectionRect.top - boxH - dpToPx(6f)
                } else {
                    selectionRect.top + dpToPx(6f)
                }
                val badgeRect = RectF(left, top, left + boxW, top + boxH)
                canvas.drawRoundRect(badgeRect, dpToPx(8f).toFloat(), dpToPx(8f).toFloat(), badgeBgPaint)
                canvas.drawText(label, left + padH, top + padV - fm.ascent, badgeTextPaint)
            }

            private fun startPointerInteraction(
                x: Float,
                y: Float,
                pointerId: Int,
                isStylus: Boolean
            ) {
                activePointerId = pointerId
                activeIsStylus = isStylus
                showStylusCrosshair = isStylus
                pointerX = x
                pointerY = y
                lastTouchX = x
                lastTouchY = y

                dragMode = resolveHitMode(x, y, isStylus)
                if (dragMode == DragMode.DRAW_NEW) {
                    anchorX = x
                    anchorY = y
                    selectionRect.set(x, y, x, y)
                    hasSelection = true
                }
                hideActionBar()
                invalidate()
            }

            private fun finishActiveInteraction(isCanceled: Boolean = false) {
                val finishedMode = dragMode
                dragMode = DragMode.NONE
                activePointerId = MotionEvent.INVALID_POINTER_ID
                activeIsStylus = false
                showStylusCrosshair = false

                val isValidSelection = hasSelection &&
                    selectionRect.width() >= minRectSizePx &&
                    selectionRect.height() >= minRectSizePx

                if (!isValidSelection) {
                    clearSelection()
                    hideActionBar()
                } else if (!isCanceled && instantPopupOnRelease && finishedMode == DragMode.DRAW_NEW) {
                    val mapped = resolveSelectedBitmapRect()
                    if (mapped != null) {
                        onConfirmCrop(mapped)
                    } else {
                        updateActionBarForSelection(selectionRect, isActivelyDragging = false)
                    }
                } else {
                    updateActionBarForSelection(selectionRect, isActivelyDragging = false)
                }
                invalidate()
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        // 记录手势开始前的既有选区，若手掌先触屏后由手写笔接管可无损恢复再判定落点
                        preStrokeHadSelection = hasSelection && !selectionRect.isEmpty
                        preStrokeSelectionRect.set(selectionRect)

                        val x = event.x.coerceIn(0f, width.toFloat())
                        val y = event.y.coerceIn(0f, height.toFloat())
                        startPointerInteraction(
                            x = x,
                            y = y,
                            pointerId = event.getPointerId(0),
                            isStylus = event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
                        )
                        return true
                    }

                    MotionEvent.ACTION_POINTER_DOWN -> {
                        // 若手写笔已处于激活态，直接忽略后续碰屏的手掌/手指
                        if (activeIsStylus) return true

                        // 平板手掌先碰屏场景：当新落下的触点是手写笔时，立即让手写笔接管并丢弃手掌产生的误框
                        val idx = event.actionIndex
                        if (event.getToolType(idx) == MotionEvent.TOOL_TYPE_STYLUS) {
                            if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                                hasSelection = preStrokeHadSelection
                                selectionRect.set(preStrokeSelectionRect)
                            }
                            val x = event.getX(idx).coerceIn(0f, width.toFloat())
                            val y = event.getY(idx).coerceIn(0f, height.toFloat())
                            startPointerInteraction(
                                x = x,
                                y = y,
                                pointerId = event.getPointerId(idx),
                                isStylus = true
                            )
                        }
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val idx = event.findPointerIndex(activePointerId)
                        if (idx < 0) return true
                        val x = event.getX(idx).coerceIn(0f, width.toFloat())
                        val y = event.getY(idx).coerceIn(0f, height.toFloat())
                        pointerX = x
                        pointerY = y

                        when (dragMode) {
                            DragMode.DRAW_NEW -> {
                                selectionRect.set(
                                    min(anchorX, x),
                                    min(anchorY, y),
                                    max(anchorX, x),
                                    max(anchorY, y)
                                )
                            }

                            DragMode.MOVE_BOX -> {
                                val dx = x - lastTouchX
                                val dy = y - lastTouchY
                                val w = selectionRect.width()
                                val h = selectionRect.height()
                                val newLeft = (selectionRect.left + dx).coerceIn(0f, (width - w).coerceAtLeast(0f))
                                val newTop = (selectionRect.top + dy).coerceIn(0f, (height - h).coerceAtLeast(0f))
                                selectionRect.set(newLeft, newTop, newLeft + w, newTop + h)
                            }

                            DragMode.RESIZE_TL -> {
                                selectionRect.left = x.coerceIn(0f, selectionRect.right - minRectSizePx)
                                selectionRect.top = y.coerceIn(0f, selectionRect.bottom - minRectSizePx)
                            }

                            DragMode.RESIZE_TR -> {
                                selectionRect.right = x.coerceIn(selectionRect.left + minRectSizePx, width.toFloat())
                                selectionRect.top = y.coerceIn(0f, selectionRect.bottom - minRectSizePx)
                            }

                            DragMode.RESIZE_BL -> {
                                selectionRect.left = x.coerceIn(0f, selectionRect.right - minRectSizePx)
                                selectionRect.bottom = y.coerceIn(selectionRect.top + minRectSizePx, height.toFloat())
                            }

                            DragMode.RESIZE_BR -> {
                                selectionRect.right = x.coerceIn(selectionRect.left + minRectSizePx, width.toFloat())
                                selectionRect.bottom = y.coerceIn(selectionRect.top + minRectSizePx, height.toFloat())
                            }

                            DragMode.NONE -> Unit
                        }

                        lastTouchX = x
                        lastTouchY = y
                        invalidate()
                        return true
                    }

                    MotionEvent.ACTION_POINTER_UP -> {
                        // 手掌仍贴在屏幕上而手写笔已抬笔时，立刻结束本次框选并弹出操作条
                        val upIdx = event.actionIndex
                        if (event.getPointerId(upIdx) == activePointerId) {
                            finishActiveInteraction(isCanceled = false)
                        }
                        return true
                    }

                    MotionEvent.ACTION_UP -> {
                        // 若手写笔已在 ACTION_POINTER_UP 结束框选，后续手掌离屏不再干扰选区
                        if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                            finishActiveInteraction(isCanceled = false)
                        }
                        return true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                            finishActiveInteraction(isCanceled = true)
                        }
                        return true
                    }
                }
                return super.onTouchEvent(event)
            }

            private fun resolveHitMode(x: Float, y: Float, isStylus: Boolean): DragMode {
                if (!hasSelection || selectionRect.isEmpty) {
                    return DragMode.DRAW_NEW
                }
                // 手写笔落点更精准，命中半径比手指略收紧，避免小选区四角冲突
                val hitRadius = dpToPx(if (isStylus) 22f else 32f).toFloat()
                val candidates = listOf(
                    DragMode.RESIZE_TL to hypot(x - selectionRect.left, y - selectionRect.top),
                    DragMode.RESIZE_TR to hypot(x - selectionRect.right, y - selectionRect.top),
                    DragMode.RESIZE_BL to hypot(x - selectionRect.left, y - selectionRect.bottom),
                    DragMode.RESIZE_BR to hypot(x - selectionRect.right, y - selectionRect.bottom)
                )
                val nearest = candidates.minByOrNull { it.second }
                if (nearest != null && nearest.second <= hitRadius) {
                    return nearest.first
                }
                if (selectionRect.contains(x, y)) {
                    return DragMode.MOVE_BOX
                }
                return DragMode.DRAW_NEW
            }
        }
    }

    private fun dpToPx(dp: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            serviceContext.resources.displayMetrics
        ).roundToInt()
    }
}
