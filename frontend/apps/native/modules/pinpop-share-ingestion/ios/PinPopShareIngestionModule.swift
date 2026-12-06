import Darwin
import ExpoModulesCore
import Foundation
import Security

private enum ShareModuleFailure: Error {
  case unavailable
  case invalid
}

private final class ShareCredentialStore {
  private let service = "com.pinpop.share-ingestion.v1"
  private let fileManager = FileManager.default
  private let appGroup: String
  private let accessGroup: String

  init() throws {
    guard let appGroup = Bundle.main.object(forInfoDictionaryKey: "PinPopShareAppGroup") as? String,
          let accessGroup = Bundle.main.object(forInfoDictionaryKey: "PinPopShareKeychainGroup") as? String,
          appGroup.hasPrefix("group."), !accessGroup.isEmpty
    else { throw ShareModuleFailure.unavailable }
    self.appGroup = appGroup
    self.accessGroup = accessGroup
  }

  struct Installation {
    let id: UUID
    let generation: UUID
  }

  func prepareInstallation() throws -> Installation {
    try withSharedLock {
      let installationId = try privateUUID("installation-id")
      let privateGeneration = try privateUUID("installation-generation")

      let sharedURL = try sharedFile("installation-generation")
      // A missing marker is a fresh container; an unreadable one is not evidence to drop the grant.
      let shared: String?
      if fileManager.fileExists(atPath: sharedURL.path) {
        guard let text = try? String(contentsOf: sharedURL, encoding: .utf8) else {
          throw ShareModuleFailure.unavailable
        }
        shared = text
      } else {
        shared = nil
      }
      if shared != privateGeneration.uuidString.lowercased() {
        deleteKeychain(account: "grant")
        deleteKeychain(account: "ledger")
        try writeShared(privateGeneration.uuidString.lowercased(), to: sharedURL)
      }
      return Installation(id: installationId, generation: privateGeneration)
    }
  }

  // Extraction registration may rotate its generation without replacing the app installation.
  func prepareImportInstallation() throws -> String {
    try withSharedLock {
      try privateUUID("naver-import-installation-generation").uuidString.lowercased()
    }
  }

  private func privateUUID(_ name: String) throws -> UUID {
    let url = try privateFile(name)
    if fileManager.fileExists(atPath: url.path) {
      // Never mint a replacement for an identity that exists but cannot be read now.
      guard let text = try? String(contentsOf: url, encoding: .utf8),
            let parsed = UUID(uuidString: text), parsed.uuidString.lowercased() == text,
            canonicalV4(text) else {
        throw ShareModuleFailure.unavailable
      }
      return parsed
    }
    let value = UUID()
    try writeProtected(value.uuidString.lowercased(), to: url)
    return value
  }

  func commitGrantMutation(journal: String, value: [String: Any]) throws -> Bool {
    try withSharedLock {
      try mutationJournalStoreUnlocked().commitGrant(journal: journal, publication: value) {
        let metadata = try grantRegistrationMetadata(journal: journal, value: value)
        try publishGrantUnlocked(value)
        try writeProtected(metadata, to: privateFile("grant-registration"))
      }
    }
  }

  private func grantRegistrationMetadata(journal: String, value: [String: Any]) throws -> String {
    try PinPopMutationContract.grantRegistrationMetadata(
      journal: journal,
      publication: value,
      marker: currentMarkerUnlocked()
    )
  }

