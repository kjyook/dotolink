import Foundation
import UniformTypeIdentifiers

enum ShareCompletionPolicy: String, Codable, Sendable {
  case hybrid = "hybrid-v1"
}

enum ShareIngestionProfile: String, Codable, Sendable {
  case legacy = "LEGACY_V1", quality = "QUALITY_V2", naver = "NAVER_V1"
  static func resolve(_ info: [String: Any], qualityFallback: Bool) -> ShareIngestionProfile? {
    guard info.keys.contains("PinPopShareIngestionProfile") else { return qualityFallback ? .quality : .legacy }
    guard let explicit = info["PinPopShareIngestionProfile"] as? String else { return nil }
    return ShareIngestionProfile(rawValue: explicit)
  }
  var path: String {
    switch self {
    case .legacy: return "/api/v1/native-share-ingestions"
    case .quality: return "/api/v2/native-share-ingestions"
    case .naver: return "/api/v3/native-share-ingestions"
    }
  }
}

enum ShareContractError: Error, Equatable {
  case unsupported, invalid, multiple, unavailable, ledgerFull, grantUnavailable, noPendingYoutubeShare
}

struct ShareGrantEnvelope: Codable, Equatable, Sendable {
  let schemaVersion: String
  let grant: String
  let generation: Int64
  let installationGeneration: UUID
  let expiresAt: Date
  let ledgerHmacKey: String

