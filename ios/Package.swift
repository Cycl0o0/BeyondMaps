// swift-tools-version:5.9
import PackageDescription

// The engine of the app by itself, for its tests, which need no phone: `swift test`, in this folder. The app is made by
// the Xcode project, which takes the same files (project.yml).
let package = Package(
    name: "Engine",
    platforms: [.iOS(.v17), .macOS(.v14)],
    targets: [
        .target(name: "Engine", path: "BeyondMaps/Engine"),
        .testTarget(name: "EngineTests", dependencies: ["Engine"], path: "Tests/EngineTests"),
    ]
)
