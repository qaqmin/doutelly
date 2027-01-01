package com.doutelly.tv.account

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class AccountProfile(
    val id: String,
    val label: String,
    val nickname: String,
    val uid: String,
    val secUid: String,
    val cookie: String,
    val lastUsedMs: Long
)

object AccountProfileCodec {
    private val gson = Gson()
    private val listType = object : TypeToken<List<AccountProfile>>() {}.type

    fun encode(profiles: List<AccountProfile>): String = gson.toJson(profiles)

    fun decode(raw: String?): List<AccountProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            gson.fromJson<List<AccountProfile>>(raw, listType)
                ?.filter { it.id.isNotBlank() && it.cookie.isNotBlank() }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun upsert(
        existing: List<AccountProfile>,
        uid: String,
        secUid: String,
        nickname: String,
        cookie: String,
        nowMs: Long,
        customLabel: String = ""
    ): Pair<List<AccountProfile>, AccountProfile> {
        val cleanedCookie = cookie.trim()
        val keyId = uid.ifBlank { secUid }.ifBlank { "acct_${cleanedCookie.hashCode().toUInt()}" }
        val prev = existing.firstOrNull {
            it.id == keyId || (uid.isNotBlank() && it.uid == uid) || (secUid.isNotBlank() && it.secUid == secUid)
        }
        val displayNick = nickname.ifBlank { prev?.nickname.orEmpty() }.ifBlank { "抖音成员" }
        val displayLabel = customLabel.ifBlank { prev?.label.orEmpty() }.ifBlank { displayNick }
        val updated = AccountProfile(
            id = prev?.id ?: keyId,
            label = displayLabel,
            nickname = displayNick,
            uid = uid.ifBlank { prev?.uid.orEmpty() },
            secUid = secUid.ifBlank { prev?.secUid.orEmpty() },
            cookie = cleanedCookie,
            lastUsedMs = nowMs
        )
        val merged = (existing.filterNot { it.id == updated.id } + updated)
            .sortedByDescending { it.lastUsedMs }
        return merged to updated
    }

    fun rename(existing: List<AccountProfile>, id: String, newLabel: String): List<AccountProfile> {
        val clean = newLabel.trim()
        if (clean.isBlank()) return existing
        return existing.map { if (it.id == id) it.copy(label = clean) else it }
    }

    fun remove(existing: List<AccountProfile>, id: String): List<AccountProfile> =
        existing.filterNot { it.id == id }
}

class AccountProfileStore(context: Context) {
    companion object {
        private const val PREFS_NAME = "doutelly_profiles"
        private const val KEY_PROFILES_JSON = "profiles_json"
        private const val KEY_ACTIVE_ID = "active_profile_id"
        const val GUEST_ID = "__guest__"
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun listProfiles(): List<AccountProfile> =
        AccountProfileCodec.decode(prefs.getString(KEY_PROFILES_JSON, null))

    fun getActiveProfileId(): String =
        prefs.getString(KEY_ACTIVE_ID, GUEST_ID).orEmpty().ifBlank { GUEST_ID }

    fun getActiveProfile(): AccountProfile? {
        val activeId = getActiveProfileId()
        if (activeId == GUEST_ID) return null
        return listProfiles().firstOrNull { it.id == activeId }
    }

    fun setActiveProfileId(id: String) {
        prefs.edit().putString(KEY_ACTIVE_ID, id.ifBlank { GUEST_ID }).apply()
    }

    fun upsertAndActivate(
        uid: String,
        secUid: String,
        nickname: String,
        cookie: String,
        customLabel: String = ""
    ): AccountProfile {
        val (merged, profile) = AccountProfileCodec.upsert(
            existing = listProfiles(),
            uid = uid,
            secUid = secUid,
            nickname = nickname,
            cookie = cookie,
            nowMs = System.currentTimeMillis(),
            customLabel = customLabel
        )
        prefs.edit()
            .putString(KEY_PROFILES_JSON, AccountProfileCodec.encode(merged))
            .putString(KEY_ACTIVE_ID, profile.id)
            .apply()
        return profile
    }

    fun renameProfile(id: String, newLabel: String) {
        val updated = AccountProfileCodec.rename(listProfiles(), id, newLabel)
        prefs.edit().putString(KEY_PROFILES_JSON, AccountProfileCodec.encode(updated)).apply()
    }

    fun removeProfile(id: String) {
        val updated = AccountProfileCodec.remove(listProfiles(), id)
        val editor = prefs.edit().putString(KEY_PROFILES_JSON, AccountProfileCodec.encode(updated))
        if (getActiveProfileId() == id) {
            editor.putString(KEY_ACTIVE_ID, GUEST_ID)
        }
        editor.apply()
    }
}
