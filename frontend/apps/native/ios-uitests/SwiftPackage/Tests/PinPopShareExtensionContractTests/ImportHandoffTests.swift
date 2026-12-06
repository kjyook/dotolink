import Foundation
import XCTest
@testable import PinPopShareExtensionContract

final class ImportHandoffTests: XCTestCase {
  let install = "20000000-0000-4000-8000-000000000001"
  let anonymousId = "20000000-0000-4000-8000-000000000002"
  let ownerId = "20000000-0000-4000-8000-000000000003"
  let at: Int64 = 1_790_000_000_000

  @MainActor
  func testPolicyRequiredDoesNotPublishOrReplaceExistingHandoff() async throws {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: root) }
    let store = PinPopImportHandoffStore(root: root)
    let owner = PinPopImportBinding(installationGeneration: install, bindingId: ownerId, state: .authenticated, revision: 1)
    XCTAssertTrue(try store.transition(from: nil, to: owner, retaining: .drop, now: at))
    try store.publish(url: "https://naver.me/AbCd1234", now: at)
    let existing = try XCTUnwrap(store.peek(for: owner, now: at))
    var publishes = 0
    let result = await ShareReleasePolicyGate.run(deadline: 5, now: { 0 }, check: { budget in
      XCTAssertEqual(budget, 1); return true
    }, blocked: "updateRequired", expired: "unknown") {
      publishes += 1
      try? store.publish(url: "https://naver.me/IjKl5678", now: self.at)
      return "accepted"
    }
    XCTAssertEqual(result, "updateRequired"); XCTAssertEqual(publishes, 0)
    XCTAssertEqual(try store.peek(for: owner, now: at)?.handoffId, existing.handoffId)
    var clock: TimeInterval = 0
    let expired = await ShareReleasePolicyGate.run(deadline: 5, now: { clock }, check: { _ in
      clock = 5; return false
    }, blocked: "updateRequired", expired: "unknown") { publishes += 1; return "accepted" }
    XCTAssertEqual(expired, "unknown"); XCTAssertEqual(publishes, 0)
  }

  func testSingleNaverURLRequiresExactHostAndPath() {
    XCTAssertEqual(ImportHandoffContract.url(from: "[네이버지도]\n목록\nhttps://naver.me/AbCd1234"), "https://naver.me/AbCd1234")
    for text in ["https://naver.me.evil.test/AbCd1234", "https://naver.me/AbCd1234?q=1",
                 "https://naver.me/AbCd1234 https://instagram.com/p/ABCD/", "https://user@naver.me/AbCd1234"] {
      XCTAssertNil(ImportHandoffContract.url(from: text))
    }
  }

  func testClaimAndOldConsumeCannotDeleteLatestShare() throws {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: root) }
    let extensionStore = PinPopImportHandoffStore(root: root)
    let hostStore = PinPopImportHandoffStore(root: root)
    let anonymous = PinPopImportBinding(installationGeneration: install, bindingId: anonymousId, state: .anonymous, revision: 1)
    let pending = PinPopImportBinding(installationGeneration: install, bindingId: anonymousId, state: .unknown, revision: 2)
    let owner = PinPopImportBinding(installationGeneration: install, bindingId: ownerId, state: .authenticated, revision: 3)
    XCTAssertTrue(try hostStore.transition(from: nil, to: anonymous, retaining: .drop, now: at))
    try extensionStore.publish(url: "https://naver.me/AbCd1234", now: at)
    XCTAssertTrue(try hostStore.hasPending(for: anonymous, now: at))
    XCTAssertNil(try hostStore.peek(for: anonymous, now: at))
    XCTAssertTrue(try hostStore.transition(from: anonymous, to: pending, retaining: .keep, now: at + 1))
    XCTAssertTrue(try hostStore.transition(from: pending, to: owner, retaining: .claimAnonymous, now: at + 1))
    let old = try XCTUnwrap(hostStore.peek(for: owner, now: at + 1))
    XCTAssertEqual(old.expiresAt, at + 900_000)
    try extensionStore.publish(url: "https://naver.me/IjKl5678", now: at + 2)
    XCTAssertFalse(try hostStore.consume(old.handoffId, for: owner, now: at + 2))
    let current = try XCTUnwrap(hostStore.peek(for: owner, now: at + 2))
    XCTAssertEqual(current.url, "https://naver.me/IjKl5678")
    XCTAssertTrue(try hostStore.consume(current.handoffId, for: owner, now: at + 2))
    XCTAssertNil(try hostStore.peek(for: owner, now: at + 2))
  }

  func testExpiryClockRollbackAndAccountFenceDiscardSlot() throws {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: root) }
    let store = PinPopImportHandoffStore(root: root)
    let owner = PinPopImportBinding(installationGeneration: install, bindingId: ownerId, state: .authenticated, revision: 1)
    let fence = PinPopImportBinding(installationGeneration: install, bindingId: anonymousId, state: .unknown, revision: 2)
    XCTAssertTrue(try store.transition(from: nil, to: owner, retaining: .drop, now: at))
    try store.publish(url: "https://naver.me/AbCd1234", now: at)
    XCTAssertThrowsError(try store.peek(for: owner, now: at - 1))
    XCTAssertNil(try store.peek(for: owner, now: at))
    try store.publish(url: "https://naver.me/AbCd1234", now: at)
    XCTAssertThrowsError(try store.peek(for: owner, now: at + 900_000))
    XCTAssertNil(try store.peek(for: owner, now: at + 900_000))
    try store.publish(url: "https://naver.me/AbCd1234", now: at)
    XCTAssertTrue(try store.transition(from: owner, to: fence, retaining: .drop, now: at))
    XCTAssertNil(try store.peek(for: owner, now: at))
    XCTAssertThrowsError(try store.publish(url: "https://naver.me/AbCd1234", now: at))
  }

  func testColdRestoreReportsRejectedShareOnceAndDropsRawURL() throws {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: root) }
    let store = PinPopImportHandoffStore(root: root)
    let file = root.appendingPathComponent("naver-import.v1.json")
    let owner = PinPopImportBinding(installationGeneration: install, bindingId: ownerId, state: .authenticated, revision: 1)
    let restoring = PinPopImportBinding(installationGeneration: install, bindingId: ownerId, state: .unknown, revision: 2)
    let restored = PinPopImportBinding(installationGeneration: install, bindingId: ownerId, state: .authenticated, revision: 3)
    let url = "https://naver.me/AbCd1234"
    for (now, corrupt) in [(at + 900_000, false), (at - 1, false), (at + 1, true)] {
      try? FileManager.default.removeItem(at: file)
      XCTAssertTrue(try store.transition(from: nil, to: owner, retaining: .drop, now: at))
      try store.publish(url: url, now: at)
      if corrupt {
        var record = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
        record["handoff"] = ["url": url, "invalid": true]
        try JSONSerialization.data(withJSONObject: record).write(to: file)
      }
      XCTAssertEqual(try store.binding(), owner)
      XCTAssertTrue(try store.transition(from: owner, to: restoring, retaining: .keep, now: now))
      XCTAssertFalse(try String(contentsOf: file, encoding: .utf8).contains("AbCd1234"))
      XCTAssertTrue(try store.transition(from: restoring, to: restored, retaining: .keep, now: now))
      XCTAssertThrowsError(try store.peek(for: restored, now: now))
      XCTAssertNil(try store.peek(for: restored, now: now))
    }
  }

  func testUnreadableBindingSignalsCorruptionAndRemovesBytes() throws {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: root) }
    let file = root.appendingPathComponent("naver-import.v1.json")
    try Data("{".utf8).write(to: file)
    let store = PinPopImportHandoffStore(root: root)
    XCTAssertThrowsError(try store.binding())
    XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
    XCTAssertNil(try store.binding())
  }
}
