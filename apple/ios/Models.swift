import Foundation

struct RadarError: LocalizedError {
    let message: String
    var expired = false
    init(_ text: String, expired: Bool = false) {
        message = text
        self.expired = expired
    }
    var errorDescription: String? { message }
}

enum Platform: String, Codable, CaseIterable, Identifiable {
    case mooc = "中国大学 MOOC"
    case cdc = "新版延河"
    case yanhe = "延河课堂"
    case zy = "智园课堂"
    var id: String { rawValue }
    var base: String {
        switch self {
        case .mooc: return "https://www.icourse163.org"
        case .cdc: return "https://zy-cdc.bit.edu.cn"
        case .yanhe: return "https://aita.yanhekt.cn"
        case .zy: return "https://zy-eclass.bit.edu.cn"
        }
    }
    var login: String {
        switch self {
        case .mooc: return "/home.htm#/home/course"
        case .yanhe: return "/workbenchAi?tenant_code=21"
        case .cdc: return "/zh-Hans/home"
        case .zy: return "/"
        }
    }
    var check: String {
        switch self {
        case .mooc: return "/web/j/learnerCourseRpcBean.getMyLearnedCoursePanelList.rpc"
        case .yanhe: return "/vlabpassportapi/v1/account-profile/course"
        case .cdc: return "/api/my-courses"
        case .zy: return "/api/todos?no-intercept=true"
        }
    }
}

struct Session: Codable {
    let cookie: String
    var home = ""
    var csrf = ""
    var agent = ""
    var identity = UUID()
}
typealias Sessions = [Platform: Session]

enum Beijing {
    static let zone = TimeZone(identifier: "Asia/Shanghai")!
    static var calendar: Calendar {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = zone
        return c
    }
    static func formatter(_ pattern: String) -> DateFormatter {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = zone
        f.dateFormat = pattern
        return f
    }
    static let minute = formatter("yyyy-MM-dd HH:mm")
    static let date = formatter("yyyy-MM-dd")
    static var today: String { date.string(from: Date()) }
    static var term: String {
        let parts = calendar.dateComponents([.year, .month], from: Date())
        let m = parts.month!
        let y = parts.year! - (m >= 8 ? 0 : 1)
        return "\(y)-\(y+1)-\((3...7).contains(m) ? 2 : 1)"
    }
    static func parse(_ value: String) -> Date? {
        let f = ISO8601DateFormatter()
        if let instant = f.date(from: value) { return instant }
        f.formatOptions.insert(.withFractionalSeconds)
        if let instant = f.date(from: value) { return instant }
        let plain = value.replacingOccurrences(of: "T", with: " ")
        return formatter("yyyy-MM-dd HH:mm:ss.SSS").date(from: plain)
            ?? formatter("yyyy-MM-dd HH:mm:ss").date(from: plain) ?? minute.date(from: plain)
    }
}

struct Course: Codable, Identifiable {
    var source: Platform
    var name: String
    var term = ""
    var school = ""
    var remote = ""
    var link = ""
    var id: String { [source.rawValue, remote, term, name, school].joined(separator: "|") }
    var mooc: Bool { source == .mooc }
}

struct Work: Codable, Identifiable {
    var mooc = false
    var course: String
    var cid: String
    var remote: String
    var title: String
    var kind: String
    var due = ""
    var completed = false
    var detail = ""
    var notice = false
    var manual = ""
    var marked = false
    var ignored = false
    var note = ""
    var priority = 3
    var platform: String { mooc ? "MOOC" : "智园课堂" }
    var id: String {
        let token = remote.isEmpty || cid.isEmpty ? "name:\(course)|\(title)" : remote
        return "\(platform)|\(cid)|\(kind)|\(token)"
    }
    var scope: String { mooc ? "MOOC:" + cid : cid + ":" + kind }
    var effective: String { manual.isEmpty ? due : manual }
    var done: Bool { completed || marked }
    var group: String {
        if ignored { return "已忽略" }
        if done { return "已完成" }
        if effective.isEmpty { return "待确认 · 无截止时间" }
        if String(effective.prefix(10)) < Beijing.today { return "已逾期" }
        return kind == "作业" ? "未完成 · 作业" : "未完成 · 测验与考试"
    }
    static func ordered(_ a: Work, _ b: Work) -> Bool {
        (a.priority, a.effective.isEmpty ? 1 : 0, a.effective, a.title) < (
            b.priority, b.effective.isEmpty ? 1 : 0, b.effective, b.title
        )
    }
}

