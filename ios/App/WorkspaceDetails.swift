import SwiftUI
import AgentProtocol

struct EntryDetail: View {
    let area:Area
    let item:Entry
    @Binding var chat:Bool
    @EnvironmentObject var data:WorkspaceData
    @EnvironmentObject var model:ChatModel
    @State private var edit=false
    @State private var problem:String?
    @State private var processing=false
    var current:Entry { data[area.key].first{$0.id==item.id} ?? item }
    var body:some View {
        List {
            if let problem {Text(problem).foregroundStyle(.red)}
            Section {
                if area == .project {
                    HStack { ProjectTile(project:current.raw,size:48); Text(current.title).font(.title2.bold()) }
                } else if area == .accounts {
                    HStack(spacing: 12) {
                        BrandIcon(appName: current["appName"].isEmpty ? current.title : current["appName"],
                                  slug: current["slug"].isEmpty ? current["app"] : current["slug"],
                                  logoURL: data.logoURL(for: current), size: 44)
                        Text(current.title).font(.title2.bold())
                    }
                } else { Label(current.title,systemImage:area.icon).font(.title2.bold()).foregroundStyle(current.tint) }
                ForEach(["description","appName","platform","status","state","line","kind","topics","body","why","blocker","spec","prompt","lastResult","brief","result","about","summary"],id:\.self){ key in
                    if !current[key].isEmpty {
                        VStack(alignment:.leading,spacing:4){
                            Text(key=="lastResult" ? "Last result" : key.capitalized).font(.caption).foregroundStyle(.secondary)
                            Text(current[key]).textSelection(.enabled)
                        }
                    }
                }
                if let due=current.due {LabeledContent("Due",value:due.formatted())}
            }
            if area == .project {
                Section("Conversations") {
                    ForEach(Array(current.chats.reversed()),id:\.self){ id in
                        NavigationLink { ProjectThread(id:id,name:current.title) } label: {
                            Label(id==current.chats.last ? "Current chat" : "Earlier chat · \(id.suffix(4))",systemImage:"bubble.left")
                        }
                    }
                    if current.chats.isEmpty { Text("No chats yet") }
                    Button("Add conversation",systemImage:"square.and.pencil") {
                        perform {
                            let next="pc"+String(UUID().uuidString.replacingOccurrences(of:"-",with:"").lowercased().prefix(16))
                            guard let fresh=try await model.request("data.get",["project",current.id]) as? Fields else {throw WireError.invalidResponse}
                            try await data.write("project",["id":current.id,"chats":Entry(raw:fresh).chats+[next]],model)
                        }
                    }
                }
            }
            if area == .helpers {
                let info = HelperInfo(current.raw,projects:data["project"].map(\.raw))
                if info.home == "main" {
                    Button("Open main chat") { chat = true }
                } else {
                    NavigationLink("Open project chat") { ProjectThread(id:info.home,name:current.title) }
                }
                if info.running && data["helpers"].contains(where: { $0.id == current.id }) {
                    Button("Stop",systemImage:"stop.circle",role:.destructive) {
                        perform { try await data.stop(info,model) }
                    }.disabled(!model.online)
                }
                if let steps = current.raw["steps"] as? [Fields], !steps.isEmpty {
                    Section("Recent steps") {
                        ForEach(steps.indices,id:\.self) { i in Text(steps[i]["text"] as? String ?? "") }
                    }
                }
            }
            if area == .memory || area == .people {
                NavigationLink("Version history"){PageHistory(id:current.id)}
                Button(current.raw["pinned"] as? Bool == true ? "Unpin":"Pin") {
                    perform {try await data.write("memory",["id":current.id,"pinned":current.raw["pinned"] as? Bool != true],model)}
                }
            }
            if area == .goal {
                Button(current["status"]=="achieved" ? "Reopen":"Mark achieved") {
                    perform {try await data.write("goal",["id":current.id,"status":current["status"]=="achieved" ? "open":"achieved"],model)}
                }
            }
            if area == .task {
                Button(current["status"]=="done" ? "Reopen":"Mark complete") {
                    perform {try await data.write("task",["id":current.id,"status":current["status"]=="done" ? "todo":"done"],model)}
                }
            }
            if area == .trigger {
                let on=current.raw["enabled"] as? Bool ?? false
                Button(on ? "Pause":"Resume"){perform{try await data.write("trigger",["id":current.id,"enabled":!on],model)}}
                Button("Run now"){perform{_ = try await model.request("routines.runNow",[current.id]);await data.fetch("trigger",model)}}
            }
            if [.task,.goal,.memory,.people,.trigger,.project].contains(area) {
                Button("Edit",systemImage:"pencil"){edit=true}
            }
            if area == .profiles {
                Section("Accounts"){
                    let ids = (current.raw["accounts"] as? [Fields] ?? []).compactMap{$0["id"] as? String}
                    let accounts=data["accounts"].filter{ids.contains($0.id) || $0["profile"]==current.id || $0["profileId"]==current.id}
                    if accounts.isEmpty {Text("No linked account details supplied")}
                    ForEach(accounts){account in
                        HStack(spacing: 10) {
                            BrandIcon(appName: account["appName"].isEmpty ? account.title : account["appName"],
                                      slug: account["slug"].isEmpty ? account["app"] : account["slug"],
                                      logoURL: data.logoURL(for: account), size: 30)
                            Text(account.title)
                        }
                    }
                    NavigationLink("Add an app"){ConnectApp(profile:current.id)}
                }
            }
            if area == .browser {
                Section("Google sign-ins") {
                    let names=current.raw["google"] as? [String] ?? []
                    if names.isEmpty {Text("No sign-ins reported")}
                    ForEach(names,id:\.self){name in Text(name)}
                }
                Section("Used by") {
                    ForEach(current.raw["usedBy"] as? [String] ?? [],id:\.self){name in Text(name)}
                }
            }
            if area == .accounts {
                if let rules=current.raw["rules"] as? Fields {
                    Section("Access") {
                        ForEach(rules.keys.sorted(),id:\.self){key in
                            if let value=rules[key] as? String {LabeledContent(key.capitalized,value:value)}
                        }
                    }
                }
                NavigationLink("Connect another account"){ConnectApp()}
            }
            if area == .learned {
                ForEach((current.raw["tools"] as? [Fields] ?? []).map(Entry.init)){tool in Text(tool.title)}
            }
            if [.miniapp,.learned,.memory,.people,.goal,.accounts].contains(area) {
                Button("Ask \(model.agentName)",systemImage:"bubble.left") {
                    model.draft += (model.draft.isEmpty ? "" : "\n") + (area == .miniapp ? "Open the mini-app " : "Tell me about ") + current.title
                    chat=true
                }
            }
        }.disabled(processing).navigationTitle(area.rawValue).navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented:$edit){EntryEditor(area:area,entry:current)}
        .task {if area == .profiles {await data.fetch("accounts",model)}; if area == .task {await data.fetch("goal",model)}}
    }
    func perform(_ action:@escaping @MainActor () async throws -> Void){
        processing=true;problem=nil
        Task { defer {processing=false}; do {try await action()}catch{problem=error.localizedDescription} }
    }
}

