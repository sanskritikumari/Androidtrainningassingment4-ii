# Project Report: Multi-threading: UI Updates, Background Work, Parallel & Serial Tasks, Priorities

**Assignment 4(ii):** Create programs of multi-threading executions on UI updates, background
operations for heavy work, parallel & serial tasks; understand priority executions.
**Platforms:** Android (Kotlin: threads, executors, coroutines) and iOS (Swift: GCD, OperationQueue, Swift concurrency)
**Repository:** https://github.com/sanskritikumari/Androidtrainningassingment4-ii
**Date:** December 2026

---

## 1. Abstract

**Threading Lab** is an Android app and an iOS app that run four groups of real multi-threading
experiments and measure them:

- **A.** How UI updates must reach the main thread.
- **B.** Heavy CPU work on the main thread vs in the background, with live progress and
  cancellation.
- **C.** Serial vs parallel execution of the same work.
- **D.** How priority decides which task runs first and which thread gets the CPU.

The heavy work is real computation (counting primes), not `sleep`. Both apps were run on a real
**Android 10 emulator (2 cores)** and **iPhone simulator (3 cores)** in GitHub Actions. Every number
below comes from those runs (`docs/threading-results-android.txt`,
`docs/threading-results-ios.txt`).

## 2. Concepts

| Concept | Meaning |
|---|---|
| **Main / UI thread** | The one thread that draws the UI and handles input. UI toolkits are not thread-safe, so views may only be touched here. |
| **Background (worker) thread** | Any other thread, used for slow work so the main thread stays free. |
| **Serial execution** | One task at a time, in order. Simple and predictable, but total time = sum. |
| **Parallel execution** | Several tasks at once on several threads/cores. Faster for CPU work, but the order isn't guaranteed and shared state needs protection. |
| **Thread pool / queue** | Reusable threads fed by a queue of tasks (`ExecutorService`, `DispatchQueue`, `OperationQueue`, coroutine dispatchers). |
| **Priority (queue level)** | Which *waiting* task is started next when a worker becomes free. |
| **Priority (OS level)** | How much CPU time the scheduler gives a *running* thread (Linux nice value on Android, QoS class on iOS). |

## 3. What was built

| Section | Android | iOS |
|---|---|---|
| A. UI updates | Background `Thread` tries `TextView.setText` and `Toast`, then hops via `runOnUiThread`, `View.post`, `Handler(mainLooper)`, `withContext(Dispatchers.Main)` | Background `Thread` detects it is off-main, then hops via `DispatchQueue.main.async`, `OperationQueue.main`, `MainActor.run`, `Task { @MainActor }` |
| B. Heavy work | Primes < 4 M **on main**; primes < 10 M on `Dispatchers.Default` with throttled progress (`Handler.post`) and `Job.cancel()` | Primes < 0.5 M **on main**; primes < 5 M on `DispatchQueue.global(qos: .userInitiated)` with throttled progress and `DispatchWorkItem.cancel()` |
| C. Serial vs parallel | 4 chunks (primes < 2 M) on `newSingleThreadExecutor` vs `newFixedThreadPool(cores)` | 4 chunks (primes < 1 M) on a serial vs a `.concurrent` `DispatchQueue` + `DispatchGroup` |
| D. Priority (queue) | `ThreadPoolExecutor(1 worker, PriorityBlockingQueue)`: blocker + 6 jobs in mixed order | `OperationQueue(maxConcurrent = 1)`: 6 operations with `queuePriority`, added while suspended |
| D. Priority (OS) | 2 × cores CPU-bound threads: half `THREAD_PRIORITY_LOWEST` (nice 19), half `DEFAULT` (nice 0) | 2 × cores CPU-bound blocks: half QoS `.userInteractive`, half `.background` |

The app shows a **UI heartbeat** (the main thread increments it every 100 ms, so it stops when the
main thread is blocked), a **progress bar**, the numbers, and a **timeline** of every task.

## 4. Measured results

### A. UI updates from background threads

