import ExpoModulesCore

public class PinPopNaverMapModule: Module {
  public func definition() -> ModuleDefinition {
    Name("PinPopNaverMap")
    Constants(["configured": PinPopNaverMapView.appKey != nil])
    View(PinPopNaverMapView.self) {
      Events("onMapEvent")
      Prop("renderCommand") { (view: PinPopNaverMapView, command: String) in view.render(command) }
      Prop("fitRequest") { (view: PinPopNaverMapView, _: Int) in view.fit() }
    }
  }
}
