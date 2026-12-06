import Foundation

enum ShareSubmission: Equatable, Sendable {
  case accepted, unknown, rejected, limitReached, idempotencyConflict, updateRequired, tiktokDisabled, youtubeDisabled
  // The host app must prepare (or re-prepare) this installation's grant first.
  case setupRequired, unsupportedLink, multipleItems
}

// All sends, including the one confirmed-conflict recovery, share the original five-second budget.
enum ShareSubmissionFlow {
  @MainActor
  static func run(
    prepare: () throws -> ShareVault.Submission,
    recover: (ShareVault.Submission) throws -> ShareVault.Submission,
    send: (ShareVault.Submission, TimeInterval) async -> ShareSubmission,
    now: () -> TimeInterval = { ProcessInfo.processInfo.systemUptime },
    deadline suppliedDeadline: TimeInterval? = nil,
    policyCheck: (TimeInterval) async -> Bool = { _ in false },
    tiktokCheck: ((TimeInterval) async -> Bool)? = nil,
    youtubeCheck: ((TimeInterval) async -> Bool?)? = nil,
    prepareYoutubeReplay: (() throws -> ShareVault.Submission)? = nil
  ) async -> ShareSubmission {
    let deadline = suppliedDeadline ?? now() + 5
    guard deadline > now(), !Task.isCancelled else { return .unknown }
    if await policyCheck(min(1, deadline - now())) { return .updateRequired }
    if let tiktokCheck {
      guard deadline > now(), !Task.isCancelled else { return .unknown }
      guard await tiktokCheck(min(1, deadline - now())) else { return .tiktokDisabled }
    }
    var replayOnly = false
    if let youtubeCheck {
      guard deadline > now(), !Task.isCancelled else { return .unknown }
      guard let enabled = await youtubeCheck(min(1, deadline - now())) else { return .youtubeDisabled }
      replayOnly = !enabled
    }
    do {
      guard !Task.isCancelled, deadline > now() else { return .unknown }
      let original: ShareVault.Submission
      if replayOnly {
        guard let prepareYoutubeReplay else { return .youtubeDisabled }
        original = try prepareYoutubeReplay()
      } else {
        original = try prepare()
      }
      let remaining = deadline - now()
      guard !Task.isCancelled, remaining > 0 else { return .unknown }
      let result = await send(original, remaining)
      guard result == .idempotencyConflict else { return result }
      guard original.replaysUnscoped else { return .rejected }
      guard !Task.isCancelled, deadline > now() else { return .unknown }
      let migrated = try recover(original)
      let retryRemaining = deadline - now()
      guard !Task.isCancelled, retryRemaining > 0 else { return .unknown }
      let retry = await send(migrated, retryRemaining)
      return retry == .idempotencyConflict ? .rejected : retry
    } catch ShareContractError.noPendingYoutubeShare {
      return .youtubeDisabled
    } catch ShareContractError.ledgerFull {
      return .limitReached
    } catch ShareContractError.grantUnavailable {
      return .setupRequired
    } catch {
      return .rejected
    }
  }
}

// A generic 409 must never authorize a new idempotency key.
enum ShareHTTPResponse {
  static func classify(_ response: HTTPURLResponse, data: Data, requestId: UUID,
                       sourceContract: ShareSourceContract? = nil) -> ShareSubmission {
    guard data.count <= 8_192 else { return .unknown }
    let contentType = response.value(forHTTPHeaderField: "Content-Type")?
      .split(separator: ";", maxSplits: 1).first
      .map(String.init)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    if response.statusCode == 202 {
      guard contentType == "application/json",
            response.value(forHTTPHeaderField: "Cache-Control")?
              .lowercased().contains("no-store") == true,
            sourceContract == nil || response.value(forHTTPHeaderField: "X-PinPop-Source-Contract") == sourceContract?.rawValue,
            ShareReceipt.accepts(data, requestId: requestId)
      else { return .unknown }
      return .accepted
    }
    if response.statusCode == 409, contentType == "application/problem+json",
       response.value(forHTTPHeaderField: "Cache-Control")?.lowercased()
         .split(separator: ",").map({ $0.trimmingCharacters(in: .whitespacesAndNewlines) })
         .contains("no-store") == true {
      if sourceContract == .tiktok, ShareStrictJSON.acceptsProblem(data, code: "TIKTOK_ADMISSION_DISABLED") {
        return .tiktokDisabled
      }
      if ShareStrictJSON.acceptsProblem(data, code: "IDEMPOTENCY_CONFLICT") { return .idempotencyConflict }
    }
    switch response.statusCode {
    case 401: return .setupRequired
    case 400, 403, 404, 409, 413, 415, 422: return .rejected
    default: return .unknown
    }
  }
}

