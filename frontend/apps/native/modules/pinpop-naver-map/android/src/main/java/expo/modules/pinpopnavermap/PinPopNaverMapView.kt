package expo.modules.pinpopnavermap

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.naver.maps.geometry.LatLng
import com.naver.maps.geometry.LatLngBounds
import com.naver.maps.map.CameraUpdate
import com.naver.maps.map.MapView
import com.naver.maps.map.NaverMap
import com.naver.maps.map.NaverMapSdk
import com.naver.maps.map.overlay.Marker
import com.naver.maps.map.overlay.Overlay
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import java.util.Collections
import java.util.WeakHashMap

class PinPopNaverMapView(context: Context, private val expoContext: AppContext) : ExpoView(context, expoContext) {
  private val onMapEvent by EventDispatcher()
  private var view: MapView? = null
  private var map: NaverMap? = null
  private var lifecycle: MapLifecycle? = null
  private val markers = mutableListOf<Marker>()
  private var command: CandidateMapCommand? = null
  private var owner: Activity? = null
  private var disposed = false
  private var attached = false
  private var announced = false
  private var generation = 0
  private var registered = false
  private val application get() = context.applicationContext as Application
  companion object {
    val instances: MutableSet<PinPopNaverMapView> = Collections.newSetFromMap(WeakHashMap())
    fun appKey(context: Context): String? = try {
      context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        .metaData?.getString("com.naver.maps.map.NCP_KEY_ID")?.takeIf { Regex("^[A-Za-z0-9_-]{1,256}$").matches(it) }
    } catch (_: Exception) { null }
  }
  private fun forward(action: (MapLifecycle) -> Unit) { val current = lifecycle ?: return; try { action(current) } catch (_: Exception) { fail() } }
  private fun release(action: () -> Unit) { try { action() } catch (_: Exception) { /* Static fallback owns presentation. */ } }
  private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
    override fun onActivityCreated(activity: Activity, state: Bundle?) { if (activity === owner) forward { it.create() } }
    override fun onActivityStarted(activity: Activity) { if (activity === owner) forward { it.start() } }
    override fun onActivityResumed(activity: Activity) { if (activity === owner) forward { it.resume() } }
    override fun onActivityPaused(activity: Activity) { if (activity === owner) { forward { it.pause() }; background() } }
    override fun onActivityStopped(activity: Activity) { if (activity === owner) { forward { it.stop() }; background() } }
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) { if (activity === owner) forward { it.saveState() } }
    override fun onActivityDestroyed(activity: Activity) { if (activity === owner) background() }
  }
  private val memoryCallbacks = object : ComponentCallbacks2 {
    override fun onConfigurationChanged(config: Configuration) {}
    override fun onLowMemory() { forward { it.lowMemory() } }
    override fun onTrimMemory(level: Int) { if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) forward { it.lowMemory() } }
  }
  private val loaded = NaverMap.OnLoadListener { if (!disposed && !announced) { announced = true; emit("ready") } }
  override fun onAttachedToWindow() {
    super.onAttachedToWindow(); attached = true; instances.add(this); start()
  }
  override fun onDetachedFromWindow() { dispose(); super.onDetachedFromWindow() }
  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    view?.layout(0, 0, right-left, bottom-top); start(); if (changed) fit()
  }
  fun background() { fail() }
  fun render(raw: String) {
    val next = CandidateMapCommand.parse(raw) ?: return
    if (disposed || command?.accepts(next) == false) return
    command = next; start(); try { draw() } catch (_: Exception) { fail() }
  }
  private fun start() {
    if (disposed || !attached || width <= 0 || height <= 0 || command == null || view != null) return
    if (appKey(context) == null) { fail(); return }
    val activity = expoContext.currentActivity ?: return
    if ((activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != true) return
    try {
      owner = activity
      NaverMapSdk.getInstance(context).setOnAuthFailedListener { _ ->
        // Global listener is shared by weak active views; a stale view never clears a newer owner.
        android.os.Handler(android.os.Looper.getMainLooper()).post { instances.toList().forEach { it.fail() } }
      }
      application.registerActivityLifecycleCallbacks(activityCallbacks)
      application.registerComponentCallbacks(memoryCallbacks)
      registered = true
      val native = MapView(context)
      view = native
      lifecycle = MapLifecycle(object : MapLifecyclePort {
        override fun create() = native.onCreate(null)
        override fun start() = native.onStart()
        override fun resume() = native.onResume()
        override fun pause() = native.onPause()
        override fun stop() = native.onStop()
        override fun destroy() = native.onDestroy()
        // Forward the callback without exporting SDK state into a new owner's Activity restore state.
        override fun saveState() = native.onSaveInstanceState(Bundle())
        override fun lowMemory() = native.onLowMemory()
      })
      forward { it.create() }; forward { it.start() }; forward { it.resume() }
      addView(native, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
      native.layout(0, 0, width, height)
      native.getMapAsync { ready ->
        if (disposed || view !== native) return@getMapAsync
        map = ready
        ready.uiSettings.isLocationButtonEnabled = false
        ready.addOnLoadListener(loaded)
        ready.setOnSymbolClickListener { _ -> true }
        draw()
        if (ready.isLoaded) loaded.onLoad()
      }
    } catch (_: Exception) { fail() }
  }
  private fun draw() {
    val current = command ?: return
    val native = map ?: return
    if (disposed) return
    val drawGeneration = ++generation
    markers.forEach { it.onClickListener = null; it.map = null }; markers.clear()
    native.setOnMapClickListener(if (current.picking) NaverMap.OnMapClickListener { _, point ->
      if (!disposed && announced && generation == drawGeneration && command?.revision == current.revision) {
        current.locationEvent(point.longitude, point.latitude)?.let { onMapEvent(mapOf("data" to it)) }
      }
    } else null)
    current.markers.forEachIndexed { index, item ->
      val marker = Marker(point(item))
      marker.captionText = (index+1).toString()
      marker.zIndex = if (item.id == current.selected) 1 else 0
      marker.onClickListener = Overlay.OnClickListener {
        if (!disposed && announced && !current.picking && generation == drawGeneration && command?.revision == current.revision) emit("select", item.id)
        true
      }
      marker.map = native; markers.add(marker)
    }
    val selected = current.markers.firstOrNull { it.id == current.selected }
    if (selected != null) native.moveCamera(CameraUpdate.scrollTo(point(selected))) else fit()
  }
  fun fit() {
    val native = map ?: return
    val points = command?.markers?.map { point(it) } ?: return
    if (disposed || points.isEmpty()) return
    native.moveCamera(if (points.size == 1) CameraUpdate.scrollAndZoomTo(points[0], 17.0)
      else CameraUpdate.fitBounds(LatLngBounds.Builder().also { builder -> points.forEach { builder.include(it) } }.build(), (48*resources.displayMetrics.density).toInt()))
  }
  private fun point(marker: CandidateMapCommand.Marker) = LatLng(marker.latitude, marker.longitude)
  private fun emit(type: String, marker: String? = null) {
    if (!disposed) command?.event(type, marker)?.let { onMapEvent(mapOf("data" to it)) }
  }
  private fun fail() { if (!disposed) { emit("failed"); dispose() } }
  private fun dispose() {
    if (disposed) return
    disposed = true; generation++; instances.remove(this)
    release { map?.removeOnLoadListener(loaded) }; release { map?.setOnMapClickListener(null) }; release { map?.setOnSymbolClickListener(null) }
    markers.forEach { marker -> release { marker.onClickListener = null; marker.map = null } }; markers.clear()
    if (registered) {
      registered = false
      release { application.unregisterActivityLifecycleCallbacks(activityCallbacks) }; release { application.unregisterComponentCallbacks(memoryCallbacks) }
    }
    release { lifecycle?.destroy() }; release { removeAllViews() }
    lifecycle = null; view = null; map = null; command = null; owner = null
    if (instances.isEmpty()) release { NaverMapSdk.getInstance(context).setOnAuthFailedListener(null) }
  }
}
