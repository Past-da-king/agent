import AgentProtocol
import XCTest

final class BuildFiveTests: XCTestCase {
    func testFingerprintIsFirstEightBytesOfFullPin() throws {
        let bytes = Data([0x03,0x2d,0x29,0x1d,0x5b,0x6e,0x0d,0xf9] + Array(repeating: UInt8(255), count: 24))
        let pin = bytes.base64EncodedString().replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "=", with: "")
        XCTAssertEqual(ServerHint.display(pin), "032D 291D 5B6E 0DF9")
        let ip = try XCTUnwrap(URL(string: ServerHint.address))
        XCTAssertTrue(ServerHint.matches(ip, pin: pin))
        XCTAssertFalse(ServerHint.matches(ip, pin: String(repeating: "A", count: 43)))
        XCTAssertTrue(ServerHint.matches(try XCTUnwrap(URL(string:"https://personal.example")), pin: pin))
    }

    func testWholeTakeAndResumeOffset() throws {
        let pcm = Data((0..<300_000).map { UInt8(truncatingIfNeeded: $0) })
        let take = try VoiceTake(id: "a-42", caption: "Read this", pcm: pcm)
        XCTAssertEqual(take.dictation as NSDictionary, ["id":"a-42", "caption":"Read this", "voice":true, "pending":true] as NSDictionary)
        XCTAssertEqual(take.start["bytes"] as? Int, pcm.count)
        XCTAssertEqual(take.finish["id"] as? String, "a-42")
        let first = try take.chunk(at: 0)
        XCTAssertNil(first["last"])
        let last = try take.chunk(at: 262144)
        XCTAssertEqual(last["last"] as? Bool, true)
        func bytes(_ body: [String:Any]) throws -> Data {
            let audio = try XCTUnwrap(body["audio"] as? [String:String])
            return try XCTUnwrap(Data(base64Encoded: audio["$b64"] ?? ""))
        }
        XCTAssertEqual(try bytes(first) + bytes(last), pcm)
        XCTAssertEqual(try bytes(take.chunk(at: 291000)), pcm.suffix(9000))
        XCTAssertThrowsError(try take.chunk(at: -1))
        XCTAssertThrowsError(try VoiceTake(id:"../bad", caption:"", pcm:pcm))
        XCTAssertThrowsError(try VoiceTake(id:"a", caption:"", pcm:Data(count:15998)))
    }

    func testVoiceHistory() {
        func source(_ kind: String, _ meta: String) -> VoiceSource? {
            ChatRow(id:"a", kind:kind, text:"Listen to this voice note.", createdAt:1, meta:meta).voiceSource
        }
        XCTAssertEqual(source("user", #"{"voice":{"file":"take-a.wav"},"dictation":{"pending":true}}"#), .note("take-a.wav"))
        XCTAssertEqual(source("voice_note", #"{"file":"reply.wav"}"#), .note("reply.wav"))
        XCTAssertEqual(source("user", #"{"attachments":[{"path":"/tmp/Voice note.m4a"}]}"#), .attachment("/tmp/Voice note.m4a"))
        XCTAssertNil(source("voice_note", #"{"file":"../oops.wav"}"#))
        XCTAssertNil(source("user", #"{"attachments":[{"path":"file.pdf"}]}"#))
    }
}

extension BuildFiveTests {
    func testUpgradeAndFailoverKeepCredentialsWithTheirPins() throws {
        let old = Data(#"{"address":"https://pc.example","fingerprint":"pc-pin","pass":"pc-only","name":"PC"}"#.utf8)
        let saved = try XCTUnwrap(PairedNode.restore(old))
        let server = PairedNode(address: URL(string:"https://server.example")!, fingerprint:"server-pin",
                                pass:"server-only", name:"Server", alternatives:[URL(string:"https://backup.example")!])
        let data = try JSONEncoder().encode(server.preferred(over: saved))
        let order = try XCTUnwrap(PairedNode.restore(data))
        let routes = order.flatMap(\.routes)
        XCTAssertEqual(routes.map(\.address.host), ["server.example","backup.example","pc.example"])
        XCTAssertEqual(routes.map(\.pass), ["server-only","server-only","pc-only"])
        XCTAssertEqual(routes.map(\.fingerprint), ["server-pin","server-pin","pc-pin"])
        XCTAssertEqual(saved[0].preferred(over: order).map(\.name), ["PC","Server"])
    }
}
