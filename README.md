# Threading Lab: multi-threading on Android and iOS

Programs that run real multi-threaded experiments and **measure** them:

| Section | What it shows | Android (Kotlin) | iOS (Swift) |
|---|---|---|---|
| **A. UI updates** | Views may only be touched on the main thread; how to hop back to it | Real `CalledFromWrongThreadException`; `runOnUiThread`, `View.post`, `Handler(mainLooper)`, `withContext(Dispatchers.Main)` | Off-main detection (Main Thread Checker rule); `DispatchQueue.main.async`, `OperationQueue.main`, `MainActor.run`, `Task { @MainActor }` |
| **B. Heavy work** | CPU-heavy prime counting on the main thread (UI freezes) vs in the background with live progress and Cancel | `Dispatchers.Default` + throttled `Handler.post` progress + `Job.cancel()` | `DispatchQueue.global(qos: .userInitiated)` + `DispatchWorkItem.cancel()` |
| **C. Serial vs parallel** | The same 4 chunks on 1 thread vs many: speed-up, order, threads | `newSingleThreadExecutor` vs `newFixedThreadPool(cores)` | serial vs `.concurrent` `DispatchQueue` + `DispatchGroup` |
| **D. Priority** | Which task runs first when work waits; how OS priority / QoS affects CPU share | `ThreadPoolExecutor` + `PriorityBlockingQueue`; `Process.setThreadPriority` | `OperationQueue.queuePriority`; QoS `.userInteractive` vs `.background` |

A **UI heartbeat** (updated by the main thread every 100 ms) shows whether the UI is frozen, and a
**timeline** draws every task on a shared time axis.

📄 **Report with the measured results:** [REPORT.md](REPORT.md)

## Run it
**Android:** open `android/` in Android Studio, or use `./gradlew testDebugUnitTest` and
`./gradlew connectedDebugAndroidTest`.
**iOS (Mac + Xcode 15+):** `brew install xcodegen && cd ios && xcodegen generate && open ThreadingLab.xcodeproj`

Every push runs unit tests and UI tests on an Android emulator and an iPhone simulator. Results
and screenshots go to the [`results` branch](../../tree/results).

## Screenshots from the CI runs

**Android emulator**

| A. UI updates | B. Background + progress | C. Serial vs parallel | D. Priority queue | D. OS priority |
|---|---|---|---|---|
| ![](docs/screenshots/android/A_ui_updates.png) | ![](docs/screenshots/android/B2_heavy_background.png) | ![](docs/screenshots/android/C_serial_parallel.png) | ![](docs/screenshots/android/D1_priority_queue.png) | ![](docs/screenshots/android/D2_os_priority.png) |

**iPhone simulator**

| A. UI updates | C. Serial vs concurrent | D. OperationQueue priority | D. QoS competition |
|---|---|---|---|
| ![](docs/screenshots/ios/A_ui_updates.png) | ![](docs/screenshots/ios/C_serial_parallel.png) | ![](docs/screenshots/ios/D1_priority_queue.png) | ![](docs/screenshots/ios/D2_qos.png) |
