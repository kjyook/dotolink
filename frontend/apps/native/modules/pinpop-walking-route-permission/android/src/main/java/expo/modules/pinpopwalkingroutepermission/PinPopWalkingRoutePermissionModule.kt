package expo.modules.pinpopwalkingroutepermission

import android.app.Activity
import android.app.Application
import android.os.Bundle
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

/** Process-only evidence for one app-owned Android location permission request. */
class PinPopWalkingRoutePermissionModule : Module() {
  private data class Request(
    val id: Int,
    val activity: Activity,
    var paused: Boolean = false,
    var resumed: Boolean = false,
    var stopped: Boolean = false,
    var destroyed: Boolean = false,
  )

  private val lock = Any()
  private var nextId = 0
  private var request: Request? = null
  private var application: Application? = null
  private fun ensureRegistered(): Boolean {
    if (application != null) return true
    val owner = (appContext.reactContext?.applicationContext as? Application)
      ?: appContext.currentActivity?.application
      ?: return false
    owner.registerActivityLifecycleCallbacks(activityCallbacks)
    application = owner
    return true
  }
  private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityStopped(activity: Activity) {
      synchronized(lock) { request?.takeIf { it.activity === activity }?.stopped = true }
    }
    override fun onActivityDestroyed(activity: Activity) {
      synchronized(lock) { request?.takeIf { it.activity === activity }?.destroyed = true }
    }
  }

  override fun definition() = ModuleDefinition {
    Name("PinPopWalkingRoutePermission")
    OnCreate {
      synchronized(lock) { ensureRegistered() }
    }
    OnDestroy {
      application?.unregisterActivityLifecycleCallbacks(activityCallbacks)
      application = null
      synchronized(lock) { request = null }
    }
    OnActivityEntersBackground {
      synchronized(lock) { request?.paused = true }
    }
    OnActivityEntersForeground {
      synchronized(lock) { request?.takeIf { it.paused }?.resumed = true }
    }
    OnActivityDestroys {
      synchronized(lock) { request?.destroyed = true }
    }
    Function("begin") {
      synchronized(lock) {
        val activity = appContext.currentActivity
        if (!ensureRegistered() || activity == null || request != null) {
          0
        } else {
          nextId += 1
          if (nextId <= 0) nextId = 1
          request = Request(nextId, activity)
          nextId
        }
      }
    }
    Function("snapshot") { id: Int ->
      synchronized(lock) {
        val owned = request?.takeIf { it.id == id }
        if (owned == null) 0 else
          1 or
            (if (owned.paused) 2 else 0) or
            (if (owned.resumed) 4 else 0) or
            (if (owned.stopped) 8 else 0) or
            (if (owned.destroyed) 16 else 0)
      }
    }
    Function("finish") { id: Int ->
      synchronized(lock) { if (request?.id == id) request = null }
    }
  }
}
