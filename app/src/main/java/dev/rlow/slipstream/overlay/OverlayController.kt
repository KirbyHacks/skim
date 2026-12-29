package dev.rlow.slipstream.overlay

import android.animation.ValueAnimator
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.DisplayMetrics
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.rlow.slipstream.Notice
import dev.rlow.slipstream.OverlayUiState
import dev.rlow.slipstream.PanelPage
import dev.rlow.slipstream.R
import dev.rlow.slipstream.SessionCoordinator
import dev.rlow.slipstream.settings.Preferences
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

class OverlayPanelRoot @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    var onBackPressed: (() -> Boolean)? = null
    var onOutsideTouch: (() -> Unit)? = null
    var maxHeight = Int.MAX_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
            MeasureSpec.makeMeasureSpec(minOf(maxHeight, MeasureSpec.getSize(heightMeasureSpec)), MeasureSpec.AT_MOST)
        } else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, height)
    }

    init {
        orientation = LinearLayout.VERTICAL
    }

    override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP &&
            !event.isCanceled && onBackPressed?.invoke() == true
        ) return true
        return super.dispatchKeyEventPreIme(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) {
                val handler = onBackPressed
                if (handler != null) {
                    handler()
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_DOWN) {
                if (onBackPressed != null) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch?.invoke()
            return true
        }
        return super.onTouchEvent(event)
    }
}

