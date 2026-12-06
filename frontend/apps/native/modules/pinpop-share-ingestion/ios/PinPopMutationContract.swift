import Foundation

enum PinPopMutationContractError: Error { case invalid }

enum PinPopMutationContract {
  static let maximumGeneration: Int64 = 9_007_199_254_740_991

  enum GrantPublicationDisposition: Equatable {
    case reuseExisting
    case replaceAndClearLedger
  }

  struct GrantJournal: Equatable {
    let expectedGeneration: Int64
    let deviceRegistrationId: String?
  }

  struct DeviceJournal: Equatable {
    let operation: String
    let clientGeneration: Int64
    let bodyVerifier: String
  }

  struct DeviceMetadata: Equatable {
    let json: String
    let clientGeneration: Int64
  }

  static func journalMatches(stored: String?, responseJournal: String) throws -> Bool {
    guard responseJournal.utf8.count <= 2_048 else {
      throw PinPopMutationContractError.invalid
    }
    return stored == responseJournal
  }

  static func parseGrantJournal(_ journal: String, marker: UUID) throws -> GrantJournal {
    guard journal.utf8.count <= 2_048,
          let data = journal.data(using: .utf8),
          let decoded = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
          Set(decoded.keys) == Set([
            "schemaVersion", "installationId", "installationGeneration", "clientRequestId",
            "expectedGrantGeneration", "deviceRegistrationId",
          ]),
          decoded["schemaVersion"] as? String == "native-share-grant-mutation.v1",
          let installationId = decoded["installationId"] as? String,
          canonicalV4(installationId),
          let installationGeneration = decoded["installationGeneration"] as? String,
          canonicalV4(installationGeneration),
          installationGeneration == marker.uuidString.lowercased(),
          let clientRequestId = decoded["clientRequestId"] as? String,
          canonicalV4(clientRequestId),
          let expected = decoded["expectedGrantGeneration"] as? NSNumber,
          expected.int64Value >= 0,
          expected.int64Value < maximumGeneration
    else { throw PinPopMutationContractError.invalid }
    let device = decoded["deviceRegistrationId"]
    if let device = device as? String {
      guard canonicalV4(device) else { throw PinPopMutationContractError.invalid }
      return GrantJournal(
        expectedGeneration: expected.int64Value,
        deviceRegistrationId: device
      )
    }
    guard device is NSNull else { throw PinPopMutationContractError.invalid }
    return GrantJournal(expectedGeneration: expected.int64Value, deviceRegistrationId: nil)
  }

  static func grantRegistrationMetadata(
    journal: String,
    publication: [String: Any],
    marker: UUID
  ) throws -> String {
    let parsed = try parseGrantJournal(journal, marker: marker)
    guard Set(publication.keys) == Set(["grant", "generation", "expiresAt"]),
          let generation = publication["generation"] as? NSNumber,
          generation.int64Value == parsed.expectedGeneration + 1,
          let expiresAt = publication["expiresAt"] as? String,
          canonicalDate(expiresAt) != nil
    else { throw PinPopMutationContractError.invalid }
    let metadata: [String: Any] = [
      "generation": generation,
      "expiresAt": expiresAt,
      "deviceRegistrationId": parsed.deviceRegistrationId ?? NSNull(),
    ]
    let data = try JSONSerialization.data(withJSONObject: metadata, options: [.sortedKeys])
    guard let result = String(data: data, encoding: .utf8) else {
      throw PinPopMutationContractError.invalid
    }
    return result
  }

