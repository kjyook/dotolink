import ExpoModulesCore

public class PinPopKakaoMapModule: Module {
  public func definition() -> ModuleDefinition {
    Name("PinPopKakaoMap")
    Constants(["configured": PinPopKakaoMapView.appKey != nil])
    View(PinPopKakaoMapView.self) {
      Events("onMapEvent")
      Prop("renderCommand") { (view: PinPopKakaoMapView, command: String) in view.render(command) }
      Prop("fitRequest") { (view: PinPopKakaoMapView, _: Int) in view.fit() }
    }
  }
}
