import ExpoModulesCore
import UIKit

/// Presentation-only bridge. No installation, credential or notification state is accessed.
public final class PinPopOnboardingShareModule: Module {
  private var activeShare: OnboardingShareSession?

  public func definition() -> ModuleDefinition {
    Name("PinPopOnboardingShare")

    View(OnboardingSheetConfigurationView.self) {
      Prop("sheetHeight") { (view: OnboardingSheetConfigurationView, height: Double) in
        view.sheetHeight = height
      }
    }

    AsyncFunction("openNotificationSettings") { (promise: Promise) in
      guard UIApplication.shared.applicationState == .active,
            let url = URL(string: UIApplication.openNotificationSettingsURLString) else {
        throw NSError(domain: "PinPopOnboardingShare", code: 2,
                      userInfo: [NSLocalizedDescriptionKey: "Notification settings are unavailable"])
      }
      UIApplication.shared.open(url) { opened in
        if opened { promise.resolve(nil) }
        else { promise.reject("ERR_NOTIFICATION_SETTINGS", "Notification settings could not open") }
      }
    }.runOnQueue(.main)

    AsyncFunction("present") { (requestID: String, height: Double, promise: Promise) in
      guard self.activeShare == nil, height.isFinite, height > 0,
            let presenter = self.appContext?.utilities?.currentViewController(),
            presenter.viewIfLoaded?.window != nil,
            !presenter.isBeingDismissed,
            UIApplication.shared.applicationState == .active else {
        throw NSError(domain: "PinPopOnboardingShare", code: 1,
                      userInfo: [NSLocalizedDescriptionKey: "Share presentation is unavailable"])
      }
      let session = OnboardingShareSession(id: requestID, promise: promise) { [weak self] id in
        if self?.activeShare?.id == id { self?.activeShare = nil }
      }
      self.activeShare = session
      session.present(from: presenter, height: CGFloat(height))
    }.runOnQueue(.main)

    AsyncFunction("dismiss") { (requestID: String) in
      guard self.activeShare?.id == requestID else { return }
      self.activeShare?.dismiss()
    }.runOnQueue(.main)
  }
}

/// Configures the containing RN page-sheet before its first UIKit layout. It does
/// not host React content or take over RN's presentation/dismissal delegate.
private final class OnboardingSheetConfigurationView: ExpoView {
  var sheetHeight: Double = 1 { didSet { configureSheet() } }
  private weak var configuredController: UIViewController?
  private var configuredHeight: Double?

  override func didMoveToSuperview() {
    super.didMoveToSuperview()
    configureSheet()
  }

  override func didMoveToWindow() {
    super.didMoveToWindow()
    configureSheet()
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    configureSheet()
  }

  private func configureSheet() {
    guard sheetHeight.isFinite, sheetHeight > 0 else { return }
    var responder: UIResponder? = next
    while let current = responder {
      if let controller = current as? UIViewController {
        guard controller.modalPresentationStyle == .pageSheet,
              let sheet = controller.sheetPresentationController else { return }
        guard configuredController !== controller || configuredHeight != sheetHeight else { return }
        configuredController = controller
        configuredHeight = sheetHeight
        let height = CGFloat(sheetHeight)
        let guide = UISheetPresentationController.Detent.Identifier("dotolink-notification-guide")
        sheet.detents = [.custom(identifier: guide) { [weak controller] context in
          let bottom = controller?.viewIfLoaded?.safeAreaInsets.bottom ?? 0
          return min(max(1, height - bottom), context.maximumDetentValue)
        }]
        sheet.selectedDetentIdentifier = guide
        sheet.largestUndimmedDetentIdentifier = nil
        sheet.prefersScrollingExpandsWhenScrolledToEdge = false
        sheet.prefersGrabberVisible = true
        sheet.preferredCornerRadius = 30
        sheet.invalidateDetents()
        // One fixed resting height. The explicit close action dismisses completely.
        controller.isModalInPresentation = true
        return
      }
      responder = current.next
    }
  }
}

private final class OnboardingShareSession: NSObject, UISheetPresentationControllerDelegate {
  let id: String
  private let promise: Promise
  private let onFinish: (String) -> Void
  private var finished = false
  private var activityError: Error?
  private let controller = UIActivityViewController(
    activityItems: [URL(string: "https://dev.dotolink.example")!], applicationActivities: nil
  )

  init(id: String, promise: Promise, onFinish: @escaping (String) -> Void) {
    self.id = id
    self.promise = promise
    self.onFinish = onFinish
    super.init()
  }

  func present(from presenter: UIViewController, height: CGFloat) {
    controller.modalPresentationStyle = .pageSheet
    if let sheet = controller.sheetPresentationController {
      let guide = UISheetPresentationController.Detent.Identifier("dotolink-guide")
      sheet.detents = [.custom(identifier: guide) { context in
        min(height, context.maximumDetentValue)
      }]
      sheet.selectedDetentIdentifier = guide
      sheet.largestUndimmedDetentIdentifier = guide
      sheet.prefersScrollingExpandsWhenScrolledToEdge = false
      sheet.prefersEdgeAttachedInCompactHeight = true
      sheet.widthFollowsPreferredContentSizeWhenEdgeAttached = true
      sheet.delegate = self
    }
    if let popover = controller.popoverPresentationController {
      popover.sourceView = presenter.view
      popover.sourceRect = CGRect(x: presenter.view.bounds.midX,
                                  y: presenter.view.bounds.maxY, width: 0, height: 0)
    }
    controller.completionWithItemsHandler = { [weak self] _, _, _, error in
      guard let self else { return }
      self.activityError = error
      if let transition = self.controller.transitionCoordinator {
        transition.animate(alongsideTransition: nil) { _ in self.finish() }
      } else {
        DispatchQueue.main.async { self.finish() }
      }
    }
    presenter.present(controller, animated: !UIAccessibility.isReduceMotionEnabled)
  }

  func dismiss() {
    controller.dismiss(animated: !UIAccessibility.isReduceMotionEnabled) { [weak self] in
      self?.finish()
    }
  }

  func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
    finish()
  }

  private func finish() {
    guard !finished else { return }
    finished = true
    // Returning from the system UI never asserts that a favorite was actually added.
    if activityError != nil {
      promise.reject("ERR_ONBOARDING_SHARE", "Share activity failed")
    } else {
      promise.resolve(nil)
    }
    onFinish(id)
  }
}
