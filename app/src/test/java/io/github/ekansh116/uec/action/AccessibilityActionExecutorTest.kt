package io.github.ekansh116.uec.action

import io.github.ekansh116.uec.diagnostics.EventLogRepository
import io.github.ekansh116.uec.diagnostics.LatencyMetricsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityActionExecutorTest {

    private class FakeActionHost(
        var semanticResult: ActionExecutionResult = ActionExecutionResult.Completed(
            ExecutionMethod.SEMANTIC_NODE,
            "ACTION_SCROLL_DOWN",
        ),
        var swipeResult: ActionExecutionResult = ActionExecutionResult.Completed(
            ExecutionMethod.DISPATCH_GESTURE,
            "UP",
        ),
    ) : AccessibilityActionHost {
        var semanticCalls = 0
        var swipeCalls = 0
        var lastSwipeDirection: Direction? = null
        var lastSwipeConfig: SwipeConfig? = null

        override fun performSemanticScroll(direction: Direction): ActionExecutionResult {
            semanticCalls++
            return semanticResult
        }

        override fun dispatchSwipe(
            fingerDirection: Direction,
            config: SwipeConfig,
            onDone: (ActionExecutionResult) -> Unit,
        ) {
            swipeCalls++
            lastSwipeDirection = fingerDirection
            lastSwipeConfig = config
            onDone(swipeResult)
        }

        override fun dispatchTap(
            xFraction: Float,
            yFraction: Float,
            durationMs: Long,
            onDone: (ActionExecutionResult) -> Unit,
        ) {
            onDone(ActionExecutionResult.Completed(ExecutionMethod.DISPATCH_GESTURE, "Tap"))
        }

        override fun performGlobalNavigation(globalActionId: Int, label: String): ActionExecutionResult {
            return ActionExecutionResult.Completed(ExecutionMethod.GLOBAL_ACTION, label)
        }
    }

    @Test
    fun `execute returns Unavailable when service host is not attached`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val executor = AccessibilityActionExecutor(logRepository = repo, clock = { 1_000L })

        var captured: ActionExecutionResult? = null
        executor.execute(UecAction.Scroll(Direction.DOWN)) { captured = it }

        assertTrue(captured is ActionExecutionResult.Unavailable)
        assertFalse(executor.state.value.isServiceConnected)
        assertEquals(ExecutionMethod.NONE, executor.state.value.lastResultMethod)
        assertTrue(executor.state.value.lastResultLabel.contains("Unavailable"))
    }

    @Test
    fun `semantic then gesture uses semantic node first and skips gesture on success`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val executor = AccessibilityActionExecutor(logRepository = repo, clock = { 2_000L })
        val host = FakeActionHost()
        executor.attachHost(host)

        var captured: ActionExecutionResult? = null
        executor.execute(UecAction.Scroll(Direction.DOWN, ScrollExecutionStrategy.SEMANTIC_THEN_GESTURE)) {
            captured = it
        }

        assertEquals(1, host.semanticCalls)
        assertEquals(0, host.swipeCalls)
        assertTrue(captured is ActionExecutionResult.Completed)
        assertEquals(ExecutionMethod.SEMANTIC_NODE, captured?.method)
        assertEquals(ExecutionMethod.SEMANTIC_NODE, executor.state.value.lastResultMethod)
    }

    @Test
    fun `semantic then gesture falls back to inverted finger swipe when semantic fails`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val executor = AccessibilityActionExecutor(logRepository = repo, clock = { 3_000L })
        val host = FakeActionHost(
            semanticResult = ActionExecutionResult.Failed(ExecutionMethod.SEMANTIC_NODE, "No scrollable node"),
        )
        executor.attachHost(host)

        var captured: ActionExecutionResult? = null
        val customConfig = SwipeConfig(distanceFraction = 0.60f, durationMs = 320L)
        executor.execute(
            UecAction.Scroll(
                direction = Direction.DOWN,
                strategy = ScrollExecutionStrategy.SEMANTIC_THEN_GESTURE,
                swipeFallback = customConfig,
            )
        ) { captured = it }

        assertEquals(1, host.semanticCalls)
        assertEquals(1, host.swipeCalls)
        assertEquals(Direction.UP, host.lastSwipeDirection)
        assertEquals(customConfig, host.lastSwipeConfig)
        assertTrue(captured is ActionExecutionResult.Completed)
        assertEquals(ExecutionMethod.DISPATCH_GESTURE, captured?.method)
        assertFalse(executor.state.value.isGestureInFlight)
    }

    @Test
    fun `gesture only and swipe actions invoke dispatchSwipe directly`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val executor = AccessibilityActionExecutor(logRepository = repo, clock = { 4_000L })
        val host = FakeActionHost()
        executor.attachHost(host)

        executor.execute(UecAction.Scroll(Direction.UP, ScrollExecutionStrategy.GESTURE_ONLY))
        assertEquals(0, host.semanticCalls)
        assertEquals(1, host.swipeCalls)
        assertEquals(Direction.DOWN, host.lastSwipeDirection)

        executor.execute(UecAction.Swipe(Direction.LEFT))
        assertEquals(2, host.swipeCalls)
        assertEquals(Direction.LEFT, host.lastSwipeDirection)
    }

    @Test
    fun `foreground package tracking preserves last external package`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val executor = AccessibilityActionExecutor(logRepository = repo)

        executor.updateForegroundWindow("com.android.chrome", "Main", "io.github.ekansh116.uec")
        assertEquals("com.android.chrome", executor.state.value.foregroundPackage)
        assertEquals("com.android.chrome", executor.state.value.lastExternalPackage)

        executor.updateForegroundWindow("io.github.ekansh116.uec", "MainActivity", "io.github.ekansh116.uec")
        assertEquals("io.github.ekansh116.uec", executor.state.value.foregroundPackage)
        assertEquals("com.android.chrome", executor.state.value.lastExternalPackage)
    }

    @Test
    fun `stale host detach does not clear newly attached host`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val executor = AccessibilityActionExecutor(logRepository = repo)
        val oldHost = FakeActionHost()
        val newHost = FakeActionHost()

        executor.attachHost(oldHost)
        executor.attachHost(newHost)
        executor.detachHost(oldHost)

        assertTrue(executor.state.value.isServiceConnected)
        executor.detachHost(newHost)
        assertFalse(executor.state.value.isServiceConnected)
    }

    @Test
    fun `all four core gestures execute with accurate directions for semantic and swipe modes`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val executor = AccessibilityActionExecutor(logRepository = repo)
        val recordedSemantic = mutableListOf<Direction>()
        val recordedSwipes = mutableListOf<Direction>()

        executor.attachHost(object : AccessibilityActionHost {
            override fun performSemanticScroll(direction: Direction): ActionExecutionResult {
                recordedSemantic += direction
                return ActionExecutionResult.Completed(ExecutionMethod.SEMANTIC_NODE, direction.name)
            }

            override fun dispatchSwipe(
                fingerDirection: Direction,
                config: SwipeConfig,
                onDone: (ActionExecutionResult) -> Unit,
            ) {
                recordedSwipes += fingerDirection
                onDone(ActionExecutionResult.Completed(ExecutionMethod.DISPATCH_GESTURE, fingerDirection.name))
            }

            override fun dispatchTap(
                xFraction: Float,
                yFraction: Float,
                durationMs: Long,
                onDone: (ActionExecutionResult) -> Unit,
            ) = Unit

            override fun performGlobalNavigation(globalActionId: Int, label: String): ActionExecutionResult =
                ActionExecutionResult.Completed(ExecutionMethod.GLOBAL_ACTION, label)
        })

        executor.execute(UecAction.Scroll(Direction.UP))
        executor.execute(UecAction.Scroll(Direction.DOWN))
        executor.execute(UecAction.Swipe(Direction.LEFT))
        executor.execute(UecAction.Swipe(Direction.RIGHT))

        assertEquals(listOf(Direction.UP, Direction.DOWN), recordedSemantic)
        assertEquals(listOf(Direction.LEFT, Direction.RIGHT), recordedSwipes)
    }

    @Test
    fun `deferred diagnosticDispatcher dispatches gesture immediately and records Request, Result, and LatencySample`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val latencyRepo = LatencyMetricsRepository()
        var nowNs = 1_000_000L
        val executor = AccessibilityActionExecutor(
            logRepository = repo,
            clock = { 5_000L },
            latencyRepository = latencyRepo,
            nanoClock = {
                nowNs += 250_000L
                nowNs
            },
        )
        val host = FakeActionHost()
        executor.attachHost(host)

        val queued = mutableListOf<() -> Unit>()
        var captured: ActionExecutionResult? = null
        executor.execute(
            action = UecAction.Scroll(Direction.DOWN, ScrollExecutionStrategy.GESTURE_ONLY),
            traceId = 42L,
            diagnosticDispatcher = { queued += it },
        ) { captured = it }

        assertEquals(0, host.semanticCalls)
        assertEquals(1, host.swipeCalls)
        assertEquals(Direction.UP, host.lastSwipeDirection)
        assertTrue(captured is ActionExecutionResult.Completed)
        assertFalse(executor.state.value.isGestureInFlight)
        assertTrue(repo.events.value.isEmpty())
        assertEquals(0, latencyRepo.snapshot.value.windowSize)

        while (queued.isNotEmpty()) {
            queued.removeFirst().invoke()
        }

        val summaries = repo.events.value.asReversed().map { it.summary }
        assertEquals(2, summaries.size)
        assertTrue(summaries[0].startsWith("[id=42] Request: Scroll(DOWN, GESTURE_ONLY)"))
        assertTrue(summaries[1].startsWith("[id=42] Result: SUCCESS"))
        assertEquals(1, latencyRepo.snapshot.value.windowSize)
        assertEquals(42L, latencyRepo.snapshot.value.latestSample?.traceId)
        assertTrue(latencyRepo.snapshot.value.latestSample!!.eventToDispatchNs > 0L)
        assertTrue(latencyRepo.snapshot.value.latestSample!!.eventToCompletionNs >= latencyRepo.snapshot.value.latestSample!!.eventToDispatchNs)
    }

    @Test
    fun `preserves native gesture trace timings without premature overwrite when host traces directly`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val latencyRepo = LatencyMetricsRepository()
        var nowNs = 10_000_000L
        val executor = AccessibilityActionExecutor(
            logRepository = repo,
            clock = { 5_000L },
            latencyRepository = latencyRepo,
            nanoClock = {
                nowNs += 500_000L
                nowNs
            },
        )
        val nativeTracingHost = object : AccessibilityActionHost {
            override val tracesGestureDirectly: Boolean = true

            override fun performSemanticScroll(direction: Direction): ActionExecutionResult =
                ActionExecutionResult.Completed(ExecutionMethod.SEMANTIC_NODE, direction.name)

            override fun dispatchSwipe(
                fingerDirection: Direction,
                config: SwipeConfig,
                onDone: (ActionExecutionResult) -> Unit,
            ) = Unit

            override fun dispatchSwipe(
                fingerDirection: Direction,
                config: SwipeConfig,
                trace: io.github.ekansh116.uec.diagnostics.LatencyTrace?,
                onDone: (ActionExecutionResult) -> Unit,
            ) {
                trace?.markGestureEnqueued(11_000_000L)
                trace?.markNextQueuedStarted(51_000_000L) // 40ms queued behind prior stroke
                trace?.markGestureRequested(51_200_000L)
                trace?.markDispatchSubmitted(52_000_000L) // 0.8ms IPC
                nowNs = 152_000_000L
                trace?.markGestureCallbackBegins(152_000_000L) // 100ms pure OS execution
                onDone(ActionExecutionResult.Completed(ExecutionMethod.DISPATCH_GESTURE, "UP"))
            }

            override fun dispatchTap(
                xFraction: Float,
                yFraction: Float,
                durationMs: Long,
                onDone: (ActionExecutionResult) -> Unit,
            ) = Unit

            override fun performGlobalNavigation(globalActionId: Int, label: String): ActionExecutionResult =
                ActionExecutionResult.Completed(ExecutionMethod.GLOBAL_ACTION, label)
        }
        executor.attachHost(nativeTracingHost)

        executor.execute(
            action = UecAction.Scroll(Direction.DOWN, ScrollExecutionStrategy.GESTURE_ONLY),
            traceId = 99L,
        )

        val sample = latencyRepo.snapshot.value.latestSample!!
        assertEquals(99L, sample.traceId)
        assertEquals(40_000_000L, sample.gestureQueueWaitNs)
        assertEquals(800_000L, sample.dispatchIpcNs)
        assertEquals(100_000_000L, sample.gestureExecutionNs)
        assertEquals(0L, sample.osSchedulingOverheadNs)
    }

    @Test
    fun `synchronous non-direct host marks dispatchSubmitted before sampling and ignores duplicate callbacks`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val latencyRepo = LatencyMetricsRepository()
        var nowNs = 1_000_000L
        val executor = AccessibilityActionExecutor(
            logRepository = repo,
            clock = { 5_000L },
            latencyRepository = latencyRepo,
            nanoClock = {
                nowNs += 250_000L
                nowNs
            },
        )
        val duplicateCallbackHost = object : AccessibilityActionHost {
            override fun performSemanticScroll(direction: Direction): ActionExecutionResult =
                ActionExecutionResult.Failed(ExecutionMethod.SEMANTIC_NODE, "unused")

            override fun dispatchSwipe(
                fingerDirection: Direction,
                config: SwipeConfig,
                onDone: (ActionExecutionResult) -> Unit,
            ) {
                nowNs += 500_000L
                val result = ActionExecutionResult.Completed(ExecutionMethod.DISPATCH_GESTURE, fingerDirection.name)
                onDone(result)
                // Second synchronous callback must be suppressed.
                onDone(result)
            }

            override fun dispatchTap(
                xFraction: Float,
                yFraction: Float,
                durationMs: Long,
                onDone: (ActionExecutionResult) -> Unit,
            ) = Unit

            override fun performGlobalNavigation(globalActionId: Int, label: String): ActionExecutionResult =
                ActionExecutionResult.Completed(ExecutionMethod.GLOBAL_ACTION, label)
        }
        executor.attachHost(duplicateCallbackHost)

        var completionCalls = 0
        executor.execute(
            action = UecAction.Scroll(Direction.DOWN, ScrollExecutionStrategy.GESTURE_ONLY),
            traceId = 55L,
        ) { completionCalls++ }

        assertEquals(1, completionCalls)
        assertEquals(1L, latencyRepo.snapshot.value.totalCompletedTraces)
        assertFalse(executor.state.value.isGestureInFlight)

        val sample = latencyRepo.snapshot.value.latestSample!!
        assertEquals(55L, sample.traceId)
        assertTrue(sample.gestureRequestedNs > 0L)
        assertTrue(sample.dispatchSubmittedNs > sample.gestureRequestedNs)
        assertTrue(sample.gestureCallbackBeginsNs >= sample.dispatchSubmittedNs)
        assertTrue(sample.gestureCompletedNs >= sample.gestureCallbackBeginsNs)
        assertTrue(sample.dispatchIpcNs > 0L)
        assertEquals(sample.dispatchSubmittedNs, sample.gestureCallbackBeginsNs - 250_000L)
    }

    @Test
    fun `asynchronous non-direct host marks dispatchSubmitted before callback begins`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val latencyRepo = LatencyMetricsRepository()
        var nowNs = 5_000_000L
        val executor = AccessibilityActionExecutor(
            logRepository = repo,
            clock = { 5_000L },
            latencyRepository = latencyRepo,
            nanoClock = {
                nowNs += 300_000L
                nowNs
            },
        )
        var pendingCallback: ((ActionExecutionResult) -> Unit)? = null
        val asyncHost = object : AccessibilityActionHost {
            override fun performSemanticScroll(direction: Direction): ActionExecutionResult =
                ActionExecutionResult.Failed(ExecutionMethod.SEMANTIC_NODE, "unused")

            override fun dispatchSwipe(
                fingerDirection: Direction,
                config: SwipeConfig,
                onDone: (ActionExecutionResult) -> Unit,
            ) {
                nowNs += 400_000L
                pendingCallback = onDone
            }

            override fun dispatchTap(
                xFraction: Float,
                yFraction: Float,
                durationMs: Long,
                onDone: (ActionExecutionResult) -> Unit,
            ) = Unit

            override fun performGlobalNavigation(globalActionId: Int, label: String): ActionExecutionResult =
                ActionExecutionResult.Completed(ExecutionMethod.GLOBAL_ACTION, label)
        }
        executor.attachHost(asyncHost)

        var captured: ActionExecutionResult? = null
        executor.execute(
            action = UecAction.Swipe(Direction.LEFT),
            traceId = 77L,
        ) { captured = it }

        assertTrue(executor.state.value.isGestureInFlight)
        assertEquals(0, latencyRepo.snapshot.value.windowSize)

        nowNs += 100_000_000L
        pendingCallback!!.invoke(ActionExecutionResult.Completed(ExecutionMethod.DISPATCH_GESTURE, "LEFT"))

        assertTrue(captured is ActionExecutionResult.Completed)
        assertFalse(executor.state.value.isGestureInFlight)
        val sample = latencyRepo.snapshot.value.latestSample!!
        assertEquals(77L, sample.traceId)
        assertEquals(700_000L, sample.dispatchIpcNs)
        assertTrue(sample.gestureExecutionNs >= 100_000_000L)
        assertTrue(sample.gestureCallbackBeginsNs > sample.dispatchSubmittedNs)
    }

    @Test
    fun `semantic then gesture records synchronous execution type when semantic scroll succeeds`() {
        val repo = EventLogRepository(wallClock = { 1_000L }, monotonicClock = { 100L })
        val latencyRepo = LatencyMetricsRepository()
        var nowNs = 2_000_000L
        val executor = AccessibilityActionExecutor(
            logRepository = repo,
            clock = { 5_000L },
            latencyRepository = latencyRepo,
            nanoClock = {
                nowNs += 200_000L
                nowNs
            },
        )
        val semanticHost = FakeActionHost(
            semanticResult = ActionExecutionResult.Completed(ExecutionMethod.SEMANTIC_NODE, "ACTION_SCROLL_DOWN"),
        )
        executor.attachHost(semanticHost)

        executor.execute(
            action = UecAction.Scroll(
                direction = Direction.DOWN,
                strategy = ScrollExecutionStrategy.SEMANTIC_THEN_GESTURE,
                swipeFallback = SwipeConfig(durationMs = 150L),
            ),
            traceId = 88L,
        )

        val snap = latencyRepo.snapshot.value
        val sample = snap.latestSample!!
        assertEquals(88L, sample.traceId)
        assertFalse(sample.isAsyncGesture)
        assertEquals(0L, sample.configuredDurationMs)
        assertEquals(0L, sample.osSchedulingOverheadNs)
        assertEquals(200_000L, sample.gestureExecutionNs)
        assertEquals(0, snap.osSchedulingOverhead.sampleCount)
    }
}
