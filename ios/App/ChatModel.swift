import WidgetKit
import AgentProtocol
import AVFoundation
import UIKit
import Network
import UserNotifications
import CryptoKit
import UniformTypeIdentifiers
import Foundation

@MainActor
final class ChatModel: ObservableObject {
    let shownMediaFiles = SessionMediaFiles()
    @Published var openActivityRows: Set<String> = []
    @Published var openTranscriptRows: Set<String> = []
    @Published var openCallRows: Set<String> = []
    @Published private(set) var link: Link?
    @Published private(set) var answerOrder: [Link] = []
    var nodeStatus: String { connection == .online ? "Ready" : connection.rawValue }
    private var reconnect: Task<Void, Never>?
    @Published private(set) var rows: [ChatRow] = [] { didSet { PulseWriter.shared.rowsChanged(self) } }
    @Published private(set) var outbox: [OutgoingMessage] = [] { didSet { persistQueue() } }
    private let pathMonitor = NWPathMonitor()
    private var lastPathOK = true
    /// The road in use now (Wi-Fi or mobile, and its gateway). Empty until iOS has said it once.
    private var network = ""
    private var networkChange: Task<Void, Never>?
    private var retryStep = 0
    private static let queueKey = "outbox.queued.v1"

    /// Text sends survive a force-quit while offline: they come back as "waiting" and go out on reconnect (sendOnce is idempotent by id).
    private func persistQueue() {
        guard !fixture else { return }
        UserDefaults.standard.set(OutgoingQueue.encode(outbox), forKey: Self.queueKey)
    }

    private func restoreQueue() {
        guard !fixture, let saved = UserDefaults.standard.array(forKey: Self.queueKey) as? [[String: Any]] else { return }
        outbox = OutgoingQueue.decode(saved, clipDirectory: AudioLibrary.directory, attachmentDirectory: AttachmentStore.outboxRoot)
        AttachmentStore.pruneOutbox(keeping: Set(outbox.map(\.id)))
        let held = Set(outbox.map(\.id))
        for copy in copies where copy.state == .waiting && !held.contains(copy.id) { settleCopy(copy.id, .failed, why: "Not sent.") }
    }

    /// Reconnect the moment the network returns (Wi-Fi to cellular, a dead spot ending) instead of waiting out the retry timer.
    private func watchNetwork() {
        guard !fixture else { return }
        pathMonitor.pathUpdateHandler = { [weak self] path in
            let ok = path.status == .satisfied
            let road = path.availableInterfaces.first.map { "\($0.type) \($0.name) " } ?? ""
            let network = road + path.gateways.map { "\($0)" }.joined(separator: " ")
            Task { @MainActor [weak self] in
                guard let self else { return }
                let regained = ok && !self.lastPathOK
                self.lastPathOK = ok
                guard ok else { return }
                let moved = !self.network.isEmpty && network != self.network
                self.network = network
                guard self.link != nil, regained || moved || !self.online else { return }
                self.networkChange?.cancel()
                self.networkChange = Task { @MainActor [weak self] in
                    // One walk out of the house is several changes in a second: they make one new attempt.
                    try? await Task.sleep(for: .milliseconds(moved ? 700 : 0))
                    guard !Task.isCancelled, let self, self.mayLink else { return }
                    if self.attempts.onOldNetwork(self.network, talking: self.client?.heardWithin(LinkAttempts.alive) == true) {
                        self.giveUpAttempt("the network changed")
                    }
                    self.retryStep = 0
                    Task { await self.resume(forceCatchUp: true) } // the next change must not stop it half way
                }
            }
        }
        pathMonitor.start(queue: DispatchQueue(label: "agent.path"))
    }
    @Published private(set) var connection: ConnectionStatus = .offline
    var online: Bool { connection == .online }
    private var heartbeat: Task<Void, Never>?
    @Published private(set) var thinking = false
    @Published private(set) var busy = false
    @Published var error: String?
    @Published var pairingStatus: String?
    @Published var pendingPairLink: String?
    @Published var openComposer = false
    @Published var revision = 0
    @Published private(set) var helperSnapshot: Fields?
    @Published private(set) var primaryHelpers: [Fields] = []
    @Published private(set) var primaryProjects: [Fields] = []
    /// Helpers running on the impetix server while the phone is connected to another node (the PC).
    @Published private(set) var serverHelpers: [Fields] = []
    @Published private(set) var serverProjects: [Fields] = []
    private var serverPoll: Task<Void, Never>?
    /// ONE long-lived second link to the server while the phone's main link is elsewhere. It is reused for every
    /// poll and rebuilt only when it dies, with backoff. Opening and closing a socket every 12 s is what flapped.
    private var serverNode: NodeClient?
    /// The spare link while it is still connecting, so leaving the screen can end it.
    private var spareOpening: NodeClient?
    private var failBackTry: Task<Void, Never>?
    private var serverNodeFingerprint = ""
    private var serverBackoff = 12.0
    private var failBackNotBefore = Date.distantPast
    private var failBackDelay = 30.0
    private var lastReconnectAt = Date.distantPast
    private var stableReset: Task<Void, Never>?
    /// Every helper the person's agents run, whichever node the phone is talking to.
    var liveHelpers: [Fields] {
        let own = Set(primaryHelpers.compactMap { $0["id"] as? String })
        return primaryHelpers + serverHelpers.filter { !own.contains($0["id"] as? String ?? "") }
    }
    var liveProjects: [Fields] {
        let own = Set(primaryProjects.compactMap { $0["id"] as? String })
        return primaryProjects + serverProjects.filter { !own.contains($0["id"] as? String ?? "") }
    }
    func isServerHelper(_ info: HelperInfo) -> Bool {
        serverHelpers.contains { ($0["id"] as? String) == info.stopID || ($0["projectChat"] as? String) == info.stopID }
            && !primaryHelpers.contains { ($0["id"] as? String) == info.stopID || ($0["projectChat"] as? String) == info.stopID }
    }
    private var lastHelperSeq: Int?

    let browser = AgentBrowser()
    let screenShare = ScreenShareManager()
    let phoneControl = PhoneControl()
    let location = PhoneLocationService.shared

    var runningCount: Int {
        guard online || fixture else { return 0 }
        return HelperGroup.totalRunning(liveHelpers, projects: liveProjects)
    }

    var activeHelperGroups: [HelperGroup] {
        guard online || fixture else { return [] }
        return HelperGroup.activeGroups(liveHelpers, projects: liveProjects)
    }

    func updateHelpers(_ snapshot: Fields, fromPush: Bool = false) {
        guard let cards = snapshot["cards"] as? [Fields] else { return }
        if fromPush, let latest = lastHelperSeq, let incoming = (snapshot["seq"] as? NSNumber)?.intValue {
            // Drop only stale push frames within the same epoch; accept lower seq if server restarted.
            if incoming <= latest && (latest - incoming) < 100 { return }
        }
        if let incoming = (snapshot["seq"] as? NSNumber)?.intValue {
            lastHelperSeq = incoming
        }
        helperSnapshot = snapshot
        primaryHelpers = cards
        PulseWriter.shared.helpersChanged(self)
    }

    func updateProjects(_ projects: [Fields]) {
        primaryProjects = projects
        keepProjects(projects)
    }

    // MARK: Send to another chat (his tap only; the send is the ordinary one)

    @Published private(set) var copies: [SentCopy] = SendToChat.load(UserDefaults.standard.data(forKey: "sendTo.copies")) {
        didSet { if !fixture { UserDefaults.standard.set(SendToChat.save(copies), forKey: "sendTo.copies") } }
    }
    @Published private(set) var recentChats = UserDefaults.standard.stringArray(forKey: "sendTo.recent") ?? [] {
        didSet { if !fixture { UserDefaults.standard.set(recentChats, forKey: "sendTo.recent") } }
    }
    /// What each chat runs on, as last heard, so the list still says it offline.
    @Published private(set) var chatModels = UserDefaults.standard.dictionary(forKey: "sendTo.models") as? [String: String] ?? [:]
    private var askedModels: Set<String> = []

    /// His projects as last seen: he can queue a message for one before the link is back.
    var sendProjects: [Fields] {
        if !primaryProjects.isEmpty { return primaryProjects }
        guard let data = UserDefaults.standard.data(forKey: "sendTo.projects") else { return [] }
        return (try? JSONSerialization.jsonObject(with: data)) as? [Fields] ?? []
    }

    private func keepProjects(_ projects: [Fields]) {
        guard !fixture, !projects.isEmpty else { return }
        let small = projects.map { $0.filter { ["id", "name", "chats", "railAt", "hidden", "icon"].contains($0.key) && !($0.value is NSNull) } }
        if JSONSerialization.isValidJSONObject(small), let data = try? JSONSerialization.data(withJSONObject: small) {
            UserDefaults.standard.set(data, forKey: "sendTo.projects")
        }
    }

    private func projectList(_ node: NodeClient) async throws -> [Fields] {
        let value = try await node.call("data.list", ["project"])
        guard let list = value as? [Fields] ?? (value as? Fields)?["project"] as? [Fields] else { throw WireError.invalidResponse }
        return list
    }

    func refreshSendProjects() async {
        guard !fixture, online, let client, let list = try? await projectList(client), self.client === client else { return }
        updateProjects(list.filter { $0["hidden"] as? Bool != true })
    }

    func loadModel(of chat: String) async {
        guard !fixture, online, let client, askedModels.insert(chat).inserted else { return }
        guard let brain = try? await client.call("settings.accounts.chatBrain", [chat]) as? Fields,
              let model = ((brain["main"] as? Fields)?["using"] as? Fields)?["model"] as? String, !model.isEmpty else {
            askedModels.remove(chat)
            return
        }
        chatModels[chat] = model
        UserDefaults.standard.set(chatModels, forKey: "sendTo.models")
    }

    /// A chat's name: his first message in it.
    func chatTitle(_ chat: String) async -> String? {
        let ask: Fields = ["chat": chat, "kinds": ["user"], "limit": 1]
        guard !fixture, online, let first = (try? await request("data.where", ["chat_item", ask]) as? [Fields])?.first,
              let text = first["text"] as? String else { return nil }
        let line = text.split(whereSeparator: \.isNewline).first.map(String.init) ?? ""
        return line.isEmpty ? nil : String(line.prefix(80))
    }

    func sendTargets(from chat: String) -> [SendTarget] {
        SendToChat.targets(sendProjects, main: agentName, source: chat, recent: recentChats)
    }

    /// His message, word for word with its files, into another chat. A second tap does nothing.
    func sendCopy(of row: ChatRow, to picked: SendTarget) {
        let target = SendToChat.settled(picked, copies: copies, now: Int64(Date().timeIntervalSince1970 * 1000))
        guard let words = SendToChat.payload(row), let pin = link?.fingerprint else { return }
        queueCopy(source: SendToChat.key(row.id), to: target) { id in
            var used: Set<String> = []
            let files = words.files.map { file -> OutgoingAttachment in
                let path = file["path"] as? String ?? ""
                let name = Self.freeName(file["name"] as? String ?? (path as NSString).lastPathComponent, &used)
                let cached = try? AttachmentStore.cache(pin: pin, path: path, name: file["name"] as? String ?? name)
                let local = cached.flatMap { try? AttachmentStore.keep($0, for: id, as: name) }
                return OutgoingAttachment(localURL: local ?? AttachmentStore.outboxRoot.appending(path: id).appending(path: name),
                                          name: name, mime: file["mime"] as? String ?? "application/octet-stream",
                                          size: (file["size"] as? NSNumber)?.intValue ?? 0, uploadedDescriptor: file)
            }
            return OutgoingMessage(id: id, chat: target.chat, text: words.text, attachments: files,
                                   copyOf: SendToChat.key(row.id), copyProject: target.project)
        }
    }

    /// The same for a message still waiting on this phone: its files and its recording are copied, so either can go first.
    func sendCopy(of item: OutgoingMessage, to picked: SendTarget) {
        let target = SendToChat.settled(picked, copies: copies, now: Int64(Date().timeIntervalSince1970 * 1000))
        queueCopy(source: item.id, to: target) { id in
            var clip: URL?
            if let recording = item.voiceClipURL {
                let copy = try AudioLibrary.newClip()
                try FileManager.default.copyItem(at: recording, to: copy)
                clip = copy
            }
            var used: Set<String> = []
            let files = try item.attachments.map { file -> OutgoingAttachment in
                let name = Self.freeName(file.name, &used)
                let local = try AttachmentStore.keep(file.localURL, for: id, as: name)
                return OutgoingAttachment(localURL: local, name: name, mime: file.mime, size: file.size, uploadedDescriptor: file.uploadedDescriptor)
            }
            return OutgoingMessage(id: id, chat: target.chat, text: item.text, vaultRef: item.vaultRef, attachments: files,
                                   voiceClipURL: clip, voiceDurationSeconds: item.voiceDurationSeconds,
                                   voiceTakeID: clip?.deletingPathExtension().lastPathComponent,
                                   copyOf: item.id, copyProject: target.project)
        }
    }

    private static func freeName(_ raw: String, _ used: inout Set<String>) -> String {
        let leaf = (raw as NSString).lastPathComponent
        let base = ["", ".", "..", "/"].contains(leaf) ? "Attachment" : leaf
        var name = base, n = 2
        while !used.insert(name.lowercased()).inserted { name = "\(n) \(base)"; n += 1 }
        return name
    }

