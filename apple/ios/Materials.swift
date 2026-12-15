import SwiftUI
import UniformTypeIdentifiers

struct Material: Identifiable {
    let id: String, name: String, date: String, course: String
    static func safe(_ text: String) -> String {
        let parts = text.components(separatedBy: CharacterSet(charactersIn: "/:\\").union(.controlCharacters))
        return String(
            parts.joined(separator: "_").trimmingCharacters(in: CharacterSet(charactersIn: ". ")).prefix(80)
        ).or("课程资料")
    }
    static func parse(_ data: JSON, course: String) throws -> [Material] {
        var files = [Material]()
        var seen = Set<String>()
        for activity in try data.list("activities") {
            for upload in activity["uploads"] as? [JSON] ?? [] {
                let id = upload.string("reference_id")
                guard id.range(of: "^[A-Za-z0-9_-]+$", options: .regularExpression) != nil,
                    !upload.flag("deleted"), upload.flag("allow_download") || upload.flag("origin_allow_download"),
                    upload.string("source").lowercased() != "elrc", seen.insert(id).inserted
                else { continue }
                let day = upload.string("created_at").or(upload.string("updated_at")).or(
                    activity.string("created_at", "start_time"))
                files.append(
                    Material(
                        id: id, name: upload.string("name").or("课程资料-" + id),
                        date: String(day.prefix(10)).or("时间未知"), course: course))
            }
        }
        return files
    }
}

extension Client {
    func files(_ course: Course) async throws -> [Material] {
        let filter =
            #"{"category":null,"itemsSortBy":{"predicate":"chapter","reverse":false},"ignore_activity_types":["lesson"]}"#
            .encoded
        let root = try await json(
            "/api/course/\(course.remote)/coursewares?conditions=\(filter)&page=1&page_size=100")
        return try Material.parse(root, course: course.name)
    }
    func download(_ file: Material, to folder: URL) async throws {
        var url = URL(string: Platform.zy.base + "/api/uploads/reference/" + file.id + "/blob")!
        for _ in 0..<5 {
            guard url.scheme == "https", url.user == nil, url.password == nil else { break }
            var req = URLRequest(url: url)
            if url.host == "zy-eclass.bit.edu.cn" && (url.port == nil || url.port == 443) {
                req.setValue(session.cookie, forHTTPHeaderField: "Cookie")
            }
            req.setValue(session.agent, forHTTPHeaderField: "User-Agent")
            let (temp, response) = try await network.download(for: req, delegate: NoRedirect.shared)
            defer { try? FileManager.default.removeItem(at: temp) }
            guard let http = response as? HTTPURLResponse else { break }
            if (300..<400).contains(http.statusCode), let path = http.value(forHTTPHeaderField: "Location"),
                let next = URL(string: path, relativeTo: url)?.absoluteURL
            {
                url = next
                continue
            }
            guard (200..<300).contains(http.statusCode),
                http.mimeType != "text/html" || http.value(forHTTPHeaderField: "Content-Disposition") != nil
            else { break }
            let dir = folder.appendingPathComponent(Material.safe(file.course), isDirectory: true)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            guard (try dir.resourceValues(forKeys: [.isSymbolicLinkKey])).isSymbolicLink != true else { break }
            let name = Material.safe(file.name)
            var dest = dir.appendingPathComponent(name)
            var index = 1
            while FileManager.default.fileExists(atPath: dest.path) {
                dest = dir.appendingPathComponent("\(index)-" + name)
                index += 1
            }
            try FileManager.default.moveItem(at: temp, to: dest)
            return
        }
        throw RadarError("下载失败，请确认资料权限和登录状态。")
    }
}

