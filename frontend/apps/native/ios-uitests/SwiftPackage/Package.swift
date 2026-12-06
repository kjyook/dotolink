// swift-tools-version: 6.0

import PackageDescription

let package = Package(
  name: "PinPopShareExtensionContract",
  platforms: [.iOS(.v16), .macOS(.v13)],
  products: [
    .library(
      name: "PinPopShareExtensionContract",
      targets: ["PinPopShareExtensionContract"]
    ),
  ],
  targets: [
    .target(name: "PinPopShareExtensionContract"),
    .testTarget(
      name: "PinPopShareExtensionContractTests",
      dependencies: ["PinPopShareExtensionContract"]
    ),
  ]
)
