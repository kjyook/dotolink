package expo.modules.pinpopkakaologin

import com.kakao.sdk.auth.model.OAuthToken
import com.kakao.sdk.common.model.ClientError
import com.kakao.sdk.common.model.ClientErrorCause
import org.junit.Assert.*
import org.junit.Test
import java.util.Date

class KakaoTalkLoginTest {
  @Test
  fun sdkPreferenceWritesNeverReadBack() {
    val preferences = EmptyKakaoSdkPreferences
    assertTrue(preferences.edit().putString("sdk-token", "synthetic").commit())
    preferences.edit().putStringSet("sdk-set", mutableSetOf("synthetic")).apply()
    assertNull(preferences.getString("sdk-token", null))
    assertFalse(preferences.contains("sdk-set"))
    assertTrue(preferences.getAll().isEmpty())
    val expires = Date(1)
    NonRetainingKakaoTokens.setToken(OAuthToken("access", expires, "refresh", expires, "id", emptyList()))
    assertNull(NonRetainingKakaoTokens.getToken())
    assertTrue(preferences.getAll().isEmpty())
    NonRetainingKakaoTokens.clear()
  }

  @Test
  fun cancellationRetainsPhysicalLeaseAndDiscardsLateCredential() {
    val lease = KakaoTalkLoginLease()
    val owner = Any()
    val replacement = Any()
    val results = mutableListOf<Map<String, String>>()
    val attempt = requireNotNull(lease.begin(owner, "first") { results.add(it) })
    lease.cancel(replacement, "first")
    lease.cancel(owner, "other")
    assertTrue(results.isEmpty())
    assertNull(lease.begin(replacement, "second") { fail("A second Talk operation launched") })
    lease.cancel(owner)
    lease.cancel(owner)
    assertEquals(listOf(mapOf("kind" to "cancelled")), results)
    assertTrue(lease.isBusy())
    lease.finish(attempt) { error("A cancelled credential was used") }
    assertFalse(lease.isBusy())

    val next = requireNotNull(lease.begin(replacement, "second") { results.add(it) })
    lease.finish(attempt) { error("An old callback was used") }
    lease.finish(next) { outcome("synthetic", null, false) }
    lease.finish(next) { error("A duplicate callback was used") }
    assertEquals(listOf(mapOf("kind" to "cancelled"), mapOf("kind" to "credential", "accessToken" to "synthetic")), results)
  }

  @Test
  fun onlyConfirmedPrelaunchErrorsCanFallBack() {
    val unsupported = ClientError(ClientErrorCause.NotSupported, "synthetic")
    val cancelled = ClientError(ClientErrorCause.Cancelled, "synthetic")
    assertEquals(mapOf("kind" to "launch-unavailable"), outcome(null, unsupported, true))
    assertEquals(mapOf("kind" to "failed"), outcome(null, unsupported, false))
    assertEquals(mapOf("kind" to "cancelled"), outcome(null, cancelled, false))
    assertEquals(mapOf("kind" to "failed"), outcome(null, IllegalStateException("synthetic"), true))
    assertEquals(mapOf("kind" to "failed"), outcome("invalid token", null, false))
  }
}