class OverlayController(
    private val appContext: Context,
    private val coordinator: SessionCoordinator,
) {
    private enum class AttachedMode { NONE, BUBBLE, PANEL }

    private class BubbleViews(
        val root: FrameLayout,
        val pill: View,
        val badge: TextView,
    )

    private class PanelViews(val root: OverlayPanelRoot) {
        val header: View = root.findViewById(R.id.headerTab)
        val back: TextView = root.findViewById(R.id.panelBack)
        val title: TextView = root.findViewById(R.id.panelTitle)
        val collapse: ImageButton = root.findViewById(R.id.panelCollapse)
        val messageList: RecyclerView = root.findViewById(R.id.messageList)
        val threadList: RecyclerView = root.findViewById(R.id.threadList)
        val emptyState: View = root.findViewById(R.id.emptyState)
        val newMessages: TextView = root.findViewById(R.id.newMessagesChip)
        val notice: TextView = root.findViewById(R.id.noticeText)
        val draftNotice: TextView = root.findViewById(R.id.draftNotice)
        val composerRow: View = root.findViewById(R.id.composerRow)
        val composerUnderline: View = root.findViewById(R.id.composerUnderline)
        val composer: EditText = root.findViewById(R.id.composerInput)
        val send: ImageButton = root.findViewById(R.id.sendButton)
        val openDiscord: TextView = root.findViewById(R.id.openDiscordButton)
        val contentContainer: View = root.findViewById(R.id.contentContainer)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = Preferences(appContext)
    private val windowContext: Context = if (Build.VERSION.SDK_INT >= 30) {
        try {
            appContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } catch (t: Throwable) {
            appContext
        }
    } else {
        appContext
    }
    private val windowManager: WindowManager = windowContext.getSystemService(WindowManager::class.java)
    private val inflater: LayoutInflater = LayoutInflater.from(windowContext)
    private val density: Float = appContext.resources.displayMetrics.density
    private val touchSlop: Int = ViewConfiguration.get(appContext).scaledTouchSlop
    private val choreographer: Choreographer = Choreographer.getInstance()
    private val imm: InputMethodManager? = appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    private val chatAdapter = ChatAdapter()
    private val threadAdapter = ThreadListAdapter { threadId -> coordinator.selectThread(threadId) }

    private var attachedMode = AttachedMode.NONE
    private var rootView: View? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var bubbleViews: BubbleViews? = null
    private var panelViews: PanelViews? = null
    private var currentState: OverlayUiState? = null
    private var composerFocused = false
    private var insetsIme = 0
    private var imeHeight = 0
    private var boundThreadId: String? = null
    private var lastReplyPending = false
    private var lastNoticeId = 0L
    private var noticeRunnable: Runnable? = null
    private var atBottom = true
    private var lastMessageId: String? = null
    private val panelPositions = arrayOfNulls<Pair<Int, Int>>(2)
    private var bubbleEntered = false
    private var panelEntered = false
    private var suppressBubbleEntrance = false
    private var lastBubbleBadgeText: String? = null
    private var bubbleSnapAnimator: ValueAnimator? = null
    private var removeButtonView: View? = null
    private var removeButtonParams: WindowManager.LayoutParams? = null
    private var ignoreOutsideUntil = 0L
    private var bubbleLongPressRunnable: Runnable? = null
    private var longPressTriggered = false
    private var panelClosing = false
    private var pendingBubbleState: OverlayUiState? = null
    private var callbacksRegistered = false
    private var globalLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var composerWatcher: TextWatcher? = null

    private var dragActive = false
    private var dragMoved = false
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
    private var dragStartX = 0
    private var dragStartY = 0
    private var dragPendingX = 0
    private var dragPendingY = 0
    private var dragFrameScheduled = false

    private var bubbleEdge = Edge.RIGHT
    private var bubbleAnchor = Preferences.DEFAULT_ANCHOR
    private var panelEdge = Edge.RIGHT
    private var panelHeightFraction = Preferences.DEFAULT_HEIGHT_PORTRAIT
    private var orientation = Preferences.ORIENTATION_PORTRAIT
    private var safeBounds = RectI(0, 0, 0, 0)
    private var screenWidth = 0
    private var screenHeight = 0

    private val dragFrameCallback = Choreographer.FrameCallback {
        dragFrameScheduled = false
        applyDragFrame()
    }

    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            if (attachedMode == AttachedMode.NONE) return
            refreshMetrics()
            if (attachedMode == AttachedMode.BUBBLE) {
                updateBubblePlacement()
            } else {
                applyPanelLayout()
            }
        }

        override fun onLowMemory() {
        }
    }

    private val bubbleAccessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    R.id.accessibility_action_move_edge,
                    windowContext.getString(R.string.action_move_edge),
                ),
            )
        }

        override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
            if (action == R.id.accessibility_action_move_edge) {
                moveBubbleToOtherEdge()
                return true
            }
            return super.performAccessibilityAction(host, action, args)
        }
    }

    fun render(state: OverlayUiState) {
        currentState = state
        if (!state.visible) {
            suppressBubbleEntrance = false
            detach()
            currentState = null
            return
        }
        if (state.expanded) {
            cancelPanelClose()
            showPanel(state)
            return
        }
        if (panelClosing) {
            pendingBubbleState = state
            return
        }
        if (attachedMode == AttachedMode.PANEL && panelViews != null) {
            animatePanelOut(state)
            return
        }
        showBubble(state)
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun showBubble(state: OverlayUiState) {
        if (attachedMode != AttachedMode.BUBBLE) {
            detach()
            attachBubble()
        }
        val views = bubbleViews ?: return
        val unread = state.unreadTotal
        if (unread <= 0) {
            views.badge.animate().cancel()
            views.badge.visibility = View.GONE
            views.badge.text = ""
            views.badge.alpha = 1f
            views.badge.scaleX = 1f
            views.badge.scaleY = 1f
            lastBubbleBadgeText = null
            views.root.contentDescription = windowContext.getString(R.string.bubble_expand)
        } else {
            views.badge.visibility = View.VISIBLE
            val badgeText = if (unread > 9) {
                windowContext.getString(R.string.badge_overflow)
            } else {
                unread.toString()
            }
            views.badge.text = badgeText
            if (lastBubbleBadgeText != badgeText) animateBadgePop(views.badge)
            lastBubbleBadgeText = badgeText
            views.root.contentDescription = windowContext.getString(R.string.bubble_expand_unread, unread)
        }
        updateBubblePlacement()
        positionRemoveButton()
        if (!bubbleEntered) {
            bubbleEntered = true
            if (suppressBubbleEntrance) {
                suppressBubbleEntrance = false
                views.root.alpha = 1f
                views.root.scaleX = 1f
                views.root.scaleY = 1f
            } else {
                animateBubbleIn()
            }
        }
    }

    private fun animateBubbleIn() {
        val views = bubbleViews ?: return
        val root = views.root
        root.animate().cancel()
        root.alpha = 0f
        root.scaleX = 0.82f
        root.scaleY = 0.82f
        root.post {
            if (attachedMode != AttachedMode.BUBBLE || root !== rootView) return@post
            root.pivotX = root.width / 2f
            root.pivotY = root.height / 2f
            root.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(OvershootInterpolator(1.4f))
                .start()
        }
    }

    private fun animateBadgePop(badge: TextView) {
        badge.animate().cancel()
        badge.alpha = 0f
        badge.scaleX = 0.65f
        badge.scaleY = 0.65f
        badge.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(190L)
            .setInterpolator(OvershootInterpolator(1.8f))
            .start()
    }

    private fun attachBubble() {
        refreshMetrics()
        val view = inflater.inflate(R.layout.overlay_bubble, null) as FrameLayout
        val pill = view.findViewById<View>(R.id.bubblePill)
        val badge = view.findViewById<TextView>(R.id.bubbleBadge)
        val views = BubbleViews(view, pill, badge)
        bubbleViews = views
        view.isClickable = true
        view.isFocusable = true
        view.accessibilityDelegate = bubbleAccessibilityDelegate
        view.setOnClickListener { coordinator.expand() }
        view.setOnTouchListener(::onDragTouch)
        val placement = OverlayGeometry.placeBubble(
            safeBounds,
            bubbleEdge,
            bubbleAnchor,
            dp(BUBBLE_WINDOW_W),
            dp(BUBBLE_WINDOW_H),
            dp(BUBBLE_MARGIN),
        )
        val params = WindowManager.LayoutParams(
            placement.width,
            placement.height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            NON_FOCUSABLE_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = placement.x
            y = placement.y
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        if (!addWindow(view, params)) return
        rootView = view
        windowParams = params
        attachedMode = AttachedMode.BUBBLE
        bubbleEntered = false
        lastBubbleBadgeText = null
        registerCallbacks()
    }

    private fun updateBubblePlacement() {
        if (attachedMode != AttachedMode.BUBBLE) return
        bubbleSnapAnimator?.cancel()
        bubbleSnapAnimator = null
        val params = windowParams ?: return
        val view = rootView ?: return
        val placement = OverlayGeometry.placeBubble(
            safeBounds,
            bubbleEdge,
            bubbleAnchor,
            dp(BUBBLE_WINDOW_W),
            dp(BUBBLE_WINDOW_H),
            dp(BUBBLE_MARGIN),
        )
        if (params.x == placement.x && params.y == placement.y &&
            params.width == placement.width && params.height == placement.height
        ) {
            positionRemoveButton()
            return
        }
        params.x = placement.x
        params.y = placement.y
        params.width = placement.width
        params.height = placement.height
        try {
            windowManager.updateViewLayout(view, params)
        } catch (t: Throwable) {
        }
        positionRemoveButton()
    }

    private fun onDragTouch(view: View, event: MotionEvent): Boolean {
        val params = windowParams ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressBubble(true)
                dragActive = true
                dragMoved = false
                longPressTriggered = false
                dragDownRawX = event.rawX
                dragDownRawY = event.rawY
                dragStartX = params.x
                dragStartY = params.y
                dragPendingX = params.x
                dragPendingY = params.y
                if (attachedMode == AttachedMode.BUBBLE) {
                    hideRemoveButton()
                    scheduleBubbleLongPress(view)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragActive) return false
                if (longPressTriggered) return true
                val dx = event.rawX - dragDownRawX
                val dy = event.rawY - dragDownRawY
                if (!dragMoved && hypot(dx.toDouble(), dy.toDouble()) > touchSlop.toDouble()) {
                    dragMoved = true
                    cancelBubbleLongPress()
                    hideRemoveButton()
                }
                if (dragMoved) {
                    if (attachedMode == AttachedMode.PANEL) {
                        val position = panelPosition(dragStartX + dx.roundToInt(), dragStartY - dy.roundToInt())
                        dragPendingX = position.first
                        dragPendingY = position.second
                    } else {
                        val margin = dp(BUBBLE_MARGIN)
                        dragPendingX = OverlayGeometry.clampBubbleX(safeBounds, dragStartX + dx.roundToInt(), params.width, margin)
                        dragPendingY = OverlayGeometry.clampBubbleY(safeBounds, dragStartY + dy.roundToInt(), params.height, margin)
                    }
                    scheduleDragFrame()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragActive) return false
                dragActive = false
                cancelBubbleLongPress()
                if (longPressTriggered) {
                    longPressTriggered = false
                    return true
                }
                if (dragMoved) {
                    applyDragFrameNow()
                    finishDrag()
                } else {
                    pressBubble(false)
                    view.performClick()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!dragActive) return false
                dragActive = false
                cancelBubbleLongPress()
                longPressTriggered = false
                pressBubble(false)
                if (dragMoved) {
                    applyDragFrameNow()
                    finishDrag()
                }
                return true
            }
        }
        return false
    }

    private fun scheduleBubbleLongPress(view: View) {
        cancelBubbleLongPress()
        val runnable = Runnable {
            bubbleLongPressRunnable = null
            if (!dragActive || dragMoved || longPressTriggered || attachedMode != AttachedMode.BUBBLE) {
                return@Runnable
            }
            longPressTriggered = true
            pressBubble(false)
            vibrate()
            showRemoveButton()
        }
        bubbleLongPressRunnable = runnable
        mainHandler.postDelayed(runnable, ViewConfiguration.getLongPressTimeout().toLong())
    }

    private fun cancelBubbleLongPress() {
        bubbleLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
        bubbleLongPressRunnable = null
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        try {
            val vibrator = appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createOneShot(35L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (t: Throwable) {
        }
    }

    private fun showRemoveButton() {
        if (removeButtonView != null) {
            positionRemoveButton()
            return
        }
        val view = inflater.inflate(R.layout.overlay_remove, null)
        view.setOnClickListener {
            hideRemoveButton()
            coordinator.setOverlayEnabled(false)
        }
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                if (SystemClock.uptimeMillis() >= ignoreOutsideUntil) hideRemoveButton()
                true
            } else {
                false
            }
        }
        val size = dp(REMOVE_BUTTON_SIZE)
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            REMOVE_BUTTON_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        if (!addRemoveWindow(view, params)) return
        removeButtonView = view
        removeButtonParams = params
        ignoreOutsideUntil = SystemClock.uptimeMillis() + 300L
        positionRemoveButton()
        view.alpha = 0f
        view.scaleX = 0.8f
        view.scaleY = 0.8f
        view.post {
            if (removeButtonView !== view) return@post
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(140L)
                .setInterpolator(OvershootInterpolator(1.6f))
                .start()
        }
    }

    private fun positionRemoveButton() {
        val view = removeButtonView ?: return
        val bubbleParams = windowParams ?: return
        val params = removeButtonParams ?: return
        val size = dp(REMOVE_BUTTON_SIZE)
        val margin = dp(BUBBLE_MARGIN)
        val gap = dp(4)
        val x = if (bubbleEdge == Edge.RIGHT) {
            bubbleParams.x - size - gap
        } else {
            bubbleParams.x + bubbleParams.width + gap
        }
        val y = bubbleParams.y + (bubbleParams.height - size) / 2
        val targetX = OverlayGeometry.clampBubbleX(safeBounds, x, size, margin)
        val targetY = OverlayGeometry.clampBubbleY(safeBounds, y, size, margin)
        if (params.x == targetX && params.y == targetY) return
        params.x = targetX
        params.y = targetY
        try {
            windowManager.updateViewLayout(view, params)
        } catch (t: Throwable) {
        }
    }

    private fun hideRemoveButton() {
        val view = removeButtonView ?: return
        removeButtonView = null
        removeButtonParams = null
        view.animate().cancel()
        view.setOnClickListener(null)
        try {
            windowManager.removeView(view)
        } catch (t: Throwable) {
        }
    }

    private fun addRemoveWindow(view: View, params: WindowManager.LayoutParams): Boolean {
        return try {
            windowManager.addView(view, params)
            true
        } catch (t: Throwable) {
            Log.e("Slipstream", "overlay remove button addView failed", t)
            try {
                windowManager.removeView(view)
            } catch (ignored: Throwable) {
            }
            false
        }
    }

    private fun pressBubble(pressed: Boolean) {
        val pill = bubbleViews?.pill ?: return
        pill.animate().cancel()
        pill.animate()
            .scaleX(if (pressed) 0.92f else 1f)
            .scaleY(if (pressed) 0.92f else 1f)
            .setDuration(if (pressed) 80L else 180L)
            .setInterpolator(if (pressed) DecelerateInterpolator(1.5f) else OvershootInterpolator(1.6f))
            .start()
    }

    private fun scheduleDragFrame() {
        if (dragFrameScheduled) return
        dragFrameScheduled = true
        choreographer.postFrameCallback(dragFrameCallback)
    }

    private fun applyDragFrameNow() {
        if (dragFrameScheduled) {
            dragFrameScheduled = false
            try {
                choreographer.removeFrameCallback(dragFrameCallback)
            } catch (t: Throwable) {
            }
        }
        applyDragFrame()
    }

    private fun applyDragFrame() {
        val params = windowParams ?: return
        val view = rootView ?: return
        if (params.x == dragPendingX && params.y == dragPendingY) return
        params.x = dragPendingX
        params.y = dragPendingY
        try {
            windowManager.updateViewLayout(view, params)
        } catch (t: Throwable) {
        }
    }

    private fun finishDrag() {
        if (attachedMode == AttachedMode.PANEL) {
            panelPositions[orientation] = dragPendingX to dragPendingY
            return
        }
        if (attachedMode != AttachedMode.BUBBLE) return
        val params = windowParams ?: return
        val view = rootView ?: return
        val margin = dp(BUBBLE_MARGIN)
        val edge = OverlayGeometry.snapEdge(safeBounds, params.x, params.width)
        val anchor = OverlayGeometry.anchorFromY(safeBounds, params.y, params.height, margin)
        bubbleEdge = edge
        bubbleAnchor = anchor
        prefs.setEdge(orientation, edge)
        prefs.setAnchor(orientation, anchor)
        val placement = OverlayGeometry.placeBubble(safeBounds, edge, anchor, params.width, params.height, margin)
        pressBubble(false)
        snapBubbleTo(placement.x, placement.y)
    }

    private fun snapBubbleTo(targetX: Int, targetY: Int) {
        val params = windowParams ?: return
        val view = rootView ?: return
        bubbleSnapAnimator?.cancel()
        val startX = params.x
        val startY = params.y
        if (startX == targetX && startY == targetY) return
        val animator = ValueAnimator.ofFloat(0f, 1f).setDuration(160L)
        animator.interpolator = DecelerateInterpolator(1.8f)
        animator.addUpdateListener {
            if (attachedMode != AttachedMode.BUBBLE || rootView !== view) return@addUpdateListener
            val fraction = it.animatedValue as Float
            params.x = (startX + (targetX - startX) * fraction).roundToInt()
            params.y = (startY + (targetY - startY) * fraction).roundToInt()
            try {
                windowManager.updateViewLayout(view, params)
            } catch (t: Throwable) {
            }
        }
        bubbleSnapAnimator = animator
        animator.start()
    }

    private fun moveBubbleToOtherEdge() {
        bubbleEdge = if (bubbleEdge == Edge.LEFT) Edge.RIGHT else Edge.LEFT
        prefs.setEdge(orientation, bubbleEdge)
        prefs.setAnchor(orientation, bubbleAnchor)
        updateBubblePlacement()
    }

    private fun showPanel(state: OverlayUiState) {
        suppressBubbleEntrance = false
        cancelPanelClose()
        hideRemoveButton()
        if (attachedMode != AttachedMode.PANEL) {
            detach()
            attachPanel()
        }
        updatePanel(state)
        if (panelViews != null && !panelEntered) {
            panelEntered = true
            animatePanelIn()
        }
    }

    private fun animatePanelOut(state: OverlayUiState) {
        val views = panelViews ?: return
        val root = views.root
        if (panelClosing) {
            pendingBubbleState = state
            return
        }
        panelClosing = true
        pendingBubbleState = state
        root.animate().cancel()
        root.pivotX = root.width / 2f
        root.pivotY = root.height.toFloat()
        root.animate()
            .alpha(0f)
            .translationY(dp(10).toFloat())
            .scaleX(0.98f)
            .scaleY(0.98f)
            .setDuration(190L)
            .setInterpolator(AccelerateInterpolator(1.6f))
            .withEndAction {
                if (!panelClosing || attachedMode != AttachedMode.PANEL || root !== rootView) return@withEndAction
                root.invalidate()
                root.postOnAnimation {
                    if (!panelClosing || root !== rootView) return@postOnAnimation
                    val next = pendingBubbleState ?: return@postOnAnimation
                    showBubble(next)
                }
            }
            .start()
    }

    private fun cancelPanelClose() {
        if (!panelClosing) return
        panelClosing = false
        pendingBubbleState = null
        val root = panelViews?.root ?: return
        root.animate().cancel()
        root.alpha = 1f
        root.translationY = 0f
        root.scaleX = 1f
        root.scaleY = 1f
    }

    private fun animatePanelIn() {
        val views = panelViews ?: return
        val root = views.root
        root.animate().cancel()
        root.alpha = 0f
        root.translationY = dp(10).toFloat()
        root.scaleX = 0.98f
        root.scaleY = 0.98f
        root.post {
            if (panelClosing || attachedMode != AttachedMode.PANEL || root !== rootView) return@post
            root.pivotX = root.width / 2f
            root.pivotY = root.height.toFloat()
            root.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(190L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
    }

    @Suppress("DEPRECATION")
    private fun attachPanel() {
        refreshMetrics()
        val root = inflater.inflate(R.layout.overlay_panel, null) as OverlayPanelRoot
        val views = PanelViews(root)
        panelViews = views
        views.header.setOnTouchListener(::onDragTouch)
        views.title.setOnTouchListener(::onDragTouch)
        views.back.setOnTouchListener(::onDragTouch)
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop && panelPositions[orientation] != null) applyPanelLayout()
        }

        views.back.setOnClickListener {
            exitComposerFocus()
            coordinator.back()
        }
        views.title.setOnClickListener {
            if (currentState?.page == PanelPage.READING) views.back.performClick()
        }
        views.collapse.setOnClickListener {
            exitComposerFocus()
            suppressBubbleEntrance = true
            coordinator.collapse()
        }
        views.openDiscord.setOnClickListener { coordinator.openDiscord() }
        views.send.setOnClickListener { submitReply() }
        views.newMessages.setOnClickListener {
            scrollToBottom()
            hideNewMessages()
            currentState?.selectedThreadId?.let { coordinator.onThreadVisible(it) }
        }
        views.composer.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) requestComposerFocus()
            false
        }
        views.composer.setOnClickListener { requestComposerFocus() }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            }

            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString() ?: ""
                val state = currentState
                val threadId = state?.selectedThreadId
                val sourceId = state?.selectedSourceId
                if (state != null && threadId != null && sourceId != null) {
                    coordinator.onDraftChanged(
                        threadId,
                        text,
                        state.session,
                        sourceId,
                        state.selectedRevision,
                    )
                }
                updateComposerState()
            }
        }
        composerWatcher = watcher
        views.composer.addTextChangedListener(watcher)

        views.messageList.layoutManager = LinearLayoutManager(windowContext, RecyclerView.VERTICAL, true)
        views.messageList.adapter = chatAdapter
        views.messageList.itemAnimator = null
        views.messageList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val wasAtBottom = atBottom
                updateAtBottom()
                if (atBottom) {
                    hideNewMessages()
                    if (!wasAtBottom) {
                        currentState?.selectedThreadId?.let { coordinator.onThreadVisible(it) }
                    }
                } else {
                    showNewMessages()
                }
            }
        })
        views.threadList.layoutManager = LinearLayoutManager(windowContext)
        views.threadList.adapter = threadAdapter
        views.threadList.itemAnimator = null

        root.onBackPressed = { handleBackKey() }
        root.onOutsideTouch = { exitComposerFocus() }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            insetsIme = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (Build.VERSION.SDK_INT >= 30 && imeHeight > 0 && !insets.isVisible(WindowInsetsCompat.Type.ime())) {
                exitComposerFocus()
            } else {
                updateKeyboardLayout()
            }
            insets
        }
        ViewCompat.setWindowInsetsAnimationCallback(root, object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onProgress(
                insets: WindowInsetsCompat,
                runningAnimations: MutableList<WindowInsetsAnimationCompat>,
            ): WindowInsetsCompat = insets

            override fun onEnd(animation: WindowInsetsAnimationCompat) {
                if (animation.typeMask and WindowInsetsCompat.Type.ime() == 0) return
                root.post {
                    if (root === rootView && composerFocused) updateKeyboardLayout()
                }
            }
        })
        val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { updateKeyboardLayout() }
        globalLayoutListener = layoutListener
        root.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)

        val params = WindowManager.LayoutParams(
            0,
            0,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            NON_FOCUSABLE_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        if (!addWindow(root, params)) return
        rootView = root
        windowParams = params
        attachedMode = AttachedMode.PANEL
        panelEntered = false
        registerCallbacks()
        applyPanelLayout()
        prefs.setEdge(orientation, panelEdge)
        prefs.setHeightFraction(orientation, panelHeightFraction)
        ViewCompat.requestApplyInsets(root)
    }

    private fun updatePanel(state: OverlayUiState) {
        val views = panelViews ?: return
        val page = state.page
        val selected = state.selectedThreadId
        val selectedThread = if (page == PanelPage.READING) {
            state.threads.firstOrNull { it.threadId == selected }
        } else {
            null
        }
        val title = when (page) {
            PanelPage.READING -> selectedThread?.title?.takeIf { it.isNotBlank() }
                ?: windowContext.getString(R.string.app_name)
            PanelPage.RECENT -> windowContext.getString(R.string.recent_chats)
            PanelPage.WAITING -> windowContext.getString(R.string.app_name)
        }
        val reading = page == PanelPage.READING
        views.root.setBackgroundColor(if (page == PanelPage.WAITING) windowContext.getColor(R.color.hud_strip) else 0)
        views.title.text = if (reading) title.removePrefix("#").trimStart().ifEmpty { title } else title
        views.title.setPaddingRelative(if (reading) 0 else dp(10), 0, dp(8), 0)
        views.title.setCompoundDrawablesRelativeWithIntrinsicBounds(if (reading) 0 else R.drawable.ic_grip, 0, 0, 0)
        views.title.isClickable = reading
        views.title.contentDescription = if (reading) "$title, " + windowContext.getString(R.string.recent_chats) else null
        if (!reading) {
            exitComposerFocus()
            chatAdapter.submit(emptyList())
        }
        if (page != PanelPage.RECENT) threadAdapter.submit(emptyList())
        views.back.visibility = if (page == PanelPage.READING) View.VISIBLE else View.GONE
        views.messageList.visibility = if (page == PanelPage.READING) View.VISIBLE else View.GONE
        views.threadList.visibility = if (page == PanelPage.RECENT) View.VISIBLE else View.GONE
        views.emptyState.visibility = if (page == PanelPage.WAITING) View.VISIBLE else View.GONE
        views.composerRow.visibility = if (page == PanelPage.READING) View.VISIBLE else View.GONE
        views.composerUnderline.visibility = if (page == PanelPage.READING) View.VISIBLE else View.GONE

        if (page == PanelPage.RECENT) {
            threadAdapter.submit(state.threads)
            boundThreadId = null
            lastMessageId = null
            hideNewMessages()
        } else if (page == PanelPage.READING && selectedThread != null) {
            val threadChanged = boundThreadId != selected
            if (threadChanged) {
                boundThreadId = selected
                lastMessageId = null
                atBottom = true
                hideNewMessages()
                setComposerText(state.draft)
            }
            val latest = selectedThread.messages.lastOrNull()?.id
            val sent = lastReplyPending && !state.replyPending && state.notice == Notice.REPLY_HANDED_OFF
            chatAdapter.submit(selectedThread.messages.asReversed())
            if (threadChanged || latest != lastMessageId || sent || atBottom) {
                hideNewMessages()
                scrollToBottom()
                postSeenIfAtBottom()
            }
            lastMessageId = latest
            val pending = state.replyPending
            if (sent) {
                setComposerText("")
            }
            lastReplyPending = pending
            views.send.visibility = if (state.replyAvailable) View.VISIBLE else View.GONE
            views.openDiscord.visibility = if (state.replyAvailable) View.GONE else View.VISIBLE
        } else {
            boundThreadId = null
            lastMessageId = null
            lastReplyPending = state.replyPending
            hideNewMessages()
            views.draftNotice.visibility = View.GONE
        }

        val noticeText = noticeText(state.notice)
        if (noticeText != null) {
            views.notice.visibility = View.VISIBLE
            views.notice.text = noticeText
            if (state.noticeId != lastNoticeId) {
                lastNoticeId = state.noticeId
                scheduleNoticeClear(state.noticeId)
            }
        } else {
            views.notice.visibility = View.GONE
            views.notice.text = ""
            cancelNoticeClear()
            lastNoticeId = state.noticeId
        }
        updateComposerState()
        applyPanelLayout()
    }

    private fun updateComposerState() {
        val views = panelViews ?: return
        val state = currentState ?: return
        if (state.page != PanelPage.READING) return
        val hasText = views.composer.text?.isNotBlank() == true
        val enabled = state.replyAvailable && !state.replyPending && hasText
        views.send.isEnabled = enabled
        val targetAlpha = if (enabled) 1f else 0.35f
        if (kotlin.math.abs(views.send.alpha - targetAlpha) > 0.01f) {
            views.send.animate().alpha(targetAlpha).setDuration(120L).start()
        }
        views.draftNotice.text = windowContext.getString(
            if (state.draftStale) R.string.draft_stale else R.string.draft_kept,
        )
        views.draftNotice.visibility = if ((!state.replyAvailable || state.draftStale) && hasText) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun setComposerText(text: String) {
        val views = panelViews ?: return
        if (views.composer.text?.toString() == text) return
        views.composer.setText(text)
        views.composer.setSelection(views.composer.text?.length ?: 0)
    }

    private fun scrollToBottom() {
        val views = panelViews ?: return
        val count = chatAdapter.itemCount
        if (count <= 0) return
        views.messageList.stopScroll()
        (views.messageList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(0, 0)
        atBottom = true
    }

    private fun updateAtBottom() {
        val views = panelViews ?: return
        atBottom = !views.messageList.canScrollVertically(1)
    }

    private fun postSeenIfAtBottom() {
        val views = panelViews ?: return
        val threadId = currentState?.selectedThreadId ?: return
        views.messageList.post {
            if (attachedMode != AttachedMode.PANEL) return@post
            updateAtBottom()
            if (atBottom) coordinator.onThreadVisible(threadId)
        }
    }

    private fun showNewMessages() {
        val views = panelViews ?: return
        val chip = views.newMessages
        chip.animate().cancel()
        chip.alpha = 1f
        chip.translationY = 0f
        chip.visibility = View.VISIBLE
    }

    private fun hideNewMessages() {
        val views = panelViews ?: return
        val chip = views.newMessages
        chip.animate().cancel()
        chip.alpha = 1f
        chip.translationY = 0f
        chip.visibility = View.GONE
    }

    private fun submitReply() {
        val views = panelViews ?: return
        val state = currentState ?: return
        if (state.page != PanelPage.READING) return
        if (!state.replyAvailable || state.replyPending) return
        val threadId = state.selectedThreadId ?: return
        val sourceId = state.selectedSourceId ?: return
        val text = views.composer.text?.toString() ?: return
        if (text.isBlank()) return
        scrollToBottom()
        coordinator.sendReply(
            text,
            state.session,
            threadId,
            sourceId,
            state.selectedRevision,
            state.draftVersion,
        )
    }

    private fun requestComposerFocus() {
        if (attachedMode != AttachedMode.PANEL) return
        val views = panelViews ?: return
        val root = rootView ?: return
        val params = windowParams ?: return
        if (currentState?.page != PanelPage.READING) return
        if (!composerFocused) {
            composerFocused = true
            params.flags = FOCUSED_FLAGS
            try {
                windowManager.updateViewLayout(root, params)
            } catch (t: Throwable) {
            }
        }
        views.composer.post {
            if (attachedMode != AttachedMode.PANEL || !composerFocused) return@post
            views.composer.requestFocus()
            try {
                imm?.showSoftInput(views.composer, InputMethodManager.SHOW_IMPLICIT)
            } catch (t: Throwable) {
            }
        }
        views.composer.postDelayed({
            if (attachedMode != AttachedMode.PANEL || !composerFocused) return@postDelayed
            if (views.composer.hasFocus()) {
                try {
                    imm?.showSoftInput(views.composer, InputMethodManager.SHOW_IMPLICIT)
                } catch (t: Throwable) {
                }
            }
        }, 150L)
    }

    private fun exitComposerFocus() {
        if (!composerFocused) return
        composerFocused = false
        val views = panelViews
        val root = rootView
        val params = windowParams
        if (views != null) {
            try {
                imm?.hideSoftInputFromWindow(views.composer.windowToken, 0)
            } catch (t: Throwable) {
            }
            views.composer.clearFocus()
        }
        if (root != null && params != null && attachedMode == AttachedMode.PANEL) {
            params.flags = NON_FOCUSABLE_FLAGS
            try {
                windowManager.updateViewLayout(root, params)
            } catch (t: Throwable) {
            }
        }
        insetsIme = 0
        imeHeight = 0
        applyPanelLayout()
    }

    private fun handleBackKey(): Boolean {
        if (attachedMode != AttachedMode.PANEL) return false
        if (composerFocused) {
            exitComposerFocus()
            return true
        }
        if (currentState?.page != PanelPage.READING) {
            suppressBubbleEntrance = true
            coordinator.back()
            return true
        }
        coordinator.back()
        return true
    }

    private fun noticeText(notice: Notice): String? = when (notice) {
        Notice.NONE -> null
        Notice.REPLY_HANDED_OFF -> null
        Notice.REPLY_UNAVAILABLE -> windowContext.getString(R.string.notice_reply_unavailable)
        Notice.REPLY_FAILED -> windowContext.getString(R.string.notice_reply_failed)
        Notice.DISCORD_UNAVAILABLE -> windowContext.getString(R.string.notice_discord_unavailable)
    }

    private fun scheduleNoticeClear(id: Long) {
        cancelNoticeClear()
        val runnable = Runnable { coordinator.clearNotice(id) }
        noticeRunnable = runnable
        mainHandler.postDelayed(runnable, NOTICE_DURATION_MS)
    }

    private fun cancelNoticeClear() {
        noticeRunnable?.let { mainHandler.removeCallbacks(it) }
        noticeRunnable = null
    }

    @Suppress("DEPRECATION")
    private fun refreshMetrics() {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windowManager.currentWindowMetrics
            screenWidth = metrics.bounds.width()
            screenHeight = metrics.bounds.height()
        } else {
            val display = windowManager.defaultDisplay
            val real = DisplayMetrics()
            display.getRealMetrics(real)
            screenWidth = real.widthPixels
            screenHeight = real.heightPixels
        }
        orientation = OverlayGeometry.orientationFor(screenWidth, screenHeight)
        bubbleEdge = prefs.edge(orientation)
        bubbleAnchor = prefs.anchor(orientation)
        panelEdge = prefs.edge(orientation)
        panelHeightFraction = prefs.heightFraction(orientation)
        safeBounds = computeSafeBounds()
    }

    @Suppress("DEPRECATION")
    private fun computeSafeBounds(): RectI {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            val imeBottom = if (attachedMode == AttachedMode.PANEL) imeHeight else ime.bottom
            return OverlayGeometry.safeBounds(
                bounds.right,
                bounds.bottom,
                bounds.left + bars.left,
                bounds.top + bars.top,
                bars.right,
                max(bars.bottom, imeBottom),
            )
        }
        val display = windowManager.defaultDisplay
        val cutout = display.cutout
        val res = appContext.resources
        val statusBar = dimen(res, "status_bar_height", 0)
        val navBar = if (screenWidth > screenHeight) {
            dimen(res, "navigation_bar_height_landscape", dimen(res, "navigation_bar_height", 0))
        } else {
            dimen(res, "navigation_bar_height", 0)
        }
        val left = cutout?.safeInsetLeft ?: 0
        val top = max(cutout?.safeInsetTop ?: 0, statusBar)
        val right = cutout?.safeInsetRight ?: 0
        val bottom = maxOf(cutout?.safeInsetBottom ?: 0, navBar, imeHeight)
        return OverlayGeometry.safeBounds(screenWidth, screenHeight, left, top, right, bottom)
    }

    @Suppress("DiscouragedApi")
    private fun dimen(res: Resources, name: String, default: Int): Int {
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id != 0) res.getDimensionPixelSize(id) else default
    }

    private fun updateKeyboardLayout() {
        if (attachedMode != AttachedMode.PANEL || !composerFocused) return
        val next = if (Build.VERSION.SDK_INT >= 30) {
            val insets = windowManager.currentWindowMetrics.windowInsets
            insets.getInsets(WindowInsets.Type.ime()).bottom
        } else {
            max(insetsIme, fallbackImeHeight())
        }
        if (imeHeight == next) return
        imeHeight = next
        if (next == 0) exitComposerFocus() else applyPanelLayout()
    }

    private fun fallbackImeHeight(): Int {
        val root = rootView ?: return 0
        if (screenHeight <= 0) return 0
        val rect = Rect()
        try {
            root.getWindowVisibleDisplayFrame(rect)
        } catch (t: Throwable) {
            return 0
        }
        val hidden = screenHeight - rect.bottom
        return if (hidden > dp(120)) hidden else 0
    }

    private fun panelPosition(x: Int, bottomOffset: Int): Pair<Int, Int> {
        val margin = panelMargin()
        val width = windowParams?.width ?: 0
        val height = rootView?.height ?: 0
        val minY = screenHeight - safeBounds.bottom + margin
        val maxY = screenHeight - safeBounds.top - height - margin
        return OverlayGeometry.clampBubbleX(safeBounds, x, width, margin) to
            bottomOffset.coerceIn(minY, maxOf(minY, maxY))
    }

    private fun panelMargin(): Int = dp(if (composerFocused && imeHeight > 0) 4 else PANEL_MARGIN)

    private fun applyPanelLayout() {
        if (attachedMode != AttachedMode.PANEL) return
        if (dragActive && dragMoved) return
        val root = rootView ?: return
        val params = windowParams ?: return
        refreshMetrics()
        val margin = panelMargin()
        val desiredWidth = if (orientation == Preferences.ORIENTATION_PORTRAIT) {
            dp(PANEL_WIDTH_PORTRAIT)
        } else {
            dp(PANEL_WIDTH_LANDSCAPE)
        }
        val width = OverlayGeometry.panelWidth(safeBounds, desiredWidth, margin)
        val height = OverlayGeometry.panelHeight(safeBounds, panelHeightFraction, dp(PANEL_MIN_HEIGHT), margin)
        val placement = OverlayGeometry.placePanel(safeBounds, panelEdge, width, height, margin)
        val reading = currentState?.page == PanelPage.READING
        val recent = currentState?.page == PanelPage.RECENT
        val targetHeight = if (reading || recent) WindowManager.LayoutParams.WRAP_CONTENT else placement.height
        val position = panelPositions[orientation]?.let { panelPosition(it.first, it.second) }
        val x = position?.first ?: placement.x
        val y = position?.second ?: (screenHeight - safeBounds.bottom + margin)
        val gravity = Gravity.BOTTOM or Gravity.START
        val views = panelViews ?: return
        val hud = views.root
        val available = (safeBounds.height - 2 * margin).coerceAtLeast(0)
        val typing = reading && composerFocused && imeHeight > 0
        val layout = OverlayGeometry.readingLayout(
            (available / density).toInt(),
            orientation == Preferences.ORIENTATION_LANDSCAPE,
            typing,
            chatAdapter.hasMedia,
        )
        views.header.visibility = if (layout.showHeader) View.VISIBLE else View.GONE
        if (views.composer.maxLines != layout.composerLines) views.composer.maxLines = layout.composerLines
        val cap = if (recent) minOf(dp(408), available) else dp(layout.maxHeightDp)
        if (hud.maxHeight != cap) {
            hud.maxHeight = cap
            hud.requestLayout()
            if (reading && atBottom) scrollToBottom()
        }
        if (params.x == x && params.y == y && params.gravity == gravity &&
            params.width == placement.width && params.height == targetHeight
        ) return
        params.gravity = gravity
        params.x = x
        params.y = y
        params.width = placement.width
        params.height = targetHeight
        try {
            windowManager.updateViewLayout(root, params)
        } catch (t: Throwable) {
        }
    }

    private fun addWindow(view: View, params: WindowManager.LayoutParams): Boolean {
        return try {
            windowManager.addView(view, params)
            true
        } catch (t: Throwable) {
            Log.e("Slipstream", "overlay addView failed", t)
            try {
                windowManager.removeView(view)
            } catch (ignored: Throwable) {
            }
            rootView = null
            windowParams = null
            bubbleViews = null
            panelViews = null
            attachedMode = AttachedMode.NONE
            mainHandler.post { coordinator.onOverlayAttachFailed() }
            false
        }
    }

    private fun registerCallbacks() {
        if (callbacksRegistered) return
        try {
            appContext.registerComponentCallbacks(componentCallbacks)
            callbacksRegistered = true
        } catch (t: Throwable) {
            callbacksRegistered = false
        }
    }

    private fun unregisterCallbacks() {
        if (!callbacksRegistered) return
        try {
            appContext.unregisterComponentCallbacks(componentCallbacks)
        } catch (t: Throwable) {
        }
        callbacksRegistered = false
    }

    private fun detach() {
        cancelNoticeClear()
        cancelBubbleLongPress()
        longPressTriggered = false
        hideRemoveButton()
        panelClosing = false
        pendingBubbleState = null
        if (composerFocused) {
            composerFocused = false
            panelViews?.let { views ->
                try {
                    imm?.hideSoftInputFromWindow(views.composer.windowToken, 0)
                } catch (t: Throwable) {
                }
                views.composer.clearFocus()
            }
        }
        if (dragFrameScheduled) {
            dragFrameScheduled = false
            try {
                choreographer.removeFrameCallback(dragFrameCallback)
            } catch (t: Throwable) {
            }
        }
        dragActive = false
        dragMoved = false
        bubbleSnapAnimator?.cancel()
        bubbleSnapAnimator = null
        bubbleViews?.root?.animate()?.cancel()
        bubbleViews?.pill?.animate()?.cancel()
        bubbleViews?.badge?.animate()?.cancel()
        panelViews?.contentContainer?.animate()?.cancel()
        panelViews?.newMessages?.animate()?.cancel()
        panelViews?.send?.animate()?.cancel()
        unregisterCallbacks()
        val view = rootView
        if (view != null) {
            try {
                windowManager.removeView(view)
            } catch (t: Throwable) {
            }
        }
        panelViews?.let { views ->
            views.messageList.adapter = null
            views.threadList.adapter = null
            views.messageList.clearOnScrollListeners()
            composerWatcher?.let { views.composer.removeTextChangedListener(it) }
            composerWatcher = null
            globalLayoutListener?.let { views.root.viewTreeObserver.removeOnGlobalLayoutListener(it) }
            globalLayoutListener = null
            views.root.onBackPressed = null
            views.root.onOutsideTouch = null
            ViewCompat.setOnApplyWindowInsetsListener(views.root, null)
            ViewCompat.setWindowInsetsAnimationCallback(views.root, null)
        }
        bubbleViews?.let { views ->
            views.root.setOnTouchListener(null)
            views.root.setOnClickListener(null)
            views.root.accessibilityDelegate = null
        }
        rootView = null
        windowParams = null
        bubbleViews = null
        panelViews = null
        chatAdapter.clear()
        threadAdapter.clear()
        attachedMode = AttachedMode.NONE
        boundThreadId = null
        lastMessageId = null
        atBottom = true
        insetsIme = 0
        imeHeight = 0
        lastReplyPending = false
        lastNoticeId = 0L
        bubbleEntered = false
        panelEntered = false
        lastBubbleBadgeText = null
    }

    private companion object {
        const val BUBBLE_WINDOW_W = 84
        const val BUBBLE_WINDOW_H = 56
        const val BUBBLE_MARGIN = 6
        const val REMOVE_BUTTON_SIZE = 56
        const val PANEL_MARGIN = 12
        const val PANEL_WIDTH_LANDSCAPE = 320
        const val PANEL_WIDTH_PORTRAIT = 320
        const val PANEL_MIN_HEIGHT = 200
        const val NOTICE_DURATION_MS = 4000L

        val NON_FOCUSABLE_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        val REMOVE_BUTTON_FLAGS = NON_FOCUSABLE_FLAGS or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH

        val FOCUSED_FLAGS = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
    }
}
