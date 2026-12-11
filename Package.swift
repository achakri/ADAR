// swift-tools-version: 6.0
import PackageDescription

// So that Swift Package Manager can add ADAR by repository address, which needs a manifest at the root.
// Each package also keeps its own manifest, with its tests, in its folder.
let package = Package(
    name: "ADAR",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "ADARSwiftUI", targets: ["ADARSwiftUI"]),
        .library(name: "ADARNativeInference", targets: ["ADARNativeInference"]),
    ],
    targets: [
        .target(name: "ADARSwiftUI", path: "adar-ios/ADARSwiftUI/Sources/ADARSwiftUI"),
        .target(name: "ADARNativeInference", path: "adar-ios/ADARNativeInference/Sources/ADARNativeInference"),
    ]
)
