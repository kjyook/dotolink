import CoreText
import UIKit

/// 문구를 표시 직전에 표시 언어로 바꾸는 label. 문구를 넣는 쪽의 한국어 문자열은 그대로 둔다.
private final class ShareLabel: UILabel {
  override var text: String? {
    get { super.text }
    set { super.text = newValue.map(SharePresentation.displayed) }
  }
}

/// 제목을 표시 직전에 표시 언어로 바꾸는 button.
private final class ShareButton: UIButton {
  override func setTitle(_ title: String?, for state: UIControl.State) {
    super.setTitle(title.map(SharePresentation.displayed), for: state)
  }
}

final class ShareViewController: UIViewController {
  private let titleLabel: UILabel = ShareLabel()
  private let message: UILabel = ShareLabel()
  private let closeButton: UIButton = ShareButton(type: .system)
  private let card = UIView()
  private let ambientShadow = CALayer()
  private var squirrelWidth: NSLayoutConstraint!
  private var squirrelHeight: NSLayoutConstraint!
  private var rowMinimumHeight: NSLayoutConstraint!
  private var cardMinimumHeight: NSLayoutConstraint!
  private var recoveryWidth: NSLayoutConstraint!
  private var acceptedWidth: NSLayoutConstraint!
  private var bannerAnimator: UIViewPropertyAnimator?
  private var acceptedBannerPending = false
  private var hasAppeared = false
  private var retry: (() -> Void)?
  private var submissionTask: Task<Void, Never>?
  private var attempt = UUID()
  private var requestFinished = false
  private var importReady: Bool?
  private var presentation: SharePresentation?

  override func viewDidLoad() {
    super.viewDidLoad()
    configureBanner()
    NotificationCenter.default.addObserver(
      self, selector: #selector(announcementDidFinish(_:)),
      name: UIAccessibility.announcementDidFinishNotification, object: nil
    )
    submit()
  }

