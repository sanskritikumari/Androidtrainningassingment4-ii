package com.example.threadinglab

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.coroutineContext

/** Outcomes the instrumented test reads (the test runs in the same process). */
data class UiUpdateOutcome(
    val offMainDetected: Boolean, val wrongThreadError: String?, val toastError: String?, val methods: List<ChunkRecord>
)
data class HeavyOutcome(
    val where: String, val totalMs: Long, val primes: Int, val progressUpdates: Int,
    val heartbeatTicks: Int, val expectedTicks: Int, val cancelled: Boolean
) {
    val uiResponsive get() = expectedTicks == 0 || heartbeatTicks * 3 >= expectedTicks
}

object LabStore {
    @Volatile var uiUpdate: UiUpdateOutcome? = null
    val heavy = CopyOnWriteArrayList<HeavyOutcome>()
    val labs = CopyOnWriteArrayList<LabResult>()
}

/**
 * Threading Lab: 4 sections, each a real experiment with measurements.
 *  A. UI updates from background threads (wrong way + 4 right ways)
 *  B. Heavy CPU work: main thread vs background with progress + cancel
 *  C. Serial vs parallel execution of the same chunks
 *  D. Priority: priority queue ordering + OS thread priority competing for CPU
 */
class MainActivity : AppCompatActivity() {

    private val engine = ThreadingEngine()
    private val main = Handler(Looper.getMainLooper())
    private var heartbeat = 0
    private lateinit var heartbeatView: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var output: TextView
    private lateinit var timeline: TimelineView
    private var heavyJob: Job? = null

    private val tick = object : Runnable {
        override fun run() {
            heartbeat++
            heartbeatView.text = "UI heartbeat: $heartbeat ${if (heartbeat % 2 == 0) "●" else "○"}"
            main.postDelayed(this, 100)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Threading Lab"
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 12, 24, 32) }

        heartbeatView = TextView(this).apply { textSize = 17f; setTextColor(Color.rgb(25, 118, 210)) }
        col.addView(heartbeatView)
        col.addView(TextView(this).apply {
            text = "Updated by the main thread every 100 ms: if it stops, the UI is frozen."; textSize = 11f
        })

        col.addView(section("A. UI updates from background threads"))
        status = TextView(this).apply { id = R.id.status; text = "Status: idle"; textSize = 14f }  // wrap_content
        col.addView(status)
        col.addView(button(R.id.btn_ui, "Update UI from a background thread") { uiUpdates() })

        col.addView(section("B. Heavy work (count primes)"))
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        col.addView(progress)
        col.addView(button(R.id.btn_heavy_main, "Run on the MAIN thread (4,000,000 numbers)") { heavyOnMain() })
        col.addView(button(R.id.btn_heavy_bg, "Run in BACKGROUND with progress (10,000,000)") { heavyInBackground() })
        col.addView(button(R.id.btn_cancel, "Cancel background work") { heavyJob?.cancel() })

        col.addView(section("C. Serial vs parallel"))
        col.addView(button(R.id.btn_serial_parallel, "Run 4 chunks serially, then in parallel") { serialVsParallel() })

        col.addView(section("D. Priority"))
        col.addView(button(R.id.btn_priority_queue, "Priority queue: which job runs first?") { priorityQueue() })
        col.addView(button(R.id.btn_os_priority, "OS thread priority: compete for the CPU") { osPriority() })

        output = TextView(this).apply {
            id = R.id.output; textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(Color.BLACK); setPadding(0, 16, 0, 8)
        }
        timeline = TimelineView(this)
        col.addView(output)
        col.addView(timeline, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(ScrollView(this).apply { id = R.id.scroll; addView(col) })
    }

    override fun onStart() { super.onStart(); main.post(tick) }
    override fun onStop() { super.onStop(); main.removeCallbacks(tick) }

    private fun section(title: String) = TextView(this).apply {
        text = title; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setPadding(0, 24, 0, 4)
    }

    private fun button(id: Int, label: String, onClick: () -> Unit) = Button(this).apply {
        this.id = id; text = label; isAllCaps = false; setOnClickListener { onClick() }
    }

    private fun now() = System.nanoTime() / 1_000_000
    private fun thread() = Thread.currentThread().name

    // ------------------------------------------------------------------ A. UI updates

