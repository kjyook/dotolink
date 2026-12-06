import Foundation

enum PinPopMutationJournalStoreError: Error {
  case invalid
}

/// Durable, process-independent CAS boundary for Native grant and device mutations.
/// Keychain/device publication remains a caller-owned closure and only runs while the
/// exact journal that produced the response is still current.
final class PinPopMutationJournalStore {
  typealias ProtectedWriter = (_ value: String, _ url: URL) throws -> Void

  private let directory: URL
  private let marker: UUID
  private let fileManager: FileManager
  private let writer: ProtectedWriter

  init(
    directory: URL,
    marker: UUID,
    fileManager: FileManager = .default,
    writer: ProtectedWriter? = nil
  ) throws {
    self.directory = directory
    self.marker = marker
    self.fileManager = fileManager
    self.writer = writer ?? { value, url in
      try value.write(to: url, atomically: true, encoding: .utf8)
    }
    try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
  }

  func writeGrantJournal(_ value: String) throws {
    _ = try PinPopMutationContract.parseGrantJournal(value, marker: marker)
    try write(value, name: "grant-mutation-journal")
  }

  func writeDeviceJournal(_ value: String) throws {
    _ = try PinPopMutationContract.parseDeviceJournal(
      value,
      marker: marker,
      requiredOperation: nil
    )
    try write(value, name: "device-mutation-journal")
  }

  func readGrantJournal() throws -> String? {
    try read(name: "grant-mutation-journal")
  }

  func readDeviceJournal() throws -> String? {
    try read(name: "device-mutation-journal")
  }

  func commitGrant(
    journal: String,
    publication: [String: Any],
    publish: () throws -> Void
  ) throws -> Bool {
    guard try matches(journal, name: "grant-mutation-journal") else { return false }
    _ = try PinPopMutationContract.grantRegistrationMetadata(
      journal: journal,
      publication: publication,
      marker: marker
    )
    try publish()
    try clear(name: "grant-mutation-journal")
    return true
  }

  func commitDeviceRegistration(
    journal: String,
    metadata: [String: Any],
    publish: () throws -> Void
  ) throws -> Bool {
    guard try matches(journal, name: "device-mutation-journal") else { return false }
    let parsed = try PinPopMutationContract.parseDeviceJournal(
      journal,
      marker: marker,
      requiredOperation: "PUT"
    )
    let encoded = try PinPopMutationContract.encodeDeviceMetadata(metadata)
    guard encoded.clientGeneration == parsed.clientGeneration,
          let data = journal.data(using: .utf8),
          let decoded = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
          metadata["bodyVerifier"] as? String == decoded["bodyVerifier"] as? String
    else { throw PinPopMutationJournalStoreError.invalid }
    try publish()
    try clear(name: "device-mutation-journal")
    return true
  }

  func commitDeviceRevocation(
    journal: String,
    publish: (_ clientGeneration: Int64) throws -> Void
  ) throws -> Bool {
    guard try matches(journal, name: "device-mutation-journal") else { return false }
    let parsed = try PinPopMutationContract.parseDeviceJournal(
      journal,
      marker: marker,
      requiredOperation: "DELETE"
    )
    try publish(parsed.clientGeneration)
    try clear(name: "device-mutation-journal")
    return true
  }

  private func write(_ value: String, name: String) throws {
    guard value.utf8.count <= 2_048,
          let data = value.data(using: .utf8),
          (try? JSONSerialization.jsonObject(with: data)) != nil
    else { throw PinPopMutationJournalStoreError.invalid }
    try writer(value, file(name))
  }

  private func read(name: String) throws -> String? {
    let url = file(name)
    guard fileManager.fileExists(atPath: url.path) else { return nil }
    return try String(contentsOf: url, encoding: .utf8)
  }

  private func matches(_ expected: String, name: String) throws -> Bool {
    try PinPopMutationContract.journalMatches(
      stored: read(name: name),
      responseJournal: expected
    )
  }

  private func clear(name: String) throws {
    let url = file(name)
    if fileManager.fileExists(atPath: url.path) {
      try fileManager.removeItem(at: url)
    }
  }

  private func file(_ name: String) -> URL {
    directory.appendingPathComponent(name, isDirectory: false)
  }
}