  private func publishGrantUnlocked(_ value: [String: Any]) throws {
    let marker = try currentMarkerUnlocked()
    let disposition = try PinPopMutationContract.grantPublicationDisposition(
      existing: readKeychain(account: "grant"),
      publication: value,
      marker: marker
    )
    if disposition == .reuseExisting { return }
    guard let grant = value["grant"] as? String,
          let generation = value["generation"] as? NSNumber,
          let expiresAt = value["expiresAt"] as? String
    else { throw ShareModuleFailure.invalid }
    var random = [UInt8](repeating: 0, count: 32)
    guard SecRandomCopyBytes(kSecRandomDefault, random.count, &random) == errSecSuccess else {
      throw ShareModuleFailure.unavailable
    }
    let envelope: [String: Any] = [
      "schemaVersion": "native-share-grant-vault.v1",
      "grant": grant,
      "generation": generation,
      "installationGeneration": marker.uuidString.lowercased(),
      "expiresAt": expiresAt,
      "ledgerHmacKey": Data(random).base64URLEncodedString(),
    ]
    let data = try JSONSerialization.data(withJSONObject: envelope, options: [.sortedKeys])
    try writeKeychain(account: "grant", data: data)
    deleteKeychain(account: "ledger")
  }

  func clearSharedState() throws {
    try withSharedLock {
      deleteKeychain(account: "grant")
      deleteKeychain(account: "ledger")
      for name in [
        "grant-mutation-journal",
        "grant-registration",
        "device-mutation-journal",
        "device-registration",
        "device-generation",
        "notification-preference",
      ] {
        try clearJournalUnlocked(name: name)
      }
      let installationId = UUID()
      let installationGeneration = UUID()
      try writeProtected(
        installationId.uuidString.lowercased(),
        to: privateFile("installation-id")
      )
      try writeProtected(
        installationGeneration.uuidString.lowercased(),
        to: privateFile("installation-generation")
      )
      try writeShared(
        installationGeneration.uuidString.lowercased(),
        to: sharedFile("installation-generation")
      )
    }
  }

  /// Last generation this installation committed, kept even when the extension removed its keychain copy.
  func readLastCommittedGrantGeneration() throws -> NSNumber? {
    try withSharedLock {
      guard let text = try readJournalUnlocked(name: "grant-registration") else { return nil }
      guard let data = text.data(using: .utf8),
            let metadata = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            Set(metadata.keys) == Set(["generation", "expiresAt", "deviceRegistrationId"]),
            let generation = metadata["generation"] as? NSNumber,
            CFGetTypeID(generation) == CFNumberGetTypeID(), !CFNumberIsFloatType(generation),
            generation.int64Value > 0, generation.int64Value <= 9_007_199_254_740_991
      else { throw ShareModuleFailure.invalid }
      return NSNumber(value: generation.int64Value)
    }
  }

  /// Rotates only the share installation; the user's notification preference survives.
  func resetShareInstallation() throws {
    try withSharedLock {
      deleteKeychain(account: "grant")
      deleteKeychain(account: "ledger")
      for name in [
        "grant-mutation-journal",
        "grant-registration",
        "device-mutation-journal",
        "device-registration",
        "device-generation",
      ] {
        try clearJournalUnlocked(name: name)
      }
      let installationId = UUID()
      let installationGeneration = UUID()
      try writeProtected(
        installationId.uuidString.lowercased(),
        to: privateFile("installation-id")
      )
      try writeProtected(
        installationGeneration.uuidString.lowercased(),
        to: privateFile("installation-generation")
      )
      try writeShared(
        installationGeneration.uuidString.lowercased(),
        to: sharedFile("installation-generation")
      )
    }
  }

