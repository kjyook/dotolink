package expo.modules.pinpopkakaomap

import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class PinPopKakaoMapModule : Module() {
  private fun closeViews() {
    android.os.Handler(android.os.Looper.getMainLooper()).post {
      PinPopKakaoMapView.instances.toList().forEach { it.background() }
    }
  }
  override fun definition() = ModuleDefinition {
    Name("PinPopKakaoMap")
    Constants { mapOf("configured" to (appContext.reactContext?.let { PinPopKakaoMapView.appKey(it) } != null)) }
    OnActivityEntersBackground { closeViews() }
    OnActivityDestroys { closeViews() }
    OnDestroy { closeViews() }
    View(PinPopKakaoMapView::class) {
      Events("onMapEvent")
      Prop("renderCommand") { view: PinPopKakaoMapView, command: String -> view.render(command) }
      Prop("fitRequest") { view: PinPopKakaoMapView, _: Int -> view.fit() }
    }
  }
}
