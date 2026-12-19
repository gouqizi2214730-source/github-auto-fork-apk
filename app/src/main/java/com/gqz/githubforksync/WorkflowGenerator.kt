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
          BRANCH="$defaultBranch"
          PARENT_BRANCH="$defaultBranch"
          PARENT_REPO="$upstreamOwner/$upstreamRepo"
          BEFORE_SHA=${'$'}(git rev-parse HEAD)
          git fetch upstream "${'$'}PARENT_BRANCH"
          if git merge --no-edit "upstream/${'$'}PARENT_BRANCH" && git push origin "HEAD:${'$'}{BRANCH}"; then
            echo "已成功合并并推送上游最新提交。"
            exit 0
          fi
          echo "常规合并或推送失败，改用 squash 并保留本地 .github/workflows 目录"
          git merge --abort || true
          git reset --hard "${'$'}BEFORE_SHA"
          git merge -X theirs --squash "upstream/${'$'}PARENT_BRANCH"
          git rm -rf --ignore-unmatch .github/workflows >/dev/null 2>&1 || true
          git checkout "${'$'}BEFORE_SHA" -- .github/workflows 2>/dev/null || true
          if git diff --cached --quiet; then
            echo "上游非工作流代码已是最新，无需提交"
            exit 0
          fi
          git commit -m "chore(sync): auto-sync upstream ${'$'}{PARENT_REPO}@${'$'}{PARENT_BRANCH} (skip .github/workflows)"
          git push origin "HEAD:${'$'}{BRANCH}"        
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
