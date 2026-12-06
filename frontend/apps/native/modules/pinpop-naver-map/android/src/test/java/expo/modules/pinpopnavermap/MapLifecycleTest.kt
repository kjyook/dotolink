package expo.modules.pinpopnavermap
import org.junit.Assert.*
import org.junit.Test
class MapLifecycleTest {
  @Test fun productionDriverForwardsHostLifecycleOnceAndNeverRevivesDisposedView() {
    val calls = mutableListOf<String>()
    val port = object : MapLifecyclePort {
      override fun create() { calls.add("create") }
      override fun start() { calls.add("start") }
      override fun resume() { calls.add("resume") }
      override fun pause() { calls.add("pause") }
      override fun stop() { calls.add("stop") }
      override fun destroy() { calls.add("destroy") }
      override fun saveState() { calls.add("save") }
      override fun lowMemory() { calls.add("lowMemory") }
    }
    val driver = MapLifecycle(port)
    driver.start(); driver.resume(); driver.saveState(); driver.lowMemory()
    assertTrue(calls.isEmpty())
    driver.create(); driver.create(); driver.start(); driver.start(); driver.resume(); driver.resume()
    driver.saveState(); driver.lowMemory(); driver.pause(); driver.pause(); driver.stop(); driver.destroy(); driver.destroy()
    assertEquals(listOf("create","start","resume","save","lowMemory","pause","stop","destroy"), calls)
    driver.create(); driver.start(); driver.resume(); driver.saveState(); driver.lowMemory(); driver.pause(); driver.stop(); driver.destroy()
    assertTrue(driver.disposed)
    assertEquals(8, calls.size)
  }
  @Test fun backgroundDisposalOrdersPauseStopDestroyBeforeAnyLateForegroundCallback() {
    val calls = mutableListOf<String>()
    val port = object : MapLifecyclePort {
      override fun create() { calls.add("create") }; override fun start() { calls.add("start") }
      override fun resume() { calls.add("resume") }; override fun pause() { calls.add("pause") }
      override fun stop() { calls.add("stop") }; override fun destroy() { calls.add("destroy") }
      override fun saveState() { calls.add("save") }; override fun lowMemory() { calls.add("lowMemory") }
    }
    val driver = MapLifecycle(port)
    driver.create(); driver.start(); driver.resume(); driver.destroy(); driver.resume(); driver.start()
    assertEquals(listOf("create","start","resume","pause","stop","destroy"), calls)
  }
  @Test fun failedSdkPauseStillReleasesStopAndDestroyAndCannotResume() {
    val calls = mutableListOf<String>()
    val port = object : MapLifecyclePort {
      override fun create() {}; override fun start() {}; override fun resume() { calls.add("resume") }
      override fun pause() { calls.add("pause"); throw IllegalStateException("fixture") }
      override fun stop() { calls.add("stop") }; override fun destroy() { calls.add("destroy") }
      override fun saveState() {}; override fun lowMemory() {}
    }
    val driver = MapLifecycle(port); driver.create(); driver.start(); driver.resume()
    try { driver.destroy(); fail("Expected fixture failure") } catch (_: IllegalStateException) { }
    assertTrue(driver.disposed); driver.resume(); driver.destroy()
    assertEquals(listOf("resume", "pause", "stop", "destroy"), calls)
  }
}
