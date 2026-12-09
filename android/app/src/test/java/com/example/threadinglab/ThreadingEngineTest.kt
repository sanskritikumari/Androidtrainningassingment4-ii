package com.example.threadinglab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the threading engine (real threads, real CPU work). */
class ThreadingEngineTest {

    private val engine = ThreadingEngine()

    @Test fun primeCounting_isCorrect() {
        assertEquals(78_498, Primes.count(0, 1_000_000))
        assertEquals(ThreadingEngine.PRIMES_BELOW_LIMIT, engine.chunkRanges().sumOf { Primes.count(it.first, it.last + 1) })
    }

    @Test fun primeCounting_canBeCancelled_andReportsProgress() {
        val progress = mutableListOf<Int>()
        var calls = 0
        val r = Primes.count(0, ThreadingEngine.LIMIT, isCancelled = { ++calls > 10 }) { progress += it }
        assertEquals(-1, r)
        assertTrue("progress reported before cancelling", progress.size in 5..15)
    }

    @Test fun serial_usesOneThread_inSubmissionOrder() {
        val r = engine.serial()
        assertEquals(1, r.chunks.map { it.thread }.distinct().size)
        assertEquals(listOf("C1", "C2", "C3", "C4"), r.chunks.sortedBy { it.order }.map { it.id })
        r.chunks.sortedBy { it.order }.zipWithNext().forEach { (a, b) -> assertTrue(b.startMs >= a.endMs) }
        assertEquals(ThreadingEngine.PRIMES_BELOW_LIMIT, r.chunks.sumOf { it.result })
    }

    @Test fun parallel_isFasterOnMultipleCores_andGivesTheSameAnswer() {
        val serial = engine.serial()
        val parallel = engine.parallel()
        assertEquals(serial.chunks.sumOf { it.result }, parallel.chunks.sumOf { it.result })
        if (ThreadingEngine.CORES >= 2) {
            assertTrue("several threads", parallel.chunks.map { it.thread }.distinct().size > 1)
            assertTrue("parallel ${parallel.totalMs} ms < 85% of serial ${serial.totalMs} ms",
                parallel.totalMs < serial.totalMs * 0.85)
        }
    }

    @Test fun priorityQueue_runsHighestPriorityFirst() {
        val r = engine.priorityQueue()
        val ran = r.chunks.filter { it.id != "blocker" }.sortedBy { it.order }.map { it.id }
        // submitted a(LOW) b(NORMAL) c(HIGH) d(LOW) e(URGENT) f(NORMAL)
        assertEquals(listOf("e", "c", "b", "f", "a", "d"), ran)
    }
}
