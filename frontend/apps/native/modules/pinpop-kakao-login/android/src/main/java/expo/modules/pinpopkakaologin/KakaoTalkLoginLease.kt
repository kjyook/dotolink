package expo.modules.pinpopkakaologin

internal class KakaoTalkLoginLease {
  internal class Request(
    val owner: Any,
    val id: String,
    var resolve: ((Map<String, String>) -> Unit)?,
  )

  private var active: Request? = null

  @Synchronized
  fun isBusy(): Boolean = active != null

  @Synchronized
  fun begin(owner: Any, id: String, resolve: (Map<String, String>) -> Unit): Request? {
    if (active != null) return null
    return Request(owner, id, resolve).also { active = it }
  }

  @Synchronized
  fun finish(request: Request, result: () -> Map<String, String>) {
    if (active !== request) return
    active = null
    val resolve = request.resolve
    request.resolve = null
    resolve?.invoke(result())
  }

  @Synchronized
  fun cancel(owner: Any, id: String? = null) {
    val request = active ?: return
    if (request.owner !== owner || (id != null && request.id != id)) return
    val resolve = request.resolve
    request.resolve = null
    // Talk may still return even when JS is gone. Only its terminal callback releases the lease.
    resolve?.invoke(mapOf("kind" to "cancelled"))
  }
}
