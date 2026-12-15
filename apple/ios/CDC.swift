import Foundation

// Treat Next.js records as JSON, not executable JavaScript.
struct Home {
    var rows: [JSON]
    var semester = "", uid = ""
    init(_ html: String) throws {
        let expression = try NSRegularExpression(
            pattern: #"self\.__next_f\.push\(\s*\[\s*1\s*,\s*("(?:[^"\\]|\\.)*")"#)
        var stream = ""
        for m in expression.matches(in: html, range: NSRange(html.startIndex..., in: html)) {
            guard let range = Range(m.range(at: 1), in: html) else { continue }
            stream += try JSONDecoder().decode(String.self, from: Data(html[range].utf8))
        }
        var items: [JSON]?
        var terms = [JSON]()
        var users = Set<String>()
        func walk(_ node: Any) {
            if let array = node as? [Any] { array.forEach(walk) }
            if let obj = node as? JSON {
                if let a = obj["todos"] as? [JSON] { items = a }
                if let a = obj["semestersOption"] as? [JSON] { terms = a }
                obj.values.forEach(walk)
            }
        }
        for line in stream.split(separator: "\n") {
            guard let colon = line.firstIndex(of: ":"),
                let node = try? JSONSerialization.jsonObject(with: Data(line[line.index(after: colon)...].utf8))
            else { continue }
            walk(node)
            if let a = node as? [Any], a.count > 3, let object = a[3] as? JSON {
                let state = object.obj("initialState")
                if state.present("auth") {
                    let id = state.obj("auth").string("userId")
                    users.insert(id.numericID && id == state.obj("global").obj("user").string("id") ? id : "")
                }
            }
        }
        guard let items else { throw RadarError("新版首页未返回待办") }
        rows = items
        let active = terms.filter { $0.flag("isActive") }
        if active.count == 1 { semester = active[0].string("value") }
        if users.count == 1 { uid = users.first ?? "" }
    }

    func resolve(_ catalog: [JSON]) throws -> ([Course], String, [Work]) {
        var current = ""
        let courses = try catalog.map { row in
            let sem = row.obj("semester")
            let code = sem.string("code")
            let id = row.string("id")
            var term = ""
            if code.range(of: "^[0-9]{4}-[0-9]+$", options: .regularExpression) != nil, let y = Int(code.prefix(4))
            {
                term = "\(y)-\(y+1)" + code.dropFirst(4)
            }
            if !semester.isEmpty && semester == sem.string("id") { current = term }
            if semester.isEmpty && term == Beijing.term,
                let start = Beijing.date.date(from: row.string("start_date")), start <= Date()
            {
                current = term
            }
            guard id.numericID && !row.string("name").isEmpty else { throw RadarError("新版课程字段异常") }
            return Course(
                source: .cdc, name: row.string("name"), term: term, school: row.obj("department").string("name"),
                remote: id, link: Client.courseLink(id))
        }
        if current.isEmpty { throw RadarError("未能确定新版学期") }
        return (courses, current, try tasks(courses))
    }

    func tasks(_ courses: [Course]) throws -> [Work] {
        var seen = Set<String>()
        return try rows.map { row in
            let cid = row.string("courseId")
            let id = row.string("id")
            guard let course = courses.first(where: { $0.remote == cid }), row.flag("isStudent"), id.numericID,
                let kind = Client.kind(row.string("type")), !row.string("title").isEmpty,
                seen.insert(cid + kind + id).inserted
            else { throw RadarError("新版待办字段异常或重复") }
            return Work(
                course: course.name, cid: cid, remote: id, title: row.string("title"), kind: kind,
                due: row.due("endTime"))
        }
    }
}

struct Inbox {
    var head = Set<String>(), scopes = Set<String>()
    var tasks = [Work]()
    var unknown = false
    static let types = [
        "activity_opened", "activity_expiring", "homework_opened_for_submission", "homework_submitted",
        "homework_redo", "course_homework_make_up", "homework_expiring", "exam_submit_started", "exam_expiring",
        "exam_make_up", "exam_submission_info", "questionnaire_remind",
    ]

    mutating func add(_ row: JSON, snapshot: Snapshot) {
        let p = row.obj("payload")
        let event = row.string("type")
        let cid = p.string("course_id")
        guard Self.types.contains(event), cid.numericID,
            let kind = Client.kind(event.hasPrefix("activity_") ? p.string("activity_type") : event)
        else { return }
        guard let c = snapshot.courses.first(where: { !$0.mooc && $0.remote == cid }) else {
            unknown = true
            return
        }
        if c.term != snapshot.term { return }
        scopes.insert(cid + ":" + kind)
        let prefix = kind == "作业" ? "homework" : kind == "测验" ? "exam" : "questionnaire"
        let id = p.string(prefix + "_id", "activity_id")
        guard id.numericID else { return }
        let title = p.string(prefix + "_title", "activity_title", "title").or("未命名任务")
        tasks.append(Work(course: c.name, cid: cid, remote: id, title: title, kind: kind, notice: true))
    }
}

extension Client {
    func home() async throws -> Home {
        try Home(String(decoding: try await request(platform.login), as: UTF8.self))
    }
    func catalog() async throws -> [JSON] {
        var all = [JSON]()
        var seen = Set<String>()
        var total = 0
        for page in 1...10 {
            let data = try await json(platform.check + "?page=\(page)&page_size=100")
            if page == 1 { total = data.int("total") }
            let rows = try data.list("courses")
            guard total > 0, data.int("total") == total, data.int("page") == page, !rows.isEmpty,
                rows.allSatisfy({ seen.insert($0.string("id")).inserted })
            else { break }
            all += rows
            if all.count == total { return all }
            if all.count > total || (data.present("pages") && page >= data.int("pages")) { break }
        }
        throw RadarError("新版课程分页未取全")
    }
    func messages(_ snapshot: Snapshot, quick: Bool) async throws -> Inbox {
        guard snapshot.uid.numericID else { throw RadarError("无法确认消息所属账号") }
        var result = Inbox()
        var offset = 0
        var total = 0
        var seen = Set<String>()
        for page in 0..<20 {
            let data = try await json(
                "/ntf/users/\(snapshot.uid)/notifications?limit=50&offset=\(offset)&additionalFields=total_count&removed=only_mobile&types="
                    + Inbox.types.joined(separator: "&types="))
            if page == 0 { total = data.int("total_count") }
            let rows = try data.list("notifications")
            guard data.present("total_count"), total == data.int("total_count"), rows.count <= 50,
                offset + rows.count <= total, !rows.isEmpty || total == offset
            else { break }
            var overlap = false
            for row in rows {
                let id = row.string("id")
                guard !id.isEmpty, seen.insert(id).inserted else { throw RadarError("消息重复") }
                if result.head.count < 50 { result.head.insert(id) }
                if quick && snapshot.head.contains(id) {
                    if !row.flag("top") { overlap = true }
                    continue
                }
                result.add(row, snapshot: snapshot)
            }
            offset += rows.count
            if overlap || offset == total { return result }
        }
        throw RadarError("消息未取全")
    }
}
