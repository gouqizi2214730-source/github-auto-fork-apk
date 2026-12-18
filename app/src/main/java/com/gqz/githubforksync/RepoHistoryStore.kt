package com.gqz.githubforksync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ManagedForkRecord(
    val forkOwner: String,
    val forkRepo: String,
    val upstreamOwner: String,
    val upstreamRepo: String,
    val defaultBranch: String,
    val scheduleLabel: String,
    val forceSync: Boolean,
    val createdAt: String
) {
    val forkFullName: String get() = "$forkOwner/$forkRepo"
    val upstreamFullName: String get() = "$upstreamOwner/$upstreamRepo"
    val repoUrl: String get() = "https://github.com/$forkOwner/$forkRepo"
    val actionsUrl: String get() = "https://github.com/$forkOwner/$forkRepo/actions"
}

class RepoHistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences("github_fork_sync_prefs", Context.MODE_PRIVATE)

    fun saveToken(token: String) {
        prefs.edit().putString("github_token", token.trim()).apply()
    }

    fun getToken(): String {
        return prefs.getString("github_token", "") ?: ""
    }

    fun saveUsername(username: String) {
        prefs.edit().putString("github_username", username).apply()
    }

    fun getUsername(): String {
        return prefs.getString("github_username", "") ?: ""
    }

    fun getRecords(): List<ManagedForkRecord> {
        val raw = prefs.getString("fork_records", "[]") ?: "[]"
        val list = mutableListOf<ManagedForkRecord>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    ManagedForkRecord(
                        forkOwner = obj.optString("forkOwner"),
                        forkRepo = obj.optString("forkRepo"),
                        upstreamOwner = obj.optString("upstreamOwner"),
                        upstreamRepo = obj.optString("upstreamRepo"),
                        defaultBranch = obj.optString("defaultBranch", "main"),
                        scheduleLabel = obj.optString("scheduleLabel", "每天 08:00 自动同步"),
                        forceSync = obj.optBoolean("forceSync", false),
                        createdAt = obj.optString("createdAt", "")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun upsertRecord(record: ManagedForkRecord) {
        val current = getRecords().toMutableList()
        current.removeAll { it.forkFullName.equals(record.forkFullName, ignoreCase = true) }
        current.add(0, record)
        saveAll(current)
    }

    fun deleteRecord(record: ManagedForkRecord) {
        val current = getRecords().toMutableList()
        current.removeAll { it.forkFullName.equals(record.forkFullName, ignoreCase = true) }
        saveAll(current)
    }

    private fun saveAll(records: List<ManagedForkRecord>) {
        val arr = JSONArray()
        for (r in records) {
            val obj = JSONObject().apply {
                put("forkOwner", r.forkOwner)
                put("forkRepo", r.forkRepo)
                put("upstreamOwner", r.upstreamOwner)
                put("upstreamRepo", r.upstreamRepo)
                put("defaultBranch", r.defaultBranch)
                put("scheduleLabel", r.scheduleLabel)
                put("forceSync", r.forceSync)
                put("createdAt", r.createdAt)
            }
            arr.put(obj)
        }
        prefs.edit().putString("fork_records", arr.toString()).apply()
    }
}
