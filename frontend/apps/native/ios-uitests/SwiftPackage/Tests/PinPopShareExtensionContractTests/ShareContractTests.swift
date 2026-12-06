import Foundation
import XCTest
@testable import PinPopShareExtensionContract

final class ShareContractTests: XCTestCase {
  func testUnifiedPlaceProfileIsStrictAndAbsenceAloneAllowsLegacyFallback() {
    for quality in [false, true] {
      XCTAssertEqual(ShareIngestionProfile.resolve([:], qualityFallback: quality), quality ? .quality : .legacy)
      XCTAssertEqual(ShareIngestionProfile.resolve(["PinPopShareIngestionProfile": "NAVER_V1"], qualityFallback: quality)?.path, "/api/v3/native-share-ingestions")
      for invalid: Any in ["", "unknown", 1, true] {
        XCTAssertNil(ShareIngestionProfile.resolve(["PinPopShareIngestionProfile": invalid], qualityFallback: quality))
      }
    }
    XCTAssertEqual(ShareIngestionProfile.resolve(["PinPopShareIngestionProfile": "LEGACY_V1"], qualityFallback: true)?.path, "/api/v1/native-share-ingestions")
    XCTAssertEqual(ShareIngestionProfile.resolve(["PinPopShareIngestionProfile": "QUALITY_V2"], qualityFallback: false)?.path, "/api/v2/native-share-ingestions")
  }

  private let requestId = UUID(uuidString: "4dce31e5-1bca-4d93-a469-7d25213ff456")!

