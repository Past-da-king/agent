import Foundation
import Testing
@testable import AgentProtocol

struct BuildElevenTests {
    @Test func screenShareFramingRoundTripAndPartialChunks() {
        let jpeg1 = Data([0xFF, 0xD8, 0xFF, 0xE0, 0x11, 0x22, 0x33, 0xFF, 0xD9])
        let jpeg2 = Data(repeating: 0xAB, count: 4096)

        guard let encoded1 = ScreenShareWire.encodeFrame(jpeg1),
              let encoded2 = ScreenShareWire.encodeFrame(jpeg2) else {
            Issue.record("Failed to encode valid JPEG frames")
            return
        }
        let encodedStop = ScreenShareWire.encodeStop()

        // Prepend noise bytes to verify magic resync, then feed in uneven slices.
        var wire = Data([0x00, 0x99, 0x41, 0x01])
        wire.append(encoded1)
        wire.append(encoded2)
        wire.append(encodedStop)

        var parser = ScreenSharePacketParser()
        var decoded: [ScreenShareWire.Packet] = []
        var offset = 0
        let stepSizes = [2, 3, 7, 13, 512, 1024, 4096]
        var stepIdx = 0
        while offset < wire.count {
            let step = stepSizes[stepIdx % stepSizes.count]
            stepIdx += 1
            let end = min(wire.count, offset + step)
            decoded.append(contentsOf: parser.append(wire[offset..<end]))
            offset = end
        }

        #expect(decoded == [.frame(jpeg1), .frame(jpeg2), .stop])
    }

    @Test func screenShareRejectsEmptyAndOversizedPayloads() {
        #expect(ScreenShareWire.encodeFrame(Data()) == nil)
        let huge = Data(repeating: 0x01, count: ScreenShareWire.maxPayloadBytes + 1)
        #expect(ScreenShareWire.encodeFrame(huge) == nil)
    }

    @Test func screenShareThrottleAndScaler() {
        var throttle = ScreenShareThrottle(minInterval: 1.0)
        #expect(throttle.shouldAccept(at: 10.0) == true)
        #expect(throttle.shouldAccept(at: 10.4) == false)
        #expect(throttle.shouldAccept(at: 10.99) == false)
        #expect(throttle.shouldAccept(at: 11.0) == true)

        let scaledPortrait = ScreenShareScaler.scaledSize(width: 1179, height: 2556, maxLongestEdge: 720)
        #expect(scaledPortrait.height == 720)
        #expect(scaledPortrait.width % 2 == 0)
        #expect(scaledPortrait.width >= 330 && scaledPortrait.width <= 334)

        let small = ScreenShareScaler.scaledSize(width: 320, height: 480, maxLongestEdge: 720)
        #expect(small == (320, 480))
    }

    @Test func assistReplyFormatterCleansMarkdownAndOpenUI() {
        let raw = """
        ## Morning check

        - **Two helpers** are finishing [Studio launch](https://example.com)
        - Run `git status` when ready

        ```openui-lang
        root = Card([])
        ```
        """
        let outcome = AssistReplyFormatter.format(
            prompt: "What is running?",
            rawReply: raw,
            agentName: "Hina"
        )
        #expect(outcome.status == .answered)
        #expect(!outcome.reply.contains("openui-lang"))
        #expect(!outcome.reply.contains("**"))
        #expect(outcome.reply.contains("Morning check"))
        #expect(outcome.reply.contains("Studio launch"))
        #expect(!outcome.spoken.contains("\n"))
    }

    @Test func assistReplyFormatterHandlesWorkingFallbackAndNewestReply() {
        let working = AssistReplyFormatter.format(prompt: "Check CI", rawReply: nil, agentName: "Hina", stillWorking: true)
        #expect(working.status == .working)
        #expect(working.reply.contains("Hina is on it"))

        let rows = [
            ChatRow(id: "old", kind: "agent", text: "Earlier", createdAt: 1000),
            ChatRow(id: "user-1", kind: "user", text: "Check CI", createdAt: 5000),
            ChatRow(id: "bg", kind: "agent", text: "Hidden", createdAt: 5500, meta: #"{"visibility":"background"}"#),
            ChatRow(id: "reply-1", kind: "agent", text: "CI is green.", createdAt: 6000)
        ]
        let found = AssistReplyFormatter.newestReply(in: rows, after: 5000, ignoringIDs: ["old"])
        #expect(found?.id == "reply-1")
    }

    @Test func livePiPVisualMetricsReflectListeningSpeakingMutedAndScreenShare() {
        let listening = LivePiPVisualMetrics.compute(phase: .listening, muted: false, outputLevel: 0, time: 0.5, screenSharing: false)
        let speaking = LivePiPVisualMetrics.compute(phase: .speaking, muted: false, outputLevel: 0.85, time: 0.5, screenSharing: true)
        let muted = LivePiPVisualMetrics.compute(phase: .listening, muted: true, outputLevel: 0.5, time: 0.5, screenSharing: false)

        #expect(listening.mouthOpen == 0)
        #expect(listening.mascotAlpha == 1.0)
        #expect(speaking.mouthOpen > 0.5)
        #expect(speaking.mascotScale > listening.mascotScale)
        #expect(speaking.showScreenDot == true)
        #expect(muted.showMutedBadge == true)
        #expect(muted.mascotAlpha < 0.7)
        #expect(muted.mouthOpen == 0)
    }

    @Test func liveCallWireIncludesVideoFrameAndLookAtScreenTool() {
        let jpeg = Data([0xFF, 0xD8, 0xFF, 0xD9])
        let frame = LiveCallWire.videoFrame(jpeg: jpeg)
        let video = (frame["realtimeInput"] as? [String: Any])?["video"] as? [String: Any]
        #expect(video?["mimeType"] as? String == "image/jpeg")
        #expect(video?["data"] as? String == jpeg.base64EncodedString())

        let setup = LiveCallWire.setupMessage(modelName: "gemini-live", voice: "Kore", agentName: "Hina", userName: "Ayanda", targets: nil)
        let tools = ((setup["setup"] as? [String: Any])?["tools"] as? [[String: Any]])?.first?["functionDeclarations"] as? [[String: Any]] ?? []
        let names = tools.compactMap { $0["name"] as? String }
        #expect(names.contains("look_at_screen"))
        #expect(names.contains("start_work"))

        #expect(QuickLaunchCatalog.backTapSteps.count == 3)
        #expect(QuickLaunchCatalog.backTapSteps.last?.detail.contains("Ask Hina") == true)
    }
}
