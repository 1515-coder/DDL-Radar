import SwiftUI

extension Color {
    static let radar = Color(
        uiColor: UIColor { t in
            t.userInterfaceStyle == .dark
                ? UIColor(red: 0.38, green: 0.92, blue: 0.78, alpha: 1)
                : UIColor(red: 0.025, green: 0.45, blue: 0.37, alpha: 1)
        })
}

@main struct RadarApp: App {
    @StateObject private var store = Store()
    @State private var password = ""
    var body: some Scene {
        WindowGroup {
            TabView {
                Area(title: "待办") { WorkList() }.tabItem { Label("待办", systemImage: "checklist") }
                Area(title: "日历") { MonthView() }.tabItem { Label("日历", systemImage: "calendar") }
                Area(title: "课程") { CoursesView() }.tabItem { Label("课程", systemImage: "books.vertical") }
            }
            .sheet(item: $store.panel) { panel in
                if let p = panel.login { LoginView(p, access: panel.access) } else { MaterialsView(panel: panel) }
            }
            .alert("验证同步密码", isPresented: $store.ask) {
                SecureField("同步密码", text: $password)
                Button("取消", role: .cancel) {
                    password = ""
                    store.cancelAuthorization()
                }
                Button("确认") {
                    store.unlock(password)
                    password = ""
                }
            }
            .alert(
                "DDL Radar",
                isPresented: Binding(get: { !store.message.isEmpty }, set: { if !$0 { store.message = "" } })
            ) {
                Button("好") { store.message = "" }
            } message: {
                Text(store.message)
            }
            .environmentObject(store)
            .environment(\.locale, Locale(identifier: "zh_CN"))
            .tint(.radar)
            .task { store.start() }
        }
    }
}

struct Area<Content: View>: View {
    @EnvironmentObject var store: Store
    let title: String
    @ViewBuilder let content: () -> Content
    var body: some View {
        NavigationStack {
            content()
                .navigationTitle(title)
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) {
                        NavigationLink {
                            AccountView()
                        } label: {
                            Label("账户", systemImage: "line.3.horizontal")
                        }
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        NavigationLink {
                            PlatformsView()
                        } label: {
                            Label("平台登录与同步", systemImage: "arrow.triangle.2.circlepath")
                        }
                    }
                }
                .safeAreaInset(edge: .top) {
                    if !store.progress.isEmpty { ProgressLine() }
                }
        }
    }
}

struct ProgressLine: View {
    @EnvironmentObject var store: Store
    var body: some View {
        HStack {
            ProgressView().controlSize(.small)
            Text(store.progress).font(.footnote)
        }
        .padding(10).frame(maxWidth: .infinity).background(.regularMaterial)
    }
}

struct RadarArt: View {
    var body: some View {
        Canvas { ctx, size in
            let center = CGPoint(x: size.width * 0.50, y: size.height * 0.59)
            let unit = min(size.width / 7.8, size.height / 5.2)
            func disc(_ point: CGPoint, _ r: CGFloat) -> Path {
                Path(ellipseIn: CGRect(x: point.x - r, y: point.y - r, width: 2 * r, height: 2 * r))
            }
            for i in 1...5 {
                ctx.stroke(
                    disc(center, CGFloat(i) * unit), with: .color(.mint.opacity(0.42 - Double(i) * 0.065)),
                    lineWidth: 1)
            }
            var sweep = Path()
            sweep.move(to: center)
            sweep.addArc(
                center: center, radius: unit * 3.6, startAngle: .degrees(-106), endAngle: .degrees(-36),
                clockwise: false)
            sweep.closeSubpath()
            ctx.fill(
                sweep,
                with: .linearGradient(
                    Gradient(colors: [.clear, .mint.opacity(0.45)]),
                    startPoint: CGPoint(x: center.x, y: 0),
                    endPoint: CGPoint(x: center.x + unit * 2.7, y: unit * 1.4)))
            var line = Path()
            line.move(to: center)
            line.addLine(to: CGPoint(x: center.x + unit * 2.91, y: center.y - unit * 2.12))
            ctx.stroke(
                line,
                with: .linearGradient(
                    Gradient(colors: [.white, .mint, .clear]), startPoint: center,
                    endPoint: CGPoint(x: center.x + unit * 2.91, y: center.y - unit * 2.12)), lineWidth: 2)
            for (x, y) in [(-1.6, -1.2), (1.62, -1.18), (2.85, 0.91), (-0.7, 0.72)] {
                let p = CGPoint(x: center.x + x * unit, y: center.y + y * unit)
                ctx.fill(disc(p, x == 1.62 ? 12 : 7), with: .color(.mint.opacity(0.16)))
                ctx.fill(disc(p, x == 1.62 ? 5 : 3), with: .color(.mint))
            }
            ctx.fill(disc(center, 6), with: .color(.white))
        }
        .background(
            LinearGradient(
                colors: [Color(red: 0.06, green: 0.29, blue: 0.33), Color(red: 0.04, green: 0.11, blue: 0.20)],
                startPoint: .topLeading, endPoint: .bottomTrailing)
        )
        .clipShape(RoundedRectangle(cornerRadius: 24))
        .overlay(alignment: .topLeading) {
            Text("DDL Radar").font(.headline).foregroundStyle(.white).padding(19)
        }
        .accessibilityHidden(true)
    }
}

struct FirstSync: View {
    @EnvironmentObject var store: Store
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                RadarArt().frame(height: 206)
                Text(store.local.platforms.isEmpty ? "连接你的课程" : "同步课程与待办")
                    .font(.title2.bold()).padding(.top, 12)
                Text(
                    store.local.platforms.isEmpty
                        ? "登录中国大学 MOOC、延河课堂或智园课堂，集中查看作业、测验和考试的截止时间。" : "已保存平台登录状态。请选择需要同步的平台，读取课程和任务。"
                )
                .foregroundStyle(.secondary).lineSpacing(4).fixedSize(horizontal: false, vertical: true)
                NavigationLink {
                    PlatformsView()
                } label: {
                    HStack {
                        Text("平台登录与同步").bold()
                        Spacer()
                        Image(systemName: "arrow.right")
                    }
                    .foregroundStyle(.white).padding(.horizontal, 20).padding(.vertical, 17)
                    .background(Color(red: 0.025, green: 0.45, blue: 0.37), in: RoundedRectangle(cornerRadius: 16))
                }.padding(.top, 8).disabled(store.busy)
                Label("课程和登录状态仅保存在本机", systemImage: "lock").font(.footnote).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity)
            }.padding(22).frame(maxWidth: 540).frame(maxWidth: .infinity)
        }
    }
}
