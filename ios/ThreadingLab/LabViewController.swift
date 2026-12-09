import UIKit

/// Threading Lab: 4 sections, each a real experiment with measurements.
///  A. UI updates from background threads (the rule + 4 ways to hop to main)
///  B. Heavy CPU work: main thread vs background with progress + cancel
///  C. Serial vs concurrent queues
///  D. Priority: OperationQueue priorities + QoS competition
final class LabViewController: UIViewController {

    private let engine = ThreadingEngine()
    private var heartbeat = 0
    private var heartbeatTimer: Timer?
    private let heartbeatLabel = UILabel()
    private let statusLabel = UILabel()
    private let progress = UIProgressView(progressViewStyle: .default)
    private let output = UILabel()
    private let timeline = TimelineView(frame: .zero)
    private var heavyItem: DispatchWorkItem?

    override func viewDidLoad() {
        super.viewDidLoad()
        title = "Threading Lab"
        view.backgroundColor = .systemBackground

        heartbeatLabel.font = .monospacedDigitSystemFont(ofSize: 16, weight: .semibold)
        heartbeatLabel.textColor = .systemBlue
        let hint = small("Updated by the main thread every 100 ms: if it stops, the UI is frozen.")
        statusLabel.text = "Status: idle"
        statusLabel.font = .preferredFont(forTextStyle: .subheadline)
        output.numberOfLines = 0
        output.font = .monospacedSystemFont(ofSize: 11, weight: .regular)
        output.accessibilityIdentifier = "output"

        let stack = UIStackView(arrangedSubviews: [
            heartbeatLabel, hint,
            header("A. UI updates from background threads"), statusLabel,
            button("Update UI from a background thread", "ui") { [weak self] in self?.uiUpdates() },
            header("B. Heavy work (count primes)"), progress,
            button("Run on the MAIN thread (500,000 numbers)", "heavyMain") { [weak self] in self?.heavyOnMain() },
            button("Run in BACKGROUND with progress (5,000,000)", "heavyBg") { [weak self] in self?.heavyInBackground() },
            button("Cancel background work", "cancel") { [weak self] in self?.heavyItem?.cancel() },
            header("C. Serial vs parallel"),
            button("Run 4 chunks on a serial, then a concurrent queue", "serialParallel") { [weak self] in self?.serialVsParallel() },
            header("D. Priority"),
            button("OperationQueue priority: which runs first?", "priorityQueue") { [weak self] in self?.priorityQueue() },
            button("QoS: userInteractive vs background", "qos") { [weak self] in self?.qos() },
            output, timeline
        ])
        stack.axis = .vertical
        stack.spacing = 8
        stack.translatesAutoresizingMaskIntoConstraints = false
        let scroll = UIScrollView()
        scroll.accessibilityIdentifier = "scroll"
        scroll.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(scroll)
        scroll.addSubview(stack)
        NSLayoutConstraint.activate([
            scroll.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            scroll.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            scroll.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            scroll.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            stack.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor, constant: 8),
            stack.leadingAnchor.constraint(equalTo: scroll.frameLayoutGuide.leadingAnchor, constant: 14),
            stack.trailingAnchor.constraint(equalTo: scroll.frameLayoutGuide.trailingAnchor, constant: -14),
            stack.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor, constant: -24)
        ])
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        heartbeatTimer = Timer.scheduledTimer(withTimeInterval: 0.1, repeats: true) { [weak self] _ in
            guard let self else { return }
            self.heartbeat += 1
            self.heartbeatLabel.text = "UI heartbeat: \(self.heartbeat) \(self.heartbeat % 2 == 0 ? "●" : "○")"
        }
    }

    // MARK: helpers

    private func small(_ text: String) -> UILabel {
        let l = UILabel(); l.text = text; l.numberOfLines = 0; l.font = .preferredFont(forTextStyle: .caption2); return l
    }
    private func header(_ text: String) -> UILabel {
        let l = UILabel(); l.text = text; l.font = .boldSystemFont(ofSize: 15); return l
    }
    private func button(_ title: String, _ id: String, _ action: @escaping () -> Void) -> UIButton {
        var c = UIButton.Configuration.tinted(); c.title = title
        let b = UIButton(configuration: c)
        b.accessibilityIdentifier = id
        b.addAction(UIAction { _ in action() }, for: .touchUpInside)
        return b
    }
    private func show(_ text: String) {
        output.text = text
        output.accessibilityLabel = text
    }

    // MARK: A. UI updates

    private func uiUpdates() {
        show("Running UI-update experiment…")
        let t0 = nowMs()
        let out = Collector()
        let worker = Thread {
            // WRONG: UIKit is main-thread-only. We detect it and refuse instead of touching the label
            // (doing it anyway is undefined behaviour; Xcode's Main Thread Checker flags it).
            let onMain = Thread.isMainThread
            let wrong = onMain ? "unexpectedly on main" :
                "refused: UIKit called on '\(threadDescription())' (Main Thread Checker: 'UI API called on a background thread')"

            // RIGHT: hand the update to the main thread, 4 different ways.
            func hop(_ label: String, _ post: (@escaping () -> Void) -> Void) {
                let done = DispatchSemaphore(value: 0)
                let posted = nowMs()
                let from = threadDescription()
                post {
                    self.statusLabel.text = "Status: updated via \(label)"
                    out.append(ChunkRecord(id: label, label: "posted from \(from)", startMs: posted - t0,
                                           endMs: nowMs() - t0, thread: threadDescription()))
                    done.signal()
                }
                done.wait()
            }
            hop("DispatchQueue.main.async") { block in DispatchQueue.main.async(execute: block) }
            hop("OperationQueue.main") { block in OperationQueue.main.addOperation(block) }
            hop("MainActor.run") { block in Task.detached { await MainActor.run { block() } } }
            hop("Task { @MainActor }") { block in Task { @MainActor in block() } }

            let recs = out.all
            DispatchQueue.main.async {
                var text = "WRONG (from 'background-thread'):\n  → \(wrong)\n\nRIGHT (posted to the main thread):\n"
                for r in recs { text += "  \(r.id) ran on '\(r.thread)', \(r.endMs - r.startMs) ms after posting\n" }
                text += "Done: ui\n[ui wrongDetected=\(!onMain) hops=\(recs.count) allMain=\(recs.allSatisfy { $0.thread.hasPrefix("main") })]"
                self.show(text)
                self.timeline.show(LabResult(title: "Hops to the main thread", totalMs: recs.map(\.endMs).max() ?? 0, chunks: recs))
            }
        }
        worker.name = "background-thread"
        worker.start()
    }

    // MARK: B. Heavy work

    private func heavyOnMain() {
        show("Counting primes on the MAIN thread…")
        let beats = heartbeat
        let t0 = nowMs()
        var updates = 0
        let count = Primes.count(0, 500_000) { p in self.progress.progress = Float(p) / 100; updates += 1 }  // blocks
        finishHeavy(where: "main", total: nowMs() - t0, primes: count, updates: updates, beats: heartbeat - beats)
    }

    private func heavyInBackground() {
        show("Counting primes in the background…")
        progress.progress = 0
        let beats = heartbeat
        let t0 = nowMs()
        var updatesOnMain = 0
        var item: DispatchWorkItem!
        item = DispatchWorkItem { [weak self] in
            var last = -1
            let count = Primes.count(0, ThreadingEngine.heavyLimit, isCancelled: { item.isCancelled }) { p in
                guard p != last else { return }                    // throttle: at most 101 UI updates
                last = p
                DispatchQueue.main.async { self?.progress.progress = Float(p) / 100; updatesOnMain += 1 }   // UI on main
            }
            item = nil                                             // break the item ↔ closure retain cycle
            DispatchQueue.main.async {
                guard let self else { return }
                self.finishHeavy(where: "background", total: nowMs() - t0, primes: count, updates: updatesOnMain,
                                 beats: self.heartbeat - beats)
            }
        }
        heavyItem = item
        DispatchQueue.global(qos: .userInitiated).async(execute: item)   // heavy work OFF the main thread
    }

    private func finishHeavy(where place: String, total: Int, primes: Int, updates: Int, beats: Int) {
        let expected = total / 100
        let responsive = expected == 0 || beats * 3 >= expected
        let cancelled = primes < 0
        show("""
        Heavy work on: \(place == "main" ? "main thread" : "background queue (.userInitiated)")
        \(cancelled ? "CANCELLED after \(total) ms (at \(Int(progress.progress * 100)) %)" : "Primes found: \(primes) in \(total) ms")
        Progress updates shown: \(updates)
        UI heartbeat: \(beats) / ~\(expected) → \(responsive ? "RESPONSIVE" : "FROZEN")
        Done: heavy-\(place)\(cancelled ? "-cancelled" : "")
        [heavy where=\(place) primes=\(primes) total=\(total) updates=\(updates) responsive=\(responsive) cancelled=\(cancelled)]
        """)
    }

    // MARK: C. Serial vs parallel

    private func serialVsParallel() {
        show("Running serial, then concurrent…")
        DispatchQueue.global(qos: .userInitiated).async {
            let s = self.engine.serial()
            let p = self.engine.parallel()
            let serialOrder = s.chunks.sorted { $0.order < $1.order }.map(\.id).joined(separator: ",")
            let parallelOrder = p.chunks.sorted { $0.order < $1.order }.map(\.id).joined(separator: ",")
            DispatchQueue.main.async {
                self.show("""
                CPU cores: \(ThreadingEngine.cores)
                Serial:     \(s.totalMs) ms, \(s.note)
                Concurrent: \(p.totalMs) ms, \(p.note)
                Speed-up: ×\(String(format: "%.2f", Double(s.totalMs) / Double(max(p.totalMs, 1))))
                Finish order: serial \(serialOrder) | concurrent \(parallelOrder)
                Done: serialParallel
                [sp serialThreads=\(Set(s.chunks.map(\.thread)).count) serialOrder=\(serialOrder) parallelThreads=\(Set(p.chunks.map(\.thread)).count) same=\(s.chunks.map(\.result).reduce(0, +) == p.chunks.map(\.result).reduce(0, +))]
                """)
                self.timeline.show(s, p)
            }
        }
    }

    // MARK: D. Priority

    private func priorityQueue() {
        show("Running OperationQueue priorities…")
        DispatchQueue.global(qos: .userInitiated).async {
            let r = self.engine.priorityQueue()
            DispatchQueue.main.async {
                self.show(r.note.replacingOccurrences(of: " | ", with: "\n") +
                          "\nDone: priorityQueue\n[pq order=\(r.chunks.map(\.id).joined(separator: ","))]")
                self.timeline.show(r)
            }
        }
    }

    private func qos() {
        show("Running QoS competition…")
        DispatchQueue.global(qos: .userInitiated).async {
            let r = self.engine.qosCompetition()
            DispatchQueue.main.async {
                self.show(r.note + "\nDone: qos\n[qos blocks=\(r.chunks.count)]")
                self.timeline.show(r)
            }
        }
    }
}
