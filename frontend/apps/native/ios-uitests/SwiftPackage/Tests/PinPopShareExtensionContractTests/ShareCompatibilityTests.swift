import Foundation
import XCTest
@testable import PinPopShareExtensionContract

final class ShareCompatibilityTests: XCTestCase {
  private let url = URL(string: "https://www.instagram.com/p/DemoPlace1X/")!
  private let instant = Date(timeIntervalSince1970: 1_000)
  private let originalId = UUID(uuidString: "4dce31e5-1bca-4d93-a469-7d25213ff456")!

  private func grant(_ generation: Int64 = 4) -> ShareGrantEnvelope {
    ShareGrantEnvelope(schemaVersion: "native-share-grant-vault.v1",
      grant: "ppig1_" + String(repeating: "a", count: 43), generation: generation,
      installationGeneration: UUID(uuidString: "52d0d23a-0ed4-49ec-9417-146283c28d56")!,
      expiresAt: instant.addingTimeInterval(3_600), ledgerHmacKey: String(repeating: "A", count: 43))
  }

  private func unscopedEntry() throws -> ShareLedgerEntry {
    let scoped = try ShareLedgerContract.prepare(entries: [], url: url, grant: grant(),
      profile: .legacy, now: instant, newRequestId: originalId).entries[0]
    return ShareLedgerEntry(grantGeneration: scoped.grantGeneration, keyedUrlDigest: scoped.keyedUrlDigest,
      clientRequestId: scoped.clientRequestId, createdAt: scoped.createdAt)
  }

