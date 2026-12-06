package expo.modules.pinpopnavermap

import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class PinPopNaverMapModule : Module() {
  private fun closeViews() {
    android.os.Handler(android.os.Looper.getMainLooper()).post {
      PinPopNaverMapView.instances.toList().forEach { it.background() }
    }
  }
  override fun definition() = ModuleDefinition {
    Name("PinPopNaverMap")
    Constants { mapOf("configured" to (appContext.reactContext?.let { PinPopNaverMapView.appKey(it) } != null)) }
    OnActivityEntersBackground { closeViews() }
    OnActivityDestroys { closeViews() }
    OnDestroy { closeViews() }
    View(PinPopNaverMapView::class) {
      Events("onMapEvent")
      Prop("renderCommand") { view: PinPopNaverMapView, command: String -> view.render(command) }
      Prop("fitRequest") { view: PinPopNaverMapView, _: Int -> view.fit() }
    }
  }
}
