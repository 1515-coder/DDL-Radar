import Foundation

struct SyncResult {
    var snapshot: Snapshot
    var valid = Set<Platform>(), invalid = Set<Platform>()
    var rows = [Work](), verified = Set<String>()
    mutating func fail(_ p: Platform, _ error: Error, context: String = "") {
        if (error as? RadarError)?.expired == true {
            invalid.insert(p)
            valid.remove(p)
        }
        let text = (error as? RadarError)?.message ?? "读取失败，请检查网络或登录状态"
        if snapshot.problems.count < 15 { snapshot.problems.append(p.rawValue + context + "：" + text) }
    }
    mutating func finish(local: [Work]) -> [String] {
        snapshot.tasks = local
        if !valid.isEmpty { snapshot.updated = Date() }
        return snapshot.merge(rows, verified: verified)
    }
}

struct Sync {
    let old: Snapshot
    let sessions: Sessions
    let force: Bool
    var network = Client.transport
    var full: Bool { force || old.updated == nil || (sessions[.zy] != nil && old.needsWeek) }
    var quick: Bool { !full && old.daily == Beijing.today }
    var mode: String { full ? "完整" : quick ? "快速" : "深度" }

    func run(progress: @escaping @MainActor (String) -> Void) async -> SyncResult {
        let end = Gate.now + (full ? 180 : quick ? 30 : 90)
        var out = SyncResult(snapshot: old)
        out.snapshot.problems = []
        async let mooc = readMooc(end)
        var clients = [Platform: Client]()
        for (p, s) in sessions { clients[p] = Client(platform: p, session: s, end: end, network: network) }
        var legacy = [Work]()
        var feed = [Work]()
        var messagesOK = false
        if let zy = clients[.zy] {
            do {
                legacy = try await zy.todos()
                out.valid.insert(.zy)
            } catch { out.fail(.zy, error) }
        }
        if let cdc = clients[.cdc] {
            do {
                await progress("正在读取新版延河待办")
                let home = try await cdc.home()
                let cached = old.courses.filter { $0.source == .cdc }
                let ids = Set(cached.map(\.remote))
                let reuse =
                    quick && old.catalogDay == Beijing.today && old.catalogSession == cdc.session.identity
                    && !old.uid.isEmpty && old.uid == home.uid && !old.term.isEmpty && !cached.isEmpty
                    && (home.semester.isEmpty || home.semester == old.termOption)
                    && legacy.allSatisfy { $0.cid.isEmpty || ids.contains($0.cid) }
                if reuse, let rows = try? home.tasks(cached) {
                    feed = rows
                } else {
                    let (courses, term, rows) = try home.resolve(try await cdc.catalog())
                    out.snapshot.courses = old.courses.filter(\.mooc) + courses
                    out.snapshot.term = term
                    out.snapshot.termOption = home.semester
                    out.snapshot.catalogDay = Beijing.today
                    out.snapshot.catalogSession = cdc.session.identity
                    feed = rows
                }
                out.snapshot.uid = home.uid
                out.valid.insert(.cdc)
                await progress("正在核对聚合消息")
                do {
                    var inbox = try await cdc.messages(out.snapshot, quick: quick)
                    if reuse && inbox.unknown {
                        let (courses, term, rows) = try home.resolve(try await cdc.catalog())
                        out.snapshot.courses = old.courses.filter(\.mooc) + courses
                        out.snapshot.term = term
                        out.snapshot.termOption = home.semester
                        feed = rows
                        inbox = try await cdc.messages(out.snapshot, quick: quick)
                    }
                    out.snapshot.head = inbox.head
                    out.snapshot.targets.formUnion(inbox.scopes)
                    out.rows += inbox.tasks
                    messagesOK = true
                    if clients[.zy] == nil { out.snapshot.daily = Beijing.today }
                } catch { out.snapshot.problems.append("消息未取全，保留上次进度。") }
            } catch { out.fail(.cdc, error) }
        }
        if !out.valid.contains(.cdc), let client = clients[.yanhe] {
            do {
                let courses = try await client.yanheCourses()
                out.snapshot.courses = old.courses.filter(\.mooc) + courses
                let terms = courses.filter { !$0.remote.isEmpty }.map(\.term)
                out.snapshot.term = terms.contains(Beijing.term) ? Beijing.term : terms.max() ?? ""
                out.snapshot.catalogSession = nil
                out.valid.insert(.yanhe)
            } catch { out.fail(.yanhe, error) }
        }
        if out.valid.contains(.cdc) || out.valid.contains(.zy) {
            feed += legacy
            out.rows += feed
            out.snapshot.feed = Dictionary(feed.map { ($0.id, $0.due) }, uniquingKeysWith: { $1.or($0) })
            for t in feed where old.feed[t.id] != out.snapshot.feed[t.id] { out.snapshot.targets.insert(t.scope) }
            for t in old.tasks where old.feed[t.id] != nil && out.snapshot.feed[t.id] == nil {
                out.snapshot.targets.insert(t.scope)
            }
            if let client = clients[.zy], out.valid.contains(.zy), !out.valid.isDisjoint(with: [.cdc, .yanhe]) {
                await history(client, &out, messagesOK, progress)
            } else if force && clients[.zy] == nil {
                out.snapshot.problems.append("完整补查需要智园认证。")
            }
        }
        let part = await mooc
        if part.valid.contains(.mooc) {
            out.snapshot.courses = part.snapshot.courses + out.snapshot.courses.filter { !$0.mooc }
            out.verified.formUnion(part.verified)
            out.rows += part.rows
            out.valid.insert(.mooc)
        }
        out.invalid.formUnion(part.invalid)
        out.snapshot.problems += part.snapshot.problems
        return out
    }