  func readGrantMetadata() throws -> [String: Any]? {
    try withSharedLock {
      guard let data = readKeychain(account: "grant") else { return nil }
      guard let value = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            Set(value.keys) == Set([
              "schemaVersion", "grant", "generation", "installationGeneration", "expiresAt",
              "ledgerHmacKey",
            ]),
            value["schemaVersion"] as? String == "native-share-grant-vault.v1",
            let grant = value["grant"] as? String,
            grant.range(of: #"^ppig1_[A-Za-z0-9_-]{43}$"#, options: .regularExpression) != nil,
            let generation = value["generation"] as? NSNumber,
            let expiresAt = value["expiresAt"] as? String,
            let installationGeneration = value["installationGeneration"] as? String,
            installationGeneration == (try currentMarkerUnlocked()).uuidString.lowercased(),
            let ledgerKey = value["ledgerHmacKey"] as? String,
            ledgerKey.range(of: #"^[A-Za-z0-9_-]{43}$"#, options: .regularExpression) != nil,
            generation.int64Value > 0,
            canonicalDate(expiresAt) != nil
      else { throw ShareModuleFailure.invalid }
      guard let metadataText = try readJournalUnlocked(name: "grant-registration") else {
        return [
          "generation": generation,
          "expiresAt": expiresAt,
          "deviceRegistrationId": NSNull(),
        ]
      }
      guard let metadataData = metadataText.data(using: .utf8),
            let metadata = try? JSONSerialization.jsonObject(with: metadataData) as? [String: Any],
            Set(metadata.keys) == Set(["generation", "expiresAt", "deviceRegistrationId"]),
            let storedGeneration = metadata["generation"] as? NSNumber,
            storedGeneration.int64Value == generation.int64Value,
            metadata["expiresAt"] as? String == expiresAt
      else { throw ShareModuleFailure.invalid }
      let device = metadata["deviceRegistrationId"]
      if let device = device as? String {
        guard UUID(uuidString: device)?.uuidString.lowercased() == device else {
          throw ShareModuleFailure.invalid
        }
      } else if !(device is NSNull) { throw ShareModuleFailure.invalid }
      return metadata
    }
  }

  func writeJournal(_ value: String, name: String) throws {
    try withSharedLock {
      let store = try mutationJournalStoreUnlocked()
      switch name {
      case "grant-mutation-journal":
        try store.writeGrantJournal(value)
      case "device-mutation-journal":
        try store.writeDeviceJournal(value)
      default:
        throw ShareModuleFailure.invalid
      }
    }
  }

  func readJournal(name: String) throws -> String? {
    try withSharedLock {
      let store = try mutationJournalStoreUnlocked()
      switch name {
      case "grant-mutation-journal": return try store.readGrantJournal()
      case "device-mutation-journal": return try store.readDeviceJournal()
      default: throw ShareModuleFailure.invalid
      }
    }
  }

  private func readJournalUnlocked(name: String) throws -> String? {
    let url = try privateFile(name)
    guard fileManager.fileExists(atPath: url.path) else { return nil }
    return try String(contentsOf: url, encoding: .utf8)
  }

  private func clearJournalUnlocked(name: String) throws {
    let url = try privateFile(name)
    if fileManager.fileExists(atPath: url.path) { try fileManager.removeItem(at: url) }
  }

  func commitDeviceRegistrationMutation(journal: String, value: [String: Any]) throws -> Bool {
    try withSharedLock {
      try mutationJournalStoreUnlocked().commitDeviceRegistration(
        journal: journal,
        metadata: value
      ) {
        try writeDeviceMetadataUnlocked(value)
      }
    }
  }

  func commitDeviceRevocationMutation(journal: String) throws -> Bool {
    try withSharedLock {
      try mutationJournalStoreUnlocked().commitDeviceRevocation(journal: journal) { generation in
        try writeDeviceHighWaterUnlocked(generation)
        try clearJournalUnlocked(name: "device-registration")
      }
    }
  }

  private func writeDeviceMetadataUnlocked(_ value: [String: Any]) throws {
    let metadata = try PinPopMutationContract.encodeDeviceMetadata(value)
    try writeProtected(metadata.json, to: privateFile("device-registration"))
    try writeDeviceHighWaterUnlocked(metadata.clientGeneration)
  }

  func readDeviceMetadata() throws -> [String: Any]? {
    try withSharedLock {
      let url = try privateFile("device-registration")
      guard fileManager.fileExists(atPath: url.path) else { return nil }
      guard let data = try String(contentsOf: url, encoding: .utf8).data(using: .utf8),
         let value = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
         Set(value.keys) == Set(["bodyVerifier", "clientGeneration", "deviceRegistrationId"]),
         let registrationId = value["deviceRegistrationId"] as? String,
         canonicalV4(registrationId),
         let generation = value["clientGeneration"] as? NSNumber,
         generation.int64Value > 0,
         generation.int64Value <= 9_007_199_254_740_991,
         try readDeviceHighWaterUnlocked() == generation.int64Value,
         let verifier = value["bodyVerifier"] as? String,
         verifier.range(of: #"^[0-9a-f]{64}$"#, options: .regularExpression) != nil
      else { throw ShareModuleFailure.invalid }
      return value
    }
  }

  func readDeviceHighWater() throws -> Int64? {
    try withSharedLock { try readDeviceHighWaterUnlocked() }
  }

  private func readDeviceHighWaterUnlocked() throws -> Int64? {
    guard let text = try readJournalUnlocked(name: "device-generation") else { return nil }
    guard let value = Int64(text), value > 0, value <= 9_007_199_254_740_991,
          String(value) == text
    else { throw ShareModuleFailure.invalid }
    return value
  }

  private func writeDeviceHighWaterUnlocked(_ value: Int64) throws {
    guard value > 0, value <= 9_007_199_254_740_991 else {
      throw ShareModuleFailure.invalid
    }
    try writeProtected(String(value), to: privateFile("device-generation"))
  }

  private func mutationJournalStoreUnlocked() throws -> PinPopMutationJournalStore {
    try PinPopMutationJournalStore(
      directory: privateDirectory(),
      marker: currentMarkerUnlocked(),
      fileManager: fileManager,
      writer: { [self] value, url in try writeProtected(value, to: url) }
    )
  }

  private func canonicalV4(_ value: String) -> Bool {
    value.range(
      of: #"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$"#,
      options: .regularExpression
    ) != nil
  }

  func writeNotificationPreference(_ enabled: Bool) throws {
    try withSharedLock {
      try writeProtected(enabled ? "ENABLED" : "DISABLED", to: privateFile("notification-preference"))
    }
  }

  func readNotificationPreference() throws -> Bool? {
    try withSharedLock {
      guard let value = try? String(
        contentsOf: privateFile("notification-preference"),
        encoding: .utf8
      ) else { return nil }
      if value == "ENABLED" { return true }
      if value == "DISABLED" { return false }
      throw ShareModuleFailure.invalid
    }
  }

  private func currentMarkerUnlocked() throws -> UUID {
    let text = try String(contentsOf: sharedFile("installation-generation"), encoding: .utf8)
    guard let marker = UUID(uuidString: text), marker.uuidString.lowercased() == text,
          canonicalV4(text) else {
      throw ShareModuleFailure.unavailable
    }
    return marker
  }

  private func canonicalDate(_ value: String) -> Date? {
    guard value.range(
      of: #"^\d{4}-(0[1-9]|1[0-2])-([0-2]\d|3[01])T([01]\d|2[0-3]):[0-5]\d:[0-5]\d(\.\d{1,6})?Z$"#,
      options: .regularExpression
    ) != nil else { return nil }
    let formatter = ISO8601DateFormatter()
    formatter.formatOptions = value.contains(".")
      ? [.withInternetDateTime, .withFractionalSeconds]
      : [.withInternetDateTime]
    return formatter.date(from: value)
  }

  private func privateFile(_ name: String) throws -> URL {
    try privateDirectory().appendingPathComponent(name, isDirectory: false)
  }

  private func privateDirectory() throws -> URL {
    guard let base = fileManager.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
      throw ShareModuleFailure.unavailable
    }
    let directory = base.appendingPathComponent("PinPopShareIngestion", isDirectory: true)
    try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
    return directory
  }

  private func sharedFile(_ name: String) throws -> URL {
    guard let base = fileManager.containerURL(forSecurityApplicationGroupIdentifier: appGroup) else {
      throw ShareModuleFailure.unavailable
    }
    return base.appendingPathComponent(name, isDirectory: false)
  }

  private func writeProtected(_ value: String, to url: URL) throws {
    try value.write(to: url, atomically: true, encoding: .utf8)
    try fileManager.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: url.path)
    var values = URLResourceValues(); values.isExcludedFromBackup = true
    var resourceURL = url
    try resourceURL.setResourceValues(values)
  }

  private func writeShared(_ value: String, to url: URL) throws {
    try value.write(to: url, atomically: true, encoding: .utf8)
    var values = URLResourceValues(); values.isExcludedFromBackup = true
    var resourceURL = url
    try resourceURL.setResourceValues(values)
  }

  private func writeKeychain(account: String, data: Data) throws {
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrAccessGroup as String: accessGroup,
      kSecAttrService as String: service,
      kSecAttrAccount as String: account,
      kSecAttrSynchronizable as String: false,
    ]
    let attributes: [String: Any] = [
      kSecValueData as String: data,
      kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
    ]
    let update = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
    if update == errSecItemNotFound {
      var insert = query; attributes.forEach { insert[$0.key] = $0.value }
      guard SecItemAdd(insert as CFDictionary, nil) == errSecSuccess else {
        throw ShareModuleFailure.unavailable
      }
    } else if update != errSecSuccess { throw ShareModuleFailure.unavailable }
  }

