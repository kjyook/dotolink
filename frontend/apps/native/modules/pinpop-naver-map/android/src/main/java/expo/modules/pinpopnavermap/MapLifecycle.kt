package expo.modules.pinpopnavermap

/** Actual SDK adapter implements this port; deterministic JVM tests drive the same owner. */
internal interface MapLifecyclePort {
  fun create()
  fun start()
  fun resume()
  fun pause()
  fun stop()
  fun destroy()
  fun saveState()
  fun lowMemory()
}
internal class MapLifecycle(private val port: MapLifecyclePort) {
  private var created = false
  private var started = false
  private var resumed = false
  var disposed = false
    private set
  fun create() { if (!disposed && !created) { created = true; port.create() } }
  fun start() { if (!disposed && created && !started) { started = true; port.start() } }
  fun resume() { if (!disposed && started && !resumed) { resumed = true; port.resume() } }
  fun pause() { if (!disposed && resumed) { resumed = false; port.pause() } }
  fun stop() { if (!disposed && started) { pause(); started = false; port.stop() } }
  fun saveState() { if (!disposed && created) port.saveState() }
  fun lowMemory() { if (!disposed && created) port.lowMemory() }
  fun destroy() {
    if (disposed) return
    val hadResume = resumed; val hadStart = started; val hadCreate = created
    disposed = true; resumed = false; started = false; created = false
    try { if (hadResume) port.pause() }
    finally { try { if (hadStart) port.stop() } finally { if (hadCreate) port.destroy() } }
  }
}