    private fun uiUpdates() {
        output.text = "Running UI-update experiment…"
        // Pause the heartbeat: its text changes keep a layout request pending, and Android's
        // thread check (ViewRootImpl.checkThread) only runs when a layout request reaches the root.
        main.removeCallbacks(tick)
        main.postDelayed({ uiUpdatesExperiment() }, 300)
    }

    private fun uiUpdatesExperiment() {
        val t0 = now()
        val records = Collections.synchronizedList(mutableListOf<ChunkRecord>())

        Thread({
            // Reliable check that we are NOT on the main (UI) thread.
            val offMain = Looper.myLooper() != Looper.getMainLooper()

            // WRONG: touching a View from a background thread. Android usually refuses with
            // CalledFromWrongThreadException; even when its best-effort check misses it, it is unsafe.
            val wrong = try {
                status.text = "Status: set from ${thread()} at ${now()}"
                null
            } catch (e: Throwable) {
                e.javaClass.name.substringAfterLast('.').substringAfterLast('$') + ": " + e.message
            }

            // WRONG (always caught): UI objects that need a Looper, like Toast, cannot be created
            // on a plain background thread.
            val toastError = try {
                android.widget.Toast.makeText(this, "from background", android.widget.Toast.LENGTH_SHORT).show()
                null
            } catch (e: Throwable) {
                e.javaClass.simpleName + ": " + e.message
            }

            // RIGHT: hand the update to the main thread, 4 different ways.
            fun hop(label: String, post: (Runnable) -> Unit) {
                val latch = CountDownLatch(1)
                val posted = now()
                val from = thread()
                post(Runnable {
                    status.text = "Status: updated via $label"
                    records += ChunkRecord(label, "posted from $from", posted - t0, now() - t0, thread())
                    latch.countDown()
                })
                latch.await()
            }
            hop("runOnUiThread") { runOnUiThread(it) }
            hop("View.post") { status.post(it) }
            hop("Handler(mainLooper)") { main.post(it) }

            lifecycleScope.launch(Dispatchers.Default) {
                val posted = now()
                val from = thread()
                withContext(Dispatchers.Main) {                     // coroutine way
                    status.text = "Status: updated via withContext(Main)"
                    records += ChunkRecord("withContext(Main)", "from $from", posted - t0, now() - t0, thread())
                }
                val outcome = UiUpdateOutcome(offMain, wrong, toastError, synchronized(records) { records.toList() })
                withContext(Dispatchers.Main) { showUiOutcome(outcome); main.post(tick) }   // resume heartbeat
            }
        }, "background-thread").start()
    }

