package com.beesonic.client.data

import android.content.Context
import android.os.Build
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("beesonic", Context.MODE_PRIVATE)

    var server: String
        get() = sp.getString("server", "") ?: ""
        set(v) = sp.edit().putString("server", v.trim().trimEnd('/')).apply()
    var user: String
        get() = sp.getString("user", "") ?: ""
        set(v) = sp.edit().putString("user", v).apply()
    var password: String
        get() = sp.getString("pass", "") ?: ""
        set(v) = sp.edit().putString("pass", v).apply()
    private val _localAddresses = MutableStateFlow(sp.getString("localAddress", "") ?: "")
    val localAddresses = _localAddresses.asStateFlow()
    var localAddress: String
        get() = _localAddresses.value
        set(value) {
            sp.edit().putString("localAddress", value).apply()
            _localAddresses.value = value
        }

    /** Folder chosen in Settings (a Storage Access Framework tree URI) where offline songs are saved. */
    var cacheTree: String
        get() = sp.getString("cacheTree", "") ?: ""
        set(v) = sp.edit().putString("cacheTree", v).apply()
    /** Offline cache: budget in songs (0 = derived from free space), keep what is played, and only download on Wi-Fi. */
    /** Highest song id such that every song up to it is already saved on the phone ("All songs" sync resumes after it). */
    var syncMark: Long
        get() = sp.getLong("offSyncMark", 0L)
        set(v) = sp.edit().putLong("offSyncMark", v).apply()
    private val _offlineBudgets = MutableStateFlow(offlineBudget)
    val offlineBudgets = _offlineBudgets.asStateFlow()
    var offlineBudget: Int
        get() = sp.getInt("offBudget", 0)
        set(v) {
            sp.edit().putInt("offBudget", v).apply()
            _offlineBudgets.value = v
        }
    /** Offline mode was chosen: it stays chosen when the app starts again. */
    var offlineMode: Boolean
        get() = sp.getBoolean("offMode", false)
        set(v) = sp.edit().putBoolean("offMode", v).apply()
    /** The last queue seen, "current:id,id,…": what offline mode starts from when there is no server. */
    var lastQueue: String
        get() = sp.getString("lastQueue", "") ?: ""
        set(v) = sp.edit().putString("lastQueue", v).apply()
    var offlineAuto: Boolean
        get() = sp.getBoolean("offAuto", true)
        set(v) = sp.edit().putBoolean("offAuto", v).apply()
    var offlineWifiOnly: Boolean
        get() = sp.getBoolean("offWifi", true)
        set(v) = sp.edit().putBoolean("offWifi", v).apply()

    /** Salt for cover URLs, fixed per install: the URL of a cover stays the same across app starts, so the image
     *  cache (keyed by URL) keeps working. */
    val coverSalt: String = sp.getString("coverSalt", null) ?: UUID.randomUUID().toString().replace("-", "").take(12).also { sp.edit().putString("coverSalt", it).apply() }

    val deviceId: String = sp.getString("dev", null) ?: UUID.randomUUID().toString().replace("-", "").take(10).also { sp.edit().putString("dev", it).apply() }
    val defaultDeviceName: String get() = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android phone"
    var deviceName: String
        get() = sp.getString("deviceName", null)?.takeIf { it.isNotBlank() } ?: defaultDeviceName
        set(value) = sp.edit().putString("deviceName", value.trim().take(64)).apply()

    /** The account's own first and last name (kept from the server; shown in the greeting). */
    var firstName: String
        get() = sp.getString("firstName", "") ?: ""
        set(v) = sp.edit().putString("firstName", v).apply()
    var lastName: String
        get() = sp.getString("lastName", "") ?: ""
        set(v) = sp.edit().putString("lastName", v).apply()

    /** Other devices may list this phone and play on it. Off: a phone is only its own remote. */
    var allowAsTarget: Boolean
        get() = sp.getBoolean("allowTarget", false)
        set(v) = sp.edit().putBoolean("allowTarget", v).apply()

    /** The account's last 15 searches, newest first, shown when the search box is empty: the server keeps them
     *  (see ConnectClient.searches); the last list it sent stays here for offline use. */
    private val _recentSearches = MutableStateFlow(runCatching {
        val j = org.json.JSONArray(sp.getString("recentSearches", "[]") ?: "[]")
        List(j.length()) { j.optString(it) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList()))
    val recentSearches = _recentSearches.asStateFlow()
    fun saveRecent(l: List<String>) {
        _recentSearches.value = l
        sp.edit().putString("recentSearches", org.json.JSONArray(l).toString()).apply()
    }
    fun addRecentSearch(q: String) {
        val s = q.trim().replace(Regex("\\s+"), " ")
        if (s.length < 2 || _recentSearches.value.firstOrNull() == s) return
        saveRecent((listOf(s) + _recentSearches.value.filterNot { it.equals(s, ignoreCase = true) }).take(15))
    }
    fun removeRecentSearch(q: String) = saveRecent(_recentSearches.value - q)
    fun clearRecentSearches() = saveRecent(emptyList())

    val loggedIn get() = server.isNotEmpty() && user.isNotEmpty() && password.isNotEmpty()

    fun signOut() { sp.edit().remove("pass").apply() }
}
