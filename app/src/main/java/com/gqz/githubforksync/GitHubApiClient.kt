package com.gqz.githubforksync

import android.util.Base64
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class TokenVerifyResult(
    val login: String,
    val scopes: String,
    val hasWorkflowScope: Boolean
)

class GitHubApiClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun parseGitHubUrl(rawInput: String): Pair<String, String>? {
        val cleaned = rawInput.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .removePrefix("github.com/")
            .substringBefore("?")
            .substringBefore("#")
            .trim('/')

        val parts = cleaned.split("/").filter { it.isNotBlank() }
        if (parts.size < 2) return null
        val owner = parts[0].trim()
        val repo = parts[1].trim().removeSuffix(".git")
        if (owner.isBlank() || repo.isBlank()) return null
        return owner to repo
    }

    private fun buildRequest(token: String, url: String): Request.Builder {
        return Request.Builder()
            .url(url)
            .header("Authorization", "token $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "GitHubForkSync-Android/1.0")
    }

    fun verifyToken(token: String): TokenVerifyResult {
        val req = buildRequest(token, "https://api.github.com/user").get().build()
        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("令牌验证失败（HTTP ${resp.code}）：请检查令牌是否正确或已过期。")
            }
            val json = JSONObject(bodyStr)
            val login = json.optString("login")
            val scopes = resp.header("X-OAuth-Scopes") ?: ""
            val hasWorkflow = scopes.isBlank() || scopes.contains("workflow")
            return TokenVerifyResult(login = login, scopes = scopes, hasWorkflowScope = hasWorkflow)
        }
    }

    suspend fun forkAndCreateAutoUpdate(
        token: String,
        upstreamOwner: String,
        upstreamRepo: String,
        schedule: SyncSchedule,
        forceSync: Boolean,
        onLog: (String) -> Unit
    ): ManagedForkRecord {
        onLog("1/6 正在读取源仓库信息：$upstreamOwner/$upstreamRepo ...")
        val upstreamReq = buildRequest(token, "https://api.github.com/repos/$upstreamOwner/$upstreamRepo").get().build()
        val upstreamDefaultBranch: String
        client.newCall(upstreamReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("无法访问源仓库（HTTP ${resp.code}），请确认网址正确且仓库存在。")
            }
            val obj = JSONObject(bodyStr)
            upstreamDefaultBranch = obj.optString("default_branch", "main")
            val stars = obj.optInt("stargazers_count", 0)
            onLog("    源仓库默认分支：$upstreamDefaultBranch，星标数：$stars")
        }

        onLog("2/6 正在自动 Fork 到你的 GitHub 账号 ...")
        val forkBody = JSONObject().apply {
            put("default_branch_only", false)
        }.toString().toRequestBody(jsonMediaType)

        val forkReq = buildRequest(token, "https://api.github.com/repos/$upstreamOwner/$upstreamRepo/forks")
            .post(forkBody)
            .build()

        val forkOwner: String
        val forkRepo: String
        val forkBranch: String
        client.newCall(forkReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Fork 失败（HTTP ${resp.code}）：$bodyStr")
            }
            val obj = JSONObject(bodyStr)
            forkOwner = obj.getJSONObject("owner").getString("login")
            forkRepo = obj.getString("name")
            forkBranch = obj.optString("default_branch", upstreamDefaultBranch)
            onLog("    Fork 目标仓库：$forkOwner/$forkRepo")
        }

        onLog("3/6 正在等待 GitHub 初始化 Fork 分支 ...")
        var ready = false
        for (attempt in 1..15) {
            val checkReq = buildRequest(
                token,
                "https://api.github.com/repos/$forkOwner/$forkRepo/branches/$forkBranch"
            ).get().build()
            client.newCall(checkReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    ready = true
                }
            }
            if (ready) break
            onLog("    正在初始化仓库，第 $attempt 次检查 ...")
            delay(2000)
        }
        if (!ready) {
            onLog("    初始化耗时较长，继续尝试写入自动更新工作流 ...")
        } else {
            onLog("    Fork 仓库已就绪。")
        }

        onLog("4/6 正在启用 GitHub Actions 与写入权限 ...")
        enableActionsPermissions(token, forkOwner, forkRepo, onLog)

        onLog("5/6 正在创建自动更新工作流（${WorkflowGenerator.WORKFLOW_PATH}）...")
        val yamlContent = WorkflowGenerator.buildAutoSyncWorkflow(
            upstreamOwner = upstreamOwner,
            upstreamRepo = upstreamRepo,
            defaultBranch = forkBranch,
            schedule = schedule,
            forceSync = forceSync
        )
        uploadWorkflowFile(token, forkOwner, forkRepo, forkBranch, yamlContent)
        onLog("    自动更新工作流写入成功！")

        onLog("6/6 正在触发首次自动同步测试 ...")
        delay(2500)
        triggerWorkflowDispatch(token, forkOwner, forkRepo, forkBranch, onLog)

        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        return ManagedForkRecord(
            forkOwner = forkOwner,
            forkRepo = forkRepo,
            upstreamOwner = upstreamOwner,
            upstreamRepo = upstreamRepo,
            defaultBranch = forkBranch,
            scheduleLabel = schedule.label,
            forceSync = forceSync,
            createdAt = nowStr
        )
    }

    private fun enableActionsPermissions(
        token: String,
        owner: String,
        repo: String,
        onLog: (String) -> Unit
    ) {
        try {
            val body1 = JSONObject().apply {
                put("enabled", true)
                put("allowed_actions", "all")
            }.toString().toRequestBody(jsonMediaType)
            val req1 = buildRequest(token, "https://api.github.com/repos/$owner/$repo/actions/permissions")
                .put(body1)
                .build()
            client.newCall(req1).execute().use { resp ->
                if (resp.isSuccessful) {
                    onLog("    已开启仓库 Actions 功能。")
                }
            }

            val body2 = JSONObject().apply {
                put("default_workflow_permissions", "write")
                put("can_approve_pull_request_reviews", false)
            }.toString().toRequestBody(jsonMediaType)
            val req2 = buildRequest(token, "https://api.github.com/repos/$owner/$repo/actions/permissions/workflow")
                .put(body2)
                .build()
            client.newCall(req2).execute().use { resp ->
                if (resp.isSuccessful) {
                    onLog("    已配置工作流代码写入权限。")
                }
            }
        } catch (_: Exception) {
            onLog("    权限配置跳过（将由工作流自身 permissions 字段授权）。")
        }
    }

    private fun uploadWorkflowFile(
        token: String,
        owner: String,
        repo: String,
        branch: String,
        yamlContent: String
    ) {
        val url = "https://api.github.com/repos/$owner/$repo/contents/${WorkflowGenerator.WORKFLOW_PATH}"
        var existingSha: String? = null
        val getReq = buildRequest(token, "$url?ref=$branch").get().build()
        client.newCall(getReq).execute().use { resp ->
            if (resp.isSuccessful) {
                val obj = JSONObject(resp.body?.string().orEmpty())
                existingSha = obj.optString("sha").takeIf { it.isNotBlank() }
            }
        }

        val encoded = Base64.encodeToString(yamlContent.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val putJson = JSONObject().apply {
            put("message", "chore: 配置上游仓库自动同步工作流")
            put("content", encoded)
            put("branch", branch)
            if (existingSha != null) {
                put("sha", existingSha)
            }
        }
        val putReq = buildRequest(token, url)
            .put(putJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(putReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val hint = if (resp.code == 404 || resp.code == 403) {
                    "请确认你的 GitHub 令牌已勾选 workflow 权限！"
                } else {
                    bodyStr
                }
                throw IllegalStateException("写入自动更新工作流失败（HTTP ${resp.code}）：$hint")
            }
        }
    }

    private fun triggerWorkflowDispatch(
        token: String,
        owner: String,
        repo: String,
        branch: String,
        onLog: (String) -> Unit
    ) {
        try {
            val url = "https://api.github.com/repos/$owner/$repo/actions/workflows/auto-sync-upstream.yml/dispatches"
            val body = JSONObject().apply {
                put("ref", branch)
            }.toString().toRequestBody(jsonMediaType)
            val req = buildRequest(token, url).post(body).build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    onLog("    已成功触发首次云端同步任务！")
                } else {
                    onLog("    首次自动触发返回 HTTP ${resp.code}，定时任务仍会按计划自动运行。")
                }
            }
        } catch (_: Exception) {
            onLog("    首次触发跳过，定时任务将在计划时间自动执行。")
        }
    }

    fun syncUpstreamNow(
        token: String,
        forkOwner: String,
        forkRepo: String,
        branch: String
    ): String {
        val url = "https://api.github.com/repos/$forkOwner/$forkRepo/merge-upstream"
        val body = JSONObject().apply {
            put("branch", branch)
        }.toString().toRequestBody(jsonMediaType)
        val req = buildRequest(token, url).post(body).build()
        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            return when (resp.code) {
                200 -> "同步成功：已将 $forkOwner/$forkRepo 更新至上游最新代码！"
                409 -> "存在代码冲突：无法直接快进合并，请打开仓库 Actions 页面手动运行工作流。"
                422 -> "提示：当前分支已是最新或无法直接合并（$bodyStr）。"
                else -> "同步返回 HTTP ${resp.code}：$bodyStr"
            }
        }
    }
}
