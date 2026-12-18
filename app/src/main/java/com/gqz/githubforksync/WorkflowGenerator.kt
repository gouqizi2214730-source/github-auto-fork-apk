package com.gqz.githubforksync

enum class SyncSchedule(val label: String, val cron: String) {
    EVERY_6_HOURS("每 6 小时自动同步", "0 */6 * * *"),
    DAILY("每天 08:00 自动同步", "0 0 * * *"),
    WEEKLY("每周一 08:00 自动同步", "0 0 * * 1")
}

object WorkflowGenerator {

    const val WORKFLOW_PATH = ".github/workflows/auto-sync-upstream.yml"

    fun buildAutoSyncWorkflow(
        upstreamOwner: String,
        upstreamRepo: String,
        defaultBranch: String,
        schedule: SyncSchedule,
        forceSync: Boolean
    ): String {
        val syncLogic = if (forceSync) {
            """
          echo "当前模式：强制对齐上游（自动保留本同步工作流）"
          git fetch upstream "$defaultBranch"
          git checkout "upstream/$defaultBranch" -- .
          git checkout HEAD -- $WORKFLOW_PATH || true
          if git diff --cached --quiet && git diff --quiet; then
            echo "当前仓库已与上游最新代码一致，无需提交。"
          else
            git add -A
            git commit -m "chore: 自动同步上游仓库最新代码"
            git push origin "$defaultBranch"
            echo "已成功强制同步并推送上游最新代码。"
          fi
            """.trimIndent()
        } else {
            """
          echo "当前模式：安全合并上游更新"
          git fetch upstream "$defaultBranch"
          if git merge --ff-only "upstream/$defaultBranch"; then
            git push origin "$defaultBranch"
            echo "已通过快进方式成功同步上游最新提交。"
          elif git merge --no-edit --allow-unrelated-histories "upstream/$defaultBranch"; then
            git push origin "$defaultBranch"
            echo "已成功合并并推送上游最新提交。"
          else
            echo "合并出现冲突，已停止推送。如需覆盖本地修改，请在手机端重新配置并开启强制对齐模式。"
            exit 1
          fi
            """.trimIndent()
        }

        val indentedLogic = syncLogic.lines().joinToString("\n") { "          $it" }

        return """name: 自动同步上游仓库

on:
  schedule:
    - cron: '${schedule.cron}'
  workflow_dispatch:

permissions:
  contents: write

concurrency:
  group: auto-sync-upstream
  cancel-in-progress: false

jobs:
  sync:
    runs-on: ubuntu-latest
    steps:
      - name: 检出当前 Fork 仓库
        uses: actions/checkout@v4
        with:
          ref: $defaultBranch
          fetch-depth: 0
          persist-credentials: true

      - name: 拉取并同步上游 ($upstreamOwner/$upstreamRepo)
        run: |
          set -e
          git config user.name "github-actions[bot]"
          git config user.email "41898282+github-actions[bot]@users.noreply.github.com"
          git remote remove upstream 2>/dev/null || true
          git remote add upstream "https://github.com/$upstreamOwner/$upstreamRepo.git"
$indentedLogic
"""
    }
}
