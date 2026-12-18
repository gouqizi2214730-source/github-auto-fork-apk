package com.gqz.githubforksync

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.gqz.githubforksync.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: RepoHistoryStore
    private val api = GitHubApiClient()
    private lateinit var historyAdapter: HistoryAdapter
    private val logBuilder = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                dpToPx(16) + bars.left,
                dpToPx(16) + bars.top,
                dpToPx(16) + bars.right,
                dpToPx(28) + bars.bottom
            )
            insets
        }

        store = RepoHistoryStore(this)
        setupHistoryList()
        restoreSavedState()
        setupListeners()
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun setupHistoryList() {
        historyAdapter = HistoryAdapter(
            onSyncNow = { record -> runImmediateSync(record) },
            onOpenActions = { record -> openInBrowser(record.actionsUrl) },
            onOpenRepo = { record -> openInBrowser(record.repoUrl) },
            onDelete = { record ->
                store.deleteRecord(record)
                refreshHistory()
                Toast.makeText(this, "已从本地记录移除", Toast.LENGTH_SHORT).show()
            }
        )
        binding.rvHistory.layoutManager = LinearLayoutManager(this)
        binding.rvHistory.adapter = historyAdapter
    }

    private fun restoreSavedState() {
        val savedToken = store.getToken()
        val savedUser = store.getUsername()
        if (savedToken.isNotBlank()) {
            binding.etToken.setText(savedToken)
        }
        if (savedUser.isNotBlank()) {
            binding.tvAccountStatus.text = "已登录：$savedUser"
        }
        refreshHistory()
    }

    private fun refreshHistory() {
        val records = store.getRecords()
        historyAdapter.submitList(records)
        binding.tvEmptyHistory.visibility = if (records.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun setupListeners() {
        binding.btnVerifyToken.setOnClickListener {
            val token = binding.etToken.text?.toString()?.trim().orEmpty()
            if (token.isBlank()) {
                Toast.makeText(this, "请先输入 GitHub 令牌", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            verifyAndSaveToken(token)
        }

        binding.btnPasteUrl.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (clipText.isNotBlank()) {
                binding.etRepoUrl.setText(clipText)
            } else {
                Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnClearUrl.setOnClickListener {
            binding.etRepoUrl.setText("")
        }

        binding.btnStartFork.setOnClickListener {
            startForkWorkflow()
        }
    }

    private fun resetLog(firstLine: String) {
        logBuilder.clear()
        logBuilder.append(firstLine)
        binding.tvLog.text = logBuilder.toString()
    }

    private fun appendLog(line: String) {
        runOnUiThread {
            if (logBuilder.isNotEmpty()) logBuilder.append("\n")
            logBuilder.append(line)
            binding.tvLog.text = logBuilder.toString()
        }
    }

    private fun setBusy(busy: Boolean) {
        binding.progressBar.visibility = if (busy) View.VISIBLE else View.GONE
        binding.btnStartFork.isEnabled = !busy
        binding.btnVerifyToken.isEnabled = !busy
    }

    private fun verifyAndSaveToken(token: String) {
        setBusy(true)
        resetLog("正在验证 GitHub 令牌 ...")
        lifecycleScope.launch {
            try {
                val res = withContext(Dispatchers.IO) { api.verifyToken(token) }
                store.saveToken(token)
                store.saveUsername(res.login)
                binding.tvAccountStatus.text = "已登录：${res.login}"
                val scopeMsg = if (res.scopes.isNotBlank()) res.scopes else "精细化令牌"
                appendLog("验证成功！当前账号：${res.login}（权限：$scopeMsg）")
                if (!res.hasWorkflowScope) {
                    appendLog("注意：未检测到 workflow 权限，写入自动更新脚本可能会被拒绝。")
                }
                Toast.makeText(this@MainActivity, "登录成功：${res.login}", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                binding.tvAccountStatus.text = "验证失败"
                appendLog("错误：${e.message}")
                Toast.makeText(this@MainActivity, e.message ?: "验证失败", Toast.LENGTH_LONG).show()
            } finally {
                setBusy(false)
            }
        }
    }

    private fun getSelectedSchedule(): SyncSchedule {
        return when (binding.chipGroupSchedule.checkedChipId) {
            R.id.chip6Hours -> SyncSchedule.EVERY_6_HOURS
            R.id.chipWeekly -> SyncSchedule.WEEKLY
            else -> SyncSchedule.DAILY
        }
    }

    private fun startForkWorkflow() {
        val token = binding.etToken.text?.toString()?.trim().orEmpty()
        if (token.isBlank()) {
            Toast.makeText(this, "请先填写并验证 GitHub 令牌", Toast.LENGTH_SHORT).show()
            return
        }
        store.saveToken(token)

        val rawUrl = binding.etRepoUrl.text?.toString()?.trim().orEmpty()
        val parsed = api.parseGitHubUrl(rawUrl)
        if (parsed == null) {
            Toast.makeText(this, "请输入正确的 GitHub 项目网址，例如 https://github.com/作者/仓库", Toast.LENGTH_LONG).show()
            return
        }

        val (owner, repo) = parsed
        val schedule = getSelectedSchedule()
        val forceSync = binding.switchForceSync.isChecked

        setBusy(true)
        resetLog("开始处理：$owner/$repo")

        lifecycleScope.launch {
            try {
                val record = withContext(Dispatchers.IO) {
                    api.forkAndCreateAutoUpdate(
                        token = token,
                        upstreamOwner = owner,
                        upstreamRepo = repo,
                        schedule = schedule,
                        forceSync = forceSync,
                        onLog = { msg -> appendLog(msg) }
                    )
                }
                store.upsertRecord(record)
                refreshHistory()
                appendLog("全部完成！你的仓库地址：${record.repoUrl}")
                Toast.makeText(this@MainActivity, "Fork 并创建自动更新成功！", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                appendLog("执行中断：${e.message}")
                Toast.makeText(this@MainActivity, e.message ?: "执行失败", Toast.LENGTH_LONG).show()
            } finally {
                setBusy(false)
            }
        }
    }

    private fun runImmediateSync(record: ManagedForkRecord) {
        val token = store.getToken()
        if (token.isBlank()) {
            Toast.makeText(this, "请先填写 GitHub 令牌", Toast.LENGTH_SHORT).show()
            return
        }
        setBusy(true)
        resetLog("正在立即同步 ${record.forkFullName} ...")
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    api.syncUpstreamNow(token, record.forkOwner, record.forkRepo, record.defaultBranch)
                }
                appendLog(result)
                Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                appendLog("同步出错：${e.message}")
                Toast.makeText(this@MainActivity, e.message ?: "同步失败", Toast.LENGTH_LONG).show()
            } finally {
                setBusy(false)
            }
        }
    }

    private fun openInBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "无法打开浏览器", Toast.LENGTH_SHORT).show()
        }
    }
}
