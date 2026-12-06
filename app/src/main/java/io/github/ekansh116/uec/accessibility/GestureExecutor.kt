package io.github.ekansh116.uec.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import io.github.ekansh116.uec.action.ActionExecutionResult
import io.github.ekansh116.uec.action.Direction
import io.github.ekansh116.uec.action.ExecutionMethod
import io.github.ekansh116.uec.action.SwipeConfig
import io.github.ekansh116.uec.diagnostics.LatencyTrace
import io.github.ekansh116.uec.diagnostics.monotonicNanos
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dispatches screen-relative touch gestures using [AccessibilityService.dispatchGesture]
 * with cached display metrics, bounded overlap queuing for rapid commands, and latency tracing.
 */
class GestureExecutor internal constructor(
    private val dispatchBackend: GestureDispatchBackend,
    private val scheduleDelayed: (Runnable, Long) -> Unit,
    private val cancelDelayed: (Runnable) -> Unit,
    private val clearDelayed: () -> Unit,
    private val nanoClock: () -> Long,
) {
    constructor(
        service: AccessibilityService,
        mainHandler: Handler = Handler(Looper.getMainLooper()),
    ) : this(
        dispatchBackend = AndroidGestureDispatchBackend(service, mainHandler),
        scheduleDelayed = { runnable, delayMs ->
            mainHandler.postAtTime(runnable, WATCHDOG_TOKEN, SystemClock.uptimeMillis() + delayMs)
        },
        cancelDelayed = { runnable -> mainHandler.removeCallbacks(runnable, WATCHDOG_TOKEN) },
        clearDelayed = { mainHandler.removeCallbacksAndMessages(WATCHDOG_TOKEN) },
        nanoClock = ::monotonicNanos,
    )

    private val queueLock = Any()
    private val inFlight = AtomicBoolean(false)
    private var activeStroke: ActiveStroke? = null
    private val pendingQueue = ArrayDeque<PendingStroke>(MAX_PENDING_GESTURES)

    private class PendingStroke(
        val strokeSpec: StrokeSpec,
        val trace: LatencyTrace?,
        val onResult: (ActionExecutionResult) -> Unit,
    )

    private class ActiveStroke(
        val spec: StrokeSpec,
        val trace: LatencyTrace?,
        val onResult: (ActionExecutionResult) -> Unit,
        val done: AtomicBoolean = AtomicBoolean(false),
        @Volatile var watchdog: Runnable? = null,
    )

    internal sealed interface StrokeSpec {
        val durationMs: Long
        fun describe(): String

        data class Swipe(
            val fingerDirection: Direction,
            val startX: Float,
            val startY: Float,
            val endX: Float,
            val endY: Float,
            override val durationMs: Long,
        ) : StrokeSpec {
            override fun describe(): String =
                "${fingerDirection.name} (${startX.toInt()},${startY.toInt()} -> ${endX.toInt()},${endY.toInt()}, ${durationMs}ms)"
        }

        data class Tap(
            val x: Float,
            val y: Float,
            val endY: Float,
            override val durationMs: Long,
        ) : StrokeSpec {
            override fun describe(): String = "Tap (${x.toInt()},${y.toInt()}, ${durationMs}ms)"
        }
    }

    internal interface GestureDispatchBackend {
        fun resolveDisplaySizePacked(): Long
        fun dispatchStroke(
            spec: StrokeSpec,
            trace: LatencyTrace?,
            nanoClock: () -> Long,
            onCompleted: () -> Unit,
            onCancelled: () -> Unit,
        ): Boolean
        fun warmUp() {}
        fun release() {}
    }

    init {
        dispatchBackend.warmUp()
    }

    fun dispatchSwipe(
        fingerDirection: Direction,
        config: SwipeConfig,
        onResult: (ActionExecutionResult) -> Unit,
    ) {
        dispatchSwipe(fingerDirection, config, trace = null, onResult = onResult)
    }

    fun dispatchSwipe(
        fingerDirection: Direction,
        config: SwipeConfig,
        trace: LatencyTrace?,
        onResult: (ActionExecutionResult) -> Unit,
    ) {
        val packedSize = dispatchBackend.resolveDisplaySizePacked()
        val coords = config.computeSwipeCoordinates(
            screenWidthPx = unpackDisplayWidth(packedSize),
            screenHeightPx = unpackDisplayHeight(packedSize),
            fingerDirection = fingerDirection,
        )
        val duration = config.durationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        val spec = StrokeSpec.Swipe(
            fingerDirection = fingerDirection,
            startX = coords.startX,
            startY = coords.startY,
            endX = coords.endX,
            endY = coords.endY,
            durationMs = duration,
        )
        enqueueOrDispatch(spec, trace, onResult)
    }

    fun dispatchTap(
        xFraction: Float,
        yFraction: Float,
        durationMs: Long,
        onResult: (ActionExecutionResult) -> Unit,
    ) {
        dispatchTap(xFraction, yFraction, durationMs, trace = null, onResult = onResult)
    }

    fun dispatchTap(
        xFraction: Float,
        yFraction: Float,
        durationMs: Long,
        trace: LatencyTrace?,
        onResult: (ActionExecutionResult) -> Unit,
    ) {
        val packedSize = dispatchBackend.resolveDisplaySizePacked()
        val widthPx = unpackDisplayWidth(packedSize)
        val heightPx = unpackDisplayHeight(packedSize)
        val x = widthPx * xFraction.coerceIn(0.02f, 0.98f)
        val y = heightPx * yFraction.coerceIn(0.02f, 0.98f)
        val duration = durationMs.coerceIn(20L, 1_000L)
        val endY = (y + 1f).coerceAtMost(heightPx.toFloat())
        val spec = StrokeSpec.Tap(
            x = x,
            y = y,
            endY = endY,
            durationMs = duration,
        )
        enqueueOrDispatch(spec, trace, onResult)
    }

    fun reset() {
        val cancelledActive: ActiveStroke?
        val cancelledPending: List<PendingStroke>
        synchronized(queueLock) {
            cancelledActive = activeStroke
            activeStroke = null
            cancelledPending = if (pendingQueue.isEmpty()) emptyList() else pendingQueue.toList()
            pendingQueue.clear()
            inFlight.set(false)
        }
        if (cancelledActive != null && cancelledActive.done.compareAndSet(false, true)) {
            cancelledActive.watchdog?.let(cancelDelayed)
            clearDelayed()
            val now = nanoClock()
            cancelledActive.trace?.markGestureEnqueued(now)
            cancelledActive.trace?.markNextQueuedStarted(now)
            cancelledActive.trace?.markGestureRequested(now)
            cancelledActive.trace?.markDispatchSubmitted(now)
            cancelledActive.trace?.markGestureCallbackBegins(now)
            cancelledActive.onResult(
                ActionExecutionResult.Cancelled(
                    method = ExecutionMethod.DISPATCH_GESTURE,
                    reason = "Gesture reset before completion (${cancelledActive.spec.describe()})",
                )
            )
        } else {
            clearDelayed()
        }
        cancelledPending.forEach { pending ->
            val now = nanoClock()
            pending.trace?.markGestureEnqueued(now)
            pending.trace?.markNextQueuedStarted(now)
            pending.trace?.markGestureRequested(now)
            pending.trace?.markDispatchSubmitted(now)
            pending.trace?.markGestureCallbackBegins(now)
            pending.onResult(
                ActionExecutionResult.Cancelled(
                    method = ExecutionMethod.DISPATCH_GESTURE,
                    reason = "Gesture queue reset before dispatch (${pending.strokeSpec.describe()})",
                )
            )
        }
    }

    fun release() {
        reset()
        dispatchBackend.release()
    }

    private fun enqueueOrDispatch(
        spec: StrokeSpec,
        trace: LatencyTrace?,
        onResult: (ActionExecutionResult) -> Unit,
    ) {
        trace?.markGestureEnqueued(nanoClock())
        var queueOverflow = false
        var immediateStroke: ActiveStroke? = null
        synchronized(queueLock) {
            if (!inFlight.compareAndSet(false, true)) {
                if (pendingQueue.size >= MAX_PENDING_GESTURES) {
                    queueOverflow = true
                } else {
                    pendingQueue.addLast(PendingStroke(spec, trace, onResult))
                    return
                }
            } else {
                immediateStroke = ActiveStroke(spec, trace, onResult)
                activeStroke = immediateStroke
            }
        }
        if (queueOverflow) {
            val now = nanoClock()
            trace?.markNextQueuedStarted(now)
            trace?.markGestureRequested(now)
            trace?.markDispatchSubmitted(now)
            trace?.markGestureCallbackBegins(now)
            onResult(
                ActionExecutionResult.Cancelled(
                    method = ExecutionMethod.DISPATCH_GESTURE,
                    reason = "Gesture queue full ($MAX_PENDING_GESTURES pending) while executing",
                )
            )
            return
        }
        dispatchActiveStroke(requireNotNull(immediateStroke))
    }

    private fun dispatchActiveStroke(active: ActiveStroke) {
        if (active.done.get()) return
        val spec = active.spec
        val trace = active.trace
        lateinit var watchdog: Runnable
        watchdog = Runnable {
            if (active.done.compareAndSet(false, true)) {
                trace?.markGestureCallbackBegins(nanoClock())
                drainNextAndNotify(
                    finished = active,
                    result = ActionExecutionResult.Cancelled(
                        method = ExecutionMethod.DISPATCH_GESTURE,
                        reason = "Gesture callback timed out after ${spec.durationMs + WATCHDOG_BUFFER_MS}ms",
                    ),
                )
            }
        }
        active.watchdog = watchdog
        scheduleDelayed(watchdog, spec.durationMs + WATCHDOG_BUFFER_MS)
        if (active.done.get()) {
            cancelDelayed(watchdog)
            return
        }

        val accepted = try {
            dispatchBackend.dispatchStroke(
                spec = spec,
                trace = trace,
                nanoClock = nanoClock,
                onCompleted = {
                    if (active.done.compareAndSet(false, true)) {
                        cancelDelayed(watchdog)
                        drainNextAndNotify(
                            finished = active,
                            result = ActionExecutionResult.Completed(
                                method = ExecutionMethod.DISPATCH_GESTURE,
                                detail = spec.describe(),
                            ),
                        )
                    }
                },
                onCancelled = {
                    if (active.done.compareAndSet(false, true)) {
                        cancelDelayed(watchdog)
                        drainNextAndNotify(
                            finished = active,
                            result = ActionExecutionResult.Cancelled(
                                method = ExecutionMethod.DISPATCH_GESTURE,
                                reason = "System or user touch cancelled ${spec.describe()}",
                            ),
                        )
                    }
                },
            )
        } catch (e: Exception) {
            if (active.done.compareAndSet(false, true)) {
                cancelDelayed(watchdog)
                val now = nanoClock()
                trace?.markDispatchSubmitted(now)
                trace?.markGestureCallbackBegins(now)
                drainNextAndNotify(
                    finished = active,
                    result = ActionExecutionResult.Failed(
                        method = ExecutionMethod.DISPATCH_GESTURE,
                        reason = "${e.javaClass.simpleName}: ${e.message}",
                    ),
                )
            }
            return
        }

        if (!accepted && active.done.compareAndSet(false, true)) {
            cancelDelayed(watchdog)
            trace?.markGestureCallbackBegins(nanoClock())
            drainNextAndNotify(
                finished = active,
                result = ActionExecutionResult.Failed(
                    method = ExecutionMethod.DISPATCH_GESTURE,
                    reason = "dispatchGesture() returned false (${spec.describe()})",
                ),
            )
        }
    }

    private fun drainNextAndNotify(
        finished: ActiveStroke,
        result: ActionExecutionResult,
    ) {
        var nextActive: ActiveStroke? = null
        synchronized(queueLock) {
            if (activeStroke === finished) {
                if (pendingQueue.isNotEmpty()) {
                    val next = pendingQueue.removeFirst()
                    nextActive = ActiveStroke(next.strokeSpec, next.trace, next.onResult)
                    activeStroke = nextActive
                } else {
                    activeStroke = null
                    inFlight.set(false)
                }
            }
        }
        if (nextActive != null) {
            nextActive.trace?.markNextQueuedStarted(nanoClock())
            dispatchActiveStroke(nextActive)
        }
        finished.onResult(result)
    }

    private class AndroidGestureDispatchBackend(
        private val service: AccessibilityService,
        private val mainHandler: Handler,
    ) : GestureDispatchBackend {

        private val displayManager: DisplayManager? by lazy {
            service.getSystemService(DisplayManager::class.java)
        }

        @Volatile
        private var cachedWindowManager: WindowManager? = null

        @Volatile
        private var cachedPackedDisplaySize = 0L

        @Volatile
        private var displayCacheValid = false

        private var listenerRegistered = false

        private val displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    cachedWindowManager = null
                    refreshDisplayCache()
                }
            }

            override fun onDisplayRemoved(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    cachedWindowManager = null
                    displayCacheValid = false
                }
            }

            override fun onDisplayChanged(displayId: Int) {
                // LTPO refresh-rate and brightness changes trigger onDisplayChanged on Android;
                // refreshing here keeps displayCacheValid warm off the gesture critical path.
                if (displayId == Display.DEFAULT_DISPLAY) {
                    refreshDisplayCache()
                }
            }
        }

        override fun warmUp() {
            if (!listenerRegistered) {
                try {
                    displayManager?.registerDisplayListener(displayListener, mainHandler)
                    listenerRegistered = true
                } catch (_: Exception) {
                    // DisplayListener unavailable in non-framework environments.
                }
            }
            refreshDisplayCache()
        }

        override fun release() {
            if (listenerRegistered) {
                try {
                    displayManager?.unregisterDisplayListener(displayListener)
                } catch (_: Exception) {
                    // Already unregistered.
                } finally {
                    listenerRegistered = false
                }
            }
            cachedWindowManager = null
            cachedPackedDisplaySize = 0L
            displayCacheValid = false
        }

        override fun resolveDisplaySizePacked(): Long {
            val cached = cachedPackedDisplaySize
            if (displayCacheValid && cached != 0L) {
                return cached
            }
            return refreshDisplayCache()
        }

        private fun refreshDisplayCache(): Long {
            val packed = queryDisplaySizePacked()
            if (packed != 0L) {
                cachedPackedDisplaySize = packed
                displayCacheValid = true
            }
            return packed
        }

        override fun dispatchStroke(
            spec: StrokeSpec,
            trace: LatencyTrace?,
            nanoClock: () -> Long,
            onCompleted: () -> Unit,
            onCancelled: () -> Unit,
        ): Boolean {
            val path = when (spec) {
                is StrokeSpec.Swipe -> Path().apply {
                    moveTo(spec.startX, spec.startY)
                    lineTo(spec.endX, spec.endY)
                }
                is StrokeSpec.Tap -> Path().apply {
                    moveTo(spec.x, spec.y)
                    lineTo(spec.x, spec.endY)
                }
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, spec.durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    trace?.markGestureCallbackBegins(nanoClock())
                    onCompleted()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    trace?.markGestureCallbackBegins(nanoClock())
                    onCancelled()
                }
            }
            trace?.markGestureRequested(nanoClock())
            val accepted = service.dispatchGesture(gesture, callback, mainHandler)
            trace?.markDispatchSubmitted(nanoClock())
            return accepted
        }

        private fun queryDisplaySizePacked(): Long {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val wm = cachedWindowManager ?: run {
                        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
                        display?.let {
                            service.createDisplayContext(it).getSystemService(WindowManager::class.java)
                        }?.also { cachedWindowManager = it }
                    }
                    val bounds = wm?.currentWindowMetrics?.bounds
                    if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                        return packDisplaySize(bounds.width(), bounds.height())
                    }
                } catch (_: Exception) {
                    cachedWindowManager = null
                    // Fall back to service display metrics below.
                }
            }
            val metrics = service.resources.displayMetrics
            return packDisplaySize(metrics.widthPixels, metrics.heightPixels)
        }
    }

    companion object {
        private const val MIN_DURATION_MS = 50L
        private const val MAX_DURATION_MS = 5_000L
        private const val WATCHDOG_BUFFER_MS = 2_000L
        internal const val MAX_PENDING_GESTURES = 2
        private val WATCHDOG_TOKEN = Any()

        internal fun packDisplaySize(widthPx: Int, heightPx: Int): Long =
            (widthPx.toLong() shl 32) or (heightPx.toLong() and 0xFFFF_FFFFL)

        internal fun unpackDisplayWidth(packed: Long): Int = (packed ushr 32).toInt()

        internal fun unpackDisplayHeight(packed: Long): Int = packed.toInt()
    }
}
