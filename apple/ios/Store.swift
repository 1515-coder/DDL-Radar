import CommonCrypto
import CryptoKit
import Security
import SwiftUI

enum Vault {
    static func deviceKey() throws -> SymmetricKey {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: Bundle.main.bundleIdentifier ?? "cn.ddlradar.ios",
            kSecAttrAccount as String: "local-v1",
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(
            query.merging([kSecReturnData as String: true]) { $1 } as CFDictionary, &item)
        if status == errSecSuccess, let data = item as? Data, data.count == 32 { return SymmetricKey(data: data) }
        if status == errSecItemNotFound {
            let key = SymmetricKey(size: .bits256)
            var insert = query
            insert[kSecValueData as String] = key.withUnsafeBytes { Data($0) }
            insert[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            if SecItemAdd(insert as CFDictionary, nil) == errSecSuccess { return key }
        }
        throw RadarError("无法访问本机钥匙串，请解锁设备后重试")
    }
    static func derive(_ password: String, _ salt: Data) throws -> SymmetricKey {
        var bytes = [UInt8](repeating: 0, count: 32)
        let result = salt.withUnsafeBytes { s in
            password.withCString { p in
                CCKeyDerivationPBKDF(
                    CCPBKDFAlgorithm(kCCPBKDF2), p, password.utf8.count,
                    s.bindMemory(to: UInt8.self).baseAddress, salt.count,
                    CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), 600_000, &bytes, 32)
            }
        }
        guard result == kCCSuccess else { throw RadarError("无法设置同步密码") }
        return SymmetricKey(data: bytes)
    }
    static func write(_ state: Local, key: SymmetricKey) throws {
        let data = try AES.GCM.seal(JSONEncoder().encode(state), using: key).combined!
        var folder = URL.applicationSupportDirectory.appending(path: "Radar", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var flags = URLResourceValues()
        flags.isExcludedFromBackup = true
        try folder.setResourceValues(flags)
        try data.write(to: folder.appending(path: "local.dat"), options: [.atomic, .completeFileProtection])
    }
    static func read(key: SymmetricKey) throws -> Local {
        let file = URL.applicationSupportDirectory.appending(path: "Radar/local.dat")
        if !FileManager.default.fileExists(atPath: file.path) { return Local() }
        let box = try AES.GCM.SealedBox(combined: Data(contentsOf: file))
        return try JSONDecoder().decode(Local.self, from: AES.GCM.open(box, using: key))
    }
}

struct Access {
    var sessions: Sessions
    var key: SymmetricKey?
}
struct Local: Codable {
    var snapshot = Snapshot()
    var mooc = true, yanhe = true, automatic = true, reminder = false
    var name = "本地账户"
    var avatar: Data?
    var grouping = 0
    var platforms = Set<Platform>()
    var salt: Data?
    var credentials: Data?
    var locked: Bool { salt != nil }
    var selected: Set<Platform> { platforms.filter { $0 == .mooc ? mooc : yanhe } }

    func access(_ password: String) throws -> Access {
        let key = try salt.map { try Vault.derive(password, $0) }
        var data = credentials ?? Data()
        if let key {
            do { data = try AES.GCM.open(AES.GCM.SealedBox(combined: data), using: key) } catch {
                throw RadarError("同步密码不正确")
            }
        }
        return Access(sessions: data.isEmpty ? [:] : try JSONDecoder().decode(Sessions.self, from: data), key: key)
    }
    mutating func store(_ access: Access) throws {
        guard locked == (access.key != nil) else { throw RadarError("请重新验证同步密码") }
        let data = try JSONEncoder().encode(access.sessions)
        credentials = try access.key.map { try AES.GCM.seal(data, using: $0).combined! } ?? data
        platforms = Set(access.sessions.keys)
    }
    mutating func changePassword(from: String, to: String) throws {
        var access = try access(from)
        let newSalt = to.isEmpty ? nil : SymmetricKey(size: .bits128).withUnsafeBytes { Data($0) }
        access.key = try newSalt.map { try Vault.derive(to, $0) }
        salt = newSalt
        try store(access)
    }
}

struct Panel: Identifiable {
    let id = UUID()
    let access: Access
    var login: Platform?
    var course: Course?
}

@MainActor final class Store: ObservableObject {
    @Published var local = Local()
    @Published var verified = Set<Platform>()
    @Published var progress = ""
    @Published var message = ""
    @Published var ask = false
    @Published var panel: Panel?
    @Published var ready = false
    private var operation: ((Access) -> Void)?
    private var key: SymmetricKey?
    private var reminded = false
    var busy: Bool { !progress.isEmpty || !ready }
    var snapshot: Snapshot { local.snapshot }

