import XCTest
final class ShareHostUITests: XCTestCase {
  func element(_ app: XCUIApplication, _ label: String) -> XCUIElement {
    app.descendants(matching: .any).matching(identifier: label).firstMatch
  }
  func capture(_ app: XCUIApplication, _ name: String) {
    let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = name; shot.lifetime = .keepAlways; add(shot)
  }
  func testPlacePhotosZeroOneTwoThreeFailureAndBack() throws {
    continueAfterFailure = false
    let app = XCUIApplication(bundleIdentifier: "com.pinpop.placeimagesfixture"); app.launch()
    XCTAssertTrue(app.buttons["사진 0장"].waitForExistence(timeout: 40))
    for count in 0...3 {
      app.buttons["사진 \(count)장"].tap()
      let expected = count == 0 ? "장소 기본 이미지" : "장소 사진 1, 총 \(count)장 중 1번째"
      XCTAssertTrue(element(app, expected).waitForExistence(timeout: 10))
      XCTAssertFalse(app.buttons["다음 장소 사진"].exists)
      XCTAssertFalse(app.buttons["이전 장소 사진"].exists)
      if count > 1 {
        element(app, "장소 사진 1, 총 \(count)장 중 1번째").swipeLeft()
        XCTAssertTrue(element(app, "장소 사진 2, 총 \(count)장 중 2번째").waitForExistence(timeout: 5))
        if count == 3 { element(app, "장소 사진 2, 총 3장 중 2번째").swipeLeft(); XCTAssertTrue(element(app,"장소 사진 3, 총 3장 중 3번째").waitForExistence(timeout: 5)) }
        element(app, "장소 사진 \(count), 총 \(count)장 중 \(count)번째").swipeRight()
        XCTAssertTrue(element(app, "장소 사진 \(count - 1), 총 \(count)장 중 \(count - 1)번째").waitForExistence(timeout: 5))
      }
      capture(app, "place-images-\(count)")
      app.buttons["뒤로"].tap()
      XCTAssertTrue(app.staticTexts["목록으로 돌아옴"].waitForExistence(timeout: 5))
    }
    app.buttons["사진 로딩 실패"].tap()
    XCTAssertTrue(element(app,"장소 기본 이미지").waitForExistence(timeout: 15))
    XCTAssertFalse(app.buttons["다음 장소 사진"].exists)
    capture(app,"place-images-failure")
    app.buttons["뒤로"].tap()
    XCTAssertTrue(app.buttons["사진 0장"].waitForExistence(timeout: 5))
    print("PASS: actual iOS 0/1/2/3 ordering, swipe, ordinal accessibility, load fallback and production Back")
  }
}
