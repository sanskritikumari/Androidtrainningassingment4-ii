import Foundation

/// CPU-heavy work: count primes by trial division. Real computation, not sleep.
enum Primes {
    static func isPrime(_ n: Int) -> Bool {
        if n < 2 { return false }
        if n % 2 == 0 { return n == 2 }
        var d = 3
        while d * d <= n {
            if n % d == 0 { return false }
            d += 2
        }
        return true
    }

    /// Counts primes in from..<to, reporting 0...100 about every 1 % and returning -1 if cancelled.
    static func count(_ from: Int, _ to: Int,
                      isCancelled: () -> Bool = { false },
                      onProgress: (Int) -> Void = { _ in }) -> Int {
        var count = 0
        let step = max((to - from) / 100, 1)
        var nextReport = from + step
        for n in from..<to {
            if isPrime(n) { count += 1 }
            if n >= nextReport {
                if isCancelled() { return -1 }
                onProgress((n - from + 1) * 100 / (to - from))
                nextReport += step
            }
        }
        onProgress(100)
        return count
    }
}

/// One unit of work as it actually ran (times in ms since the run started).
struct ChunkRecord {
    let id: String
    let label: String
    let startMs: Int
    let endMs: Int
    let thread: String
    var result: Int = 0
    var order: Int = 0
}

struct LabResult {
    let title: String
    let totalMs: Int
    let chunks: [ChunkRecord]
    var note: String = ""
}

func nowMs() -> Int { Int(DispatchTime.now().uptimeNanoseconds / 1_000_000) }

/// Readable name of the current thread, plus its QoS class.
func threadDescription() -> String {
    let name = pthread_main_np() != 0 ? "main" : "thread-\(pthread_mach_thread_np(pthread_self()))"
    let qos: String
    switch qos_class_self() {
    case QOS_CLASS_USER_INTERACTIVE: qos = "userInteractive"
    case QOS_CLASS_USER_INITIATED: qos = "userInitiated"
    case QOS_CLASS_DEFAULT: qos = "default"
    case QOS_CLASS_UTILITY: qos = "utility"
    case QOS_CLASS_BACKGROUND: qos = "background"
    default: qos = "unspecified"
    }
    return "\(name) [\(qos)]"
}

/// Thread-safe list for records written from many threads.
final class Collector: @unchecked Sendable {
    private var items: [ChunkRecord] = []
    private let lock = NSLock()
    private var counter = 0
    func append(_ r: ChunkRecord) { lock.lock(); items.append(r); lock.unlock() }
    func nextOrder() -> Int { lock.lock(); defer { lock.unlock() }; counter += 1; return counter }
    var all: [ChunkRecord] { lock.lock(); defer { lock.unlock() }; return items }
}

/// GCD / OperationQueue experiments. No UIKit, so they are unit-tested directly.
/// Every method BLOCKS until its experiment ends, so call it from a background queue in the UI.
final class ThreadingEngine {

    static let limit = 1_000_000
    static let primesBelowLimit = 78_498
    static let cores = ProcessInfo.processInfo.activeProcessorCount
    /// The cancellable background job is bigger, so there is time to watch progress and cancel.
    static let heavyLimit = 5_000_000
    static let primesBelowHeavy = 348_513

    /// 4 chunks of similar cost (higher numbers are more expensive to test).
    func chunkRanges() -> [Range<Int>] {
        let b = [0, 350_000, 600_000, 810_000, Self.limit]
        return (0..<4).map { b[$0]..<b[$0 + 1] }
    }

    private func runChunks(_ title: String, on queue: DispatchQueue) -> LabResult {
        let t0 = nowMs()
        let out = Collector()
        let group = DispatchGroup()
        for (i, range) in chunkRanges().enumerated() {
            queue.async(group: group) {
                let start = nowMs()
                let c = Primes.count(range.lowerBound, range.upperBound)
                out.append(ChunkRecord(id: "C\(i + 1)", label: "primes in [\(range.lowerBound / 1000)k, \(range.upperBound / 1000)k)",
                                       startMs: start - t0, endMs: nowMs() - t0, thread: threadDescription(),
                                       result: c, order: out.nextOrder()))
            }
        }
        group.wait()
        let recs = out.all.sorted { $0.id < $1.id }
        let threads = Set(recs.map(\.thread)).count
        return LabResult(title: title, totalMs: nowMs() - t0, chunks: recs,
                         note: "\(threads) thread(s) on \(Self.cores) cores; total primes = \(recs.map(\.result).reduce(0, +))")
    }

