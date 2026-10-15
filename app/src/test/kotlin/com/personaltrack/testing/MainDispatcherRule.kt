package com.personaltrack.testing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.ExternalResource
import kotlin.coroutines.CoroutineContext

/** How long a cancelled coroutine may take to finish its in-flight work (a Room query, a recompute) at test end. */
private const val DRAIN_TIMEOUT_MILLIS = 10_000L
private const val DRAIN_POLL_MILLIS = 5L

/**
 * Installs [dispatcher] as `Dispatchers.Main` for one test, and owns everything the test starts on it.
 *
 * `Dispatchers.setMain`/`resetMain` throw (`Dispatchers.Main is used concurrently with setting it`) when
 * another thread touches `Dispatchers.Main` at that instant. A ViewModel that is never cleared keeps
 * its `viewModelScope` alive after its test: a Room query or a `withContext(Dispatchers.Default)`
 * still in flight resumes onto Main from a background thread, racing the next `resetMain`/`setMain`
 * or querying a database the test already closed (an uncaught exception that a later `runTest` then
 * reports as `UncaughtExceptionsBeforeTest`). So, at the end of every test, in this order:
 * every [register]ed ViewModel is cleared (`ViewModelStore.clear()`, as a destroyed screen does) and
 * every [scope] is cancelled; all of them are awaited until truly completed (cancellation does not
 * abort a query already running); only then do the [closeAtEnd] actions run (the database), and
 * `Dispatchers.resetMain()` comes last. A coroutine that refuses to finish fails the test loudly
 * instead of leaking into the next one.
 *
 * Runs even when a `@Before` failed half-way: only what was actually registered is torn down.
 */
class MainDispatcherRule(
    val dispatcher: TestDispatcher = UnconfinedTestDispatcher(),
) : ExternalResource() {
    private val stores = mutableListOf<ViewModelStore>()
    private val jobs = mutableListOf<Job>()
    private val closers = mutableListOf<() -> Unit>()

    override fun before() {
        Dispatchers.setMain(dispatcher)
    }

    override fun after() {
        try {
            stores.forEach { it.clear() }
            jobs.forEach { it.cancel() }
            awaitCompletion()
        } finally {
            try {
                closers.asReversed().forEach { it() }
            } finally {
                Dispatchers.resetMain()
            }
        }
    }

    /** Clears [viewModel] (onCleared, viewModelScope cancelled) at test end, before anything is closed. */
    fun <VM : ViewModel> register(viewModel: VM): VM {
        val store = ViewModelStore()
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = viewModel as T
            }
        ViewModelProvider(store, factory)[viewModel.javaClass]
        stores += store
        jobs += viewModel.viewModelScope.coroutineContext.job
        return viewModel
    }

    /** A scope cancelled and awaited at test end; runs on [dispatcher] unless [context] says otherwise. */
    fun scope(context: CoroutineContext = dispatcher): CoroutineScope =
        CoroutineScope(SupervisorJob() + context).also { jobs += it.coroutineContext.job }

    /** Runs [close] at test end, once every registered coroutine has finished (e.g. closing a Room database). */
    fun closeAtEnd(close: () -> Unit) {
        closers += close
    }

    private fun awaitCompletion() {
        val deadline = System.currentTimeMillis() + DRAIN_TIMEOUT_MILLIS
        while (jobs.any { !it.isCompleted }) {
            // A cancelled coroutine queued on a StandardTestDispatcher only finishes once its scheduler runs it.
            dispatcher.scheduler.runCurrent()
            if (System.currentTimeMillis() > deadline) {
                val stuck = jobs.filter { !it.isCompleted }.flatMap { it.children.toList().ifEmpty { listOf(it) } }
                throw AssertionError("Coroutines still running ${DRAIN_TIMEOUT_MILLIS}ms after test end: $stuck")
            }
            Thread.sleep(DRAIN_POLL_MILLIS)
        }
    }
}
