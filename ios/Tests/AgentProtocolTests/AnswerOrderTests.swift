import AgentProtocol
import Foundation
import XCTest

final class AnswerOrderTests: XCTestCase {
    private let serverPin = "Ay0pHVtuDfktuMQelJ_munqSGexdFbs8nhaawFC_Df0"
    private let pcPin = String(repeating: "D", count: 43)

    private func node(_ name: String, _ pin: String, _ url: String, priority: Int?) -> PairedNode {
        PairedNode(id: name, address: URL(string: url)!, fingerprint: pin, pass: "p", name: name, priority: priority)
    }

    func testServerPriorityZeroComesBeforePC() {
        let order = PairedNode.sortedForAnswerOrder([
            node("DESKTOP-MSHPVRG", pcPin, "https://192.168.1.36:7787", priority: 1),
            node("impetix", serverPin, ServerHint.address, priority: 0)
        ])
        XCTAssertEqual(order.map(\.name), ["impetix", "DESKTOP-MSHPVRG"])
    }

    func testNodeOrderIsFollowedEvenWhenItPutsPCFirst() {
        let order = PairedNode.sortedForAnswerOrder([
            node("impetix", serverPin, ServerHint.address, priority: 2),
            node("DESKTOP-MSHPVRG", pcPin, "https://192.168.1.36:7787", priority: 1)
        ])
        XCTAssertEqual(order.map(\.name), ["DESKTOP-MSHPVRG", "impetix"])
    }

    func testServerIsDefaultWhenNoOrderIsKnown() {
        let order = PairedNode.sortedForAnswerOrder([
            node("DESKTOP-MSHPVRG", pcPin, "https://192.168.1.36:7787", priority: nil),
            node("impetix", serverPin, ServerHint.address, priority: nil)
        ])
        XCTAssertEqual(order.first?.name, "impetix")
    }

    func testDevicesListRefreshesStalePCPriority() {
        let pc = node("DESKTOP-MSHPVRG", pcPin, "https://192.168.1.36:7787", priority: 0)
        let devices: [[String: Any]] = [
            ["id": "impetix", "name": "impetix", "roles": ["brain"], "priority": 0, "fp": serverPin, "urls": [ServerHint.address]],
            ["id": "DESKTOP-MSHPVRG", "name": "DESKTOP-MSHPVRG", "roles": ["brain"], "priority": 1, "fp": pcPin, "urls": ["https://192.168.1.36:7787"]]
        ]
        let merged = PairedNode.mergeMeshDevices(devices, current: [pc])
        XCTAssertEqual(merged.map(\.name), ["impetix", "DESKTOP-MSHPVRG"])
    }

    func testStatusLabelNeverNamesAMachine() {
        XCTAssertFalse(ConnectionStatus.online.rawValue.contains("DESKTOP"))
    }
}
