// swift-tools-version: 6.0
import PackageDescription

// Pure Swift: no Kotlin import. The app connects it to its own framework with a small glue file.
let package = Package(
    name: "ADARNativeInference",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "ADARNativeInference", targets: ["ADARNativeInference"])],
    targets: [
        .target(name: "ADARNativeInference"),
        .testTarget(name: "ADARNativeInferenceTests", dependencies: ["ADARNativeInference"]),
    ]
)