  func testHybridDeviceJournalIsExactAndCanReplayAfterRestart() throws {
    let marker = UUID(uuidString: "c05c5c8f-da95-4f9d-a848-07efad093046")!
    let old = deviceJournal(marker: marker, operation: "PUT", generation: 7)
    var object = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(old.utf8)) as? [String: Any])
    object["schemaVersion"] = "native-notification-device-mutation.v3"
    object["completionPolicy"] = "hybrid-v1"
    let encode = { (value: [String: Any]) throws -> String in String(decoding: try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys]), as: UTF8.self) }
    XCTAssertEqual(try PinPopMutationContract.parseDeviceJournal(encode(object), marker: marker).clientGeneration, 7)
    object["completionPolicy"] = "unknown"
    XCTAssertThrowsError(try PinPopMutationContract.parseDeviceJournal(encode(object), marker: marker))
    object["completionPolicy"] = nil
    XCTAssertThrowsError(try PinPopMutationContract.parseDeviceJournal(encode(object), marker: marker))
    XCTAssertEqual(try PinPopMutationContract.parseDeviceJournal(old, marker: marker).clientGeneration, 7)
  }

  func testInstagramURLIsCanonicalAndStrict() throws {
    XCTAssertEqual(
      try InstagramShareURL.parse("https://www.instagram.com/reel/Abcde_12/?utm_source=share")
        .absoluteString,
      "https://www.instagram.com/reel/Abcde_12/"
    )
    XCTAssertThrowsError(try InstagramShareURL.parse(" http://instagram.com/p/Abcde/"))
    XCTAssertThrowsError(try InstagramShareURL.parse("https://evil.example/p/Abcde/"))
    XCTAssertThrowsError(try InstagramShareURL.parse("https://instagram.com/p/a/extra"))
  }

  func testItemProviderAdapterAcceptsExactlyOneURLOrTextAttachment() async throws {
    let url = NSURL(string: "https://www.instagram.com/reel/Abcde_12/?utm_source=share")!
    let loadedURL = try await InstagramShareURL.from(providers: [NSItemProvider(object: url)])
    XCTAssertEqual(loadedURL.absoluteString, "https://www.instagram.com/reel/Abcde_12/")

    let loadedText = try await InstagramShareURL.from(providers: [
      NSItemProvider(object: "https://instagram.com/p/Abcde/" as NSString),
    ])
    XCTAssertEqual(loadedText.absoluteString, "https://instagram.com/p/Abcde/")
  }

  func testItemProviderAdapterRejectsEmptyMultipleAndUnsupportedAttachments() async {
    do {
      _ = try await InstagramShareURL.from(providers: [])
      XCTFail("expected empty input to fail")
    } catch {}
    do {
      _ = try await InstagramShareURL.from(providers: [
        NSItemProvider(object: "https://instagram.com/p/Abcde/" as NSString),
        NSItemProvider(object: "https://instagram.com/p/Fghij/" as NSString),
      ])
      XCTFail("expected multiple attachments to fail")
    } catch {}
    do {
      _ = try await InstagramShareURL.from(providers: [NSItemProvider()])
      XCTFail("expected unsupported attachment to fail")
    } catch {}
  }

  func testReceiptRequiresExactFieldsRequestAndTimestamp() throws {
    let accepted = try JSONSerialization.data(withJSONObject: [
      "schemaVersion": "native-share-ingestion-receipt.v1",
      "clientRequestId": requestId.uuidString.lowercased(),
      "acceptedAt": "2026-09-15T00:00:00Z",
    ], options: [.sortedKeys])
    XCTAssertTrue(ShareReceipt.accepts(accepted, requestId: requestId))

    let extra = try JSONSerialization.data(withJSONObject: [
      "schemaVersion": "native-share-ingestion-receipt.v1",
      "clientRequestId": requestId.uuidString.lowercased(),
      "acceptedAt": "2026-09-15T00:00:00Z",
      "jobId": UUID().uuidString.lowercased(),
    ], options: [.sortedKeys])
    XCTAssertFalse(ShareReceipt.accepts(extra, requestId: requestId))
    XCTAssertFalse(ShareReceipt.accepts(accepted, requestId: UUID()))
  }

  func testGrantExpiryAndInstallRotationAreFailClosed() throws {
    let marker = UUID(uuidString: "52d0d23a-0ed4-49ec-9417-146283c28d56")!
    let grant = grantEnvelope(generation: 4, marker: marker)
    XCTAssertNoThrow(try grant.validate(now: Date(timeIntervalSince1970: 100), marker: marker))
    XCTAssertThrowsError(
      try grant.validate(now: Date(timeIntervalSince1970: 201), marker: marker)
    )
    XCTAssertThrowsError(
      try grant.validate(now: Date(timeIntervalSince1970: 100), marker: UUID())
    )
  }

  func testLedgerReusesSameKeyAndDropsExpiredOrRotatedEntries() throws {
    let marker = UUID(uuidString: "52d0d23a-0ed4-49ec-9417-146283c28d56")!
    let grant = grantEnvelope(generation: 4, marker: marker)
    let url = URL(string: "https://instagram.com/p/Abcde/")!
    let now = Date(timeIntervalSince1970: 1_000)
    let firstId = UUID(uuidString: "8e0a24d6-a0ef-444b-a682-6572d80d6108")!
    let first = try ShareLedgerContract.prepare(
      entries: [], url: url, grant: grant, now: now, newRequestId: firstId
    )
    XCTAssertTrue(first.inserted)
    let replay = try ShareLedgerContract.prepare(
      entries: first.entries, url: url, grant: grant,
      now: now.addingTimeInterval(899), newRequestId: UUID()
    )
    XCTAssertFalse(replay.inserted)
    XCTAssertEqual(replay.requestId, firstId)

    let afterExpiry = try ShareLedgerContract.prepare(
      entries: first.entries, url: url, grant: grant,
      now: now.addingTimeInterval(900), newRequestId: UUID()
    )
    XCTAssertTrue(afterExpiry.inserted)
    XCTAssertNotEqual(afterExpiry.requestId, firstId)
    XCTAssertEqual(afterExpiry.entries.count, 1)

    let rotated = try ShareLedgerContract.prepare(
      entries: first.entries,
      url: url,
      grant: grantEnvelope(generation: 5, marker: marker),
      now: now.addingTimeInterval(1),
      newRequestId: UUID()
    )
    XCTAssertTrue(rotated.inserted)
    XCTAssertEqual(rotated.entries.count, 1)
  }

  func testNaverClientUsesCurrentContractAgainstTheStrictNodeLoopback() async throws {
    guard let value = ProcessInfo.processInfo.environment["PINPOP_SHARE_TEST_ORIGIN"],
          let origin = URL(string: value)
    else { throw XCTSkip("loopback server is supplied by the test runner") }
    let client = ShareClient(origin: origin, profile: .naver)
    let result = await client.submit(url: URL(string: "https://instagram.com/p/Abcde/")!, requestId: requestId, grant: "test-accepted")
    guard case .accepted = result else { return XCTFail("expected current Naver receipt") }
  }

  func testBoundedClientAcceptsOnlyTheExact202Receipt() async throws {
    let client = try loopbackClient()
    let result = await client.submit(
      url: URL(string: "https://instagram.com/p/Abcde/")!,
      requestId: requestId,
      grant: "test-accepted"
    )
    guard case .accepted = result else { return XCTFail("expected accepted") }
  }

  func testRedirectOversizeAndRetryableResponseStayUnknown() async throws {
    let client = try loopbackClient()
    for grant in ["test-redirect", "test-too-large", "test-unavailable"] {
      let result = await client.submit(
        url: URL(string: "https://instagram.com/p/Abcde/")!,
        requestId: requestId,
        grant: grant
      )
      guard case .unknown = result else { return XCTFail("expected unknown for \(grant)") }
    }
  }

  func testCredentialRejectionRequiresSetup() async throws {
    let result = try await loopbackClient().submit(
      url: URL(string: "https://instagram.com/p/Abcde/")!,
      requestId: requestId,
      grant: "test-rejected"
    )
    XCTAssertEqual(result, .setupRequired)
  }

  func testTaskCancellationReturnsUnknownWithoutWaitingForNetworkDeadline() async throws {
    let clock = ContinuousClock()
    let started = clock.now
    let client = try loopbackClient()
    let requestId = self.requestId
    let task = Task {
      await client.submit(
        url: URL(string: "https://instagram.com/p/Abcde/")!,
        requestId: requestId,
        grant: "test-delay"
      )
    }
    try await Task.sleep(for: .milliseconds(100))
    task.cancel()
    let result = await task.value
    guard case .unknown = result else { return XCTFail("expected unknown") }
    XCTAssertLessThan(started.duration(to: clock.now), .seconds(2))
  }

  func testGrantMutationRejectsReorderedResponseAndWrongInstallGeneration() throws {
    let marker = UUID(uuidString: "52d0d23a-0ed4-49ec-9417-146283c28d56")!
    let journal = grantJournal(marker: marker, requestId: requestId, expectedGeneration: 4)
    let newer = grantJournal(marker: marker, requestId: UUID(), expectedGeneration: 5)
    XCTAssertTrue(
      try PinPopMutationContract.journalMatches(stored: journal, responseJournal: journal)
    )
    XCTAssertFalse(
      try PinPopMutationContract.journalMatches(stored: newer, responseJournal: journal)
    )
    XCTAssertThrowsError(
      try PinPopMutationContract.parseGrantJournal(
        grantJournal(marker: UUID(), requestId: requestId, expectedGeneration: 4),
        marker: marker
      )
    )
    XCTAssertThrowsError(
      try PinPopMutationContract.grantRegistrationMetadata(
        journal: journal,
        publication: [
          "grant": "ppig1_" + String(repeating: "a", count: 43),
          "generation": 6,
          "expiresAt": "2026-09-15T01:00:00Z",
        ],
        marker: marker
      )
    )
  }

  func testDeviceMutationRequiresExactBodyAndGenerationBoundaries() throws {
    let marker = UUID(uuidString: "52d0d23a-0ed4-49ec-9417-146283c28d56")!
    let put = deviceJournal(marker: marker, operation: "PUT", generation: 7)
    XCTAssertEqual(
      try PinPopMutationContract.parseDeviceJournal(
        put,
        marker: marker,
        requiredOperation: "PUT"
      ).clientGeneration,
      7
    )
    XCTAssertThrowsError(
      try PinPopMutationContract.parseDeviceJournal(
        put.replacingOccurrences(of: "\"permission\":\"AUTHORIZED\"", with: "\"permission\":\"DENIED\""),
        marker: marker
      )
    )
    XCTAssertThrowsError(
      try PinPopMutationContract.parseDeviceJournal(
        put.replacingOccurrences(of: "\"clientGeneration\":7", with: "\"clientGeneration\":0"),
        marker: marker
      )
    )
    XCTAssertEqual(
      try PinPopMutationContract.parseDeviceJournal(
        deviceJournal(marker: marker, operation: "DELETE", generation: 8),
        marker: marker,
        requiredOperation: "DELETE"
      ).clientGeneration,
      8
    )
  }

  func testLateDeviceResponseCannotPublishOrClearNewerJournal() throws {
    let marker = UUID(uuidString: "52d0d23a-0ed4-49ec-9417-146283c28d56")!
    let original = deviceJournal(marker: marker, operation: "PUT", generation: 7)
    let successor = deviceJournal(marker: marker, operation: "DELETE", generation: 8)
    XCTAssertFalse(
      try PinPopMutationContract.journalMatches(stored: successor, responseJournal: original)
    )
    let metadata = try PinPopMutationContract.encodeDeviceMetadata([
      "deviceRegistrationId": "8e0a24d6-a0ef-444b-a682-6572d80d6108",
      "clientGeneration": 8,
      "bodyVerifier": String(repeating: "b", count: 64),
    ])
    XCTAssertEqual(metadata.clientGeneration, 8)
    XCTAssertTrue(metadata.json.contains("\"clientGeneration\":8"))
  }

  func testGrantJournalSurvivesRestartAndInterruptedCommitWithoutPublishingOldResponse() throws {
    enum SyntheticFailure: Error { case interrupted }
    let marker = UUID(uuidString: "52d0d23a-0ed4-49ec-9417-146283c28d56")!
    let directory = temporaryMutationDirectory()
    defer { try? FileManager.default.removeItem(at: directory) }
    let original = grantJournal(marker: marker, requestId: requestId, expectedGeneration: 4)
    let publication: [String: Any] = [
      "grant": "ppig1_" + String(repeating: "a", count: 43),
      "generation": 5,
      "expiresAt": "2026-09-15T01:00:00Z",
    ]

    try mutationStore(directory: directory, marker: marker).writeGrantJournal(original)
    let afterProcessDeath = try mutationStore(directory: directory, marker: marker)
    XCTAssertEqual(try afterProcessDeath.readGrantJournal(), original)
    var publications = 0
    XCTAssertThrowsError(
      try afterProcessDeath.commitGrant(journal: original, publication: publication) {
        publications += 1
        throw SyntheticFailure.interrupted
      }
    )
    XCTAssertEqual(publications, 1, "the interruption happens after the publication side effect")
    XCTAssertEqual(
      try mutationStore(directory: directory, marker: marker).readGrantJournal(),
      original,
      "an interrupted publication must leave the request-before-send journal recoverable"
    )

    let recovered = try mutationStore(directory: directory, marker: marker)
      .commitGrant(journal: original, publication: publication) {
        publications += 1
      }
    XCTAssertTrue(recovered)
    XCTAssertEqual(publications, 2)
    XCTAssertNil(try mutationStore(directory: directory, marker: marker).readGrantJournal())

    let successor = grantJournal(marker: marker, requestId: UUID(), expectedGeneration: 5)
    let current = try mutationStore(directory: directory, marker: marker)
    try current.writeGrantJournal(successor)
    XCTAssertFalse(
      try current.commitGrant(journal: original, publication: publication) {
        publications += 1
      }
    )
    XCTAssertEqual(publications, 2, "a late response must not publish a replaced grant")
    XCTAssertEqual(try current.readGrantJournal(), successor)
  }

  func testExactGrantReplayPreservesLedgerKeyAndLedgerDisposition() throws {
    let marker = UUID(uuidString: "52d0d23a-0ed4-49ec-9417-146283c28d56")!
    let publication: [String: Any] = [
      "grant": "ppig1_" + String(repeating: "a", count: 43),
      "generation": 5,
      "expiresAt": "2026-09-15T01:00:00Z",
    ]
    let envelope: [String: Any] = [
      "schemaVersion": "native-share-grant-vault.v1",
      "grant": publication["grant"]!,
      "generation": publication["generation"]!,
      "installationGeneration": marker.uuidString.lowercased(),
      "expiresAt": publication["expiresAt"]!,
      "ledgerHmacKey": String(repeating: "A", count: 43),
    ]
    let existing = try JSONSerialization.data(withJSONObject: envelope, options: [.sortedKeys])

    XCTAssertEqual(
      try PinPopMutationContract.grantPublicationDisposition(
        existing: existing,
        publication: publication,
        marker: marker
      ),
      .reuseExisting
    )
    XCTAssertEqual(
      try PinPopMutationContract.grantPublicationDisposition(
        existing: existing,
        publication: [
          "grant": "ppig1_" + String(repeating: "b", count: 43),
          "generation": 6,
          "expiresAt": "2026-09-15T02:00:00Z",
        ],
        marker: marker
      ),
      .replaceAndClearLedger
    )
    XCTAssertThrowsError(
      try PinPopMutationContract.grantPublicationDisposition(
        existing: existing,
        publication: [
          "grant": "ppig1_" + String(repeating: "b", count: 43),
          "generation": 5,
          "expiresAt": "2026-09-15T01:00:00Z",
        ],
        marker: marker
      )
    )
  }

  func testDeviceJournalSurvivesRestartAndFencesReorderedPutDeleteResponses() throws {
    enum SyntheticFailure: Error { case interrupted }
    let marker = UUID(uuidString: "52d0d23a-0ed4-49ec-9417-146283c28d56")!
    let directory = temporaryMutationDirectory()
    defer { try? FileManager.default.removeItem(at: directory) }
    let put = deviceJournal(marker: marker, operation: "PUT", generation: 7)
    let metadata: [String: Any] = [
      "deviceRegistrationId": "8e0a24d6-a0ef-444b-a682-6572d80d6108",
      "clientGeneration": 7,
      "bodyVerifier": String(repeating: "a", count: 64),
    ]
    try mutationStore(directory: directory, marker: marker).writeDeviceJournal(put)
    let afterProcessDeath = try mutationStore(directory: directory, marker: marker)
    XCTAssertEqual(try afterProcessDeath.readDeviceJournal(), put)
    XCTAssertThrowsError(
      try afterProcessDeath.commitDeviceRegistration(journal: put, metadata: metadata) {
        throw SyntheticFailure.interrupted
      }
    )
    XCTAssertEqual(try afterProcessDeath.readDeviceJournal(), put)

    var events: [String] = []
    XCTAssertTrue(
      try mutationStore(directory: directory, marker: marker)
        .commitDeviceRegistration(journal: put, metadata: metadata) {
          events.append("put:7")
        }
    )
    XCTAssertNil(try mutationStore(directory: directory, marker: marker).readDeviceJournal())

    let olderPut = deviceJournal(marker: marker, operation: "PUT", generation: 8)
    let revoke = deviceJournal(marker: marker, operation: "DELETE", generation: 9)
    let reordered = try mutationStore(directory: directory, marker: marker)
    try reordered.writeDeviceJournal(olderPut)
    try reordered.writeDeviceJournal(revoke)
    XCTAssertFalse(
      try reordered.commitDeviceRegistration(
        journal: olderPut,
        metadata: [
          "deviceRegistrationId": "8e0a24d6-a0ef-444b-a682-6572d80d6108",
          "clientGeneration": 8,
          "bodyVerifier": String(repeating: "a", count: 64),
        ]
      ) {
        events.append("late-put:8")
      }
    )
    XCTAssertEqual(try reordered.readDeviceJournal(), revoke)
    XCTAssertTrue(
      try mutationStore(directory: directory, marker: marker)
        .commitDeviceRevocation(journal: revoke) { generation in
          events.append("delete:\(generation)")
        }
    )
    XCTAssertEqual(events, ["put:7", "delete:9"])
    XCTAssertNil(try mutationStore(directory: directory, marker: marker).readDeviceJournal())
  }

  private func loopbackClient() throws -> ShareClient {
    guard let value = ProcessInfo.processInfo.environment["PINPOP_SHARE_TEST_ORIGIN"],
          let origin = URL(string: value)
    else { throw XCTSkip("loopback server is supplied by verify-ios-simulator.sh") }
    return ShareClient(origin: origin)
  }

  private func temporaryMutationDirectory() -> URL {
    FileManager.default.temporaryDirectory
      .appendingPathComponent("pinpop-mutation-\(UUID().uuidString)", isDirectory: true)
  }

  private func mutationStore(directory: URL, marker: UUID) throws -> PinPopMutationJournalStore {
    try PinPopMutationJournalStore(directory: directory, marker: marker)
  }

  private func grantEnvelope(generation: Int64, marker: UUID) -> ShareGrantEnvelope {
    ShareGrantEnvelope(
      schemaVersion: "native-share-grant-vault.v1",
      grant: "ppig1_" + String(repeating: "a", count: 43),
      generation: generation,
      installationGeneration: marker,
      expiresAt: Date(timeIntervalSince1970: 200),
      ledgerHmacKey: String(repeating: "A", count: 43)
    )
  }

  private func grantJournal(
    marker: UUID,
    requestId: UUID,
    expectedGeneration: Int64
  ) -> String {
    let value: [String: Any] = [
      "schemaVersion": "native-share-grant-mutation.v1",
      "installationId": "d4701a4c-fca1-4266-b0da-50334a1223b6",
      "installationGeneration": marker.uuidString.lowercased(),
      "clientRequestId": requestId.uuidString.lowercased(),
      "expectedGrantGeneration": expectedGeneration,
      "deviceRegistrationId": NSNull(),
    ]
    let data = try! JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
    return String(data: data, encoding: .utf8)!
  }

  private func deviceJournal(marker: UUID, operation: String, generation: Int64) -> String {
    let body: Any = operation == "PUT" ? [
      "platform": "IOS",
      "token": "abcd01",
      "environment": "SANDBOX",
      "bundleId": "com.pinpop.verification",
      "permission": "AUTHORIZED",
    ] : NSNull()
    let value: [String: Any] = [
      "schemaVersion": "native-notification-device-mutation.v2",
      "operation": operation,
      "installationId": "d4701a4c-fca1-4266-b0da-50334a1223b6",
      "installationGeneration": marker.uuidString.lowercased(),
      "clientGeneration": generation,
      "bodyVerifier": String(repeating: "a", count: 64),
      "body": body,
    ]
    let data = try! JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
    return String(data: data, encoding: .utf8)!
  }
}


