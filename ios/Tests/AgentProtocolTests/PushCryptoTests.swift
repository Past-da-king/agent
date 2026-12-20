import AgentProtocol
import XCTest

final class PushCryptoTests: XCTestCase {
    /// The same vector the node's test (apps/desktop/test/apns.test.ts) produces: the node seals, this opens.
    func testOpensWhatTheNodeSealed() throws {
        #if canImport(CryptoKit)
        let key = Data((0..<32).map { UInt8($0) })
        let enc = "oKGio6SlpqeoqaqrnToID3/pStYMBKX/JRji5FLoPGD+2DtM9X0G6hbdECOv2JwSqEm6FQKmSO3bE411jw=="
        let opened = try XCTUnwrap(PushCrypto.open(enc, key: key))
        XCTAssertEqual(opened.title, "Hina")
        XCTAssertEqual(opened.body, "Deploy is live")
        let nonce = Data((0xa0...0xab).map { UInt8($0) })
        XCTAssertEqual(PushCrypto.seal(title: "Hina", body: "Deploy is live", key: key, nonce: nonce)?.count, enc.count)
        XCTAssertNil(PushCrypto.open(enc, key: Data(repeating: 9, count: 32)))
        XCTAssertNil(PushCrypto.open("not base64!", key: key))
        #endif
    }
}
