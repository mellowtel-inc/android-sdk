package com.mellowtel.sdk.storage

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.util.Logger

/**
 * Thin synchronous wrapper around SharedPreferences.
 *
 * Writes use commit() rather than apply(): the service can be killed at any moment and losing a
 * rate-limit counter would let the node exceed its daily quota.
 */
class StorageHelper(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(Constants.PREF_FILE, Context.MODE_PRIVATE)

    fun getString(key: String, default: String = ""): String =
        try { prefs.getString(key, default) ?: default } catch (_: Exception) { default }

    fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    fun getBoolean(key: String, default: Boolean = false): Boolean =
        try { prefs.getBoolean(key, default) } catch (_: Exception) { default }

    fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).commit()
    }

    fun getLong(key: String, default: Long = 0L): Long =
        try { prefs.getLong(key, default) } catch (_: Exception) { default }

    fun putLong(key: String, value: Long) {
        prefs.edit().putLong(key, value).commit()
    }

    fun getInt(key: String, default: Int = 0): Int =
        try { prefs.getInt(key, default) } catch (_: Exception) { default }

    fun putInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).commit()
    }

    fun contains(key: String): Boolean = prefs.contains(key)

    fun remove(key: String) {
        prefs.edit().remove(key).commit()
    }

    /** Reads a date -> count map stored as a JSON object string. */
    fun getStringMap(key: String): Map<String, Int> {
        val raw = getString(key, "")
        if (raw.isEmpty()) return emptyMap()
        return try {
            val type = object : TypeToken<Map<String, Int>>() {}.type
            gson.fromJson<Map<String, Int>>(raw, type) ?: emptyMap()
        } catch (e: Exception) {
            Logger.warn("Corrupt map at $key, resetting: ${e.message}")
            emptyMap()
        }
    }

    fun putStringMap(key: String, map: Map<String, Int>) {
        putString(key, gson.toJson(map))
    }

    private companion object {
        val gson = Gson()
    }
}
