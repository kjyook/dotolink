import ExpoModulesCore
import KakaoSDKAuth
import KakaoSDKCommon
import KakaoSDKUser
import UIKit

final class PinPopNonRetainingKakaoTokens: TokenManagable {
  func setToken(_ token: OAuthToken?) {}
  func getToken() -> OAuthToken? { nil }
  func deleteToken() {}
}

@MainActor
private final class PinPopKakaoLoginCoordinator {
  static let shared = PinPopKakaoLoginCoordinator()
  private var initialized = false
  private var lease: PinPopKakaoLease?
  private var completion: (([String: String]) -> Void)?

  static var key: String? {
    PinPopKakaoCallback.validKey(Bundle.main.object(forInfoDictionaryKey: "PinPopKakaoLoginNativeAppKey") as? String)
  }

  func availability() -> String {
    #if DEBUG
    // Kakao's DEBUG logger can print credentials even with loggingEnable=false.
    return "unavailable"
    #else
    guard Self.key != nil,
          Bundle.main.object(forInfoDictionaryKey: "UIApplicationSceneManifest") == nil else { return "unavailable" }
    if lease != nil { return "busy" }
    // Check existence only, before ANY SDK singleton/default-manager initialization.
    // Never restore, migrate, inspect, or delete credentials left by another SDK user.
    guard ["com.kakao.sdk.oauth_token", "kakao.open.sdk.AccessToken", "kakao.open.sdk.RefreshToken"]
      .allSatisfy({ UserDefaults.standard.object(forKey: $0) == nil }) else { return "unavailable" }
    return UIApplication.shared.canOpenURL(URL(string: "kakaokompassauth://authorize")!) ? "available" : "unavailable"
    #endif
  }

  func authenticate(id: String, completion: @escaping ([String: String]) -> Void) {
    guard UUID(uuidString: id) != nil else { completion(["kind": "failed"]); return }
    let status = availability()
    guard status == "available", let key = Self.key else {
      completion(["kind": status == "busy" ? "busy" : "launch-unavailable"])
      return
    }
    #if !DEBUG
    // This uninterrupted main-thread block runs before the first SDK login.
    if !initialized {
      Auth.shared.setTokenManager(PinPopNonRetainingKakaoTokens())
      KakaoSDK.initSDK(appKey: key, loggingEnable: false)
      initialized = true
    }
    let current = PinPopKakaoLease(id: id)
    lease = current
    self.completion = completion
    UserApi.shared.loginWithKakaoTalk(launchMethod: .UniversalLinkOnly) { [weak self, weak current] token, error in
      // Official SDK callbacks are delivered on main. Do not capture token in a queued task.
      MainActor.assumeIsolated {
        guard let self, let current, self.lease === current else { return }
        self.lease = nil
        let resolve = self.completion
        self.completion = nil
        guard !current.cancelled else { return }
        if let error = error as? SdkError {
          switch error {
          case .ClientFailed(reason: .NotSupported, errorMessage: _): resolve?(["kind": "launch-unavailable"])
          case .ClientFailed(reason: .Cancelled, errorMessage: _): resolve?(["kind": "cancelled"])
          default: resolve?(["kind": "failed"])
          }
        } else if error == nil, let accessToken = token?.accessToken,
                  (1...2048).contains(accessToken.utf8.count),
                  accessToken.utf8.allSatisfy({ (33...126).contains($0) }) {
          resolve?(["kind": "credential", "accessToken": accessToken])
        } else { resolve?(["kind": "failed"]) }
        // Neither OAuthToken nor refresh/ID token is retained or bridged.
      }
    }
    #endif
  }

  func cancel(id: String) {
    guard let current = lease, current.id == id else { return }
    current.cancel()
    let resolve = completion
    completion = nil
    resolve?(["kind": "cancelled"])
    // There is no official Talk cancellation API. Keep the physical lease until
    // its terminal callback; never logout/unlink or mutate the SDK's handler.
  }

  func handle(_ url: URL, options: [UIApplication.OpenURLOptionsKey: Any]) -> Bool {
    guard PinPopKakaoCallback.owns(url, key: Self.key) else { return false }
    if PinPopKakaoCallback.admits(url, key: Self.key), let current = lease, current.forward() {
      _ = AuthController.handleOpenUrl(url: url, options: options)
    }
    // Owned malformed, cold, duplicate, or cancelled callbacks must not reach JS.
    return true
  }
}

public final class PinPopKakaoLoginModule: Module {
  public func definition() -> ModuleDefinition {
    Name("PinPopKakaoLogin")
    AsyncFunction("availability") { () -> String in
      MainActor.assumeIsolated { PinPopKakaoLoginCoordinator.shared.availability() }
    }.runOnQueue(.main)
    AsyncFunction("authenticate") { (attemptId: String, promise: Promise) in
      MainActor.assumeIsolated {
        PinPopKakaoLoginCoordinator.shared.authenticate(id: attemptId) { promise.resolve($0) }
      }
    }.runOnQueue(.main)
    AsyncFunction("cancel") { (attemptId: String) in
      MainActor.assumeIsolated { PinPopKakaoLoginCoordinator.shared.cancel(id: attemptId) }
    }.runOnQueue(.main)
  }
}

public final class PinPopKakaoLoginAppDelegateSubscriber: ExpoAppDelegateSubscriber {
  @MainActor
  public func application(_ app: UIApplication, open url: URL,
    options: [UIApplication.OpenURLOptionsKey: Any] = [:]) -> Bool {
    PinPopKakaoLoginCoordinator.shared.handle(url, options: options)
  }
}

public final class PinPopKakaoLoginReactDelegateHandler: ExpoReactDelegateHandler {
  public override func createReactRootView(reactDelegate: ExpoReactDelegate, moduleName: String,
    initialProperties: [AnyHashable: Any]?, launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> UIView? {
    MainActor.assumeIsolated {
      guard let url = launchOptions?[.url] as? URL,
            PinPopKakaoCallback.owns(url, key: PinPopKakaoLoginCoordinator.key) else { return nil }
      var sanitized = launchOptions
      sanitized?.removeValue(forKey: .url)
      return reactDelegate.reactNativeFactory.recreateRootView(withBundleURL: nil,
        moduleName: moduleName, initialProps: initialProperties, launchOptions: sanitized)
    }
  }
}
