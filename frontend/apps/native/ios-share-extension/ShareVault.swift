import CryptoKit
import Darwin
import Foundation
import Security

struct ShareLedgerEntry: Codable, Equatable {
  let grantGeneration: Int64
  let keyedUrlDigest: String
  let clientRequestId: UUID
  let createdAt: Date
  let profile: ShareIngestionProfile?
  let completionPolicy: ShareCompletionPolicy?
  let sourceContract: ShareSourceContract?

  init(grantGeneration: Int64, keyedUrlDigest: String, clientRequestId: UUID,
       createdAt: Date, profile: ShareIngestionProfile? = nil, completionPolicy: ShareCompletionPolicy? = nil,
       sourceContract: ShareSourceContract? = nil) {
    self.grantGeneration = grantGeneration
    self.keyedUrlDigest = keyedUrlDigest
    self.clientRequestId = clientRequestId
    self.createdAt = createdAt
    self.profile = profile
    self.completionPolicy = completionPolicy
    self.sourceContract = sourceContract
  }
}

struct ShareLedgerSelection {
  let entries: [ShareLedgerEntry]
  let requestId: UUID
  let inserted: Bool
  let replaysUnscoped: Bool
  let completionPolicy: ShareCompletionPolicy?
  let sourceContract: ShareSourceContract?
  init(entries: [ShareLedgerEntry], requestId: UUID, inserted: Bool, replaysUnscoped: Bool, completionPolicy: ShareCompletionPolicy? = nil,
       sourceContract: ShareSourceContract? = nil) {
    self.entries = entries; self.requestId = requestId; self.inserted = inserted
    self.replaysUnscoped = replaysUnscoped; self.completionPolicy = completionPolicy
    self.sourceContract = sourceContract
  }
}

enum ShareLedgerContract {
  static func prepare(
    entries: [ShareLedgerEntry], url: URL, grant: ShareGrantEnvelope,
    profile: ShareIngestionProfile = .legacy, sourceContract: ShareSourceContract? = nil, now: Date,
    newRequestId: @autoclosure () -> UUID = UUID(), allowNew: Bool = true, submittedURL: String? = nil
  ) throws -> ShareLedgerSelection {
    let (current, keyed) = try active(entries: entries, submittedURL: submittedURL ?? url.absoluteString, grant: grant, now: now)
    if let replay = current.first(where: { $0.keyedUrlDigest == keyed && $0.profile == profile && $0.sourceContract == sourceContract }) {
      return ShareLedgerSelection(entries: current, requestId: replay.clientRequestId,
                                  inserted: false, replaysUnscoped: false, completionPolicy: replay.completionPolicy,
                                  sourceContract: replay.sourceContract)
    }
    guard allowNew else { throw ShareContractError.noPendingYoutubeShare }
    // An old entry may already have been accepted. Replay it before considering a new key.
    if sourceContract == nil,
       let replay = current.first(where: { $0.keyedUrlDigest == keyed && $0.profile == nil && $0.sourceContract == nil }) {
      return ShareLedgerSelection(entries: current, requestId: replay.clientRequestId,
                                  inserted: false, replaysUnscoped: true)
    }
    return try append(to: current, keyed: keyed, grant: grant, profile: profile,
                      now: now, requestId: newRequestId(), completionPolicy: profile == .naver ? .hybrid : nil,
                      sourceContract: sourceContract)
  }

  static func afterConfirmedConflict(
    entries: [ShareLedgerEntry], url: URL, grant: ShareGrantEnvelope,
    profile: ShareIngestionProfile, originalRequestId: UUID, now: Date,
    newRequestId: @autoclosure () -> UUID = UUID()
  ) throws -> ShareLedgerSelection {
    let (current, keyed) = try active(entries: entries, submittedURL: url.absoluteString, grant: grant, now: now)
    guard current.contains(where: {
      $0.keyedUrlDigest == keyed && $0.profile == nil && $0.clientRequestId == originalRequestId
    }) else { throw ShareContractError.unavailable }
    // The vault lock serializes migrations; a concurrent extension reuses this entry.
    if let replay = current.first(where: { $0.keyedUrlDigest == keyed && $0.profile == profile && $0.sourceContract == nil }) {
      return ShareLedgerSelection(entries: current, requestId: replay.clientRequestId,
                                  inserted: false, replaysUnscoped: false, completionPolicy: replay.completionPolicy)
    }
    return try append(to: current, keyed: keyed, grant: grant, profile: profile,
                      now: now, requestId: newRequestId())
  }

  private static func active(
    entries: [ShareLedgerEntry], submittedURL: String, grant: ShareGrantEnvelope, now: Date
  ) throws -> ([ShareLedgerEntry], String) {
    guard entries.count <= 8,
          let keyData = Data(base64URLEncoded: grant.ledgerHmacKey), keyData.count == 32
    else { throw ShareContractError.unavailable }
    // Keep the existing URL HMAC so pre-profile entries remain identifiable.
    let digest = HMAC<SHA256>.authenticationCode(
      for: Data(submittedURL.utf8), using: SymmetricKey(data: keyData)
    )
    let current = entries.filter {
      let age = now.timeIntervalSince($0.createdAt)
      return age >= 0 && age < 15 * 60 && $0.grantGeneration == grant.generation
    }
    return (current, Data(digest).base64URLEncodedString())
  }