  static func grantPublicationDisposition(
    existing: Data?,
    publication: [String: Any],
    marker: UUID
  ) throws -> GrantPublicationDisposition {
    guard Set(publication.keys) == Set(["grant", "generation", "expiresAt"]),
          let grant = publication["grant"] as? String,
          grant.range(of: #"^ppig1_[A-Za-z0-9_-]{43}$"#, options: .regularExpression) != nil,
          let generation = publication["generation"] as? NSNumber,
          generation.int64Value > 0,
          generation.int64Value <= maximumGeneration,
          let expiresAt = publication["expiresAt"] as? String,
          canonicalDate(expiresAt) != nil
    else { throw PinPopMutationContractError.invalid }
    guard let existing,
          let decoded = try? JSONSerialization.jsonObject(with: existing) as? [String: Any],
          Set(decoded.keys) == Set([
            "schemaVersion", "grant", "generation", "installationGeneration", "expiresAt",
            "ledgerHmacKey",
          ]),
          decoded["schemaVersion"] as? String == "native-share-grant-vault.v1",
          let existingGeneration = decoded["generation"] as? NSNumber,
          let existingMarker = decoded["installationGeneration"] as? String,
          existingMarker == marker.uuidString.lowercased()
    else { return .replaceAndClearLedger }
    guard existingGeneration.int64Value == generation.int64Value else {
      return .replaceAndClearLedger
    }
    guard decoded["grant"] as? String == grant,
          decoded["expiresAt"] as? String == expiresAt,
          let ledgerKey = decoded["ledgerHmacKey"] as? String,
          ledgerKey.range(of: #"^[A-Za-z0-9_-]{43}$"#, options: .regularExpression) != nil
    else { throw PinPopMutationContractError.invalid }
    return .reuseExisting
  }

  private static func validDeviceJournalVersion(_ decoded: [String: Any]) -> Bool {
    var keys: Set<String> = ["schemaVersion", "operation", "installationId", "installationGeneration",
                             "clientGeneration", "bodyVerifier", "body"]
    if decoded["schemaVersion"] as? String == "native-notification-device-mutation.v3" {
      keys.insert("completionPolicy")
      guard decoded["operation"] as? String == "PUT",
            decoded["completionPolicy"] as? String == "hybrid-v1" else { return false }
    } else if decoded["schemaVersion"] as? String != "native-notification-device-mutation.v2" { return false }
    return Set(decoded.keys) == keys
  }

  static func parseDeviceJournal(
    _ journal: String,
    marker: UUID,
    requiredOperation: String? = nil
  ) throws -> DeviceJournal {
    guard journal.utf8.count <= 2_048,
          let data = journal.data(using: .utf8),
          let decoded = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
          validDeviceJournalVersion(decoded),
          let operation = decoded["operation"] as? String,
          operation == "PUT" || operation == "DELETE",
          requiredOperation == nil || operation == requiredOperation,
          let installationId = decoded["installationId"] as? String,
          canonicalV4(installationId),
          let installationGeneration = decoded["installationGeneration"] as? String,
          canonicalV4(installationGeneration),
          installationGeneration == marker.uuidString.lowercased(),
          let generation = decoded["clientGeneration"] as? NSNumber,
          generation.int64Value > 0,
          generation.int64Value <= maximumGeneration,
          let verifier = decoded["bodyVerifier"] as? String,
          verifier.range(of: #"^[0-9a-f]{64}$"#, options: .regularExpression) != nil
    else { throw PinPopMutationContractError.invalid }
    if operation == "PUT" {
      guard let body = decoded["body"] as? [String: Any], validDeviceBody(body) else {
        throw PinPopMutationContractError.invalid
      }
    } else if !(decoded["body"] is NSNull) {
      throw PinPopMutationContractError.invalid
    }
    return DeviceJournal(
      operation: operation,
      clientGeneration: generation.int64Value,
      bodyVerifier: verifier
    )
  }

  static func encodeDeviceMetadata(_ value: [String: Any]) throws -> DeviceMetadata {
    guard Set(value.keys) == Set(["deviceRegistrationId", "clientGeneration", "bodyVerifier"]),
          let registrationId = value["deviceRegistrationId"] as? String,
          canonicalV4(registrationId),
          let generation = value["clientGeneration"] as? NSNumber,
          generation.int64Value > 0,
          generation.int64Value <= maximumGeneration,
          let bodyVerifier = value["bodyVerifier"] as? String,
          bodyVerifier.range(of: #"^[0-9a-f]{64}$"#, options: .regularExpression) != nil
    else { throw PinPopMutationContractError.invalid }
    let data = try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
    guard let result = String(data: data, encoding: .utf8) else {
      throw PinPopMutationContractError.invalid
    }
    return DeviceMetadata(json: result, clientGeneration: generation.int64Value)
  }

  static func canonicalV4(_ value: String) -> Bool {
    value.range(
      of: #"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$"#,
      options: .regularExpression
    ) != nil
  }

  static func canonicalDate(_ value: String) -> Date? {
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

  private static func validDeviceBody(_ body: [String: Any]) -> Bool {
    guard Set(body.keys) == Set(["platform", "token", "environment", "bundleId", "permission"]),
          body["platform"] as? String == "IOS",
          let token = body["token"] as? String,
          token.count >= 2, token.count <= 512, token.count.isMultiple(of: 2),
          token.range(of: #"^[0-9a-f]+$"#, options: .regularExpression) != nil,
          let environment = body["environment"] as? String,
          environment == "SANDBOX" || environment == "PRODUCTION",
          let bundleId = body["bundleId"] as? String,
          bundleId.range(of: #"^[\x21-\x7e]{1,255}$"#, options: .regularExpression) != nil,
          let permission = body["permission"] as? String,
          permission == "AUTHORIZED" || permission == "PROVISIONAL"
    else { return false }
    return true
  }
}
