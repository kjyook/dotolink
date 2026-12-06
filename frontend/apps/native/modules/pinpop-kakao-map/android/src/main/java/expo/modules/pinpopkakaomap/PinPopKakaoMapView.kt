package expo.modules.pinpopkakaomap

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.util.Collections
import java.util.WeakHashMap
import com.kakao.vectormap.*
import com.kakao.vectormap.camera.CameraUpdateFactory
import com.kakao.vectormap.label.*
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView

class PinPopKakaoMapView(context: Context, private val expoContext: AppContext) : ExpoView(context, expoContext) {
  private val onMapEvent by EventDispatcher()
  private var mapView: MapView? = null
  private var map: KakaoMap? = null
  private var layer: LabelLayer? = null
  private var command: CandidateMapCommand? = null
  private var disposed = false
  private var announced = false
  private var attached = false
  private var drawGeneration = 0
  companion object {
    val instances: MutableSet<PinPopKakaoMapView> = Collections.newSetFromMap(WeakHashMap())
    fun appKey(context: Context): String? = try {
      context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        .metaData?.getString("PinPopKakaoMapNativeAppKey")?.takeIf { Regex("^[0-9a-fA-F]{32}$").matches(it) }
    } catch (_: Exception) { null }
  }
  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    attached = true
    instances.add(this)
    start()
  }
  override fun onDetachedFromWindow() {
    instances.remove(this)
    dispose()
    super.onDetachedFromWindow()
  }
  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    mapView?.layout(0, 0, right-left, bottom-top)
    start()
    if (changed) fit()
  }
  fun background() { fail() }
  fun render(raw: String) {
    val next = CandidateMapCommand.parse(raw) ?: return
    if (disposed || command?.accepts(next) == false) return
    command = next
    start()
    draw()
  }
  private fun start() {
    if (disposed || !attached || width <= 0 || height <= 0 || mapView != null || command == null) return
    val key = appKey(context) ?: return
    try {
      KakaoMapSdk.init(context.applicationContext, key)
      val view = MapView(context)
      mapView = view
      addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
      view.layout(0, 0, width, height)
      view.start(object : MapLifeCycleCallback() {
        override fun onMapDestroy() { if (!disposed) fail() }
        override fun onMapError(error: Exception) { fail() }
      }, object : KakaoMapReadyCallback() {
        override fun getPosition(): LatLng = command?.markers?.firstOrNull()?.let { point(it) } ?: LatLng.from(37.5, 127.0)
        override fun getZoomLevel() = if (command?.picking == true && command?.markers?.isEmpty() == true) 7 else 17
        override fun onMapReady(value: KakaoMap) {
          if (disposed) return
          map = value
          val padding = (48 * resources.displayMetrics.density).toInt()
          value.setPadding(padding, padding, padding, padding)
          value.setPoiClickable(false)
          layer = value.labelManager?.addLayer(LabelLayerOptions.from("candidates").setCompetitionType(CompetitionType.None).setClickable(true).setZOrder(1000))
          view.resume()
          draw()
          if (!announced) { announced = true; emit("ready") }
        }
      })
    } catch (_: Exception) { fail() }
  }
  private fun draw() {
    val current = command ?: return
    val currentMap = map ?: return
    val labels = layer ?: return
    if (disposed) return
    val generation = ++drawGeneration
    labels.removeAll()
    currentMap.setOnMapClickListener(if (current.picking) KakaoMap.OnMapClickListener { _, position, _, _ ->
      if (!disposed && generation == drawGeneration && command?.revision == current.revision) {
        current.locationEvent(position.longitude, position.latitude)?.let { onMapEvent(mapOf("data" to it)) }
      }
    } else null)
    current.markers.forEachIndexed { index, marker ->
      labels.addLabel(LabelOptions.from(marker.id, point(marker)).setStyles(LabelStyle.from(markerImage(index+1, marker.id == current.selected)).setApplyDpScale(false)).setClickable(!current.picking).setRank(if (marker.id == current.selected) 1L else 0L))
        ?.tag = Pair(generation, marker.id)
    }
    labels.showAllLabels()
    currentMap.setOnLabelClickListener { _, _, label ->
      val tag = label.tag
      if (!disposed && !current.picking && generation == drawGeneration && command?.revision == current.revision && tag is Pair<*, *> && tag.first == generation) {
        emit("select", tag.second as? String)
      }
      true
    }
    val selected = current.markers.firstOrNull { it.id == current.selected }
    if (selected != null) currentMap.moveCamera(CameraUpdateFactory.newCenterPosition(point(selected))) else fit()
  }
  fun fit() {
    val currentMap = map ?: return
    val points = command?.markers?.map { point(it) }?.toTypedArray() ?: return
    if (disposed || points.isEmpty()) return
    currentMap.moveCamera(if (points.size == 1) CameraUpdateFactory.newCenterPosition(points[0], 17) else CameraUpdateFactory.fitMapPoints(points))
  }
  private fun point(marker: CandidateMapCommand.Marker) = LatLng.from(marker.latitude, marker.longitude)
  private fun emit(type: String, marker: String? = null) {
    if (disposed) return
    command?.event(type, marker)?.let { onMapEvent(mapOf("data" to it)) }
  }
  private fun fail() { if (!disposed) { emit("failed"); dispose() } }
  private fun dispose() {
    if (disposed) return
    disposed = true
    drawGeneration++
    map?.setOnLabelClickListener(null)
    map?.setOnMapClickListener(null)
    mapView?.pause()
    mapView?.finish()
    removeAllViews()
    mapView = null; map = null; layer = null; command = null
  }
  private fun markerImage(number: Int, selected: Boolean): Bitmap {
    val density = resources.displayMetrics.density
    val size = (44 * density).toInt()
    val image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val center = size / 2f
    paint.color = if (selected) Color.rgb(36,110,98) else Color.WHITE
    canvas.drawCircle(center, center, 20*density, paint)
    paint.style = Paint.Style.STROKE; paint.strokeWidth = 3*density; paint.color = Color.WHITE
    canvas.drawCircle(center, center, 20*density, paint)
    paint.style = Paint.Style.FILL; paint.color = if (selected) Color.WHITE else Color.rgb(106,99,90)
    paint.textSize = 18*density; paint.textAlign = Paint.Align.CENTER; paint.isFakeBoldText = true
    canvas.drawText(number.toString(), center, center-(paint.ascent()+paint.descent())/2, paint)
    return image
  }
}