  @MainActor
  func testTikTokCapabilityProtectsJournalAndReusesUnknownRequest() async throws {
    let post = try SharedPost.parse("도토링크에서 확인하기\nhttps://www.tiktok.com/@pinpop/photo/1234?x=1")
    XCTAssertEqual(post.url.absoluteString, "https://www.tiktok.com/@pinpop/photo/1234")
    XCTAssertEqual(post.source, .tiktok)
    XCTAssertEqual(try SharedPost.parse("https://vt.tiktok.com/AbC9/").url.absoluteString, "https://vt.tiktok.com/AbC9")
    XCTAssertThrowsError(try SharedPost.parse("https://vt.tiktok.com/AbC9/ https://www.instagram.com/p/DemoPlace1X/"))

    let enabled = #"{"schemaVersion":"extraction-source-capabilities.v1","tiktokAdmission":"ENABLED"}"#
    let different = #"{"schemaVersion":"extraction-source-capabilities.v1","tiktokAdmission":"DISABLED"}"#
    XCTAssertFalse(ShareStrictJSON.enablesTikTok(Data((String(enabled.dropLast()) + #","tiktokAdmission":"ENABLED"}"#).utf8)))
    var ledger: [ShareLedgerEntry] = []
    var attempts: [UUID] = []
    var receipts: [ShareSubmission] = []
    for cap in [different, enabled, different, enabled] {
      let receipt = await ShareSubmissionFlow.run(prepare: {
        let next = try ShareLedgerContract.prepare(entries: ledger, url: post.url, grant: grant(),
          profile: .naver, sourceContract: post.source, now: instant)
        ledger = next.entries
        return ShareVault.Submission(grant: grant(), clientRequestId: next.requestId,
          replaysUnscoped: next.replaysUnscoped, completionPolicy: next.completionPolicy, sourceContract: next.sourceContract)
      }, recover: { _ in
        XCTFail("TikTok must not rotate an UNKNOWN request")
        throw ShareContractError.invalid
      }, send: { submission, budget in
        XCTAssertEqual(submission.sourceContract, .tiktok)
        XCTAssertGreaterThan(budget, 0)
        attempts.append(submission.clientRequestId)
        return attempts.count == 1 ? .unknown : .accepted
      }, tiktokCheck: { budget in
        XCTAssertGreaterThan(budget, 0)
        XCTAssertLessThanOrEqual(budget, 1)
        return ShareStrictJSON.enablesTikTok(Data(cap.utf8))
      })
      receipts.append(receipt)
      XCTAssertEqual(ledger.count, attempts.isEmpty ? 0 : 1)
    }
    XCTAssertEqual(receipts, [.tiktokDisabled, .unknown, .tiktokDisabled, .accepted])
    XCTAssertEqual(attempts.count, 2)
    XCTAssertEqual(Set(attempts).count, 1)
  }

  @MainActor
  func testYoutubeAcceptsOnlyOneSupportedVideo() throws {
    let canonical = "https://www.youtube.com/watch?v=DemoPlace3X"
    for submitted in [canonical, "https://m.youtube.com/shorts/DemoPlace3X?si=fixture",
                      "https://youtu.be/DemoPlace3X?t=12"] {
      let post = try SharedPost.parse("영상 공유\n" + submitted)
      XCTAssertEqual(post.url.absoluteString, canonical)
      XCTAssertEqual(post.submittedURL, submitted)
      XCTAssertEqual(post.source, .youtube)
    }
    for submitted in ["https://www.youtube.com/watch?v=DemoPlace3X&v=aaaaaaaaaaa",
                      "https://www.youtube.com/watch?%76=DemoPlace3X",
                      "https://www.youtube.com:444/watch?v=DemoPlace3X",
                      "https://www.youtube.com.evil.invalid/watch?v=DemoPlace3X",
                      "https://youtu.be/DemoPlace3X/more", "https://youtu.be/aZjf7XjCkD%55",
                      "https://www.youtube.com/playlist?list=some", canonical + " " + canonical] {
      XCTAssertThrowsError(try SharedPost.parse(submitted))
    }
    XCTAssertNil(ShareStrictJSON.youtubeAdmission(Data(#"{"schemaVersion":"extraction-source-capabilities.v2","tiktokAdmission":"ENABLED","youtubeAdmission":"ENABLED","youtubeAdmission":"DISABLED"}"#.utf8)))
  }

  @MainActor
  func testYoutubeExtensionUsesSocialCapabilityAndReplaysUnknownWithTheSameKey() async throws {
    let origin = try XCTUnwrap(ProcessInfo.processInfo.environment["PINPOP_YOUTUBE_TEST_ORIGIN"].flatMap(URL.init(string:)))
    let post = try SharedPost.parse("https://youtu.be/DemoPlace3X?t=12&note=맛집")
    let client = ShareClient(origin: origin, profile: .naver)
    let capability = ShareTikTokCapabilityClient(origin: origin)
    var ledger: [ShareLedgerEntry] = []
    var submissions: [UUID] = []
    var results: [ShareSubmission] = []
    func prepare(allowNew: Bool) throws -> ShareVault.Submission {
        let next = try ShareLedgerContract.prepare(entries: ledger, url: post.url, grant: grant(),
          profile: .naver, sourceContract: post.source, now: instant, allowNew: allowNew, submittedURL: post.submittedURL)
        ledger = next.entries
        return ShareVault.Submission(grant: grant(), clientRequestId: next.requestId,
          replaysUnscoped: next.replaysUnscoped, completionPolicy: next.completionPolicy, sourceContract: next.sourceContract)
    }
    for _ in 0..<5 {
      let result = await ShareSubmissionFlow.run(prepare: { try prepare(allowNew: true) }, recover: { _ in
        XCTFail("Unexpected journal rotation")
        throw ShareContractError.invalid
      }, send: { submission, timeout in
        submissions.append(submission.clientRequestId)
        return await client.submit(url: post.url, requestId: submission.clientRequestId, grant: "test-youtube",
          timeout: timeout, completionPolicy: submission.completionPolicy, sourceContract: submission.sourceContract,
          submittedURL: post.submittedURL)
      }, youtubeCheck: { timeout in
        await capability.youtubeAdmission(timeout: timeout)
      }, prepareYoutubeReplay: { try prepare(allowNew: false) })
      results.append(result)
    }
    XCTAssertEqual(results, [.youtubeDisabled, .youtubeDisabled, .unknown, .accepted, .accepted])
    XCTAssertEqual(submissions.count, 3)
    XCTAssertEqual(Set(submissions).count, 1)
    XCTAssertEqual(ledger.first?.sourceContract, .youtube)
    let escaped = try SharedPost.parse("https://youtu.be/DemoPlace3X?t=12&note=%EB%A7%9B%EC%A7%91")
    XCTAssertEqual(escaped.url, post.url)
    XCTAssertThrowsError(try ShareLedgerContract.prepare(entries: ledger, url: escaped.url, grant: grant(),
      profile: .naver, sourceContract: escaped.source, now: instant, allowNew: false, submittedURL: escaped.submittedURL)) { error in
      XCTAssertEqual(error as? ShareContractError, .noPendingYoutubeShare)
    }
  }

  @MainActor
  func testTikTokExtensionUsesHTTPSBeforeJournalingAndReplaysTheSameKey() async throws {
    let origin = try XCTUnwrap(ProcessInfo.processInfo.environment["PINPOP_TIKTOK_TEST_ORIGIN"].flatMap(URL.init(string:)))
    let post = try SharedPost.parse("공유한 사진 https://www.tiktok.com/@pinpop/photo/1234?share=1")
    let client = ShareClient(origin: origin, profile: .naver)
    let capability = ShareTikTokCapabilityClient(origin: origin)
    var ledger: [ShareLedgerEntry] = []
    var prepared = 0
    var requests: [UUID] = []
    var results: [ShareSubmission] = []
    for _ in 0..<4 {
      let outcome = await ShareSubmissionFlow.run(prepare: {
        prepared += 1
        let selected = try ShareLedgerContract.prepare(entries: ledger, url: post.url, grant: grant(),
          profile: .naver, sourceContract: .tiktok, now: instant)
        ledger = selected.entries
        return ShareVault.Submission(grant: grant(), clientRequestId: selected.requestId,
          replaysUnscoped: selected.replaysUnscoped, completionPolicy: selected.completionPolicy,
          sourceContract: selected.sourceContract)
      }, recover: { _ in
        XCTFail("unexpected journal rotation")
        throw ShareContractError.invalid
      }, send: { submission, timeout in
        requests.append(submission.clientRequestId)
        return await client.submit(url: post.url, requestId: submission.clientRequestId, grant: "test-tiktok",
          timeout: timeout, completionPolicy: submission.completionPolicy, sourceContract: submission.sourceContract)
      }, tiktokCheck: { timeout in
        await capability.permitsShare(timeout: timeout)
      })
      results.append(outcome)
    }
    XCTAssertEqual(results, [.tiktokDisabled, .unknown, .tiktokDisabled, .accepted])
    XCTAssertEqual(prepared, 2)
    XCTAssertEqual(ledger.count, 1)
    XCTAssertEqual(requests.count, 2)
    XCTAssertEqual(Set(requests).count, 1)
  }

  func testNewNaverPolicyIsFrozenAndOldScopedRequestsStayManual() throws {
    let fresh = try ShareLedgerContract.prepare(entries: [], url: url, grant: grant(), profile: .naver, now: instant)
    XCTAssertEqual(fresh.completionPolicy, .hybrid)
    XCTAssertEqual(fresh.entries[0].completionPolicy, .hybrid)
    let replay = try ShareLedgerContract.prepare(entries: fresh.entries, url: url, grant: grant(), profile: .naver, now: instant)
    XCTAssertEqual(replay.requestId, fresh.requestId)
    XCTAssertEqual(replay.completionPolicy, .hybrid)
    let entry = fresh.entries[0]
    let old = ShareLedgerEntry(grantGeneration: entry.grantGeneration, keyedUrlDigest: entry.keyedUrlDigest, clientRequestId: entry.clientRequestId, createdAt: entry.createdAt, profile: .naver)
    let oldReplay = try ShareLedgerContract.prepare(entries: [old], url: url, grant: grant(), profile: .naver, now: instant)
    XCTAssertEqual(oldReplay.requestId, old.clientRequestId)
    XCTAssertNil(oldReplay.completionPolicy)
    let oldUnscoped = try unscopedEntry()
    let migrated = try ShareLedgerContract.afterConfirmedConflict(entries: [oldUnscoped], url: url, grant: grant(), profile: .naver, originalRequestId: originalId, now: instant)
    XCTAssertNil(migrated.completionPolicy)
    let encoder = JSONEncoder(); encoder.dateEncodingStrategy = .iso8601
    let decoder = JSONDecoder(); decoder.dateDecodingStrategy = .iso8601
    XCTAssertEqual(try decoder.decode([ShareLedgerEntry].self, from: encoder.encode(fresh.entries)), fresh.entries)
    XCTAssertFalse(String(decoding: try encoder.encode([old]), as: UTF8.self).contains("completionPolicy"))
  }

  func testActualHybridAndHistoricalManualHTTPHeaderPreserveReceiptAndBody() async throws {
    let origin = try XCTUnwrap(ProcessInfo.processInfo.environment["PINPOP_SHARE_TEST_ORIGIN"].flatMap(URL.init(string:)))
    let client = ShareClient(origin: origin, profile: .naver)
    let manual = await client.submit(url: url, requestId: originalId, grant: "test-manual")
    XCTAssertEqual(manual, .accepted)
    let hybrid = await client.submit(url: url, requestId: originalId, grant: "test-hybrid", completionPolicy: .hybrid)
    XCTAssertEqual(hybrid, .accepted)
  }

  func testUsernamePathsNormalizeToExistingCanonicalURLs() throws {
    for route in ["p", "reel", "reels"] {
      for username in ["_ttochi__ct", "a.b_9", "a", String(repeating: "a", count: 30)] {
        let raw = "https://www.instagram.com/\(username)/\(route)/DemoPlace1X/?igsh=fixture#caption"
        XCTAssertEqual(try InstagramShareURL.parse(raw).absoluteString,
          "https://www.instagram.com/\(route)/DemoPlace1X/")
      }
      XCTAssertEqual(try InstagramShareURL.parse("https://m.instagram.com/\(route)/DemoPlace1X").absoluteString,
        "https://m.instagram.com/\(route)/DemoPlace1X/")
    }
  }

  func testUsernameInputPreservesRejectionBoundaries() {
    let invalid = [
      "http://www.instagram.com/name/p/DemoPlace1X/",
      "https://user@www.instagram.com/name/p/DemoPlace1X/",
      "https://www.instagram.com.evil.test/name/p/DemoPlace1X/",
      "https://www.instagram.com:8443/name/p/DemoPlace1X/",
      "https://www.instagram.com/%6eame/p/DemoPlace1X/",
      "https://www.instagram.com/name/p/abc/",
      "https://www.instagram.com/name/p/DemoPlace1X/extra/",
      "https://www.instagram.com/name//p/DemoPlace1X/",
      "https://www.instagram.com/name/P/DemoPlace1X/",
    ] + [".", "..", "bad-name", "한글", "share", "SHARE", "", String(repeating: "a", count: 31)]
      .map { "https://www.instagram.com/\($0)/p/DemoPlace1X/" }
    for raw in invalid { XCTAssertThrowsError(try InstagramShareURL.parse(raw), raw) }
    XCTAssertThrowsError(try InstagramShareURL.parse(url.absoluteString + "?q=" + String(repeating: "a", count: 2_048)))
  }

  func testNewEntriesAreProfileScopedButKeepTheExistingURLHMAC() throws {
    var entries: [ShareLedgerEntry] = []
    var ids = Set<UUID>()
    for profile in [ShareIngestionProfile.legacy, .quality, .naver] {
      let prepared = try ShareLedgerContract.prepare(entries: entries, url: url, grant: grant(),
        profile: profile, now: instant)
      XCTAssertTrue(prepared.inserted)
      XCTAssertFalse(prepared.replaysUnscoped)
      ids.insert(prepared.requestId)
      entries = prepared.entries
      let replay = try ShareLedgerContract.prepare(entries: entries, url: url, grant: grant(),
        profile: profile, now: instant.addingTimeInterval(1))
      XCTAssertEqual(replay.requestId, prepared.requestId)
      XCTAssertFalse(replay.inserted)
    }
    XCTAssertEqual(ids.count, 3)
    XCTAssertEqual(Set(entries.map(\.keyedUrlDigest)).count, 1)
    XCTAssertEqual(entries[0].keyedUrlDigest, try unscopedEntry().keyedUrlDigest)
  }

  func testLegacyLedgerDecodesWithoutProfileAndUnknownProfileFailsClosed() throws {
    let entry = try unscopedEntry()
    let encoder = JSONEncoder(); encoder.dateEncodingStrategy = .iso8601
    let encoded = try encoder.encode([entry])
    let text = String(decoding: encoded, as: UTF8.self)
    XCTAssertFalse(text.contains("profile"))
    XCTAssertFalse(text.contains("instagram.com"))
    let decoder = JSONDecoder(); decoder.dateDecodingStrategy = .iso8601
    XCTAssertEqual(try decoder.decode([ShareLedgerEntry].self, from: encoded), [entry])
    var object = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [[String: Any]])
    object[0]["profile"] = "UNKNOWN"
    XCTAssertThrowsError(try decoder.decode([ShareLedgerEntry].self,
      from: JSONSerialization.data(withJSONObject: object)))
  }

  func testUnscopedReplayMigratesOnlyAfterConfirmedConflictAndConcurrentMigrationReusesKey() throws {
    let old = try unscopedEntry()
    let prepared = try ShareLedgerContract.prepare(entries: [old], url: url, grant: grant(),
      profile: .naver, now: instant)
    XCTAssertEqual(prepared.requestId, originalId)
    XCTAssertTrue(prepared.replaysUnscoped)
    XCTAssertFalse(prepared.inserted)
    XCTAssertEqual(prepared.entries, [old])
    let recovered = try ShareLedgerContract.afterConfirmedConflict(entries: prepared.entries,
      url: url, grant: grant(), profile: .naver, originalRequestId: originalId, now: instant)
    XCTAssertNotEqual(recovered.requestId, originalId)
    XCTAssertEqual(recovered.entries.count, 2)
    XCTAssertEqual(recovered.entries[0], old)
    XCTAssertEqual(recovered.entries[1].profile, .naver)
    let concurrent = try ShareLedgerContract.afterConfirmedConflict(entries: recovered.entries,
      url: url, grant: grant(), profile: .naver, originalRequestId: originalId, now: instant)
    XCTAssertEqual(concurrent.requestId, recovered.requestId)
    XCTAssertFalse(concurrent.inserted)
    let preferred = try ShareLedgerContract.prepare(entries: recovered.entries,
      url: url, grant: grant(), profile: .naver, now: instant)
    XCTAssertEqual(preferred.requestId, recovered.requestId)
    XCTAssertFalse(preferred.replaysUnscoped)
  }

  func testMigrationRechecksOriginalEntryGrantAndAge() throws {
    let old = try unscopedEntry()
    for (entries, envelope, request, now) in [
      ([], grant(), originalId, instant),
      ([old], grant(5), originalId, instant),
      ([old], grant(), UUID(), instant),
      ([old], grant(), originalId, instant.addingTimeInterval(900)),
    ] {
      XCTAssertThrowsError(try ShareLedgerContract.afterConfirmedConflict(entries: entries,
        url: url, grant: envelope, profile: .naver, originalRequestId: request, now: now))
    }
    XCTAssertThrowsError(try ShareLedgerContract.afterConfirmedConflict(entries: [old],
      url: URL(string: "https://www.instagram.com/p/Other123/")!, grant: grant(),
      profile: .naver, originalRequestId: originalId, now: instant))
  }

  func testEightEntryLimitPreservesExistingEntriesAndAllowsReplayAndExpiry() throws {
    let old = try unscopedEntry()
    var entries = [old]
    for index in 0..<7 {
      entries = try ShareLedgerContract.prepare(entries: entries,
        url: URL(string: "https://www.instagram.com/p/Other\(index)/")!,
        grant: grant(), profile: .naver, now: instant).entries
    }
    let full = entries
    XCTAssertEqual(try ShareLedgerContract.prepare(entries: full, url: url, grant: grant(),
      profile: .naver, now: instant).requestId, originalId)
    XCTAssertThrowsError(try ShareLedgerContract.prepare(entries: full,
      url: URL(string: "https://www.instagram.com/p/Ninth12/")!, grant: grant(),
      profile: .naver, now: instant)) { XCTAssertEqual($0 as? ShareContractError, .ledgerFull) }
    XCTAssertThrowsError(try ShareLedgerContract.afterConfirmedConflict(entries: full,
      url: url, grant: grant(), profile: .naver, originalRequestId: originalId, now: instant)) {
      XCTAssertEqual($0 as? ShareContractError, .ledgerFull)
    }
    XCTAssertEqual(entries, full)
    let expired = try ShareLedgerContract.prepare(entries: full, url: url, grant: grant(),
      profile: .naver, now: instant.addingTimeInterval(900))
    XCTAssertEqual(expired.entries.count, 1)
    XCTAssertTrue(expired.inserted)
  }

  private func response(_ status: Int = 409, contentType: String = "application/problem+json",
                        cacheControl: String = "no-store") -> HTTPURLResponse {
    HTTPURLResponse(url: URL(string: "https://api.example.test/api/v3/native-share-ingestions")!,
      statusCode: status, httpVersion: "HTTP/1.1",
      headerFields: ["Content-Type": contentType, "Cache-Control": cacheControl])!
  }

  private func conflictProblem() -> [String: Any] {
    ["type": "https://pinpop.example/problems/extraction-job", "title": "Extraction job request failed",
     "status": 409, "code": "IDEMPOTENCY_CONFLICT", "retryable": false]
  }

  func testOnlyTheExactTyped409AuthorizesRecovery() throws {
    let data = try JSONSerialization.data(withJSONObject: conflictProblem())
    XCTAssertEqual(ShareHTTPResponse.classify(response(), data: data, requestId: originalId), .idempotencyConflict)
    for http in [response(400), response(contentType: "application/json"),
                 response(cacheControl: "public"), response(cacheControl: "x-no-store")] {
      XCTAssertNotEqual(ShareHTTPResponse.classify(http, data: data, requestId: originalId), .idempotencyConflict)
    }
    let mutations: [(String, Any?)] = [
      ("type", "https://other.example/problem"), ("title", "other"), ("status", 202),
      ("code", "SOME_CONFLICT"), ("retryable", true), ("retryable", 0),
      ("extra", "unexpected"), ("code", nil),
    ]
    for (key, value) in mutations {
      var problem = conflictProblem(); problem[key] = value
      XCTAssertEqual(ShareHTTPResponse.classify(response(),
        data: try JSONSerialization.data(withJSONObject: problem), requestId: originalId), .rejected)
    }
    for bad in [Data(), Data("{invalid".utf8), Data(repeating: 32, count: 8_193)] {
      XCTAssertNotEqual(ShareHTTPResponse.classify(response(), data: bad, requestId: originalId), .idempotencyConflict)
    }
  }

  @MainActor
  func testMalformedConflictWireNeverRotatesOrResends() async throws {
    let raw = String(decoding: try JSONSerialization.data(withJSONObject: conflictProblem(),
      options: [.sortedKeys]), as: UTF8.self)
    let duplicate = raw.replacingOccurrences(of: "\"code\":\"IDEMPOTENCY_CONFLICT\"",
      with: "\"code\":\"OTHER\",\"code\":\"IDEMPOTENCY_CONFLICT\"")
    let escapedDuplicate = raw.replacingOccurrences(of: "\"code\":\"IDEMPOTENCY_CONFLICT\"",
      with: "\"code\":\"OTHER\",\"co\\u0064e\":\"IDEMPOTENCY_CONFLICT\"")
    let trailingComma = String(raw.dropLast()) + ",}"
    let malformed = [Data(duplicate.utf8), Data(escapedDuplicate.utf8), Data(trailingComma.utf8),
      try XCTUnwrap(raw.data(using: .utf16LittleEndian)),
      try XCTUnwrap(raw.data(using: .utf16BigEndian)),
      try XCTUnwrap(raw.data(using: .utf32LittleEndian)),
      try XCTUnwrap(raw.data(using: .utf32BigEndian)), Data(raw.utf8) + Data("x".utf8)]
    let old = ShareVault.Submission(grant: grant(), clientRequestId: originalId, replaysUnscoped: true)
    for data in malformed {
      var sends = 0
      let result = await ShareSubmissionFlow.run(prepare: { old }, recover: { _ in
        XCTFail("malformed response must preserve original key"); return old
      }, send: { _, _ in
        sends += 1
        return ShareHTTPResponse.classify(response(), data: data, requestId: originalId)
      })
      XCTAssertEqual(result, .rejected)
      XCTAssertEqual(sends, 1)
    }
    let escapedKey = raw.replacingOccurrences(of: "\"code\":", with: "\"co\\u0064e\":")
    XCTAssertEqual(ShareHTTPResponse.classify(response(), data: Data(escapedKey.utf8),
      requestId: originalId), .idempotencyConflict)
  }

  func testAcceptedReceiptValidationStillRequiresExact202AndMatchingRequest() throws {
    let data = try JSONSerialization.data(withJSONObject: [
      "schemaVersion": "native-share-ingestion-receipt.v1",
      "clientRequestId": originalId.uuidString.lowercased(), "acceptedAt": "2026-10-19T00:00:00Z",
    ])
    let accepted = response(202, contentType: "application/json")
    XCTAssertEqual(ShareHTTPResponse.classify(accepted, data: data, requestId: originalId), .accepted)
    XCTAssertEqual(ShareHTTPResponse.classify(accepted, data: data, requestId: UUID()), .unknown)
    XCTAssertEqual(ShareHTTPResponse.classify(response(202), data: data, requestId: originalId), .unknown)
    XCTAssertEqual(ShareHTTPResponse.classify(response(503), data: data, requestId: originalId), .unknown)
  }

  @MainActor
  func testRecoveryUsesOneRemainingBudgetAndAtMostOneNewKey() async {
    let old = ShareVault.Submission(grant: grant(), clientRequestId: originalId, replaysUnscoped: true)
    let migrated = ShareVault.Submission(grant: grant(), clientRequestId: UUID(), replaysUnscoped: false)
    var time: TimeInterval = 100
    var sent: [(UUID, TimeInterval)] = []
    var recovered = 0
    let result = await ShareSubmissionFlow.run(prepare: { old }, recover: {
      XCTAssertEqual($0.clientRequestId, old.clientRequestId); recovered += 1; return migrated
    }, send: { submission, budget in
      sent.append((submission.clientRequestId, budget)); time += 3.5
      return .idempotencyConflict
    }, now: { time })
    XCTAssertEqual(result, .rejected)
    XCTAssertEqual(recovered, 1)
    XCTAssertEqual(sent.map(\.0), [old.clientRequestId, migrated.clientRequestId])
    XCTAssertEqual(sent.map(\.1), [5, 1.5])
  }

  @MainActor
  func testConfirmedConflictCanRecoverAndAnUnknownRetryKeepsTheMigratedKey() async throws {
    for retryResult in [ShareSubmission.accepted, .unknown] {
      var entries = [try unscopedEntry()]
      let old = ShareVault.Submission(grant: grant(), clientRequestId: originalId, replaysUnscoped: true)
      var posted: [UUID] = []
      let result = await ShareSubmissionFlow.run(prepare: { old }, recover: { previous in
        let selection = try ShareLedgerContract.afterConfirmedConflict(entries: entries,
          url: url, grant: previous.grant, profile: .naver,
          originalRequestId: previous.clientRequestId, now: instant)
        entries = selection.entries
        return ShareVault.Submission(grant: previous.grant,
          clientRequestId: selection.requestId, replaysUnscoped: false)
      }, send: { submission, _ in
        posted.append(submission.clientRequestId)
        return posted.count == 1 ? .idempotencyConflict : retryResult
      })
      XCTAssertEqual(result, retryResult)
      XCTAssertEqual(posted.count, 2)
      XCTAssertNotEqual(posted[0], posted[1])
      let replay = try ShareLedgerContract.prepare(entries: entries, url: url, grant: grant(),
        profile: .naver, now: instant)
      XCTAssertEqual(replay.requestId, posted[1])
      XCTAssertFalse(replay.replaysUnscoped)
    }
  }

  @MainActor
  func testConflictRecoveryAtCapacityStopsWithLimitGuidance() async {
    let old = ShareVault.Submission(grant: grant(), clientRequestId: originalId, replaysUnscoped: true)
    var sends = 0
    let result = await ShareSubmissionFlow.run(prepare: { old }, recover: { _ in
      throw ShareContractError.ledgerFull
    }, send: { _, _ in sends += 1; return .idempotencyConflict })
    XCTAssertEqual(result, .limitReached)
    XCTAssertEqual(sends, 1)
  }

  @MainActor
  func testMigrationThatConsumesRemainingBudgetDoesNotSendAgain() async {
    let old = ShareVault.Submission(grant: grant(), clientRequestId: originalId, replaysUnscoped: true)
    var time: TimeInterval = 0
    var sends = 0
    let result = await ShareSubmissionFlow.run(prepare: { old }, recover: { _ in
      time = 5
      return ShareVault.Submission(grant: old.grant, clientRequestId: UUID(), replaysUnscoped: false)
    }, send: { _, _ in sends += 1; return .idempotencyConflict }, now: { time })
    XCTAssertEqual(result, .unknown)
    XCTAssertEqual(sends, 1)
  }

  @MainActor
  func testUnknownAndTerminalResponsesNeverRotateTheOriginalKey() async {
    for outcome in [ShareSubmission.unknown, .accepted, .rejected] {
      let old = ShareVault.Submission(grant: grant(), clientRequestId: originalId, replaysUnscoped: true)
      var sends = 0
      let result = await ShareSubmissionFlow.run(prepare: { old }, recover: { _ in
        XCTFail("must preserve original key"); return old
      }, send: { submission, _ in
        sends += 1; XCTAssertEqual(submission.clientRequestId, old.clientRequestId); return outcome
      })
      XCTAssertEqual(result, outcome)
      XCTAssertEqual(sends, 1)
    }
  }

  @MainActor
  func testScopedConflictDoesNotMigrateAndExpiredBudgetDoesNotRetry() async {
    for scoped in [false, true] {
      let original = ShareVault.Submission(grant: grant(), clientRequestId: originalId, replaysUnscoped: !scoped)
      var time: TimeInterval = 0
      var sends = 0
      let result = await ShareSubmissionFlow.run(prepare: { original }, recover: { _ in
        XCTFail("no migration allowed"); return original
      }, send: { _, _ in sends += 1; time = 6; return .idempotencyConflict }, now: { time })
      XCTAssertEqual(result, scoped ? .rejected : .unknown)
      XCTAssertEqual(sends, 1)
    }
  }

  @MainActor
  func testUnavailableGrantAsksToOpenTheAppWithoutSending() async {
    let result = await ShareSubmissionFlow.run(prepare: { throw ShareContractError.grantUnavailable }, recover: {
      XCTFail("must not recover"); return $0
    }, send: { _, _ in XCTFail("must not POST"); return .accepted })
    XCTAssertEqual(result, .setupRequired)
  }

  func testUnauthorizedGrantAsksToOpenTheAppWhileOtherClientErrorsStayGeneric() {
    XCTAssertEqual(ShareHTTPResponse.classify(response(401), data: Data(), requestId: originalId), .setupRequired)
    for status in [400, 403, 404, 413, 415, 422] {
      XCTAssertEqual(ShareHTTPResponse.classify(response(status), data: Data(), requestId: originalId), .rejected)
    }
  }

  @MainActor
  func testLedgerFullHasDedicatedOutcomeAndNeverSendsOrRecovers() async {
    let result = await ShareSubmissionFlow.run(prepare: { throw ShareContractError.ledgerFull }, recover: {
      XCTFail("must not recover"); return $0
    }, send: { _, _ in XCTFail("must not POST"); return .accepted })
    XCTAssertEqual(result, .limitReached)
  }

  @MainActor
  func testCancelledFlowNeverRotatesAfterConflict() async {
    let old = ShareVault.Submission(grant: grant(), clientRequestId: originalId, replaysUnscoped: true)
    var sends = 0
    let result = await ShareSubmissionFlow.run(prepare: { old }, recover: { _ in
      XCTFail("cancelled conflict must not migrate"); return old
    }, send: { _, _ in
      sends += 1
      withUnsafeCurrentTask { $0?.cancel() }
      return .idempotencyConflict
    })
    XCTAssertEqual(result, .unknown)
    XCTAssertEqual(sends, 1)
  }
  @MainActor
  func testRequiredPolicyDoesNotPrepareOrSendAndPolicyTimeUsesOriginalBudget() async {
    let original=ShareVault.Submission(grant:grant(),clientRequestId:originalId,replaysUnscoped:false)
    var prepared=0, sends=0
    var time:TimeInterval=100
    let blocked=await ShareSubmissionFlow.run(prepare:{prepared += 1;return original},recover:{$0},
      send:{_,_ in sends += 1;return .accepted},now:{time},policyCheck:{budget in
        XCTAssertEqual(budget,1);time += 1;return true
      })
    XCTAssertEqual(blocked,.updateRequired);XCTAssertEqual(prepared,0);XCTAssertEqual(sends,0)
    time=100
    let allowed=await ShareSubmissionFlow.run(prepare:{prepared += 1;return original},recover:{$0},
      send:{submission,budget in
        sends += 1;XCTAssertEqual(submission.clientRequestId,self.originalId);XCTAssertEqual(budget,4);return .unknown
      },now:{time},policyCheck:{_ in time += 1;return false})
    XCTAssertEqual(allowed,.unknown);XCTAssertEqual(prepared,1);XCTAssertEqual(sends,1)
  }

}