    private fun showUiOutcome(o: UiUpdateOutcome) {
        output.text = buildString {
            appendLine("WRONG (View touched from 'background-thread'):")
            appendLine("  Looper check: ${if (o.offMainDetected) "NOT on the main thread" else "on main"}")
            appendLine("  TextView.setText → ${o.wrongThreadError ?: "no exception this time (Android's check is best-effort), still unsafe"}")
            appendLine("  Toast.makeText  → ${o.toastError ?: "no exception"}")
            appendLine()
            appendLine("RIGHT (posted to the main thread):")
            o.methods.forEach { appendLine("  ${it.id.padEnd(20)} ran on '${it.thread}' (${it.label}), ${it.endMs - it.startMs} ms after posting") }
        }
        timeline.show(LabResult("Hops to the main thread", o.methods.maxOfOrNull { it.endMs } ?: 0, o.methods))
        LabStore.uiUpdate = o
    }

    // ------------------------------------------------------------------ B. Heavy work

    private fun heavyOnMain() {
        output.text = "Counting primes on the MAIN thread…"
        val beats = heartbeat
        val t0 = now()
        var updates = 0
        val count = Primes.count(0, 4_000_000, onProgress = { p -> progress.progress = p; updates++ })   // blocks
        val total = now() - t0
        finishHeavy(HeavyOutcome("main thread", total, count, updates, heartbeat - beats, (total / 100).toInt(), false))
    }

    private fun heavyInBackground() {
        output.text = "Counting primes in the background…"
        progress.progress = 0
        val beats = heartbeat
        val t0 = now()
        var updatesOnMain = 0
        heavyJob = lifecycleScope.launch {
            val count = withContext(Dispatchers.Default) {               // heavy work OFF the main thread
                val ctx = coroutineContext
                var last = -1
                Primes.count(0, ThreadingEngine.HEAVY_LIMIT, isCancelled = { !ctx.isActive }) { p ->
                    if (p != last) {                                      // throttle: at most 101 UI updates
                        last = p
                        main.post { progress.progress = p; updatesOnMain++ }   // UI update ON the main thread
                    }
                }
            }
            val total = now() - t0
            finishHeavy(HeavyOutcome("background (Dispatchers.Default)", total, count, updatesOnMain,
                heartbeat - beats, (total / 100).toInt(), count < 0))
        }
        heavyJob?.invokeOnCompletion { cause ->
            if (cause != null) main.post {
                val total = now() - t0
                finishHeavy(HeavyOutcome("background (Dispatchers.Default)", total, -1, updatesOnMain,
                    heartbeat - beats, (total / 100).toInt(), true))
            }
        }
    }

    private fun finishHeavy(o: HeavyOutcome) {
        output.text = buildString {
            appendLine("Heavy work on: ${o.where}")
            appendLine(if (o.cancelled) "CANCELLED after ${o.totalMs} ms (at ${progress.progress} %)" else "Primes found: ${o.primes} in ${o.totalMs} ms")
            appendLine("Progress updates shown: ${o.progressUpdates}")
            appendLine("UI heartbeat: ${o.heartbeatTicks} / ~${o.expectedTicks} → ${if (o.uiResponsive) "RESPONSIVE" else "FROZEN"}")
        }
        LabStore.heavy += o
    }

    // ------------------------------------------------------------------ C. Serial vs parallel

    private fun serialVsParallel() {
        output.text = "Running serial, then parallel…"
        lifecycleScope.launch {
            val serial = withContext(Dispatchers.IO) { engine.serial() }
            val parallel = withContext(Dispatchers.IO) { engine.parallel() }
            output.text = buildString {
                appendLine("CPU cores: ${ThreadingEngine.CORES}")
                appendLine("Serial:   ${serial.totalMs} ms, ${serial.note}")
                appendLine("Parallel: ${parallel.totalMs} ms, ${parallel.note}")
                appendLine("Speed-up: ×${"%.2f".format(serial.totalMs.toDouble() / parallel.totalMs)}")
                appendLine("Serial finish order:   ${serial.chunks.sortedBy { it.order }.joinToString(" ") { it.id }}")
                appendLine("Parallel finish order: ${parallel.chunks.sortedBy { it.order }.joinToString(" ") { it.id }}")
            }
            timeline.show(serial, parallel)
            LabStore.labs += serial
            LabStore.labs += parallel
        }
    }

    // ------------------------------------------------------------------ D. Priority

    private fun priorityQueue() {
        output.text = "Running priority queue…"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { engine.priorityQueue() }
            output.text = r.note.replace(" | ", "\n")
            timeline.show(r)
            LabStore.labs += r
        }
    }

    /** Twice as many CPU-bound threads as cores: half at the LOWEST OS priority, half at DEFAULT. */
    private fun osPriority() {
        output.text = "Running OS priority experiment…"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                val t0 = now()
                val n = ThreadingEngine.CORES * 2
                val records = Collections.synchronizedList(mutableListOf<ChunkRecord>())
                val ready = CountDownLatch(n)
                val go = CountDownLatch(1)
                val threads = (0 until n).map { i ->
                    val low = i % 2 == 0
                    Thread({
                        Process.setThreadPriority(if (low) Process.THREAD_PRIORITY_LOWEST else Process.THREAD_PRIORITY_DEFAULT)
                        ready.countDown(); go.await()
                        val start = now()
                        val c = Primes.count(300_000, 1_100_000)
                        records += ChunkRecord(if (low) "L${i / 2 + 1}" else "D${i / 2 + 1}",
                            if (low) "LOWEST (nice 19)" else "DEFAULT (nice 0)", start - t0, now() - t0, thread(), c)
                    }, if (low) "low-prio-$i" else "default-prio-$i")
                }
                threads.forEach { it.start() }
                ready.await(); go.countDown()
                threads.forEach { it.join() }
                val recs = synchronized(records) { records.sortedBy { it.endMs } }
                val avgLow = recs.filter { it.id.startsWith("L") }.map { it.endMs }.average().toLong()
                val avgDef = recs.filter { it.id.startsWith("D") }.map { it.endMs }.average().toLong()
                LabResult("OS thread priority ($n threads on ${ThreadingEngine.CORES} cores)", now() - t0, recs,
                    "avg finish: DEFAULT = $avgDef ms, LOWEST = $avgLow ms (finished first: ${recs.first().id})")
            }
            output.text = r.note
            timeline.show(r)
            LabStore.labs += r
        }
    }
}
