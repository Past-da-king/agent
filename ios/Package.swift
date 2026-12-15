// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "AgentProtocol",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "AgentProtocol", targets: ["AgentProtocol"])],
    targets: [.target(name: "AgentProtocol"), .testTarget(name: "AgentProtocolTests", dependencies: ["AgentProtocol"])]
)