| | Android (emulator) | iOS (simulator) |
|---|---|---|
| Thread check from the worker | `Looper.myLooper() != mainLooper` → **off main** | `Thread.isMainThread == false` → **off main** |
| Touching a view off-main | `TextView.setText`: **no exception in our runs** (see note) | Refused by our guard. UIKit is main-thread-only, and Xcode's Main Thread Checker flags "UI API called on a background thread". |
| UI object that needs a Looper | `Toast.makeText`: **`RuntimeException: Can't toast on a thread that has not called Looper.prepare()`** | n/a |
| `runOnUiThread` / `DispatchQueue.main.async` | ran on **main**, 18 ms after posting | ran on **main** |
| `View.post` / `OperationQueue.main` | ran on **main**, 25 ms | ran on **main** |
| `Handler(mainLooper).post` / `MainActor.run` | ran on **main**, 28 ms | ran on **main** |
| `withContext(Dispatchers.Main)` / `Task { @MainActor }` | ran on **main**, 3 ms | ran on **main** |

**Note: Android's view thread check is best-effort.** `CalledFromWrongThreadException` is thrown
by `ViewRootImpl.checkThread()`, which only runs when a layout request travels all the way up to
the window root. If any ancestor already has a layout pending (our heartbeat label changes every
100 ms), the request stops early and **nothing is thrown, but the update is still a data race**.
Even with the heartbeat paused, the check didn't fire on this emulator. The lesson: *no exception
does not mean it is safe*. Always post UI work to the main thread, and use an explicit check
(`Looper.myLooper() == Looper.getMainLooper()`, `Thread.isMainThread`) when in doubt.

### B. Heavy work: main thread vs background

| | Work | Time | Heartbeat ticks (got / expected) | UI | Progress updates |
|---|---|---|---|---|---|
| Android, **main thread** | primes < 4,000,000 → 283,146 | 543 ms | **0 / 5** | ❌ **frozen** (the progress bar jumped straight to 100 %) | 100, none visible |
| Android, **background** | primes < 10,000,000 → 664,579 | 4,224 ms | **40 / 42** | ✅ responsive | **100** shown live |
| Android, background + **Cancel** | stopped at about 12 % | **286 ms** | 2 / 2 | ✅ | 12 |
| iOS, **main thread** | primes < 500,000 → 41,538 | — | ticks ≈ 0 | ❌ **frozen** (UI test: `responsive=false`) | — |
| iOS, **background** | primes < 5,000,000 → 348,513 | — | — | ✅ responsive (`responsive=true`) | ≥ 50 shown live |
| iOS, background + **Cancel** | stopped early | — | — | ✅ (`cancelled=true`) | — |

The same computation that froze the UI on the main thread ran with a fully responsive UI in the
background, even though it was about 8× longer. Progress was throttled to at most 101 main-thread
posts (one per 1 %), so the UI was never flooded. Cancellation is **cooperative**: the worker
checks `isActive` / `isCancelled` every 1 % and stops within milliseconds.

### C. Serial vs parallel (same 4 chunks)

| | Serial | Parallel | Speed-up | Threads | Finish order |
|---|---|---|---|---|---|
| Android (2 cores) | 237 ms | **136 ms** | **×1.74** | 1 → 2 | serial C1 C2 C3 C4 (always); parallel varies |
| iOS (3 cores) | 411 ms | **181 ms** | **×2.27** | 1 → 3 | serial C1 C2 C3 C4 (always); parallel e.g. C3 C2 C1 C4 |

- **Serial**: one thread, each chunk starts exactly when the previous ends, always in submission
  order. Total = sum.
- **Parallel**: chunks overlap (two or three bars at once on the timeline), total ≈ sum ÷ cores.
  The speed-up is capped by the number of cores (×1.74 on 2 cores, ×2.27 on 3). The finish order
  depends on the scheduler.
- Both produce the **same answer** (148,933 / 78,498 primes). Splitting the work doesn't change the
  result, only the time.

### D. Priority

**Queue priority: which waiting task starts next** (both platforms, deterministic):

| Submitted order | a LOW | b NORMAL | c HIGH | d LOW | e URGENT / VERY HIGH | f NORMAL |
|---|---|---|---|---|---|---|
| **Run order (Android & iOS)** | 5th | 3rd | 2nd | 6th | **1st** | 4th |

Recorded order: **e → c → b → f → a → d** on both platforms. Higher priority always ran first, and
equal priorities kept their submission order (b before f, a before d). This needs a **bottleneck**
(1 worker). With free workers, everything starts immediately and priority has nothing to decide.