final class ShareReleasePolicyTests: XCTestCase {
  private func wire(_ patch: [String: Any] = [:]) throws -> Data {
    var p: [String: Any] = ["schemaVersion":1,"platform":"IOS","enabled":true,"revision":1,
      "minimumSupportedVersion":"1.0.4","recommendedVersion":"1.0.10","storeUrl":ShareReleasePolicy.store]
    for (key,value) in patch {p[key]=value}
    return try JSONSerialization.data(withJSONObject:p)
  }
  func testVersionGrammarAndNumericDecisionMatchShared() throws {
    let p=try XCTUnwrap(ShareReleasePolicy.parse(wire()))
    XCTAssertTrue(p.requiresUpdate("1.0.3"))
    for v in ["1.0.4","1.0.9","1.0.10"] { XCTAssertFalse(p.requiresUpdate(v)) }
    XCTAssertEqual(ShareReleasePolicy.compare([1,0,9],[1,0,10]),-1)
    for v in ["01.0.0","1.0","1.0.0-beta","1.0.0+13"," 1.0.0","1.0.0\n","1.0.-1","2147483648.0.0"] {
      XCTAssertNil(ShareReleasePolicy.version(v));XCTAssertFalse(p.requiresUpdate(v))
    }
    XCTAssertNotNil(ShareReleasePolicy.version("2147483647.2147483647.2147483647"))
    XCTAssertFalse(p.requiresUpdate(nil))
  }
  func testStrictFieldsUnknownFieldsAndOff() throws {
    for patch: [String:Any] in [["schemaVersion":2],["schemaVersion":true],["platform":"ANDROID"],
      ["enabled":"true"],["revision":0],["revision":true],["revision":1.5],["revision":2147483648],
      ["minimumSupportedVersion":"1.1.0"],["storeUrl":"https://evil.invalid"],["recommendedVersion":NSNull()]] {
      XCTAssertNil(ShareReleasePolicy.parse(try wire(patch)))
    }
    XCTAssertNotNil(ShareReleasePolicy.parse(try wire(["unknown":"ignored"])))
    XCTAssertFalse(try XCTUnwrap(ShareReleasePolicy.parse(wire(["enabled":false]))).requiresUpdate("0.0.0"))
    XCTAssertNil(ShareReleasePolicy.parse(Data(repeating:32,count:4097)))
  }
  func testActualHTTPPolicyTransportIsBoundedAndFailOpen() async throws {
    let encoded=try XCTUnwrap(ProcessInfo.processInfo.environment["PINPOP_POLICY_TEST_ORIGINS"])
    let origins=try JSONDecoder().decode([String:String].self,from:Data(encoded.utf8))
    for (mode,origin) in origins {
      let start=ProcessInfo.processInfo.systemUptime
      let required=await ShareReleasePolicyClient(origin:URL(string:origin)!).requiresUpdate(installed:"1.0.3")
      XCTAssertEqual(required,mode == "required",mode)
      XCTAssertLessThan(ProcessInfo.processInfo.systemUptime-start,1.8,mode)
    }
  }
}
