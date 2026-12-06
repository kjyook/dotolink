import XCTest

final class ShareHostUITests: XCTestCase {
  let bundle = "com.pinpop.scheduleverification"
  func item(_ app: XCUIApplication, _ label: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: label).firstMatch }
  func state(_ app: XCUIApplication) -> [String: Any] { let raw = item(app, "verification-state").value as? String ?? "{}"; return (try? JSONSerialization.jsonObject(with: Data(raw.utf8))) as? [String: Any] ?? [:] }
  func wait(_ condition: @escaping () -> Bool, _ seconds: Double = 12) -> Bool { XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in condition() }, object: nil)], timeout: seconds) == .completed }
  func screenshot(_ app: XCUIApplication, _ name: String) { let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = name; shot.lifetime = .keepAlways; add(shot) }
  func tap(_ app: XCUIApplication, _ label: String, reveal: Bool = false) {
    let target = item(app, label); XCTAssertTrue(target.waitForExistence(timeout: 15), label + "\n" + app.debugDescription)
    if reveal { for _ in 0..<7 { if target.isHittable { break }; app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.73)).press(forDuration: 0.01, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.32))) } }
    XCTAssertTrue(target.isHittable, label); target.tap()
  }
  func edge(_ app: XCUIApplication, complete: Bool) {
    let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.005, dy: 0.50))
    start.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: complete ? 0.88 : 0.13, dy: 0.50)), withVelocity: .slow, thenHoldForDuration: 0.5)
  }
  func testKeywordRecommendationDetailAndSchedule() throws {
    continueAfterFailure = false; let app = XCUIApplication(bundleIdentifier: bundle); app.launch()
    tap(app, "verification-empty"); tap(app, "create-schedule")
    tap(app, "preference-keyword-quiet", reveal: true); tap(app, "preference-keyword-cozy", reveal: true); tap(app, "preference-keyword-latte", reveal: true)
    screenshot(app, "01-keyword-selection"); tap(app, "preference-submit"); tap(app, "submit-recommendation")
    tap(app, "이 코스로 계속"); XCTAssertTrue(wait { self.state(app)["view"] as? String == "order" })
    let original = state(app)["ids"] as! [String]
    tap(app, "카페 01 상세 보기", reveal: true); XCTAssertTrue(wait { self.state(app)["detail"] as? String == original[0] })
    XCTAssertTrue(item(app, "카페 01").waitForExistence(timeout: 10)); screenshot(app, "02-existing-place-detail")
    edge(app, complete: false); XCTAssertEqual(state(app)["detail"] as? String, original[0]); screenshot(app, "03-edge-cancel-retains-detail")
    edge(app, complete: true); XCTAssertTrue(wait { self.state(app)["detail"] == nil }); XCTAssertEqual(state(app)["ids"] as? [String], original)
    let input = item(app, "코스 이름"); input.tap(); input.typeText("Cozy Day\n"); screenshot(app, "04-course-name-keyboard-return")
    tap(app, "코스 저장하기"); XCTAssertTrue(wait { self.state(app)["view"] as? String == "date" }); XCTAssertEqual(state(app)["course"] as? Bool, true)
    tap(app, "일정 날짜 고르기"); screenshot(app, "05-calendar-sheet"); tap(app, "날짜 고르기 닫기")
    tap(app, "시작 시간 고르기"); screenshot(app, "06-minute-wheel-sheet")
    // Expand the sheet, then move exactly one minute with a slow wheel gesture.
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.49)).press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.14)), withVelocity: .slow, thenHoldForDuration: 0.2)
    let minute = item(app, "분"); XCTAssertTrue(minute.waitForExistence(timeout: 5)); let point = minute.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)); point.press(forDuration: 0.05, thenDragTo: point.withOffset(CGVector(dx: 0, dy: -44)), withVelocity: .slow, thenHoldForDuration: 0.5)
    XCTAssertTrue(wait { (minute.value as? String) == "01" }); tap(app, "12:01로 정하기"); tap(app, "일정에 담기")
    XCTAssertTrue(wait { self.state(app)["schedules"] as? Int == 1 }); XCTAssertEqual(state(app)["time"] as? String, "12:01"); screenshot(app, "07-schedule-saved")
  }
  func testLegacyManualSheetAndTenStopDrag() throws {
    continueAfterFailure = false; let app = XCUIApplication(bundleIdentifier: bundle); app.launch()
    tap(app, "verification-legacy"); tap(app, "create-schedule"); tap(app, "submit-recommendation"); tap(app, "저장한 장소 직접 고르기")
    tap(app, "내 보관함에서 장소 추가"); XCTAssertTrue(wait { self.state(app)["library"] as? String == "ready" })
    let search = item(app, "library-search"); search.tap(); search.typeText("카페\n"); screenshot(app, "08-library-keyboard")
    for i in 1...10 {
      let id = "19500000-0000-4000-8000-" + String(format: "%012d", i)
      tap(app, "place-choice-" + id, reveal: true)
    }
    XCTAssertEqual((state(app)["ids"] as? [String])?.count, 10); screenshot(app, "09-ten-selected-last-row")
    tap(app, "10곳 선택 완료"); screenshot(app, "10-manual-order")
    let first = "19500000-0000-4000-8000-000000000001", last = "19500000-0000-4000-8000-000000000010"
    let handle = item(app, "drag-place-" + first); for _ in 0..<5 { if handle.isHittable { break }; app.swipeDown() }
    XCTAssertTrue(handle.isHittable); let start = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
    start.press(forDuration: 0.4, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.78, dy: 0.82)), withVelocity: .slow, thenHoldForDuration: 4)
    XCTAssertTrue(wait { (self.state(app)["ids"] as? [String])?.last == first }); screenshot(app, "11-ten-stop-auto-scroll-drop")
    let bottom = item(app, "drag-place-" + last); if bottom.isHittable { screenshot(app, "12-last-row-reachable") }
    tap(app, "course-next"); let name = item(app, "코스 이름"); name.tap(); name.typeText("My Ten Stops\n"); tap(app, "코스 저장하기")
    XCTAssertTrue(wait { self.state(app)["view"] as? String == "date" }); tap(app, "시작 시간 고르기"); tap(app, "시간은 정하지 않을게요"); tap(app, "일정에 담기")
    XCTAssertTrue(wait { self.state(app)["schedules"] as? Int == 1 }); XCTAssertTrue(state(app)["time"] is NSNull); screenshot(app, "13-null-time-schedule")
  }
}
