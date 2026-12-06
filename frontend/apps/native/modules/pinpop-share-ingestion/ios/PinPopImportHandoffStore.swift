import Darwin
import Foundation

/// The same source is compiled in the host module and copied into the share extension.
struct PinPopImportBinding: Codable, Equatable {
  enum State: String, Codable { case unknown = "UNKNOWN", anonymous = "ANONYMOUS", authenticated = "AUTHENTICATED" }
  let installationGeneration: String
  let bindingId: String
  let state: State
  let revision: Int

  var valid: Bool {
    PinPopImportHandoffStore.uuid(installationGeneration) && PinPopImportHandoffStore.uuid(bindingId)
      && revision > 0 && revision <= 9_007_199_254_740_991
  }
}

struct PinPopImportHandoff: Codable, Equatable {
  let handoffId: String
  let installationGeneration: String
  let senderBinding: String
  let senderState: PinPopImportBinding.State
  let revision: Int
  let createdAt: Int64
  let expiresAt: Int64
  let url: String

  func valid(for binding: PinPopImportBinding, now: Int64) -> Bool {
    PinPopImportHandoffStore.uuid(handoffId) && installationGeneration == binding.installationGeneration
      && senderBinding == binding.bindingId && revision == binding.revision && senderState != .unknown
      && createdAt > 0 && createdAt <= now && expiresAt > now && expiresAt - createdAt == 900_000
      && PinPopImportHandoffStore.validURL(url)
  }
}

struct PinPopImportHandoffStore {
  enum Failure: Error { case unavailable, invalid }
  enum Retention: String { case drop, keep, claimAnonymous }
  private struct Record: Codable {
    let schemaVersion: Int
    let binding: PinPopImportBinding
    let handoff: PinPopImportHandoff?
    let rejected: Bool?

    init(schemaVersion: Int, binding: PinPopImportBinding, handoff: PinPopImportHandoff?, rejected: Bool? = nil) {
      self.schemaVersion = schemaVersion
      self.binding = binding
      self.handoff = handoff
      self.rejected = rejected
    }

    init(from decoder: Decoder) throws {
      let fields = try decoder.container(keyedBy: CodingKeys.self)
      schemaVersion = try fields.decode(Int.self, forKey: .schemaVersion)
      binding = try fields.decode(PinPopImportBinding.self, forKey: .binding)
      do {
        handoff = try fields.decodeIfPresent(PinPopImportHandoff.self, forKey: .handoff)
      } catch {
        handoff = nil
        rejected = true
        return
      }
      rejected = try fields.decodeIfPresent(Bool.self, forKey: .rejected)
    }
  }

  private let root: URL
  private let maximumBytes = 8_192

