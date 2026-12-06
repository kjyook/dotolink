import Foundation

/// Time spent showing an accepted receipt is separate from the submission budget.
struct SharePresentation {
  static let loadingTitle = "공유하고 있어요…"
  static let acceptedTitle = "공유가 완료되었어요!"
  static let acceptedBody = "완료되면 알림으로 알려드릴게요!"
  static let acceptedAnnouncement = "\(acceptedTitle) \(acceptedBody)"

  /// 플래그가 켜진 빌드에서 기기 선호 언어의 첫 ko|en을 따른다. 둘 다 없으면 한국어다.
  static let usesEnglish: Bool = {
    guard Bundle.main.object(forInfoDictionaryKey: "PinPopEnglishModeEnabled") as? Bool == true else { return false }
    for language in Locale.preferredLanguages {
      let primary = language.split(separator: "-").first.map { $0.lowercased() } ?? ""
      if primary == "ko" { return false }
      if primary == "en" { return true }
    }
    return false
  }()

  /// 공유 확장이 보여 주는 한국어 문구와 그 영어. 긴 문구가 짧은 문구를 포함하므로 긴 것부터 적는다.
  /// 본문과 함께 보이는 제목은 한 줄로만 그려지므로, 영어 제목은 같은 글꼴에서 한국어 제목보다 넓지 않게 쓴다.
  static let english: [(korean: String, english: String)] = [
    ("업데이트가 필요해요. 도토링크 앱을 열어 App Store에서 업데이트한 후 다시 공유해 주세요.",
     "An update is required. Open the Dotolink app, update it from the App Store, then share again."),
    ("앱을 열면 공유 준비가 다시 끝나요. 로그인이 풀려 있다면 다시 로그인한 뒤 공유해 주세요.",
     "Opening the app gets sharing ready again. If you're signed out, sign in and share again."),
    ("여러 항목이 함께 공유됐어요. 링크 하나만 골라 다시 공유해 주세요.",
     "Several items were shared together. Pick one link and share again."),
    ("도토링크 앱에서 로그인과 공유 설정을 확인한 후 다시 공유해 주세요.",
     "Check your login and share settings in the Dotolink app, then share again."),
    ("앱에서 접수 내역을 확인하거나 잠시 후 다시 공유해 주세요.", "Check what was received in the app, or share again shortly."),
    ("핀팝을 연 뒤 네이버 지도에서 링크를 다시 공유해 주세요.", "Open Dotolink, then share the link again from Naver Map."),
    ("핀팝에서 가져올 장소를 고를 수 있어요.", "You can choose the places to import in Dotolink."),
    ("현재 TikTok 링크를 가져올 수 없어요.", "TikTok links can't be imported right now."),
    ("현재 YouTube 링크를 가져올 수 없어요.", "YouTube links can't be imported right now."),
    ("다시 시도하거나 앱에서 확인해 주세요.", "Try again or check in the app."),
    ("게시물이나 릴스 링크를 공유해 주세요.", "Share a post or reel link."),
    ("네이버 링크를 다시 공유해 주세요", "Share the Naver link again"),
    ("도토링크 앱을 먼저 열어 주세요", "Open Dotolink first"),
    ("링크를 하나만 공유해 주세요", "Share just one link"),
    ("접수 여부를 확인하지 못했어요", "Couldn't confirm receipt"),
    ("완료되면 알림으로 알려드릴게요!", "We'll notify you when it's done!"),
    ("공유 설정을 확인해 주세요", "Check share settings"),
    ("지원하지 않는 링크예요", "This link isn't supported"),
    ("핀팝을 열어 계속하기", "Open Dotolink"),
    ("최근 공유 요청이 많아요", "Too many requests"),
    ("공유가 완료되었어요!", "Sharing is complete!"),
    ("업데이트가 필요해요", "Update required"),
    ("공유하고 있어요…", "Sharing…"),
    ("링크 수집 완료!", "Link added!"),
    ("다시 시도", "Try again"),
    ("닫기", "Close"),
  ]

  /// 한국어 문구를 영어로 바꾼다. 통째로 같은 문구가 없으면 문구들이 이어진 문자열로 보고 조각마다 바꾼다.
  static func translated(_ text: String) -> String {
    if let exact = english.first(where: { $0.korean == text }) { return exact.english }
    return english.reduce(text) { result, pair in result.replacingOccurrences(of: pair.korean, with: pair.english) }
  }

  /// 화면과 VoiceOver에 내보내기 직전에 표시 언어로 바꾼다. 한국어 표시에서는 받은 그대로다.
  static func displayed(_ text: String) -> String {
    usesEnglish ? translated(text) : text
  }

  /// 영어로 읽어 준 완료 안내를 한국어 원문으로 되돌린다. 완료 판정은 원문끼리 비교한다.
  static func original(_ text: String) -> String {
    usesEnglish && text == translated(acceptedAnnouncement) ? acceptedAnnouncement : text
  }

  let acceptedAt: TimeInterval
  let waitsForAnnouncement: Bool
  private(set) var announcementFinished = false

  mutating func announcementDidFinish(_ text: String, successfully: Bool) {
    let text = Self.original(text)
    if successfully && text == Self.acceptedAnnouncement {
      announcementFinished = true
    }
  }

  func shouldComplete(at now: TimeInterval, voiceOverRunning: Bool) -> Bool {
    let elapsed = now - acceptedAt
    guard elapsed >= 2 else { return false }
    return !waitsForAnnouncement || !voiceOverRunning || announcementFinished || elapsed >= 10
  }
}
