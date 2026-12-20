package org.beyondmaps

/** Preferences kept in memory. */
class Memory : android.content.SharedPreferences, android.content.SharedPreferences.Editor {
    private val map = HashMap<String, Any?>()
    override fun getAll() = map
    override fun getInt(key: String, default: Int) = map[key] as? Int ?: default
    override fun getString(key: String, default: String?) = map[key] as? String ?: default
    override fun getStringSet(key: String, default: MutableSet<String>?) = default
    override fun getLong(key: String, default: Long) = default
    override fun getFloat(key: String, default: Float) = default
    override fun getBoolean(key: String, default: Boolean) = default
    override fun contains(key: String) = key in map
    override fun edit() = this
    override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun putInt(key: String, v: Int) = apply { map[key] = v }
    override fun putString(key: String, v: String?) = apply { map[key] = v }
    override fun putStringSet(key: String, v: MutableSet<String>?) = this
    override fun putLong(key: String, v: Long) = this
    override fun putFloat(key: String, v: Float) = this
    override fun putBoolean(key: String, v: Boolean) = this
    override fun remove(key: String) = apply { map.remove(key) }
    override fun clear() = apply { map.clear() }
    override fun commit() = true
    override fun apply() = Unit
}
