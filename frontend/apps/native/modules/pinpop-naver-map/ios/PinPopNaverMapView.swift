import ExpoModulesCore
import NMapsMap
import NMapsGeometry
import UIKit

private final class MapAuthCoordinator: NSObject, NMFAuthManagerDelegate {
  static let shared = MapAuthCoordinator()
  private let views = NSHashTable<PinPopNaverMapView>.weakObjects()
  func add(_ view: PinPopNaverMapView) { views.add(view); NMFAuthManager.shared().delegate = self }
  func remove(_ view: PinPopNaverMapView) {
    views.remove(view)
    if views.allObjects.isEmpty, NMFAuthManager.shared().delegate === self { NMFAuthManager.shared().delegate = nil }
  }
  func authorized(_ state: NMFAuthState, error: Error?) {
    guard state == .unauthorized || error != nil else { return }
    DispatchQueue.main.async { [weak self] in self?.views.allObjects.forEach { $0.fail() } }
  }
}
final class PinPopNaverMapView: ExpoView, NMFMapViewLoadDelegate, NMFMapViewTouchDelegate {
  let onMapEvent = EventDispatcher()
  static var appKey: String? {
    guard let key = Bundle.main.object(forInfoDictionaryKey: "NMFNcpKeyId") as? String,
      key.range(of: "^[A-Za-z0-9_-]{1,256}$", options: .regularExpression) != nil else { return nil }
    return key
  }
  private var map: NMFMapView?
  private var markers: [NMFMarker] = []
  private var command: CandidateMapCommand?
  private var disposed = false
  private var attached = false
  private var announced = false
  private var generation = 0
  private var observer: NSObjectProtocol?
  required init(appContext: AppContext? = nil) {
    super.init(appContext: appContext)
    clipsToBounds = true
    observer = NotificationCenter.default.addObserver(forName: UIApplication.willResignActiveNotification, object: nil, queue: .main) { [weak self] _ in self?.fail() }
  }
  deinit { if let observer = observer { NotificationCenter.default.removeObserver(observer) } }
  override func didMoveToWindow() {
    super.didMoveToWindow()
    if window == nil { if attached { dispose() } } else { attached = true; start() }
  }
  override func layoutSubviews() { super.layoutSubviews(); map?.frame = bounds; start() }
  func render(_ raw: String) {
    guard !disposed, let next = CandidateMapCommand.parse(raw), command?.accepts(next) != false else { return }
    command = next; start(); draw()
  }
  private func start() {
    guard !disposed, map == nil, window != nil, bounds.width > 0, bounds.height > 0,
      command != nil, UIApplication.shared.applicationState == .active, let key = Self.appKey else { return }
    MapAuthCoordinator.shared.add(self)
    NMFAuthManager.shared().ncpKeyId = key
    let native = NMFMapView(frame: bounds)
    map = native; addSubview(native)
    native.touchDelegate = self
    native.addLoadDelegate(delegate: self)
    draw()
    if native.loaded { mapViewDidFinishLoadingMap(native) }
  }
  func mapViewDidFinishLoadingMap(_ mapView: NMFMapView) {
    guard !disposed, !announced, mapView === map, UIApplication.shared.applicationState == .active else { return }
    announced = true; emit("ready")
  }
  func mapView(_ mapView: NMFMapView, didTap symbol: NMFSymbol) -> Bool { true }
  func mapView(_ mapView: NMFMapView, didTapMap latlng: NMGLatLng, point: CGPoint) {
    guard !disposed, announced, command?.picking == true,
      let event = command?.locationEvent(longitude: latlng.lng, latitude: latlng.lat) else { return }
    onMapEvent(["data": event])
  }
  private func draw() {
    guard !disposed, let native = map, let current = command else { return }
    generation += 1
    let drawGeneration = generation
    markers.forEach { $0.touchHandler = nil; $0.mapView = nil }; markers.removeAll()
    for (index, item) in current.markers.enumerated() {
      let marker = NMFMarker(position: point(item))
      marker.captionText = "\(index + 1)"
      marker.zIndex = item.id == current.selected ? 1 : 0
      marker.touchHandler = { [weak self] _ in
        guard let self = self, !self.disposed, self.announced, !current.picking,
          self.generation == drawGeneration, self.command?.revision == current.revision else { return true }
        self.emit("select", marker: item.id); return true
      }
      marker.mapView = native; markers.append(marker)
    }
    if let selected = current.markers.first(where: { $0.id == current.selected }) {
      native.moveCamera(NMFCameraUpdate(scrollTo: point(selected)))
    } else { fit() }
  }
  func fit() {
    guard !disposed, let native = map, let rows = command?.markers, !rows.isEmpty else { return }
    if rows.count == 1 { native.moveCamera(NMFCameraUpdate(scrollTo: point(rows[0]), zoomTo: 17)); return }
    let bounds = NMGLatLngBounds(southWest: NMGLatLng(lat: rows.map(\.latitude).min()!, lng: rows.map(\.longitude).min()!),
      northEast: NMGLatLng(lat: rows.map(\.latitude).max()!, lng: rows.map(\.longitude).max()!))
    native.moveCamera(NMFCameraUpdate(fit: bounds, padding: 48))
  }
  private func point(_ marker: CandidateMapCommand.Marker) -> NMGLatLng { NMGLatLng(lat: marker.latitude, lng: marker.longitude) }
  private func emit(_ type: String, marker: String? = nil) {
    guard !disposed, let data = command?.event(type, marker: marker) else { return }; onMapEvent(["data": data])
  }
  fileprivate func fail() { guard !disposed else { return }; emit("failed"); dispose() }
  private func dispose() {
    guard !disposed else { return }; disposed = true; generation += 1
    markers.forEach { $0.touchHandler = nil; $0.mapView = nil }; markers.removeAll()
    map?.touchDelegate = nil; map?.removeLoadDelegate(delegate: self); map?.removeFromSuperview()
    map = nil; command = nil; MapAuthCoordinator.shared.remove(self)
  }
}