  private static func append(
    to entries: [ShareLedgerEntry], keyed: String, grant: ShareGrantEnvelope,
    profile: ShareIngestionProfile, now: Date, requestId: UUID, completionPolicy: ShareCompletionPolicy? = nil,
    sourceContract: ShareSourceContract? = nil
  ) throws -> ShareLedgerSelection {
    guard entries.count < 8 else { throw ShareContractError.ledgerFull }
    let entry = ShareLedgerEntry(grantGeneration: grant.generation, keyedUrlDigest: keyed,
                                clientRequestId: requestId, createdAt: now, profile: profile, completionPolicy: completionPolicy,
                                sourceContract: sourceContract)
    return ShareLedgerSelection(entries: entries + [entry], requestId: requestId,
                                inserted: true, replaysUnscoped: false, completionPolicy: completionPolicy,
                                sourceContract: sourceContract)
  }
}

final class ShareVault {
  private let accessGroup: String
  private let appGroup: String
  private let service = "com.pinpop.share-ingestion.v1"

  init(accessGroup: String, appGroup: String) {
    self.accessGroup = accessGroup
    self.appGroup = appGroup
  }

  struct Submission: Sendable {
    let grant: ShareGrantEnvelope
    let clientRequestId: UUID
    let replaysUnscoped: Bool
    let completionPolicy: ShareCompletionPolicy?
    let sourceContract: ShareSourceContract?
    init(grant: ShareGrantEnvelope, clientRequestId: UUID, replaysUnscoped: Bool, completionPolicy: ShareCompletionPolicy? = nil,
         sourceContract: ShareSourceContract? = nil) {
      self.grant = grant; self.clientRequestId = clientRequestId
      self.replaysUnscoped = replaysUnscoped; self.completionPolicy = completionPolicy
      self.sourceContract = sourceContract
    }
  }

  func prepare(url: URL, profile: ShareIngestionProfile, sourceContract: ShareSourceContract? = nil,
               now: Date, allowNew: Bool = true, submittedURL: String? = nil) throws -> Submission {
    try withLock {
      let currentGrant = try validGrantUnlocked(now: now)
      let selection = try ShareLedgerContract.prepare(
        entries: ledgerUnlocked(), url: url, grant: currentGrant, profile: profile,
        sourceContract: sourceContract, now: now, allowNew: allowNew, submittedURL: submittedURL
      )
      if selection.inserted { try writeLedger(selection.entries) }
      return Submission(grant: currentGrant, clientRequestId: selection.requestId,
                        replaysUnscoped: selection.replaysUnscoped, completionPolicy: selection.completionPolicy,
                        sourceContract: selection.sourceContract)
    }
  }

  func afterConfirmedConflict(
    url: URL, profile: ShareIngestionProfile, original: Submission, now: Date
  ) throws -> Submission {
    try withLock {
      let currentGrant = try validGrantUnlocked(now: now)
      guard original.replaysUnscoped, currentGrant == original.grant
      else { throw ShareContractError.unavailable }
      let selection = try ShareLedgerContract.afterConfirmedConflict(
        entries: ledgerUnlocked(), url: url, grant: currentGrant, profile: profile,
        originalRequestId: original.clientRequestId, now: now
      )
      if selection.inserted { try writeLedger(selection.entries) }
      return Submission(grant: currentGrant, clientRequestId: selection.requestId,
                        replaysUnscoped: false, completionPolicy: selection.completionPolicy)
    }
  }

  private func validGrantUnlocked(now: Date) throws -> ShareGrantEnvelope {
    let currentMarker: UUID
    do { currentMarker = try markerUnlocked() } catch { throw ShareContractError.grantUnavailable }
    let currentGrant: ShareGrantEnvelope
    do {
      currentGrant = try grantUnlocked()
    } catch {
      delete(account: "grant")
      delete(account: "ledger")
      throw ShareContractError.grantUnavailable
    }
    do {
      try currentGrant.validate(now: now, marker: currentMarker)
      return currentGrant
    } catch {
      // An intact grant that only expired stays: the host app renews it from its generation.
      if (try? currentGrant.validate(now: .distantPast, marker: currentMarker)) == nil {
        delete(account: "grant")
        delete(account: "ledger")
      }
      throw ShareContractError.grantUnavailable
    }
  }

  func marker() throws -> UUID {
    try withLock { try markerUnlocked() }
  }

