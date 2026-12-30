// swift-tools-version: 6.0
// SPDX-License-Identifier: MIT
// Chaos VR iOS 17+ xtool + SwiftPM package.

import PackageDescription

let package = Package(
    name: "ChaosVRApp",
    platforms: [
        .iOS(.v17),
        .macOS(.v14),
    ],
    products: [
        // Automatic library product required by xtool (`product: ChaosVRApp` in xtool.yml).
        .library(
            name: "ChaosVRApp",
            targets: ["ChaosVRApp"]
        ),
        .library(
            name: "ChaosVRCore",
            targets: ["ChaosVRCore"]
        ),
    ],
    targets: [
        .target(
            name: "ChaosVRCore",
            path: "ChaosVR",
            exclude: ["Resources"]
        ),
        .target(
            name: "ChaosVRApp",
            dependencies: ["ChaosVRCore"],
            path: "Sources/ChaosVRApp"
        ),
        .testTarget(
            name: "ChaosVRCoreTests",
            dependencies: ["ChaosVRCore"],
            path: "Tests/ChaosVRCoreTests"
        ),
    ]
)
