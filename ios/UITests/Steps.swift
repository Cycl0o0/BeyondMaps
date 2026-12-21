import XCTest

/// Walks the app in the simulator through a list of steps, and keeps pictures of what it shows. The steps are the lines of
/// the file `STEPS` names, and the pictures go to the folder `SHOTS` names:
///
///     TEST_RUNNER_STEPS=/path/to/steps TEST_RUNNER_SHOTS=/path/to/folder xcodebuild test -scheme BeyondMaps …
///
/// A line is one of: `launch [arguments]`, `shot <name>`, `tap <x> <y>`, `double <x> <y>`, `press <label>`, `hold <x> <y> <seconds>`,
/// `drag <x> <y> <x> <y> [points a second]`, `type <text>`, `wait <seconds>`, `turn <portrait|left|right>`,
/// `tree <name>`. Points are counted from the top left of the screen. Without `STEPS` there is nothing to do.
final class Steps: XCTestCase {
    private let app = XCUIApplication()

    func testSteps() throws {
        let given = ProcessInfo.processInfo.environment
        guard let file = given["STEPS"] else { throw XCTSkip("no STEPS") }
        let shots = URL(fileURLWithPath: given["SHOTS"] ?? NSTemporaryDirectory())
        try FileManager.default.createDirectory(at: shots, withIntermediateDirectories: true)
        continueAfterFailure = true
        for line in try String(contentsOfFile: file, encoding: .utf8).split(separator: "\n") {
            let words = line.split(separator: " ", omittingEmptySubsequences: true).map(String.init)
            guard let step = words.first, !step.hasPrefix("#") else { continue }
            let rest = Array(words.dropFirst())
            func number(_ i: Int) -> Double { i < rest.count ? Double(rest[i]) ?? 0 : 0 }
            func point(_ i: Int) -> XCUICoordinate { app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: number(i), dy: number(i + 1))) }
            switch step {
            case "launch":
                app.launchArguments = rest
                app.launch()
            case "shot":
                try XCUIScreen.main.screenshot().pngRepresentation.write(to: shots.appendingPathComponent("\(rest.first ?? "shot").png"))
            case "tap":
                point(0).tap()
            case "double":
                point(0).doubleTap()
            case "press":
                let label = rest.joined(separator: " ")
                let found = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
                // Missing, it is said and the steps go on: a tap on nothing would end them.
                if found.waitForExistence(timeout: 5) { found.tap() } else { XCTFail("nothing is called \(label)") }
            case "system":
                // A question of the system, over the app.
                let label = rest.joined(separator: " ")
                let button = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons[label]
                if button.waitForExistence(timeout: 5) { button.tap() }
            case "hold":
                point(0).press(forDuration: number(2))
            case "drag":
                let speed = rest.count > 4 ? XCUIGestureVelocity(number(4)) : .default
                point(0).press(forDuration: 0.05, thenDragTo: point(2), withVelocity: speed, thenHoldForDuration: rest.count > 4 ? 0 : 0.3)
            case "type":
                app.typeText(rest.joined(separator: " "))
            case "wait":
                Thread.sleep(forTimeInterval: number(0))
            case "turn":
                XCUIDevice.shared.orientation = rest.first == "left" ? .landscapeLeft : rest.first == "right" ? .landscapeRight : .portrait
            case "tree":
                try app.debugDescription.write(to: shots.appendingPathComponent("\(rest.first ?? "tree").txt"), atomically: true, encoding: .utf8)
            default:
                XCTFail("no step is called \(step)")
            }
        }
    }
}