struct EntryEditor: View {
    let area:Area
    let entry:Entry?
    @EnvironmentObject var model:ChatModel
    @EnvironmentObject var data:WorkspaceData
    @Environment(\.dismiss) var dismiss
    @State private var name=""
    @State private var details=""
    @State private var spec="08:00"
    @State private var kind="daily"
    @State private var goal=""
    @State private var owner="user"
    @State private var deadline=Date()
    @State private var hasDue=false
    @State private var saving=false
    @State private var issue:String?
    @State private var enabled=false
    var detailKey:String { [Area.task:"notes",.project:"description",.goal:"why",.trigger:"prompt"][area] ?? "body" }
    var body:some View {
        NavigationStack {
            Form {
                if let issue {Text(issue).foregroundStyle(.red)}
                TextField("Title",text:$name)
                TextField(detailKey.capitalized,text:$details,axis:.vertical).lineLimit(4...12)
                if area == .task {
                    Picker("Owner",selection:$owner){Text("Me").tag("user");Text(model.agentName).tag("agent")}
                    Picker("Goal",selection:$goal){Text("None").tag("");ForEach(data["goal"]){g in Text(g.title).tag(g.id)}}
                    Toggle("Due date",isOn:$hasDue)
                    if hasDue {DatePicker("Due",selection:$deadline)}
                }
                if area == .trigger {
                    Picker("Schedule",selection:$kind){ForEach(["daily","at","interval","event"],id:\.self){Text($0.capitalized).tag($0)}}
                    TextField("Schedule",text:$spec)
                    Text(["daily":"24-hour time, e.g. 08:00","at":"ISO date and time","interval":"Minutes between runs, at least 15","event":"JSON event filter"][kind] ?? "").font(.caption)
                    Toggle("Enabled",isOn:$enabled)
                }
            }.navigationTitle(entry == nil ? "Create":"Edit").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.cancellationAction){Button("Cancel"){dismiss()}}
                ToolbarItem(placement:.confirmationAction){Button("Save"){save()}.disabled(saving || name.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty || !model.online)}
            }
        }.onAppear {
            guard let entry else{return}
            name=entry.title;details=entry[detailKey]
            goal=entry["goalId"];owner=entry["owner"].isEmpty ? "user":entry["owner"]
            if let date=entry.due {hasDue=true;deadline=date}
            enabled=entry.raw["enabled"] as? Bool ?? false
            kind=entry["kind"];spec=entry["spec"]
        }
    }
    func save(){
        var patch:Fields=[([Area.project,.trigger].contains(area) ? "name":"title"):name,detailKey:details]
        if let entry {patch["id"]=entry.id}
        if area == .task {
            patch["owner"]=owner
            patch["goalId"]=goal.isEmpty ? NSNull() as Any : goal as Any
            patch["dueAt"]=hasDue ? Int64(deadline.timeIntervalSince1970*1000) as Any : NSNull() as Any
        }
        if area == .project && entry == nil {patch["chats"]=["pc"+String(UUID().uuidString.replacingOccurrences(of:"-",with:"").lowercased().prefix(16))]}
        if area == .people {patch["kind"]="person"}
        if area == .trigger {
            guard !details.isEmpty,!spec.isEmpty else {issue="Enter a prompt and schedule.";return}
            patch["kind"]=kind;patch["spec"]=spec;patch["enabled"]=enabled
        }
        saving=true
        Task {
            defer {saving=false}
            do {try await data.write(area.key,patch,model);dismiss()}catch{issue=error.localizedDescription}
        }
    }
}