// This response authorizes a new key. Parse the five-field UTF-8 problem without
// Foundation's duplicate-member merging, encoding autodetection or trailing-comma tolerance.
struct ShareStrictJSON {
  private let bytes: [UInt8]
  private var offset = 0

  static func acceptsProblem(_ data: Data, code: String) -> Bool {
    guard data.count <= 8_192, String(data: data, encoding: .utf8) != nil else { return false }
    var parser = ShareStrictJSON(bytes: Array(data))
    return parser.object(strings: [
      "type": "https://pinpop.example/problems/extraction-job",
      "title": "Extraction job request failed",
      "code": code,
    ], literals: ["status": "409", "retryable": "false"])
  }

  static func enablesTikTok(_ data: Data) -> Bool {
    guard data.count <= 1_024, String(data: data, encoding: .utf8) != nil else { return false }
    var parser = ShareStrictJSON(bytes: Array(data))
    return parser.object(strings: ["schemaVersion": "extraction-source-capabilities.v1", "tiktokAdmission": "ENABLED"])
  }

  static func youtubeAdmission(_ data: Data) -> Bool? {
    guard data.count <= 1_024, String(data: data, encoding: .utf8) != nil else { return nil }
    for tiktok in ["ENABLED", "DISABLED"] {
      for youtube in ["ENABLED", "DISABLED"] {
        var parser = ShareStrictJSON(bytes: Array(data))
        if parser.object(strings: ["schemaVersion": "extraction-source-capabilities.v2",
                                  "tiktokAdmission": tiktok, "youtubeAdmission": youtube]) { return youtube == "ENABLED" }
      }
    }
    return nil
  }

  private mutating func object(strings: [String: String], literals: [String: String] = [:]) -> Bool {
    whitespace()
    guard take(123) else { return false }
    var remaining = Set(strings.keys).union(literals.keys)
    while true {
      whitespace()
      guard let key = string(), remaining.remove(key) != nil else { return false }
      whitespace()
      guard take(58) else { return false }
      whitespace()
      if let expected = strings[key] {
        guard string() == expected else { return false }
      } else if let expected = literals[key] {
        guard literal(expected) else { return false }
      } else {
        return false
      }
      whitespace()
      if take(125) { break }
      guard take(44) else { return false }
    }
    whitespace()
    return remaining.isEmpty && offset == bytes.count
  }

  private mutating func whitespace() {
    while offset < bytes.count && [9, 10, 13, 32].contains(bytes[offset]) { offset += 1 }
  }

  private mutating func take(_ byte: UInt8) -> Bool {
    guard offset < bytes.count, bytes[offset] == byte else { return false }
    offset += 1
    return true
  }

  private mutating func literal(_ value: String) -> Bool {
    for byte in value.utf8 { if !take(byte) { return false } }
    return true
  }

  private mutating func string() -> String? {
    let start = offset
    guard take(34) else { return nil }
    while offset < bytes.count {
      let byte = bytes[offset]
      offset += 1
      if byte == 34 {
        return (try? JSONSerialization.jsonObject(
          with: Data(bytes[start..<offset]), options: .fragmentsAllowed
        )) as? String
      }
      guard byte >= 32 else { return nil }
      if byte == 92 {
        guard offset < bytes.count else { return nil }
        offset += 1
      }
    }
    return nil
  }
}

final class ShareClient: Sendable {
  private let origin: URL
  private let profile: ShareIngestionProfile?
  init(origin: URL, qualityEnabled: Bool = Bundle.main.object(forInfoDictionaryKey: "PinPopQualityExtractionEnabled") as? Bool ?? false) { self.origin = origin; self.profile = ShareIngestionProfile.resolve(Bundle.main.infoDictionary ?? [:], qualityFallback: qualityEnabled) }

  init(origin: URL, profile: ShareIngestionProfile) { self.origin = origin; self.profile = profile }

