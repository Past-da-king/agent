import Foundation

/// A step did not finish within the time it was given.
public struct StepTimedOut: Error, LocalizedError, Equatable {
    public init() {}
    public var errorDescription: String? { "The computer did not answer in time." }
}

@MainActor
private final class OnceBox<T> {
    var waiting: CheckedContinuation<T, Error>?
    var work: Task<Void, Never>?
    var clock: Task<Void, Never>?
    private var over = false

    func finish(_ result: Result<T, Error>) {
        guard !over else { return }
        over = true
        work?.cancel()
        clock?.cancel()
        waiting?.resume(with: result)
        waiting = nil
    }
    var isOver: Bool { over }
}

/// Runs `step`, but gives up at `seconds`, or when the caller is cancelled, even when the step never comes back and
/// ignores being cancelled (a socket on a dead route does both). The clock keeps counting while iOS holds the app
/// frozen, so an attempt that was asleep for a minute is over the moment the app wakes.
@MainActor
public func limited<T>(_ seconds: Double, _ step: @escaping @MainActor () async throws -> T) async throws -> T {
    let box = OnceBox<T>()
    return try await withTaskCancellationHandler {
        try await withCheckedThrowingContinuation { continuation in
            box.waiting = continuation
            if Task.isCancelled { box.finish(.failure(CancellationError())); return }
            box.work = Task { @MainActor in
                do { box.finish(.success(try await step())) } catch { box.finish(.failure(error)) }
            }
            box.clock = Task { @MainActor in
                try? await Task.sleep(for: .seconds(seconds))
                if !Task.isCancelled { box.finish(.failure(StepTimedOut())) }
            }
        }
    } onCancel: {
        Task { @MainActor in box.finish(.failure(CancellationError())) }
    }
}

/// How far one connection got.
public enum LinkStage: String, Sendable, CaseIterable {
    case opening = "no answer"
    case certificate = "certificate seen, not connected"
    case open = "connected, not signed in"
    case signedIn = "signed in"
}

/// Which round of connecting is the one that counts. A round that was given up keeps its number and never gets it back,
/// so whatever it still answers, minutes later, changes nothing.
@MainActor
public final class LinkAttempts {
    /// One address gets this long for the network, the certificate and signing in. Long enough for weak mobile data.
    public static let limit = 15.0
    /// An address that has not even shown its certificate by then is not going to.
    public static let silentLimit = 8.0
    /// A link that spoke this recently is alive, whatever else looks wrong.
    public static let alive = 20.0

    public private(set) var running = false
    private var round = 0
    private var startedAt = Date.distantPast
    private var network = ""

    public init() {}

    public func start(at now: Date = Date(), network: String = "") -> Int {
        round += 1
        running = true
        startedAt = now
        self.network = network
        return round
    }

    public func isCurrent(_ id: Int) -> Bool { running && id == round }

    /// The round is over because it signed in or ran out of addresses. A round that was given up ends nothing.
    public func finish(_ id: Int) { if id == round { running = false } }

    /// Give the round up. True when there was one.
    @discardableResult
    public func retire() -> Bool {
        defer { running = false; round += 1 }
        return running
    }

    /// The app is on screen again. A round from before it left is given up, unless its link is already talking.
    public func leftOver(wasAway: Bool, talking: Bool, now: Date = Date()) -> Bool {
        running && !talking && (wasAway || now.timeIntervalSince(startedAt) > 60)
    }

    /// The phone moved to another network. A round begun on the old one is waiting on a road that is gone.
    public func onOldNetwork(_ now: String, talking: Bool) -> Bool {
        // Begun before iOS had said which network it is: that is news, not a change.
        if network.isEmpty { network = now }
        return running && !talking && network != now
    }

    /// The wait before address number `tried + 1` of a round.
    public nonisolated static func pause(after tried: Int) -> Double { min(0.5 * pow(2, Double(max(0, tried - 1))), 4) }

    /// One round: every computer in order, every address of each. `check` picks the first of several addresses that
    /// answers a health check (nil: none did). `attempt` is one full connection, true once it signed in. An address
    /// that failed is not asked again; the wait before the next grows. Ends at once when the round is given up.
    public func run(_ id: Int, _ computers: [[URL]],
                    check: (Int, [URL]) async -> URL?,
                    attempt: (Int, URL) async -> Bool,
                    wait: (Double) async -> Void) async -> Bool {
        var tried = 0
        for (index, addresses) in computers.enumerated() {
            var left = addresses
            while !left.isEmpty {
                if tried > 0 {
                    await wait(Self.pause(after: tried))
                    guard isCurrent(id) else { return false }
                }
                var next = left[0]
                if addresses.count > 1 {
                    let answered = await check(index, left)
                    guard isCurrent(id) else { return false }
                    guard let answered else { tried += 1; break }
                    next = answered
                }
                if await attempt(index, next) { return true }
                guard isCurrent(id) else { return false }
                tried += 1
                left.removeAll { $0 == next }
            }
        }
        return false
    }
}

/// The phone's own log. A line that says the same as the one before it is counted, not written again, so a night of
/// failed connections does not push everything else out.
public struct RepeatingLog {
    public private(set) var lines: [(at: Date, text: String)] = []
    private var lastKey: String?
    private var times = 1
    private let most: Int

    public init(most: Int = 400) { self.most = most }

    public mutating func add(_ text: String, key: String? = nil, at now: Date = Date()) {
        let short = String(text.prefix(290))
        if let key, key == lastKey, !lines.isEmpty {
            times += 1
            lines[lines.count - 1] = (now, short + " (\(times) times)")
            return
        }
        lastKey = key
        times = 1
        lines.append((now, short))
        if lines.count > most { lines.removeFirst(lines.count - most) }
    }
}
