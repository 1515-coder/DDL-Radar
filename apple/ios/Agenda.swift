import SwiftUI

let priorities: [Color] = [.red, .yellow, .green, .blue]
let priorityNames = ["最高", "较高", "普通", "低"]
struct WorkRow: View {
    let item: Work
    var body: some View {
        NavigationLink {
            Editor(id: item.id)
        } label: {
            HStack(spacing: 12) {
                Capsule().fill(priorities[item.priority]).frame(width: 4)
                    .accessibilityLabel(priorityNames[item.priority] + "优先级")
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        if item.done { Image(systemName: "checkmark.circle.fill").foregroundStyle(Color.radar) }
                        Text(item.title).font(.headline).strikethrough(item.done)
                    }
                    Text(item.course + " · " + item.kind).font(.subheadline).foregroundStyle(.secondary)
                    HStack(spacing: 5) {
                        Image(systemName: "clock")
                        Text(item.effective.or("截止时间未设置") + (item.manual.isEmpty ? "" : "（手动）"))
                    }
                    .monospacedDigit().font(.caption).foregroundStyle(
                        item.group == "已逾期" ? Color.red : Color.secondary)
                    if !item.note.isEmpty {
                        Text(item.note).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
                    }
                }
            }.padding(.vertical, 5)
        }
    }
}

struct WorkList: View {
    @EnvironmentObject var store: Store
    @State private var collapsed: Set<String> = ["已完成", "已忽略"]
    let groups = ["未完成 · 作业", "未完成 · 测验与考试", "待确认 · 无截止时间", "已逾期", "已完成", "已忽略"]
    var body: some View {
        if store.snapshot.updated == nil {
            FirstSync()
        } else {
            List {
                Section {
                    Picker("查看方式", selection: store.binding(\.grouping)) {
                        Text("按时间").tag(0)
                        Text("按平台").tag(1)
                        Text("全部任务").tag(2)
                    }.pickerStyle(.segmented)
                } header: {
                    Updated()
                }.listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
                if store.snapshot.tasks.isEmpty { Text("当前没有读取到待办。").foregroundStyle(.secondary) }
                let byPlatform = store.local.grouping == 1
                ForEach(byPlatform ? ["MOOC", "智园课堂"] : [""], id: \.self) { platform in
                    let rows = store.snapshot.tasks.filter { !byPlatform || $0.platform == platform }
                    let grouped = Dictionary(grouping: rows, by: \.group)
                    if !rows.isEmpty {
                        Section {
                            ForEach(groups, id: \.self) { group in
                                let items = (grouped[group] ?? []).sorted(by: Work.ordered)
                                if !items.isEmpty {
                                    let token = platform + group
                                    if store.local.grouping == 2 {
                                        ForEach(items) { WorkRow(item: $0) }
                                    } else {
                                        DisclosureGroup(
                                            isExpanded: Binding(
                                                get: { !collapsed.contains(token) },
                                                set: { value in
                                                    if value {
                                                        collapsed.remove(token)
                                                    } else {
                                                        collapsed.insert(token)
                                                    }
                                                })
                                        ) {
                                            ForEach(items) { WorkRow(item: $0) }
                                        } label: {
                                            HStack {
                                                Text(group).font(.subheadline.bold())
                                                Spacer()
                                                Text("\(items.count)").font(.subheadline.monospacedDigit())
                                                    .foregroundStyle(.secondary)
                                            }
                                        }
                                    }
                                }
                            }
                        } header: {
                            if byPlatform { Text(platform) }
                        }
                    }
                }
                Problems()
            }
        }
    }
}

struct Updated: View {
    @EnvironmentObject var store: Store
    var body: some View {
        if let time = store.snapshot.updated {
            Text("上次同步  " + Beijing.minute.string(from: time)).font(.footnote).foregroundStyle(.secondary)
        }
    }
}
struct Problems: View {
    @EnvironmentObject var store: Store
    var body: some View {
        if !store.snapshot.problems.isEmpty {
            Section("同步告示") {
                ForEach(store.snapshot.problems.indices, id: \.self) {
                    Text(store.snapshot.problems[$0]).font(.footnote)
                }
            }
        }
    }
}

