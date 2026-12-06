// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "MapLibre Native PinPop line pattern",
    platforms: [.iOS(.v15)],
    products: [
        .library(name: "MapLibre", targets: ["MapLibre"]),
    ],
    targets: [
        .binaryTarget(name: "MapLibre", path: "MapLibre.xcframework"),
    ]
)
