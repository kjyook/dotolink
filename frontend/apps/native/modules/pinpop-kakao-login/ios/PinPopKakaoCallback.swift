import Foundation

// Pure classification must never initialize the SDK, including on cold launch.
enum PinPopKakaoCallback {
  static func validKey(_ key: String?) -> String? {
    guard let key, key.utf8.count == 32,
          key.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else { return nil }
    return key
  }

  static func owns(_ url: URL, key: String?) -> Bool {
    guard let key = validKey(key) else { return false }
    return url.scheme?.lowercased() == "kakao" + key
  }

  static func admits(_ url: URL, key: String?) -> Bool {
    guard owns(url, key: key), let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
    return parts.percentEncodedHost == "oauth" && parts.percentEncodedPath.isEmpty &&
      parts.port == nil && parts.user == nil && parts.password == nil && parts.fragment == nil
  }
}

// Logical cancellation does not release the SDK's process-wide code-verifier lease.
// A callback already forwarded to the SDK may still be queued or exchanging its code.
final class PinPopKakaoLease {
  let id: String
  private(set) var cancelled = false
  private(set) var forwarded = false
  init(id: String) { self.id = id }
  func cancel() { cancelled = true }
  func forward() -> Bool {
    guard !cancelled && !forwarded else { return false }
    forwarded = true
    return true
  }
}
