import XCTest

/// Runs every experiment in the app on the simulator, checks the machine-readable line the app
/// prints, and saves a screenshot per experiment.
final class ThreadingLabUITests: XCTestCase {

    private let app = XCUIApplication()
    private var outDir: URL? { ProcessInfo.processInfo.environment["SCREENSHOT_DIR"].map { URL(fileURLWithPath: $0) } }

    override func setUp() { continueAfterFailure = false }

    private func shot(_ name: String) {
        let s = XCUIScreen.main.screenshot()
        let a = XCTAttachment(screenshot: s); a.name = name; a.lifetime = .keepAlways; add(a)
        if let dir = outDir { try? s.pngRepresentation.write(to: dir.appendingPathComponent("\(name).png")) }
    }

    private func values(_ text: String) -> [String: String] {
        guard let open = text.lastIndex(of: "["), let close = text.lastIndex(of: "]") else { return [:] }
        var out: [String: String] = [:]
        for pair in text[text.index(after: open)..<close].split(separator: " ") {
            let kv = pair.split(separator: "=", maxSplits: 1)
            if kv.count == 2 { out[String(kv[0])] = String(kv[1]) }
        }
        return out
    }

    private func scrollToTop() { for _ in 0..<3 { app.scrollViews["scroll"].swipeDown() } }

    @discardableResult
    private func run(_ id: String, waitFor done: String, shotName: String, timeout: TimeInterval = 60) -> [String: String] {
        scrollToTop()
        let button = app.buttons[id]
        var tries = 0
        while !button.isHittable && tries < 4 { app.scrollViews["scroll"].swipeUp(); tries += 1 }
        button.tap()
        let output = app.staticTexts["output"]
        expectation(for: NSPredicate(format: "label CONTAINS %@", "Done: \(done)"), evaluatedWith: output)
        waitForExpectations(timeout: timeout)
        for _ in 0..<3 { app.scrollViews["scroll"].swipeUp() }
        sleep(1)
        shot(shotName)
        return values(output.label)
    }

    func testAllExperiments() {
        app.launch()
        XCTAssertTrue(app.buttons["ui"].waitForExistence(timeout: 15))
        sleep(1)

        let ui = run("ui", waitFor: "ui", shotName: "A_ui_updates")
        XCTAssertEqual(ui["wrongDetected"], "true")
        XCTAssertEqual(ui["hops"], "4")
        XCTAssertEqual(ui["allMain"], "true")

        let main = run("heavyMain", waitFor: "heavy-main", shotName: "B1_heavy_main")
        XCTAssertEqual(main["primes"], "41538")
        XCTAssertEqual(main["responsive"], "false", "blocking the main thread freezes the UI")

        let bg = run("heavyBg", waitFor: "heavy-background", shotName: "B2_heavy_background", timeout: 120)
        XCTAssertEqual(bg["primes"], "348513")
        XCTAssertEqual(bg["responsive"], "true")
        XCTAssertGreaterThanOrEqual(Int(bg["updates"] ?? "0") ?? 0, 50)

        // Cancel: start, then cancel shortly after
        scrollToTop()
        app.buttons["heavyBg"].tap()
        app.buttons["cancel"].tap()          // right away, while the work is still running
        let output = app.staticTexts["output"]
        expectation(for: NSPredicate(format: "label CONTAINS %@", "Done: heavy-background-cancelled"), evaluatedWith: output)
        waitForExpectations(timeout: 60)
        XCTAssertEqual(values(output.label)["cancelled"], "true")
        for _ in 0..<3 { app.scrollViews["scroll"].swipeUp() }
        shot("B3_cancelled")

        let sp = run("serialParallel", waitFor: "serialParallel", shotName: "C_serial_parallel", timeout: 180)
        XCTAssertEqual(sp["serialThreads"], "1")
        XCTAssertEqual(sp["serialOrder"], "C1,C2,C3,C4")
        XCTAssertEqual(sp["same"], "true")

        let pq = run("priorityQueue", waitFor: "priorityQueue", shotName: "D1_priority_queue")
        XCTAssertEqual(pq["order"], "e,c,b,f,a,d")

        run("qos", waitFor: "qos", shotName: "D2_qos", timeout: 180)
    }
}
