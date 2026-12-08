// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "NoxCore",
    defaultLocalization: "it",
    platforms: [.iOS(.v26), .macOS(.v26)],
    products: [
        .library(name: "NoxCore", targets: ["NoxCore"]),
    ],
    dependencies: [
        // libsodium: Argon2id (no CryptoKit equivalent) and Ed25519 with the 64-byte libsodium key layout and
        // deterministic signatures identical to the desktop clients. Pinned to a commit whose xcframework has
        // arm64 simulator slices.
        .package(url: "https://github.com/jedisct1/swift-sodium.git", revision: "19d6edbb70bce36891993518cd399a043153007a"),
    ],
    targets: [
        .target(
            name: "NoxCore",
            dependencies: [.product(name: "Clibsodium", package: "swift-sodium")],
            swiftSettings: [.swiftLanguageMode(.v6)]
        ),
        .testTarget(
            name: "NoxCoreTests",
            dependencies: ["NoxCore"],
            resources: [.copy("Resources/vectors")],
            swiftSettings: [.swiftLanguageMode(.v6)]
        ),
    ]
)