  init(appGroup: String) throws {
    guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup)
    else { throw Failure.unavailable }
    self.init(root: container)
  }

  init(root: URL) { self.root = root }

  static func uuid(_ text: String) -> Bool {
    text.utf8.count == 36 && text.range(of: #"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$"#,
               options: .regularExpression) != nil
  }

  static func validURL(_ text: String) -> Bool {
    guard text.utf8.count <= 2_048,
          let parts = URLComponents(string: text), parts.scheme == "https", parts.user == nil,
          parts.password == nil, parts.port == nil || parts.port == 443,
          parts.query == nil, parts.fragment == nil, let host = parts.host?.lowercased(),
          !parts.percentEncodedPath.contains("%"), parts.percentEncodedHost?.contains("%") != true, !text.contains("\\")
    else { return false }
    let pattern: String
    switch host {
    case "naver.me": pattern = #"^/[A-Za-z0-9]{8}$"#
    case "map.naver.com": pattern = #"^/p/favorite/myPlace/folder/[0-9a-f]{32}$"#
    case "pages.map.naver.com": pattern = #"^/save-pages/pc/detail-list/[0-9a-f]{32}$"#
    default: return false
    }
    return parts.percentEncodedPath.range(of: pattern, options: .regularExpression) != nil
      && text.rangeOfCharacter(from: .whitespacesAndNewlines.union(.controlCharacters)) == nil
  }

  static func now() -> Int64 { Int64(Date().timeIntervalSince1970 * 1_000) }

  func binding() throws -> PinPopImportBinding? { try locked { try read(reportCorruption: true)?.binding } }

  func transition(from expected: PinPopImportBinding?, to next: PinPopImportBinding,
                  retaining retention: Retention, now: Int64 = Self.now()) throws -> Bool {
    guard next.valid else { throw Failure.invalid }
    return try locked {
      let current = try read()
      guard current?.binding == expected, next.revision > (expected?.revision ?? 0) else { return false }
      var kept: PinPopImportHandoff?
      var rejected: Bool?
      if let old = current, next.installationGeneration == old.binding.installationGeneration {
        let keep = retention == .keep && next.bindingId == old.binding.bindingId
        let claim = retention == .claimAnonymous && old.binding.state == .unknown
          && next.bindingId != old.binding.bindingId && next.state == .authenticated
        if keep || claim {
          rejected = old.rejected
          if rejected != true, let slot = old.handoff {
            if slot.valid(for: old.binding, now: now)
              && (old.binding.state == .unknown || slot.senderState == old.binding.state)
              && (!claim || slot.senderState == .anonymous) {
              kept = PinPopImportHandoff(handoffId: slot.handoffId, installationGeneration: next.installationGeneration,
                senderBinding: next.bindingId, senderState: claim ? .authenticated : slot.senderState,
                revision: next.revision, createdAt: slot.createdAt, expiresAt: slot.expiresAt, url: slot.url)
            } else {
              rejected = true
            }
          }
        }
      }
      try write(Record(schemaVersion: 1, binding: next, handoff: kept, rejected: rejected))
      return true
    }
  }

  func publish(url: String, now: Int64 = Self.now()) throws {
    guard Self.validURL(url), now > 0, now < Int64.max - 900_000 else { throw Failure.invalid }
    try locked {
      guard let current = try read(), current.binding.state != .unknown else { throw Failure.unavailable }
      let binding = current.binding
      let slot = PinPopImportHandoff(handoffId: UUID().uuidString.lowercased(),
        installationGeneration: binding.installationGeneration, senderBinding: binding.bindingId,
        senderState: binding.state, revision: binding.revision, createdAt: now, expiresAt: now + 900_000, url: url)
      try write(Record(schemaVersion: 1, binding: binding, handoff: slot))
    }
  }

  func peek(for expected: PinPopImportBinding, now: Int64 = Self.now()) throws -> PinPopImportHandoff? {
    try locked {
      guard expected.state == .authenticated, let current = try read(reportCorruption: true),
            current.handoff != nil || current.rejected == true else { return nil }
      guard current.binding == expected else { return nil }
      guard current.rejected != true, let slot = current.handoff,
            slot.valid(for: expected, now: now), slot.senderState == .authenticated else {
        try write(Record(schemaVersion: 1, binding: expected, handoff: nil))
        throw Failure.invalid
      }
      return slot
    }
  }

  func hasPending(for expected: PinPopImportBinding, now: Int64 = Self.now()) throws -> Bool {
    try locked {
      guard let current = try read(), current.binding == expected, expected.state != .unknown,
            let slot = current.handoff else { return false }
      guard slot.valid(for: expected, now: now), slot.senderState == expected.state else {
        try write(Record(schemaVersion: 1, binding: expected, handoff: nil, rejected: true))
        return false
      }
      return true
    }
  }

  /// Recheck the latest slot while holding the lock. An old acknowledgment can never remove a new share.
  func consume(_ handoffId: String, for expected: PinPopImportBinding, now: Int64 = Self.now()) throws -> Bool {
    try locked {
      guard let current = try read(), current.binding == expected, expected.state == .authenticated,
            let slot = current.handoff, slot.handoffId == handoffId else { return false }
      let valid = slot.valid(for: expected, now: now) && slot.senderState == .authenticated
      try write(Record(schemaVersion: 1, binding: expected, handoff: nil, rejected: valid ? nil : true))
      return valid
    }
  }

  private var recordURL: URL { root.appendingPathComponent("naver-import.v1.json") }

  private func read(reportCorruption: Bool = false) throws -> Record? {
    let data: Data
    do {
      let attributes = try FileManager.default.attributesOfItem(atPath: recordURL.path)
      guard attributes[.type] as? FileAttributeType == .typeRegular,
            let size = attributes[.size] as? NSNumber, size.intValue <= maximumBytes else {
        try FileManager.default.removeItem(at: recordURL)
        if reportCorruption { throw Failure.invalid }
        return nil
      }
      data = try Data(contentsOf: recordURL)
    } catch let error as CocoaError where error.code == .fileReadNoSuchFile || error.code == .fileNoSuchFile {
      return nil
    }
    guard data.count <= maximumBytes,
          let record = try? JSONDecoder().decode(Record.self, from: data),
          record.schemaVersion == 1, record.binding.valid else {
      try FileManager.default.removeItem(at: recordURL)
      if reportCorruption { throw Failure.invalid }
      return nil
    }
    return record
  }

  private func write(_ record: Record) throws {
    let data = try JSONEncoder().encode(record)
    guard data.count <= maximumBytes else { throw Failure.invalid }
    #if os(iOS)
    try data.write(to: recordURL, options: [.atomic, .completeFileProtection])
    #else
    try data.write(to: recordURL, options: [.atomic])
    #endif
    do {
      try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: recordURL.path)
      var url = recordURL
      var values = URLResourceValues()
      values.isExcludedFromBackup = true
      try url.setResourceValues(values)
    } catch {
      try? FileManager.default.removeItem(at: recordURL)
      throw error
    }
  }

  private func locked<T>(_ operation: () throws -> T) throws -> T {
    var lock = root.appendingPathComponent("naver-import.v1.lock")
    let descriptor = open(lock.path, O_CREAT | O_RDWR | O_NOFOLLOW, S_IRUSR | S_IWUSR)
    guard descriptor >= 0 else { throw Failure.unavailable }
    defer { close(descriptor) }
    let deadline = DispatchTime.now().uptimeNanoseconds + 250_000_000
    while flock(descriptor, LOCK_EX | LOCK_NB) != 0 {
      guard DispatchTime.now().uptimeNanoseconds < deadline else { throw Failure.unavailable }
      usleep(10_000)
    }
    defer { flock(descriptor, LOCK_UN) }
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try? lock.setResourceValues(values)
    return try operation()
  }
}
