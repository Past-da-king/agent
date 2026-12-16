import AgentProtocol
import XCTest

final class SharePayloadTests: XCTestCase {
    func testTextAndLinkRoundTrip() throws {
        let payload = SharePayload(text: "Check this listing", url: "https://example.com/item", note: "Can you summarise?")
        let url = try XCTUnwrap(payload.shareURL)
        let parsed = try XCTUnwrap(SharePayload(shareURL: url))
        XCTAssertEqual(parsed, payload)
        XCTAssertEqual(parsed.combinedText, "Can you summarise?\n\nCheck this listing\n\nhttps://example.com/item")
    }

    func testDeduplicatesURLAlreadyInsideText() {
        let combined = SharePayload.combine(
            note: "Look at this",
            text: "Article https://example.com/post",
            url: "https://example.com/post"
        )
        XCTAssertEqual(combined, "Look at this\n\nArticle https://example.com/post")
    }

    func testInlineFileRoundTripAndLimit() throws {
        let sample = Data("PDF-bytes-12345".utf8)
        let payload = SharePayload(note: "Invoice", inlineName: "../Folder/March Invoice.pdf", inlineMime: "application/pdf", inlineData: sample)
        let url = try XCTUnwrap(payload.shareURL)
        let parsed = try XCTUnwrap(SharePayload(shareURL: url))
        XCTAssertEqual(parsed.inlineName, "March Invoice.pdf")
        XCTAssertEqual(parsed.inlineMime, "application/pdf")
        XCTAssertEqual(parsed.inlineData, sample)
        XCTAssertFalse(parsed.usesPasteboard)

        let huge = Data(repeating: 7, count: SharePayload.inlineLimit + 1)
        let oversized = SharePayload(inlineName: "Big.bin", inlineMime: "application/octet-stream", inlineData: huge)
        XCTAssertNil(oversized.inlineData)
        XCTAssertNil(oversized.shareURL)
    }

    func testPasteboardAndAppGroupIDRoundTrip() throws {
        let paste = SharePayload(text: "Screenshot", usesPasteboard: true, pasteName: "Photo.jpg", pasteMime: "image/jpeg")
        let pasteURL = try XCTUnwrap(paste.shareURL)
        let parsedPaste = try XCTUnwrap(SharePayload(shareURL: pasteURL))
        XCTAssertTrue(parsedPaste.usesPasteboard)
        XCTAssertEqual(parsedPaste.pasteName, "Photo.jpg")
        XCTAssertEqual(parsedPaste.pasteMime, "image/jpeg")

        let grouped = SharePayload(id: "abc-123_XYZ")
        let groupURL = try XCTUnwrap(grouped.shareURL)
        let parsedGroup = try XCTUnwrap(SharePayload(shareURL: groupURL))
        XCTAssertEqual(parsedGroup.id, "abc-123_XYZ")
    }

    func testRejectsBadIDAndNonShareURL() throws {
        XCTAssertNil(SharePayload(shareURL: try XCTUnwrap(URL(string: "agent://pair?v=1"))))
        XCTAssertNil(SharePayload(shareURL: try XCTUnwrap(URL(string: "agent://share?id=../escape"))))
        XCTAssertNil(SharePayload(shareURL: try XCTUnwrap(URL(string: "agent://share"))))
        XCTAssertEqual(SharePayload.safeFilename("..hidden"), "hidden")
        XCTAssertEqual(SharePayload.safeFilename("C:\\Users\\a\\Doc.pdf"), "Doc.pdf")
    }

    func testImpetixAddressPrioritizedFirstInOffer() throws {
        let pin = String(repeating: "A", count: 43)
        let link = "agent://pair?v=1&u=https://172.17.0.1:7787,https://159.195.109.117:7787,https://100.80.1.2:7787&c=aBcd-E_FghiJklMnoPqr2w&fp=" + pin
        let offer = try PairOffer(link: link)
        XCTAssertEqual(offer.addresses.first?.absoluteString, ServerHint.address)
    }
}
