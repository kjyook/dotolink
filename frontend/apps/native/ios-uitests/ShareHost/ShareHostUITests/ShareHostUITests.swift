import Network
import UIKit
import XCTest

final class ShareHostUITests: XCTestCase {
  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  func testShareExtensionAcceptsAndReturnsWithoutLaunchingContainingApp() throws {
    let containing = XCUIApplication(bundleIdentifier: "com.pinpop.verification")
    XCTAssertEqual(containing.state, .notRunning)

    let host = XCUIApplication(bundleIdentifier: "com.pinpop.verification.ShareHost")
    host.launch()
    XCTAssertTrue(host.staticTexts["seed-ready"].waitForExistence(timeout: 10))
    XCTAssertEqual(containing.state, .notRunning)
    host.buttons["share-button"].tap()

    let shareSheetApplications = [
      host,
      XCUIApplication(bundleIdentifier: "com.apple.springboard"),
    ]
    let pinPop = shareAction(
      in: shareSheetApplications,
      label: "도토링크",
      timeout: 10
    )
    if pinPop == nil {
      for (index, application) in shareSheetApplications.enumerated() {
        print("PinPop share sheet accessibility tree #\(index):\n\(application.debugDescription)")
      }
    }
    XCTAssertNotNil(pinPop, "도토링크 share action was not presented by UIActivityViewController")
    pinPop?.tap()
    // Match the copy in the same snapshot: a second label lookup can race the
    // unchanged two-second automatic dismissal on slower Simulator runs.
    let accepted = host.staticTexts.matching(NSPredicate(
      format: "identifier == %@ AND label == %@", "share-banner-title", "링크 수집 완료!"
    )).firstMatch
    XCTAssertTrue(accepted.waitForExistence(timeout: 10))
    XCTAssertFalse(host.staticTexts["share-banner-message"].exists)
    XCTAssertFalse(host.buttons["확인"].exists)
    XCTAssertFalse(host.buttons["앱에서 보기"].exists)

    XCTAssertTrue(host.staticTexts["share-returned"].waitForExistence(timeout: 15))
    XCTAssertEqual(containing.state, .notRunning)
  }

  func testNaverShareReturnsWithManualOpenInstructionsWithoutLaunchingApp() throws {
    try assertNaverShare(title: "핀팝을 열어 계속하기", knownBinding: true, completion: "share-returned")
  }

  func testNaverSharePromptsReshareWhenTheBindingIsUnknown() throws {
    try assertNaverShare(title: "네이버 링크를 다시 공유해 주세요", knownBinding: false, completion: "share-cancelled")
  }

