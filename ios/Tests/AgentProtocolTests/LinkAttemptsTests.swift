import Foundation
import Testing
#if canImport(Glibc)
import Glibc
#else
import Darwin
#endif
@testable import AgentProtocol

/// Never comes back, and does not care about being cancelled: what a socket on a dead route does.
@MainActor private func never() async { await withCheckedContinuation { stuck.append($0) } }
@MainActor private var stuck: [CheckedContinuation<Void, Never>] = []

/// A real listening socket that accepts (the kernel does) and never says a word.
private final class SilentServer {
    let fd: Int32
    let port: UInt16
    init() {
        #if canImport(Glibc)
        fd = socket(AF_INET, Int32(SOCK_STREAM.rawValue), 0)
        #else
        fd = socket(AF_INET, SOCK_STREAM, 0)
        #endif
        var address = sockaddr_in()
        address.sin_family = sa_family_t(AF_INET)
        address.sin_addr.s_addr = UInt32(0x7F00_0001).bigEndian
        var size = socklen_t(MemoryLayout<sockaddr_in>.size)
        let listening = fd
        port = withUnsafeMutablePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                _ = bind(listening, $0, size)
                listen(listening, 8)
                getsockname(listening, $0, &size)
            }
            return UInt16(bigEndian: $0.pointee.sin_port)
        }
    }
    deinit { close(fd) }
}

@MainActor
@Suite("Link attempts", .serialized)
struct LinkAttemptsTests {
    let near = URL(string: "https://node.example:1")!
    let far = URL(string: "https://node.example:2")!
    let other = URL(string: "https://other.example:3")!

    @Test("a step that never comes back ends at its limit")
    func limit() async {
        let began = Date()
        await #expect(throws: StepTimedOut.self) { try await limited(0.2) { await never() } }
        #expect(Date().timeIntervalSince(began) < 2)
    }

    @Test("cancelling the caller ends a step that ignores it")
    func cancelled() async {
        let task = Task { @MainActor in try await limited(30) { await never() } }
        try? await Task.sleep(for: .milliseconds(50))
        let began = Date()
        task.cancel()
        let result = await task.result
        #expect(Date().timeIntervalSince(began) < 2)
        #expect(throws: CancellationError.self) { try result.get() }
    }

    @Test("a step in time gives its answer, and its error")
    func inTime() async throws {
        #expect(try await limited(5) { 7 } == 7)
        await #expect(throws: WireRefused.self) { try await limited(5) { throw WireRefused() } }
    }
    struct WireRefused: Error {}

    @Test("opened again over a silent server, the healthy one is reached at once and the old round changes nothing")
    func foreground() async {
        let attempts = LinkAttempts()
        let server = SilentServer()
        let silent = URL(string: "https://127.0.0.1:\(server.port)")!
        var signedIn: [String] = []
        func connect(_ url: URL, _ name: String) async -> Bool {
            guard url == silent else { signedIn.append(name); return true }
            _ = try? await URLSession(configuration: .ephemeral).data(from: url)
            return false
        }
        let first = attempts.start()
        let old = Task { @MainActor in
            let linked = await attempts.run(first, [[silent, near]], check: { _, left in left[0] },
                                            attempt: { await connect($1, "old") }, wait: { _ in })
            attempts.finish(first)
            return linked
        }
        try? await Task.sleep(for: .milliseconds(300))
        #expect(attempts.running)

        // The app left the screen and is back.
        let began = Date()
        #expect(attempts.leftOver(wasAway: true, talking: false))
        #expect(attempts.retire())
        let second = attempts.start()
        let linked = await attempts.run(second, [[near]], check: { $1[0] }, attempt: { await connect($1, "new") }, wait: { _ in })
        #expect(linked)
        #expect(Date().timeIntervalSince(began) < 2)
        #expect(attempts.isCurrent(second))

        // Whatever the old round still does, it neither ends the new one nor connects beside it.
        attempts.finish(first)
        #expect(attempts.isCurrent(second))
        old.cancel()
        #expect(await old.value == false)
        #expect(signedIn == ["new"])
        #expect(attempts.isCurrent(second))
    }

