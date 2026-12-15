import SwiftUI
import WebKit

@MainActor final class LoginBrowser: NSObject, ObservableObject, WKNavigationDelegate, WKUIDelegate {
    @Published var platform: Platform
    let web: WKWebView
    @Published var warning = ""
    @Published var checking = false
    private var retries = 0
    init(_ platform: Platform) {
        self.platform = platform
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.defaultWebpagePreferences.preferredContentMode = platform == .yanhe ? .mobile : .desktop
        web = WKWebView(frame: .zero, configuration: config)
        super.init()
        web.navigationDelegate = self
        web.uiDelegate = self
        web.allowsBackForwardNavigationGestures = true
        Task {
            let rules =
                #"[{"trigger":{"url-filter":".*","if-domain":["*google-analytics.com","*googletagmanager.com"]},"action":{"type":"block"}}]"#
            if let list = try? await WKContentRuleListStore.default().compileContentRuleList(
                forIdentifier: "RadarPrivacy", encodedContentRuleList: rules)
            {
                config.userContentController.add(list)
            }
            web.load(URLRequest(url: URL(string: platform.base + platform.login)!))
        }
    }
    func webView(
        _ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
        for action: WKNavigationAction, windowFeatures: WKWindowFeatures
    ) -> WKWebView? {
        if action.targetFrame == nil && action.request.url?.scheme == "https" { webView.load(action.request) }
        return nil
    }
    func webView(
        _ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error
    ) {
        let code = (error as NSError).code
        if code == NSURLErrorCancelled { return }
        if code == NSURLErrorCannotFindHost || code == NSURLErrorDNSLookupFailed {
            if retries < 2 {
                retries += 1
                Task {
                    try? await Task.sleep(for: .seconds(1))
                    webView.reload()
                }
                return
            }
            webView.configuration.websiteDataStore.removeData(
                ofTypes: [WKWebsiteDataTypeDiskCache, WKWebsiteDataTypeMemoryCache], modifiedSince: .distantPast
            ) {}
        }
        warning = "网页未加载，请检查网络后重试。"
    }

    func continueToZhiyuan() {
        platform = .zy
        retries = 0
        warning = "延河已认证，请继续确认智园课堂。"
        web.load(URLRequest(url: URL(string: platform.base + platform.login)!))
    }
    func confirm() async throws -> Session {
        guard let url = web.url, url.scheme == "https", url.host == URL(string: platform.base)?.host,
            url.port == nil || url.port == 443
        else {
            throw RadarError("请先完成登录并进入平台课程或待办页。")
        }
        if platform == .cdc && ![platform.login, platform.login + "/"].contains(url.path) {
            throw RadarError("请进入新版延河首页并等待待办加载完成。")
        }
        let cookies = await web.configuration.websiteDataStore.httpCookieStore.allCookies()
        func header(_ path: String) -> String {
            let host = url.host ?? ""
            let matched = cookies.filter { cookie in
                let domain = cookie.domain.lowercased()
                return
                    (domain == host
                    || (domain.hasPrefix(".") && (host.hasSuffix(domain) || host == String(domain.dropFirst()))))
                    && path.hasPrefix(cookie.path) && (cookie.expiresDate ?? .distantFuture) > Date()
            }.sorted { $0.path.count > $1.path.count }
            return HTTPCookie.requestHeaderFields(with: matched)["Cookie"] ?? ""
        }
        let cookie = header(platform.check)
        guard !cookie.isEmpty else { throw RadarError("未检测到登录状态，请进入课程页再确认。") }
        var session = Session(cookie: cookie, home: header(platform.login))
        session.agent = try await web.evaluateJavaScript("navigator.userAgent") as? String ?? ""
        if platform == .mooc {
            let script = """
                (()=>{for(const entry of performance.getEntriesByType('resource').reverse()){
                    const u=new URL(entry.name);
                    if(u.origin===location.origin && u.searchParams.has('csrfKey'))return u.searchParams.get('csrfKey')
                }return ''})()
                """
            session.csrf = try await web.evaluateJavaScript(script) as? String ?? ""
        }
        try await Client(platform: platform, session: session).validate()
        return session
    }
}
struct WebPage: UIViewRepresentable {
    let browser: LoginBrowser
    func makeUIView(context: Context) -> WKWebView { browser.web }
    func updateUIView(_ view: WKWebView, context: Context) {}
}

struct LoginView: View {
    @StateObject private var browser: LoginBrowser
    @EnvironmentObject var store: Store
    @Environment(\.dismiss) var dismiss
    @State private var access: Access
    init(_ platform: Platform, access: Access) {
        _access = State(initialValue: access)
        _browser = StateObject(wrappedValue: LoginBrowser(platform))
    }
    var body: some View {
        NavigationStack {
            WebPage(browser: browser)
                .allowsHitTesting(!browser.checking)
                .navigationTitle(browser.platform.rawValue).navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("取消") { dismiss() }.disabled(browser.checking)
                    }
                    ToolbarItem {
                        Button("刷新", systemImage: "arrow.clockwise") {
                            browser.warning = ""
                            browser.web.reload()
                        }.disabled(browser.checking)
                    }
                }
                .safeAreaInset(edge: .bottom) {
                    VStack {
                        Text(browser.warning.or("登录后进入课程或待办页，再确认认证。")).font(.footnote)
                        Button {
                            browser.checking = true
                            Task {
                                defer { browser.checking = false }
                                do {
                                    let platform = browser.platform
                                    var next = access
                                    next.sessions[platform] = try await browser.confirm()
                                    try store.commit { try $0.store(next) }
                                    store.verified.insert(platform)
                                    if platform == .yanhe {
                                        access = next
                                        if let zy = next.sessions[.zy] {
                                            do {
                                                try await Client(platform: .zy, session: zy).validate()
                                                store.verified.insert(.zy)
                                                dismiss()
                                                return
                                            } catch {
                                                store.verified.remove(.zy)
                                                if (error as? RadarError)?.expired == true {
                                                    next.sessions[.zy] = nil
                                                    try store.commit { try $0.store(next) }
                                                    access = next
                                                }
                                            }
                                        }
                                        browser.continueToZhiyuan()
                                    } else {
                                        dismiss()
                                    }
                                } catch { browser.warning = (error as? RadarError)?.message ?? "验证失败，请检查登录状态后重试。" }
                            }
                        } label: {
                            Text(browser.checking ? "正在验证…" : "我已完成认证").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent).controlSize(.large).disabled(browser.checking)
                    }.padding().background(.regularMaterial)
                }
        }.interactiveDismissDisabled(browser.checking)
    }
}
