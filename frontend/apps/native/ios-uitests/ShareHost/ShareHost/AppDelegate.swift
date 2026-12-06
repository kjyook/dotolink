import Security
import UIKit
import UserNotifications

private enum VerificationSeedError: Error { case unavailable }

@main
final class AppDelegate: UIResponder, UIApplicationDelegate, UNUserNotificationCenterDelegate {
  var window: UIWindow?
  private weak var controller: ShareHostViewController?
  private var notificationTestID: String?

  func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
  ) -> Bool {
    let window = UIWindow(frame: UIScreen.main.bounds)
    let controller = ShareHostViewController()
    window.rootViewController = controller
    self.controller = controller
    self.window = window
    window.makeKeyAndVisible()
    do {
      if ProcessInfo.processInfo.arguments.contains("--verify-naver-handoff") {
        try seedImportBinding(
          known: !ProcessInfo.processInfo.arguments.contains("--verify-naver-binding-unknown")
        )
      } else {
        try seedSharedGrant()
      }
      controller.setSeedReady()
    } catch {
      controller.setSeedFailure()
    }
    configureNotificationVerificationIfRequested()
    return true
  }

  func applicationDidEnterBackground(_ application: UIApplication) {
    writeNotificationMarker("background")
  }

  func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    willPresent notification: UNNotification,
    withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
  ) {
    guard let type = extractionNotificationType(notification.request.content.userInfo) else {
      completionHandler([])
      return
    }
    controller?.setNotification(type: type, route: "foreground")
    writeNotificationMarker("foreground-consumed")
    completionHandler([.banner, .list, .sound])
  }

  func application(
    _ application: UIApplication,
    didReceiveRemoteNotification userInfo: [AnyHashable: Any]
  ) {
    guard application.applicationState == .active,
          let type = extractionNotificationType(userInfo)
    else { return }
    controller?.setNotification(type: type, route: "foreground")
    writeNotificationMarker("foreground-consumed")
  }

  func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    didReceive response: UNNotificationResponse,
    withCompletionHandler completionHandler: @escaping () -> Void
  ) {
    defer { completionHandler() }
    guard response.actionIdentifier == UNNotificationDefaultActionIdentifier,
          let type = extractionNotificationType(response.notification.request.content.userInfo)
    else { return }
    controller?.setNotification(type: type, route: "tap")
    writeNotificationMarker("tap-consumed")
  }

  private func configureNotificationVerificationIfRequested() {
    let prefix = "--notification-test-id="
    let defaultsKey = "PinPopNotificationVerificationTestID"
    let requestedTestID = ProcessInfo.processInfo.arguments
      .first(where: { $0.hasPrefix(prefix) })
      .map { String($0.dropFirst(prefix.count)) }
    if let requestedTestID {
      UserDefaults.standard.set(requestedTestID, forKey: defaultsKey)
    }
    guard let testID = requestedTestID ?? UserDefaults.standard.string(forKey: defaultsKey)
    else { return }
    notificationTestID = testID
    let center = UNUserNotificationCenter.current()
    center.delegate = self
    controller?.onNotificationArm = { [weak self] in
      self?.writeNotificationMarker("armed")
    }
    guard requestedTestID != nil else { return }
    center.requestAuthorization(options: [.alert, .sound]) { [weak self] granted, _ in
      DispatchQueue.main.async {
        guard granted else {
          self?.controller?.setNotificationPermissionDenied()
          return
        }
        UIApplication.shared.registerForRemoteNotifications()
        self?.controller?.setNotificationReady()
        self?.writeNotificationMarker("ready")
      }
    }
  }

  private func extractionNotificationType(_ userInfo: [AnyHashable: Any]) -> String? {
    guard userInfo["schemaVersion"] as? String == "native-extraction-notification.v1",
          let type = userInfo["type"] as? String,
          ["EXTRACTION_PROCESSING", "EXTRACTION_READY"].contains(type),
          let resumeID = userInfo["resumeId"] as? String,
          resumeID.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil,
          userInfo["jobId"] == nil
    else { return nil }
    return type == "EXTRACTION_PROCESSING" ? "processing" : "ready"
  }

  private func writeNotificationMarker(_ phase: String) {
    guard let notificationTestID,
          let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first
    else { return }
    let marker = documents.appendingPathComponent(
      "notification-\(notificationTestID)-\(phase)", isDirectory: false
    )
    try? "ready".write(to: marker, atomically: true, encoding: .utf8)
  }

  private func seedImportBinding(known: Bool) throws {
    guard let container = FileManager.default.containerURL(
      forSecurityApplicationGroupIdentifier: "group.com.pinpop.verification.share-ingestion"
    ) else { throw VerificationSeedError.unavailable }
    let record: [String: Any] = [
      "schemaVersion": 1,
      "binding": [
        "installationGeneration": UUID().uuidString.lowercased(),
        "bindingId": UUID().uuidString.lowercased(),
        "state": known ? "ANONYMOUS" : "UNKNOWN",
        "revision": 1,
      ],
    ]
    let url = container.appendingPathComponent("naver-import.v1.json", isDirectory: false)
    try JSONSerialization.data(withJSONObject: record).write(to: url, options: [.atomic, .completeFileProtection])
  }

  private func seedSharedGrant() throws {
    let appGroup = "group.com.pinpop.verification.share-ingestion"
    guard let container = FileManager.default.containerURL(
      forSecurityApplicationGroupIdentifier: appGroup
    ), let accessGroup = keychainAccessGroup()
    else { throw VerificationSeedError.unavailable }
    let marker = UUID().uuidString.lowercased()
    var markerURL = container.appendingPathComponent("installation-generation", isDirectory: false)
    try marker.write(to: markerURL, atomically: true, encoding: .utf8)
    var resourceValues = URLResourceValues()
    resourceValues.isExcludedFromBackup = true
    try markerURL.setResourceValues(resourceValues)

    let formatter = ISO8601DateFormatter()
    formatter.formatOptions = [.withInternetDateTime]
    let envelope: [String: Any] = [
      "schemaVersion": "native-share-grant-vault.v1",
      "grant": "ppig1_" + String(repeating: "a", count: 43),
      "generation": 1,
      "installationGeneration": marker,
      "expiresAt": formatter.string(from: Date().addingTimeInterval(3_600)),
      "ledgerHmacKey": String(repeating: "A", count: 43),
    ]
    let data = try JSONSerialization.data(withJSONObject: envelope, options: [.sortedKeys])
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrAccessGroup as String: accessGroup,
      kSecAttrService as String: "com.pinpop.share-ingestion.v1",
      kSecAttrAccount as String: "grant",
      kSecAttrSynchronizable as String: false,
    ]
    SecItemDelete(query as CFDictionary)
    var insert = query
    insert[kSecValueData as String] = data
    insert[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
    guard SecItemAdd(insert as CFDictionary, nil) == errSecSuccess else {
      throw VerificationSeedError.unavailable
    }
  }

  private func keychainAccessGroup() -> String? {
    Bundle.main.object(forInfoDictionaryKey: "PinPopKeychainAccessGroup") as? String
  }
}