  private func assertNaverShare(title: String, knownBinding: Bool, completion: String) throws {
    let containing = XCUIApplication(bundleIdentifier: "com.pinpop.verification")
    XCTAssertEqual(containing.state, .notRunning)
    let host = XCUIApplication(bundleIdentifier: "com.pinpop.verification.ShareHost")
    host.launchArguments = ["--verify-naver-handoff"]
    if !knownBinding { host.launchArguments.append("--verify-naver-binding-unknown") }
    host.launch()
    XCTAssertTrue(host.staticTexts["seed-ready"].waitForExistence(timeout: 10))
    host.buttons["share-button"].tap()
    let action = try XCTUnwrap(shareAction(
      in: [host, XCUIApplication(bundleIdentifier: "com.apple.springboard")],
      label: "도토링크", timeout: 10
    ))
    action.tap()
    let instruction = host.staticTexts.matching(NSPredicate(
      format: "identifier == %@ AND label == %@", "share-banner-title", title
    )).firstMatch
    XCTAssertTrue(instruction.waitForExistence(timeout: 10))
    XCTAssertEqual(containing.state, .notRunning)
    host.buttons["닫기"].tap()
    let returned = host.staticTexts[completion]
    if !knownBinding {
      XCTAssertTrue(instruction.waitForNonExistence(timeout: 10))
      XCTAssertEqual(containing.state, .notRunning)
      // iOS can return a cancelled extension to the system share sheet first.
      if !returned.exists {
        let dismiss = host.descendants(matching: .any)["PopoverDismissRegion"]
        XCTAssertTrue(dismiss.waitForExistence(timeout: 5))
        dismiss.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25)).tap()
      }
    }
    XCTAssertTrue(returned.waitForExistence(timeout: 10))
    XCTAssertEqual(containing.state, .notRunning)
  }

  // This focused test owns its loopback port; do not start the immediate-receipt
  // server used by testShareExtensionAcceptsAndReturnsWithoutLaunchingContainingApp.
  func testShareExtensionHidesLoadingBeforeDelayedAcceptance() throws {
    let submission = try HeldShareSubmission()
    defer { submission.stop() }
    wait(for: [submission.ready], timeout: 3)
    try submission.assertReady()

    let containing = XCUIApplication(bundleIdentifier: "com.pinpop.verification")
    XCTAssertEqual(containing.state, .notRunning)
    let host = XCUIApplication(bundleIdentifier: "com.pinpop.verification.ShareHost")
    host.launchArguments = ["--verify-share-transparency"]
    host.launch()
    XCTAssertTrue(host.staticTexts["seed-ready"].waitForExistence(timeout: 10))
    host.buttons["share-button"].tap()
    // Capture the ordinary OS share menu before selecting the extension (or
    // expanding More), so OS-owned dim/chrome is included in the reference.
    let shareMenu = host.descendants(matching: .any)
      .matching(NSPredicate(format: "label IN %@", ["More", "더 보기"])).firstMatch
    XCTAssertTrue(shareMenu.waitForExistence(timeout: 5), "OS share menu must be visible before reference capture")
    let sourceScene = captureShareScreen(named: "source-share-menu")
    let action = try XCTUnwrap(shareAction(
      in: [host, XCUIApplication(bundleIdentifier: "com.apple.springboard")],
      label: "도토링크", timeout: 10
    ))
    action.tap()

    // A received request with an unreleased response proves this is pending;
    // a fast accepted receipt cannot make these absence assertions pass.
    wait(for: [submission.received], timeout: 3)
    XCTAssertTrue(submission.isHoldingResponse)
    XCTAssertFalse(host.otherElements["share-banner-card"].exists)
    XCTAssertFalse(host.staticTexts["share-banner-title"].exists)
    XCTAssertFalse(host.staticTexts["공유하고 있어요…"].exists)
    XCTAssertFalse(host.staticTexts["share-banner-message"].exists)
    XCTAssertEqual(containing.state, .notRunning)
    let pending = captureShareScreen(named: "pending-no-panel")
    try assertSourceSceneVisible(pending, comparedWith: sourceScene, state: "pending")

    try submission.accept()
    // Match the copy in the same snapshot: a second label lookup can race the
    // unchanged two-second automatic dismissal on slower Simulator runs.
    let accepted = host.staticTexts.matching(NSPredicate(
      format: "identifier == %@ AND label == %@", "share-banner-title", "링크 수집 완료!"
    )).firstMatch
    XCTAssertTrue(accepted.waitForExistence(timeout: 3))
    let acceptedScreen = captureShareScreen(named: "accepted-no-panel")
    XCTAssertFalse(host.staticTexts["share-banner-message"].exists)
    try assertSourceSceneVisible(acceptedScreen, comparedWith: sourceScene, state: "accepted")
    XCTAssertTrue(host.staticTexts["share-returned"].waitForExistence(timeout: 15))
    XCTAssertEqual(containing.state, .notRunning)
  }

  private func captureShareScreen(named name: String) -> UIImage {
    let screenshot = XCUIScreen.main.screenshot()
    let attachment = XCTAttachment(screenshot: screenshot)
    attachment.name = name
    attachment.lifetime = .keepAlways
    add(attachment)
    return screenshot.image
  }

  private func assertSourceSceneVisible(
    _ image: UIImage, comparedWith source: UIImage, state: String
  ) throws {
    // Fixed upper/middle patches avoid menu, banner/shadow, host labels and
    // changing status-bar chrome. An old white form sheet covers these patches.
    let points: [CGPoint] = [
      CGPoint(x: 0.2, y: 0.18), CGPoint(x: 0.5, y: 0.18), CGPoint(x: 0.8, y: 0.18),
      CGPoint(x: 0.2, y: 0.30), CGPoint(x: 0.5, y: 0.30), CGPoint(x: 0.8, y: 0.30),
      CGPoint(x: 0.2, y: 0.38), CGPoint(x: 0.8, y: 0.38),
    ]
    for point in points {
      let reference = try colorPatch(source, at: point)
      let actual = try colorPatch(image, at: point)
      // First establish that the reference really is the blue source scene;
      // comparing two blank white screenshots must never pass this assertion.
      XCTAssertGreaterThan(reference[2] - reference[0], 0.25, "source marker missing at \(point)")
      XCTAssertGreaterThan(reference[1] - reference[0], 0.20, "source marker missing at \(point)")
      for channel in 0..<3 {
        XCTAssertEqual(actual[channel], reference[channel], accuracy: 0.08,
                       "\(state): opaque extension panel covers source scene at \(point), RGB \(actual) vs \(reference)")
      }
    }
  }

  private func colorPatch(_ image: UIImage, at point: CGPoint) throws -> [Double] {
    let cgImage = try XCTUnwrap(image.cgImage)
    let patch = try XCTUnwrap(cgImage.cropping(to: CGRect(
      x: (Double(cgImage.width) * point.x).rounded() - 2,
      y: (Double(cgImage.height) * point.y).rounded() - 2, width: 5, height: 5
    )))
    var bytes = [UInt8](repeating: 0, count: 5 * 5 * 4)
    try bytes.withUnsafeMutableBytes { buffer in
      let context = try XCTUnwrap(CGContext(
        data: buffer.baseAddress, width: 5, height: 5, bitsPerComponent: 8, bytesPerRow: 20,
        space: CGColorSpaceCreateDeviceRGB(),
        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue
      ))
      context.draw(patch, in: CGRect(x: 0, y: 0, width: 5, height: 5))
    }
    return (0..<3).map { channel in
      (0..<25).reduce(0.0) { $0 + Double(bytes[$1 * 4 + channel]) } / (25 * 255)
    }
  }

  func testForegroundProcessingNotificationDelivery() throws {
    let host = notificationHost(testID: "foreground-processing")
    host.launch()
    allowNotificationsIfNeeded(in: host)
    XCTAssertTrue(host.staticTexts["notification-ready"].waitForExistence(timeout: 10))
    host.buttons["notification-arm-button"].tap()
    XCTAssertTrue(
      host.staticTexts["notification-processing-foreground"].waitForExistence(timeout: 30)
    )
  }

  func testBackgroundReadyNotificationTap() throws {
    let host = notificationHost(testID: "background-ready")
    host.launch()
    allowNotificationsIfNeeded(in: host)
    XCTAssertTrue(host.staticTexts["notification-ready"].waitForExistence(timeout: 10))
    XCUIDevice.shared.press(.home)
    tapNotification(containing: "추출이 완료")
    XCTAssertTrue(host.staticTexts["notification-ready-tap"].waitForExistence(timeout: 15))
  }

  func testColdProcessingNotificationTap() throws {
    let host = notificationHost(testID: "cold-processing")
    host.launch()
    allowNotificationsIfNeeded(in: host)
    XCTAssertTrue(host.staticTexts["notification-ready"].waitForExistence(timeout: 10))
    XCUIDevice.shared.press(.home)
    Thread.sleep(forTimeInterval: 1)
    host.terminate()
    tapNotification(containing: "추출을 시작")
    XCTAssertTrue(host.staticTexts["notification-processing-tap"].waitForExistence(timeout: 15))
  }

  private func notificationHost(testID: String) -> XCUIApplication {
    let host = XCUIApplication(bundleIdentifier: "com.pinpop.verification.ShareHost")
    host.launchArguments = ["--notification-test-id=\(testID)"]
    return host
  }

  private func allowNotificationsIfNeeded(in host: XCUIApplication) {
    let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
    let buttons = ["Allow", "허용"]
    for title in buttons {
      let button = springboard.buttons[title]
      if button.waitForExistence(timeout: 2) {
        button.tap()
        return
      }
    }
    host.tap()
  }

  private func tapNotification(containing text: String) {
    let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
    let notification = springboard.descendants(matching: .any)
      .matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    if !notification.waitForExistence(timeout: 30) {
      print("SpringBoard notification tree:\n\(springboard.debugDescription)")
    }
    XCTAssertTrue(notification.exists)
    notification.tap()
  }

  private func shareAction(
    in applications: [XCUIApplication],
    label: String,
    timeout: TimeInterval
  ) -> XCUIElement? {
    let deadline = Date().addingTimeInterval(timeout)
    repeat {
      for application in applications {
        let match = application.descendants(matching: .any)
          .matching(NSPredicate(format: "label == %@", label)).firstMatch
        if match.exists { return match }

        let more = application.descendants(matching: .any)
          .matching(
            NSPredicate(
              format: "label IN %@ OR identifier CONTAINS[c] %@",
              ["More", "더 보기"],
              "more"
            )
          ).firstMatch
        if more.exists && more.isHittable {
          more.tap()
          let expandedMatch = application.descendants(matching: .any)
            .matching(NSPredicate(format: "label == %@", label)).firstMatch
          if expandedMatch.waitForExistence(timeout: 1) { return expandedMatch }
        }

        for collectionView in application.collectionViews.allElementsBoundByIndex
          where collectionView.exists && collectionView.isHittable
        {
          collectionView.swipeLeft()
        }
      }
      RunLoop.current.run(until: Date().addingTimeInterval(0.1))
    } while Date() < deadline
    return nil
  }
}

