// swift-tools-version: 6.0
import PackageDescription

// Pure Swift: no Kotlin import. The app connects it to its own framework with a small glue file.
let package = Package(
    name: "ADARSwiftUI",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "ADARSwiftUI", targets: ["ADARSwiftUI"])],
    targets: [
        .target(name: "ADARSwiftUI"),
        .testTarget(name: "ADARSwiftUITests", dependencies: ["ADARSwiftUI"]),
    ]
)
