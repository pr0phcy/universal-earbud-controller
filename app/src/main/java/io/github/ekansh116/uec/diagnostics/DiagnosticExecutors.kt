package io.github.ekansh116.uec.diagnostics

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Dedicated single-thread daemon executors for non-blocking diagnostics and background I/O.
 *
 * Using a single sequential diagnostic worker preserves strict chronological event order
 * while keeping string formatting, Logcat IPC, and repository snapshots off the main thread.
 */
object DiagnosticExecutors {
    private val diagnosticExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "UEC-Diagnostics").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    private val backgroundIoExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "UEC-BackgroundIO").apply {
            isDaemon = true
        }
    }

    val background: (() -> Unit) -> Unit = { task ->
        diagnosticExecutor.execute(task)
    }

    fun runBackground(task: () -> Unit) {
        backgroundIoExecutor.execute(task)
    }
}