/// Test-only loopback receipt gate. The response has no timer: only accept()
/// releases it, after the UI assertions have observed the pending state.
private final class HeldShareSubmission {
  enum Failure: Error { case invalidPort, notReady, noRequest }
  let ready = XCTestExpectation(description: "held submission server ready")
  let received = XCTestExpectation(description: "submission received, receipt held")
  private let queue = DispatchQueue(label: "pinpop.share-pending-ui-test")
  private let listener: NWListener
  private var connection: NWConnection?
  private var buffer = Data()
  private var receipt: Data?
  private var listening = false

  init() throws {
    let configuredPort = ProcessInfo.processInfo.environment["PINPOP_SHARE_TEST_PORT"] ?? "19094"
    guard let rawPort = UInt16(configuredPort), rawPort >= 1024,
          let port = NWEndpoint.Port(rawValue: rawPort)
    else { throw Failure.invalidPort }
    let parameters = NWParameters.tcp
    parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: port)
    listener = try NWListener(using: parameters)
    listener.stateUpdateHandler = { [weak self] state in
      guard let self else { return }
      switch state {
      case .ready: listening = true; ready.fulfill()
      case .failed: ready.fulfill()
      default: break
      }
    }
    listener.newConnectionHandler = { [weak self] next in
      guard let self, connection == nil else { next.cancel(); return }
      connection = next
      next.start(queue: queue)
      receive(next)
    }
    listener.start(queue: queue)
  }

  func assertReady() throws {
    guard queue.sync(execute: { listening }) else { throw Failure.notReady }
  }

  var isHoldingResponse: Bool { queue.sync { connection != nil && receipt != nil } }

  func accept() throws {
    try queue.sync {
      guard let connection, let receipt else { throw Failure.noRequest }
      self.receipt = nil
      let header = "HTTP/1.1 202 Accepted\r\nContent-Type: application/json\r\nCache-Control: no-store\r\nContent-Length: \(receipt.count)\r\nConnection: close\r\n\r\n"
      connection.send(content: Data(header.utf8) + receipt, isComplete: true,
                      completion: .contentProcessed { _ in connection.cancel() })
    }
  }

  func stop() {
    queue.sync { connection?.cancel(); listener.cancel() }
  }

  private func receive(_ connection: NWConnection) {
    connection.receive(minimumIncompleteLength: 1, maximumLength: 4096) { [weak self] bytes, _, complete, error in
      guard let self else { return }
      if let bytes { buffer.append(bytes) }
      guard buffer.count <= 8192 else { connection.cancel(); return }
      if let boundary = buffer.range(of: Data("\r\n\r\n".utf8)),
         let header = String(data: buffer[..<boundary.lowerBound], encoding: .utf8) {
        let lines = header.components(separatedBy: "\r\n")
        guard let requestLine = lines.first,
              ["POST /api/v1/native-share-ingestions HTTP/1.1", "POST /api/v2/native-share-ingestions HTTP/1.1"].contains(requestLine),
              let lengthLine = lines.first(where: { $0.lowercased().hasPrefix("content-length:") }),
              let length = Int(lengthLine.dropFirst("content-length:".count).trimmingCharacters(in: .whitespaces)),
              (1...2048).contains(length)
        else { connection.cancel(); return }
        let start = boundary.upperBound
        if buffer.count >= start + length {
          guard let body = try? JSONSerialization.jsonObject(with: buffer.subdata(in: start..<(start + length))) as? [String: Any],
                let requestID = body["clientRequestId"] as? String, UUID(uuidString: requestID) != nil,
                let value = try? JSONSerialization.data(withJSONObject: [
                  "acceptedAt": "2026-09-15T00:00:00Z", "clientRequestId": requestID,
                  "schemaVersion": "native-share-ingestion-receipt.v1",
                ])
          else { connection.cancel(); return }
          receipt = value
          received.fulfill()
          return
        }
      }
      guard !complete, error == nil else { connection.cancel(); return }
      receive(connection)
    }
  }
}
