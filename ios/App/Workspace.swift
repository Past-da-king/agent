import UniformTypeIdentifiers
import SwiftUI
import AgentProtocol
import QuickLook

enum Area: String, CaseIterable, Identifiable {
    case home="Home", chats="Chats", task="Tasks", connections="Connections", more="More"
    case project="Projects", goal="Goals", helpers="Helpers", approvals="Approvals", recordings="Recordings", files="Files", memory="Memory", people="People", devices="Devices", settings="Settings", profiles="Profiles", accounts="Accounts", learned="Learned apps", trigger="Routines", workers="Workers", wakes="Wake-ups", live="Live", miniapp="Mini-apps", vault="Vault", browser="Browser", search="Search", connect="Add an app", profile="My profile", voice="Voice", notifications="Notifications", automation="Shortcuts", models="Models", history="Chat history"
    var id:String { rawValue }
    var key:String {
        switch self {
        case .people:return "memory"
        case .models,.profile:return "settings"
        default:return String(describing:self)
        }
    }
    var keys:[String] {
        switch self {
        case .home:return ["settings","task","helpers"]
        case .chats,.helpers:return ["project","helpers"]
        case .task:return ["task","goal"]
        case .connections:return ["profiles","accounts","learned","devices"]
        case .search:return ["task","project","memory","goal","trigger","profiles"]
        case .accounts:return ["accounts","profiles"]
        case .goal,.project,.memory,.people,.devices,.profiles,.learned,.trigger,.miniapp,.profile,.models,.browser:return [key]
        default:return []
        }
    }
    var icon:String {
        switch self {
        case .home:"house"
        case .chats:"bubble.left.and.bubble.right"
        case .task:"checkmark.circle"
        case .connections:"link"
        case .more:"ellipsis.circle"
        case .project:"folder"
        case .goal:"target"
        case .helpers:"person.2"
        case .approvals:"checkmark.shield"
        case .recordings:"waveform"
        case .files:"doc"
        case .memory:"brain"
        case .people:"person.2.crop.square.stack"
        case .devices:"laptopcomputer.and.iphone"
        case .settings:"gearshape"
        case .profiles:"person.2.circle"
        case .accounts:"at"
        case .learned:"graduationcap"
        case .trigger:"repeat"
        case .workers:"gearshape.2"
        case .wakes:"alarm"
        case .live:"phone"
        case .miniapp:"square.grid.2x2"
        case .vault:"key"
        case .browser:"globe"
        case .search:"magnifyingglass"
        case .connect:"plus.circle"
        case .profile:"person.crop.circle"
        case .voice:"mic"
        case .notifications:"bell"
        case .automation:"command"
        case .models:"cpu"
        case .history:"clock"
        }
    }
}

struct Workspace: View {
    @ObservedObject var model:ChatModel
    let link:Link
    let palette:Palette
    @StateObject private var data = WorkspaceData()
    @State private var tab = Area.home
    @State private var chat = false
    @State private var pairIncoming = false
    @AppStorage("appearance") var appearance = "System"
    private var preview:Area? {
        #if DEBUG
        if model.fixture, let option = ProcessInfo.processInfo.arguments.first(where:{$0.hasPrefix("--area-")}) {
            return Area.allCases.first { String(describing:$0) == String(option.dropFirst(7)) }
        }
        #endif
        return nil
    }
    var body: some View {
        Group {
            if model.fixture && preview == nil && !ProcessInfo.processInfo.arguments.contains("--workspace") {
                NavigationStack { ChatView(model:model,link:link,palette:palette).background(palette.canvas) }
            } else {
                TabView(selection:$tab) {
                    ForEach([Area.home,.chats,.task,.connections,.more]) { section in
                        NavigationStack {
                            Hub(area: section == .home ? (preview ?? section) : section,chat:$chat)
                                .navigationDestination(for:Area.self) { target in Hub(area:target,chat:$chat) }
                        }.tabItem { Label(section.rawValue,systemImage:section.icon) }.tag(section)
                    }
                }
                .fullScreenCover(isPresented:$chat) {
                    NavigationStack {
                        ChatView(model:model,link:link,palette:palette).background(palette.canvas)
                            .toolbar {
                                ToolbarItem(placement:.topBarLeading) {
                                    Button("Close",systemImage:"chevron.down") { chat=false }.disabled(model.recording)
                                }
                            }
                    }
                }
                .sheet(isPresented:$pairIncoming) {
                    NavigationStack {
                        PairView(model:model,palette:palette,switching:true)
                            .background(palette.canvas)
                            .toolbar { Button("Cancel") { pairIncoming=false } }
                    }
                }
                .onChange(of:model.pendingPairLink) { _,incoming in if incoming != nil { pairIncoming=true } }
                .onChange(of:model.vaultRef){_,ref in if ref != nil { chat=true }}
                .onChange(of:model.openComposer,initial:true) { _,open in if open { chat=true; model.openComposer=false } }
            }
        }.environmentObject(data)
            .onReceive(model.$helperSnapshot) { data.receiveHelpers($0) }
            .preferredColorScheme(appearance == "System" ? nil : (appearance=="Dark" ? .dark : .light))
    }
}