    private func queueCopy(source: String, to target: SendTarget, _ make: (String) throws -> OutgoingMessage) {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        guard SendToChat.maySend(copies, source: source, chat: target.chat, now: now) else { return }
        let id = SendToChat.newCopyID()
        do {
            let item = try make(id)
            copies.removeAll { $0.source == source && $0.chat == target.chat }
            copies.append(SentCopy(id: id, source: source, chat: target.chat, project: target.project, name: target.name, at: now, state: .waiting))
            recentChats = SendToChat.remember(target, in: recentChats)
            outbox.append(item)
            if fixture { Task { await deliverFixtureCopy(id) } } else { startDelivery(for: id) }
        } catch {
            AttachmentStore.forgetOutbox(id)
            self.error = "Could not copy that message. " + error.localizedDescription
        }
    }

    private func settleCopy(_ id: String, _ state: SentCopy.State, why: String = "") {
        guard let index = copies.firstIndex(where: { $0.id == id }) else { return }
        copies[index].state = state
        copies[index].why = why
    }

    private func deliverFixtureCopy(_ id: String) async {
        try? await Task.sleep(for: .milliseconds(250))
        guard online else {
            if let index = outbox.firstIndex(where: { $0.id == id }) { outbox[index].state = .failed("Offline") }
            return
        }
        settleCopy(id, .sent)
        outbox.removeAll { $0.id == id }
        AttachmentStore.forgetOutbox(id)
    }

    // MARK: Give to a helper (his tap only: nothing an agent can call reaches these)

    /// Written down before anything goes out, so a tap survives the app being stopped.
    @Published private(set) var givings: [Giving] = Give.load(UserDefaults.standard.data(forKey: "give.all")) {
        didSet { if !fixture { UserDefaults.standard.set(Give.save(givings), forKey: "give.all") } }
    }
    /// His helper models as last heard, so the list opens offline too. Nil: the computer that answers cannot do this.
    @Published private(set) var giveChoices: GiveChoices? = ChatModel.keptChoices() {
        didSet { if !fixture { UserDefaults.standard.set(giveChoices.flatMap { try? JSONEncoder().encode($0) }, forKey: "give.choices") } }
    }
    private static func keptChoices() -> GiveChoices? {
        guard let data = UserDefaults.standard.data(forKey: "give.choices") else { return nil }
        return try? JSONDecoder().decode(GiveChoices.self, from: data)
    }
    private var giveBusy: Set<String> = []
    private var giveRefresh: Task<Void, Never>?

    var giveList: GiveChoices? { giveChoices?.models.isEmpty == false ? giveChoices : nil }

    /// The chat whose list is kept: a project's own models are in it too.
    private var giveChat = "main"

    func refreshGive(chat: String? = nil) async {
        if let chat { giveChat = chat }
        guard !fixture, online, let node = client else { return }
        let asked = giveChat
        do {
            guard var choices = GiveChoices(wire: try await node.call("helpers.choices", [asked], timeoutSeconds: 15)) else { return }
            // The computer takes a default only from the general list.
            if asked != "main", let main = GiveChoices(wire: try? await node.call("helpers.choices", ["main"], timeoutSeconds: 15)) {
                choices = choices.beside(main)
            }
            if client === node, asked == giveChat { giveChoices = choices }
        } catch { if client === node, Give.tooOld(error) { giveChoices = nil } }
    }

    /// The model a tap uses straight away, on every device of his; nil asks each time. Answers why it was not kept, or nil.
    func setGiveDefault(_ picked: GiveModel?) async -> String? {
        if fixture {
            giveChoices = giveChoices.map { GiveChoices(models: $0.models, standard: picked) }
            return nil
        }
        var ask: Any = NSNull()
        if let picked { ask = ["account": picked.account, "model": picked.model] as Fields }
        do {
            let value = try await request("helpers.setDefault", [ask])
            // It answers with the general list: the rows of a project's list he has open stay.
            if giveChat != "main" { await refreshGive() }
            else if let choices = GiveChoices(wire: value) { giveChoices = choices }
            return nil
        } catch { return Give.notKept(error) }
    }

    /// His message to a helper on the model he picked. How it ended; nil for a double tap.
    func give(_ source: String, to picked: GiveModel) async -> Giving.State? {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        guard Give.mayStart(givings, source: source, model: picked, now: now) else { return nil }
        let one = Giving(id: Give.newGiveID(), source: source, name: picked.name, at: now, account: picked.account, model: picked.model)
        givings = Give.adding(one, to: givings)
        await goGiving(one.id)
        return givings.first { $0.id == one.id }?.state
    }

    /// His words to a helper he started, from its answer: kept here until a computer has them.
    func replyToHelper(_ helper: String, name: String, text: String) {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        let one = Giving(id: Give.newReplyID(), source: helper, name: name, at: Int64(Date().timeIntervalSince1970 * 1000), text: text)
        givings = Give.adding(one, to: givings)
        Task { await goGiving(one.id) }
    }

    func retryGive(_ id: String) {
        givings = Give.retrying(givings, id, now: Int64(Date().timeIntervalSince1970 * 1000))
        Task { await goGiving(id) }
    }

    private func goGiving(_ id: String) async {
        guard let one = givings.first(where: { $0.id == id && $0.state == .waiting }), giveBusy.insert(id).inserted else { return }
        defer { giveBusy.remove(id) }
        if fixture { await fixtureGiving(one); return }
        let end = await Give.deliver(one, now: { Int64(Date().timeIntervalSince1970 * 1000) }, open: { self.online && self.client != nil }) { method, body in
            guard let node = self.client else { throw WireError.disconnected }
            return try await node.call(method, [body], timeoutSeconds: 20)
        } pause: { try? await Task.sleep(for: .seconds($0)) }
        if end.tooOld { giveChoices = nil }
        givings = Give.settled(givings, id, end.state, why: end.why)
        // The list shows the last used first, and a model that cannot run is marked so.
        if end.state == .done || end.state == .choose { await refreshGive() }
    }

    /// What is still waiting goes again, with the id it had; a day old, it waits for his tap.
    private func resumeGivings() {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        for one in givings where one.state == .waiting && !giveBusy.contains(one.id) {
            if now - one.at < Give.goesByItself { Task { await goGiving(one.id) } }
            else { givings = Give.settled(givings, one.id, .failed, why: "It waited more than a day for a computer.") }
        }
    }

    /// Helpers he started from this message on another device.
    func givenElsewhere(_ source: String) -> [(id: String, model: String)] { Give.given(backgroundRows, source: source) }