struct ProjectThread:View {
    let id:String
    let name:String
    @EnvironmentObject var model:ChatModel
    @Environment(\.colorScheme) var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @State var rows:[ChatRow]=[]
    @State var pending:[OutgoingMessage]=[]
    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }
    @State var draft=""
    @State var errorText:String?
    @State private var sending: SendSource?
    private var working: Bool { model.liveHelpers.contains { $0["projectChat"] as? String == id && HelperInfo($0, projects: model.liveProjects).running } }
    var body:some View {
        let chipRow = SendToChat.chipRow(rows, working: working)
        ScrollViewReader { reader in
            List {
                if let errorText {Text(errorText).foregroundStyle(.red)}
                if rows.isEmpty && pending.isEmpty && errorText == nil {ContentUnavailableView("Start the conversation",systemImage:"bubble.left")}
                ForEach(rows){row in
                    VStack(alignment:.leading,spacing:6){
                        Text(row.kind=="user" || Give.reply(row) != nil ? "You" : Give.answer(row)?.name ?? model.agentName).font(.caption.bold()).foregroundStyle(.secondary)
                        ForEach(row.attachments) { item in AttachmentBubble(item:item, sent:row.kind == "user") }
                        if Give.answer(row) != nil {
                            HelperAnswerRow(model:model, row:row, palette:palette)
                        } else if Give.reply(row) != nil {
                            ToHelperRow(model:model, row:row, palette:palette)
                        } else if row.kind == "media" {
                            MediaCard(model:model, row:row)
                        } else if row.kind == "approval" || row.kind == "question" {
                            RequestCard(model:model, row:row)
                        } else if row.voiceSource != nil || row.kind == "voice_note" {
                            VoiceBubble(model:model, audio:model.library, row:row, palette:palette)
                        } else {
                            MessageContent(message:row.text,palette:palette){draft=$0}
                        }
                        if row.kind == "user" {
                            SendToFooter(model: model, source: SendSource(kind: .row(row), chat: id), palette: palette, newest: row.id == chipRow) { sending = $0 }
                        }
                    }
                    .contextMenu {
                        if !row.text.isEmpty {
                            Button("Copy", systemImage: "doc.on.doc") { UIPasteboard.general.string = row.text }
                            ShareLink(item: row.text)
                        }
                        if row.kind == "user" {
                            SendToMenuItems(model: model, source: SendSource(kind: .row(row), chat: id)) { sending = $0 }
                        }
                    }
                    .id(row.id)
                }
                // Sent here from another chat and still on this phone.
                ForEach(model.waiting(in: id)) { item in
                    OutgoingBubbleView(
                        item: item,
                        palette: palette,
                        onRetry: { model.retryOutgoing(item.id) },
                        onDelete: { model.dismissOutgoing(item.id) }
                    )
                    .listRowSeparator(.hidden)
                    .id(item.id)
                }
                ForEach(pending) { item in
                    OutgoingBubbleView(
                        item: item,
                        palette: palette,
                        onRetry: { retry(item.id) },
                        onDelete: { pending.removeAll { $0.id == item.id } }
                    )
                    .listRowSeparator(.hidden)
                    .id(item.id)
                }
            }
            .onChange(of:rows.last?.id){_,id in if let id {reader.scrollTo(id,anchor:.bottom)}}
            .onChange(of:pending.count){_,_ in if let last = pending.last {reader.scrollTo(last.id,anchor:.bottom)}}
        }.navigationTitle(name).navigationBarTitleDisplayMode(.inline)
        .sheet(item: $sending) { SendSheet(model: model, source: $0, palette: palette) { sending = $0 } }
        .safeAreaInset(edge:.bottom){
            HStack {
                TextField("Message project",text:$draft,axis:.vertical).lineLimit(1...5)
                Button("Send",systemImage:"arrow.up.circle.fill"){ send() }
                    .labelStyle(.iconOnly).font(.title).disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }.padding().background(.regularMaterial)
        }
        .task(id:model.threadRevision){await load()}
        .refreshable {await load()}
    }
    func load() async {
        do {
            let args:Fields=["chat":id,"limit":100,"newestFirst":true,"kinds":["user","agent","notice","media","voice_note","approval","question"]]
            let value=try await model.request("data.where",["chat_item",args])
            let bytes=try JSONSerialization.data(withJSONObject:value)
            rows=try JSONDecoder().decode([ChatRow].self,from:bytes).sorted{$0.createdAt<$1.createdAt}
            pending.removeAll { item in rows.contains { item.matchesServerRow($0) } }
            errorText=nil
        } catch {errorText=error.localizedDescription}
    }
    func send() {
        let message = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !message.isEmpty else { return }
        draft = ""
        let item = OutgoingMessage(chat: id, text: message, state: .sending(progress: 0.25))
        pending.append(item)
        deliver(item.id)
    }
    func retry(_ outID: String) {
        guard let idx = pending.firstIndex(where: { $0.id == outID }) else { return }
        pending[idx].state = .sending(progress: 0.25)
        deliver(outID)
    }
    func deliver(_ outID: String) {
        Task {
            guard let item = pending.first(where: { $0.id == outID }) else { return }
            do {
                let body:Fields=["chat":id,"text":item.text,"sendId":item.id,"sentAt":item.createdAt,"fresh":false,"attachments":[String]()]
                guard let reply=try await model.request("chat.sendOnce",[body]) as? Fields,reply["accepted"] as? Bool == true else{throw WireError.invalidResponse}
                if let idx = pending.firstIndex(where: { $0.id == outID }) {
                    pending[idx].confirmed = true
                    pending[idx].state = .sending(progress: 1.0)
                }
                await load()
            } catch {
                if let idx = pending.firstIndex(where: { $0.id == outID }) {
                    pending[idx].state = .failed(error.localizedDescription)
                }
            }
        }
    }
}