    private func readMooc(_ end: Double) async -> SyncResult {
        var out = SyncResult(snapshot: Snapshot())
        guard let session = sessions[.mooc] else { return out }
        let client = Client(platform: .mooc, session: session, end: end, network: network)
        do {
            let (courses, active) = try await client.moocCourses()
            out.snapshot.courses = courses
            for c in courses where active.contains(c.remote) {
                do {
                    out.rows += try await client.moocDetail(c)
                    out.verified.insert("MOOC:" + c.remote)
                } catch {
                    out.fail(.mooc, error, context: "「\(c.name)」")
                    if !out.invalid.isEmpty { return out }
                    if Gate.now >= end { break }
                }
            }
            out.valid.insert(.mooc)
        } catch { out.fail(.mooc, error) }
        return out
    }

    private func history(
        _ client: Client, _ out: inout SyncResult, _ messagesOK: Bool,
        _ progress: @escaping @MainActor (String) -> Void
    ) async {
        var visited = Set<String>()
        var complete = true
        let courses = out.snapshot.courses.filter {
            !$0.mooc && $0.remote.numericID && $0.term == out.snapshot.term && visited.insert($0.remote).inserted
        }
        out.snapshot.checked.formIntersection(visited)
        if force { out.snapshot.checked.removeAll() }
        if !quick { for t in old.tasks where !t.mooc { out.snapshot.targets.insert(t.scope) } }
        for (index, course) in courses.enumerated() {
            let all = full || !out.snapshot.checked.contains(course.remote) || (!quick && !messagesOK)
            var ok = true
            for spec in Client.categories {
                let scope = course.remote + ":" + spec.2
                if !all && !out.snapshot.targets.contains(scope) { continue }
                await progress("核对课程 \(index+1)/\(courses.count) · \(spec.2)")
                do {
                    out.rows += try await client.history(course, spec)
                    out.verified.insert(scope)
                    out.snapshot.targets.remove(scope)
                } catch {
                    if error.localizedDescription == "HTTP 403" {
                        out.snapshot.targets.remove(scope)
                        continue
                    }
                    complete = false
                    ok = false
                    out.snapshot.checked.remove(course.remote)
                    out.fail(.zy, error, context: "「\(course.name)」" + spec.2)
                    if out.invalid.contains(.zy) || Gate.now >= client.end
                        || error.localizedDescription.contains("限流") || error.localizedDescription.contains("429")
                    {
                        return
                    }
                }
            }
            if ok { out.snapshot.checked.insert(course.remote) }
        }
        if complete && !courses.isEmpty {
            out.snapshot.daily = Beijing.today
            if full { out.snapshot.weekly = Beijing.today }
        }
    }
}
