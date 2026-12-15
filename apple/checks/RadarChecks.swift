import SwiftUI
import XCTest

@testable import DDLRadar

final class RadarChecks: XCTestCase {
    let sample = Work(course: "实验", cid: "7", remote: "3", title: "报告", kind: "作业")
    func testEncryptedSession() throws {
        var state = Local()
        try state.store(Access(sessions: [.mooc: Session(cookie: "fixture")]))
        try state.changePassword(from: "", to: "测试")
        XCTAssertThrowsError(try state.access("wrong"))
        XCTAssertEqual(try state.access("测试").sessions[.mooc]?.cookie, "fixture")
        try state.changePassword(from: "测试", to: "")
        XCTAssertFalse(state.locked)
        XCTAssertEqual(try state.access("").sessions[.mooc]?.cookie, "fixture")
    }
    func testPasswordResetRetainsHistory() throws {
        var state = Local()
        state.snapshot.tasks = [sample]
        try state.changePassword(from: "", to: "仅供测试")
        state.salt = nil
        state.credentials = nil
        state.platforms = []
        XCTAssertTrue(try state.access("").sessions.isEmpty)
        XCTAssertEqual(state.snapshot.tasks.first?.id, sample.id)
    }
    func testNoInferredDeadlineAndZeroScore() {
        let item: JSON = ["deadline": NSNull(), "description": "12月2日前交", "final_score": 0]
        XCTAssertTrue(item.submitted)
        XCTAssertEqual(item.due("deadline", "description"), "")
        for key in ["submissionCount", "submission_count", "user_submit_count", "submit_count"] {
            XCTAssertTrue([key: 1 as Any].submitted)
        }
        let data: JSON = ["deadline": "bad", "end_time": "2026-12-20T01:00:00Z"]
        XCTAssertEqual(data.due("deadline", "end_time"), "2026-12-20 09:00")
    }
    func testMoocParsing() throws {
        let course = Course(source: .mooc, name: "课程", remote: "8")
        let data: JSON = [
            "mocTermDto": ["homeworks": [["name": "实验", "deadline": 1_800_000_000_000, "userScore": 0, "id": 3]]]
        ]
        let work = try XCTUnwrap(Client.moocTasks(data, course: course).first)
        XCTAssertTrue(work.completed)
        XCTAssertEqual(work.kind, "作业")
        XCTAssertEqual(work.remote, "3")
    }
    func testCDC() throws {
        let first =
            #"1:{"semestersOption":[{"value":12,"isActive":true}],"todos":[{"id":3,"courseId":7,"title":"12月1日前","type":"homework","isStudent":true}]}"#
        let last = #"2:[0,0,0,{"initialState":{"auth":{"userId":9},"global":{"user":{"id":9}}}}]"#
        let stream = first + "\n" + last
        let html = try [String(stream.prefix(29)), String(stream.dropFirst(29))].map {
            "self.__next_f.push([1," + String(decoding: try JSONEncoder().encode($0), as: UTF8.self) + "])"
        }.joined()
        let home = try Home(html)
        let result = try home.resolve([["id": 7, "name": "实验", "semester": ["code": "2026-1", "id": 12] as JSON]])
        XCTAssertEqual(result.1, "2026-2027-1")
        XCTAssertEqual(result.2.first?.due, "")
        XCTAssertEqual(home.uid, "9")
        XCTAssertThrowsError(try Home("<html>login</html>"))
        XCTAssertThrowsError(try home.resolve([]))
    }
    func testMessageAndManualDeadline() {
        var previous = Snapshot()
        previous.courses = [Course(source: .cdc, name: "实验", term: "T", remote: "7")]
        previous.term = "T"
        var inbox = Inbox()
        inbox.add(
            [
                "type": "activity_expiring",
                "payload": [
                    "course_id": 7, "activity_type": "homework", "activity_id": 3,
                    "end_time": "2026-12-01T00:00:00Z",
                ] as JSON,
            ], snapshot: previous)
        XCTAssertEqual(inbox.tasks.first?.due, "")
        XCTAssertEqual(inbox.scopes, ["7:作业"])
        previous.tasks = inbox.tasks
        previous.tasks[0].manual = "2026-12-01 10:00"
        previous.tasks[0].priority = 1
        previous.tasks[0].note = "带草稿"
        var updated = sample
        updated.due = "2026-12-01 11:00"
        XCTAssertEqual(previous.merge([updated], verified: [sample.scope]).count, 1)
        XCTAssertEqual(previous.tasks.first?.effective, "2026-12-01 10:00")
        XCTAssertEqual(previous.tasks.first?.priority, 1)
        XCTAssertEqual(previous.tasks.first?.note, "带草稿")
        XCTAssertEqual(previous.tasks.first?.notice, false)
    }
    func testPartialAndCompleted() {
        var state = Snapshot()
        var dated = sample
        dated.due = "2026-01-01 02:00"
        dated.detail = "要求"
        var done = sample
        done.completed = true
        _ = state.merge([dated, done], verified: [sample.scope])
        XCTAssertEqual(state.tasks.count, 1)
        XCTAssertEqual(state.tasks.first?.due, dated.due)
        XCTAssertEqual(state.tasks.first?.detail, dated.detail)
        _ = state.merge([sample], verified: [])
        XCTAssertTrue(state.tasks[0].done)
        _ = state.merge([], verified: [sample.scope])
        XCTAssertEqual(state.tasks.count, 1)
        state.tasks = [sample]
        _ = state.merge([], verified: [])
        XCTAssertEqual(state.tasks.count, 1)
        _ = state.merge([], verified: [sample.scope])
        XCTAssertTrue(state.tasks.isEmpty)
    }
    func testMaterialPermissions() throws {
        let files: [JSON] = [
            ["reference_id": "good", "allow_download": true], ["reference_id": "no"],
            ["reference_id": "../bad", "allow_download": true],
            ["reference_id": "gone", "deleted": true, "origin_allow_download": true],
        ]
        let data: JSON = ["activities": [["uploads": files]]]
        XCTAssertEqual(try Material.parse(data, course: "测试").map(\.id), ["good"])
        XCTAssertFalse(Material.safe("../x/y").contains("/"))
    }
    @MainActor func testAppBootAndSyncSelection() throws {
        let store = Store()
        store.start(automatic: false)
        XCTAssertTrue(store.ready, store.message)
        var prefs = Local()
        prefs.platforms = [.zy, .cdc, .mooc]
        prefs.mooc = false
        XCTAssertEqual(prefs.selected, [.zy, .cdc])
        prefs.yanhe = false
        XCTAssertTrue(prefs.selected.isEmpty)
    }
}

