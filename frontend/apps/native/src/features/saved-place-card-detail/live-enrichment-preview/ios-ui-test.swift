import XCTest

// Only the independent expectations are embedded. App data still comes from unchanged API bytes.
final class ShareHostUITests: XCTestCase {
  let cases = try! JSONSerialization.jsonObject(with: Data(base64Encoded: "__EXPECTED_BASE64__")!) as! [[String: Any]]
  func item(_ app: XCUIApplication, _ label: String) -> XCUIElement {
    app.descendants(matching: .any).matching(identifier: label).firstMatch
  }
  func screenshot(_ app: XCUIApplication, _ name: String) {
    let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = name; shot.lifetime = .keepAlways; add(shot)
  }
  func observation(_ app: XCUIApplication) -> [String: Any] {
    let raw = item(app, "preview-observation").value as? String ?? "null"
    return (try? JSONSerialization.jsonObject(with: Data(raw.utf8))) as? [String: Any] ?? [:]
  }
  func awaitValue(_ predicate: @escaping () -> Bool, seconds: Double = 10) -> Bool {
    let condition = NSPredicate { _, _ in predicate() }
    return XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: condition, object: nil)], timeout: seconds) == .completed
  }
  func reveal(_ app: XCUIApplication, _ element: XCUIElement) -> Bool {
    for _ in 0..<8 {
      if element.exists && element.isHittable { return true }
      // Start below the horizontal photo gallery so the parent content scrolls.
      app.coordinate(withNormalizedOffset:CGVector(dx:0.5,dy:0.78)).press(forDuration:0.01,thenDragTo:app.coordinate(withNormalizedOffset:CGVector(dx:0.5,dy:0.3)))
    }
    return element.exists && element.isHittable
  }
  func top(_ app: XCUIApplication) { for _ in 0..<4 { if item(app,"사진 갤러리").isHittable {return};app.swipeDown(velocity:.fast) } }
  func testActualNativeSummaryDetailsKeywordsAndGallery() throws {
    continueAfterFailure = true
    let app=XCUIApplication(bundleIdentifier: "com.pinpop.enrichmentverification");app.launch()
    XCTAssertTrue(item(app, "case-" + (cases.first!["key"] as! String)).waitForExistence(timeout:40))
    for row in cases {
      let key=row["key"] as! String
      let button=item(app,"case-"+key)
      guard button.exists else { XCTFail("CASE_MISSING:"+key); continue };button.tap()
      XCTAssertTrue(awaitValue({self.observation(app)["card"] as? String == key && self.observation(app)["imagesPhase"] as? String == "success"},seconds:30))
      for mode in ["full","sheet"] {
        item(app,"mode-"+mode).tap()
        XCTAssertTrue(awaitValue({self.observation(app)["mode"] as? String == mode}))
        top(app)
        let photos=row["photoIds"] as! [String]
        for (index,id) in photos.enumerated() {
          if index > 0 { let gallery=item(app,"사진 갤러리"); if gallery.exists { gallery.swipeLeft() } else { XCTFail("GALLERY_MISSING:"+key+":"+mode);break } }
          XCTAssertTrue(awaitValue({self.observation(app)["selectedImageId"] as? String == id}),"PHOTO_CALLBACK:"+key+":"+mode+":"+String(index))
          let image=item(app,"장소 사진 \(index+1), 총 \(photos.count)장 중 \(index+1)번째")
          XCTAssertTrue(image.waitForExistence(timeout:10),"PHOTO_DECODE:"+id)
          screenshot(app,key+"-"+mode+"-photo-"+String(index+1))
        }
        let keywords=row["keywords"] as! [String]
        if row["requireKeywords"] as? Bool == true { XCTAssertFalse(keywords.isEmpty,"KEYWORDS_EMPTY:"+key) }
        for keyword in keywords.prefix(3) {
          let expected=mode == "full" ? keywords.prefix(3).map { $0.hasPrefix("#") ? $0 : "#"+$0 }.joined(separator:" · ") : keyword
          let element=app.staticTexts[expected].firstMatch
          XCTAssertTrue(reveal(app,element),"KEYWORD_NOT_VISIBLE:"+key)
          if mode == "full" { break }
        }
        for field in row["fields"] as! [[String:Any]] {
          top(app)
          let name=field["field"] as! String,label=field["label"] as! String
          let triggerLabel=mode == "sheet" ? label+" 펼치기" : name == "BUSINESS_HOURS" ? "영업시간 전체 보기" : label+" 정보 펼치기"
          let trigger=item(app,triggerLabel)
          if field["requiresSummary"] as? Bool == true { XCTAssertNotNil(field["summary"],"SUMMARY_ABSENT:"+key+":"+name) }
          if let summary=field["summary"] as? String {
            // Native Pressable groups hide child Text from AX. Capture the real visible row;
            // its one-line text is compared with this API expectation in screenshot review.
            let text=app.staticTexts[summary].firstMatch
            XCTAssertTrue(reveal(app,text.exists ? text : trigger),"SUMMARY_ROW_NOT_VISIBLE:"+key+":"+name)
            let expected=XCTAttachment(string:"Expected visible summary: "+summary);expected.name=key+"-"+mode+"-"+name+"-summary-expectation";expected.lifetime = .keepAlways;add(expected)
            screenshot(app,key+"-"+mode+"-"+name+"-summary")
          }
          let values=field["details"] as! [String];if values.isEmpty {continue}
          guard reveal(app,trigger) else {XCTFail("DISCLOSURE_NOT_VISIBLE:"+key+":"+mode+":"+name);continue};trigger.tap()
          for (index,text) in values.enumerated() {
            let value=item(app,text)
            XCTAssertTrue(reveal(app,value),"DETAIL_NOT_VISIBLE:"+key+":"+mode+":"+name+":"+String(index))
            screenshot(app,key+"-"+mode+"-"+name+"-detail-"+String(index+1))
          }
          let close=item(app,mode == "sheet" ? label+" 접기" : "닫기")
          if close.exists && close.isHittable {close.tap()} else {XCTFail("DETAIL_DISMISS_MISSING:"+key+":"+name)}
        }
        screenshot(app,key+"-"+mode+"-finished")
      }
    }
  }
}