struct Editor: View {
    @EnvironmentObject var store: Store
    let id: String
    @State private var pick = false
    @State private var date = Date()
    func edit(_ change: (inout Work) -> Void) {
        store.update {
            if let i = $0.snapshot.tasks.firstIndex(where: { $0.id == id }) { change(&$0.snapshot.tasks[i]) }
        }
    }
    var body: some View {
        Form {
            if let item = store.snapshot.tasks.first(where: { $0.id == id }) {
                Section {
                    Text(item.title).font(.title3.bold())
                    Text(item.course + " · " + item.platform + " · " + item.kind).font(.subheadline)
                        .foregroundStyle(.secondary)
                    if item.notice { Text("消息发现，状态待确认").font(.footnote) }
                    Text(item.detail.or("暂无平台详情")).textSelection(.enabled)
                }
                Section("截止时间 · 北京时间") {
                    LabeledContent(item.manual.isEmpty ? "截止时间" : "手动设置", value: item.effective.or("未设置"))
                    if !item.manual.isEmpty && !item.due.isEmpty { LabeledContent("平台时间", value: item.due) }
                    if !item.ignored {
                        Button("设置截止时间") {
                            date = Beijing.minute.date(from: item.effective) ?? Date()
                            pick = true
                        }
                        if !item.manual.isEmpty { Button("取消手动时间") { edit { $0.manual = "" } } }
                        Toggle(
                            "已完成", isOn: Binding(get: { item.done }, set: { value in edit { $0.marked = value } })
                        )
                        .disabled(item.completed)
                    }
                    Button(item.ignored ? "恢复任务" : "忽略任务") { edit { $0.ignored.toggle() } }
                }
                Section("紧急程度") {
                    HStack {
                        ForEach(0..<4, id: \.self) { i in
                            Button {
                                edit { $0.priority = i }
                            } label: {
                                VStack {
                                    Circle().fill(priorities[i]).frame(width: 29, height: 29)
                                        .overlay {
                                            if item.priority == i {
                                                Image(systemName: "checkmark").bold().foregroundStyle(
                                                    i == 1 ? .black : .white)
                                            }
                                        }
                                    Text(priorityNames[i]).font(.caption).foregroundStyle(Color.primary)
                                }.frame(maxWidth: .infinity)
                            }.buttonStyle(.plain)
                        }
                    }
                }
                Section("本地备注") {
                    TextField(
                        "编辑任务备注", text: Binding(get: { item.note }, set: { value in edit { $0.note = value } }),
                        axis: .vertical
                    )
                    .lineLimit(3...8)
                }
            } else {
                Text("此任务已不在课程列表中。")
            }
        }.navigationTitle("任务详情").navigationBarTitleDisplayMode(.inline)
            .sheet(isPresented: $pick) {
                NavigationStack {
                    DatePicker("北京时间", selection: $date).datePickerStyle(.wheel).labelsHidden()
                        .environment(\.timeZone, Beijing.zone)
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) { Button("取消") { pick = false } }
                            ToolbarItem(placement: .confirmationAction) {
                                Button("确定") {
                                    edit { $0.manual = Beijing.minute.string(from: date) }
                                    pick = false
                                }
                            }
                        }.navigationTitle("设置截止时间").navigationBarTitleDisplayMode(.inline)
                }.presentationDetents([.medium])
            }
    }
}