struct Snapshot: Codable {
    var courses: [Course] = []
    var tasks: [Work] = []
    var updated: Date?
    var checked = Set<String>()
    var targets = Set<String>()
    var head = Set<String>()
    var feed = [String: String]()
    var weekly = "", daily = "", catalogDay = "", term = "", uid = "", termOption = ""
    var catalogSession: UUID?
    var problems: [String] = []
    var needsWeek: Bool {
        guard let d = Beijing.date.date(from: weekly) else { return true }
        let days = Beijing.calendar.dateComponents([.day], from: d, to: Date()).day ?? -1
        return !(0..<7).contains(days)
    }

    // An item missing from a feed is not evidence of submission. Only a complete
    // course/category response may retire a pending item.
    mutating func merge(_ rows: [Work], verified: Set<String>) -> [String] {
        var fresh = [String: Work]()
        var changes = [String]()
        for var row in rows {
            if let other = fresh[row.id] {
                if row.notice { continue }
                if row.due.isEmpty { row.due = other.due }
                if row.detail.isEmpty { row.detail = other.detail }
            }
            fresh[row.id] = row
        }
        for old in tasks {
            let reliable = verified.contains(old.scope)
            guard var row = fresh[old.id] else {
                if !reliable || old.done || old.ignored || old.notice || !old.manual.isEmpty {
                    fresh[old.id] = old
                }
                continue
            }
            if row.notice && !old.notice && (!reliable || old.done || old.ignored || !old.manual.isEmpty) {
                fresh[old.id] = old
                continue
            }
            if !old.ignored && !row.due.isEmpty && !old.remote.isEmpty && !old.cid.isEmpty {
                if !old.due.isEmpty && row.due != old.due {
                    let label =
                        row.due.prefix(10) == old.due.prefix(10) ? "时刻调整" : (row.due < old.due ? "提前" : "延后")
                    changes.append("\(label) · \(row.course) · \(row.title)\n\(old.due) → \(row.due)")
                } else if old.due.isEmpty && !old.manual.isEmpty && old.manual != row.due {
                    changes.append("\(row.title) · 保留手动时间 \(old.manual)，平台时间 \(row.due)")
                }
            }
            if !reliable {
                if row.due.isEmpty { row.due = old.due }
                row.completed = row.completed || old.completed
            }
            if row.detail.isEmpty { row.detail = old.detail }
            row.manual = old.manual
            row.marked = old.marked
            row.ignored = old.ignored
            row.priority = old.priority
            row.note = old.note
            fresh[row.id] = row
        }
        tasks = fresh.values.sorted(by: Work.ordered)
        return changes
    }
}

typealias JSON = [String: Any]
extension Dictionary where Key == String, Value == Any {
    func string(_ keys: String...) -> String {
        for k in keys {
            if let s = self[k] as? String { return s }
            if let n = self[k] as? NSNumber { return n.stringValue }
        }
        return ""
    }
    func obj(_ key: String) -> JSON { self[key] as? JSON ?? [:] }
    func list(_ key: String) throws -> [JSON] {
        guard let rows = self[key] as? [JSON] else { throw RadarError("响应缺少列表，请确认登录或稍后重试") }
        return rows
    }
    func int(_ key: String) -> Int { Int(string(key)) ?? 0 }
    func flag(_ key: String) -> Bool { ["true", "1"].contains(string(key).lowercased()) }
    func present(_ key: String) -> Bool { self[key] != nil && !(self[key] is NSNull) }
    func due(_ keys: String...) -> String {
        for k in keys {
            if let d = Beijing.parse(string(k)) { return Beijing.minute.string(from: d) }
        }
        return ""
    }
    var submitted: Bool {
        flag("submitted") || present("final_score") || present("user_submission")
            || ["submissionCount", "submission_count", "user_submit_count", "submit_count"].contains {
                int($0) > 0
            }
    }
}
extension String {
    var numericID: Bool { range(of: "^[1-9][0-9]*$", options: .regularExpression) != nil }
    var encoded: String { addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? "" }
    func or(_ fallback: String) -> String { isEmpty ? fallback : self }
}
