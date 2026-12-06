package expo.modules.pinpopkakaologin

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences

internal class KakaoSdkContext(base: Context, private val appKey: String) : ContextWrapper(base) {
  override fun getApplicationContext(): Context = this

  override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
    check(name == appKey && mode == MODE_PRIVATE) { "Unexpected Kakao SDK preference scope" }
    return EmptyKakaoSdkPreferences
  }
}

// SDK 2.26.0 constructs a default token manager before it can be replaced. Its
// initial preference reads see an empty store and its migration writes are discarded.
internal object EmptyKakaoSdkPreferences : SharedPreferences {
  override fun getAll(): Map<String, *> = emptyMap<String, Any>()
  override fun getString(key: String?, defValue: String?): String? = defValue
  override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
  override fun getInt(key: String?, defValue: Int): Int = defValue
  override fun getLong(key: String?, defValue: Long): Long = defValue
  override fun getFloat(key: String?, defValue: Float): Float = defValue
  override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
  override fun contains(key: String?): Boolean = false
  override fun edit(): SharedPreferences.Editor = EmptyEditor
  override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
  override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

  private object EmptyEditor : SharedPreferences.Editor {
    override fun putString(key: String?, value: String?): SharedPreferences.Editor = this
    override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
    override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
    override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
    override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
    override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
    override fun remove(key: String?): SharedPreferences.Editor = this
    override fun clear(): SharedPreferences.Editor = this
    override fun commit(): Boolean = true
    override fun apply() {}
  }
}
