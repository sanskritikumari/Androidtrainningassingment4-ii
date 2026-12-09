import XCTest
@testable import ThreadingLab

/// Unit tests for the GCD / OperationQueue experiments (hosted in the app, real threads and CPU work).
/// Measurements are appended to $SCREENSHOT_DIR/threading-results-ios.txt for the report.
final class ThreadingEngineTests: XCTestCase {

    private let engine = ThreadingEngine()

    private func save(_ r: LabResult) {
        var text = "\(r.title) | total=\(r.totalMs)ms | \(r.note)\n"
        for c in r.chunks {
            text += "    \(c.id.padding(toLength: 6, withPad: " ", startingAt: 0)) \(c.label.padding(toLength: 30, withPad: " ", startingAt: 0)) " +
                    "\(String(format: "%5d", c.startMs)) → \(String(format: "%5d", c.endMs)) ms  order=\(c.order) thread=\(c.thread)\n"
        }
        guard let dir = ProcessInfo.processInfo.environment["SCREENSHOT_DIR"], let data = text.data(using: .utf8) else { return }
        let url = URL(fileURLWithPath: dir).appendingPathComponent("threading-results-ios.txt")
        if let h = try? FileHandle(forWritingTo: url) { h.seekToEndOfFile(); h.write(data); try? h.close() }
        else { try? data.write(to: url) }
    }

    func test1_primeCounting_isCorrect_andCancellable() {
        XCTAssertEqual(Primes.count(0, 500_000), 41_538)
        XCTAssertEqual(engine.chunkRanges().map { Primes.count($0.lowerBound, $0.upperBound) }.reduce(0, +),
                       ThreadingEngine.primesBelowLimit)
        var calls = 0
        var reports = 0
        XCTAssertEqual(Primes.count(0, ThreadingEngine.limit, isCancelled: { calls += 1; return calls > 10 }) { _ in reports += 1 }, -1)
        XCTAssertEqual(reports, 10)
    }

    func test2_serialQueue_oneAtATime_inOrder() {
        let r = engine.serial()
        save(r)
        let ordered = r.chunks.sorted { $0.order < $1.order }
        XCTAssertEqual(ordered.map(\.id), ["C1", "C2", "C3", "C4"])
        for (a, b) in zip(ordered, ordered.dropFirst()) { XCTAssertGreaterThanOrEqual(b.startMs, a.endMs) }
        XCTAssertEqual(r.chunks.map(\.result).reduce(0, +), ThreadingEngine.primesBelowLimit)
    }

    func test3_concurrentQueue_parallel_sameAnswer() {
        let s = engine.serial()
        let p = engine.parallel()
        save(p)
        XCTAssertEqual(p.chunks.map(\.result).reduce(0, +), s.chunks.map(\.result).reduce(0, +))
        if ThreadingEngine.cores >= 2 {
            XCTAssertGreaterThan(Set(p.chunks.map(\.thread)).count, 1)
            XCTAssertLessThan(Double(p.totalMs), Double(s.totalMs) * 0.85, "parallel \(p.totalMs) vs serial \(s.totalMs)")
        }
    }

    func test4_operationQueue_highestPriorityFirst() {
        let r = engine.priorityQueue()
        save(r)
        // submitted a(LOW) b(NORMAL) c(HIGH) d(LOW) e(VERY HIGH) f(NORMAL)
        XCTAssertEqual(r.chunks.map(\.id), ["e", "c", "b", "f", "a", "d"])
    }

    func test5_qosCompetition_recordsBothClasses() {
        let r = engine.qosCompetition()
        save(r)
        XCTAssertEqual(r.chunks.count, ThreadingEngine.cores * 2)
        XCTAssertTrue(r.chunks.contains { $0.thread.contains("userInteractive") })
        XCTAssertTrue(r.chunks.contains { $0.thread.contains("background") })
    }
}
