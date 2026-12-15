import Foundation

extension Client {
    func moocPage(_ page: Int, size: Int = 100) async throws -> [JSON] {
        guard !session.csrf.isEmpty else { throw RadarError("请进入 MOOC 课程页再确认") }
        let data = try await json(
            platform.check + "?csrfKey=" + session.csrf.encoded,
            body: "type=30&p=\(page)&psize=\(size)&courseType=1")
        guard let rows = data.obj("result")["result"] as? [JSON] else {
            throw RadarError("MOOC 课程列表不可用，请重新确认登录", expired: true)
        }
        return rows
    }
    func moocCourses() async throws -> ([Course], Set<String>) {
        var all = [Course]()
        var seen = Set<String>()
        var active = Set<String>()
        let now = Int(Date().timeIntervalSince1970 * 1000)
        for page in 1...20 {
            let rows = try await moocPage(page)
            for row in rows {
                let term = row.obj("termPanel")
                let school = row.obj("schoolPanel")
                let id = term.string("id")
                if !id.isEmpty && !seen.insert(id).inserted { continue }
                let start = term.int("startTime")
                let end = term.int("endTime")
                let days = [start, end].map {
                    Beijing.date.string(from: Date(timeIntervalSince1970: Double($0) / 1000))
                }
                if start > 0 && start <= now && end >= now && id.numericID { active.insert(id) }
                let path =
                    "/learn/\(school.string("shortName").encoded)-\(row.string("id").encoded)?tid=\(id.encoded)#/learn/content"
                all.append(
                    Course(
                        source: .mooc, name: row.string("name").or("未命名课程"),
                        term: start > 0 && end > 0 ? days.joined(separator: " — ") : "",
                        school: school.string("name"),
                        remote: id, link: platform.base + path))
            }
            if rows.count < 100 { return (all, active) }
        }
        throw RadarError("课程分页不完整")
    }
    func moocDetail(_ course: Course) async throws -> [Work] {
        let data = try await json(
            "/web/j/courseBean.getLastLearnedMocTermDto.rpc?csrfKey=" + session.csrf.encoded,
            body: "termId=" + course.remote
        ).obj("result")
        guard data["mocTermDto"] is JSON else { throw RadarError("课程详情不完整") }
        return Self.moocTasks(data, course: course)
    }
    static func moocTasks(_ root: JSON, course: Course) -> [Work] {
        let types = ["homeworks": "作业", "quizs": "测验", "quiz": "测验", "exams": "考试", "exam": "考试"]
        var tasks = [Work]()
        func walk(_ node: Any, _ parent: String, _ type: String) {
            if let a = node as? [Any] {
                for item in a { walk(item, parent, type) }
                return
            }
            guard let row = node as? JSON else { return }
            let name = row.string("name").or(parent)
            if row.int("deadline") > 0 {
                let time = Date(timeIntervalSince1970: Double(row.int("deadline")) / 1000)
                tasks.append(
                    Work(
                        mooc: true, course: course.name, cid: course.remote, remote: row.string("id"),
                        title: name, kind: type, due: Beijing.minute.string(from: time),
                        completed: row.int("usedTryCount") > 0 || row.present("userScore"),
                        detail: row.string("description", "content", "remark")))
            }
            for (key, value) in row { walk(value, name, types[key] ?? type) }
        }
        walk(root, "未命名任务", "其他")
        return tasks
    }
    func yanhePage(_ page: Int, size: Int = 100) async throws -> JSON {
        try await json(platform.check + "?nowpage=\(page)&per-page=\(size)").obj("params").obj("result")
    }
    func yanheCourses() async throws -> [Course] {
        var all = [Course]()
        for page in 1...50 {
            let data = try await yanhePage(page)
            let rows = try data.list("data")
            for row in rows {
                let info =
                    (try? JSONSerialization.jsonObject(with: Data(row.string("information").utf8)) as? JSON)
                    ?? row.obj("information")
                let id = row.string("zhiyuan_id").or(info.string("zhiyuan_id"))
                all.append(
                    Course(
                        source: .yanhe, name: row.string("Title").or("未命名课程"), term: row.string("TermName"),
                        school: row.string("KkxyName"), remote: id, link: Self.courseLink(id)))
            }
            if all.count >= data.int("total") { return all }
            if rows.isEmpty { break }
        }
        throw RadarError("延河课程分页不完整")
    }
    static func courseLink(_ id: String) -> String {
        id.numericID ? Platform.zy.base + "/course/" + id + "/content" : ""
    }
    static func kind(_ name: String) -> String? {
        if name.contains("homework") { return "作业" }
        if name.contains("exam") || name.contains("quiz") { return "测验" }
        return name.contains("questionnaire") ? "问卷" : nil
    }
    func todos() async throws -> [Work] {
        func find(_ data: JSON, depth: Int = 0) -> [JSON]? {
            guard depth < 12 else { return nil }
            for key in ["todo_list", "todos", "data", "result", "items", "list"] {
                if let rows = data[key] as? [JSON] { return rows }
                if let obj = data[key] as? JSON, let rows = find(obj, depth: depth + 1) { return rows }
            }
            return nil
        }
        guard let rows = find(try await json(platform.check)) else { throw RadarError("智园未返回待办列表") }
        return rows.compactMap { row in
            guard let kind = Self.kind(row.string("type").lowercased()) else { return nil }
            return Work(
                course: row.string("course_name", "course").or("智园课堂"), cid: row.string("course_id"),
                remote: row.string("id"), title: row.string("title", "name").or("未命名任务"), kind: kind,
                due: row.due("end_time", "deadline", "closed_time"),
                detail: row.string("description", "content", "summary"))
        }
    }
    static let categories = [
        ("homework-activities", "homework_activities", "作业"),
        ("exam-list", "exams", "测验"), ("questionnaire-list", "questionnaires", "问卷"),
    ]
    func history(_ course: Course, _ spec: (String, String, String)) async throws -> [Work] {
        let conditions = #"{"itemsSortBy":{"predicate":"module","reverse":false}}"#.encoded
        var all = [Work]()
        for page in 1...20 {
            let data = try await json(
                "/api/courses/\(course.remote)/\(spec.0)?conditions=\(conditions)&page=\(page)&page_size=100&reloadPage=true"
            )
            let rows = try data.list(spec.1)
            for row in rows {
                let title = row.string("title", "name")
                if title.isEmpty && row.string("id").isEmpty { continue }
                all.append(
                    Work(
                        course: course.name, cid: course.remote, remote: row.string("id"),
                        title: title.or("未命名任务"),
                        kind: spec.2, due: row.due("deadline", "end_time", "closed_time"),
                        completed: row.submitted,
                        detail: row.string("description", "content", "instruction", "remark")))
            }
            if rows.isEmpty || (data.present("pages") ? page >= data.int("pages") : rows.count < 100) {
                return all
            }
        }
        throw RadarError("任务分页未完成")
    }
}
