import ExpoModulesCore
import KakaoMapsSDK
import UIKit

final class PinPopKakaoMapView: ExpoView, MapControllerDelegate {
  let onMapEvent = EventDispatcher()
  static var appKey: String? {
    guard let key = Bundle.main.object(forInfoDictionaryKey: "PinPopKakaoMapNativeAppKey") as? String,
      key.utf8.count == 32, key.range(of: "^[0-9a-fA-F]{32}$", options: .regularExpression) != nil else { return nil }
    return key
  }
  private let container = KMViewContainer()
  private var controller: KMController?
  private var map: KakaoMap?
  private var labelLayer: LabelLayer?
  private var handlers: [any DisposableEventHandler] = []
  private var command: CandidateMapCommand?
  private var disposed = false
  private var announced = false
  private var attached = false
  private var drawGeneration = 0
  private var observer: NSObjectProtocol?

  required init(appContext: AppContext? = nil) {
    super.init(appContext: appContext)
    clipsToBounds = true
    addSubview(container)
    observer = NotificationCenter.default.addObserver(forName: UIApplication.willResignActiveNotification, object: nil, queue: .main) { [weak self] _ in self?.fail() }
  }
  deinit { if let observer = observer { NotificationCenter.default.removeObserver(observer) } }
  override func didMoveToWindow() {
    super.didMoveToWindow()
    if window == nil { if attached { dispose() } } else { attached = true; start() }
  }
  override func layoutSubviews() {
    super.layoutSubviews()
    container.frame = bounds
    if map?.viewRect.size != bounds.size { map?.viewRect = bounds; fit() }
    start()
  }
  func render(_ raw: String) {
    guard !disposed, let next = CandidateMapCommand.parse(raw), command?.accepts(next) != false else { return }
    command = next
    start()
    draw()
  }
  private func start() {
    guard !disposed, controller == nil, window != nil, bounds.width > 0, bounds.height > 0,
      command != nil, UIApplication.shared.applicationState == .active, let key = Self.appKey else { return }
    SDKInitializer.InitSDK(appKey: key)
    let engine = KMController(viewContainer: container)
    controller = engine
    engine.delegate = self
    if engine.prepareEngine() { engine.activateEngine() } else { fail() }
  }
  func addViews() {
    guard !disposed, let command = command else { return }
    let first = command.markers.first
    controller?.addView(MapviewInfo(viewName: "candidates", defaultPosition: MapPoint(longitude: first?.longitude ?? 127.0, latitude: first?.latitude ?? 37.5), defaultLevel: command.picking && first == nil ? 7 : 17))
  }
  func authenticationSucceeded() { if !disposed { controller?.activateEngine() } }
  func authenticationFailed(_ errorCode: Int, desc: String) { fail() }
  func addViewFailed(_ viewName: String, viewInfoName: String) { fail() }
  func addViewSucceeded(_ viewName: String, viewInfoName: String) {
    guard !disposed, let view = controller?.getView(viewName) as? KakaoMap else { return }
    map = view
    view.viewRect = bounds
    view.setMargins(UIEdgeInsets(top: 48, left: 48, bottom: 48, right: 48))
    let manager = view.getLabelManager()
    labelLayer = manager.addLabelLayer(option: LabelLayerOptions(layerID: "candidates", competitionType: .none, competitionUnit: .poi, orderType: .rank, zOrder: 1000))
    for index in 0..<5 {
      for selected in [false, true] {
        let id = "m\(index)-\(selected)"
        manager.addPoiStyle(PoiStyle(styleID: id, styles: [PerLevelPoiStyle(iconStyle: PoiIconStyle(symbol: markerImage(index + 1, selected: selected)))]))
      }
    }
    controller?.activateEngine()
    draw()
    if !announced { announced = true; emit("ready") }
  }
  func containerDidResized(_ size: CGSize) { guard !disposed else { return }; map?.viewRect = CGRect(origin: .zero, size: size); fit() }
  private func draw() {
    guard !disposed, let command = command, let labelLayer = labelLayer, let map = map else { return }
    drawGeneration += 1
    let generation = drawGeneration
    handlers.forEach { $0.dispose() }; handlers.removeAll(); labelLayer.clearAllItems()
    if command.picking {
      let revision = command.revision
      handlers.append(map.addMapTappedEventHandler(target: self) { target in { event in
        guard !target.disposed, target.drawGeneration == generation, target.command?.revision == revision,
          let map = target.map else { return }
        let coordinate = map.getPosition(event.point).wgsCoord
        if let data = target.command?.locationEvent(longitude: coordinate.longitude, latitude: coordinate.latitude) {
          target.onMapEvent(["data": data])
        }
      } })
    }
    for marker in command.markers {
      let options = PoiOptions(styleID: "\(marker.id)-\(marker.id == command.selected)", poiID: marker.id)
      options.clickable = !command.picking
      options.rank = marker.id == command.selected ? 1 : 0
      if let poi = labelLayer.addPoi(option: options, at: point(marker)) {
        let revision = command.revision
        handlers.append(poi.addPoiTappedEventHandler(target: self) { target in { _ in
          guard !target.disposed, target.drawGeneration == generation, target.command?.revision == revision, !command.picking else { return }
          target.emit("select", marker: marker.id)
        } })
      }
    }
    labelLayer.showAllPois()
    if let selected = command.markers.first(where: { $0.id == command.selected }) {
      map.moveCamera(CameraUpdate.make(target: point(selected), mapView: map))
    } else { fit() }
  }
  func fit() {
    guard !disposed, let map = map, let markers = command?.markers, !markers.isEmpty else { return }
    let points = markers.map(point)
    if points.count == 1 { map.moveCamera(CameraUpdate.make(target: points[0], zoomLevel: 17, mapView: map)) }
    else { map.moveCamera(CameraUpdate.make(area: AreaRect(points: points), levelLimit: 17)) }
  }
  private func point(_ marker: CandidateMapCommand.Marker) -> MapPoint { MapPoint(longitude: marker.longitude, latitude: marker.latitude) }
  private func emit(_ type: String, marker: String? = nil) {
    guard !disposed, let data = command?.event(type, marker: marker) else { return }
    onMapEvent(["data": data])
  }
  private func fail() { guard !disposed else { return }; emit("failed"); dispose() }
  private func dispose() {
    guard !disposed else { return }; disposed = true
    handlers.forEach { $0.dispose() }; handlers.removeAll()
    controller?.delegate = nil
    controller?.pauseEngine(); controller?.resetEngine()
    labelLayer = nil; map = nil; controller = nil; command = nil
  }
  private func markerImage(_ number: Int, selected: Bool) -> UIImage {
    UIGraphicsImageRenderer(size: CGSize(width: 44, height: 44)).image { _ in
      let circle = UIBezierPath(ovalIn: CGRect(x: 2, y: 2, width: 40, height: 40))
      (selected ? UIColor(red: 36/255, green: 110/255, blue: 98/255, alpha: 1) : .white).setFill(); circle.fill()
      UIColor.white.setStroke(); circle.lineWidth = 3; circle.stroke()
      let text = "\(number)" as NSString
      let style: [NSAttributedString.Key: Any] = [.font: UIFont.boldSystemFont(ofSize: 18), .foregroundColor: selected ? UIColor.white : UIColor.darkGray]
      let size = text.size(withAttributes: style)
      text.draw(at: CGPoint(x: (44-size.width)/2, y: (44-size.height)/2), withAttributes: style)
    }
  }
}