struct Hub: View {
    let area:Area
    @Binding var chat:Bool
    @EnvironmentObject var model:ChatModel
    @EnvironmentObject var data:WorkspaceData
    @EnvironmentObject var call:LiveCall
    @Environment(\.colorScheme) var scheme
    @State var query=""
    @State var edit:Area?
    @State var pair=false
    @State var newChat=false
    @State var selected:URL?
    @State var importing=false
    @State var showDone=false
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    var palette:Palette { Palette(dark:scheme == .dark, colors: Accent.named(accent)) }
    var pending:[ChatRow] { model.rows.filter { $0.isPendingApproval || $0.isPendingQuestion } }
    var active:[Entry] { model.online ? data["helpers"].filter { HelperInfo($0.raw,projects:[]).running } : [] }
    var today:[Entry] { data["task"].filter { $0["status"] != "done" && ($0.due.map { Calendar.current.isDateInToday($0) } ?? false) } }
    var body:some View {
        content
            .navigationTitle(area.rawValue)
            .background(palette.canvas)
            .task(id:"\(area.id)-\(model.online)-\(model.revision)") {
                if model.revision > 0 { try? await Task.sleep(for:.milliseconds(250)) }
                await data.load(area.keys,model)
            }
            .sheet(item:$edit) { target in EntryEditor(area:target,entry:nil) }
            .onAppear {
                if area == .home && model.link?.name == "DESKTOP-MSHPVRG" && model.answerOrder.count == 1 &&
                    !UserDefaults.standard.bool(forKey:"offeredServer") {
                    UserDefaults.standard.set(true,forKey:"offeredServer")
                    pair = true
                }
            }
            .sheet(isPresented:$pair) {
                NavigationStack {
                    PairView(model:model,palette:palette,switching:true)
                        .toolbar { Button("Cancel") { pair=false } }
                }
            }
            .sheet(isPresented:$newChat) {
                NavigationStack {
                    VStack(alignment:.leading,spacing:18) {
                        Text("Start a new chat?").font(.title2.bold())
                        Text("Your current conversation will be saved to memory.")
                        Button("Start new chat") {
                            Task {
                                do {
                                    _ = try await model.request("memory.newChat",[["chat":"main","from":"main"]])
                                    await model.resume()
                                    newChat=false; chat=true
                                } catch { newChat=false; data.issue=error.localizedDescription }
                            }
                        }.buttonStyle(FilledButton(palette:palette)).disabled(!model.online || model.busy || model.thinking)
                    }.padding().toolbar { Button("Cancel"){newChat=false} }
                }.presentationDetents([.medium])
            }
            .quickLookPreview($selected)
            .fileImporter(isPresented:$importing,allowedContentTypes:[.data]) { result in
                do { model.attach(try result.get()); chat=true } catch { data.issue=error.localizedDescription }
            }
    }
    @ViewBuilder var content:some View {
        switch area {
        case .settings: AgentSettings(model:model)
        case .vault: VaultPicker(model:model).onChange(of:model.vaultRef){_,ref in if ref != nil { chat=true }}
        case .connect: ConnectApp()
        case .recordings: Recordings(audio:model.library)
        case .history: HistorySearch()
        default:
            if [.search,.task,.memory,.people,.project,.chats,.accounts,.helpers,.files,.profiles,.learned,.miniapp].contains(area) {
                base.searchable(text:$query,prompt:"Search \(area.rawValue.lowercased())")
            } else { base }
        }
    }
    var base:some View {
        List {
            if model.connection == .connecting { ProgressView("Connecting…") }
            else if !model.online {
                Button { Task {await model.resume()} } label: { Label(model.error ?? "Offline · Reconnect",systemImage:"wifi.exclamationmark") }
            }
            if let issue=data.issue {
                Button {data.issue=nil} label:{Label(issue,systemImage:"xmark.circle")}.foregroundStyle(palette.danger)
            }
            if !data.loading.isDisjoint(with:area.keys) { ProgressView("Updating…") }
            ForEach(area.keys,id:\.self) { key in
                if let failure=data.failures[key],model.online {
                    Button { Task {await data.fetch(key,model)} } label: { Label("\(key.capitalized) · \(failure) Retry",systemImage:"arrow.clockwise") }
                }
            }
            sections
        }.scrollContentBackground(.hidden).background(palette.canvas)
        .refreshable { await model.resume(); await data.load(area.keys,model) }
        .toolbar {
            if area == .home {
                ToolbarItem(placement:.topBarTrailing) { NavigationLink(value:Area.search){Label("Search",systemImage:"magnifyingglass")} }
                ToolbarItem(placement:.topBarLeading) { Button { pair=true } label: { Label(model.nodeStatus,systemImage:model.online ? "checkmark.circle.fill" : model.connection == .connecting ? "arrow.triangle.2.circlepath" : "wifi.slash").labelStyle(.titleAndIcon).font(.subheadline) }.accessibilityLabel(model.nodeStatus).disabled(model.busy || model.recording || call.active) }
            }
            if [.task,.goal,.project,.memory,.people,.trigger].contains(area) {
                ToolbarItem(placement:.topBarTrailing){Button("Add",systemImage:"plus"){edit=area}}
            }
        }
    }
}