**OS priority: who gets the CPU** (twice as many busy threads as cores):

| Platform | High-priority group | Low-priority group |
|---|---|---|
| Android (nice 0 vs nice 19, 4 threads / 2 cores) | DEFAULT finished at **118 ms** on average | LOWEST finished at **207 ms** on average (about 1.75× later) |
| iOS (QoS, 6 blocks / 3 cores) | `.userInteractive` finished at **~206 ms** | `.background` **didn't start until 24–27 s later** and finished at **27–60 s** |

All threads did identical work, so the difference is scheduling alone. On Android, the scheduler
gave the default-priority threads most of the CPU until they finished. On iOS, QoS is far
stronger: `.background` work is deliberately deprioritised (and throttled) while anything more
important wants the CPU. That's correct for tasks like indexing or backups, and it's why
user-facing work must never use `.background`.

## 5. Rules learned

1. **Only the main thread touches the UI.** Do the work in the background, then hop back:
   `withContext(Dispatchers.Main)` / `runOnUiThread` / `View.post` on Android;
   `DispatchQueue.main.async` / `@MainActor` / `MainActor.run` on iOS.
2. **Never run heavy work on the main thread.** Even 0.5 s froze the UI completely (0 heartbeat
   ticks). On Android, about 5 s causes "App Not Responding".
3. **Report progress sparingly and make work cancellable.** Throttle UI updates (here 1 per 1 %),
   check for cancellation inside loops, and cancel when the user leaves the screen.
4. **Serial when order or exclusive access matters; parallel for independent CPU work.** Parallel
   speed-up is limited by the number of cores and costs order and simplicity.
5. **Queue priority picks what starts next; OS priority / QoS decides CPU share.** Use priorities
   to keep user-visible work fast (`userInteractive` / `userInitiated`, default priority), and put
   maintenance work at low priority (`background`, `utility`, `THREAD_PRIORITY_BACKGROUND`).
6. **A missing crash isn't proof of safety.** The best-effort Android view check proved it.

## 6. Problems found while running it (and fixed)

| Problem | Cause | Fix |
|---|---|---|
| Wrong-thread `setText` didn't throw | `checkThread` only runs when a layout request reaches the root; the heartbeat kept one pending | Added an explicit Looper check and the always-rejected `Toast` case; documented the best-effort behaviour |
| Cancel test found nothing to cancel | Background job finished (about 0.4 s) before Cancel was tapped | Bigger job (10 M / 5 M numbers), Cancel tapped immediately |
| Main-thread freeze not detected | 1 M numbers took under 100 ms, shorter than one heartbeat | 4 M numbers on Android (about 0.5 s) |
| QoS test took 129 s | `.background` blocks are heavily throttled while the simulator is busy | Workload reduced 40×; the long *start delay* remains, and is the finding |

## 7. Testing

| Platform | Tests | Result |
|---|---|---|
| Android, JVM | `ThreadingEngineTest`: prime counts, cancellation + progress, serial order, parallel speed-up and same answer, priority order | ✅ 5 / 5 passed |
| Android, emulator | `ThreadingLabUiTest`: runs all 7 experiments in the app, checks threads, exceptions, freeze vs responsive, progress, cancel, order and priority | ✅ passed |
| iOS, simulator | `ThreadingEngineTests`: the same engine checks plus QoS | ✅ 5 / 5 passed |
| iOS, simulator | `ThreadingLabUITests`: runs all 7 experiments in the app | ✅ passed |

Every push runs everything in GitHub Actions and publishes the numbers and screenshots to the
[`results` branch](../../tree/results). The Android APK is attached to the `latest` release.

## 8. Conclusion

The experiments show the full threading picture with real numbers:
- **Main thread:** UI work must happen there and heavy work must not. Blocking it for half a
  second froze the app, while the same work in the background ran with a responsive UI, live
  progress and instant cancellation.
- **Serial vs parallel:** serial gave a guaranteed order, and parallel gave up to ×2.27 on 3 cores.
- **Priority:** queue priority decided the start order exactly (e → c → b → f → a → d), and OS
  priority/QoS decided CPU share, from 1.75× slower at nice 19 on Android to tens of seconds of
  waiting for `.background` QoS on iOS.