  private func markerUnlocked() throws -> UUID {
    guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup) else {
      throw ShareContractError.unavailable
    }
    let markerURL = container.appendingPathComponent("installation-generation", isDirectory: false)
    let values = try markerURL.resourceValues(forKeys: [.isExcludedFromBackupKey])
    guard values.isExcludedFromBackup == true,
          let text = try? String(contentsOf: markerURL, encoding: .utf8),
          let value = UUID(uuidString: text), value.uuidString.lowercased() == text
    else { throw ShareContractError.unavailable }
    return value
  }

  func grant() throws -> ShareGrantEnvelope {
    try withLock { try grantUnlocked() }
  }

  private func grantUnlocked() throws -> ShareGrantEnvelope {
    let data = try read(account: "grant")
    let decoder = JSONDecoder()
    decoder.dateDecodingStrategy = .custom { decoder in
      let value = try decoder.singleValueContainer().decode(String.self)
      guard value.range(
        of: #"^\d{4}-(0[1-9]|1[0-2])-([0-2]\d|3[01])T([01]\d|2[0-3]):[0-5]\d:[0-5]\d(\.\d{1,6})?Z$"#,
        options: .regularExpression
      ) != nil else { throw ShareContractError.unavailable }
      let formatter = ISO8601DateFormatter()
      formatter.formatOptions = value.contains(".")
        ? [.withInternetDateTime, .withFractionalSeconds]
        : [.withInternetDateTime]
      guard let date = formatter.date(from: value) else { throw ShareContractError.unavailable }
      return date
    }
    return try decoder.decode(ShareGrantEnvelope.self, from: data)
  }

  func ledger() throws -> [ShareLedgerEntry] {
    try withLock { try ledgerUnlocked() }
  }

  private func ledgerUnlocked() throws -> [ShareLedgerEntry] {
    guard let data = try? read(account: "ledger") else { return [] }
    let decoder = JSONDecoder(); decoder.dateDecodingStrategy = .iso8601
    let entries = try decoder.decode([ShareLedgerEntry].self, from: data)
    guard entries.count <= 8,
          entries.allSatisfy({ entry in
            (entry.sourceContract == nil || entry.profile == .naver) &&
              entry.grantGeneration > 0 &&
              entry.grantGeneration <= 9_007_199_254_740_991 &&
              entry.keyedUrlDigest.range(
                of: #"^[A-Za-z0-9_-]{43}$"#,
                options: .regularExpression
              ) != nil &&
              entry.clientRequestId.uuidString.lowercased().range(
                of: #"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$"#,
                options: .regularExpression
              ) != nil
          })
    else { throw ShareContractError.unavailable }
    return entries
  }

  private func withLock<T>(_ operation: () throws -> T) throws -> T {
    guard let container = FileManager.default.containerURL(
      forSecurityApplicationGroupIdentifier: appGroup
    ) else { throw ShareContractError.unavailable }
    var lockURL = container.appendingPathComponent("coordination.lock", isDirectory: false)
    let descriptor = open(lockURL.path, O_CREAT | O_RDWR, S_IRUSR | S_IWUSR)
    guard descriptor >= 0 else { throw ShareContractError.unavailable }
    defer { close(descriptor) }
    let deadline = DispatchTime.now().uptimeNanoseconds + 250_000_000
    while flock(descriptor, LOCK_EX | LOCK_NB) != 0 {
      guard DispatchTime.now().uptimeNanoseconds < deadline else {
        throw ShareContractError.unavailable
      }
      usleep(10_000)
    }
    defer { flock(descriptor, LOCK_UN) }
    var values = URLResourceValues(); values.isExcludedFromBackup = true
    try? lockURL.setResourceValues(values)
    return try operation()
  }

  private func delete(account: String) {
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrAccessGroup as String: accessGroup,
      kSecAttrService as String: service,
      kSecAttrAccount as String: account,
      kSecAttrSynchronizable as String: false,
    ]
    SecItemDelete(query as CFDictionary)
  }

  private func read(account: String) throws -> Data {
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrAccessGroup as String: accessGroup,
      kSecAttrService as String: service,
      kSecAttrAccount as String: account,
      kSecAttrSynchronizable as String: false,
      kSecReturnData as String: true,
      kSecMatchLimit as String: kSecMatchLimitOne,
    ]
    var output: CFTypeRef?
    guard SecItemCopyMatching(query as CFDictionary, &output) == errSecSuccess,
          let data = output as? Data else { throw ShareContractError.unavailable }
    return data
  }

  private func writeLedger(_ entries: [ShareLedgerEntry]) throws {
    let encoder = JSONEncoder(); encoder.dateEncodingStrategy = .iso8601
    let data = try encoder.encode(entries)
    let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
      kSecAttrAccessGroup as String: accessGroup, kSecAttrService as String: service,
      kSecAttrAccount as String: "ledger", kSecAttrSynchronizable as String: false]
    let attributes: [String: Any] = [kSecValueData as String: data,
      kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
    let status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
    if status == errSecItemNotFound {
      var insert = query; attributes.forEach { insert[$0.key] = $0.value }
      guard SecItemAdd(insert as CFDictionary, nil) == errSecSuccess else { throw ShareContractError.unavailable }
    } else if status != errSecSuccess { throw ShareContractError.unavailable }
  }
}

private extension Data {
  init?(base64URLEncoded value: String) {
    var text = value.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
    text += String(repeating: "=", count: (4 - text.count % 4) % 4)
    self.init(base64Encoded: text)
  }
  func base64URLEncodedString() -> String {
    base64EncodedString().replacingOccurrences(of: "+", with: "-")
      .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
  }
}
