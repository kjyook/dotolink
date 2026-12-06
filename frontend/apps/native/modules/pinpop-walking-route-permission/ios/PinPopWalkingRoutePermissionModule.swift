import CoreLocation
import ExpoModulesCore

public class PinPopWalkingRoutePermissionModule: Module {
  public func definition() -> ModuleDefinition {
    Name("PinPopWalkingRoutePermission")
    Function("readForegroundAuthorization") {
      PinPopForegroundAuthorization.value(for: CLLocationManager.authorizationStatus())
    }
    AsyncFunction("readForegroundLocationStatus") { () -> String in
      if !CLLocationManager.locationServicesEnabled() {
        return "services-disabled"
      }
      return PinPopForegroundAuthorization.value(for: CLLocationManager.authorizationStatus())
    }
  }
}
