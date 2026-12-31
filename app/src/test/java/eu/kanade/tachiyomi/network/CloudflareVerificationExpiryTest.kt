package eu.kanade.tachiyomi.network

import android.content.SharedPreferences
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloudflareVerificationExpiryTest {

    private class InMemoryPrefs : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = null
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor {
            val e = object : SharedPreferences.Editor {
                val pending = LinkedHashMap<String, Any?>()
                val removals = mutableSetOf<String>()
                override fun putString(key: String?, value: String?): SharedPreferences.Editor { if (key != null) pending[key] = value; return this }
                override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
                override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
                override fun putLong(key: String?, value: Long): SharedPreferences.Editor { if (key != null) pending[key] = value; return this }
                override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
                override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
                override fun remove(key: String?): SharedPreferences.Editor { if (key != null) removals.add(key); return this }
                override fun clear(): SharedPreferences.Editor { data.clear(); return this }
                override fun commit(): Boolean {
                    removals.forEach { data.remove(it) }
                    pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
                    return true
                }
                override fun apply() { commit() }
            }
            return e
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test
    fun savedClearanceIsReused() {
        val prefs = InMemoryPrefs()
        CloudflareVerification.init(prefs)
        CloudflareVerification.clear("example.com")
        CloudflareVerification.recordSolved("example.com", "UA")
        // In-memory cleared, persisted value still reused.
        CloudflareVerification.clearMemory()
        org.junit.jupiter.api.Assertions.assertEquals("UA", CloudflareVerification.userAgentFor("example.com"))
    }

    @Test
    fun expiredClearanceReportsExpired() {
        val prefs = InMemoryPrefs()
        CloudflareVerification.init(prefs)
        CloudflareVerification.clear("example.com")
        val now = 1_000_000L
        CloudflareVerification.recordSolved("example.com", "UA", now)
        assertFalse(CloudflareVerification.isClearanceExpired("example.com", now + 1_000L))
        assertTrue(CloudflareVerification.isClearanceExpired("example.com", now + CloudflareVerification.CLEARANCE_TTL_MS + 1))
    }
}