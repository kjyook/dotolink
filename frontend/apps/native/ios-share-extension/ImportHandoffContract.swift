import Foundation

enum ImportHandoffContract {
  static func url(from text: String) -> String? {
    guard text.utf8.count <= 8_192 else { return nil }
    let candidates = text.split(whereSeparator: \.isWhitespace).filter {
      $0.range(of: #"^[A-Za-z][A-Za-z0-9+.-]*://"#, options: .regularExpression) != nil
    }
    guard candidates.count == 1, let candidate = candidates.first else { return nil }
    let value = String(candidate)
    return PinPopImportHandoffStore.validURL(value) ? value : nil
  }
}
