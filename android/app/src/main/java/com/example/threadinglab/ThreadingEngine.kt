package com.example.threadinglab

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** CPU-heavy work: count primes by trial division. Real computation, not sleep. */
object Primes {
    fun isPrime(n: Int): Boolean {
        if (n < 2) return false
        if (n % 2 == 0) return n == 2
        var d = 3
        while (d.toLong() * d <= n) {
            if (n % d == 0) return false
            d += 2
        }
        return true
    }

    /**
     * Counts primes in [from, to). Calls [onProgress] with 0..100 roughly every 1 %, and stops early
     * (returning -1) if [isCancelled] becomes true. Both are checked often, so cancellation is quick.
     */
    fun count(from: Int, to: Int, isCancelled: () -> Boolean = { false }, onProgress: (Int) -> Unit = {}): Int {
        var count = 0
        val step = maxOf((to - from) / 100, 1)
        var nextReport = from + step
        for (n in from until to) {
            if (isPrime(n)) count++
            if (n >= nextReport) {
                if (isCancelled()) return -1
                onProgress(((n - from + 1L) * 100 / (to - from)).toInt())
                nextReport += step
            }
        }
        onProgress(100)
        return count
    }
}

/** One unit of work as it actually ran (times in ms since the run started). */
data class ChunkRecord(
    val id: String, val label: String,
    val startMs: Long, val endMs: Long,
    val thread: String, val result: Int = 0, val order: Int = 0
)

data class LabResult(val title: String, val totalMs: Long, val chunks: List<ChunkRecord>, val note: String = "")

/** Thread / executor experiments. Pure Kotlin (no Android imports), so they are unit-tested on the JVM. */
class ThreadingEngine {

    companion object {
        /** Heavy-work size: primes below 2,000,000 (there are exactly 148,933). */
        const val LIMIT = 2_000_000
        const val PRIMES_BELOW_LIMIT = 148_933
        const val CHUNKS = 4
        val CORES: Int = Runtime.getRuntime().availableProcessors()
        /** The cancellable background job is bigger, so there is time to watch progress and cancel. */
        const val HEAVY_LIMIT = 10_000_000
        const val PRIMES_BELOW_HEAVY = 664_579
    }

    private fun now() = System.nanoTime() / 1_000_000

    /** The 4 chunks split the range so each has similar cost (higher numbers cost more). */
    fun chunkRanges(): List<IntRange> {
        val bounds = listOf(0, 700_000, 1_200_000, 1_620_000, LIMIT)
        return (0 until CHUNKS).map { bounds[it] until bounds[it + 1] }
    }

    private fun runChunks(title: String, executor: java.util.concurrent.ExecutorService, note: (List<ChunkRecord>) -> String): LabResult {
        val t0 = now()
        val records = Collections.synchronizedList(mutableListOf<ChunkRecord>())
        val finishOrder = AtomicInteger(0)
        val futures = chunkRanges().mapIndexed { i, range ->
            executor.submit {
                val start = now()
                val c = Primes.count(range.first, range.last + 1)
                records += ChunkRecord("C${i + 1}", "primes in [${range.first / 1000}k, ${(range.last + 1) / 1000}k)",
                    start - t0, now() - t0, Thread.currentThread().name, c, finishOrder.incrementAndGet())
            }
        }
        futures.forEach { it.get() }
        executor.shutdown()
        val sorted = synchronized(records) { records.sortedBy { it.id } }
        return LabResult(title, now() - t0, sorted, note(sorted))
    }

    /** SERIAL: one worker thread runs the chunks one after another, in submission order. */
    fun serial(): LabResult = runChunks("Serial (single-thread executor)", Executors.newSingleThreadExecutor { r ->
        Thread(r, "serial-worker")
    }) { recs -> "1 thread; total primes = ${recs.sumOf { it.result }}" }

    /** PARALLEL: a pool with one thread per CPU core runs the chunks at the same time. */
    fun parallel(): LabResult {
        val n = AtomicInteger(0)
        return runChunks("Parallel (pool of $CORES threads)", Executors.newFixedThreadPool(CORES) { r ->
            Thread(r, "pool-worker-${n.incrementAndGet()}")
        }) { recs -> "${recs.map { it.thread }.distinct().size} threads on $CORES cores; total primes = ${recs.sumOf { it.result }}" }
    }

    // ------------------------------------------------------------------ priority queue

    enum class Priority(val level: Int) { LOW(1), NORMAL(5), HIGH(8), URGENT(10) }

    /** A job the PriorityBlockingQueue can order: higher priority first, FIFO within a priority. */
    private class PrioritizedJob(
        val priority: Priority, val seq: Long, val name: String, val block: () -> Unit
    ) : Runnable, Comparable<PrioritizedJob> {
        override fun run() = block()
        override fun compareTo(other: PrioritizedJob): Int =
            if (priority != other.priority) other.priority.level - priority.level else seq.compareTo(other.seq)
    }

    /**
     * PRIORITY EXECUTION: one worker thread whose waiting queue is a PriorityBlockingQueue.
     * A "blocker" job keeps the worker busy while 6 jobs are submitted in MIXED order;
     * when the worker frees up, it always takes the highest-priority waiting job next.
     */
    fun priorityQueue(): LabResult {
        val t0 = now()
        val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, PriorityBlockingQueue<Runnable>())
        val records = Collections.synchronizedList(mutableListOf<ChunkRecord>())
        val startOrder = AtomicInteger(0)
        val seq = AtomicLong(0)
        val submitted = listOf(
            Priority.LOW to "a", Priority.NORMAL to "b", Priority.HIGH to "c",
            Priority.LOW to "d", Priority.URGENT to "e", Priority.NORMAL to "f"
        )
        val done = CountDownLatch(submitted.size + 1)

        fun job(priority: Priority, name: String, workFrom: Int) = PrioritizedJob(priority, seq.incrementAndGet(), name) {
            val start = now()
            val order = startOrder.incrementAndGet()
            Primes.count(workFrom, workFrom + 60_000)
            records += ChunkRecord(name, "${priority.name} (submitted #${submitted.indexOfFirst { it.second == name } + 1})",
                start - t0, now() - t0, Thread.currentThread().name, 0, order)
            done.countDown()
        }

        // 1) the blocker occupies the only worker thread
        executor.execute(PrioritizedJob(Priority.LOW, seq.incrementAndGet(), "blocker") {
            val start = now()
            startOrder.incrementAndGet()
            Thread.sleep(300)
            records += ChunkRecord("blocker", "keeps the worker busy", start - t0, now() - t0, Thread.currentThread().name, 0, 0)
            done.countDown()
        })
        Thread.sleep(50)                                   // make sure the blocker is running
        // 2) submit in mixed order while the worker is busy, so they wait in the priority queue
        submitted.forEachIndexed { i, (p, name) -> executor.execute(job(p, name, 100_000 * (i + 1))) }
        done.await()
        executor.shutdown()
        val sorted = synchronized(records) { records.sortedBy { it.startMs } }
        val order = sorted.filter { it.id != "blocker" }.joinToString(" → ") { "${it.id}(${it.label.substringBefore(" ")})" }
        return LabResult("Priority queue (1 worker, PriorityBlockingQueue)", now() - t0, sorted,
            "submitted: a(LOW) b(NORMAL) c(HIGH) d(LOW) e(URGENT) f(NORMAL) | ran: $order")
    }
}