struct MaterialsView: View {
    let panel: Panel
    @Environment(\.dismiss) var dismiss
    @EnvironmentObject var store: Store
    @State private var items = [Material]()
    @State private var selected = Set<String>()
    @State private var errors = [String]()
    @State private var byDate = false
    @State private var choose = false
    @State private var picker = false
    @State private var downloading = false
    @State private var loading = true
    @State private var progress = ""
    @State private var count = 0
    @State private var total = 0
    var grouped: [String: [Material]] { Dictionary(grouping: items) { byDate ? $0.date : $0.course } }
    var body: some View {
        NavigationStack {
            List {
                if panel.course == nil {
                    Picker("分组", selection: $byDate) {
                        Text("按课程").tag(false)
                        Text("按资料时间").tag(true)
                    }.pickerStyle(.segmented)
                }
                if loading { ProgressView("正在读取课程资料…") } else if items.isEmpty { Text("没有可下载的资料") }
                ForEach(grouped.keys.sorted(by: byDate ? (>) : (<)), id: \.self) { key in
                    let group = grouped[key] ?? []
                    Section {
                        ForEach(group) { file in
                            Button {
                                if !selected.insert(file.id).inserted { selected.remove(file.id) }
                            } label: {
                                HStack {
                                    Image(
                                        systemName: selected.contains(file.id) ? "checkmark.circle.fill" : "circle"
                                    )
                                    VStack(alignment: .leading) {
                                        Text(file.name).foregroundStyle(Color.primary)
                                        Text(byDate ? file.course : file.date).font(.caption).foregroundStyle(
                                            .secondary)
                                    }
                                }
                            }
                        }
                    } header: {
                        HStack {
                            Text(key)
                            Spacer()
                            let ids = Set(group.map(\.id))
                            let all = ids.isSubset(of: selected)
                            Button(all ? "清空" : "全选") {
                                if all { selected.subtract(ids) } else { selected.formUnion(ids) }
                            }
                        }
                    }
                }
                ForEach(errors.indices, id: \.self) { Text(errors[$0]).font(.footnote) }
            }.disabled(downloading)
                .navigationTitle("课程资料下载").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("关闭") { dismiss() }.disabled(downloading)
                    }
                }
                .safeAreaInset(edge: .bottom) {
                    VStack {
                        if downloading { ProgressView(value: Double(count), total: Double(total)) }
                        if !progress.isEmpty { Text(progress).font(.footnote).lineLimit(3) }
                        Button("下载已选资料（\(selected.count)）") { choose = true }
                            .buttonStyle(.borderedProminent).controlSize(.large).disabled(
                                selected.isEmpty || loading || downloading)
                    }.padding().background(.regularMaterial)
                }
                .confirmationDialog("保存位置", isPresented: $choose) {
                    Button("我的 iPhone / iPad · DDL Radar") { save(nil) }
                    Button("选择文件夹") { picker = true }
                }
                .fileImporter(isPresented: $picker, allowedContentTypes: [.folder]) { result in
                    if case .success(let folder) = result { save(folder) }
                }
        }.interactiveDismissDisabled(downloading).task {
            defer { loading = false }
            guard let data = panel.access.sessions[.zy] else { return }
            let client = Client(platform: .zy, session: data, end: Gate.now + 180)
            var seen = Set<String>()
            var courses = Set<String>()
            for c in panel.course.map({ [$0] }) ?? store.snapshot.courses
            where !c.mooc && c.remote.numericID && courses.insert(c.remote).inserted {
                if Task.isCancelled { return }
                do { items += try await client.files(c).filter { seen.insert($0.id).inserted } } catch {
                    errors.append(c.name + "：资料读取失败，请检查登录及访问权限。")
                }
            }
            if panel.course != nil { selected = seen }
        }
    }
    func save(_ folder: URL?) {
        guard let data = panel.access.sessions[.zy] else { return }
        let client = Client(platform: .zy, session: data)
        let files = items.filter { selected.contains($0.id) }
        total = files.count
        count = 0
        downloading = true
        Task {
            let scoped = folder?.startAccessingSecurityScopedResource() ?? false
            defer {
                if scoped { folder?.stopAccessingSecurityScopedResource() }
                downloading = false
            }
            var ok = 0
            for file in files {
                progress = "\(count)/\(total) · " + file.name
                do {
                    try await client.download(file, to: folder ?? URL.documentsDirectory)
                    ok += 1
                } catch { errors.append(file.name + "：下载失败") }
                count += 1
            }
            progress = "已下载 \(ok)/\(total) 项，保存在「文件」中的" + (folder?.lastPathComponent ?? "DDL Radar")
        }
    }
}
