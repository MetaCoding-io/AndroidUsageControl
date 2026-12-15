---
name: doorman-agent-workflow
description: >-
  Use this skill whenever starting a coding task in Doorman (AndroidUsageControl),
  creating an isolated branch/worktree, running Gradle unit tests or debug builds,
  syncing docs, or merging verified work back to the integration branch.
---

# Doorman (AndroidUsageControl) Agent Workflow Runbook

Follow this lifecycle for every agent-driven task in Doorman so parallel sessions never collide on git state or `.meta/` planning files, and architectural invariants stay intact.

## Branch & Planning Rules

1. **Isolated feature branches:** Create `agent/<slug>` from the integration branch (use `git worktree add ../AndroidUsageControl-<slug> -b agent/<slug>` when running parallel agents).
2. **Never edit `.meta/` on worker branches:** Never modify `.meta/backlog.json`, `.meta/MANAGER.md`, or `.meta/dashboard.html` on `agent/<slug>`. Only the manager/merge step on the integration branch updates them.
3. **Preserve local branches:** Do not delete local `agent/<slug>` branches unless the user explicitly asks.
4. **Respect `.gsd/DECISIONS.md`:**
   - **D010:** App name is Doorman; `applicationId` remains `com.usagecontrol` and Kotlin packages are not renamed.
   - **D011:** Non-Instant lanes cancel & re-post mirrors under Doorman channels; Instant and Live lanes are never touched.
   - **D014:** Local-first; no accounts or push. Only `service-bridge` may hold `INTERNET`, strictly opt-in.

---

## Step 1 — Create Isolated Branch or Worktree

```bash
# Option A: Git worktree (recommended for parallel work)
git worktree add ../AndroidUsageControl-<slug> -b agent/<slug>
cd ../AndroidUsageControl-<slug>

# Option B: Standard branch (single active task)
git checkout -b agent/<slug>
```

---

## Step 2 — Implement Within Your Assigned Lane

Stay within the module boundaries of your assigned lane (see `.meta/MANAGER.md`). If a task requires cross-lane schema or model changes in `core/`, coordinate with the manager or land the `core-data` change first.

---

## Step 3 — Documentation & Test Authoring

Before final verification:
1. **Documentation Sync:** Update applicable docs (`docs/`, `PROJECT.md`, `.gsd/CODEBASE.md`, `.gsd/REQUIREMENTS.md`) or note `Docs: N/A (<reason>)` for closeout.
2. **Automated Tests:** Add or update JUnit unit tests (and Room migration tests if changing `core-database` schemas, or `.maestro/` flows for UI journeys).

---

## Step 4 — Verification Before Merging

Run Gradle checks from the repo/worktree root:

```bash
# 1. Unit tests across all modules
./gradlew testDebugUnitTest

# 2. Debug APK build (verifies Compose, Hilt, KSP, resources, and manifests)
./gradlew assembleDebug

# 3. Check for stray conflict markers
! rg -n '^<<<<<<< ' app/ core/ feature/ service/
```

For notification service, mirroring, or UI changes, also run relevant instrumented tests (`./gradlew connectedDebugAndroidTest`) or Maestro flows (`.maestro/`) when an emulator/device is available.

---

## Step 5 — Merge, Close Issue & Refresh `.meta/`

1. Commit cleanly on `agent/<slug>` (do not stage `.meta/backlog.*`, `local.properties`, or unrelated dirty files).
2. In `/home/james/Code/AndroidUsageControl`, merge `--no-ff` into the integration branch.
3. If you used a worktree, remove the worktree directory (`git worktree remove ../AndroidUsageControl-<slug>`) while keeping the local branch.
4. Close the GitHub Issue (if tracked) with a structured summary, remove `status:in-progress`, and refresh the `.meta/` dashboard:
   ```bash
   python3 scripts/render_backlog.py --sync-gh
   ```
   (Or `python3 scripts/render_backlog.py` when offline.)