extension Hub {
    @ViewBuilder var sections:some View {
        switch area {
        case .home: dashboard
        case .more:
            Section("Activity") { links([.approvals,.helpers,.project,.trigger,.workers,.wakes]) }
            Section("Library") { links([.files,.recordings,.memory,.people,.miniapp,.vault]) }
            Section("Assistant") { links([.live,.voice,.devices,.browser,.profile,.settings]) }
        case .connections:
            Section("Profiles") { entries(.profiles); route(.profiles) }
            Section("Connected accounts") { route(.connect); entries(.accounts); route(.accounts) }
            Section { links([.learned,.devices,.browser,.miniapp,.vault]) }
        case .chats:
            Section {
                Button {chat=true} label:{Label(model.agentName,systemImage:"bubble.left.fill")}
                Button("New chat",systemImage:"square.and.pencil"){newChat=true}
                links([.history,.helpers,.approvals])
            }
            Section("Projects"){ entries(.project); Button("New project",systemImage:"plus"){edit = .project} }
        case .task:
            Section { route(.goal); Toggle("Show completed",isOn:$showDone) }
            Section("My tasks"){ entries(.task,filtered(.task).filter{$0["owner"] != "agent"}) }
            Section("Agent tasks"){ entries(.task,filtered(.task).filter{$0["owner"] == "agent"}) }
        case .helpers:
            if model.online {
                let groups = HelperGroup.groups(filtered(.helpers).map(\.raw), projects:data["project"].map(\.raw))
                if groups.isEmpty && data.pages["helpers"] != nil { empty("No helpers", .helpers) }
                ForEach(groups) { group in
                    HelperSection(group:group, chat:$chat, pin:model.link?.fingerprint ?? "")
                }
            }
        case .approvals:
            if pending.isEmpty { empty("All caught up",.approvals) }
            ForEach(pending) { row in RequestCard(model:model, row:row) }
            Section("Decisions") {
                ForEach(model.rows.filter { ($0.kind == "approval" || $0.kind == "question") && !$0.isPendingApproval && !$0.isPendingQuestion }) { row in
                    RequestCard(model:model, row:row)
                }
            }
        case .search:
            route(.history)
            ForEach([Area.task,.project,.memory,.goal,.trigger,.profiles]) { section in
                if !filtered(section).isEmpty { Section(section.rawValue){ entries(section,Array(filtered(section).prefix(10))) } }
            }
        case .files:
            Button("Attach from Files",systemImage:"plus"){importing=true}
            Section("Received") {
                if model.received.isEmpty { empty("No files received",.files) }
                ForEach(model.received.filter{matches($0.lastPathComponent)},id:\.self) { url in
                    HStack { Button(url.lastPathComponent,systemImage:"doc"){selected=url};Spacer();ShareLink(item:url).labelStyle(.iconOnly) }.buttonStyle(.borderless)
                }
            }
        case .live:
            VStack(spacing:18) {
                Mark(size:112)
                Text(model.agentName).font(.largeTitle.bold())
                Text(call.status.isEmpty ? "Speak with your assistant" : call.status).foregroundStyle(.secondary)
                Button(call.active ? "End call" : "Start call",systemImage:call.active ? "phone.down.fill":"phone.fill"){
                    Task { if call.active {await call.end()} else {await call.begin(model)} }
                }.buttonStyle(.borderedProminent).controlSize(.large).buttonBorderShape(.capsule).disabled(!model.online || model.recording)
            }.frame(maxWidth:.infinity).padding(.vertical,40).listRowBackground(Color.clear)
            route(.recordings)
        case .wakes:
            if model.wakes.isEmpty { empty("No upcoming alarms",.wakes) }
            ForEach(model.wakes){ wake in
                VStack(alignment:.leading,spacing:6){
                    Text(wake.title).font(.headline)
                    Text(wake.at.formatted()).foregroundStyle(.secondary)
                    Text(wake.action)
                    if wake.at <= Date() {
                        HStack {
                            Button("Snooze"){Task{await model.respond(wake,snooze:true)}}
                            Button("I'm on it"){Task{await model.respond(wake,snooze:false)}}
                        }.buttonStyle(.bordered)
                    }
                }
            }
            route(.notifications)
        case .devices:
            Button("Switch to server",systemImage:"qrcode.viewfinder"){pair=true}.disabled(model.busy || model.recording || call.active)
            entries(.devices)
        case .workers:
            Section("On the connected node") {
                Text("The phone connection supports worker requests through chat. Review the request before sending.")
                draftButton("List workers","List my background workers, their state and latest errors.")
                draftButton("Recent events","Show recent worker events and failures.")
            }
        case .automation:
            Text("In Shortcuts, choose Ask Agent to prepare a message. Assign that shortcut to your Action button or run it with Siri.")
            SwiftUI.Link("Open Shortcuts",destination:URL(string:"shortcuts://")!)
            route(.trigger)
        case .notifications:
            Button("Allow notifications"){ Task { do {try await Alerts.enable();await model.registerPush()} catch {data.issue=error.localizedDescription} } }
            SwiftUI.Link("iPhone settings",destination:URL(string:UIApplication.openSettingsURLString)!)
            route(.wakes)
        case .voice:
            Button("Record voice note",systemImage:"mic"){chat=true;Task{if !model.recording { await model.toggleRecording() }}}
            links([.live,.recordings,.automation])
        case .profile:
            entries(.profile);links([.profiles,.connections,.devices,.settings])
        case .models:
            entries(.models);Text("Your connected node manages model routing, subscriptions and API keys.").font(.footnote)
        case .browser:
            entries(.browser);route(.learned)
        default:
            if area == .accounts {route(.connect)}
            entries(area)
        }
    }

