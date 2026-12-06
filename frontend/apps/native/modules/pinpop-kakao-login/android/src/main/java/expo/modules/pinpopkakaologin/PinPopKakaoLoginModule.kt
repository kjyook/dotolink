package expo.modules.pinpopkakaologin

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.kakao.sdk.auth.TokenManageable
import com.kakao.sdk.auth.TokenManagerProvider
import com.kakao.sdk.auth.model.OAuthToken
import com.kakao.sdk.common.KakaoSdk
import com.kakao.sdk.common.model.ClientError
import com.kakao.sdk.common.model.ClientErrorCause
import com.kakao.sdk.user.UserApiClient
import expo.modules.kotlin.Promise
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import java.util.concurrent.atomic.AtomicBoolean

internal object NonRetainingKakaoTokens : TokenManageable {
  override fun getToken(): OAuthToken? = null
  override fun setToken(token: OAuthToken) {}
  override fun clear() {}
}

private object KakaoTalkLogin {
  private const val PACKAGE_NAME = "com.sm17.dotolink"
  private const val KEY_NAME = "PinPopKakaoLoginNativeAppKey"
  private val keyPattern = Regex("[0-9a-f]{32}")
  private val idPattern = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
  private val lease = KakaoTalkLoginLease()
  private var initialized = false

  private fun configured(context: Context): Boolean {
    if (context.packageName != PACKAGE_NAME ||
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return false
    if (initialized) return true
    if (KakaoSdk.isInitialized) return false
    @Suppress("DEPRECATION")
    val key = context.packageManager.getApplicationInfo(PACKAGE_NAME, PackageManager.GET_META_DATA)
      .metaData?.getString(KEY_NAME) ?: return false
    if (!keyPattern.matches(key)) return false

    // Prepare the isolated application context before the first TokenManagerProvider access.
    val isolated = KakaoSdkContext(context.applicationContext, key)
    KakaoSdk.init(isolated, key, loggingEnabled = false)
    val sdk = KakaoSdk.applicationContextInfo
    if (sdk.applicationContext !== isolated || sdk.sharedPreferences !== EmptyKakaoSdkPreferences ||
        KakaoSdk.loggingEnabled) return false
    TokenManagerProvider.instance.manager = NonRetainingKakaoTokens
    initialized = true
    return true
  }

  fun availability(activity: Activity?): String {
    if (lease.isBusy()) return "busy"
    if (activity == null || activity.isFinishing || activity.isDestroyed) return "unavailable"
    return try {
      if (configured(activity) && UserApiClient.instance.isKakaoTalkLoginAvailable(activity)) {
        "available"
      } else {
        "unavailable"
      }
    } catch (_: Exception) {
      "unavailable"
    }
  }

  fun authenticate(owner: Any, id: String, activity: Activity?, resolve: (Map<String, String>) -> Unit) {
    if (!idPattern.matches(id)) {
      resolve(mapOf("kind" to "failed"))
      return
    }
    val status = availability(activity)
    if (activity == null || status != "available") {
      resolve(mapOf("kind" to if (status == "busy") "busy" else "launch-unavailable"))
      return
    }
    val request = lease.begin(owner, id, resolve)
    if (request == null) {
      resolve(mapOf("kind" to "busy"))
      return
    }
    val launching = AtomicBoolean(true)
    try {
      UserApiClient.instance.loginWithKakaoTalk(activity) { token, error ->
        lease.finish(request) { outcome(token?.accessToken, error, launching.get()) }
      }
    } catch (error: Exception) {
      lease.finish(request) { outcome(null, error, duringLaunch = true) }
    } finally {
      launching.set(false)
    }
  }

  fun cancel(owner: Any, id: String? = null) = lease.cancel(owner, id)
}

internal fun outcome(accessToken: String?, error: Throwable?, duringLaunch: Boolean): Map<String, String> {
  if (error != null) {
    val reason = (error as? ClientError)?.reason
    val kind = when {
      reason == ClientErrorCause.Cancelled -> "cancelled"
      duringLaunch && (error is ActivityNotFoundException || reason == ClientErrorCause.NotSupported) -> "launch-unavailable"
      else -> "failed"
    }
    return mapOf("kind" to kind)
  }
  if (accessToken == null || accessToken.length !in 1..2048 || accessToken.any { it !in '!'..'~' }) {
    return mapOf("kind" to "failed")
  }
  return mapOf("kind" to "credential", "accessToken" to accessToken)
}

class PinPopKakaoLoginModule : Module() {
  private val owner = Any()

  override fun definition() = ModuleDefinition {
    Name("PinPopKakaoLogin")

    AsyncFunction("availability") {
      KakaoTalkLogin.availability(appContext.currentActivity)
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("authenticate") { id: String, promise: Promise ->
      KakaoTalkLogin.authenticate(owner, id, appContext.currentActivity) { promise.resolve(it) }
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("cancel") { id: String ->
      KakaoTalkLogin.cancel(owner, id)
    }.runOnQueue(Queues.MAIN)

    OnDestroy { KakaoTalkLogin.cancel(owner) }
  }
}