    @Test("only a round from before the app left, or one far too old, is given up on opening")
    func leftOver() {
        let attempts = LinkAttempts()
        let now = Date()
        #expect(!attempts.leftOver(wasAway: true, talking: false, now: now))
        _ = attempts.start(at: now)
        #expect(!attempts.leftOver(wasAway: false, talking: false, now: now))
        #expect(attempts.leftOver(wasAway: true, talking: false, now: now))
        #expect(attempts.leftOver(wasAway: false, talking: false, now: now + 61))
        #expect(!attempts.leftOver(wasAway: true, talking: true, now: now + 61))
    }

    @Test("an address that failed is not asked again; the next one is, after a growing wait, then the next computer")
    func nextAddress() async {
        let attempts = LinkAttempts()
        let round = attempts.start()
        var asked: [[URL]] = [], tried: [URL] = [], waits: [Double] = []
        let linked = await attempts.run(round, [[near, far], [other]],
                                        check: { _, left in asked.append(left); return left[0] },
                                        attempt: { _, url in tried.append(url); return url == other },
                                        wait: { waits.append($0) })
        #expect(linked)
        #expect(asked == [[near, far], [far]])
        #expect(tried == [near, far, other])
        #expect(waits == [0.5, 1])
        #expect((1...6).map { LinkAttempts.pause(after: $0) } == [0.5, 1, 2, 4, 4, 4])
    }

    @Test("a computer with no address that answers is passed over")
    func noneAnswers() async {
        let attempts = LinkAttempts()
        let round = attempts.start()
        var tried: [URL] = []
        let linked = await attempts.run(round, [[near, far], [other]], check: { _, _ in nil },
                                        attempt: { _, url in tried.append(url); return false }, wait: { _ in })
        #expect(!linked)
        #expect(tried == [other])
        #expect(attempts.isCurrent(round))
    }

    @Test("a round given up during the health check opens no connection")
    func retiredWhileChecking() async {
        let attempts = LinkAttempts()
        let round = attempts.start()
        var tried = 0
        let linked = await attempts.run(round, [[near, far]], check: { _, left in attempts.retire(); return left[0] },
                                        attempt: { _, _ in tried += 1; return true }, wait: { _ in })
        #expect(!linked)
        #expect(tried == 0)
    }

    @Test("another network ends a round begun on the old one, once, and never a link that is talking")
    func network() {
        let attempts = LinkAttempts()
        _ = attempts.start(network: "wifi en0")
        #expect(!attempts.onOldNetwork("wifi en0", talking: false))
        #expect(!attempts.onOldNetwork("cellular pdp_ip0", talking: true))
        #expect(attempts.onOldNetwork("cellular pdp_ip0", talking: false))
        attempts.retire()
        #expect(!attempts.onOldNetwork("cellular pdp_ip0", talking: false))
        // At launch the attempt can be older than the first word about the network.
        _ = attempts.start()
        #expect(!attempts.onOldNetwork("wifi en0", talking: false))
        #expect(attempts.onOldNetwork("cellular pdp_ip0", talking: false))
    }

    @Test("the log counts the same ending instead of filling up with it")
    func log() {
        var log = RepeatingLog(most: 3)
        for n in 1...500 { log.add("link main: no answer, \(n) s", key: "a") }
        #expect(log.lines.map(\.text) == ["link main: no answer, 500 s (500 times)"])
        log.add("tool phone_logs")
        log.add("link main: no answer, 1 s", key: "a")
        #expect(log.lines.count == 3)
        log.add("x"); log.add("x")
        #expect(log.lines.map(\.text) == ["link main: no answer, 1 s", "x", "x"])
    }
}