  func submit(
    url: URL, requestId: UUID, grant: String, timeout: TimeInterval = 5, completionPolicy: ShareCompletionPolicy? = nil,
    sourceContract: ShareSourceContract? = nil, submittedURL: String? = nil
  ) async -> ShareSubmission {
    guard timeout.isFinite, timeout > 0 else { return .unknown }
    let budget = min(timeout, 5)
    guard let profile = profile, sourceContract == nil || profile == .naver else { return .rejected }
    let target = origin.appending(path: profile.path)
    var request = URLRequest(
      url: target,
      cachePolicy: .reloadIgnoringLocalAndRemoteCacheData,
      timeoutInterval: budget
    )
    request.httpMethod = "POST"
    if profile == .naver { request.setValue("neutral-v2", forHTTPHeaderField: "X-PinPop-Place-Contract") }
    if profile == .naver, let policy = completionPolicy {
      request.setValue(policy.rawValue, forHTTPHeaderField: "X-PinPop-Extraction-Completion")
    }
    if let sourceContract { request.setValue(sourceContract.rawValue, forHTTPHeaderField: "X-PinPop-Source-Contract") }
    request.setValue("application/json", forHTTPHeaderField: "Content-Type")
    request.setValue("application/json", forHTTPHeaderField: "Accept")
    request.setValue("PinPopShare \(grant)", forHTTPHeaderField: "Authorization")
    request.httpBody = try? JSONSerialization.data(withJSONObject: [
      "url": submittedURL ?? url.absoluteString,
      "clientRequestId": requestId.uuidString.lowercased(),
    ], options: [.sortedKeys])
    return await ShareHTTPAttempt(request: request, requestId: requestId, sourceContract: sourceContract).run()
  }
}

private final class ShareHTTPAttempt: NSObject, URLSessionDataDelegate, @unchecked Sendable {
  private static let maximumBytes = 8_192
  private let lock = NSLock()
  private let request: URLRequest
  private let requestId: UUID
  private let sourceContract: ShareSourceContract?
  private var completed = false
  private var data = Data()
  private var response: HTTPURLResponse?
  private var continuation: CheckedContinuation<ShareSubmission, Never>?
  private var session: URLSession?
  private var task: URLSessionDataTask?

  init(request: URLRequest, requestId: UUID, sourceContract: ShareSourceContract?) {
    self.request = request
    self.requestId = requestId
    self.sourceContract = sourceContract
  }

  func run() async -> ShareSubmission {
    await withTaskCancellationHandler {
      await withCheckedContinuation { continuation in
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        configuration.urlCredentialStorage = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        configuration.timeoutIntervalForRequest = request.timeoutInterval
        configuration.timeoutIntervalForResource = request.timeoutInterval
        let session = URLSession(configuration: configuration, delegate: self, delegateQueue: nil)
        let task = session.dataTask(with: request)
        lock.lock()
        let alreadyCancelled = completed || Task.isCancelled
        if !alreadyCancelled {
          self.continuation = continuation
          self.session = session
          self.task = task
        }
        lock.unlock()
        guard !alreadyCancelled else {
          session.invalidateAndCancel()
          continuation.resume(returning: .unknown)
          return
        }
        DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + request.timeoutInterval) { [self] in
          finish(.unknown)
        }
        task.resume()
      }
    } onCancel: { [self] in
      finish(.unknown)
    }
  }

  func urlSession(
    _ session: URLSession,
    dataTask: URLSessionDataTask,
    didReceive response: URLResponse,
    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
  ) {
    guard let http = response as? HTTPURLResponse,
          response.expectedContentLength <= Self.maximumBytes
    else {
      completionHandler(.cancel)
      finish(.unknown)
      return
    }
    lock.lock()
    self.response = http
    lock.unlock()
    completionHandler(.allow)
  }

  func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive chunk: Data) {
    lock.lock()
    let accepted = !completed && data.count + chunk.count <= Self.maximumBytes
    if accepted { data.append(chunk) }
    lock.unlock()
    if !accepted { finish(.unknown) }
  }

  func urlSession(
    _ session: URLSession,
    task: URLSessionTask,
    willPerformHTTPRedirection response: HTTPURLResponse,
    newRequest request: URLRequest,
    completionHandler: @escaping (URLRequest?) -> Void
  ) {
    completionHandler(nil)
    finish(.unknown)
  }

  func urlSession(
    _ session: URLSession,
    task: URLSessionTask,
    didCompleteWithError error: Error?
  ) {
    guard error == nil else { finish(.unknown); return }
    lock.lock()
    let response = self.response
    let data = self.data
    lock.unlock()
    guard let response else { finish(.unknown); return }
    finish(ShareHTTPResponse.classify(response, data: data, requestId: requestId, sourceContract: sourceContract))
  }

  private func finish(_ outcome: ShareSubmission) {
    lock.lock()
    guard !completed else { lock.unlock(); return }
    completed = true
    let continuation = self.continuation
    let task = self.task
    let session = self.session
    self.continuation = nil
    self.task = nil
    self.session = nil
    lock.unlock()
    task?.cancel()
    session?.invalidateAndCancel()
    continuation?.resume(returning: outcome)
  }
}