extension RadarChecks {
    @MainActor func testPopulatedScreens() async throws {
        let store = Store()
        let due = Beijing.today + " 23:59"
        let data = [
            Work(
                mooc: true, course: "高等数学", cid: "8", remote: "1", title: "第六章 · 定积分练习", kind: "作业", due: due,
                priority: 0),
            Work(course: "计算机网络", cid: "15", remote: "3", title: "实验二：网络层", kind: "作业", due: due, priority: 2),
            Work(course: "工程力学", cid: "23", remote: "5", title: "随堂测验", kind: "测验", due: due, priority: 1),
            Work(course: "大学英语", cid: "9", remote: "9", title: "课程反馈", kind: "问卷", notice: true),
        ]
        store.local.snapshot = Snapshot(tasks: data, updated: Date())
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.first as? UIWindowScene)
        let window = UIWindow(windowScene: scene)
        defer { window.isHidden = true }
        for (name, view) in [
            ("待办", AnyView(WorkList())), ("日历", AnyView(MonthView())), ("任务详情", AnyView(Editor(id: data[0].id))),
        ] {
            let host = UIHostingController(
                rootView: Area(title: name) { view }.environmentObject(store).tint(.radar))
            window.rootViewController = host
            window.isHidden = false
            try await Task.sleep(for: .milliseconds(400))
            let img = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
                XCTAssertTrue(window.drawHierarchy(in: window.bounds, afterScreenUpdates: true))
            }
            let shot = XCTAttachment(image: img)
            shot.name = name
            shot.lifetime = .keepAlways
            add(shot)
        }
    }
}

// Intercept every request in this session; never contact a teaching platform.
private final class SampleResponses: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let url = request.url!
        let body: String
        switch url.path {
        case Platform.mooc.check:
            client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
            return
        case Platform.cdc.login:
            body = "<html>missing data</html>"
        case Platform.yanhe.check:
            body =
                #"{"params":{"result":{"total":1,"data":[{"Title":"实验","TermName":"2026-2027-1","information":{"zhiyuan_id":7}}]}}}"#
        case "/api/todos":
            body =
                #"{"todos":[{"id":3,"course_id":7,"course_name":"实验","title":"报告","type":"homework","deadline":"2026-12-15T01:00:00Z"}]}"#
        case "/api/courses/7/homework-activities":
            body = #"{"homework_activities":[{"id":3,"title":"报告","submissionCount":1}]}"#
        case "/api/courses/7/exam-list": body = #"{"exams":[]}"#
        case "/api/courses/7/questionnaire-list": body = #"{"questionnaires":[]}"#
        default:
            XCTFail("未预期的路径")
            body = "{}"
        }
        let response = HTTPURLResponse(
            url: url, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

extension RadarChecks {
    func testSyncUsesLegacyAndKeepsOfflineMooc() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [SampleResponses.self]
        let network = URLSession(configuration: config)
        defer { network.invalidateAndCancel() }
        var prior = Snapshot()
        prior.courses = [Course(source: .mooc, name: "数学", remote: "99")]
        prior.tasks = [Work(mooc: true, course: "数学", cid: "99", remote: "1", title: "作业一", kind: "作业")]
        let sessions = Sessions(
            uniqueKeysWithValues: Platform.allCases.map { ($0, Session(cookie: "", csrf: "test")) })
        let job = Sync(old: prior, sessions: sessions, force: true, network: network)
        var result = await job.run { _ in }
        _ = result.finish(local: prior.tasks)
        XCTAssertEqual(result.valid, [.yanhe, .zy])
        XCTAssertEqual(result.invalid, [])
        XCTAssertEqual(result.snapshot.courses.count, 2)
        XCTAssertEqual(result.snapshot.tasks.count, 2)
        let task = try XCTUnwrap(result.snapshot.tasks.first(where: { !$0.mooc }))
        XCTAssertTrue(task.completed)
        XCTAssertEqual(task.due, "2026-12-15 09:00")
        XCTAssertEqual(result.snapshot.weekly, Beijing.today)
        XCTAssertEqual(result.snapshot.tasks.first(where: \.mooc)?.id, prior.tasks[0].id)
    }
}