    var dashboard:some View {
        Group {
            VStack(alignment:.leading,spacing:18){
                HStack {
                    VStack(alignment:.leading,spacing:5){
                        Text(model.fixture ? "Tuesday, December 15" : Date.now.formatted(.dateTime.weekday(.wide).month(.wide).day())).font(.subheadline).foregroundStyle(.secondary)
                        Text(greeting).font(.title.bold())
                    }
                    Spacer()
                    NavigationLink(value:Area.profile){Mark(size:56)}.buttonStyle(.plain)
                }
                HStack {
                    Button {chat=true} label:{Label("Ask \(model.agentName)",systemImage:"bubble.left.fill").frame(maxWidth:.infinity)}.buttonStyle(FilledButton(palette:palette))
                    Button("Voice note",systemImage:"mic.fill"){chat=true;Task{if !model.recording {await model.toggleRecording()}}}
                        .labelStyle(.iconOnly).buttonStyle(.bordered).buttonBorderShape(.circle).controlSize(.large)
                    NavigationLink(value:Area.live){Label("Call",systemImage:"phone.fill")}.labelStyle(.iconOnly).buttonStyle(.bordered).buttonBorderShape(.circle).controlSize(.large)
                }
            }.listRowBackground(Color.clear).listRowInsets(EdgeInsets(top:2,leading:0,bottom:6,trailing:0))
            Section {
                route(.approvals).badge(pending.count)
                route(.helpers).badge(active.count)
                ForEach(active.prefix(2)) { item in entryLink(item,.helpers) }
            }
            Section("Today") {
                if today.isEmpty && data.pages["task"] != nil { Text("No tasks due today").foregroundStyle(.secondary) }
                ForEach(today.prefix(5)){item in entryLink(item,.task)}
                Button("Add a task",systemImage:"plus"){edit = .task}
            }
            Section("Quick access") {links([.project,.memory,.files,.trigger,.settings])}
        }
    }
    var greeting:String {
        let hour = model.fixture ? 9 : Calendar.current.component(.hour,from:Date())
        let prefix=hour<12 ? "Good morning" : hour<18 ? "Good afternoon":"Good evening"
        return data.user.isEmpty ? prefix : "\(prefix), \(data.user.split(separator:" ").first.map(String.init) ?? data.user)"
    }
    func matches(_ text:String)->Bool { query.isEmpty || text.localizedCaseInsensitiveContains(query) }
    func filtered(_ target:Area)->[Entry] {
        data[target.key].filter { item in
            if target == .people && item["kind"] != "person" {return false}
            if target == .task && !showDone && area != .search && item["status"]=="done" {return false}
            let owner = (item.raw["owner"] as? Fields)?["name"] as? String ?? ""
            return matches([item.title,item.subtitle,item["body"],owner].joined(separator:" "))
        }
    }
    func draftButton(_ title:String,_ text:String)->some View {
        Button(title) {model.draft += (model.draft.isEmpty ? "" : "\n")+text;chat=true}
    }
    func links(_ areas:[Area])->some View { ForEach(areas){ target in route(target) } }
    func route(_ target:Area)->some View {NavigationLink(value:target){Label(target.rawValue,systemImage:target.icon)}}
    func empty(_ title:String,_ target:Area)->some View {
        ContentUnavailableView(title,systemImage:target.icon).listRowBackground(Color.clear)
    }
    @ViewBuilder func entries(_ target:Area,_ items:[Entry]?=nil)->some View {
        let values = items ?? filtered(target)
        if values.isEmpty && data.pages[target.key] != nil && data.failures[target.key] == nil {
            Text(query.isEmpty ? "No \(target.rawValue.lowercased()) yet":"No matches").foregroundStyle(.secondary)
        }
        ForEach(values){ item in entryLink(item,target) }
    }
    func entryLink(_ item:Entry,_ target:Area)->some View {
        NavigationLink { EntryDetail(area:target,item:item,chat:$chat) } label: {
            HStack(spacing:14) {
                if target == .project {
                    ProjectTile(project:item.raw)
                } else if target == .helpers, let owner = item.raw["owner"] as? Fields, owner["kind"] as? String == "project" {
                    ProjectTile(project: owner)
                } else if target == .profiles {
                    Text(String(item.title.prefix(1))).font(.headline).foregroundStyle(item.tint).frame(width:38,height:38).background(item.tint.opacity(0.14),in:Circle())
                } else {
                    Image(systemName:item["status"]=="done" ? "checkmark.circle.fill":target.icon).foregroundStyle(palette.accent).frame(width:24)
                }
                VStack(alignment:.leading,spacing:4) {
                    Text(item.title).font(.body.weight(.medium))
                    if !item.subtitle.isEmpty { Text(item.subtitle).lineLimit(2).font(.subheadline).foregroundStyle(.secondary) }
                    if let due=item.due {Text(due.formatted(date:.abbreviated,time:.omitted)).font(.caption).foregroundStyle(.secondary)}
                }.padding(.vertical,4)
            }
        }
    }
}