    /// SERIAL queue: one block at a time, in FIFO order.
    func serial() -> LabResult {
        runChunks("Serial DispatchQueue", on: DispatchQueue(label: "lab.serial", qos: .userInitiated))
    }

    /// CONCURRENT queue: GCD runs the blocks at the same time on several threads.
    func parallel() -> LabResult {
        runChunks("Concurrent DispatchQueue", on: DispatchQueue(label: "lab.concurrent", qos: .userInitiated, attributes: .concurrent))
    }

    /// PRIORITY EXECUTION: an OperationQueue that runs one operation at a time. All operations are
    /// added while the queue is suspended, in MIXED order; on resume it always picks the highest
    /// queuePriority among the ready operations.
    func priorityQueue() -> LabResult {
        let t0 = nowMs()
        let out = Collector()
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        queue.isSuspended = true
        let submitted: [(Operation.QueuePriority, String, String)] = [
            (.low, "a", "LOW"), (.normal, "b", "NORMAL"), (.high, "c", "HIGH"),
            (.low, "d", "LOW"), (.veryHigh, "e", "VERY HIGH"), (.normal, "f", "NORMAL")
        ]
        for (i, (priority, name, label)) in submitted.enumerated() {
            let op = BlockOperation {
                let start = nowMs()
                let order = out.nextOrder()
                _ = Primes.count(100_000 * (i + 1), 100_000 * (i + 1) + 30_000)
                out.append(ChunkRecord(id: name, label: "\(label) (submitted #\(i + 1))", startMs: start - t0,
                                       endMs: nowMs() - t0, thread: threadDescription(), order: order))
            }
            op.queuePriority = priority
            queue.addOperation(op)
        }
        queue.isSuspended = false
        queue.waitUntilAllOperationsAreFinished()
        let recs = out.all.sorted { $0.order < $1.order }
        return LabResult(title: "OperationQueue priority (1 at a time)", totalMs: nowMs() - t0, chunks: recs,
                         note: "submitted: a(LOW) b(NORMAL) c(HIGH) d(LOW) e(VERY HIGH) f(NORMAL) | ran: " +
                               recs.map { "\($0.id)(\($0.label.components(separatedBy: " (").first ?? ""))" }.joined(separator: " → "))
    }

    /// QoS COMPETITION: twice as many CPU-bound blocks as cores, half at .userInteractive and half at
    /// .background, all released together. The scheduler favours the higher QoS.
    func qosCompetition() -> LabResult {
        let t0 = nowMs()
        let out = Collector()
        let group = DispatchGroup()
        let n = Self.cores * 2
        let gate = DispatchSemaphore(value: 0)
        for i in 0..<n {
            let high = i % 2 == 0
            let queue = DispatchQueue.global(qos: high ? .userInteractive : .background)
            queue.async(group: group) {
                gate.wait()
                let start = nowMs()
                let c = Primes.count(150_000, 200_000)
                out.append(ChunkRecord(id: high ? "H\(i / 2 + 1)" : "B\(i / 2 + 1)",
                                       label: high ? "userInteractive" : "background",
                                       startMs: start - t0, endMs: nowMs() - t0, thread: threadDescription(), result: c))
            }
        }
        Thread.sleep(forTimeInterval: 0.2)                 // let every block reach the gate
        for _ in 0..<n { gate.signal() }
        group.wait()
        let recs = out.all.sorted { $0.endMs < $1.endMs }
        func avg(_ prefix: String) -> Int {
            let e = recs.filter { $0.id.hasPrefix(prefix) }.map(\.endMs)
            return e.isEmpty ? 0 : e.reduce(0, +) / e.count
        }
        return LabResult(title: "QoS competition (\(n) blocks on \(Self.cores) cores)", totalMs: nowMs() - t0, chunks: recs,
                         note: "avg finish: userInteractive = \(avg("H")) ms, background = \(avg("B")) ms (finished first: \(recs.first?.id ?? "-"))")
    }
}