  private func readKeychain(account: String) -> Data? {
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrAccessGroup as String: accessGroup,
      kSecAttrService as String: service,
      kSecAttrAccount as String: account,
      kSecAttrSynchronizable as String: false,
      kSecReturnData as String: true,
      kSecMatchLimit as String: kSecMatchLimitOne,
    ]
    var result: CFTypeRef?
    guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess else { return nil }
    return result as? Data
  }

  private func deleteKeychain(account: String) {
    SecItemDelete([
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrAccessGroup as String: accessGroup,
      kSecAttrService as String: service,
      kSecAttrAccount as String: account,
      kSecAttrSynchronizable as String: false,
    ] as CFDictionary)
  }

  private func withSharedLock<T>(_ operation: () throws -> T) throws -> T {
    var url = try sharedFile("coordination.lock")
    let descriptor = open(url.path, O_CREAT | O_RDWR, S_IRUSR | S_IWUSR)
    guard descriptor >= 0 else { throw ShareModuleFailure.unavailable }
    defer { close(descriptor) }
    let deadline = DispatchTime.now().uptimeNanoseconds + 250_000_000
    while flock(descriptor, LOCK_EX | LOCK_NB) != 0 {
      guard DispatchTime.now().uptimeNanoseconds < deadline else {
        throw ShareModuleFailure.unavailable
      }
      usleep(10_000)
    }
    defer { flock(descriptor, LOCK_UN) }
    var values = URLResourceValues(); values.isExcludedFromBackup = true
    try? url.setResourceValues(values)
    return try operation()
  }
}