  private func configureBanner() {
    view.backgroundColor = .clear
    view.isOpaque = false
    for name in ["KakaoOTFRegular", "KakaoOTFBold"] {
      if let url = Bundle.main.url(forResource: name, withExtension: "otf") {
        CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
      }
    }
    titleLabel.font = scaledFont("KakaoOTFBold", size: 16, style: .headline)
    message.font = scaledFont("KakaoOTFRegular", size: 12, style: .subheadline)
    titleLabel.textColor = UIColor(red: 30/255, green: 27/255, blue: 24/255, alpha: 1)
    message.textColor = UIColor(red: 106/255, green: 99/255, blue: 90/255, alpha: 1)
    for label in [titleLabel, message] {
      label.numberOfLines = 0
      label.adjustsFontForContentSizeCategory = true
      label.setContentCompressionResistancePriority(.required, for: .vertical)
    }
    titleLabel.accessibilityIdentifier = "share-banner-title"
    message.accessibilityIdentifier = "share-banner-message"
    let squirrel = UIImageView(image: UIImage(named: "ShareSquirrel"))
    squirrel.contentMode = .scaleAspectFit
    squirrel.transform = CGAffineTransform(scaleX: -1, y: 1)
    squirrel.isAccessibilityElement = false
    squirrel.translatesAutoresizingMaskIntoConstraints = false
    squirrelWidth = squirrel.widthAnchor.constraint(equalToConstant: 50)
    squirrelHeight = squirrel.heightAnchor.constraint(equalToConstant: 46)
    NSLayoutConstraint.activate([squirrelWidth, squirrelHeight])
    let copy = UIStackView(arrangedSubviews: [titleLabel, message])
    copy.axis = .vertical; copy.spacing = 4
    let row = UIStackView(arrangedSubviews: [squirrel, copy])
    row.axis = .horizontal; row.spacing = 12; row.alignment = .center
    rowMinimumHeight = row.heightAnchor.constraint(greaterThanOrEqualToConstant: 46)
    rowMinimumHeight.isActive = true
    closeButton.titleLabel?.font = scaledFont("KakaoOTFBold", size: 16, style: .body)
    closeButton.titleLabel?.adjustsFontForContentSizeCategory = true
    closeButton.titleLabel?.numberOfLines = 0
    closeButton.titleLabel?.textAlignment = .center
    closeButton.tintColor = UIColor(red: 94/255, green: 60/255, blue: 37/255, alpha: 1)
    closeButton.addTarget(self, action: #selector(close), for: .touchUpInside)
    closeButton.heightAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
    let content = UIStackView(arrangedSubviews: [row, closeButton])
    content.axis = .vertical; content.spacing = 12
    content.translatesAutoresizingMaskIntoConstraints = false
    let scroll = UIScrollView()
    scroll.translatesAutoresizingMaskIntoConstraints = false
    scroll.alwaysBounceVertical = false
    card.backgroundColor = .white
    card.accessibilityIdentifier = "share-banner-card"
    card.layer.cornerRadius = 20
    card.layer.cornerCurve = .continuous
    card.layer.shadowColor = UIColor(red: 74/255, green: 61/255, blue: 48/255, alpha: 1).cgColor
    card.layer.shadowOpacity = 0.14
    card.layer.shadowRadius = 2
    card.layer.shadowOffset = CGSize(width: 0, height: 2)
    ambientShadow.backgroundColor = UIColor.white.cgColor
    ambientShadow.cornerRadius = 20
    ambientShadow.cornerCurve = .continuous
    ambientShadow.shadowColor = UIColor(red: 43/255, green: 138/255, blue: 122/255, alpha: 1).cgColor
    ambientShadow.shadowOpacity = 0.1
    ambientShadow.shadowRadius = 14
    ambientShadow.shadowOffset = CGSize(width: 0, height: 12)
    card.layer.insertSublayer(ambientShadow, at: 0)
    card.isHidden = true
    card.translatesAutoresizingMaskIntoConstraints = false
    card.addSubview(scroll); scroll.addSubview(content); view.addSubview(card)
    recoveryWidth = card.widthAnchor.constraint(equalTo: view.safeAreaLayoutGuide.widthAnchor, constant: -60)
    recoveryWidth.priority = .defaultHigh
    acceptedWidth = card.widthAnchor.constraint(equalToConstant: 200)
    acceptedWidth.priority = .defaultHigh
    updateAcceptedWidth()
    cardMinimumHeight = card.heightAnchor.constraint(greaterThanOrEqualToConstant: 60)
    let naturalHeight = card.heightAnchor.constraint(equalTo: content.heightAnchor, constant: 14)
    naturalHeight.priority = .defaultHigh
    NSLayoutConstraint.activate([
      recoveryWidth, naturalHeight,
      card.widthAnchor.constraint(lessThanOrEqualToConstant: 420),
      card.centerXAnchor.constraint(equalTo: view.safeAreaLayoutGuide.centerXAnchor),
      card.leadingAnchor.constraint(greaterThanOrEqualTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 16),
      card.trailingAnchor.constraint(lessThanOrEqualTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -16),
      card.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor, constant: -4),
      card.topAnchor.constraint(greaterThanOrEqualTo: view.safeAreaLayoutGuide.topAnchor, constant: 16),
      cardMinimumHeight,
      scroll.leadingAnchor.constraint(equalTo: card.leadingAnchor),
      scroll.trailingAnchor.constraint(equalTo: card.trailingAnchor),
      scroll.topAnchor.constraint(equalTo: card.topAnchor),
      scroll.bottomAnchor.constraint(equalTo: card.bottomAnchor),
      content.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor, constant: 16),
      content.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor, constant: -16),
      content.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor, constant: 7),
      content.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor, constant: -7),
      content.widthAnchor.constraint(equalTo: scroll.frameLayoutGuide.widthAnchor, constant: -32),
    ])
  }

  override func viewDidLayoutSubviews() {
    super.viewDidLayoutSubviews()
    ambientShadow.frame = card.bounds
    ambientShadow.shadowPath = UIBezierPath(roundedRect: card.bounds, cornerRadius: 20).cgPath
  }

  override func viewDidAppear(_ animated: Bool) {
    super.viewDidAppear(animated)
    hasAppeared = true
    presentAcceptedBannerIfReady()
  }

  override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
    super.traitCollectionDidChange(previousTraitCollection)
    if previousTraitCollection?.preferredContentSizeCategory != traitCollection.preferredContentSizeCategory {
      updateAcceptedWidth()
    }
  }

  private func updateAcceptedWidth() {
    acceptedWidth?.constant = UIFontMetrics(forTextStyle: .headline)
      .scaledValue(for: 200, compatibleWith: traitCollection)
  }

  private func setAcceptedStyle(_ accepted: Bool) {
    recoveryWidth.isActive = !accepted
    acceptedWidth.isActive = accepted
    squirrelWidth.constant = accepted ? 30 : 50
    squirrelHeight.constant = accepted ? 27.6 : 46
    rowMinimumHeight.constant = accepted ? 31 : 46
    cardMinimumHeight.constant = accepted ? 45 : 60
    card.backgroundColor = accepted
      ? UIColor(red: 246/255, green: 241/255, blue: 233/255, alpha: 1) : .white
    card.layer.cornerRadius = accepted ? 12 : 20
    card.layer.shadowOpacity = accepted ? 0 : 0.14
    ambientShadow.isHidden = accepted
  }

  private func resetBannerPresentation() {
    acceptedBannerPending = false
    bannerAnimator?.stopAnimation(true)
    bannerAnimator = nil
    card.isHidden = true
    card.transform = .identity
    setAcceptedStyle(false)
  }

  private func presentAcceptedBannerIfReady() {
    guard acceptedBannerPending, hasAppeared, view.window != nil, !requestFinished else { return }
    acceptedBannerPending = false
    view.layoutIfNeeded()
    if UIAccessibility.isReduceMotionEnabled {
      card.transform = .identity
      card.isHidden = false
      return
    }
    // Position the whole card below the root before its first visible frame.
    card.transform = CGAffineTransform(translationX: 0, y: view.bounds.maxY - card.frame.minY)
    card.isHidden = false
    let animator = UIViewPropertyAnimator(duration: 0.28, curve: .easeOut) { [weak card] in
      card?.transform = .identity
    }
    bannerAnimator = animator
    animator.startAnimation()
  }

  private func showAcceptedBanner() {
    setAcceptedStyle(true)
    titleLabel.text = "링크 수집 완료!"
    presentation = SharePresentation(
      acceptedAt: ProcessInfo.processInfo.systemUptime,
      waitsForAnnouncement: UIAccessibility.isVoiceOverRunning
    )
    acceptedBannerPending = true
    presentAcceptedBannerIfReady()
    announce(SharePresentation.acceptedAnnouncement)
  }

  private func scaledFont(_ name: String, size: CGFloat, style: UIFont.TextStyle) -> UIFont {
    UIFontMetrics(forTextStyle: style).scaledFont(
      for: UIFont(name: name, size: size) ?? .systemFont(ofSize: size), compatibleWith: traitCollection
    )
  }

  private func submit() {
    guard !requestFinished else { return }
    submissionTask?.cancel()
    resetBannerPresentation()
    attempt = UUID()
    let currentAttempt = attempt
    presentation = nil
    retry = nil
    closeButton.setTitle("닫기", for: .normal)
    titleLabel.text = nil
    message.text = nil
    message.isHidden = true
    closeButton.isHidden = true
    announce(SharePresentation.loadingTitle)
    submissionTask = Task { @MainActor [weak self] in
      guard let self else { return }
      let delivery = await performSubmission()
      guard !Task.isCancelled, attempt == currentAttempt, !requestFinished else { return }
      if case let .importHandoff(ready) = delivery {
        importReady = ready
        card.isHidden = false
        setAcceptedStyle(false)
        let title = ready ? "핀팝을 열어 계속하기" : "네이버 링크를 다시 공유해 주세요"
        let body = ready ? "핀팝에서 가져올 장소를 고를 수 있어요." : "핀팝을 연 뒤 네이버 지도에서 링크를 다시 공유해 주세요."
        titleLabel.text = title
        message.text = body
        message.isHidden = false
        closeButton.isHidden = false
        announce("\(title). \(body)")
        return
      }
      guard case let .extraction(outcome) = delivery else { return }
      if outcome != .accepted {
        card.isHidden = false
        message.isHidden = false
      }
      switch outcome {
      case .accepted:
        showAcceptedBanner()
        while !Task.isCancelled, attempt == currentAttempt, !requestFinished {
          if presentation?.shouldComplete(
            at: ProcessInfo.processInfo.systemUptime,
            voiceOverRunning: UIAccessibility.isVoiceOverRunning
          ) == true {
            requestFinished = true
            presentation = nil
            extensionContext?.completeRequest(returningItems: [], completionHandler: nil)
            return
          }
          do { try await Task.sleep(for: .milliseconds(100)) } catch { return }
        }
      case .updateRequired:
        setAcceptedStyle(false)
        titleLabel.text = "업데이트가 필요해요"
        message.text = "업데이트가 필요해요. 도토링크 앱을 열어 App Store에서 업데이트한 후 다시 공유해 주세요."
        closeButton.setTitle("닫기", for: .normal)
        closeButton.isHidden = false
        announce(message.text ?? "")
      case .unknown:
        titleLabel.text = "접수 여부를 확인하지 못했어요"
        message.text = "다시 시도하거나 앱에서 확인해 주세요."
        closeButton.setTitle("다시 시도", for: .normal)
        closeButton.isHidden = false
        retry = { [weak self] in self?.retry = nil; self?.submit() }
        announce("\(titleLabel.text ?? ""). \(message.text ?? "")")
      case .tiktokDisabled:
        titleLabel.text = "현재 TikTok 링크를 가져올 수 없어요."
        message.isHidden = true
        closeButton.isHidden = false
        announce(titleLabel.text ?? "")
      case .youtubeDisabled:
        titleLabel.text = "현재 YouTube 링크를 가져올 수 없어요."
        message.isHidden = true
        closeButton.isHidden = false
        announce(titleLabel.text ?? "")
      case .limitReached:
        titleLabel.text = "최근 공유 요청이 많아요"
        message.text = "앱에서 접수 내역을 확인하거나 잠시 후 다시 공유해 주세요."
        closeButton.isHidden = false
        announce("\(titleLabel.text ?? ""). \(message.text ?? "")")
      case .setupRequired:
        titleLabel.text = "도토링크 앱을 먼저 열어 주세요"
        message.text = "앱을 열면 공유 준비가 다시 끝나요. 로그인이 풀려 있다면 다시 로그인한 뒤 공유해 주세요."
        closeButton.isHidden = false
        announce("\(titleLabel.text ?? ""). \(message.text ?? "")")
      case .unsupportedLink:
        titleLabel.text = "지원하지 않는 링크예요"
        message.text = "게시물이나 릴스 링크를 공유해 주세요."
        closeButton.isHidden = false
        announce("\(titleLabel.text ?? ""). \(message.text ?? "")")
      case .multipleItems:
        titleLabel.text = "링크를 하나만 공유해 주세요"
        message.text = "여러 항목이 함께 공유됐어요. 링크 하나만 골라 다시 공유해 주세요."
        closeButton.isHidden = false
        announce("\(titleLabel.text ?? ""). \(message.text ?? "")")
      case .rejected, .idempotencyConflict:
        titleLabel.text = "공유 설정을 확인해 주세요"
        message.text = "도토링크 앱에서 로그인과 공유 설정을 확인한 후 다시 공유해 주세요."
        closeButton.isHidden = false
        announce(message.text ?? "")
      }
    }
  }

  private func announce(_ text: String) {
    if UIAccessibility.isVoiceOverRunning {
      UIAccessibility.post(notification: .announcement, argument: SharePresentation.displayed(text))
    }
  }

  @objc private func announcementDidFinish(_ notification: Notification) {
    guard !requestFinished,
          let text = notification.userInfo?[UIAccessibility.announcementStringValueUserInfoKey] as? String,
          let success = notification.userInfo?[UIAccessibility.announcementWasSuccessfulUserInfoKey] as? Bool
    else { return }
    presentation?.announcementDidFinish(text, successfully: success)
  }

  override func viewDidDisappear(_ animated: Bool) {
    hasAppeared = false
    resetBannerPresentation()
    submissionTask?.cancel()
    submissionTask = nil
    attempt = UUID()
    presentation = nil
    NotificationCenter.default.removeObserver(self)
    super.viewDidDisappear(animated)
  }

  private enum ShareDelivery { case importHandoff(ready: Bool), extraction(ShareSubmission) }

  private func performSubmission() async -> ShareDelivery {
    guard let appGroup = Bundle.main.object(forInfoDictionaryKey: "PinPopAppGroup") as? String,
          let context = extensionContext else { return .extraction(.rejected) }
    let deadline = ProcessInfo.processInfo.systemUptime + 5
    return await ShareReleasePolicyGate.run(deadline: deadline, check: { budget in
      guard let originText = Bundle.main.object(forInfoDictionaryKey: "PinPopApiOrigin") as? String,
            let origin = URL(string: originText) else { return false }
      return await ShareReleasePolicyClient(origin: origin).requiresUpdate(
        installed: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
        timeout: budget)
    }, blocked: ShareDelivery.extraction(.updateRequired), expired: ShareDelivery.extraction(.unknown)) { () async -> ShareDelivery in
    do {
      let payload = try await SharePayloadText.from(extensionContext: context)
      if let url = ImportHandoffContract.url(from: payload) {
        guard Bundle.main.object(forInfoDictionaryKey: "PinPopNaverBookmarkImportEnabled") as? Bool == true
        else { return .extraction(.unsupportedLink) }
        do {
          guard !Task.isCancelled, deadline > ProcessInfo.processInfo.systemUptime else { return .importHandoff(ready: false) }
          try ImportHandoffVault(appGroup: appGroup).publish(url)
          return .importHandoff(ready: true)
        } catch {
          return .importHandoff(ready: false)
        }
      }
      guard let originText = Bundle.main.object(forInfoDictionaryKey: "PinPopApiOrigin") as? String,
            let origin = URL(string: originText),
            let accessGroup = Bundle.main.object(forInfoDictionaryKey: "PinPopKeychainGroup") as? String,
            let profile = ShareIngestionProfile.resolve(
              Bundle.main.infoDictionary ?? [:],
              qualityFallback: Bundle.main.object(forInfoDictionaryKey: "PinPopQualityExtractionEnabled") as? Bool ?? false
            ) else { return .extraction(.rejected) }
      let shared = try SharedPost.parse(payload)
      guard shared.source == nil || profile == .naver else {
        return .extraction(shared.source == .youtube ? .youtubeDisabled : .tiktokDisabled)
      }
      let sharedURL = shared.url
      let vault = ShareVault(accessGroup: accessGroup, appGroup: appGroup)
      let client = ShareClient(origin: origin, profile: profile)
      let capability = ShareTikTokCapabilityClient(origin: origin)
      let tiktokCheck: ((TimeInterval) async -> Bool)?
      if shared.source == .tiktok {
        tiktokCheck = { (budget: TimeInterval) async -> Bool in
          await capability.permitsShare(timeout: budget)
        }
      } else {
        tiktokCheck = nil
      }
      let youtubeCheck: ((TimeInterval) async -> Bool?)?
      if shared.source == .youtube {
        youtubeCheck = { budget in await capability.youtubeAdmission(timeout: budget) }
      } else {
        youtubeCheck = nil
      }
      let result = await ShareSubmissionFlow.run(
        prepare: { try vault.prepare(url: sharedURL, profile: profile, sourceContract: shared.source,
                                     now: Date(), submittedURL: shared.submittedURL) },
        recover: { try vault.afterConfirmedConflict(url: sharedURL, profile: profile, original: $0, now: Date()) },
        send: { submission, remaining in
          await client.submit(url: sharedURL, requestId: submission.clientRequestId,
                              grant: submission.grant.grant, timeout: remaining, completionPolicy: submission.completionPolicy,
                              sourceContract: submission.sourceContract, submittedURL: shared.submittedURL)
        },
        deadline: deadline,
        tiktokCheck: tiktokCheck,
        youtubeCheck: youtubeCheck,
        prepareYoutubeReplay: { try vault.prepare(url: sharedURL, profile: profile, sourceContract: .youtube,
                                                   now: Date(), allowNew: false, submittedURL: shared.submittedURL) }
      )
      return .extraction(result)
    } catch ShareContractError.multiple {
      return .extraction(.multipleItems)
    } catch ShareContractError.invalid, ShareContractError.unsupported {
      return .extraction(.unsupportedLink)
    } catch { return .extraction(.rejected) }
    }
  }

  @objc private func close() {
    guard !requestFinished else { return }
    if let retry { retry(); return }
    requestFinished = true
    resetBannerPresentation()
    submissionTask?.cancel()
    submissionTask = nil
    presentation = nil
    if importReady == true {
      extensionContext?.completeRequest(returningItems: [], completionHandler: nil)
    } else if importReady == false {
      extensionContext?.cancelRequest(withError: CocoaError(.userCancelled))
    } else {
      extensionContext?.cancelRequest(withError: ShareContractError.unsupported)
    }
  }
}