/** An invocation owns its ephemeral session, one-second total timeout, and no shared policy cache. */
struct ShareReleasePolicyClient {
  let origin: URL
  func requiresUpdate(installed: String?, timeout: TimeInterval = 1) async -> Bool {
    guard ShareReleasePolicy.version(installed) != nil, timeout > 0,
          var components = URLComponents(url:origin,resolvingAgainstBaseURL:false),
          components.user == nil, components.password == nil, components.query == nil, components.fragment == nil,
          (components.path.isEmpty || components.path == "/"),
          components.scheme == "https" || (components.scheme == "http" &&
            ["localhost", "127.0.0.1", "[::1]"].contains(components.host ?? "")) else { return false }
    components.path = "/api/v1/client-release-policy/ios"
    guard let url = components.url else { return false }
    var request = URLRequest(url:url,cachePolicy:.reloadIgnoringLocalAndRemoteCacheData,timeoutInterval:min(1,timeout))
    request.httpMethod = "GET"
    request.httpShouldHandleCookies = false
    request.setValue("application/json",forHTTPHeaderField:"Accept")
    guard let data = await SharePolicyHTTPAttempt(request: request, maximumBytes: 4_096).run() else { return false }
    return ShareReleasePolicy.parse(data)?.requiresUpdate(installed) ?? false
  }
}

struct ShareTikTokCapabilityClient {
  let origin: URL

  func permitsShare(timeout: TimeInterval) async -> Bool {
    guard let bytes = await read(timeout: timeout, selector: nil) else { return false }
    return ShareStrictJSON.enablesTikTok(bytes)
  }

  func youtubeAdmission(timeout: TimeInterval) async -> Bool? {
    guard let bytes = await read(timeout: timeout, selector: ShareSourceContract.youtube.rawValue) else { return nil }
    return ShareStrictJSON.youtubeAdmission(bytes)
  }

  private func read(timeout: TimeInterval, selector: String?) async -> Data? {
    guard timeout.isFinite, timeout > 0,
          var origin = URLComponents(url: origin, resolvingAgainstBaseURL: false),
          origin.scheme == "https", origin.host?.isEmpty == false,
          origin.user == nil, origin.password == nil, origin.query == nil, origin.fragment == nil,
          origin.path.isEmpty || origin.path == "/" else { return nil }
    origin.path = "/api/v3/extraction-source-capabilities"
    guard let url = origin.url else { return nil }
    var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: min(1, timeout))
    request.httpMethod = "GET"
    request.httpShouldHandleCookies = false
    request.setValue("application/json", forHTTPHeaderField: "Accept")
    request.setValue("no-store", forHTTPHeaderField: "Cache-Control")
    if let selector { request.setValue(selector, forHTTPHeaderField: "X-PinPop-Source-Contract") }
    return await SharePolicyHTTPAttempt(request: request, maximumBytes: 1_024, requiresNoStore: true,
                                        expectedSourceContract: selector).run()
  }
}

private final class SharePolicyHTTPAttempt: NSObject, URLSessionDataDelegate, @unchecked Sendable {
  private let lock = NSLock()
  private let request: URLRequest
  private let maximumBytes: Int
  private let requiresNoStore: Bool
  private let expectedSourceContract: String?
  private var completed = false
  private var data = Data()
  private var continuation: CheckedContinuation<Data?, Never>?
  private var session: URLSession?
  init(request: URLRequest, maximumBytes: Int, requiresNoStore: Bool = false, expectedSourceContract: String? = nil) {
    self.request = request
    self.maximumBytes = maximumBytes
    self.requiresNoStore = requiresNoStore
    self.expectedSourceContract = expectedSourceContract
  }

