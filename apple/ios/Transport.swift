import Foundation

// Manual redirect handling keeps platform cookies off external storage hosts.
final class NoRedirect: NSObject, URLSessionTaskDelegate {
    static let shared = NoRedirect()
    func urlSession(
        _ session: URLSession, task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) { completionHandler(nil) }
}

actor Gate {
    static let shared = Gate()
    private var starts: [(Platform, Double)] = []
    private var blocked: [Platform: Double] = [:], failures: [Platform: Int] = [:]
    static var now: Double { ProcessInfo.processInfo.systemUptime }
    func enter(_ platform: Platform, end: Double) async throws {
        while true {
            try Task.checkCancellation()
            let time = Gate.now
            if time < blocked[platform, default: 0] { throw RadarError("平台暂时限流或连续异常，请稍后再试") }
            starts.removeAll { $0.1 <= time - 60 }
            let host = starts.filter { $0.0 == platform }
            let next = max(
                starts.count >= 120 ? starts[0].1 + 60 : 0,
                host.count >= 60 ? host[0].1 + 60 : 0, (host.last?.1 ?? 0) + 0.5)
            guard max(next, time) < end else { throw RadarError("同步时间用尽，下次继续补查") }
            if time >= next {
                starts.append((platform, time))
                return
            }
            try await Task.sleep(for: .seconds(next - time))
        }
    }
    func finish(_ platform: Platform, _ status: Int, retry: String?) {
        failures[platform] = (status == 0 || status >= 500) ? failures[platform, default: 0] + 1 : 0
        var delay = Double(retry ?? "") ?? 0
        if let retry, delay == 0 {
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX")
            f.dateFormat = "EEE, dd MMM yyyy HH:mm:ss z"
            delay = f.date(from: retry)?.timeIntervalSinceNow ?? 0
        }
        if status == 429 || failures[platform, default: 0] >= 3 { delay = max(delay, 300) }
        if delay > 0 {
            blocked[platform] = Gate.now + delay
            failures[platform] = 0
        }
    }
}

struct Client {
    let platform: Platform
    let session: Session
    var end = Gate.now + 30
    var network = Client.transport
    static let transport: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.urlCache = nil
        config.httpShouldSetCookies = false
        config.httpMaximumConnectionsPerHost = 2
        config.timeoutIntervalForResource = 60
        return URLSession(configuration: config)
    }()

    func request(_ path: String, body: String? = nil) async throws -> Data {
        guard let url = URL(string: platform.base + path), path.hasPrefix("/") else { throw RadarError("无效的课程路径") }
        var r = URLRequest(url: url)
        let home = platform == .cdc && !path.hasPrefix(platform.check)
        r.setValue(home ? session.home : session.cookie, forHTTPHeaderField: "Cookie")
        r.setValue(session.agent, forHTTPHeaderField: "User-Agent")
        r.setValue(
            home && path == platform.login ? "text/html" : "application/json,text/plain,*/*",
            forHTTPHeaderField: "Accept")
        let referer = platform == .yanhe ? "/education/" : platform == .mooc ? "/home.htm" : platform.login
        r.setValue(platform.base + referer, forHTTPHeaderField: "Referer")
        if let body {
            r.httpMethod = "POST"
            r.httpBody = Data(body.utf8)
            r.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        }
        for attempt in 0...1 {
            try await Gate.shared.enter(platform, end: end)
            r.timeoutInterval = min(12, max(0.1, end - Gate.now))
            var status = 0
            do {
                let (stream, response) = try await network.bytes(for: r, delegate: NoRedirect.shared)
                guard let http = response as? HTTPURLResponse else { throw RadarError("响应异常") }
                status = http.statusCode
                let retry = http.value(forHTTPHeaderField: "Retry-After")
                await Gate.shared.finish(platform, status, retry: retry)
                if status >= 500 && attempt == 0 && retry == nil {
                    try await Task.sleep(for: .seconds(1))
                    continue
                }
                if status == 401 || (home && path == platform.login && (300..<400).contains(status)) {
                    throw RadarError("登录已失效，请重新认证", expired: true)
                }
                guard (200..<300).contains(status) else { throw RadarError("HTTP \(status)") }
                var data = Data()
                for try await byte in stream {
                    data.append(byte)
                    if data.count > 2_000_000 || (data.count % 8192 == 0 && Gate.now > end) {
                        throw RadarError("未完整读取响应")
                    }
                }
                return data
            } catch let e as URLError {
                if status == 0 { await Gate.shared.finish(platform, 0, retry: nil) }
                if e.code == .timedOut && attempt == 0 { continue }
                throw RadarError("无法连接平台，请检查网络")
            }
        }
        throw RadarError("同步超时")
    }
    func json(_ path: String, body: String? = nil) async throws -> JSON {
        let data = try await request(path, body: body)
        if let root = try? JSONSerialization.jsonObject(with: data) as? JSON { return root }
        let html = String(decoding: data, as: UTF8.self).lowercased()
        if html.hasPrefix("<") && ["login", "password", "统一身份认证"].contains(where: html.contains) {
            throw RadarError("登录已过期", expired: true)
        }
        throw RadarError("平台未返回有效数据")
    }
    func validate() async throws {
        switch platform {
        case .mooc: _ = try await moocPage(1, size: 1)
        case .yanhe: _ = try await yanhePage(1, size: 1).list("data")
        case .zy: _ = try await todos()
        case .cdc:
            let h = try await home()
            _ = try h.resolve(try await catalog())
        }
    }
}