public final class PinPopShareIngestionModule: Module {
  private func importStore() throws -> PinPopImportHandoffStore {
    guard let appGroup = Bundle.main.object(forInfoDictionaryKey: "PinPopShareAppGroup") as? String
    else { throw ShareModuleFailure.unavailable }
    return try PinPopImportHandoffStore(appGroup: appGroup)
  }

  private func importBinding(_ value: String) throws -> PinPopImportBinding {
    guard value.utf8.count <= 1_024 else { throw ShareModuleFailure.invalid }
    return try JSONDecoder().decode(PinPopImportBinding.self, from: Data(value.utf8))
  }

  public func definition() -> ModuleDefinition {
    Name("PinPopShareIngestion")

    AsyncFunction("prepareImportInstallation") { () -> String in
      try ShareCredentialStore().prepareImportInstallation()
    }
    AsyncFunction("readImportBinding") { () -> [String: String]? in
      do {
        guard let binding = try self.importStore().binding() else { return nil }
        return ["kind": "current", "bindingJson": try String(decoding: JSONEncoder().encode(binding), as: UTF8.self)]
      } catch PinPopImportHandoffStore.Failure.invalid {
        return ["kind": "corrupt"]
      }
    }
    AsyncFunction("transitionImportBinding") { (expected: String?, next: String, mode: String) -> Bool in
      guard let retention = PinPopImportHandoffStore.Retention(rawValue: mode)
      else { throw ShareModuleFailure.invalid }
      return try self.importStore().transition(from: expected.map { try self.importBinding($0) },
        to: self.importBinding(next), retaining: retention)
    }
    AsyncFunction("peekImportHandoff") { (binding: String) -> [String: String]? in
      do {
        guard let slot = try self.importStore().peek(for: self.importBinding(binding)) else { return nil }
        return ["kind": "pending", "slotJson": try String(decoding: JSONEncoder().encode(slot), as: UTF8.self)]
      } catch PinPopImportHandoffStore.Failure.invalid {
        return ["kind": "reshare"]
      }
    }
    AsyncFunction("hasImportHandoff") { (binding: String) -> Bool in
      try self.importStore().hasPending(for: self.importBinding(binding))
    }
    AsyncFunction("consumeImportHandoff") { (handoffId: String, binding: String) -> Bool in
      guard PinPopImportHandoffStore.uuid(handoffId) else { throw ShareModuleFailure.invalid }
      return try self.importStore().consume(handoffId, for: self.importBinding(binding))
    }

    AsyncFunction("prepareInstallation") { () -> [String: String] in
      let installation = try ShareCredentialStore().prepareInstallation()
      return [
        "installationId": installation.id.uuidString.lowercased(),
        "installationGeneration": installation.generation.uuidString.lowercased(),
      ]
    }
    AsyncFunction("commitGrantMutation") { (canonicalJson: String, grant: [String: Any]) -> Bool in
      try ShareCredentialStore().commitGrantMutation(journal: canonicalJson, value: grant)
    }
    AsyncFunction("readGrantMetadata") { () -> [String: Any]? in
      try ShareCredentialStore().readGrantMetadata()
    }
    AsyncFunction("clearSharedState") {
      try ShareCredentialStore().clearSharedState()
    }
    AsyncFunction("resetShareInstallation") {
      try ShareCredentialStore().resetShareInstallation()
    }
    AsyncFunction("readLastCommittedGrantGeneration") { () -> NSNumber? in
      try ShareCredentialStore().readLastCommittedGrantGeneration()
    }
    AsyncFunction("writeGrantMutationJournal") { (canonicalJson: String) in
      try ShareCredentialStore().writeJournal(canonicalJson, name: "grant-mutation-journal")
    }
    AsyncFunction("readGrantMutationJournal") { () -> String? in
      try ShareCredentialStore().readJournal(name: "grant-mutation-journal")
    }
    AsyncFunction("writeDeviceMutationJournal") { (canonicalJson: String) in
      try ShareCredentialStore().writeJournal(canonicalJson, name: "device-mutation-journal")
    }
    AsyncFunction("readDeviceMutationJournal") { () -> String? in
      try ShareCredentialStore().readJournal(name: "device-mutation-journal")
    }
    AsyncFunction("commitDeviceRegistrationMutation") {
      (canonicalJson: String, metadata: [String: Any]) -> Bool in
      try ShareCredentialStore().commitDeviceRegistrationMutation(
        journal: canonicalJson,
        value: metadata
      )
    }
    AsyncFunction("commitDeviceRevocationMutation") { (canonicalJson: String) -> Bool in
      try ShareCredentialStore().commitDeviceRevocationMutation(journal: canonicalJson)
    }
    AsyncFunction("readDeviceRegistrationMetadata") { () -> [String: Any]? in
      try ShareCredentialStore().readDeviceMetadata()
    }
    AsyncFunction("readDeviceGenerationHighWater") { () -> Int64? in
      try ShareCredentialStore().readDeviceHighWater()
    }
    AsyncFunction("writeNotificationPreference") { (enabled: Bool) in
      try ShareCredentialStore().writeNotificationPreference(enabled)
    }
    AsyncFunction("readNotificationPreference") { () -> Bool? in
      try ShareCredentialStore().readNotificationPreference()
    }
  }
}

private extension Data {
  func base64URLEncodedString() -> String {
    base64EncodedString().replacingOccurrences(of: "+", with: "-")
      .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
  }
}