  func run() async -> Data? {
    await withTaskCancellationHandler {
      await withCheckedContinuation { continuation in
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage=nil; config.urlCredentialStorage=nil; config.urlCache=nil
        config.httpShouldSetCookies=false
        config.timeoutIntervalForRequest=request.timeoutInterval
        config.timeoutIntervalForResource=request.timeoutInterval
        let session=URLSession(configuration:config,delegate:self,delegateQueue:nil)
        let task=session.dataTask(with:request)
        lock.lock()
        let cancelled=completed || Task.isCancelled
        if !cancelled { self.continuation=continuation; self.session=session }
        lock.unlock()
        guard !cancelled else { session.invalidateAndCancel(); continuation.resume(returning:nil); return }
        DispatchQueue.global(qos:.userInitiated).asyncAfter(deadline:.now()+request.timeoutInterval) { [self] in finish(nil) }
        task.resume()
      }
    } onCancel: { [self] in finish(nil) }
  }
  func urlSession(_ session:URLSession, dataTask:URLSessionDataTask, didReceive response:URLResponse,
    completionHandler:@escaping (URLSession.ResponseDisposition)->Void) {
    guard let http=response as? HTTPURLResponse, http.statusCode == 200,
      http.mimeType?.lowercased() == "application/json", response.expectedContentLength <= maximumBytes,
      expectedSourceContract == nil || http.value(forHTTPHeaderField: "X-PinPop-Source-Contract") == expectedSourceContract,
      !requiresNoStore || http.value(forHTTPHeaderField: "Cache-Control")?.lowercased()
        .split(separator: ",").map({ $0.trimmingCharacters(in: .whitespacesAndNewlines) }).contains("no-store") == true
    else { completionHandler(.cancel); finish(nil); return }
    completionHandler(.allow)
  }
  func urlSession(_ session:URLSession, dataTask:URLSessionDataTask, didReceive chunk:Data) {
    lock.lock()
    let accept = !completed && data.count + chunk.count <= maximumBytes
    if accept { data.append(chunk) }
    lock.unlock()
    if !accept { finish(nil) }
  }
  func urlSession(_ session:URLSession, task:URLSessionTask, willPerformHTTPRedirection response:HTTPURLResponse,
    newRequest request:URLRequest, completionHandler:@escaping (URLRequest?)->Void) {
    completionHandler(nil); finish(nil)
  }
  func urlSession(_ session:URLSession, task:URLSessionTask, didReceive challenge:URLAuthenticationChallenge,
    completionHandler:@escaping (URLSession.AuthChallengeDisposition, URLCredential?)->Void) {
    // Preserve OS server-trust evaluation; never answer HTTP credentials or client-certificate challenges.
    completionHandler(challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust
      ? .performDefaultHandling : .cancelAuthenticationChallenge, nil)
  }
  func urlSession(_ session:URLSession, task:URLSessionTask, didCompleteWithError error:Error?) {
    lock.lock(); let bytes=data; lock.unlock()
    finish(error == nil ? bytes : nil)
  }
  private func finish(_ policy: Data?) {
    lock.lock()
    guard !completed else { lock.unlock(); return }
    completed=true
    let continuation=self.continuation, session=self.session
    self.continuation=nil; self.session=nil
    lock.unlock()
    session?.invalidateAndCancel(); continuation?.resume(returning:policy)
  }
}

// Both extension delivery paths enter through this gate before touching a grant or handoff.
enum ShareReleasePolicyGate {
  @MainActor
  static func run<Result>(deadline: TimeInterval,
    now: () -> TimeInterval = { ProcessInfo.processInfo.systemUptime },
    check: (TimeInterval) async -> Bool, blocked: Result, expired: Result,
    perform: () async -> Result) async -> Result {
    guard !Task.isCancelled, deadline > now() else { return expired }
    if await check(min(1, deadline - now())) { return blocked }
    guard !Task.isCancelled, deadline > now() else { return expired }
    return await perform()
  }
}