    func start(automatic: Bool = true) {
        guard !ready else { return }
        do {
            let device = try Vault.deviceKey()
            local = try Vault.read(key: device)
            key = device
            ready = true
            if automatic && local.automatic && !local.locked && !local.selected.isEmpty {
                sync()
            } else {
                reminder()
            }
        } catch { message = "本地数据暂时无法打开，请解锁设备后重启。原文件已保留。" }
    }
    func commit(_ change: (inout Local) throws -> Void) throws {
        guard let key else { throw RadarError("本地数据未解锁") }
        var next = local
        try change(&next)
        try Vault.write(next, key: key)
        local = next
    }
    func update(_ change: (inout Local) throws -> Void) {
        do { try commit(change) } catch { message = error.localizedDescription }
    }
    func binding<T>(_ path: WritableKeyPath<Local, T>) -> Binding<T> {
        Binding(get: { self.local[keyPath: path] }, set: { value in self.update { $0[keyPath: path] = value } })
    }
    func authorize(_ action: @escaping (Access) -> Void) {
        guard !busy else { return }
        operation = action
        if local.locked { ask = true } else { unlock("") }
    }
    func cancelAuthorization() { operation = nil }
    func unlock(_ password: String) {
        let data = local
        let action = operation
        operation = nil
        progress = "正在验证"
        Task {
            do {
                let access = try await Task.detached { try data.access(password) }.value
                progress = ""
                action?(access)
            } catch {
                progress = ""
                message = error.localizedDescription
            }
        }
    }
    func clear(_ platform: Platform) {
        authorize { access in
            var access = access
            let clearing: Set<Platform> = platform == .yanhe ? [.yanhe, .cdc, .zy] : [platform]
            for p in clearing { access.sessions[p] = nil }
            self.update { try $0.store(access) }
            self.verified.subtract(clearing)
        }
    }
    func materials(_ course: Course? = nil) {
        authorize { access in
            guard access.sessions[.zy] != nil else {
                self.message = "请先在平台登录与同步中认证智园课堂。"
                return
            }
            self.panel = Panel(access: access, course: course)
        }
    }
    func sync(_ force: Bool = false) {
        guard !local.selected.isEmpty else {
            message = "请先登录并勾选要同步的平台。"
            return
        }
        authorize { access in
            let job = Sync(
                old: self.snapshot, sessions: access.sessions.filter { self.local.selected.contains($0.key) },
                force: force)
            self.progress = job.mode + "同步 · 正在读取课程和待办"
            Task {
                var output = await job.run { self.progress = job.mode + "同步 · " + $0 }
                let changes = output.finish(local: self.snapshot.tasks)
                var access = access
                for p in output.invalid { access.sessions[p] = nil }
                self.verified.subtract(job.sessions.keys)
                self.verified.formUnion(output.valid)
                self.progress = ""
                self.update {
                    $0.snapshot = output.snapshot
                    if !output.invalid.isEmpty { try $0.store(access) }
                }
                if output.valid.isEmpty {
                    self.message = output.snapshot.problems.joined(separator: "\n").or("同步未完成，已保留历史任务。")
                } else if !changes.isEmpty {
                    self.message = changes.joined(separator: "\n\n")
                }
                self.reminder()
            }
        }
    }
    func reminder() {
        guard local.reminder && !reminded else { return }
        let now = Date()
        let upcoming = snapshot.tasks.filter {
            guard !$0.done && !$0.ignored, let due = Beijing.minute.date(from: $0.effective) else { return false }
            return (0...172800).contains(due.timeIntervalSince(now))
        }.sorted { $0.effective < $1.effective }
        if !upcoming.isEmpty {
            reminded = true
            if !message.isEmpty { message += "\n\n" }
            message +=
                "48 小时内截止\n" + upcoming.prefix(8).map { "\($0.effective) · \($0.title)" }.joined(separator: "\n")
        }
    }
}