struct HistorySearch:View {
    @EnvironmentObject var model:ChatModel
    @State var query=""
    @State var results:[String]=[]
    @State var status="Search saved conversations"
    var body:some View {
        List {
            if results.isEmpty {Text(status).foregroundStyle(.secondary)}
            ForEach(results.indices,id:\.self){i in Text(results[i]).textSelection(.enabled)}
        }.searchable(text:$query).onSubmit(of:.search){
            Task{
                do {
                    status="Searching…"
                    guard let records=try await model.request("memory.searchChats",[query,20]) as? [Fields] else{throw WireError.invalidResponse}
                    results=records.flatMap{$0["snippets"] as? [String] ?? []}
                    status="No matches"
                } catch {results=[];status=error.localizedDescription}
            }
        }
    }
}

struct ConnectApp:View {
    @EnvironmentObject var data:WorkspaceData
    @EnvironmentObject var model:ChatModel
    @Environment(\.openURL) var openURL
    @Environment(\.scenePhase) var phase
    @State var profile="general"
    @State var query=""
    @State var apps:[Entry]=[]
    @State var issue:String?
    @State var loading=false
    @State var starting=false
    var body:some View {
        List {
            Picker("Profile",selection:$profile){Text("General").tag("general");ForEach(data["profiles"].filter{$0.id != "general"}){p in Text(p.title).tag(p.id)}}
            if let issue {Text(issue).foregroundStyle(.red)}
            if loading || starting {ProgressView()}
            if apps.isEmpty && !loading && issue==nil { Text("No matching apps") }
            ForEach(apps){app in
                Button {Task{await connect(app)}} label:{
                    HStack(spacing: 12) {
                        BrandIcon(appName: app.title, slug: app["slug"], logoURL: URL(string: app["logo"]), size: 32)
                        Text(app.title)
                        Spacer()
                        Text("Sign in").foregroundStyle(Color.accentColor)
                    }
                }.disabled(starting)
            }
        }.navigationTitle("Add an app").searchable(text:$query)
        .task {await data.fetch("profiles",model)}
        .onChange(of:phase){_,phase in if phase == .active {Task{await data.fetch("accounts",model)}}}
        .task(id:query){
            #if DEBUG
            if model.fixture {
                apps=["Calendar","Drive","Gmail","Slack"].filter{query.isEmpty || $0.localizedCaseInsensitiveContains(query)}.map{Entry(raw:["name":$0,"slug":$0.lowercased()])}
                return
            }
            #endif
            let text=query
            do {
                try await Task.sleep(for:.milliseconds(300))
                loading=true;issue=nil
                let value=try await model.request(text.isEmpty ? "apps.catalog":"apps.search",text.isEmpty ? []:[text])
                guard let records=value as? [Fields] else{throw WireError.invalidResponse}
                if text==query {apps=records.map(Entry.init).filter{!$0["slug"].isEmpty}}
            } catch {if !Task.isCancelled {issue=error.localizedDescription}}
            if text==query {loading=false}
        }
    }
    func connect(_ app:Entry) async {
        starting=true;defer{starting=false}
        do {
            guard let response=try await model.request("apps.connectLink",[app["slug"],profile]) as? Fields else {throw WireError.invalidResponse}
            guard response["ok"] as? Bool==true,let link=response["link"] as? String,let url=URL(string:link),url.scheme=="https",url.host != nil else {throw WireError.rejected(response["message"] as? String ?? "Could not start sign-in.")}
            openURL(url){ accepted in if !accepted {issue="Unable to open sign-in."} }
        } catch {issue=error.localizedDescription}
    }
}