    /// A helper's card and its steps as the computer has them.
    func helperCard(_ id: String) async -> Fields? {
        if fixture { return ["id": id, "label": "Compare phone plans", "brief": "Compare three phone plans under R400 and put them in a table.", "state": "done", "endedAt": 2] }
        guard let row = try? await request("data.get", ["chat_item", id]) as? Fields else { return nil }
        func meta(_ row: Fields) -> Fields {
            (row["meta"] as? String).flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? Fields } ?? [:]
        }
        var card = meta(row)
        card["id"] = id
        if card["label"] as? String == nil { card["label"] = row["text"] }
        let ask: Fields = ["kind": "activity", "contains": id, "limit": 60, "newestFirst": true]
        let steps = (try? await request("data.where", ["chat_item", ask]) as? [Fields]) ?? []
        card["steps"] = steps.filter { "\(meta($0)["helper"] ?? "")" == id }
            .sorted { (($0["createdAt"] as? NSNumber)?.int64Value ?? 0) < (($1["createdAt"] as? NSNumber)?.int64Value ?? 0) }
            .map { ["text": $0["text"] as? String ?? ""] as Fields }
        return card
    }

    private func fixtureGiving(_ one: Giving) async {
        try? await Task.sleep(for: .milliseconds(250))
        guard online else { return }
        givings = Give.settled(givings, one.id, .done)
        let when = Int64(Date().timeIntervalSince1970 * 1000)
        let who = #"{"id":"\#(one.isReply ? one.source : one.id)","name":"\#(one.isReply ? one.name : "Compare phone plans")","model":"\#(one.isReply ? "" : one.name)","state":"done"}"#
        rows.append(one.isReply
            ? ChatRow(id: one.id, kind: "notice", text: one.text, createdAt: when, meta: #"{"visibility":"foreground","toHelper":\#(who)}"#)
            : ChatRow(id: "answer-" + one.id, kind: "notice", text: "Three plans fit. **Plan B** gives the most data for R349.", createdAt: when,
                      meta: #"{"visibility":"foreground","helperAnswer":\#(who)}"#))
    }

    #if DEBUG
    /// A chat with one message of each kind, for the screens and the UI test.
    func previewSendChat(_ args: [String]) {
        updateProjects([
            ["id": "p", "name": "Studio launch", "icon": ["glyph": "palette", "color": "violet"], "chats": ["pc123", "pc124"]],
            ["id": "s", "name": "Summer trip", "icon": ["glyph": "globe", "color": "ocean"], "chats": ["pc456"]],
            ["id": "r", "name": "Ideas", "icon": ["glyph": "bolt", "color": "ember"], "chats": ["pcrandom1"]]
        ])
        chatModels = ["pc124": "alpha-2", "pc123": "alpha-2", "pc456": "gamma", "pcrandom1": "beta-mini"]
        copies = []
        recentChats = ["r:pcrandom1"]
        givings = []
        let models = [GiveModel(account: "b", model: "beta-mini", name: "Home account · Beta mini"),
                      GiveModel(account: "a", model: "alpha-2", name: "Work account · Alpha 2"),
                      GiveModel(account: "c", model: "gamma", name: "Old account · Gamma", ready: false, why: "Signed out on your computer")]
        giveChoices = GiveChoices(models: models, standard: args.contains("--give-default") ? models[1] : nil)
        let when = Int64(Date().timeIntervalSince1970 * 1000)
        rows = [
            ChatRow(id: "send-voice-1", kind: "user", text: "Book the hall for the fourteenth.", createdAt: when - 9000,
                    meta: #"{"voice":{"file":"take-example.wav"},"dictation":{"id":"example","pending":false}}"#),
            ChatRow(id: "a1", kind: "agent", text: "The hall is free on the 14th.", createdAt: when - 8000),
            ChatRow(id: "send-file-1", kind: "user", text: "Check the totals in this quote.", createdAt: when - 7000,
                    meta: #"{"attachments":[{"path":"/files/Venue quote.pdf","name":"Venue quote.pdf","mime":"application/pdf","size":48200}]}"#),
            ChatRow(id: "a2", kind: "agent", text: "The totals add up.", createdAt: when - 6000),
            ChatRow(id: "send-text-1", kind: "user", text: "Compare three phone plans under R400 and put them in a table.", createdAt: when - 5000),
            ChatRow(id: "a3", kind: "agent", text: "Here are three plans that fit.", createdAt: when - 4000)
        ]
    }
    #endif

    /// The copies of one message, the newest for each chat.
    func sentCopies(of rowID: String) -> [SentCopy] {
        let source = SendToChat.key(rowID)
        return copies.filter { $0.source == source }
    }

    func outgoing(_ id: String) -> OutgoingMessage? { outbox.first { $0.id == id } }
    func waiting(in chat: String) -> [OutgoingMessage] { outbox.filter { $0.chat == chat } }

    /// The chat is looked up again on the computer: it may have been deleted since he tapped. True when it is there.
    private func readyChat(for item: OutgoingMessage, on node: NodeClient) async throws -> Bool {
        guard item.chat != "main" else { return true }
        switch SendToChat.place(item.chat, project: item.copyProject, in: try await projectList(node)) {
        case .ready: return true
        case .gone: return false
        case .create:
            _ = try await node.call("data.upsert", ["project", ["id": item.copyProject, "chats": [item.chat]] as Fields])
            return true
        }
    }

    @Published var threadRevision = 0
    @Published var draft = ""
    @Published private(set) var recording = false
    @Published private(set) var audio: URL?
    @Published var vaultRef: String? { didSet { draftChanged() } }
    @Published var wakes: [Wake] = []
    @Published var received = Inbox.files
    private var schedule: Task<Void, Never>?

    #if DEBUG
    private var fixtureMediaFetches = 0
    #endif
    func request(_ name: String, _ args: [Any]) async throws -> Any {
        #if DEBUG
        if fixture, name == "media.fetch", let ask = args.first as? [String: Any],
           let token = ask["token"] as? String, let data = UIImage(named: "AgentMark")?.pngData() {
            fixtureMediaFetches += 1
            if ProcessInfo.processInfo.arguments.contains("--media-scroll"), fixtureMediaFetches > 1 {
                throw WireError.rejected("Unexpected second media fetch")
            }
            return ["chat": "main", "token": token, "mime": "image/png", "size": data.count,
                    "offset": 0, "length": data.count, "bytes": ["$b64": data.base64EncodedString()]] as [String: Any]
        }
        #endif
        guard let client, online else { throw WireError.disconnected }
        let result = try await client.call(name, args)
        guard self.client === client else { throw WireError.disconnected }
        return result
    }

    private func applyWakes(_ snapshot: [String: Any]) {
        let center = WakeCenter.shared
        center.model = self
        center.apply(wire: snapshot)
        wakes = center.live.map(Wake.init)
        schedule?.cancel()
        schedule = Task { await center.linked() }
    }

    func respond(_ wake: Wake, snooze: Bool) async {
        await WakeCenter.shared.answer(wake.id, snooze ? "snooze" : "ack")
        wakes = WakeCenter.shared.live.map(Wake.init)
    }

    let library = AudioLibrary()
    @Published var files: [URL] = [] { didSet { draftChanged() } }

    func attach(_ url: URL) {
        guard !busy, !files.contains(url) else { return }
        guard files.count < ChatAttachment.limit else { error = "Attach up to 20 files at once."; return }
        files.append(url)
    }

    func attach(_ image: UIImage) {
        do {
            guard let data = image.pngData() else { throw WireError.rejected("Could not read the image.") }
            if data.count > 20_000_000, let jpeg = image.jpegData(compressionQuality: 0.9) {
                attach(try AttachmentStore.stage(jpeg, name: "Photo.jpg"))
            } else {
                attach(try AttachmentStore.stage(data, name: "Image.png"))
            }
        } catch { self.error = error.localizedDescription }
    }

    func download(_ item: ChatAttachment) async throws -> URL {
        guard let link else { throw WireError.disconnected }
        let url = try AttachmentStore.cache(pin: link.fingerprint, path: item.path, name: item.name)
        if FileManager.default.fileExists(atPath: url.path) { return url }
        guard let client, online else { throw WireError.disconnected }
        let bytes = try await client.attachment(item.path, on: link)
        guard self.client === client, !bytes.isEmpty else { throw WireError.invalidResponse }
        try bytes.write(to: url, options: [.atomic, .completeFileProtection])
        return url
    }

    private func upload(_ documents: [URL], to node: NodeClient?) async throws -> [Fields] {
        guard let link else { throw WireError.disconnected }
        var entries: [Fields] = []
        for url in documents {
            let bytes = try await Task.detached { try AttachmentStore.read(url) }.value
            let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
            let args = try ChatAttachment.upload(name: url.lastPathComponent, mime: mime, bytes: bytes)
            let saved: Fields
            if fixture {
                saved = ["name": url.lastPathComponent, "mime": mime, "path": UUID().uuidString, "size": bytes.count]
            } else {
                guard let node, client === node, let result = try await node.call("files.savePasted", args) as? Fields else {
                    throw WireError.invalidResponse
                }
                saved = result
            }
            guard let path = saved["path"] as? String, !path.isEmpty else { throw WireError.invalidResponse }
            if let local = try? AttachmentStore.cache(pin: link.fingerprint, path: path, name: saved["name"] as? String ?? url.lastPathComponent) {
                try? bytes.write(to: local, options: [.atomic, .completeFileProtection])
            }
            entries.append(saved)
        }
        return entries
    }

    func registerPush() async {
        guard Alerts.apnsEnabled, online, !fixture, let client,
              let token = UserDefaults.standard.string(forKey: "pushToken"), !token.isEmpty else { return }
        let env = UserDefaults.standard.string(forKey: "pushEnv") ?? "production"
        _ = try? await client.call("push.register", [token, env, Bundle.main.bundleIdentifier ?? "com.past9.agent.ios", PushCrypto.loadOrCreateKey().base64EncodedString()])
    }

    func answer(_ row: ChatRow, _ option: String) async {
        guard row.isPendingQuestion, !option.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        _ = await respondToCard(row, key: "answer", value: option)
    }

    private let caption = LocalCaption()
    /// Words recognised on this phone for a note the node could not transcribe (never posted as his message).
    @Published private(set) var localTranscripts: [String: String] = [:]
    @Published private(set) var retryingTranscripts: Set<String> = []

    /// Retry a failed transcription: ask the node to run it again (it falls back from one service to the next),
    /// and if it still fails read the recording on this phone. The error text is never sent as his words.
    func retryTranscription(_ row: ChatRow) async {
        guard let source = row.voiceSource, !retryingTranscripts.contains(row.id) else { return }
        retryingTranscripts.insert(row.id)
        defer { retryingTranscripts.remove(row.id) }
        if online, let id = (row.metadata["dictation"] as? [String: Any])?["id"] as? String,
           let reply = try? await request("voice.retranscribe", [["id": id, "row": row.id]]) as? [String: Any],
           reply["ok"] as? Bool == true { return }
        guard let url = try? await noteURL(source) else { return }
        let local = LocalCaption()
        local.begin(url)
        let text = await local.fallback().trimmingCharacters(in: .whitespacesAndNewlines)
        if !text.isEmpty { localTranscripts[row.id] = text }
    }

    func noteURL(_ source: VoiceSource) async throws -> URL {
        #if DEBUG
        if fixture { return try VoicePreview.audio(source) }
        #endif
        guard let link else { throw WireError.disconnected }
        let url = cacheURL(source, link: link)
        if FileManager.default.fileExists(atPath: url.path) { return url }
        let bytes: Data
        guard let client, online else { throw WireError.disconnected }
        switch source {
        case .note(let name):
            guard let reply = try await client.call("voice.noteAudio", [name]) as? [String: Any],
                  let encoded = reply["$b64"] as? String, let data = Data(base64Encoded: encoded) else {
                throw WireError.rejected("Recording unavailable on this node.")
            }
            bytes = data
        case .attachment(let path):
            bytes = try await client.attachment(path, on: link)
        }
        guard self.client === client, !bytes.isEmpty else { throw WireError.invalidResponse }
        try bytes.write(to: url, options: [.atomic, .completeFileProtection])
        return url
    }

    private func cacheURL(_ source: VoiceSource, link: Link) -> URL {
        let key = SHA256.hash(data: Data((link.fingerprint + String(describing: source)).utf8))
            .map { String(format: "%02x", $0) }.joined()
        let ext: String
        switch source {
        case .note: ext = "wav"
        case .attachment: ext = "m4a"
        }
        let directory = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first ?? FileManager.default.temporaryDirectory
        return directory.appending(path: key + "." + ext)
    }

    @Published var agentName = UserDefaults.standard.string(forKey: "assistantName") ?? "Agent"
    func meter() -> (Double, Int) {
        guard let recorder else { return (0, 0) }
        recorder.updateMeters()
        return (min(1, pow(10, Double(recorder.averagePower(forChannel: 0)) / 35)), Int(recorder.currentTime))
    }
    private var recorder: AVAudioRecorder?
    private var lastRecordedDuration: Double = 0
    private var backgroundedAt: Date?
    private var client: NodeClient?
    private var changedIDs: Set<String> = []
    private var snapshotInProgress = false
    private var uploadTasks: [String: Task<Void, Never>] = [:]
    private var retryID: String?
    private var retryContent: [String] = []
    private var uncertainSend = false
    #if DEBUG
    let fixture = ProcessInfo.processInfo.arguments.contains("--ui-fixture")
    #else
    let fixture = false
    #endif

    init() {
        VaultBridge.model = self
        restoreQueue()
        location.sender = { [weak self] payload in
            guard let self else { throw WireError.disconnected }
            _ = try await self.request("device.location_live", [payload])
        }
        watchNetwork()
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if fixture && (args.contains("--build5") || args.contains("--build6")) {
            agentName = args.contains("--build6") ? "Hina" : "Iris"
            Look.store.set("forest", forKey: "accent")
            Look.store.set("ghost", forKey: "mascot")
            let server = Link(address: URL(string: "https://server.example")!, fingerprint: "server-fixture", pass: "", name: "impetix")
            let pc = Link(address: URL(string: "https://pc.example")!, fingerprint: "pc-fixture", pass: "", name: "DESKTOP-MSHPVRG")
            let switching = args.contains("--preview-switch")
            link = switching ? pc : server
            answerOrder = switching ? [pc] : [server, pc]
            connection = switching || args.contains("--offline") ? .offline : .online
        }
        #endif
    }

    /// A file from the server lands in Files > Received; say so even when the app is not in front.
    private static func announceReceived(_ name: String) {
        let content = UNMutableNotificationContent()
        content.title = "File received"
        content.body = name + " is in Received files."
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "received-" + name, content: content, trigger: nil))
    }

    func consumeDraft() {
        guard link != nil, draft.isEmpty, let text = UserDefaults.standard.string(forKey: "shortcutDraft") else { return }
        draft = text
        openComposer = true
        UserDefaults.standard.removeObject(forKey: "shortcutDraft")
    }

    func handleIncomingURL(_ url: URL) {
        if url.isFileURL {
            receiveFileURL(url)
            return
        }
        guard url.scheme?.lowercased() == "agent" else { return }
        switch url.host?.lowercased() {
        case "pair":
            pendingPairLink = url.absoluteString
            error = nil
            pairingStatus = "Pairing link ready. Tap Link device to connect."
        case "compose", "ask":
            openComposer = true
        case "call":
            NotificationCenter.default.post(name: .init("startLiveCallIntent"), object: nil)
        case "share":
            receiveShareURL(url)
        default:
            handleSuiteURL(url)
        }
    }

    /// Set by agent://place-here: the app asks for a name, then saves where he is for the Walk home widget.
    @Published var placePrompt = false

    /// Taps on the Hina widget suite and its Control Center buttons.
    private func handleSuiteURL(_ url: URL) {
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        func value(_ name: String) -> String? { query.first { $0.name == name }?.value }
        switch url.host?.lowercased() {
        case "photo":
            Task {
                if let image = await HomeWriter.shared.lastPhoto() { attach(image) }
                openComposer = true
            }
        case "walk":
            guard let place = HomeWriter.shared.startWalk(placeID: value("id") ?? "") else { placePrompt = true; return }
            Task { await send("Walk me to \(place.name) (\(place.lat), \(place.lon)) with live directions.") }
        case "maps":
            let snap = HomeStore.read()
            guard let place = snap.places.first(where: { $0.id == value("id") }) ?? snap.places.first,
                  let maps = URL(string: "maps://?daddr=\(place.lat),\(place.lon)&dirflg=w") else { return }
            UIApplication.shared.open(maps)
        case "place-here":
            placePrompt = true
        case "codes":
            UserDefaults.standard.set(true, forKey: "shortcutShowAuthenticator")
            NotificationCenter.default.post(name: .init("showAuthenticatorIntent"), object: nil)
        case "calendar":
            Task { _ = await HomeWriter.shared.requestCalendar() }
        default:
            break
        }
    }

    func receiveShareURL(_ url: URL) {
        guard let payload = SharePayload(shareURL: url) else { return }
        var imported = false
        if let id = payload.id, importSharedFolder(id: id) {
            imported = true
        }
        let sharedText = payload.combinedText
        if !sharedText.isEmpty {
            appendToDraft(sharedText)
            imported = true
        }
        if !payload.inlineFiles.isEmpty {
            for item in payload.inlineFiles {
                do {
                    let staged = try AttachmentStore.stage(item.data, name: item.name)
                    attach(staged)
                    imported = true
                } catch { self.error = error.localizedDescription }
            }
        } else if !payload.pasteFiles.isEmpty {
            let pbItems = UIPasteboard.general.items
            if pbItems.count >= payload.pasteFiles.count && payload.pasteFiles.count > 1 {
                for (index, meta) in payload.pasteFiles.enumerated() {
                    let dict = pbItems[index]
                    if let data = extractPasteboardBytes(from: dict, mime: meta.mime), !data.isEmpty {
                        do {
                            let staged = try AttachmentStore.stage(data, name: meta.name)
                            attach(staged)
                            imported = true
                        } catch { self.error = error.localizedDescription }
                    }
                }
            } else {
                // Single-item pasteboard or fallback if iOS collapsed items.
                for (index, meta) in payload.pasteFiles.enumerated() {
                    if index < pbItems.count, let data = extractPasteboardBytes(from: pbItems[index], mime: meta.mime), !data.isEmpty {
                        do {
                            let staged = try AttachmentStore.stage(data, name: meta.name)
                            attach(staged)
                            imported = true
                            continue
                        } catch { self.error = error.localizedDescription }
                    }
                    if index == 0 {
                        if meta.mime.hasPrefix("image/"), let image = UIPasteboard.general.image {
                            attach(image)
                            imported = true
                        } else if let typeID = UTType(mimeType: meta.mime)?.identifier,
                                  let data = UIPasteboard.general.data(forPasteboardType: typeID), !data.isEmpty {
                            do {
                                let staged = try AttachmentStore.stage(data, name: meta.name)
                                attach(staged)
                                imported = true
                            } catch { self.error = error.localizedDescription }
                        } else if let image = UIPasteboard.general.image {
                            attach(image)
                            imported = true
                        } else if let data = UIPasteboard.general.data(forPasteboardType: UTType.data.identifier), !data.isEmpty {
                            do {
                                let staged = try AttachmentStore.stage(data, name: meta.name)
                                attach(staged)
                                imported = true
                            } catch { self.error = error.localizedDescription }
                        }
                    }
                }
            }
        }
        if imported { openComposer = true }
    }

    private func extractPasteboardBytes(from dict: [String: Any], mime: String) -> Data? {
        if let typeID = UTType(mimeType: mime)?.identifier, let value = dict[typeID] {
            if let data = value as? Data { return data }
            if let image = value as? UIImage { return image.jpegData(compressionQuality: 0.9) ?? image.pngData() }
        }
        if let data = dict[UTType.data.identifier] as? Data { return data }
        for (_, value) in dict {
            if let data = value as? Data, !data.isEmpty { return data }
            if let image = value as? UIImage, let jpeg = image.jpegData(compressionQuality: 0.9) { return jpeg }
        }
        return nil
    }

    func receiveFileURL(_ url: URL) {
        do {
            let data = try AttachmentStore.read(url)
            let name = SharePayload.safeFilename(url.lastPathComponent)
            let staged: URL
            let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
            if mime.hasPrefix("image/") {
                staged = try AttachmentStore.photo(data)
            } else {
                staged = try AttachmentStore.stage(data, name: name)
            }
            attach(staged)
            openComposer = true
        } catch { self.error = error.localizedDescription }
    }

    func consumeShared() {
        guard link != nil, let root = SharedInbox.directory else { return }
        let incoming = root.appending(path: "incoming", directoryHint: .isDirectory)
        let fm = FileManager.default
        guard let folders = try? fm.contentsOfDirectory(at: incoming, includingPropertiesForKeys: [.creationDateKey], options: [.skipsHiddenFiles]) else { return }
        var imported = false
        for folder in folders.sorted(by: { $0.lastPathComponent < $1.lastPathComponent }) {
            if importSharedFolder(id: folder.lastPathComponent) { imported = true }
        }
        if imported { openComposer = true }
    }

    @discardableResult
    private func importSharedFolder(id: String) -> Bool {
        guard let root = SharedInbox.directory else { return false }
        let folder = root.appending(path: "incoming", directoryHint: .isDirectory)
            .appending(path: id, directoryHint: .isDirectory)
        let fm = FileManager.default
        let manifestURL = folder.appendingPathComponent("manifest.json")
        guard let raw = try? Data(contentsOf: manifestURL),
              let manifest = try? JSONDecoder().decode(SharedManifest.self, from: raw) else { return false }
        var imported = false
        let combined = manifest.combinedText
        if !combined.isEmpty {
            appendToDraft(combined)
            imported = true
        }
        for item in manifest.files {
            let source = folder.appendingPathComponent(item.filename)
            if let data = try? Data(contentsOf: source), !data.isEmpty,
               let staged = try? AttachmentStore.stage(data, name: item.filename) {
                attach(staged)
                imported = true
            }
        }
        try? fm.removeItem(at: folder)
        return imported
    }

    private func appendToDraft(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            draft = trimmed
        } else if !draft.contains(trimmed) {
            draft += "\n\n" + trimmed
        }
    }

    func start() async {
        let args = ProcessInfo.processInfo.arguments
        if fixture { agentName = args.contains("--build6") ? "Hina" : "Iris" }
        #if DEBUG
        if fixture && args.contains("--preview-links") {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "impetix")
            connection = .online
            rows = [
                ChatRow(id: "ln-1", kind: "user", text: "Install it from https://testflight.apple.com/v1/invite/3f9a1c7e5b2d4a8e9c60 please", createdAt: 1),
                ChatRow(id: "ln-2", kind: "agent", text: "Here is the invite: https://testflight.apple.com/v1/invite/3f9a1c7e5b2d4a8e9c60 and the notes are in [the release notes](https://example.com/notes). A very long one: https://example.com/a/really/long/path/that/keeps/going/and/going/and/going/with/query?token=abcdefghijklmnopqrstuvwxyz0123456789&other=abcdefghijklmnopqrstuvwxyz", createdAt: 2)
            ]
            return
        }
        if fixture && (args.contains("--preview-bg-none") || args.contains("--preview-bg-two") || args.contains("--preview-bg-open")) {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "impetix")
            connection = .online
            showBackground = args.contains("--preview-bg-open")
            rows = [
                ChatRow(id: "bg-q", kind: "user", text: "Can you check the venue booking?", createdAt: 1),
                ChatRow(id: "bg-a", kind: "agent", text: "Booked. The venue confirmed the 10am slot.", createdAt: 4)
            ]
            if !args.contains("--preview-bg-none") {
                backgroundRows = [
                    ChatRow(id: "bg-1", kind: "user", text: "[Helper #4] Venue research finished: three options shortlisted.", createdAt: 2),
                    ChatRow(id: "bg-2", kind: "user", text: "[Helper #5] Calendar hold placed for 10am.", createdAt: 3)
                ]
            }
            return
        }
        if fixture && args.contains("--build6") {
            Look.store.set("forest", forKey: "accent")
            Look.store.set("ghost", forKey: "mascot")
            let server = Link(address: URL(string: "https://server.example")!, fingerprint: "server-fixture", pass: "", name: "impetix", priority: 0)
            let pc = Link(address: URL(string: "https://pc.example")!, fingerprint: "pc-fixture", pass: "", name: "DESKTOP-MSHPVRG", priority: 1)
            link = server
            answerOrder = [server, pc]
            connection = args.contains("--offline") ? .offline : .online
            let fixtureProjects: [Fields] = [
                ["id": "p", "name": "Studio launch", "description": "The first collection", "icon": ["glyph": "palette", "color": "violet"], "chats": ["pc123"]],
                ["id": "s", "name": "Summer trip", "description": "Travel plans", "icon": ["glyph": "✈️", "color": "ocean"], "chats": ["pc456"]]
            ]
            let fixtureHelpers: [Fields] = [
                ["id": "a", "label": "Venue research", "state": "working", "parentChat": "pc123", "line": "Comparing venue availability"],
                ["id": "b", "label": "Studio planner", "state": "working", "parentChat": "pc123", "steps": [["text": "Checking the speaker schedule"]]],
                ["id": "c", "label": "Travel assistant", "state": "working", "parentChat": "pc456", "line": "Looking for direct flights"]
            ]
            updateProjects(fixtureProjects)
            updateHelpers(["seq": 10, "cards": fixtureHelpers])
            rows = [
                ChatRow(id: "approval-1", kind: "approval", text: "Send the launch deck to the team?", createdAt: 1,
                        meta: #"{"details":"Share a read-only PDF link in #launch on Slack."}"#),
                ChatRow(id: "intro", kind: "agent", text: "Everything is synced with impetix. Two helpers are finishing up on Studio launch.", createdAt: 2),
                ChatRow(id: "voice-ready", kind: "user", text: "Can you walk me through the updates?", createdAt: 3,
                        meta: #"{"attachments":[{"path":"/home/impetix/.local/share/agent-node/voice-notes/pending-takes/example.wav","name":"Recording example.wav","mime":"audio/wav","size":608000}],"voice":{"file":"take-example.wav"},"dictation":{"id":"example","pending":false}}"#),
                ChatRow(id: "reply", kind: "voice_note", text: "We moved the design review to 10am.", createdAt: 4,
                        meta: #"{"file":"reply.wav"}"#)
            ]
            if args.contains("--preview-parity") {
                rows = [
                    ChatRow(id: "p1", kind: "user", text: "Log in to GitHub for me", createdAt: 10),
                    ChatRow(id: "p2", kind: "activity", text: "Opened github.com/login", createdAt: 11, meta: #"{"tool":"browser"}"#),
                    ChatRow(id: "p3", kind: "activity", text: "Ran wsl -d Ubuntu -- bash -lc \"ssh impetix 'uptime && df -h'\"", createdAt: 12, meta: #"{"tool":"machine"}"#),
                    ChatRow(id: "p4", kind: "activity", text: "Searched the Vault for GitHub", createdAt: 13, meta: #"{"tool":"memory"}"#),
                    ChatRow(id: "p5", kind: "agent", text: "Your login is ready. Password: {{vault:github-main}} and the API key `[vault:openai-key.key]`. Tap either to show it.", createdAt: 14),
                    ChatRow(id: "p6", kind: "report", text: "Three of the five tenders fit LondaCorp. The two others need a CIDB grade you do not hold.", createdAt: 15,
                            meta: #"{"title":"Tender fit review","words":1320,"markdown":"Three tenders qualify for review."}"#),
                    ChatRow(id: "p7", kind: "call", text: "Voice call", createdAt: 16,
                            meta: #"{"durationMs":184000,"lines":[{"who":"you","text":"Check the iPhone build"},{"who":"agent","text":"Build 18 is on TestFlight."}]}"#),
                    ChatRow(id: "p8", kind: "notice", text: "Reconnected to impetix", createdAt: 17)
                ]
            }
            if args.contains("--preview-share-multi") {
                let pdf1 = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 300, height: 400)).pdfData { ctx in
                    ctx.beginPage()
                    ("First brief" as NSString).draw(at: CGPoint(x: 20, y: 20), withAttributes: nil)
                }
                let pdf2 = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 300, height: 400)).pdfData { ctx in
                    ctx.beginPage()
                    ("Second brief" as NSString).draw(at: CGPoint(x: 20, y: 20), withAttributes: nil)
                }
                let payload = SharePayload(
                    note: "Compare both PDFs",
                    inlineFiles: [
                        .init(name: "Brief-1.pdf", mime: "application/pdf", data: pdf1),
                        .init(name: "Brief-2.pdf", mime: "application/pdf", data: pdf2)
                    ]
                )
                if let url = payload.shareURL { handleIncomingURL(url) }
            }
            if args.contains("--preview-browser-b6") {
                browser.pageTitle = "Agent Browser"
                browser.urlString = "https://example.com"
                browser.handoffReason = "Sign in to continue, then tap Done."
                browser.presented = true
            }
            if args.contains("--preview-restored-attachment"),
               let bytes = UIImage(named: "AgentMark")?.pngData(),
               let staged = try? AttachmentStore.stage(bytes, name: "Photo.jpg"),
               (try? AttachmentStore.keep(staged, for: "restored-1")) != nil {
                let saved: [[String: Any]] = [["id": "restored-1", "text": "Look at this photo", "vault": "", "at": Date().timeIntervalSince1970 * 1000,
                                               "files": [["name": "Photo.jpg", "mime": "image/jpeg", "size": bytes.count]]]]
                outbox = OutgoingQueue.decode(saved, clipDirectory: AudioLibrary.directory, attachmentDirectory: AttachmentStore.outboxRoot)
            }
            if args.contains("--preview-optimistic-b9") {
                if let imgBytes = UIImage(named: "AgentMark")?.pngData(),
                   let stagedImg = try? AttachmentStore.stage(imgBytes, name: "Launch-Hero.png") {
                    outbox = [
                        OutgoingMessage(
                            id: "opt-uploading",
                            chat: "main",
                            text: "Review this hero banner for the iPhone build.",
                            attachments: [
                                OutgoingAttachment(localURL: stagedImg, name: "Launch-Hero.png", mime: "image/png", size: imgBytes.count)
                            ],
                            state: .sending(progress: 0.62)
                        ),
                        OutgoingMessage(
                            id: "opt-failed",
                            chat: "main",
                            text: "And send the final notes to Ben.",
                            state: .failed("Connection lost")
                        )
                    ]
                }
            }
            if args.contains("--preview-chip-overflow") {
                rows = [
                    ChatRow(id: "co-user", kind: "user", text: "What is left to clean up?", createdAt: 10),
                    ChatRow(id: "co-1", kind: "agent", text: "One real item is left: the private archive repo from the old preview proof run still holds the intake key {{vault:ls-preview-key}} and I cannot remove it myself, so the copy stays visible in history until it is deleted from the repo. Want me to do that, changing whichever branch protections are needed first? Also see https://example.com/a/really/long/path/that/keeps/going/and/going/and/going/with/query?token=abcdefghijklmnopqrstuvwxyz0123456789 and `[vault:github-main]`, then the table below.\n\n| Item | State |\n| --- | --- |\n| Intake key in the private archive repository history | Removed from the Vault, still in the repo |\n\n```\nexport KEY=abc && curl -H \"Authorization: Bearer $KEY\" https://api.example.com/v1/some/very/long/endpoint/path/that/overflows\n```", createdAt: 11)
                ]
            }
            if args.contains("--preview-parity-r2") {
                let when = Int64(Date().timeIntervalSince1970 * 1000)
                rows = [
                    ChatRow(id: "r2-user", kind: "user", text: "Can you set up the venue and send it to @Studio launch?", createdAt: when - 9000),
                    ChatRow(id: "r2-mention", kind: "notice", text: "Sent", createdAt: when - 8500,
                            meta: #"{"mention":{"project":"p","name":"Studio launch","chat":"pc123","fresh":false,"said":"Set up the venue"}}"#),
                    ChatRow(id: "r2-helper", kind: "helper", text: "Compare three venues for the launch", createdAt: when - 8000,
                            meta: #"{"id":"a","label":"Venue research","state":"working","now":"Comparing venue availability","startedAt":\#(when - 8000)}"#),
                    ChatRow(id: "r2-reply", kind: "notice", text: "Venue shortlisted: **The Mill** is free on the 14th and fits sixty guests.", createdAt: when - 6000,
                            meta: #"{"mentionReply":{"project":"p","name":"Studio launch","chat":"pc123","glyph":"palette","color":"violet"}}"#),
                    ChatRow(id: "r2-card", kind: "card", text: "Launch budget", createdAt: when - 5000,
                            meta: #"{"card":"c1","title":"Launch budget","headline":"R 48 200 of R 60 000 spent","body":"**Launch budget**\n\nR 48 200 of R 60 000 spent. Venue booked, catering pending."}"#),
                    ChatRow(id: "r2-connect", kind: "question", text: "CONNECT|googlecalendar|Google Calendar|so I can check the venue dates", createdAt: when - 4000,
                            meta: #"{"options":["Connect","Decline"]}"#),
                    ChatRow(id: "r2-md", kind: "agent", text: """
                    ## Login for {{vault:github-main}}

                    | Service | Secret |
                    | --- | --- |
                    | GitHub | {{vault:github-main}} |
                    | OpenAI | [vault:openai-key.key] |

                    ```bash
                    export TOKEN={{vault:openai-key.key}}
                    echo done
                    ```
                    """, createdAt: when - 3000)
                ]
            }
            if args.contains("--preview-send-chat") {
                previewSendChat(args)
                if args.contains("--send-offline") { connection = .offline }
                return
            }
            if args.contains("--preview-markdown-b9") {
                rows = [
                    ChatRow(id: "md-1", kind: "agent", text: """
                    ## Build 9 Ready

                    - **Live Call** audio pipeline fixed for Bluetooth and wired earphones
                    - Inline code like `AVAudioSession` renders in SF Mono

                    ```swift
                    let session = AVAudioSession.sharedInstance()
                    try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.allowBluetooth, .allowBluetoothA2DP, .defaultToSpeaker])
                    ```

                    ```openui-lang
                    root = Card([title, draft])
                    title = CardHeader("Draft reply", "Ready to copy")
                    draft = MarkDownRenderer("Hey team, Build 9 is ready with fixed live calls, instant optimistic sends, and clean code blocks.", "clear")
                    ```
                    """, createdAt: 10)
                ]
            }
            return
        }
        if fixture && args.contains("--build5") {
            Look.store.set("forest", forKey: "accent")
            Look.store.set("ghost", forKey: "mascot")
            let server = Link(address: URL(string: "https://server.example")!, fingerprint: "server-fixture", pass: "", name: "impetix")
            let pc = Link(address: URL(string: "https://pc.example")!, fingerprint: "pc-fixture", pass: "", name: "DESKTOP-MSHPVRG")
            let switching = args.contains("--preview-switch")
            link = switching ? pc : server
            answerOrder = switching ? [pc] : [server, pc]
            connection = switching || args.contains("--offline") ? .offline : .online
            let fixtureProjects: [Fields] = [
                ["id": "p", "name": "Studio launch", "description": "The first collection", "icon": ["glyph": "palette", "color": "violet"], "chats": ["pc123"]],
                ["id": "s", "name": "Summer trip", "description": "Travel plans", "icon": ["glyph": "✈️", "color": "ocean"], "chats": ["pc456"]]
            ]
            let fixtureHelpers: [Fields] = [
                ["id": "a", "label": "Venue research", "state": "working", "parentChat": "pc123", "line": "Comparing venue availability"],
                ["id": "b", "label": "Studio planner", "state": "working", "parentChat": "pc123", "steps": [["text": "Checking the speaker schedule"]]],
                ["id": "c", "label": "Travel assistant", "state": "working", "parentChat": "pc456", "line": "Looking for direct flights"]
            ]
            updateProjects(fixtureProjects)
            updateHelpers(["seq": 5, "cards": fixtureHelpers])
            if let program = ProofCards.programs.first(where: { args.contains("--preview-" + $0.key) })?.value {
                rows = [ChatRow(id: "proof", kind: "agent", text: "```openui-lang\n" + program + "\n```", createdAt: 1)]
                return
            }
            if args.contains("--preview-share") {
                let pdf = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 400, height: 600)).pdfData { context in
                    context.beginPage()
                    ("Shared brief" as NSString).draw(at: CGPoint(x: 24, y: 24), withAttributes: nil)
                }
                let payload = SharePayload(
                    text: "Studio launch venue notes",
                    url: "https://example.com/venue",
                    note: "Summarise this and check availability",
                    inlineName: "Venue-Brief.pdf",
                    inlineMime: "application/pdf",
                    inlineData: pdf
                )
                if let url = payload.shareURL { handleIncomingURL(url) }
                openComposer = false
                rows = [
                    ChatRow(id: "intro", kind: "agent", text: "Share anything from Safari, Photos or Files and it lands right here.", createdAt: 1)
                ]
                return
            }
            if args.contains("--preview-attachments") {
                if let bytes = UIImage(named: "AgentMark")?.pngData(), let image = try? AttachmentStore.stage(bytes, name: "Agent.png") {
                    let pdf = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 400, height: 600)).pdfData { context in
                        context.beginPage()
                        ("Studio brief" as NSString).draw(at: CGPoint(x: 24, y: 24), withAttributes: nil)
                    }
                    attach(image)
                    if let file = try? AttachmentStore.stage(pdf, name: "Studio brief.pdf") { attach(file) }
                    draft = "Please check the brief and artwork."
                    await send()
                }
                return
            }
            let frozen = args.contains("--preview-playing")
            rows = [
                ChatRow(id: "intro", kind: "agent", text: "The revised agenda is ready for tomorrow.", createdAt: 1),
                ChatRow(id: frozen ? "voice-playing" : "voice-ready", kind: "user", text: "Can you walk me through the changes?", createdAt: 2,
                        meta: #"{"voice":{"file":"take-example.wav"},"dictation":{"pending":false}}"#),
                ChatRow(id: "response", kind: "agent", text: "Here’s the short version.", createdAt: 3),
                ChatRow(id: "reply", kind: "voice_note", text: "We moved the design review to the morning.", createdAt: 4,
                        meta: #"{"file":"reply.wav"}"#)
            ]
            return
        }
        if fixture && args.contains("--preview-media") {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "MacBook Air")
            connection = .online
            let token = String(repeating: "a", count: 32)
            rows = [
                ChatRow(id: "media-request", kind: "user", text: "Show me the new icon.", createdAt: 1),
                ChatRow(id: "media", kind: "media", text: "Agent for iPhone", createdAt: 2,
                        meta: #"{"kind":"image","src":"agent-media://f/\#(token)"}"#)
            ]
            if args.contains("--media-scroll") {
                let earlier = (0..<40).map { ChatRow(id: "filler-\($0)", kind: "agent", text: "Earlier message \($0)", createdAt: Int64($0 - 40)) }
                rows.insert(contentsOf: earlier, at: 0)
            }
            if let data = UIImage(named: "AgentMark")?.pngData() {
                let hash = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
                do {
                    let result = try await Inbox.shared.receive(["name": "Agent.png", "size": data.count, "total": 1,
                        "transferId": "sample-icon", "index": 0, "sha256": hash, "dataBase64": data.base64EncodedString()])
                    if result["status"] as? String == "received" { received = Inbox.files }
                } catch { self.error = error.localizedDescription }
            }
            return
        }
        #endif
        if fixture && args.contains("--preview-empty") {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "MacBook Air")
            connection = .online
            return
        }
        if fixture, args.contains("--preview-review") {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "Demo node")
            connection = .online
            rows = [
                ChatRow(id: "question", kind: "question", text: "Which week should I compare?", createdAt: 1,
                        meta: #"{"options":["Last week","This week"]}"#),
                ChatRow(id: "approval", kind: "approval", text: "Share the weekly report?", createdAt: 2,
                        meta: #"{"details":"Share a read-only copy with the project team."}"#)
            ]
            return
        }
        if fixture, args.contains("--preview-chart") {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "Demo node")
            connection = .online
            rows = [ChatRow(id: "chart", kind: "agent", text: """
            ```openui-lang
            root = Card([title, chart, note])
            title = CardHeader("Tasks completed", "Monday to Friday")
            chart = BarChart(["Mon","Tue","Wed","Thu","Fri"], [Series("Tasks", [5,8,6,9,4])])
            note = MarkDownRenderer("Thursday was the busiest day with nine tasks completed.", "clear")
            ```
            """, createdAt: 1)]
            return
        }
        if fixture, args.contains("--preview-chat"), let offer = try? PairOffer(address: "node.example", code: "ABCD2345") {
            await pair(offer, checkedFingerprint: nil)
            await send("Check the link")
            return
        }
        guard !fixture, link == nil, let saved = LinkStore.load(), !saved.isEmpty else { return }
        let ordered = PairedNode.sortedForAnswerOrder(saved)
        applyPhoneDefaults(ordered)
        answerOrder = ordered
        link = ordered.first
        consumeDraft()
        consumeShared()
        LinkProof.mark()
        if !LinkProof.text.isEmpty { await send(LinkProof.text) }
        // iOS can start the app without showing it. It connects when it comes on screen.
        if UIApplication.shared.applicationState == .background { backgroundedAt = Date() }
        await connect()
    }

    func pair(_ offer: PairOffer, checkedFingerprint: String?) async {
        guard !busy else { return }
        busy = true
        error = nil
        defer { busy = false }
        do {
            if fixture {
                link = Link(address: offer.addresses[0], fingerprint: "", pass: "", name: "Demo node")
                connection = .online
                draft = ProcessInfo.processInfo.environment["FIXTURE_TEXT"] ?? ""
                return
            }
            defer { pairingStatus = nil }
            let pairedBrains = try await NodeClient.pairMesh(offer, checkedFingerprint: checkedFingerprint) { self.pairingStatus = $0 }
            guard let primary = pairedBrains.first else { throw WireError.invalidResponse }
            // Merge all mesh brains (e.g. impetix + PC) in priority order so no second pairing is ever needed.
            var merged = pairedBrains
            for existing in answerOrder where !merged.contains(where: { $0.fingerprint == existing.fingerprint }) {
                merged.append(existing)
            }
            merged = PairedNode.sortedForAnswerOrder(merged)
            try LinkStore.save(merged)
            applyPhoneDefaults(merged)
            answerOrder = merged
            reconnect?.cancel()
            client?.close()
            client = nil
            connection = .connecting
            attempts.retire()
            routeCheck?.cancel()
            snapshotInProgress = false
            activate(merged.first ?? primary)
            await connect()
        } catch { self.error = error.localizedDescription }
    }

    private func applyPhoneDefaults(_ nodes: [Link]) {
        guard nodes.contains(where: { $0.name == "DESKTOP-MSHPVRG" || $0.isImpetix }) else { return }
        if Look.store.object(forKey: "accent") == nil { Look.store.set("forest", forKey: "accent") }
        if Look.store.object(forKey: "mascot") == nil { Look.store.set("ghost", forKey: "mascot") }
    }

    func prefer(_ paired: Link) async throws {
        guard !fixture, !recording else { return }
        let order = paired.preferred(over: answerOrder)
        try LinkStore.save(order)
        applyPhoneDefaults(order)
        answerOrder = order
        reconnect?.cancel()
        client?.close()
        client = nil
        connection = .connecting
        attempts.retire()
        routeCheck?.cancel()
        snapshotInProgress = false
        activate(paired)
        await connect()
    }

    private func activate(_ next: Link) {
        if link?.fingerprint != next.fingerprint {
            rows = []
            backgroundRows = []
            for task in uploadTasks.values { task.cancel() }
            uploadTasks.removeAll()
            // A message for one of his projects goes to that project whichever computer answers.
            outbox = OutgoingMessage.movedToAnotherComputer(outbox)
            wakes = []
            primaryHelpers = []
            primaryProjects = []
            serverHelpers = []
            serverProjects = []
            helperSnapshot = nil
            lastHelperSeq = nil
            library.stop()
            vaultRef = nil
            draft = ""
            audio = nil
            files = []
            retryID = nil
            uncertainSend = false
            agentName = "Agent"
            UserDefaults.standard.set(agentName, forKey: "assistantName")
        }
        link = next
        consumeDraft()
    }

    private let attempts = LinkAttempts()
    private var routeCheck: Task<NodeClient.ProbeResult, Never>?
    private var quietCheck: Task<Void, Never>?
    private var hasDraft: Bool { !draft.isEmpty || audio != nil || !files.isEmpty || vaultRef != nil || uncertainSend || !outbox.isEmpty }

    private func retryLater() {
        reconnect?.cancel()
        guard mayLink else { return } // opening the app connects at once
        reconnect = Task { [weak self] in
            // Quick at first for a dropped moment, backing off to 15 s on a long dead spot.
            let delays: [Double] = [1, 2, 3, 5, 8, 12, 15]
            let wait = delays[min(self?.retryStep ?? 0, delays.count - 1)]
            self?.retryStep += 1
            try? await Task.sleep(for: .seconds(wait))
            guard !Task.isCancelled, let self else { return }
            if self.busy || self.recording { self.retryLater(); return }
            self.reconnect = nil
            await self.connect()
        }
    }

    /// Off screen iOS freezes the app within seconds, in the middle of whatever it is doing. A connection begun there
    /// stays half open on the network, so none is, unless something really keeps the app running.
    private var mayLink: Bool {
        guard backgroundedAt != nil else { return true }
        let stay = StayConnected.shared
        return (stay.on && !stay.needsAlways) || LiveCall.running || PhoneLocationService.shared.live
    }

    func enteredBackground() {
        guard !fixture else { return }
        backgroundedAt = Date()
        BackgroundCursor.markSeen(rows)
        BackgroundRefresh.shared.scheduleNext()
        guard !mayLink else { return }
        // Nothing half open may stay behind: the app is about to be frozen with it.
        if attempts.running, client?.heardWithin(LinkAttempts.alive) != true { giveUpAttempt("the app left the screen") }
        reconnect?.cancel()
        reconnect = nil
        networkChange?.cancel()
        quietCheck?.cancel()
        failBackTry?.cancel()
        serverPoll?.cancel()
        serverPoll = nil
        spareOpening?.abort()
        spareOpening = nil
    }

    /// The app is on screen. Whatever was still trying to connect from before is dead or on a road that is gone, and
    /// waiting for it is what kept the phone offline: it goes, and one new attempt starts now.
    func becameActive() async {
        guard !fixture else { return }
        let wasAway = backgroundedAt != nil
        backgroundedAt = nil
        BackgroundRefresh.shared.cancelUnfinished()
        if attempts.leftOver(wasAway: wasAway, talking: client?.heardWithin(LinkAttempts.alive) == true) {
            giveUpAttempt("the app was opened")
        }
        if wasAway || !online { retryStep = 0 }
        await resume(forceCatchUp: true)
        if online, serverPoll == nil { startServerPoll() }
    }

    /// The attempt under way ends here: its sockets close now, and nothing it still answers counts.
    private func giveUpAttempt(_ why: String) {
        guard attempts.retire() else { return }
        routeCheck?.cancel()
        routeCheck = nil
        if let client {
            PhoneLog.link("main", client, "given up, " + why)
            self.client = nil
            client.abort()
        }
        snapshotInProgress = false
        connection = .connecting // a new one follows at once, or when the app is opened
    }

    /// A slow answer from a link that spoke a moment ago is no reason to drop it. Look once more when that moment is
    /// over and nothing new came, so a link that died with the old network is not kept until the next heartbeat.
    private func lookAgain(_ node: NodeClient) {
        quietCheck?.cancel()
        let heard = node.lastFrameAt
        quietCheck = Task { [weak self, weak node] in
            try? await Task.sleep(for: .seconds(max(1, heard.timeIntervalSinceNow + LinkAttempts.alive + 0.5)))
            guard !Task.isCancelled, let self, let node, self.client === node, node.open, node.lastFrameAt == heard, self.mayLink else { return }
            Task { await self.resume(forceCatchUp: true) }
        }
    }

    func resume(forceCatchUp: Bool = false) async {
        guard !fixture, link != nil else { return }
        let wasBackgrounded = backgroundedAt != nil
        // A nudge can come while the app is still off screen (Stay connected).
        if UIApplication.shared.applicationState != .background { backgroundedAt = nil }
        guard !attempts.running else { return }

        if online, let client, client.open {
            if link?.fingerprint != answerOrder.first?.fingerprint && !hasDraft && !thinking && !recording,
               Date().timeIntervalSince(lastReconnectAt) > 60 {
                // The better computer is asked first and this link stays until it answers.
                lastReconnectAt = Date()
                failBackNotBefore = .distantPast
                failBack()
            }
            // Fetch missed messages FIRST with a tight timeout so iOS-suspended sockets never stall for 30s.
            let fastTimeout = (wasBackgrounded || forceCatchUp) ? 3 : 8
            do {
                try await refresh(client, timeoutSeconds: fastTimeout)
                resumeFailedOutgoing()
                if let state = try? await client.call("chat.state", ["main"], timeoutSeconds: 4) as? [String: Any],
                   self.client === client {
                    thinking = state["running"] as? Bool ?? false
                }
                Task { @MainActor [weak self, weak client] in
                    guard let self, let client, self.client === client else { return }
                    await self.syncLiveState(client)
                    if let snapshot = try? await client.call("wakeups.list", []) as? [String: Any], self.client === client {
                        self.applyWakes(snapshot)
                    }
                    await self.syncMeshBrains(client)
                }
                return
            } catch {
                guard self.client === client else { return }
                // A slow catch-up is not a dead link. The node spoke in the last 20 s, or answers a ping, so keep
                // the one main socket. Only a link that is really silent is rebuilt.
                if client.open, client.heardWithin(LinkAttempts.alive) { lookAgain(client); return }
                if client.open, (try? await client.call("chat.state", ["main"], timeoutSeconds: 8)) != nil,
                   self.client === client { return }
                guard self.client === client else { return }
            }
        }
        lastReconnectAt = Date()
        // Reconnect silently in place (keeps existing messages on screen, no 'Updating' or offline flicker).
        await connect(silent: !rows.isEmpty)
    }

    /// In a task of its own: a view that goes away (pull to refresh) must not take the attempt with it.
    func connect(silent: Bool = false) async {
        await Task { await connectRound(silent: silent) }.value
    }

    private func connectRound(silent: Bool) async {
        guard !attempts.running, !fixture else { return }
        reconnect?.cancel()
        reconnect = nil
        guard mayLink else { return }
        let round = attempts.start(network: network)
        defer { attempts.finish(round) }
        heartbeat?.cancel()
        client?.close()
        client = nil
        snapshotInProgress = false
        if !silent {
            connection = .connecting
            thinking = false
            error = nil
        } else if !online {
            connection = .connecting
        }
        // Never move pending or uncertain content to a different node.
        let candidates = hasDraft || recording ? [link].compactMap { $0 } : answerOrder
        var firstError: String?
        let linked = await attempts.run(round, candidates.map(\.orderedAddresses), check: { index, addresses in
            let check = Task { await NodeClient.probeReachable(addresses, fingerprint: candidates[index].fingerprint, timeout: 6) }
            self.routeCheck = check
            switch await check.value {
            case .reachable(let address): return address
            case .failed(let failures):
                guard self.attempts.isCurrent(round) else { return nil }
                let summary = RouteFailure.summary(failures)
                PhoneLog.add("link main \(candidates[index].displayName): none of \(addresses.count) addresses answered. " + summary)
                if firstError == nil { firstError = summary }
                return nil
            }
        }, attempt: { index, address in
            let brain = candidates[index]
            let signedIn = await self.attempt(Link(
                id: brain.id, address: address, fingerprint: brain.fingerprint,
                pass: brain.pass, name: brain.name, deviceID: brain.deviceID,
                alternatives: brain.orderedAddresses.filter { $0 != address },
                priority: brain.priority, pairedAt: brain.pairedAt
            ), round: round)
            if !signedIn, firstError == nil { firstError = self.error }
            return signedIn
        }, wait: { try? await Task.sleep(for: .seconds($0)) })
        guard !linked, attempts.isCurrent(round) else { return }
        if let firstError { self.error = firstError }
        connection = .offline
        retryLater()
    }

    /// The server's own helpers, read over a short second connection, so the strip shows them in every mode.
    private func startServerPoll() {
        guard !fixture else { return }
        serverPoll?.cancel()
        serverPoll = Task { [weak self] in
            while !Task.isCancelled {
                await self?.refreshServerHelpers()
                self?.failBack()
                try? await Task.sleep(for: .seconds(self?.serverBackoff ?? 12))
            }
        }
    }

    private func serverReady() async -> Link? {
        guard !fixture, online, let server = answerOrder.first(where: { $0.isImpetix }),
              server.fingerprint != link?.fingerprint else { return nil }
        guard case .reachable(let reachable) = await NodeClient.probeReachable(server.orderedAddresses, fingerprint: server.fingerprint, timeout: 4) else { return nil }
        return Link(id: server.id, address: reachable, fingerprint: server.fingerprint, pass: server.pass, name: server.name,
                    deviceID: server.deviceID, alternatives: server.orderedAddresses.filter { $0 != reachable },
                    priority: server.priority, pairedAt: server.pairedAt)
    }

    private func refreshServerHelpers() async {
        if let held = serverNode, !held.open { serverNode = nil }
        // Phone is already on the server: nothing to poll, drop the spare link.
        if link?.fingerprint == answerOrder.first(where: { $0.isImpetix })?.fingerprint {
            serverNode?.close(); serverNode = nil
            if !serverHelpers.isEmpty || !serverProjects.isEmpty { serverHelpers = []; serverProjects = [] }
            return
        }
        guard let ready = await serverReady() else {
            if !serverHelpers.isEmpty || !serverProjects.isEmpty { serverHelpers = []; serverProjects = [] }
            if !Task.isCancelled { serverBackoff = min(serverBackoff * 2, 60) }
            return
        }
        guard !Task.isCancelled else { return }
        let node: NodeClient
        if let held = serverNode, held.open, serverNodeFingerprint == ready.fingerprint {
            node = held
        } else {
            serverNode?.close(); serverNode = nil
            node = NodeClient(link: ready)
            spareOpening = node
            defer { if spareOpening === node { spareOpening = nil } }
            do { try await node.connect(ready) } catch {
                if spareOpening === node { PhoneLog.link("spare", node, "failed: " + error.localizedDescription) }
                node.close()
                if !Task.isCancelled { serverBackoff = min(serverBackoff * 2, 60) }
                return
            }
            guard !Task.isCancelled else { node.close(); return }
            serverNode = node
            serverNodeFingerprint = ready.fingerprint
        }
        do {
            let snap = try await node.call("helpers.cards", [], timeoutSeconds: 6) as? Fields
            let projects = (try? await node.call("data.list", ["project"], timeoutSeconds: 6)) as? [Fields]
            guard link?.fingerprint != ready.fingerprint else { return }
            serverHelpers = snap?["cards"] as? [Fields] ?? []
            if let projects { serverProjects = projects }
            serverBackoff = 12
        } catch {
            node.close()
            if serverNode === node { serverNode = nil }
            serverBackoff = min(serverBackoff * 2, 60)
        }
    }

    /// One call to the server node while the phone is connected elsewhere (stopping a server helper).
    func serverRequest(_ name: String, _ args: [Any]) async throws -> Any {
        guard let ready = await serverReady() else { throw WireError.disconnected }
        let node: NodeClient
        if let held = serverNode, held.open, serverNodeFingerprint == ready.fingerprint { node = held }
        else {
            serverNode?.close()
            node = NodeClient(link: ready)
            spareOpening = node
            defer { if spareOpening === node { spareOpening = nil } }
            try await node.connect(ready)
            serverNode = node
            serverNodeFingerprint = ready.fingerprint
        }
        let result = try await node.call(name, args, timeoutSeconds: 10)
        await refreshServerHelpers()
        return result
    }

    private func monitor(_ node: NodeClient) {
        heartbeat?.cancel()
        heartbeat = Task { [weak self, weak node] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(25))
                guard !Task.isCancelled, let node, self?.client === node else { return }
                do { _ = try await node.call("chat.state", ["main"]) }
                catch WireError.disconnected {
                    guard !Task.isCancelled, self?.client === node else { return }
                    if node.open, node.heardWithin(LinkAttempts.alive) { continue } // busy, not gone
                    node.close()
                    node.onClose?()
                    return
                } catch { continue }
            }
        }
    }

    private func syncLiveState(_ node: NodeClient) async {
        await refreshGive()
        if let snap = try? await node.call("helpers.cards", []) as? Fields, client === node {
            updateHelpers(snap, fromPush: false)
        }
        if let projects = try? await node.call("data.list", ["project"]) as? [Fields], client === node {
            updateProjects(projects)
        }
    }

    private func syncMeshBrains(_ node: NodeClient) async {
        guard !fixture, client === node else { return }
        guard let raw = try? await node.call("devices.list", []), client === node else { return }
        let entries = (raw as? [Fields]) ?? ((raw as? Fields)?["devices"] as? [Fields]) ?? []
        guard !entries.isEmpty else { return }
        let merged = PairedNode.mergeMeshDevices(entries, current: answerOrder)
        guard !merged.isEmpty else { return }
        if merged != answerOrder {
            answerOrder = merged
            applyPhoneDefaults(merged)
            try? LinkStore.save(merged)
        }
        failBack()
    }

    /// Silently returns to the first node in the answer order once it is reachable again (the server, normally).
    /// Never while a draft, recording, reply or send is in flight.
    func failBack() {
        guard !fixture, let best = answerOrder.first, best.fingerprint != link?.fingerprint,
              !hasDraft, !recording, !thinking, !busy, !attempts.running, mayLink, Date() >= failBackNotBefore else { return }
        // Each try waits longer than the last, so a node that answers health but will not hold a link cannot make
        // the phone hop between nodes every poll.
        failBackNotBefore = Date().addingTimeInterval(failBackDelay)
        failBackDelay = min(failBackDelay * 2, 600)
        failBackTry?.cancel()
        failBackTry = Task { @MainActor [weak self] in
            guard let self else { return }
            guard case .reachable(let reachable) = await NodeClient.probeReachable(best.orderedAddresses, fingerprint: best.fingerprint, timeout: 4) else {
                return
            }
            guard self.link?.fingerprint != best.fingerprint else { return }
            guard !self.hasDraft, !self.recording, !self.thinking, !self.busy, !self.attempts.running, !Task.isCancelled,
                  self.link?.fingerprint != best.fingerprint else { return }
            let ready = Link(
                id: best.id, address: reachable, fingerprint: best.fingerprint,
                pass: best.pass, name: best.name, deviceID: best.deviceID,
                alternatives: best.orderedAddresses.filter { $0 != reachable },
                priority: best.priority, pairedAt: best.pairedAt
            )
            Task { try? await self.prefer(ready) } // its own task: leaving the screen ends the asking, not the move
        }
    }

    /// One connection to one address. True once it signed in: from then on it is the link, and its end is `onClose`.
    private func attempt(_ link: Link, round: Int) async -> Bool {
        let node = NodeClient(link: link)
        client = node
        lastHelperSeq = nil
        node.onEvent = { [weak self, weak node] name, payload in
            guard let self, self.client === node, self.link?.fingerprint == link.fingerprint else { return }
            self.handle(name, payload)
        }
        node.onClose = { [weak self, weak node] in
            guard let self, let node, self.client === node else { return }
            if !self.attempts.running { PhoneLog.link("main", node, "closed") }
            self.connection.closed(current: true, tryingNext: self.attempts.running)
            self.heartbeat?.cancel()
            self.thinking = false
            if !self.attempts.running { self.retryLater() }
        }
        do {
            // One limit for the network, the certificate and signing in together.
            let (state, rowsFetch) = try await limited(LinkAttempts.limit) {
                try await node.connect(link)
                // Fetch missed messages FIRST immediately on reconnect (before secondary syncs) so catch-up is instant.
                let rows = Task { @MainActor () -> Any? in
                    try? await node.call("data.list", ["chat_item", ["v": 2, "limit": 100]], timeoutSeconds: 8)
                }
                return (try await node.call("chat.state", ["main"], timeoutSeconds: Int(LinkAttempts.limit)) as? [String: Any], rows)
            }
            let initialPage = await rowsFetch.value
            guard client === node, attempts.isCurrent(round), state != nil else { throw WireError.invalidResponse }
            if self.link?.fingerprint != link.fingerprint && (hasDraft || recording) { throw WireError.disconnected }
            activate(link)
            guard node.open else { throw WireError.disconnected }
            connection.receivedReply(current: client === node)
            attempts.finish(round)
            PhoneLog.link("main", node, "the link is up")
            // Back-off resets only after the link has held 30 s, so a link that drops at once keeps backing off.
            stableReset?.cancel()
            stableReset = Task { [weak self, weak node] in
                try? await Task.sleep(for: .seconds(30))
                guard !Task.isCancelled, let self, let node, self.client === node, node.open else { return }
                self.retryStep = 0
                self.failBackDelay = 30
            }
            monitor(node)
            startServerPoll()
            error = nil
            thinking = state?["running"] as? Bool ?? false
            if let snapshot = initialPage as? [[String: Any]] {
                applySnapshot(snapshot)
            } else {
                do { try await refresh(node, timeoutSeconds: 8) }
                catch { if client === node && node.open { self.error = "Chat history could not be refreshed." } }
            }
            guard client === node, node.open else { return true }
            resumeFailedOutgoing()
            Task { @MainActor [weak self, weak node] in
                guard let self, let node, self.client === node else { return }
                await self.syncLiveState(node)
                if let snapshot = try? await node.call("wakeups.list", []) as? [String: Any], self.client === node {
                    self.applyWakes(snapshot)
                }
                if let settings = try? await node.call("settings.get", []) as? [String: Any],
                   let name = (settings["agentName"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                   !name.isEmpty, self.client === node {
                    self.agentName = name
                    UserDefaults.standard.set(name, forKey: "assistantName")
                }
                await self.syncMeshBrains(node)
                await self.registerPush()
                await Alerts.requestIfUndetermined()
            }
            return true
        } catch {
            if client === node {
                PhoneLog.link("main", node, "failed: " + error.localizedDescription)
                node.close()
                self.error = error.localizedDescription
            }
            return false
        }
    }

    private func applySnapshot(_ snapshot: [[String: Any]]) {
        backgroundRows = (snapshot.compactMap(decode).filter { !changedIDs.contains($0.id) && $0.isFoldedBackground }
            + backgroundRows.filter { changedIDs.contains($0.id) }).sorted(by: chronological)
        let merged = snapshot.compactMap(decode).filter { !changedIDs.contains($0.id) && visible($0) }
        rows = ThreadDedupe.collapse((merged + rows.filter { changedIDs.contains($0.id) }).sorted(by: chronological))
        BackgroundCursor.markSeen(rows)
        reconcileOutbox()
    }

    private func refresh(_ node: NodeClient, timeoutSeconds: Int? = nil) async throws {
        guard !snapshotInProgress else { return }
        snapshotInProgress = true
        changedIDs.removeAll()
        defer { if client === node { snapshotInProgress = false } }
        let page = try await node.call("data.list", ["chat_item", ["v": 2, "limit": 100]], timeoutSeconds: timeoutSeconds)
        guard let snapshot = page as? [[String: Any]], client === node else { throw WireError.invalidResponse }
        applySnapshot(snapshot)
    }

    /// Quiet "N background updates" line: routine and helper plumbing stays out of the chat unless he opens it.
    /// Background rows that have something to show. Kept apart from `rows`; drawn in the thread only while opened.
    @Published private(set) var backgroundRows: [ChatRow] = []
    /// Settings > "Show Agent background messages". Off by default: the chat shows no fold and no background rows.
    /// On: the rows sit inline, muted, in time order (Android's switch). Fixtures set it directly.
    @Published var showBackground = UserDefaults.standard.bool(forKey: "showBackgroundMessages") {
        didSet { UserDefaults.standard.set(showBackground, forKey: "showBackgroundMessages") }
    }
    /// The thread as drawn: the chat rows, plus the background rows in time order only when the switch is on.
    private var allThreadRows: [ChatRow] {
        showBackground && !backgroundRows.isEmpty ? (rows + backgroundRows).sorted(by: chronological) : rows
    }

    /// A run of step lines is one folded row: only its first row is listed here.
    var threadRows: [ChatRow] {
        var out: [ChatRow] = []
        for row in allThreadRows {
            if row.isLiveStepCandidate { continue } // step lines are live only: see `liveStep`
            if row.kind == "activity", out.last?.kind == "activity" { continue }
            out.append(row)
        }
        return out
    }

    /// The single step line shown while the main agent's turn runs; nil once it is done.
    var liveStep: ChatRow? { ChatExtras.liveStep(rows, working: thinking) }

    /// Every step line in the run that starts at this row.
    func activityRun(from id: String) -> [ChatRow] {
        let all = allThreadRows
        guard let start = all.firstIndex(where: { $0.id == id }) else { return [] }
        return Array(all[start...].prefix { $0.kind == "activity" })
    }

    /// The text of a file on the node (a report), by its path.
    func readText(_ path: String) async throws -> String {
        guard let link, let client, online, !path.isEmpty else { throw WireError.disconnected }
        let bytes = try await client.attachment(path, on: link)
        guard self.client === client, let text = String(data: bytes, encoding: .utf8) else { throw WireError.invalidResponse }
        return text
    }

    /// The main chat's whitelist: see `ChatRow.showsInMainChat`. Helper rows are never drawn here; the strip shows them.
    private func visible(_ row: ChatRow) -> Bool { row.showsInMainChat || row.isLiveStepCandidate }

    /// A helper only shows in the chat while it works. Once it is done the agent's own reply carries its result;
    /// if that reply never came, the helper stays so its result is not lost (same rule as Android).
    private func showsHelperRow(_ row: ChatRow) -> Bool {
        let m = row.metadata
        let state = (m["state"] as? String ?? "working").lowercased()
        if state == "stopped" { return false }
        if state == "working" || state == "running" || state == "queued" { return true }
        let ended = (m["endedAt"] as? NSNumber)?.int64Value ?? Int64.max
        let lastAgent = rows.filter { $0.kind == "agent" }.map(\.createdAt).max() ?? 0
        return !(lastAgent > ended)
    }

    private func chronological(_ lhs: ChatRow, _ rhs: ChatRow) -> Bool {
        (lhs.createdAt, lhs.id) < (rhs.createdAt, rhs.id)
    }

    private func decode(_ object: [String: Any]) -> ChatRow? {
        guard let data = try? JSONSerialization.data(withJSONObject: object) else { return nil }
        return try? JSONDecoder().decode(ChatRow.self, from: data)
    }

    private static let workspaceEntities: Set<String> = [
        "task", "goal", "project", "memory", "trigger", "device", "profile", "account", "miniapp", "learned"
    ]

    private func handle(_ name: String, _ payload: [String: Any]) {
        if !attempts.running && client?.open == true && connection != .online { connection.receivedReply(current: true) }
        if name.hasSuffix("helpers.cards") { updateHelpers(payload, fromPush: true); return }
        if name.hasSuffix("apps.changed") || name.hasSuffix("profiles.changed") {
            revision += 1
        } else if name.hasSuffix("data.changed"), let entity = payload["entity"] as? String,
                  Self.workspaceEntities.contains(entity) {
            if entity == "project", let node = client {
                Task {
                    if let projects = try? await node.call("data.list", ["project"]) as? [Fields], self.client === node {
                        self.updateProjects(projects)
                    }
                }
            }
            revision += 1
        }
        // The default he set and the order he used them in are kept there, for every device of his.
        if name.hasSuffix("data.changed"), payload["entity"] as? String == "pref" {
            giveRefresh?.cancel()
            giveRefresh = Task {
                try? await Task.sleep(for: .milliseconds(400))
                if !Task.isCancelled { await refreshGive() }
            }
        }
        if name == "wakeups.changed" { applyWakes(payload) }
        if name == "device.command", payload["kind"] as? String == "tool",
           let tool = payload["tool"] as? String,
           let id = payload["id"] as? String, let client {
            let args = payload["args"] as? [String: Any] ?? [:]
            if tool == "receive_file" || tool == "file_receive" {
                Task {
                    do {
                        let result: Fields
                        if tool == "file_receive" {
                            result = try await Inbox.shared.receiveLegacy(args)
                        } else {
                            result = try await Inbox.shared.receive(args)
                        }
                        if result["status"] as? String == "received" || result["type"] as? String == "file" {
                            received = Inbox.files
                        }
                        if let name = result["name"] as? String { Self.announceReceived(name) }
                        _ = try? await client.call("device.result", [id, true, result])
                    } catch { _ = try? await client.call("device.result", [id, false, error.localizedDescription]) }
                }
            } else if tool == "vault_confirm" || tool == "vault_enrol" {
                Task {
                    let answer = tool == "vault_confirm"
                        ? await VaultGate.shared.confirm(payload: args["payload"] as? String ?? "")
                        : await VaultGate.shared.enrol(challenge: args["challenge"] as? String ?? "")
                    _ = try? await client.call("device.result", [id, true, answer], timeoutSeconds: 20)
                }
            } else if tool.hasPrefix("browser_") {
                Task {
                    do {
                        let result = try await self.browser.execute(tool: tool, args: args, model: self)
                        _ = try? await client.call("device.result", [id, true, result])
                    } catch {
                        _ = try? await client.call("device.result", [id, false, error.localizedDescription])
                    }
                }
            } else if LocationTools.handles(tool) {
                Task {
                    do {
                        let result = try await LocationTools.execute(tool: tool, args: args)
                        _ = try? await client.call("device.result", [id, true, result])
                    } catch {
                        _ = try? await client.call("device.result", [id, false, error.localizedDescription])
                    }
                }
            } else if PhoneFileTools.handles(tool) {
                Task {
                    do {
                        let result = try await PhoneFileTools.execute(tool: tool, args: args)
                        _ = try? await client.call("device.result", [id, true, result])
                    } catch {
                        PhoneLog.add("\(tool) failed: " + error.localizedDescription)
                        _ = try? await client.call("device.result", [id, false, error.localizedDescription])
                    }
                }
            } else if PhoneControl.handles(tool) {
                Task {
                    do {
                        let result = try await self.phoneControl.execute(tool: tool, args: args, model: self)
                        _ = try? await client.call("device.result", [id, true, result])
                    } catch {
                        _ = try? await client.call("device.result", [id, false, error.localizedDescription])
                    }
                }
            } else if tool == "screen_look" || tool == "screen_status" {
                Task {
                    do {
                        let result = try await self.screenShare.execute(tool: tool, args: args, model: self)
                        _ = try? await client.call("device.result", [id, true, result])
                    } catch {
                        _ = try? await client.call("device.result", [id, false, error.localizedDescription])
                    }
                }
            }
        }
        if name == "agent:evt:data.changed" {
            if payload["reset"] as? Bool == true, let node = client {
                Task { try? await refresh(node) }
                return
            }
            guard payload["entity"] as? String == "chat_item" else { return }
            threadRevision += 1
            let row = (payload["row"] as? [String: Any]).flatMap(decode)
            guard let id = row?.id ?? payload["id"] as? String else { return }
            if snapshotInProgress { changedIDs.insert(id) }
            rows.removeAll { $0.id == id }
            backgroundRows.removeAll { $0.id == id }
            if payload["deleted"] as? Bool != true, let row, row.isFoldedBackground {
                backgroundRows.append(row)
                backgroundRows.sort(by: chronological)
            }
            if payload["deleted"] as? Bool != true, let row, visible(row) {
                rows.append(row)
                rows.sort(by: chronological)
                rows = ThreadDedupe.collapse(rows)
                BackgroundCursor.markSeen([row])
                reconcileOutbox(against: row)
            }
        }
        if name == "agent:evt:chat.event", ["", "main"].contains(payload["chat"] as? String ?? "") {
            switch payload["type"] as? String {
            case "run_started": thinking = true
            case "run_finished":
                thinking = false
                if let error = payload["error"] as? String, !error.isEmpty { self.error = error }
            default: break
            }
        }
    }

    var canSend: Bool {
        !recording && (!draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || audio != nil || !files.isEmpty)
    }

    func send(_ text: String? = nil) async {
        let words = (text ?? draft).trimmingCharacters(in: .whitespacesAndNewlines)
        let clip = text == nil ? audio : nil
        let documents = text == nil ? files : []
        let vault = text == nil ? vaultRef : nil
        guard !recording, !words.isEmpty || clip != nil || !documents.isEmpty else { return }

        // Clear composer immediately so the user can type the next message right away (optimistic send).
        if text == nil {
            draft = ""
            files = []
            vaultRef = nil
            if clip != nil {
                library.stop()
                audio = nil
            }
        }
        error = nil

        let outgoingID = UUID().uuidString.lowercased()
        let pendingAttachments: [OutgoingAttachment] = documents.map { url in
            let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
            // Keep a copy outside tmp before the message joins the queue, so a relaunch while it waits or uploads keeps the picture.
            let kept = (try? AttachmentStore.keep(url, for: outgoingID)) ?? url
            return OutgoingAttachment(localURL: kept, name: url.lastPathComponent, mime: mime, size: size)
        }
        let voiceDuration: Double? = clip == nil ? nil : max(1.0, lastRecordedDuration)
        lastRecordedDuration = 0
        let takeID = clip?.deletingPathExtension().lastPathComponent
        let outgoing = OutgoingMessage(
            id: outgoingID,
            chat: "main",
            text: words,
            vaultRef: vault,
            attachments: pendingAttachments,
            voiceClipURL: clip,
            voiceDurationSeconds: voiceDuration,
            voiceTakeID: takeID,
            state: .sending(progress: 0.12)
        )

        if fixture {
            outbox.append(outgoing)
            await deliverFixture(outgoing)
            return
        }

        outbox.append(outgoing)
        startDelivery(for: outgoing.id)
    }

    func retryOutgoing(_ id: String) {
        guard let index = outbox.firstIndex(where: { $0.id == id }) else { return }
        if fixture {
            outbox[index].state = .sending(progress: 0.45)
            let snapshot = outbox[index]
            Task { [weak self] in
                await self?.deliverFixture(snapshot)
            }
            return
        }
        guard !outbox[index].state.isSending else { return }
        outbox[index].state = .sending(progress: 0.12)
        startDelivery(for: id)
    }

    func dismissOutgoing(_ id: String) {
        uploadTasks.removeValue(forKey: id)?.cancel()
        outbox.removeAll { $0.id == id }
        AttachmentStore.forgetOutbox(id)
        copies.removeAll { $0.id == id && $0.state != .sent }
        givings.removeAll { $0.source == Give.source(waiting: id) && $0.state != .done }
    }

    private func resumeFailedOutgoing() {
        guard online, !fixture else { return }
        resumeGivings()
        let ids = outbox.filter { $0.state.isFailed }.map(\.id)
        for id in ids {
            retryOutgoing(id)
        }
        // A send marked "sending" whose task died with a suspended or flapping socket would sit there forever.
        for item in outbox where item.state.isSending && !item.confirmed && uploadTasks[item.id] == nil {
            startDelivery(for: item.id)
        }
    }

    private func deliverFixture(_ item: OutgoingMessage) async {
        try? await Task.sleep(for: .milliseconds(140))
        if let idx = outbox.firstIndex(where: { $0.id == item.id }) {
            outbox[idx].state = .sending(progress: 0.78)
        }
        try? await Task.sleep(for: .milliseconds(120))
        if !item.attachments.isEmpty {
            do {
                let descriptors = try await upload(item.attachments.map(\.localURL), to: nil)
                let meta = try JSONSerialization.data(withJSONObject: ["attachments": descriptors, "sendId": item.id])
                rows.append(ChatRow(id: "send-" + item.id, kind: "user", text: item.text, createdAt: item.createdAt, meta: String(decoding: meta, as: UTF8.self)))
                reconcileOutbox()
            } catch {
                if let idx = outbox.firstIndex(where: { $0.id == item.id }) { outbox[idx].state = .failed(error.localizedDescription) }
                self.error = error.localizedDescription
            }
            return
        }
        outbox.removeAll { $0.id == item.id }
        AttachmentStore.forgetOutbox(item.id)

        let time = item.createdAt
        if rows.isEmpty {
            rows = [ChatRow(id: "fixture-user", kind: "user", text: item.text, createdAt: time)]
            thinking = true
            try? await Task.sleep(for: .milliseconds(400))
            handle("agent:evt:data.changed", ["entity": "chat_item", "row": [
                "id": "fixture-agent", "kind": "agent", "text": "The node is reachable.", "createdAt": time + 1]])
            try? await Task.sleep(for: .milliseconds(650))
            handle("agent:evt:data.changed", ["entity": "chat_item", "row": [
                "id": "fixture-agent", "kind": "agent", "createdAt": time + 1,
                "text": """
                The node is reachable.

                ```openui-lang
                root = Stack([report])
                report = Card([title, summary, checks])
                title = CardHeader("Link check", "Demo node")
                summary = Callout("success", "Connected", "The node answered the simulated request.")
                checks = EntityList([{left:"Transport", right:"WebSocket"}, {left:"Result", right:"Ready"}])
                ```
                """]])
            thinking = false
        } else {
            rows.append(ChatRow(id: UUID().uuidString, kind: "user", text: item.text, createdAt: time))
        }
    }

    private func startDelivery(for id: String) {
        uploadTasks[id]?.cancel()
        uploadTasks[id] = Task { [weak self] in
            guard let self else { return }
            await self.deliverOutgoing(id)
            self.uploadTasks.removeValue(forKey: id)
        }
    }

    private func updateProgress(id: String, value: Double) {
        guard let idx = outbox.firstIndex(where: { $0.id == id }) else { return }
        if case .sending = outbox[idx].state {
            outbox[idx].state = .sending(progress: min(max(value, 0.08), 0.99))
        }
    }

    private func deliverOutgoing(_ id: String) async {
        guard let startIdx = outbox.firstIndex(where: { $0.id == id }) else { return }
        guard let node = client, online, let activeLink = link else {
            outbox[startIdx].state = .failed("Offline")
            return
        }

        do {
            let copying = outbox[startIdx].copyOf != nil
            if copying {
                guard try await readyChat(for: outbox[startIdx], on: node) else {
                    settleCopy(id, .failed, why: "That chat was deleted.")
                    outbox.removeAll { $0.id == id }
                    AttachmentStore.forgetOutbox(id)
                    return
                }
                // The computer may have cleared a file, or be another computer: then this phone's own copy goes up again.
                for file in outbox.first(where: { $0.id == id })?.attachments ?? [] {
                    guard let path = file.uploadedDescriptor?["path"] as? String else { continue }
                    if try await node.hasFile(path, on: activeLink) { continue }
                    guard FileManager.default.fileExists(atPath: file.localURL.path) else {
                        throw WireError.rejected("\(file.name) is no longer on the computer.")
                    }
                    if let at = outbox.firstIndex(where: { $0.id == id }), let n = outbox[at].attachments.firstIndex(where: { $0.id == file.id }) {
                        outbox[at].attachments[n].uploadedDescriptor = nil
                    }
                }
            }

            // 1. Upload any remaining attachments (resuming from already-uploaded descriptors on retry).
            let totalFiles = outbox.first { $0.id == id }?.attachments.count ?? 0
            if totalFiles > 0 {
                for fileIdx in 0..<totalFiles {
                    guard let currentIdx = outbox.firstIndex(where: { $0.id == id }) else { return }
                    if outbox[currentIdx].attachments[fileIdx].uploadedDescriptor != nil {
                        updateProgress(id: id, value: 0.12 + 0.72 * Double(fileIdx + 1) / Double(totalFiles))
                        continue
                    }
                    let attachment = outbox[currentIdx].attachments[fileIdx]
                    updateProgress(id: id, value: 0.12 + 0.72 * (Double(fileIdx) + 0.25) / Double(totalFiles))
                    let bytes = try await Task.detached { try AttachmentStore.read(attachment.localURL) }.value
                    let args = try ChatAttachment.upload(name: attachment.name, mime: attachment.mime, bytes: bytes)
                    guard self.client === node, online else { throw WireError.disconnected }
                    guard let saved = try await node.call("files.savePasted", args) as? Fields,
                          let path = saved["path"] as? String, !path.isEmpty else {
                        throw WireError.invalidResponse
                    }
                    if let local = try? AttachmentStore.cache(pin: activeLink.fingerprint, path: path, name: saved["name"] as? String ?? attachment.name) {
                        try? bytes.write(to: local, options: [.atomic, .completeFileProtection])
                    }
                    guard let refreshedIdx = outbox.firstIndex(where: { $0.id == id }) else { return }
                    outbox[refreshedIdx].attachments[fileIdx].uploadedDescriptor = saved
                    updateProgress(id: id, value: 0.12 + 0.72 * Double(fileIdx + 1) / Double(totalFiles))
                }
            }

            guard let currentIdx = outbox.firstIndex(where: { $0.id == id }) else { return }
            let item = outbox[currentIdx]
            let descriptors = item.attachments.compactMap(\.uploadedDescriptor)
            var body: [String: Any] = [
                "sendId": item.id,
                "sentAt": item.createdAt,
                "fresh": false,
                "text": item.wireText,
                "chat": item.chat,
                "attachments": descriptors
            ]

            // 2. Upload voice note PCM chunks (resuming if already uploaded).
            if let clip = item.voiceClipURL {
                let takeID = item.voiceTakeID ?? clip.deletingPathExtension().lastPathComponent
                if !item.voiceUploaded {
                    updateProgress(id: id, value: 0.2)
                    let samples = try await Task.detached { try VoiceRecording.pcm(clip) }.value
                    let fallbackCaption = copying ? item.text : await caption.fallback()
                    let take = try VoiceTake(id: takeID, caption: fallbackCaption, pcm: samples)
                    guard self.client === node, online else { throw WireError.disconnected }
                    try await node.upload(take) { [weak self] pct in
                        self?.updateProgress(id: id, value: 0.2 + 0.65 * pct)
                    }
                    guard self.client === node, online else { throw WireError.disconnected }
                    let cached = cacheURL(.note("take-" + take.id + ".wav"), link: activeLink)
                    if !FileManager.default.fileExists(atPath: cached.path) {
                        try? FileManager.default.copyItem(at: clip, to: cached)
                    }
                    if let idx = outbox.firstIndex(where: { $0.id == id }) {
                        outbox[idx].voiceTakeID = take.id
                        outbox[idx].voiceUploaded = true
                    }
                    body["text"] = take.caption
                    body["dictation"] = take.dictation
                } else {
                    body["text"] = item.voiceRetryText
                    body["dictation"] = ["id": takeID, "pending": true, "caption": item.voiceRetryText, "voice": true]
                }
            }

            // 3. Deliver idempotent chat.sendOnce.
            updateProgress(id: id, value: 0.90)
            guard self.client === node, online else { throw WireError.disconnected }
            var result = try await node.call("chat.sendOnce", [body]) as? [String: Any]
            if result?["stale"] as? Bool == true {
                // A long upload aged it. The node asks for it again, marked as still wanted; the same id keeps it single.
                guard self.client === node, online else { throw WireError.disconnected }
                body["fresh"] = true
                result = try await node.call("chat.sendOnce", [body]) as? [String: Any]
            }
            guard result?["accepted"] as? Bool == true else {
                throw WireError.rejected(result?["why"] as? String ?? "The node did not accept the message.")
            }

            if let idx = outbox.firstIndex(where: { $0.id == id }) {
                outbox[idx].confirmed = true
                outbox[idx].state = .sending(progress: 1.0)
            }
            if copying {
                settleCopy(id, .sent)
                if item.chat != "main" {
                    outbox.removeAll { $0.id == id }
                    AttachmentStore.forgetOutbox(id)
                    threadRevision += 1
                    return
                }
            }
            reconcileOutbox()

            // Fallback refresh if the websocket broadcast did not arrive within 2.5s.
            if outbox.contains(where: { $0.id == id }) {
                try? await Task.sleep(for: .milliseconds(2500))
                if outbox.contains(where: { $0.id == id }), self.client === node, online {
                    try? await refresh(node)
                    reconcileOutbox()
                }
            }
        } catch {
            if let idx = outbox.firstIndex(where: { $0.id == id }) {
                let message = (error as? WireError)?.localizedDescription ?? error.localizedDescription
                outbox[idx].state = .failed(message)
            }
        }
    }

    /// What the thread still draws from the outbox: an item whose echo is already a row is gone the same frame.
    var visibleOutbox: [OutgoingMessage] {
        OutgoingMessage.stillShown(outbox.filter { $0.chat == "main" }, rows: rows)
    }

    private func reconcileOutbox(against row: ChatRow? = nil) {
        let keep = Set(OutgoingMessage.stillShown(outbox, rows: rows).map(\.id))
        let gone = Set(outbox.map(\.id)).subtracting(keep)
        for id in gone { AttachmentStore.forgetOutbox(id) }
        let settled = SendToChat.landed(copies, ids: gone)
        if settled != copies { copies = settled }
        outbox.removeAll { !keep.contains($0.id) }
    }

    func draftChanged() {
        if !busy { retryID = nil }
    }

    func decide(_ row: ChatRow, approve: Bool) async -> Bool {
        guard row.isPendingApproval else { return false }
        return await respondToCard(row, key: "decision", value: approve ? "approve" : "decline")
    }

    private func respondToCard(_ row: ChatRow, key: String, value: String) async -> Bool {
        guard online, !busy else { return false }
        if let latest = rows.first(where: { $0.id == row.id }), !latest.isPendingQuestion && !latest.isPendingApproval {
            error = "This request has already been answered."
            return false
        }
        busy = true
        error = nil
        defer { busy = false }
        if !fixture {
            guard let client else { return false }
            do {
                _ = try await client.call(key == "decision" ? "chat.decide" : "chat.answer", [row.id, value])
                guard self.client === client else { return false }
            } catch {
                if self.client === client {
                    self.error = error.localizedDescription
                    threadRevision += 1
                    try? await refresh(client)
                }
                return false
            }
        }
        if let index = rows.firstIndex(where: { $0.id == row.id }) {
            let current = rows[index]
            if current.isPendingQuestion || current.isPendingApproval {
                var meta = current.metadata
                meta[key] = value
                if let data = try? JSONSerialization.data(withJSONObject: meta) {
                    if snapshotInProgress { changedIDs.insert(row.id) }
                    rows[index] = ChatRow(id: row.id, kind: row.kind, text: current.text, createdAt: current.createdAt,
                                          meta: String(decoding: data, as: UTF8.self))
                }
            }
        }
        threadRevision += 1
        return true
    }

    func toggleRecording() async {
        if recording {
            lastRecordedDuration = recorder?.currentTime ?? 0
            recorder?.stop()
            recording = false
            recorder = nil
            Task.detached(priority: .utility) {
                try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            }
            if let audio { caption.begin(audio) }
            return
        }
        guard !busy, audio == nil else { return }
        busy = true
        error = nil
        defer { busy = false }
        guard await AVAudioApplication.requestRecordPermission() else {
            error = "Allow microphone access in Settings to record a voice note."
            return
        }
        library.stop()
        do {
            let url = try AudioLibrary.newClip()
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetooth])
            try session.setActive(true)
            let recorder = try AVAudioRecorder(url: url, settings: [
                AVFormatIDKey: kAudioFormatLinearPCM,
                AVSampleRateKey: 16_000,
                AVNumberOfChannelsKey: 1,
                AVLinearPCMBitDepthKey: 16,
                AVLinearPCMIsFloatKey: false,
                AVLinearPCMIsBigEndianKey: false
            ])
            recorder.isMeteringEnabled = true
            recorder.prepareToRecord()
            guard recorder.record() else { throw WireError.rejected("The microphone could not start.") }
            self.recorder = recorder
            audio = url
            recording = true
        } catch {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            self.error = error.localizedDescription
        }
    }

    func cancelRecording() {
        recorder?.stop()
        recorder = nil
        recording = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        if let clip = audio {
            try? FileManager.default.removeItem(at: clip)
        }
        discardAudio()
    }

    func sendRecordingNow() async {
        if recording {
            lastRecordedDuration = recorder?.currentTime ?? 0
            recorder?.stop()
            recording = false
            recorder = nil
            let clipToCaption = audio
            Task.detached(priority: .utility) {
                try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            }
            if let clipToCaption { caption.begin(clipToCaption) }
        }
        await send()
    }

    func discardAudio() {
        library.stop()
        draftChanged()
        audio = nil
    }
}