private final class ShareHostViewController: UIViewController {
  private let status = UILabel()
  private let notificationStatus = UILabel()
  private let shareButton = UIButton(type: .system)
  private let notificationArmButton = UIButton(type: .system)
  var onNotificationArm: (() -> Void)?

  override func viewDidLoad() {
    super.viewDidLoad()
    // A chromatic source scene lets the OS integration test distinguish clear
    // extension presentation from an opaque white panel. Keep ordinary sharing.
    view.backgroundColor = ProcessInfo.processInfo.arguments.contains("--verify-share-transparency")
      ? UIColor(red: 0.1, green: 0.6, blue: 0.8, alpha: 1) : .systemBackground
    status.accessibilityIdentifier = "seed-pending"
    status.text = "공유 grant 준비 중"
    status.numberOfLines = 0
    status.textAlignment = .center
    notificationStatus.accessibilityIdentifier = "notification-idle"
    notificationStatus.text = "알림 검증 대기"
    notificationStatus.numberOfLines = 0
    notificationStatus.textAlignment = .center
    shareButton.accessibilityIdentifier = "share-button"
    shareButton.setTitle("Instagram 링크 공유", for: .normal)
    shareButton.addTarget(self, action: #selector(openShareSheet), for: .touchUpInside)
    shareButton.isEnabled = false
    notificationArmButton.accessibilityIdentifier = "notification-arm-button"
    notificationArmButton.setTitle("알림 검증 시작", for: .normal)
    notificationArmButton.addTarget(self, action: #selector(armNotificationVerification), for: .touchUpInside)
    let stack = UIStackView(
      arrangedSubviews: [status, notificationStatus, shareButton, notificationArmButton]
    )
    stack.axis = .vertical
    stack.alignment = .center
    stack.spacing = 24
    stack.translatesAutoresizingMaskIntoConstraints = false
    view.addSubview(stack)
    NSLayoutConstraint.activate([
      stack.leadingAnchor.constraint(greaterThanOrEqualTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 24),
      stack.trailingAnchor.constraint(lessThanOrEqualTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -24),
      stack.centerXAnchor.constraint(equalTo: view.centerXAnchor),
      stack.centerYAnchor.constraint(equalTo: view.centerYAnchor),
      shareButton.heightAnchor.constraint(greaterThanOrEqualToConstant: 44),
    ])
  }

  func setSeedReady() {
    status.accessibilityIdentifier = "seed-ready"
    status.text = "공유 grant 준비 완료"
    shareButton.isEnabled = true
  }

  func setSeedFailure() {
    status.accessibilityIdentifier = "seed-failed"
    status.text = "공유 grant 준비 실패"
    shareButton.isEnabled = false
  }

  func setNotificationReady() {
    notificationStatus.accessibilityIdentifier = "notification-ready"
    notificationStatus.text = "알림 권한 준비 완료"
  }

  func setNotificationPermissionDenied() {
    notificationStatus.accessibilityIdentifier = "notification-permission-denied"
    notificationStatus.text = "알림 권한 준비 실패"
  }

  func setNotification(type: String, route: String) {
    notificationStatus.accessibilityIdentifier = "notification-\(type)-\(route)"
    notificationStatus.text = "\(type) \(route)"
  }

  @objc private func armNotificationVerification() {
    onNotificationArm?()
  }

  @objc private func openShareSheet() {
    let naver = ProcessInfo.processInfo.arguments.contains("--verify-naver-handoff")
    guard let url = URL(string: naver ? "https://naver.me/AbCd1234" : "https://www.instagram.com/reel/Abcde_12/") else { return }
    let activity = UIActivityViewController(activityItems: [url], applicationActivities: nil)
    activity.completionWithItemsHandler = { [weak self] _, completed, _, _ in
      DispatchQueue.main.async {
        self?.status.accessibilityIdentifier = completed ? "share-returned" : "share-cancelled"
        self?.status.text = completed ? "원본 앱으로 돌아옴" : "공유 취소"
      }
    }
    present(activity, animated: false)
  }
}