struct Recordings:View {
    @ObservedObject var audio:AudioLibrary
    @State var issue:String?
    var body:some View {
        List {
            if let issue {Text(issue)}
            if audio.clips.isEmpty {ContentUnavailableView("No recordings yet",systemImage:"waveform",description:Text("Voice notes and call audio saved on this iPhone appear here."))}
            ForEach(audio.clips,id:\.self){clip in
                VStack(alignment:.leading){
                    Text(audio.date(clip).formatted()).font(.headline)
                    HStack{
                        PlayClip(audio:audio,url:clip){issue=$0}
                        Spacer()
                        ShareLink(item:clip)
                    }.buttonStyle(.borderless)
                }
            }
        }.onAppear{audio.reload()}
    }
}

struct PageHistory:View {
    let id:String
    @EnvironmentObject var model:ChatModel
    @State var versions:[Fields]=[]
    @State var status="Loading history…"
    var body:some View {
        List {
            if versions.isEmpty {Text(status).foregroundStyle(.secondary)}
            ForEach(versions.indices,id:\.self) { i in
                let v=Entry(raw:versions[i])
                DisclosureGroup(v["title"].isEmpty ? "Earlier version" : v["title"]){
                    Text(v["by"]).font(.caption)
                    Text(v["reason"]).foregroundStyle(.secondary)
                    Text(v["body"]).textSelection(.enabled)
                }
            }
        }.navigationTitle("Version history").task {
            do {
                guard let rows=try await model.request("memory.history",[id]) as? [Fields] else{throw WireError.invalidResponse}
                versions=rows;status="No earlier versions"
            }catch{status=error.localizedDescription}
        }
    }
}