  func validate(now: Date, marker: UUID) throws {
    guard schemaVersion == "native-share-grant-vault.v1",
          grant.range(of: #"^ppig1_[A-Za-z0-9_-]{43}$"#, options: .regularExpression) != nil,
          generation > 0, generation <= 9_007_199_254_740_991,
          installationGeneration == marker, expiresAt > now,
          ledgerHmacKey.range(of: #"^[A-Za-z0-9_-]{43}$"#, options: .regularExpression) != nil
    else { throw ShareContractError.unavailable }
  }
}

enum ShareReceipt {
  static func accepts(_ data: Data, requestId: UUID) -> Bool {
    guard data.count <= 8_192,
          let value = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
          Set(value.keys) == Set(["schemaVersion", "clientRequestId", "acceptedAt"]),
          value["schemaVersion"] as? String == "native-share-ingestion-receipt.v1",
          let request = value["clientRequestId"] as? String,
          UUID(uuidString: request)?.uuidString.lowercased() == request,
          request == requestId.uuidString.lowercased(),
          let acceptedAt = value["acceptedAt"] as? String,
          acceptedAt.range(
            of: #"^\d{4}-(0[1-9]|1[0-2])-([0-2]\d|3[01])T([01]\d|2[0-3]):[0-5]\d:[0-5]\d(\.\d{1,6})?Z$"#,
            options: .regularExpression
          ) != nil
    else { return false }
    let formatter = ISO8601DateFormatter()
    formatter.formatOptions = acceptedAt.contains(".")
      ? [.withInternetDateTime, .withFractionalSeconds]
      : [.withInternetDateTime]
    return formatter.date(from: acceptedAt) != nil
  }
}

private final class ShareContinuationGate<Value: Sendable>: @unchecked Sendable {
  private let lock = NSLock()
  private var completed = false
  private let continuation: CheckedContinuation<Value, Error>

  init(_ continuation: CheckedContinuation<Value, Error>) {
    self.continuation = continuation
  }

  func resume(_ result: Result<Value, Error>) {
    lock.lock()
    guard !completed else { lock.unlock(); return }
    completed = true
    lock.unlock()
    continuation.resume(with: result)
  }
}

enum InstagramShareURL {
  static func parse(_ candidate: String) throws -> URL {
    guard candidate == candidate.trimmingCharacters(in: .whitespacesAndNewlines),
          candidate.utf8.count <= 2_048,
          let components = URLComponents(string: candidate),
          components.scheme?.lowercased() == "https", components.user == nil,
          components.password == nil, components.port == nil || components.port == 443,
          let host = components.host?.lowercased(),
          ["instagram.com", "www.instagram.com", "m.instagram.com"].contains(host),
          components.percentEncodedPath.range(of: "%") == nil
    else { throw ShareContractError.invalid }
    let path = components.path
    guard path.hasPrefix("/"), !path.contains("//") else { throw ShareContractError.invalid }
    let pieces = path.split(separator: "/", omittingEmptySubsequences: true)
    guard pieces.count == 2 || pieces.count == 3 else { throw ShareContractError.invalid }
    if pieces.count == 3 {
      let username = String(pieces[0])
      // /share/p/... remains an unsupported share route, rather than a username.
      guard username.range(of: #"^[A-Za-z0-9._]{1,30}$"#, options: .regularExpression) != nil,
            username != ".", username != "..", username.lowercased() != "share"
      else { throw ShareContractError.invalid }
    }
    let route = String(pieces[pieces.count - 2])
    let shortcode = String(pieces[pieces.count - 1])
    guard ["p", "reel", "reels"].contains(route),
          shortcode.range(of: #"^[A-Za-z0-9_-]{5,64}$"#, options: .regularExpression) != nil
    else { throw ShareContractError.invalid }
    return URL(string: "https://\(host)/\(route)/\(shortcode)/")!
  }

  static func from(extensionContext: NSExtensionContext) async throws -> URL {
    try parse(await SharePayloadText.from(extensionContext: extensionContext))
  }

  static func from(providers: [NSItemProvider]) async throws -> URL {
    try parse(await SharePayloadText.from(providers: providers))
  }
}

enum ShareSourceContract: String, Codable, Sendable {
  case tiktok = "tiktok-v1"
  case youtube = "social-v2"
}

enum SharedPost {
  static func parse(_ text: String) throws -> (url: URL, submittedURL: String, source: ShareSourceContract?) {
    guard text.utf8.count <= 8_192 else { throw ShareContractError.invalid }
    let candidates = text.split(whereSeparator: \.isWhitespace).map(String.init).filter {
      $0.range(of: #"^[A-Za-z][A-Za-z0-9+.-]*://"#, options: .regularExpression) != nil
    }
    guard candidates.count == 1, let candidate = candidates.first else {
      throw candidates.isEmpty ? ShareContractError.invalid : ShareContractError.multiple
    }
    if let url = youtube(candidate) { return (url, candidate, .youtube) }
    if let url = tikTok(candidate) { return (url, url.absoluteString, .tiktok) }
    let url = try InstagramShareURL.parse(candidate)
    return (url, url.absoluteString, nil)
  }

  private static func youtube(_ candidate: String) -> URL? {
    guard candidate.utf8.count <= 2_048,
          candidate.range(of: #"^https://(youtube\.com|www\.youtube\.com|m\.youtube\.com|youtu\.be)(:443)?/[^#]*(#[^#]*)?$"#,
                          options: [.regularExpression, .caseInsensitive]) != nil,
          candidate.range(of: #"[\p{Z}\p{Cc}"<>\\^`{|}]|%(?![0-9A-Fa-f]{2})"#, options: .regularExpression) == nil,
          let parts = URLComponents(string: candidate), parts.scheme?.lowercased() == "https",
          parts.user == nil, parts.password == nil, parts.port == nil || parts.port == 443,
          let host = parts.percentEncodedHost?.lowercased(),
          ["youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be"].contains(host)
    else { return nil }
    let path = parts.percentEncodedPath
    let isWatch = host != "youtu.be" && path == "/watch"
    var id: String?
    for query in (parts.percentEncodedQuery ?? "").split(separator: "&") {
      let pair = query.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
      if pair.first == "%76" { return nil }
      if pair.first == "v" {
        guard isWatch, pair.count == 2, id == nil else { return nil }
        id = String(pair[1])
      }
    }
    if host == "youtu.be", path.hasPrefix("/") {
      id = String(path.dropFirst())
    } else if path.hasPrefix("/shorts/") {
      id = String(path.dropFirst("/shorts/".count))
    }
    guard let id, id.utf8.count == 11,
          id.range(of: #"^[A-Za-z0-9_-]{11}$"#, options: .regularExpression) != nil
    else { return nil }
    return URL(string: "https://www.youtube.com/watch?v=" + id)
  }

  private static func tikTok(_ candidate: String) -> URL? {
    guard candidate.utf8.count <= 2_048,
          candidate.range(of: #"[\p{Z}\p{Cc}\\]"#, options: .regularExpression) == nil,
          let parts = URLComponents(string: candidate), parts.scheme?.lowercased() == "https",
          parts.user == nil, parts.password == nil, parts.port == nil || parts.port == 443,
          let host = parts.host?.lowercased(),
          ["tiktok.com", "www.tiktok.com", "m.tiktok.com", "vt.tiktok.com", "vm.tiktok.com"].contains(host)
    else { return nil }
    let path = parts.percentEncodedPath
    if host == "vt.tiktok.com" || host == "vm.tiktok.com" {
      guard path.range(of: #"^/[A-Za-z0-9-]{1,64}/?$"#, options: .regularExpression) != nil else { return nil }
    } else if path.range(of: #"^/@[A-Za-z0-9_.]{0,23}[A-Za-z0-9_]/(video|photo)/[1-9][0-9]{0,19}/?$"#,
                         options: .regularExpression) != nil {
      return URL(string: "https://www.tiktok.com" + (path.hasSuffix("/") ? String(path.dropLast()) : path))
    } else {
      guard path.range(of: #"^/t/[A-Za-z0-9-]{1,64}/?$"#, options: .regularExpression) != nil else { return nil }
    }
    return URL(string: "https://\(host)" + (path.hasSuffix("/") ? String(path.dropLast()) : path))
  }
}

enum SharePayloadText {
  static func from(extensionContext: NSExtensionContext) async throws -> String {
    let providers = extensionContext.inputItems.compactMap { $0 as? NSExtensionItem }
      .flatMap { $0.attachments ?? [] }
    return try await from(providers: providers)
  }

  static func from(providers: [NSItemProvider]) async throws -> String {
    guard providers.count == 1, let provider = providers.first else {
      throw providers.isEmpty ? ShareContractError.unsupported : ShareContractError.multiple
    }
    guard provider.hasItemConformingToTypeIdentifier(UTType.url.identifier)
            || provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier)
    else { throw ShareContractError.unsupported }
    return try await withCheckedThrowingContinuation { continuation in
      let gate = ShareContinuationGate<String>(continuation)
      DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + 2) {
        gate.resume(.failure(ShareContractError.unavailable))
      }
      if provider.canLoadObject(ofClass: URL.self) {
        provider.loadObject(ofClass: URL.self) { object, error in
          // A provider that cannot be read is not an unsupported link; it stays the generic rejection.
          guard error == nil, let text = object?.absoluteString
          else { gate.resume(.failure(ShareContractError.unavailable)); return }
          gate.resume(.success(text))
        }
      } else {
        provider.loadObject(ofClass: String.self) { object, error in
          guard error == nil, let text = object
          else { gate.resume(.failure(ShareContractError.unavailable)); return }
          gate.resume(.success(text))
        }
      }
    }
  }
}

// Public release policy has no relationship to the ingestion receipt/schema or grant version.
struct ShareReleasePolicy: Decodable, Equatable, Sendable {
  let schemaVersion: Int
  let platform: String
  let enabled: Bool
  let revision: Int
  let minimumSupportedVersion: String
  let recommendedVersion: String
  let storeUrl: String
  static let store = "https://apps.apple.com/app/id6819843090"
  static func version(_ value: String?) -> [Int]? {
    guard let value, value.utf8.count <= 32,
          value.range(of: #"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)"#,
            options: .regularExpression) == value.startIndex..<value.endIndex else { return nil }
    let parts = value.split(separator: ".").compactMap { Int($0) }
    return parts.count == 3 && parts.allSatisfy({ $0 <= 2_147_483_647 }) ? parts : nil
  }
  static func compare(_ left: [Int], _ right: [Int]) -> Int {
    for index in 0..<3 {
      if left[index] != right[index] { return left[index] < right[index] ? -1 : 1 }
    }
    return 0
  }
  static func parse(_ data: Data) -> ShareReleasePolicy? {
    guard data.count <= 4_096, String(data:data,encoding:.utf8) != nil,
          let p = try? JSONDecoder().decode(Self.self, from:data),
          p.schemaVersion == 1, p.platform == "IOS", p.storeUrl == store,
          p.revision >= 0, p.revision <= 2_147_483_647, !p.enabled || p.revision > 0,
          let minimum = version(p.minimumSupportedVersion), let recommended = version(p.recommendedVersion),
          compare(minimum,recommended) <= 0 else { return nil }
    return p
  }
  func requiresUpdate(_ installed: String?) -> Bool {
    guard enabled, let version = Self.version(installed), let minimum = Self.version(minimumSupportedVersion) else { return false }
    return Self.compare(version,minimum) < 0
  }
}
