import PhotosUI
import SwiftUI

struct Portrait: View {
    let data: Data?
    var body: some View {
        Group {
            if let data, let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Image(systemName: "person.crop.circle.fill").resizable().foregroundStyle(Color.radar.opacity(0.78))
            }
        }.frame(width: 64, height: 64).clipShape(Circle())
    }
}

struct AccountView: View {
    @EnvironmentObject var store: Store
    var body: some View {
        List {
            NavigationLink {
                ProfileView(name: store.local.name, avatar: store.local.avatar)
            } label: {
                HStack(spacing: 16) {
                    Portrait(data: store.local.avatar)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(store.local.name).font(.title3.bold())
                        Text("个人资料").font(.subheadline).foregroundStyle(.secondary)
                    }
                }.padding(.vertical, 10)
            }
            Section {
                NavigationLink {
                    PlatformsView()
                } label: {
                    Label("平台登录与同步", systemImage: "arrow.triangle.2.circlepath")
                }
                Button {
                    store.materials()
                } label: {
                    Label("课程资料下载", systemImage: "square.and.arrow.down")
                }.disabled(store.busy)
            }
        }.navigationTitle("DDL Radar")
    }
}
struct ProfileView: View {
    @EnvironmentObject var store: Store
    @Environment(\.dismiss) var dismiss
    @State var name: String
    @State var avatar: Data?
    @State var photo: PhotosPickerItem?
    var body: some View {
        Form {
            PhotosPicker(selection: $photo, matching: .images) {
                HStack(spacing: 20) {
                    Portrait(data: avatar)
                    Text("更换头像")
                }
            }.onChange(of: photo) {
                Task {
                    if let data = try? await photo?.loadTransferable(type: Data.self),
                        let image = UIImage(data: data),
                        let thumb = await image.byPreparingThumbnail(ofSize: CGSize(width: 320, height: 320))
                    {
                        avatar = thumb.jpegData(compressionQuality: 0.85)
                    }
                }
            }
            TextField("昵称", text: $name)
            Button("保存个人资料") {
                do {
                    try store.commit {
                        $0.name = name
                        $0.avatar = avatar
                    }
                    dismiss()
                } catch { store.message = "个人资料保存失败" }
            }.disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }.navigationTitle("个人资料")
    }
}
struct PlatformsView: View {
    @EnvironmentObject var store: Store
    @State private var clear: Platform?
    @State private var reset = false
    func row(_ p: Platform) -> some View {
        let saved = store.local.platforms.contains(p)
        let valid = store.verified.contains(p)
        return HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text(p.rawValue).font(.body.weight(.medium))
                HStack(spacing: 5) {
                    Circle().fill(valid ? Color.radar : saved ? .orange : .secondary.opacity(0.6)).frame(
                        width: 6, height: 6)
                    Text(valid ? "已认证" : saved ? "待联网验证" : "未认证").font(.caption).foregroundStyle(.secondary)
                }
            }
            Spacer()
            Button(saved ? "重新认证" : "登录") { store.authorize { store.panel = Panel(access: $0, login: p) } }
                .buttonStyle(.bordered).buttonBorderShape(.capsule).font(.subheadline)
            if (saved || (p == .yanhe && store.local.platforms.contains(.zy))) && p != .zy {
                Button("清除", role: .destructive) { clear = p }.buttonStyle(.borderless).font(.subheadline)
            }
        }.padding(.vertical, 2).disabled(store.busy)
    }
    var body: some View {
        Form {
            Section {
                row(.mooc)
            } header: {
                Toggle("MOOC", isOn: store.binding(\.mooc)).disabled(store.busy)
            }
            Section {
                row(.cdc)
                row(.yanhe)
                row(.zy)
            } header: {
                Toggle("延河 / 智园课堂", isOn: store.binding(\.yanhe)).disabled(store.busy)
            } footer: {
                Text("新版延河读取首页待办和消息，智园课堂用于补查历史任务和下载资料。")
            }
            Section {
                if store.busy {
                    ProgressLine()
                } else {
                    Text("同步已选平台").bold().foregroundStyle(.white).frame(maxWidth: .infinity).padding(.vertical, 15)
                        .background(
                            Color(red: 0.025, green: 0.45, blue: 0.37), in: RoundedRectangle(cornerRadius: 15)
                        )
                        .gesture(
                            LongPressGesture(minimumDuration: 0.55).exclusively(before: TapGesture()).onEnded {
                                value in
                                switch value {
                                case .first: store.sync(true)
                                case .second: store.sync()
                                }
                            }
                        )
                        .accessibilityAddTraits(.isButton).accessibilityAction { store.sync() }
                        .accessibilityAction(named: "完整同步") { store.sync(true) }
                        .listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
                }
            } footer: {
                VStack(alignment: .leading, spacing: 5) {
                    Text("轻点更新，长按完整检查课程。")
                    Updated()
                }
            }
            Section("启动设置") {
                Toggle(
                    "打开应用时自动更新",
                    isOn: Binding(
                        get: { store.local.automatic && !store.local.locked },
                        set: { flag in store.update { $0.automatic = flag } })
                )
                .disabled(store.local.locked)
                Toggle("提醒 48 小时内截止的任务", isOn: store.binding(\.reminder))
            }
            Section {
                NavigationLink(store.local.locked ? "修改同步密码" : "设置同步密码") { PasswordView(remove: false) }
                if store.local.locked {
                    NavigationLink("取消同步密码") { PasswordView(remove: true) }
                    Button("忘记密码，清除平台登录状态", role: .destructive) { reset = true }
                }
            } footer: {
                Text("启用同步密码后暂停启动自动更新，历史任务和日历仍可查看。")
            }
            .disabled(store.busy)
            Problems()
        }.navigationTitle("平台登录与同步").navigationBarTitleDisplayMode(.inline)
            .confirmationDialog(
                clear == .yanhe ? "清除延河、新版延河和智园的登录状态？课程和任务将保留。" : "清除\(clear?.rawValue ?? "")的登录状态？",
                isPresented: Binding(get: { clear != nil }, set: { if !$0 { clear = nil } }),
                titleVisibility: .visible, presenting: clear
            ) { p in
                Button("清除登录状态", role: .destructive) { store.clear(p) }
            }
            .confirmationDialog("清除所有平台登录状态和同步密码？历史任务将保留。", isPresented: $reset, titleVisibility: .visible) {
                Button("清除并重新认证", role: .destructive) {
                    store.update {
                        $0.salt = nil
                        $0.credentials = nil
                        $0.platforms = []
                    }
                    store.verified = []
                }
            }
    }
}
struct PasswordView: View {
    @EnvironmentObject var store: Store
    @Environment(\.dismiss) var dismiss
    let remove: Bool
    @State private var old = ""
    @State private var new = ""
    @State private var confirm = ""
    @State private var errorText = ""
    @State private var saving = false
    var body: some View {
        Form {
            if store.local.locked { SecureField("当前同步密码", text: $old) }
            if !remove {
                SecureField("新同步密码", text: $new)
                SecureField("再次输入新密码", text: $confirm)
            }
            Button(remove ? "取消同步密码" : "保存密码") {
                guard remove || (!new.isEmpty && new == confirm) else {
                    errorText = "请两次输入相同的非空密码"
                    return
                }
                saving = true
                let prior = store.local
                let before = old
                let after = new
                Task {
                    defer { saving = false }
                    do {
                        let next = try await Task.detached {
                            var data = prior
                            try data.changePassword(from: before, to: after)
                            return data
                        }.value
                        try store.commit { $0 = next }
                        dismiss()
                    } catch { errorText = error.localizedDescription }
                }
            }
            if saving { ProgressView() }
            if !errorText.isEmpty { Text(errorText).foregroundStyle(.red) }
        }.disabled(saving).navigationBarBackButtonHidden(saving).navigationTitle("同步密码")
    }
}
