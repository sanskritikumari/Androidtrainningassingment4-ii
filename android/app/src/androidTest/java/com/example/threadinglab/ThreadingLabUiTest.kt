package com.example.threadinglab

import android.graphics.Bitmap
import android.util.Log
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs every experiment in the real app on an emulator, checks the outcomes, saves screenshots + numbers. */
@RunWith(AndroidJUnit4::class)
class ThreadingLabUiTest {

    private lateinit var scenario: ActivityScenario<MainActivity>
    private val log = StringBuilder()

    private fun tap(id: Int) = scenario.onActivity { it.findViewById<Button>(id).performClick() }

    private fun waitUntil(what: String, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(100)
        assertTrue("timed out waiting for: $what", condition())
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    private fun screenshot(name: String) {
        onView(withId(R.id.output)).perform(scrollTo())
        Thread.sleep(500)
        runCatching {
            val bmp = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            TestStorage().openOutputFile("screenshots/$name.png").use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }.onFailure { Log.w("ThreadingLabUiTest", "screenshot failed", it) }
    }

    private fun logLab(r: LabResult) {
        log.appendLine("${r.title} | total=${r.totalMs}ms | ${r.note}")
        r.chunks.forEach {
            log.appendLine("    ${it.id.padEnd(18)} ${it.label.padEnd(32)} ${it.startMs.toString().padStart(5)} → ${it.endMs.toString().padStart(5)} ms  order=${it.order} thread=${it.thread}")
        }
    }

    @Test fun allExperiments() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            scenario = s
            Thread.sleep(1_000)
            log.appendLine("CPU cores: ${ThreadingEngine.CORES}")

            // A. UI updates
            tap(R.id.btn_ui)
            waitUntil("UI update experiment") { LabStore.uiUpdate != null }
            val ui = LabStore.uiUpdate!!
            assertTrue("background thread detected as NOT main", ui.offMainDetected)
            ui.wrongThreadError?.let { assertTrue(it, it.contains("CalledFromWrongThreadException")) }
            assertTrue("Toast from a background thread is rejected: ${ui.toastError}", ui.toastError?.contains("Looper.prepare") == true)
            assertEquals("4 hops to main", 4, ui.methods.size)
            assertTrue("every correct update ran on the main thread", ui.methods.all { it.thread == "main" })
            log.appendLine("A. off-main detected=${ui.offMainDetected}; setText off main → ${ui.wrongThreadError ?: "no exception (best-effort check missed it)"}; Toast off main → ${ui.toastError}")
            ui.methods.forEach { log.appendLine("A. ${it.id} ran on ${it.thread}, ${it.label}, latency ${it.endMs - it.startMs} ms") }
            screenshot("A_ui_updates")

            // B. Heavy work on the main thread: freezes
            tap(R.id.btn_heavy_main)
            waitUntil("heavy on main") { LabStore.heavy.size >= 1 }
            val onMain = LabStore.heavy[0]
            assertEquals("primes below 4M", 283_146, onMain.primes)
            assertFalse("main thread blocked → UI frozen ($onMain)", onMain.uiResponsive)
            screenshot("B1_heavy_main")

            // B. Heavy work in the background: responsive, with progress
            tap(R.id.btn_heavy_bg)
            waitUntil("heavy in background", 60_000) { LabStore.heavy.size >= 2 }
            val bg = LabStore.heavy[1]
            assertEquals("primes below 10M", ThreadingEngine.PRIMES_BELOW_HEAVY, bg.primes)
            assertTrue("UI responsive during background work", bg.uiResponsive)
            assertTrue("progress shown on the UI (${bg.progressUpdates})", bg.progressUpdates >= 50)
            screenshot("B2_heavy_background")

            // B. Cancel
            tap(R.id.btn_heavy_bg)
            Thread.sleep(150)
            tap(R.id.btn_cancel)
            waitUntil("cancelled run") { LabStore.heavy.size >= 3 }
            val cancelled = LabStore.heavy[2]
            assertTrue("run was cancelled (${cancelled})", cancelled.cancelled)
            assertTrue("stopped early", cancelled.totalMs < bg.totalMs)
            screenshot("B3_cancelled")
            LabStore.heavy.forEach {
                log.appendLine("B. ${it.where}: total=${it.totalMs}ms primes=${it.primes} progressUpdates=${it.progressUpdates} " +
                    "heartbeat=${it.heartbeatTicks}/${it.expectedTicks} responsive=${it.uiResponsive} cancelled=${it.cancelled}")
            }

            // C. Serial vs parallel
            tap(R.id.btn_serial_parallel)
            waitUntil("serial + parallel", 90_000) { LabStore.labs.size >= 2 }
            val serial = LabStore.labs[0]
            val parallel = LabStore.labs[1]
            assertEquals("serial uses one thread", 1, serial.chunks.map { it.thread }.distinct().size)
            assertEquals(listOf("C1", "C2", "C3", "C4"), serial.chunks.sortedBy { it.order }.map { it.id })
            assertEquals(serial.chunks.sumOf { it.result }, parallel.chunks.sumOf { it.result })
            if (ThreadingEngine.CORES >= 2) assertTrue("parallel uses several threads", parallel.chunks.map { it.thread }.distinct().size > 1)
            logLab(serial); logLab(parallel)
            log.appendLine("C. speed-up ×${"%.2f".format(serial.totalMs.toDouble() / parallel.totalMs)}")
            screenshot("C_serial_parallel")

            // D. Priority queue
            tap(R.id.btn_priority_queue)
            waitUntil("priority queue") { LabStore.labs.size >= 3 }
            val pq = LabStore.labs[2]
            assertEquals(listOf("e", "c", "b", "f", "a", "d"),
                pq.chunks.filter { it.id != "blocker" }.sortedBy { it.order }.map { it.id })
            logLab(pq)
            screenshot("D1_priority_queue")

            // D. OS thread priority (measured, scheduler-dependent: recorded, not asserted)
            tap(R.id.btn_os_priority)
            waitUntil("OS priority", 90_000) { LabStore.labs.size >= 4 }
            logLab(LabStore.labs[3])
            screenshot("D2_os_priority")

            TestStorage().openOutputFile("threading-results-android.txt").use { it.write(log.toString().toByteArray()) }
        }
    }
}