struct MonthView: View {
    @EnvironmentObject var store: Store
    @State private var day = Date()
    let cal = Beijing.calendar
    var month: Date { cal.dateInterval(of: .month, for: day)!.start }
    var dates: [Date] {
        let offset = (cal.component(.weekday, from: month) + 5) % 7
        let count = cal.range(of: .day, in: .month, for: month)!.count
        return (0..<((offset + count + 6) / 7 * 7)).map {
            cal.date(byAdding: .day, value: $0 - offset, to: month)!
        }
    }
    var body: some View {
        let items = Dictionary(grouping: store.snapshot.tasks.filter { !$0.ignored && !$0.effective.isEmpty }) {
            String($0.effective.prefix(10))
        }
        ScrollView {
            VStack(spacing: 16) {
                HStack(spacing: 18) {
                    Button("上个月", systemImage: "chevron.left") {
                        day = cal.date(byAdding: .month, value: -1, to: day)!
                    }.labelStyle(.iconOnly)
                    Text(Beijing.formatter("yyyy 年 M 月").string(from: month)).font(.headline)
                    Button("下个月", systemImage: "chevron.right") {
                        day = cal.date(byAdding: .month, value: 1, to: day)!
                    }.labelStyle(.iconOnly)
                    Spacer()
                    Button("今天") { day = Date() }
                }.buttonStyle(.borderless)
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 0), count: 7), spacing: 7) {
                    ForEach(["一", "二", "三", "四", "五", "六", "日"], id: \.self) {
                        Text($0).font(.caption.bold()).foregroundStyle(.secondary)
                    }
                    ForEach(dates, id: \.self) { d in
                        let key = Beijing.date.string(from: d)
                        let selected = cal.isDate(d, inSameDayAs: day)
                        let p = items[key]?.map(\.priority).min()
                        Button {
                            day = d
                        } label: {
                            VStack(spacing: 3) {
                                Text(String(cal.component(.day, from: d))).font(.body.monospacedDigit())
                                    .foregroundStyle(
                                        selected
                                            ? Color(uiColor: .systemBackground)
                                            : key == Beijing.today ? .radar : .primary
                                    )
                                    .frame(width: 34, height: 34).background(
                                        selected ? Color.radar : .clear, in: Circle())
                                Circle().fill(p.map { priorities[$0] } ?? .clear).frame(width: 6, height: 6)
                            }.opacity(cal.isDate(d, equalTo: day, toGranularity: .month) ? 1 : 0.32)
                        }.buttonStyle(.plain).accessibilityLabel(key)
                    }
                }.padding(.vertical, 8)
            }.padding(16).background(
                Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20))
            VStack(alignment: .leading, spacing: 12) {
                Text(Beijing.formatter("M 月 d 日").string(from: day) + " · 当日日程").font(.headline)
                let rows = items[Beijing.date.string(from: day)] ?? []
                if rows.isEmpty { Text("当天没有截止任务").foregroundStyle(.secondary) }
                ForEach(rows.sorted(by: Work.ordered)) { WorkRow(item: $0).buttonStyle(.plain) }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(18)
        }.contentMargins(.horizontal, 16).background(Color(uiColor: .systemGroupedBackground))
    }
}

struct CoursesView: View {
    @EnvironmentObject var store: Store
    @State private var search = ""
    var body: some View {
        List {
            let courses = store.snapshot.courses.filter {
                search.isEmpty || [$0.name, $0.school, $0.term].joined().localizedCaseInsensitiveContains(search)
            }
            if courses.isEmpty {
                if store.snapshot.updated == nil {
                    NavigationLink("登录平台并同步课程") { PlatformsView() }
                } else {
                    Text(search.isEmpty ? "暂无课程" : "没有匹配的课程").foregroundStyle(.secondary)
                }
            }
            ForEach([true, false], id: \.self) { mooc in
                let rows = courses.filter { $0.mooc == mooc }
                if !rows.isEmpty {
                    Section(mooc ? "中国大学 MOOC" : "延河 / 智园课堂") {
                        ForEach(rows.indices, id: \.self) { i in
                            let c = rows[i]
                            NavigationLink {
                                Form {
                                    Text(c.name).font(.title3.bold())
                                    LabeledContent("学校 / 学院", value: c.school.or("—"))
                                    LabeledContent("学期", value: c.term.or("—"))
                                    if !c.link.isEmpty, let url = URL(string: c.link) {
                                        Link("打开课程", destination: url)
                                    }
                                    if !mooc && c.remote.numericID {
                                        Button("下载课程资料") { store.materials(c) }.disabled(store.busy)
                                    }
                                }.navigationTitle("课程详情").navigationBarTitleDisplayMode(.inline)
                            } label: {
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(c.name).font(.headline)
                                    if !c.school.isEmpty {
                                        Text(c.school).font(.footnote).foregroundStyle(.secondary)
                                    }
                                }.padding(.vertical, 4)
                            }
                        }
                    }
                }
            }
        }.searchable(text: $search, prompt: "课程、学校或学期")
    }
}
